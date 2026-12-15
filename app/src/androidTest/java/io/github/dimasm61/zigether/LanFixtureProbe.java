package io.github.dimasm61.zigether;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.Properties;

/** Real hub probe. Credentials are supplied in the disposable package's private files. */
final class LanFixtureProbe {
    static void run(Context c, Bundle out) throws Exception {
        if (!c.getPackageName().endsWith(".reaudit")) throw new IllegalStateException("bench package required");
        Properties f = new Properties();
        try (InputStream in = c.openFileInput("lan-fixture.properties")) { f.load(in); }

        AppPrefs.ensureInit(c); Profile p = Profiles.active(c);
        p.server=f.getProperty("host"); p.port=Integer.parseInt(f.getProperty("port")); p.hub=f.getProperty("hub"); p.user=f.getProperty("user"); p.password=f.getProperty("password");
        p.authMode=Profile.AUTH_PASSWORD; p.ipMode=Profile.IP_DHCP; p.reconnect=false;
        p.tlsMode=Integer.parseInt(f.getProperty("tlsMode")); p.tlsPin=f.getProperty("pin", "");
        p.routingMode=Profile.ROUTE_ONLY; p.include4=f.getProperty("payloadIp")+"/32";
        if (!Profiles.save(c,p)) throw new IOException("profile not saved");
        if (android.net.VpnService.prepare(c)!=null) throw new IOException("VPN consent required");
        try {
            c.startService(SeVpnService.connectIntent(c,p.id,Profiles.revision(c,p.id),null));
            long until=SystemClock.elapsedRealtime()+55000;
            while (SystemClock.elapsedRealtime()<until && SeVpnService.sState!=SeVpnService.STATE_CONNECTED && SeVpnService.sState!=SeVpnService.STATE_ERROR) SystemClock.sleep(100);
            if (SeVpnService.sState!=SeVpnService.STATE_CONNECTED) throw new IOException("VPN: "+SeVpnService.sDetail);
            HttpURLConnection h=(HttpURLConnection)new URL("http://"+f.getProperty("payloadIp")+":8080/probe").openConnection(Proxy.NO_PROXY);
            h.setConnectTimeout(6000);h.setReadTimeout(12000); long size=0; MessageDigest hash=MessageDigest.getInstance("SHA-256");
            try (InputStream in=h.getInputStream()) { byte[] buf=new byte[16384];int n;while ((n=in.read(buf))!=-1) {size+=n;hash.update(buf,0,n);} } finally { h.disconnect(); }
            StringBuilder hex=new StringBuilder();for(byte v:hash.digest()) hex.append(String.format(java.util.Locale.US,"%02x",v&255));
            if(size!=1048576 || !hex.toString().equals(f.getProperty("sha256")))throw new IOException("payload mismatch");
            out.putString("lan", "CONNECTED, mode="+p.tlsMode+", ip="+SeVpnService.sIp+", bytes="+size+", sha256="+hex);
        } finally {
            c.startService(new Intent(c,SeVpnService.class).setAction(SeVpnService.ACTION_DISCONNECT));
            long end=SystemClock.elapsedRealtime()+5000;while(SeVpnService.sState!=SeVpnService.STATE_IDLE && SystemClock.elapsedRealtime()<end) SystemClock.sleep(100);
        }
    }
}
