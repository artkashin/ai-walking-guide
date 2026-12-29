package com.artkashin.aiwalkingguide.m02s;

/** Shared between the host and the diagnostics library. Never retain an Activity. */
public final class CaptureGate {
    public static final CaptureGate device = new CaptureGate();
    private Object owner;

    public synchronized boolean acquire(Object token) {
        if (token == null) throw new IllegalArgumentException("missing owner");
        if (owner != null && owner != token) return false;
        owner = token;
        return true;
    }

    public synchronized void release(Object token) {
        if (owner == token) owner = null;
    }
}
