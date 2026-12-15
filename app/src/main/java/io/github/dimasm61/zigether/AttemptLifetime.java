package io.github.dimasm61.zigether;

/** Native users retain a lease through their last JNI call. No callback runs under the lock. */
final class AttemptLifetime {
    private final Runnable dispose, ready;
    private int users;
    private boolean retired, connecting, detached, notified, disposed;

    AttemptLifetime(Runnable dispose, Runnable ready) { this.dispose = dispose; this.ready = ready; }
    synchronized boolean acquire() {
        if (retired) return false;
        users++;
        return true;
    }
    synchronized boolean active() { return !retired; }
    // Only the blocking connect call may be detached. It has no Android tun yet.
    synchronized boolean enterConnect() { return connecting = !retired; }
    synchronized boolean leaveConnect() { connecting = false; return !retired; }
    synchronized boolean retire() {
        if (retired) return false;
        retired = true;
        detached = connecting;
        users++;  // requestStop itself uses the handle
        return true;
    }
    void stopped() {
        boolean advance;
        synchronized (this) { advance = detached && !notified; if (advance) notified = true; }
        try { if (advance) ready.run(); } finally { release(); }
    }
    void release() {
        boolean advance;
        synchronized (this) {
            if (--users < 0) throw new IllegalStateException("unbalanced native lease");
            if (!retired || users != 0 || disposed) return;
            disposed = true;
            advance = !notified;
            notified = true;
        }
        try { dispose.run(); } finally { if (advance) ready.run(); }
    }
}
