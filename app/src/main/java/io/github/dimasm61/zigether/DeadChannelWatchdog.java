package io.github.dimasm61.zigether;

/**
 * Detects a tunnel that is up but carries nothing back.
 *
 * <p>The SoftEther client can sit in a session the hub no longer feeds: the UI
 * says CONNECTED with a DHCP address, the counters show our packets leaving and
 * not a single byte arriving, and nothing in the engine notices. A healthy
 * session always trickles inbound keepalives even while the user is idle (seen
 * on the bench: a few tens of bytes every second), so a receive counter that
 * does not move at all for {@code windowMs} is proof of a dead channel - there
 * is no "quiet but healthy" state that would look the same.
 *
 * <p>Recovery is what a manual Disconnect + Connect does: drop the client and
 * dial again. Two guards keep it from turning into a reconnect storm - a
 * cooldown between recoveries and a budget of recoveries per dead streak; when
 * the budget is gone the caller is told to give up and say so.
 *
 * <p>Plain Java on purpose: the field case is flaky (one occurrence in three
 * connections on the bench), so the thresholds and the guards are unit tested
 * with a fake clock instead of being reproduced on a device.
 */
final class DeadChannelWatchdog {

    /** Nothing to do. */
    static final int NONE = 0;
    /** Recover: the last inbound byte is older than the window. */
    static final int HEAL = 1;
    /** Recoveries did not stick: stop trying, the caller reports it. */
    static final int GIVE_UP = 2;

    private long windowMs;
    private long cooldownMs;
    private int maxHeals;

    /** Receive counter and time of the last inbound byte seen. */
    private long baseRx = -1;
    private long baseAt = 0;
    private long lastHealAt = 0;
    private int heals = 0;

    DeadChannelWatchdog(long windowMs, long cooldownMs, int maxHeals) {
        configure(windowMs, cooldownMs, maxHeals);
    }

    /**
     * Re-tunes the thresholds (they live in the profile: the same hub may need a
     * calmer watchdog than another). The recovery budget survives a reconnect
     * with the same numbers - otherwise every heal would hand the budget back
     * and the app would reconnect forever; a real change of the numbers starts a
     * fresh streak.
     */
    void configure(long windowMs, long cooldownMs, int maxHeals) {
        long w = Math.max(1, windowMs);
        long c = Math.max(0, cooldownMs);
        int m = Math.max(1, maxHeals);
        boolean changed = w != this.windowMs || c != this.cooldownMs || m != this.maxHeals;
        this.windowMs = w;
        this.cooldownMs = c;
        this.maxHeals = m;
        if (changed) {
            reset();
        } else {
            sessionLost();
        }
    }

    long windowMs() {
        return windowMs;
    }

    long cooldownMs() {
        return cooldownMs;
    }

    int maxHeals() {
        return maxHeals;
    }

    /** A user action (Connect or Disconnect): a fresh budget. */
    void reset() {
        baseRx = -1;
        baseAt = 0;
        lastHealAt = 0;
        heals = 0;
    }

    /** The session left CONNECTED: the next one starts from its own counters. */
    void sessionLost() {
        baseRx = -1;
        baseAt = 0;
    }

    /** Recoveries spent since the last healthy window; for the UI and metrics. */
    int heals() {
        return heals;
    }

    /**
     * One sample from the service ticker.
     *
     * @param nowMs     monotonic time, milliseconds
     * @param connected the service is in CONNECTED (tunnel up, address assigned)
     * @param rx        inbound bytes of the live session
     * @return {@link #NONE}, {@link #HEAL} or {@link #GIVE_UP}
     */
    int observe(long nowMs, boolean connected, long rx) {
        if (!connected) {
            sessionLost();
            return NONE;
        }
        // Nothing ever arrived (DHCP still running, or the session never came
        // up): there is no baseline to lose, so stay out of the way.
        if (rx <= 0) {
            baseRx = -1;
            baseAt = 0;
            return NONE;
        }
        // Counter went backwards (a replaced tun fd or a new session): re-base.
        if (baseRx < 0 || rx < baseRx) {
            baseRx = rx;
            baseAt = nowMs;
            return NONE;
        }
        if (rx != baseRx) {
            baseRx = rx;
            baseAt = nowMs;
            // The tunnel has been healthy for a full cooldown since the last
            // recovery: that recovery worked, so the budget comes back.
            if (lastHealAt != 0 && nowMs - lastHealAt >= cooldownMs) {
                lastHealAt = 0;
                heals = 0;
            }
            return NONE;
        }
        if (nowMs - baseAt < windowMs) {
            return NONE;
        }
        if (heals >= maxHeals) {
            return GIVE_UP;
        }
        if (lastHealAt != 0 && nowMs - lastHealAt < cooldownMs) {
            return NONE;
        }
        heals++;
        lastHealAt = nowMs;
        baseRx = -1;
        baseAt = 0;
        return HEAL;
    }
}
