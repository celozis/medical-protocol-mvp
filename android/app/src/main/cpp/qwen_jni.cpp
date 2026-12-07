#include <jni.h>
#include <llama.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

#ifdef QWEN_REQUIRES_DOTPROD
#include <asm/hwcap.h>
#include <sys/auxv.h>
#endif

namespace {
using Clock = std::chrono::steady_clock;

jlong elapsed_ms(Clock::time_point start) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - start).count();
}

std::string utf8(JNIEnv * env, jbyteArray bytes) {
    std::string result(env->GetArrayLength(bytes), '\0');
    env->GetByteArrayRegion(bytes, 0, static_cast<jsize>(result.size()), reinterpret_cast<jbyte *>(result.data()));
    return result;
}

std::vector<llama_token> prompt_tokens(const llama_model * model, const std::string & system,
                                      const std::string & input, const std::string & reasoning_suffix) {
    const llama_vocab * vocab = llama_model_get_vocab(model);
    const llama_chat_message messages[] = {{"system", system.c_str()}, {"user", input.c_str()}};
    const char * chat = reasoning_suffix.empty() ? llama_model_chat_template(model, nullptr) : "chatml";
    if (!chat) throw std::runtime_error("The GGUF has no chat template.");
    const int32_t length = llama_chat_apply_template(chat, messages, 2, true, nullptr, 0);
    if (length <= 0) throw std::runtime_error("Could not apply the GGUF chat template.");

    std::string formatted(length, '\0');
    if (llama_chat_apply_template(chat, messages, 2, true, formatted.data(), length) != length) {
        throw std::runtime_error("Could not format the prompt.");
    }
    // The ChatML helper omits the model-specific closed reasoning block.
    if (!reasoning_suffix.empty()) {
        const std::string assistant = "<|im_start|>assistant\n";
        if (formatted.size() < assistant.size() ||
            formatted.compare(formatted.size() - assistant.size(), assistant.size(), assistant) != 0) {
            throw std::runtime_error("Unexpected ChatML assistant header.");
        }
        formatted += reasoning_suffix;
    }
    const auto size = static_cast<int32_t>(formatted.size());
    const int32_t needed = llama_tokenize(vocab, formatted.data(), size, nullptr, 0, true, true);
    if (needed >= 0) throw std::runtime_error("The prompt produced no tokens.");
    std::vector<llama_token> tokens(-needed);
    if (llama_tokenize(vocab, formatted.data(), size, tokens.data(), tokens.size(), true, true) != -needed) {
        throw std::runtime_error("Could not tokenize the prompt.");
    }
    return tokens;
}

void append_token(std::string & text, const llama_vocab * vocab, llama_token token) {
    char buffer[256];
    const int32_t length = llama_token_to_piece(vocab, token, buffer, sizeof(buffer), 0, false);
    if (length >= 0) {
        text.append(buffer, length);
        return;
    }
    std::vector<char> piece(-length);
    if (llama_token_to_piece(vocab, token, piece.data(), piece.size(), 0, false) != -length) {
        throw std::runtime_error("Could not read a token from Qwen.");
    }
    text.append(piece.data(), piece.size());
}

llama_token sample_greedy(llama_context * context, const llama_vocab * vocab,
                          llama_sampler * grammar, llama_sampler * fallback) {
    // Try the greedy token first. Only scan the grammar against the full vocabulary if it rejects that token.
    const float * logits = llama_get_logits_ith(context, -1);
    if (!logits) throw std::runtime_error("Qwen did not provide next-token scores.");
    const float * best = std::max_element(logits, logits + llama_vocab_n_tokens(vocab));
    llama_token_data token{static_cast<llama_token>(best - logits), *best, 0};
    llama_token_data_array candidate{&token, 1, -1, true};
    llama_sampler_apply(grammar, &candidate);
    if (!std::isfinite(token.logit)) return llama_sampler_sample(fallback, context, -1);
    llama_sampler_accept(grammar, token.id);
    return token.id;
}

struct Session {
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model{nullptr, llama_model_free};
    std::unique_ptr<llama_context, decltype(&llama_free)> context{nullptr, llama_free};
    int32_t batch_size;
    std::string reasoning_suffix;
    jlong load_ms;
    bool used = false;
};
}

