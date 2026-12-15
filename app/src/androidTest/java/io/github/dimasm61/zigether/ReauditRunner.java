package io.github.dimasm61.zigether;

import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.*;
import java.net.*;

/** On-device smoke against the actual store, private files and pinned engine.
 * Requires a disposable build with applicationIdSuffix '.reaudit'. */
public final class ReauditRunner extends Instrumentation {
    private boolean lanFixture;
    @Override public void onCreate(Bundle args) { super.onCreate(args); lanFixture=args!=null && "true".equals(args.getString("lan")); start(); }
    private static void check(boolean ok, String step) { if (!ok) throw new AssertionError(step); }
    @Override public void onStart() {
        Bundle out = new Bundle(); Context c = getTargetContext();
        try {
            check(c.getPackageName().endsWith(".reaudit"), "dedicated test package required");
            if (lanFixture) { LanFixtureProbe.run(c,out); finish(-1,out); return; }
            AppPrefs.ensureInit(c);
            Profile a = Profiles.active(c);
            a.server = "127.0.0.1"; a.hub = "fixture"; a.tlsMode = Profile.TLS_VERIFY;
            a.reconnect = true;
            File original = PemFiles.stage(c.getCacheDir(), new ByteArrayInputStream(new byte[]{37}));
            check(Profiles.commitDraft(c,a,Profiles.revision(c,a.id),original,null), "publish draft");
            a = Profiles.load(c,a.id);
            long rev = Profiles.revision(c,a.id);
            File cancel = PemFiles.stage(c.getCacheDir(), new ByteArrayInputStream(new byte[]{42}));
            check(cancel.delete(), "discard draft");
            Profile copy = Profiles.duplicate(c,a.id);
            check(copy != null && a.server.equals(copy.server) && a.hub.equals(copy.hub)
                    && !a.certPath.equals(copy.certPath), "independent duplicate");
            Profiles.delete(c,copy.id);
            try (FileInputStream in = new FileInputStream(a.certPath)) { check(in.read()==37 && in.read()==-1,"original bytes"); }
            check(Profiles.saveIfCurrent(c,a,rev),"current revision");
            check(!Profiles.saveIfCurrent(c,a,rev),"stale revision refused");
            out.putString("profiles","PASS: commit/cancel bytes, duplicate/delete, stale write");
            check(!SeNative.supportsTlsTrust(), "this fixture expects the pinned pre-trust engine");
            try (ServerSocket listener = new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))) {
                a.port = listener.getLocalPort(); check(Profiles.save(c,a),"save local endpoint");
                c.startService(SeVpnService.connectIntent(c,a.id,Profiles.revision(c,a.id),null));
                long end = SystemClock.elapsedRealtime()+10000;
                while (SeVpnService.sState!=SeVpnService.STATE_ERROR && SystemClock.elapsedRealtime()<end) SystemClock.sleep(50);
                check(SeVpnService.sState==SeVpnService.STATE_ERROR && LocaleHelper.wrapCurrent(c).getString(R.string.tls_policy_failed).equals(SeVpnService.sDetail),"strict terminal reason: "+SeVpnService.sDetail);
                listener.setSoTimeout(1000);
                try (Socket unexpected=listener.accept()) { throw new AssertionError("network activity before trust"); }
                catch (SocketTimeoutException expected) { }
                check(SeVpnService.sState==SeVpnService.STATE_ERROR,"terminal state");
                out.putString("trust","PASS: strict unsupported, terminal refusal, zero TCP accepts");
            }
            // Exercise a real connect worker without a hub or any credentials.
            // Closing a loopback socket during TLS simulates a transport failure.
            Profile other = Profiles.create(c);
            check(other != null, "create switch target");
            other.server = "127.0.0.1"; other.tlsMode = Profile.TLS_VERIFY;
            check(Profiles.save(c,other),"save switch target");
            try (ServerSocket listener = new ServerSocket(0,4,InetAddress.getByName("127.0.0.1"))) {
                listener.setSoTimeout(25000);
                a.port = listener.getLocalPort(); a.tlsMode = Profile.TLS_NONE;
                a.authMode = Profile.AUTH_ANONYMOUS; a.user="fixture"; a.reconnect=true;
                check(Profiles.save(c,a),"save compatible fixture");
                c.startService(SeVpnService.connectIntent(c,a.id,Profiles.revision(c,a.id),null));
                try (Socket first=listener.accept()) { }
                try (Socket second=listener.accept()) {
                    check(a.id.equals(SeVpnService.profileId()),"retry owner");
                    long revB = Profiles.revision(c,other.id);
                    c.startService(SeVpnService.connectIntent(c,other.id,revB,null));
                    SystemClock.sleep(350);
                    check(a.id.equals(SeVpnService.profileId()),"unconfirmed switch");
                    c.startService(SeVpnService.connectIntent(c,other.id,revB,a.id));
                }
                long end = SystemClock.elapsedRealtime()+15000;
                while (SeVpnService.sState!=SeVpnService.STATE_ERROR && SystemClock.elapsedRealtime()<end) SystemClock.sleep(50);
                check(SeVpnService.sState==SeVpnService.STATE_ERROR && SeVpnService.profileId().isEmpty()
                    && LocaleHelper.wrapCurrent(c).getString(R.string.tls_policy_failed).equals(SeVpnService.sDetail),"switch failure: "+SeVpnService.sDetail);
                out.putString("lifecycle","PASS: two TCP accepts, conflicting command refused, confirmed switch to strict target, no live owner");
            } finally { Profiles.delete(c,other.id); }
            finish(-1,out);
        } catch(Throwable e) { out.putString("failure",android.util.Log.getStackTraceString(e)); finish(0,out); }
    }
}
