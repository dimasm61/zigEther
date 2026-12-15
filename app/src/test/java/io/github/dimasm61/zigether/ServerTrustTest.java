package io.github.dimasm61.zigether;

import org.junit.Test;
import static org.junit.Assert.*;

public class ServerTrustTest {
    private static final String PIN = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    @Test public void newProfileRequiresVerification() { assertEquals(Profile.TLS_VERIFY, new Profile().tlsMode); }
    @Test public void fingerprintIsExactlyOneDigest() {
        assertEquals(PIN, ServerTrust.pin(PIN));
        assertEquals(PIN, ServerTrust.pin(PIN.replaceAll("(..)(?!$)", "$1:")));
        for (String invalid : new String[]{null, "", PIN + "!", ":" + PIN, PIN.substring(1), PIN + "00"})
            assertNull(ServerTrust.pin(invalid));
    }
    @Test public void strictPolicyCannotDowngrade() {
        ServerTrust.Engine old = new ServerTrust.Engine() {
            public boolean none() { return true; }
            public boolean strict(String host, String ca, String pin) { return false; }
        };
        assertFalse(ServerTrust.apply(Profile.TLS_VERIFY, "hub.test", "ca", "", old));
        assertFalse(ServerTrust.apply(Profile.TLS_PIN, "hub.test", "", PIN, old));
        assertTrue(ServerTrust.apply(Profile.TLS_NONE, "hub.test", "", "", old));
    }
    @Test public void invalidPolicyDoesNotReachEngine() {
        ServerTrust.Engine trap = new ServerTrust.Engine() {
            public boolean none() { throw new AssertionError(); }
            public boolean strict(String h,String c,String p) { throw new AssertionError(); }
        };
        assertFalse(ServerTrust.apply(Profile.TLS_VERIFY, "hub.test", "", "", trap));
        assertFalse(ServerTrust.apply(Profile.TLS_PIN, "hub.test", "", "", trap));
        assertFalse(ServerTrust.apply(99, "hub.test", "ca", PIN, trap));
    }
}
