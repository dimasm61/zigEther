package io.github.dimasm61.zigether;

import android.annotation.TargetApi;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.Icon;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

/**
 * Quick Settings tile (QSW-1..QSW-4). Modern flavor only, API 24+: the class
 * lives in the modern source set, so it never reaches the legacy (API 17)
 * build and no runtime guard can be bypassed — everything here is TileService
 * API.
 *
 * <p>The tile has no own idea of "connected" (QSW-8): it repaints from the
 * static snapshot of {@link SeVpnService}. Updates come two ways: the
 * service's {@code ACTION_STATE_CHANGED} broadcast, and a 500 ms poll while
 * the shade is open — some SystemUI builds drop the listening callbacks of
 * background tiles, so the tile also polls (QSW-3). The poll only touches the
 * tile when the rendered state really changed.
 */
@TargetApi(24)
public class SeTileService extends TileService {

    private static final long POLL_MS = 500;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mPoll = new Runnable() {
        @Override
        public void run() {
            if (!mListening) {
                return;
            }
            refreshTile();
            mHandler.postDelayed(this, POLL_MS);
        }
    };
    private BroadcastReceiver mStateReceiver;
    private boolean mListening;
    /** Last rendered snapshot; the poll only updates the tile on a change. */
    private int mLastState = -1;
    private String mLastName = null;

    // ------------------------------------------------------------------ life

    @Override
    public void onStartListening() {
        mListening = true;
        mLastState = -1;
        mLastName = null;
        registerStateReceiver();
        refreshTile();
        mHandler.postDelayed(mPoll, POLL_MS);
    }

    @Override
    public void onStopListening() {
        mListening = false;
        mHandler.removeCallbacks(mPoll);
        unregisterStateReceiver();
    }

    @Override
    public void onTileAdded() {
        refreshTile();
    }

    /** A tap: disconnect a busy tunnel, otherwise connect the active profile. */
    @Override
    public void onClick() {
        if (SeVpnService.busy()) {
            startVpn(new Intent(this, SeVpnService.class).setAction(SeVpnService.ACTION_DISCONNECT));
            return;
        }
        Context ctx = getApplicationContext();
        Profile p = Profiles.load(ctx, Profiles.activeId(ctx));
        String missing = missingFields(ctx, p);
        if (!missing.isEmpty()) {
            // no quiet failure (QSW-4): say what is empty, then open the form
            Toast.makeText(ctx, ctx.getString(R.string.qs_profile_incomplete, missing),
                    Toast.LENGTH_LONG).show();
            openApp();
            return;
        }
        if (VpnService.prepare(this) != null) {
            // consent was never given: MainActivity runs the same check and
            // shows the system dialog, nothing a tile can do on its own
            openApp();
            return;
        }
        startVpn(SeVpnService.connectIntent(ctx, p.id, p.storedRevision, null));
    }

    // ---------------------------------------------------------------- render

    /** Repaints the tile from the snapshot; skipped when nothing changed. */
    private void refreshTile() {
        Tile t = getQsTile();
        if (t == null) {
            return;
        }
        int st = SeVpnService.sState;
        boolean up = st == SeVpnService.STATE_CONNECTED
                || st == SeVpnService.STATE_CONNECTING
                || st == SeVpnService.STATE_RECONNECTING;

        // label: the live profile while a tunnel is busy, else the active one
        String name = up && !SeVpnService.sProfileName.isEmpty()
                ? SeVpnService.sProfileName
                : Profiles.active(getApplicationContext()).name;
        String label = (name == null || name.isEmpty())
                ? getString(R.string.app_name) : name;

        if (st == mLastState && label.equals(mLastName)) {
            return;
        }
        mLastState = st;
        mLastName = label;

        int iconRes = st == SeVpnService.STATE_CONNECTED
                ? R.drawable.ic_tile_connected
                : (up ? R.drawable.ic_tile_connecting
                : R.drawable.ic_tile_disconnected);

        t.setLabel(label);
        t.setIcon(Icon.createWithResource(this, iconRes));
        t.setContentDescription(label);
        t.updateTile();
    }

    // --------------------------------------------------------------- helpers

    /** QSW-4: name the empty fields instead of a silent no-op. */
    private static String missingFields(Context ctx, Profile p) {
        StringBuilder sb = new StringBuilder();
        if (p.server == null || p.server.trim().isEmpty()) {
            sb.append(ctx.getString(R.string.qs_missing_server));
        }
        if (p.authMode == Profile.AUTH_PASSWORD
                && (p.user == null || p.user.trim().isEmpty())) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(ctx.getString(R.string.qs_missing_login));
        }
        return sb.toString();
    }

    private void startVpn(Intent svc) {
        Context ctx = getApplicationContext();
        try {
            // targetSdk 26+: a fresh tunnel needs startForegroundService;
            // the service posts its notification before it does anything else
            if (Build.VERSION.SDK_INT >= 26
                    && SeVpnService.ACTION_CONNECT.equals(svc.getAction())) {
                ctx.startForegroundService(svc);
            } else {
                ctx.startService(svc);
            }
        } catch (Exception ignored) {
            // next state broadcast repaints the tile anyway
        }
    }

    /** QSW-1: open the form; works while the shade is locked, too. */
    private void openApp() {
        if (isLocked()) {
            unlockAndRun(new Runnable() {
                @Override
                public void run() {
                    launch();
                }
            });
            return;
        }
        launch();
    }

    private void launch() {
        Intent i = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE));
            } else {
                // The PendingIntent overload does not exist until API 34.
                //noinspection StartActivityAndCollapseDeprecated
                startActivityAndCollapse(i);
            }
        } catch (RuntimeException e) {
            LogSink.w("SeTile", "cannot open activity: " + e);
        }
    }

    private void registerStateReceiver() {
        if (mStateReceiver != null) {
            return;
        }
        mStateReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                if (SeVpnService.ACTION_STATE_CHANGED.equals(
                        intent != null ? intent.getAction() : null)) {
                    refreshTile();
                }
            }
        };
        IntentFilter f = new IntentFilter(SeVpnService.ACTION_STATE_CHANGED);
        // targetSdk 34: non-system broadcasts need an explicit export flag on
        // Android 13+; the broadcast is package-local, so NOT_EXPORTED is right
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(mStateReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            // Before NOT_EXPORTED existed, require a sender signed with our key.
            //noinspection UnspecifiedRegisterReceiverFlag
            registerReceiver(mStateReceiver, f, getPackageName() + ".permission.TILE_STATE", null);
        }
    }

    private void unregisterStateReceiver() {
        if (mStateReceiver == null) {
            return;
        }
        try {
            unregisterReceiver(mStateReceiver);
        } catch (Exception ignored) {
        }
        mStateReceiver = null;
    }
}
