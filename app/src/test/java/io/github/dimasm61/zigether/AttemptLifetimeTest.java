package io.github.dimasm61.zigether;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class AttemptLifetimeTest {
    @Test public void revokeDuringStalledConnectCannotFreeItsHandle() {
        List<String> events = new ArrayList<>();
        AttemptLifetime a = new AttemptLifetime(() -> events.add("destroy"), () -> events.add("next"));
        assertTrue(a.acquire());
        assertTrue(a.enterConnect());
        assertTrue(a.retire());                 // watchdog claims the stop lease
        assertFalse(a.retire());                // revoke arrives before requestStop
        assertFalse(a.acquire());               // ticker cannot enter JNI
        assertTrue(events.isEmpty());
        a.stopped();                            // stop signal delivered, no tun exists
        assertEquals(Arrays.asList("next"), events);
        assertFalse(a.leaveConnect());          // late return after next CONNECTED
        a.release();
        assertEquals(Arrays.asList("next", "destroy"), events);
    }

    @Test public void retryWaitsForLoopAndTickerThenRunsOnce() {
        List<String> events = new ArrayList<>();
        AttemptLifetime a = new AttemptLifetime(() -> events.add("destroy"), () -> events.add("retry"));
        assertTrue(a.acquire()); assertTrue(a.acquire());
        assertTrue(a.retire()); a.stopped();
        a.release(); assertTrue(events.isEmpty());
        a.release(); assertEquals(Arrays.asList("destroy", "retry"), events);
    }
}
