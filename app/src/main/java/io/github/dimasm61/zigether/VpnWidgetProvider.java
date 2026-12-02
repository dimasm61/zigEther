package io.github.dimasm61.zigether;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.widget.RemoteViews;

/**
 * Home-screen widget (QSW-5..QSW-7, both flavors): a rounded card with the
 * state icon, the status text, the profile name and a toggle button.
 *
 * <p>It has no opinion about "connected" (QSW-8): every repaint reads the
 * static snapshot of {@link SeVpnService}, and the only trigger is that
 * service's {@code ACTION_STATE_CHANGED} broadcast plus the standard widget
 * update. {@code updatePeriodMillis} is 0 (QSW-6) — nothing wakes the device
 * on a timer. The toggle goes through the same service intent the UI uses
 * (QSW-9), with the same validity checks as the tile.
 */
public class VpnWidgetProvider extends AppWidgetProvider {

    /** Widget button tap -> handled in {@link #onReceive} (explicit, local). */
    static final String ACTION_WIDGET_TOGGLE =
            "io.github.dimasm61.zigether.action.WIDGET_TOGGLE";

    private static final int RC_TOGGLE = 1;
    private static final int RC_OPEN = 2;

    @Override
    public void onUpdate(Context ctx, AppWidgetManager mgr, int[] ids) {
        pushAll(ctx);
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        super.onReceive(ctx, intent);
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_WIDGET_TOGGLE.equals(action)) {
            toggle(ctx);
            return;
        }
        if (SeVpnService.ACTION_STATE_CHANGED.equals(action)
                || AppWidgetManager.ACTION_APPWIDGET_UPDATE.equals(action)) {
            pushAll(ctx);
        }
    }

    // --------------------------------------------------------------- actions

    /**
     * The button: disconnect when a tunnel is busy, otherwise connect the
     * active profile. An incomplete profile or a missing VPN consent opens
     * the app instead of failing quietly (QSW-4/QSW-9).
     */
    private static void toggle(Context ctx) {
        int st = SeVpnService.sState;
        if (SeVpnService.busy()) {
            startVpnService(ctx, SeVpnService.ACTION_DISCONNECT);
            return;
        }
        Profile p = Profiles.load(ctx, Profiles.activeId(ctx));
        if (p.server == null || p.server.trim().isEmpty()) {
            openApp(ctx);
            return;
        }
        if (VpnService.prepare(ctx) != null) {
            // consent dialog cannot be shown from a receiver; MainActivity
            // runs the same check and asks the user
            openApp(ctx);
            return;
        }
        SeVpnService.sProfileId = p.id;
        startVpnService(ctx, SeVpnService.ACTION_CONNECT);
    }

    /**
     * targetSdk 26+: a background startService() throws, so a fresh tunnel is
     * brought up with startForegroundService (the service posts its
     * notification right away, see onStartCommand). Disconnect goes to the
     * already-running foreground service with a plain start.
     */
    private static void startVpnService(Context ctx, String action) {
        Intent svc = new Intent(ctx, SeVpnService.class).setAction(action);
        try {
            if (Build.VERSION.SDK_INT >= 26 && SeVpnService.ACTION_CONNECT.equals(action)) {
                ctx.startForegroundService(svc);
            } else {
                ctx.startService(svc);
            }
        } catch (Exception ignored) {
            // launcher-side edge case; the tile/widget repaint from the next
            // state broadcast anyway
        }
    }

    private static void openApp(Context ctx) {
        Intent i = new Intent(ctx, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ctx.startActivity(i);
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- render

    /** Repaints every placed widget from the service snapshot. */
    static void pushAll(Context ctx) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        if (mgr == null) {
            return;
        }
        int[] ids = mgr.getAppWidgetIds(
                new ComponentName(ctx, VpnWidgetProvider.class));
        if (ids == null || ids.length == 0) {
            return;
        }
        mgr.updateAppWidget(ids, buildViews(ctx));
    }

    /** One card, straight from the snapshot — no cached state of its own. */
    private static RemoteViews buildViews(Context ctx) {
        int st = SeVpnService.sState;
        boolean up = st == SeVpnService.STATE_CONNECTED
                || st == SeVpnService.STATE_CONNECTING
                || st == SeVpnService.STATE_RECONNECTING;

        int statusRes;
        int colorRes;
        switch (st) {
            case SeVpnService.STATE_CONNECTED:
                statusRes = R.string.status_connected_short;
                colorRes = R.color.accent;
                break;
            case SeVpnService.STATE_CONNECTING:
            case SeVpnService.STATE_RECONNECTING:
            case SeVpnService.STATE_DISCONNECTING:
                // no dedicated DISCONNECTING short string: it is a brief
                // in-transit state, CONNECTING reads fine (existing key, QSW-10)
                statusRes = st == SeVpnService.STATE_RECONNECTING
                        ? R.string.status_reconnecting_short
                        : R.string.status_connecting_short;
                colorRes = R.color.accent_pressed;
                break;
            case SeVpnService.STATE_ERROR:
                statusRes = R.string.status_error_short;
                colorRes = R.color.text_disabled;
                break;
            default:
                statusRes = R.string.status_disconnected_short;
                colorRes = R.color.text_disabled;
                break;
        }

        // profile line: the live tunnel's profile while it is up, otherwise
        // the one the tile/button would act on
        String profileId = up && !SeVpnService.sProfileId.isEmpty()
                ? SeVpnService.sProfileId : Profiles.activeId(ctx);
        Profile p = Profiles.load(ctx, profileId);
        String name = up && !SeVpnService.sProfileName.isEmpty()
                ? SeVpnService.sProfileName
                : (p.name == null || p.name.isEmpty()
                ? ctx.getString(R.string.app_name) : p.name);

        RemoteViews rv = new RemoteViews(ctx.getPackageName(), R.layout.widget_vpn);
        int color = color(ctx, colorRes);
        rv.setInt(R.id.widget_icon, "setColorFilter", color);
        rv.setTextColor(R.id.widget_status, color);
        rv.setTextViewText(R.id.widget_status, ctx.getString(statusRes));
        rv.setTextViewText(R.id.widget_profile, name);
        rv.setTextViewText(R.id.widget_toggle, ctx.getString(up
                ? R.string.action_disconnect : R.string.action_connect));

        // body -> the app; button -> the same service intent the UI uses
        rv.setOnClickPendingIntent(R.id.widget_body, openPending(ctx));
        Intent toggle = new Intent(ctx, VpnWidgetProvider.class)
                .setAction(ACTION_WIDGET_TOGGLE);
        rv.setOnClickPendingIntent(R.id.widget_toggle, PendingIntent.getBroadcast(
                ctx, RC_TOGGLE, toggle, piFlags()));
        return rv;
    }

    private static PendingIntent openPending(Context ctx) {
        Intent i = new Intent(ctx, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(ctx, RC_OPEN, i, piFlags());
    }

    /** targetSdk 31+: every PendingIntent must state its mutability. */
    private static int piFlags() {
        return Build.VERSION.SDK_INT >= 23
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
    }

    @SuppressWarnings("deprecation")
    private static int color(Context c, int res) {
        if (Build.VERSION.SDK_INT >= 23) {
            return c.getColor(res);
        }
        return c.getResources().getColor(res);
    }
}
