package io.github.dimasm61.zigether;

import java.io.IOException;
import java.net.Socket;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * T4: one small, bounded worker pool for a local HTTP listener.
 *
 * <p>The listeners (QR page, MCP endpoint, metrics) used to spawn a thread per
 * accepted connection. A timeout and a body limit bound a single request, not
 * the number of threads: on a TV, a few dozen connections were enough to make
 * the device unusable. Here the number of workers is fixed, the queue is short,
 * and a request that does not fit is refused immediately - cheaply, before any
 * parsing - and its socket closed.
 *
 * <p>All accepted sockets are tracked so {@link #close()} really ends the
 * sessions: closing the listening socket alone leaves the busy request threads
 * (and their clients) running.
 */
final class ReqPool {

    private static final int WORKERS = 4;
    private static final int QUEUE = 8;

    private final ThreadPoolExecutor pool;
    private final Set<Socket> live = Collections.newSetFromMap(
            new ConcurrentHashMap<Socket, Boolean>());
    private volatile boolean closed;

    ReqPool(final String name) {
        pool = new ThreadPoolExecutor(WORKERS, WORKERS, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(QUEUE),
                r -> {
                    Thread t = new Thread(r, name);
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy());
        pool.allowCoreThreadTimeOut(true);
    }

    /**
     * Runs {@code job} on this socket as soon as a worker is free.
     *
     * @return false when the pool is saturated; the caller refuses the request
     *         and closes the socket without touching it.
     */
    boolean submit(final Socket s, final Runnable job) {
        if (closed) {
            closeQuietly(s);
            return false;
        }
        live.add(s);
        try {
            pool.execute(() -> {
                try {
                    job.run();
                } finally {
                    closeQuietly(s);
                    live.remove(s);
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            live.remove(s);
            closeQuietly(s);
            return false;
        }
    }

    /** Ends every accepted session and stops the workers. */
    void close() {
        closed = true;
        pool.shutdownNow();
        for (Socket s : live) {
            closeQuietly(s);
        }
        live.clear();
    }

    int workers() {
        return pool.getPoolSize();
    }

    private static void closeQuietly(Socket s) {
        if (s == null) {
            return;
        }
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }
}
