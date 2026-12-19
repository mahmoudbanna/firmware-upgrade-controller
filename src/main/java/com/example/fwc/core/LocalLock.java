package com.example.fwc.core;

import java.util.function.Supplier;

/** One operation at a time within this JVM. */
public class LocalLock implements EngineLock {
    @Override
    public synchronized <T> T run(Supplier<T> operation) {
        return operation.get();
    }
}