extern "C" JNIEXPORT jlong JNICALL Java_ru_medprotocol_probe_QwenNative_openSession(
        JNIEnv * env, jclass, jbyteArray model_path, jint context_size, jint threads, jint batch_size,
        jbyteArray reasoning_suffix) {
    try {
#ifdef QWEN_REQUIRES_DOTPROD
        constexpr unsigned long required = HWCAP_ASIMDDP | HWCAP_ATOMICS | HWCAP_FPHP | HWCAP_ASIMDHP | HWCAP_ASIMDRDM;
        if ((getauxval(AT_HWCAP) & required) != required) {
            throw std::runtime_error("This build needs ARM dot-product support. Use the portable APK.");
        }
#endif
        static const bool backend_initialized = [] { llama_backend_init(); return true; }();
        (void) backend_initialized;
        const auto load_start = Clock::now();
        auto session = std::make_unique<Session>();
        session->batch_size = batch_size;
        session->reasoning_suffix = utf8(env, reasoning_suffix);
        auto model_params = llama_model_default_params();
        model_params.n_gpu_layers = 0;
        session->model.reset(llama_model_load_from_file(utf8(env, model_path).c_str(), model_params));
        if (!session->model) throw std::runtime_error("Could not load the Qwen model.");

        auto context_params = llama_context_default_params();
        context_params.n_ctx = context_size;
        context_params.n_batch = batch_size;
        context_params.n_ubatch = batch_size;
        context_params.n_threads = threads;
        context_params.n_threads_batch = threads;
        session->context.reset(llama_init_from_model(session->model.get(), context_params));
        if (!session->context) throw std::runtime_error("Could not allocate the model context.");
        session->load_ms = elapsed_ms(load_start);
        return reinterpret_cast<intptr_t>(session.release());
    } catch (const std::exception & error) {
        if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/io/IOException"), error.what());
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL Java_ru_medprotocol_probe_QwenNative_closeSession(
        JNIEnv *, jclass, jlong handle) {
    delete reinterpret_cast<Session *>(static_cast<intptr_t>(handle));
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_ru_medprotocol_probe_QwenNative_generate(
        JNIEnv * env, jclass, jlong handle, jbyteArray system_prompt, jbyteArray verified_text,
        jbyteArray grammar, jint max_tokens, jobject progress, jlongArray metrics) {
    try {
        auto & session = *reinterpret_cast<Session *>(static_cast<intptr_t>(handle));
        auto * context = session.context.get();
        const jlong load_ms = session.used ? 0 : session.load_ms;
        if (session.used) llama_memory_clear(llama_get_memory(context), true);
        session.used = true;

        const jclass listener = env->GetObjectClass(progress);
        const jmethodID stage = env->GetMethodID(listener, "stage", "(III)V");
        if (!stage) return nullptr;

        const llama_vocab * vocab = llama_model_get_vocab(session.model.get());
        auto sampler_params = llama_sampler_chain_default_params();
        std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
            llama_sampler_chain_init(sampler_params), llama_sampler_free);
        llama_sampler * constraint = llama_sampler_init_grammar(vocab, utf8(env, grammar).c_str(), "root");
        if (!constraint) throw std::runtime_error("Could not load the response grammar.");
        llama_sampler_chain_add(sampler.get(), constraint);
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_greedy());

        env->CallVoidMethod(progress, stage, 1, 0, 0);
        if (env->ExceptionCheck()) return nullptr;
        const auto prefill_start = Clock::now();
        auto tokens = prompt_tokens(session.model.get(), utf8(env, system_prompt), utf8(env, verified_text),
                                    session.reasoning_suffix);
        const int32_t prompt_size = static_cast<int32_t>(tokens.size());
        const int32_t remaining = static_cast<int32_t>(llama_n_ctx(context)) - prompt_size;
        if (remaining <= 0) throw std::runtime_error("The input is too long for the model context.");
        for (int32_t offset = 0; offset < prompt_size; offset += session.batch_size) {
            const int32_t count = std::min(prompt_size - offset, session.batch_size);
            if (llama_decode(context, llama_batch_get_one(tokens.data() + offset, count)) != 0) {
                throw std::runtime_error("Could not process the prompt.");
            }
            env->CallVoidMethod(progress, stage, 1, offset + count, prompt_size);
            if (env->ExceptionCheck()) return nullptr;
        }
        const jlong prefill_ms = elapsed_ms(prefill_start);

        env->CallVoidMethod(progress, stage, 2, 0, 0);
        if (env->ExceptionCheck()) return nullptr;
        const auto generation_start = Clock::now();
        jlong first_token_ms = -1;
        int32_t generated_tokens = 0;
        bool finished = false;
        std::string output;
        const int32_t limit = std::min(max_tokens, remaining);
        for (int32_t i = 0; i <= limit; ++i) {
            llama_token token = sample_greedy(context, vocab, constraint, sampler.get());
            if (llama_vocab_is_eog(vocab, token)) {
                finished = true;
                break;
            }
            // At the limit only a model stop token counts. Do not return partial output as complete.
            if (i == limit) break;
            append_token(output, vocab, token);
            if (first_token_ms < 0) first_token_ms = elapsed_ms(prefill_start);
            ++generated_tokens;
            if (generated_tokens % 32 == 0) {
                env->CallVoidMethod(progress, stage, 2, generated_tokens, 0);
                if (env->ExceptionCheck()) return nullptr;
            }
            if (llama_decode(context, llama_batch_get_one(&token, 1)) != 0) {
                throw std::runtime_error("Could not continue Qwen generation.");
            }
        }
        const jlong values[] = {load_ms, prefill_ms, first_token_ms, elapsed_ms(generation_start),
                                prompt_size, generated_tokens, finished ? 1 : 0};
        env->SetLongArrayRegion(metrics, 0, 7, values);
        jbyteArray bytes = env->NewByteArray(static_cast<jsize>(output.size()));
        if (bytes) env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(output.size()),
                                        reinterpret_cast<const jbyte *>(output.data()));
        return bytes;
    } catch (const std::exception & error) {
        if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/io/IOException"), error.what());
        return nullptr;
    }
}
