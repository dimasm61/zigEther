package io.github.dimasm61.zigether;

import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class RemoteProfilePolicyTest {
    final Profile p = new Profile();
    final Map<String,String> f = new HashMap<>();
    @Test public void passwordOptInNeverEnablesPem() {
        f.put("password", "sample");
        assertNotNull(RemoteProfilePolicy.check(p, f, false));
        assertNull(RemoteProfilePolicy.check(p, f, true));
        for (String field : new String[]{"certPem", "keyPem"}) {
            f.put(field, "sample"); assertNotNull(RemoteProfilePolicy.check(p, f, true)); f.remove(field);
        }
    }
    @Test public void savedCredentialsCannotBeRedirected() {
        p.keyPath = "stored"; p.server = "original.invalid";
        for (String field : new String[]{"server", "port", "hub", "user", "tlsMode", "tlsPin", "authMode"}) {
            f.clear(); f.put(field,"changed"); assertNotNull(field, RemoteProfilePolicy.check(p, f, true));
        }
        f.clear(); f.put("server",p.server); f.put("mtu","1400"); assertNull(RemoteProfilePolicy.check(p, f, false));
        p.keyPath=""; p.password="saved"; f.put("server", "changed"); assertNotNull(RemoteProfilePolicy.check(p, f, true));
        p.password=""; assertNull(RemoteProfilePolicy.check(p, f, false));
    }
}
