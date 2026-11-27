package io.github.dimasm61.zigether;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;

/**
 * Autostart: after a TV reboot, reconnect if the client was connected when the
 * device went down and the user enabled autoconnect.
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            return;
        }
        LogSink.init(ctx);
        Profile p = Profile.load(ctx);
        LogSink.i("BootReceiver", "boot: wasConnected=" + p.wasConnected
                + " autoconnect=" + p.autoconnect);
        if (McpServer.atStart(ctx)) {
            try {
                McpServer.start(ctx);
            } catch (Exception e) {
                LogSink.e("BootReceiver", "MCP start failed", e);
            }
        }
        if (!p.wasConnected || !p.autoconnect) {
            return;
        }
        if (VpnService.prepare(ctx) != null) {
            // Consent dialog cannot be shown from a receiver; the user has to
            // open the app once after installing/revoking.
            LogSink.w("BootReceiver", "VPN permission missing, skipping autoconnect");
            return;
        }
        try {
            Intent svc = new Intent(ctx, SeVpnService.class)
                    .setAction(SeVpnService.ACTION_CONNECT);
            // targetSdk >= 26: a background startService() throws on Android 8+
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(svc);
            } else {
                ctx.startService(svc);
            }
        } catch (Exception e) {
            LogSink.e("BootReceiver", "startService failed", e);
        }
    }
}
