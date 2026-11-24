package ru.medprotocol.probe;

import java.util.concurrent.Callable;
import java.util.concurrent.locks.ReentrantLock;

/** Keep one model operation active across the app, even when an Activity is recreated. */
final class ModelExecution {
    private static final ReentrantLock lock = new ReentrantLock();

    private ModelExecution() {}

    static <T> T run(Callable<T> operation) throws Exception {
        lock.lockInterruptibly();
        try {
            return operation.call();
        } finally {
            lock.unlock();
        }
    }
}
