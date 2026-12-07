package ru.medprotocol.probe;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Owns one idle native session. Loading, using and closing it share the model execution lock. */
final class ModelPreload<S extends AutoCloseable> {
    record Timing(String state, long backgroundLoadMs, long waitMs, int foregroundLoads) {}

    interface Work<S, R> {
        R run(S session, Timing timing) throws Exception;
    }

    private static final class Request {
        final String modelId;
        final CompletableFuture<Void> finished = new CompletableFuture<>();

        Request(String modelId) { this.modelId = modelId; }
    }

    private final Executor worker;
    private final LongSupplier clock;
    private final Consumer<Throwable> reportError;
    private volatile Request wanted;
    // These fields are accessed only under ModelExecution's lock.
    private Request preparedFor;
    private S prepared;
    private long backgroundLoadMs;

    ModelPreload(Executor worker, LongSupplier clock, Consumer<Throwable> reportError) {
        this.worker = worker;
        this.clock = clock;
        this.reportError = reportError;
    }

    synchronized CompletableFuture<Void> prepare(String modelId, Callable<S> open) {
        if (wanted != null && wanted.modelId.equals(modelId)) return wanted.finished;
        Request request = new Request(modelId);
        wanted = request;
        worker.execute(() -> {
            try {
                ModelExecution.run(() -> {
                    closeObsolete();
                    if (wanted != request) return null;
                    long started = clock.getAsLong();
                    S session = open.call();
                    if (wanted == request) {
                        prepared = session;
                        preparedFor = request;
                        backgroundLoadMs = clock.getAsLong() - started;
                    } else {
                        session.close();
                    }
                    return null;
                });
            } catch (Exception | LinkageError error) {
                forget(request);
                reportError.accept(error);
            } finally {
                request.finished.complete(null);
            }
        });
        return request.finished;
    }

    synchronized void clear() {
        if (wanted == null) return;
        wanted = null;
        worker.execute(() -> {
            try {
                ModelExecution.run(() -> { closeObsolete(); return null; });
            } catch (Exception | LinkageError error) {
                reportError.accept(error);
            }
        });
    }

    private synchronized boolean forget(Request request) {
        if (wanted != request) return false;
        wanted = null;
        return true;
    }

    private void closeObsolete() throws Exception {
        if (prepared != null && preparedFor != wanted) discardIdle();
    }

    // Call under ModelExecution before another native model operation.
    void discardIdle() throws Exception {
        S session = prepared;
        forget(preparedFor);
        prepared = null;
        preparedFor = null;
        if (session != null) session.close();
    }

    <R> R use(String modelId, Callable<S> open, Runnable waiting, Work<S, R> work) throws Exception {
        long started = clock.getAsLong();
        Request request = wanted;
        boolean matching = request != null && request.modelId.equals(modelId);
        boolean ready = matching && request.finished.isDone();
        if (matching && !ready) {
            waiting.run();
            // The loader needs ModelExecution's lock, so wait before taking it.
            request.finished.get();
        }
        return ModelExecution.run(() -> {
            if (matching && preparedFor == request && forget(request)) {
                S session = prepared;
                prepared = null;
                preparedFor = null;
                try (session) {
                    return work.run(session, new Timing(ready ? "ready" : "loading", backgroundLoadMs,
                        clock.getAsLong() - started, 0));
                }
            }
            discardIdle();
            if (matching) forget(request);
            try (S session = open.call()) {
                return work.run(session, new Timing("cold", 0, clock.getAsLong() - started, 1));
            }
        });
    }
}
