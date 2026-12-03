package io.github.dimasm61.zigether;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Pins down the dead-channel detector.
 *
 * <p>The field case is flaky (one occurrence in three connections on the bench
 * and it needs a real hub to reproduce), so the thresholds, the guards and the
 * recovery budget are exercised here with a fake clock: a fixed 2 s ticker like
 * the service uses, and counters that either move (healthy) or stand still
 * (dead).
 */
public class DeadChannelWatchdogTest {

    private static final long WINDOW = 45000;
    private static final long COOLDOWN = 120000;
    private static final int MAX_HEALS = 2;
    private static final long TICK = 2000;

    private DeadChannelWatchdog watchdog() {
        return new DeadChannelWatchdog(WINDOW, COOLDOWN, MAX_HEALS);
    }

    /** Feeds the detector over {@code [fromMs, fromMs + ms]} (both ends included,
     *  so a threshold that lands exactly on the end is seen); returns the last
     *  action that was not NONE — a HEAL re-bases the counters, so a later
     *  sample in the same window would report NONE again. */
    private int run(DeadChannelWatchdog w, long fromMs, long ms, boolean connected, Rx rx) {
        int last = DeadChannelWatchdog.NONE;
        long t = fromMs;
        while (true) {
            int act = w.observe(t, connected, rx.at(t));
            if (act != DeadChannelWatchdog.NONE) {
                last = act;
            }
            if (t >= fromMs + ms) {
                return last;
            }
            t = Math.min(t + TICK, fromMs + ms);
        }
    }

    /** Receive counter under test: frozen at a value, or growing by {@code bps}. */
    private interface Rx {
        long at(long nowMs);
    }

    private static Rx frozen(final long value) {
        return new Rx() {
            @Override
            public long at(long nowMs) {
                return value;
            }
        };
    }

    private static Rx growing(final long start, final long bytesPerTick) {
        return new Rx() {
            @Override
            public long at(long nowMs) {
                return start + (nowMs / TICK) * bytesPerTick;
            }
        };
    }

    @Test
    public void healthyTrafficNeverHeals() {
        DeadChannelWatchdog w = watchdog();
        assertEquals(DeadChannelWatchdog.NONE, run(w, 0, 300000, true, growing(1000, 64)));
        assertEquals(0, w.heals());
    }

    @Test
    public void deadChannelHealsAfterWindow() {
        DeadChannelWatchdog w = watchdog();
        // 848 bytes is exactly what the Bravia showed while nothing came back.
        Rx dead = frozen(848);
        assertEquals(DeadChannelWatchdog.NONE, run(w, 0, WINDOW - TICK, true, dead));
        assertEquals(DeadChannelWatchdog.HEAL, run(w, WINDOW, TICK, true, dead));
        assertEquals(1, w.heals());
    }

    @Test
    public void neverArmsBeforeTheFirstInboundByte() {
        DeadChannelWatchdog w = watchdog();
        // DHCP still running / session never came up: no baseline to lose.
        assertEquals(DeadChannelWatchdog.NONE, run(w, 0, 300000, true, frozen(0)));
        assertEquals(0, w.heals());
    }

    @Test
    public void leavingConnectedRestartsTheWindow() {
        DeadChannelWatchdog w = watchdog();
        Rx dead = frozen(5000);
        assertEquals(DeadChannelWatchdog.NONE, run(w, 0, WINDOW - 2 * TICK, true, dead));
        // a reconnect in between: the next session gets its own baseline
        run(w, WINDOW, TICK, false, dead);
        assertEquals(DeadChannelWatchdog.NONE, run(w, WINDOW + TICK, TICK, true, dead));
        assertEquals(DeadChannelWatchdog.NONE, run(w, WINDOW + 2 * TICK, WINDOW - 2 * TICK, true, dead));
        assertEquals(DeadChannelWatchdog.HEAL, run(w, 2 * WINDOW + 2 * TICK, TICK, true, dead));
    }

    @Test
    public void cooldownKeepsTheSecondRecoveryApart() {
        DeadChannelWatchdog w = watchdog();
        Rx dead = frozen(2000);
        long healAt = WINDOW;
        assertEquals(DeadChannelWatchdog.HEAL, run(w, 0, healAt, true, dead));
        // new session, still dead: inside the cooldown nothing happens
        run(w, healAt + TICK, TICK, false, dead);
        assertEquals(DeadChannelWatchdog.NONE,
                run(w, healAt + 2 * TICK, WINDOW, true, dead));
        // cooldown over -> the budget is still one heal, so it fires
        assertEquals(DeadChannelWatchdog.HEAL,
                run(w, healAt + COOLDOWN, TICK, true, dead));
        assertEquals(2, w.heals());
    }

