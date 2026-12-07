package ru.medprotocol.probe;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class ModelPreloadTest {
    private static final class Session implements AutoCloseable {
        int closes;
        @Override public void close() { closes++; }
    }

    @Test public void usesReadySessionOnceAndClosesItOnGenerationFailure() throws Exception {
        var cache = new ModelPreload<Session>(Runnable::run, () -> 0, error -> fail(error.toString()));
        Session prepared = new Session();
        cache.prepare("lfm", () -> prepared).get(2, TimeUnit.SECONDS);
        assertThrows(IOException.class, () -> cache.use("lfm", () -> { throw new AssertionError("duplicate load"); },
            () -> fail("already ready"), (session, timing) -> {
                assertSame(prepared, session);
                assertEquals("ready", timing.state());
                assertEquals(0, timing.foregroundLoads());
                throw new IOException("generation failed");
            }));
        assertEquals(1, prepared.closes);

        Session cold = new Session();
        cache.use("lfm", () -> cold, () -> fail("no pending load"), (session, timing) -> {
            assertEquals("cold", timing.state());
            assertEquals(1, timing.foregroundLoads());
            return null;
        });
        assertEquals(1, cold.closes);
    }

    @Test public void waitsForInFlightLoadWithoutStartingAnother() throws Exception {
        var loader = Executors.newSingleThreadExecutor();
        var generator = Executors.newSingleThreadExecutor();
        CountDownLatch openStarted = new CountDownLatch(1);
        CountDownLatch allowOpen = new CountDownLatch(1);
        CountDownLatch waiting = new CountDownLatch(1);
        Session prepared = new Session();
        try {
            var cache = new ModelPreload<Session>(loader, () -> 0, error -> fail(error.toString()));
            cache.prepare("lfm", () -> {
                openStarted.countDown();
                assertTrue(allowOpen.await(3, TimeUnit.SECONDS));
                return prepared;
            });
            assertTrue(openStarted.await(3, TimeUnit.SECONDS));
            var outcome = generator.submit(() -> cache.use("lfm", () -> { throw new AssertionError("duplicate load"); },
                waiting::countDown, (session, timing) -> {
                    assertSame(prepared, session);
                    return timing;
                }));
            assertTrue(waiting.await(3, TimeUnit.SECONDS));
            allowOpen.countDown();
            var timing = outcome.get(3, TimeUnit.SECONDS);
            assertEquals("loading", timing.state());
            assertEquals(0, timing.foregroundLoads());
            assertEquals(1, prepared.closes);
        } finally {
            allowOpen.countDown();
            generator.shutdownNow();
            loader.shutdownNow();
        }
    }

    @Test public void closesPreviousSelectionAndDiscardsLoadCompletedAfterBackgrounding() throws Exception {
        var pending = new ArrayDeque<Runnable>();
        var cache = new ModelPreload<Session>(pending::add, () -> 0, error -> fail(error.toString()));
        Session previous = new Session();
        Session obsolete = new Session();
        cache.prepare("lfm", () -> previous);
        pending.remove().run();
        cache.prepare("qwen", () -> {
            assertEquals(1, previous.closes);
            cache.clear();
            return obsolete;
        });
        pending.remove().run();
        pending.remove().run();
        assertEquals(1, previous.closes);
        assertEquals(1, obsolete.closes);
    }

    @Test public void retriesFailedPreloadWithOneForegroundLoad() throws Exception {
        var cache = new ModelPreload<Session>(Runnable::run, () -> 0, error -> assertTrue(error instanceof IOException));
        AtomicInteger opens = new AtomicInteger();
        cache.prepare("qwen", () -> { opens.incrementAndGet(); throw new IOException("preload failed"); });
        cache.use("qwen", () -> { opens.incrementAndGet(); return new Session(); },
            () -> fail("failed preload must not be pending"), (session, timing) -> {
                assertEquals(1, timing.foregroundLoads());
                return null;
            });
        assertEquals(2, opens.get());
    }
}
