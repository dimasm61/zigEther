package io.github.dimasm61.zigether;

import org.junit.Test;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

public class ReqPoolTest {
    @Test public void boundsQueueAndClosesQueuedAndRefusedSockets() throws Exception {
        ReqPool pool = new ReqPool("pool-test");
        CountDownLatch running = new CountDownLatch(4), release = new CountDownLatch(1);
        Socket[] sockets = new Socket[12];
        try {
            for (int i = 0; i < sockets.length; i++) {
                sockets[i] = new Socket();
                assertTrue(pool.submit(sockets[i], () -> {
                    running.countDown();
                    try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }));
            }
            assertTrue(running.await(5, TimeUnit.SECONDS));
            Socket overflow = new Socket();
            assertFalse(pool.submit(overflow, () -> {}));
            assertTrue(overflow.isClosed());
        } finally { pool.close(); release.countDown(); }
        for (Socket socket : sockets) assertTrue(socket.isClosed());
        Socket late = new Socket();
        assertFalse(pool.submit(late, () -> {}));
        assertTrue(late.isClosed());
    }
}