    @Test
    public void givesUpAfterTheBudget() {
        DeadChannelWatchdog w = watchdog();
        Rx dead = frozen(4000);
        assertEquals(DeadChannelWatchdog.HEAL, run(w, 0, WINDOW, true, dead));
        long second = WINDOW + COOLDOWN;
        assertEquals(DeadChannelWatchdog.HEAL, run(w, second, WINDOW, true, dead));
        // third dead streak: no more reconnects, report it
        assertEquals(DeadChannelWatchdog.GIVE_UP,
                run(w, second + 2 * WINDOW, WINDOW, true, dead));
        assertEquals(2, w.heals());
    }

    @Test
    public void healthyWindowGivesTheBudgetBack() {
        DeadChannelWatchdog w = watchdog();
        assertEquals(DeadChannelWatchdog.HEAL, run(w, 0, WINDOW, true, frozen(1000)));
        // the recovery worked: inbound traffic flows for longer than the cooldown
        run(w, WINDOW + TICK, COOLDOWN, true, growing(20000, 64));
        assertEquals(0, w.heals());
        // and a new dead streak may be recovered again
        assertEquals(DeadChannelWatchdog.HEAL,
                run(w, 2 * WINDOW + COOLDOWN, WINDOW, true, frozen(21000)));
    }

    @Test
    public void userActionClearsTheBudget() {
        DeadChannelWatchdog w = watchdog();
        assertEquals(DeadChannelWatchdog.HEAL, run(w, 0, WINDOW, true, frozen(700)));
        w.reset();
        assertEquals(0, w.heals());
        assertEquals(DeadChannelWatchdog.HEAL, run(w, WINDOW + COOLDOWN, WINDOW, true, frozen(700)));
    }

    @Test
    public void counterGoingBackwardsRebases() {
        DeadChannelWatchdog w = watchdog();
        assertEquals(DeadChannelWatchdog.NONE, run(w, 0, WINDOW - TICK, true, frozen(9000)));
        // a replaced tun fd / a new session restarts the receive counter
        assertEquals(DeadChannelWatchdog.NONE, run(w, WINDOW, WINDOW - TICK, true, frozen(120)));
        assertEquals(DeadChannelWatchdog.HEAL, run(w, 2 * WINDOW, TICK, true, frozen(120)));
    }

    @Test
    public void profileThresholdsAreHonoured() {
        // A profile may ask for a calmer watchdog: 60 s window, 300 s cooldown.
        DeadChannelWatchdog w = new DeadChannelWatchdog(60000, 300000, 3);
        Rx dead = frozen(1500);
        assertEquals(DeadChannelWatchdog.NONE, run(w, 0, 45000, true, dead));
        assertEquals(DeadChannelWatchdog.HEAL, run(w, 60000, TICK, true, dead));
        assertEquals(3, w.maxHeals());
        assertEquals(60000, w.windowMs());
        assertEquals(300000, w.cooldownMs());
    }

    @Test
    public void configureRetunesAndStartsAFreshStreak() {
        DeadChannelWatchdog w = watchdog();
        assertEquals(DeadChannelWatchdog.HEAL, run(w, 0, WINDOW, true, frozen(800)));
        assertEquals(1, w.heals());
        // the next connect carries another profile's numbers: fresh budget
        w.configure(20000, 60000, 1);
        assertEquals(0, w.heals());
        assertEquals(DeadChannelWatchdog.HEAL, run(w, WINDOW + TICK, 20000, true, frozen(900)));
        // budget of one is spent, so the next dead streak is reported, not healed
        assertEquals(DeadChannelWatchdog.GIVE_UP,
                run(w, 2 * WINDOW + 120000, 20000, true, frozen(900)));
    }

    /**
     * A reconnect with the same thresholds (what the heal itself does) must not
     * hand the budget back: otherwise every recovery would reset the counter and
     * the app would keep reconnecting forever instead of reporting the failure.
     */
    @Test
    public void reconnectWithSameThresholdsKeepsTheBudget() {
        DeadChannelWatchdog w = watchdog();
        assertEquals(DeadChannelWatchdog.HEAL, run(w, 0, WINDOW, true, frozen(3000)));
        assertEquals(1, w.heals());
        w.configure(WINDOW, COOLDOWN, MAX_HEALS);   // the reconnect: same profile
        assertEquals(1, w.heals());
        // second streak may still be healed...
        assertEquals(DeadChannelWatchdog.HEAL,
                run(w, WINDOW + COOLDOWN, WINDOW, true, frozen(3000)));
        w.configure(WINDOW, COOLDOWN, MAX_HEALS);
        // ...and the third is reported instead of healed again
        assertEquals(DeadChannelWatchdog.GIVE_UP,
                run(w, 2 * WINDOW + 2 * COOLDOWN, WINDOW, true, frozen(3000)));
    }
}
