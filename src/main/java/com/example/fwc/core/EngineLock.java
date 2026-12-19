package com.example.fwc.core;

import java.util.function.Supplier;

/** Runs engine operations one at a time: within one JVM, or across all instances. */
public interface EngineLock {
    /**
     * Runs {@code operation} while holding the lock and returns its result. Blocks until the lock
     * is free; implementations may give up after a timeout and throw.
     */
    <T> T run(Supplier<T> operation);
}
