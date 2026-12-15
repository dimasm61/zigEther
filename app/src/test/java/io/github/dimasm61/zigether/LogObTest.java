package io.github.dimasm61.zigether;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * LOG-3/LOG-6/LOG-7: the masking rules, the "must not change" set and the
 * marker discipline. The rules were prototyped on a real log excerpt from an
 * Android 16 phone (889 lines, 111 changed, no address left); the excerpt
 * itself stays out of the public tree - it carries a real hub address.
 */
public class LogObTest {

    /** The owner's own examples, character for character. */
    @Test
    public void ownerExamples() {
        assertEquals("123.##.##.##", LogOb.mask("123.112.6.99"));
        assertEquals("server=***:*** hub=*** user=***",
                LogOb.mask("server=kedr.sknt.ru:33457 hub=home8 user=tv"));
        assertEquals("AUTH_FAILED (login/password/hub) - hub ***, user ***, auth: password"
                        + " - check the hub name, the user and its auth type",
                LogOb.mask("AUTH_FAILED (login/password/hub) - hub home8, user tv,"
                        + " auth: password - check the hub name, the user and its auth type"));
        assertEquals("TLS: TCP connect to 192.##.##.##:33*** failed",
                LogOb.mask("TLS: TCP connect to 192.168.5.2:33457 failed"));
        assertEquals("TLS: TCP connect to 192.##.##.##:*** failed",
                LogOb.mask("TLS: TCP connect to 192.168.5.2:443 failed"));
        assertEquals("mac: stable **:**:**:**:**:**", LogOb.mask("mac: stable 4E:F2:AD:50:BC:90"));
    }

    @Test
    public void ipv6KeepsTheFirstGroup() {
        assertEquals("2a02:****", LogOb.mask("2a02:6b8::2:242"));
        assertEquals("2a02:****", LogOb.mask("[2a02:6b8::2:242]:443"));
    }

    /** LOG-6: a report that lost its frames is worthless. */
    @Test
    public void lookalikesSurvive() {
        String[] keep = {
                "at android.widget.TextView.onEditorAction(TextView.java:8406)",
                "at android.os.Handler.handleCallback(Handler.java:1027)",
                "at com.android.internal.inputmethod.EditableInputConnection"
                        + ".performEditorAction(EditableInputConnection.java:188)",
                "java.lang.IllegalStateException: focus search returned a view that wasn't"
                        + " able to take focus!",
                "io.github.dimasm61.zigether.MainActivity",
                "12-05 19:20:14.636 I/SeVpnService: connect: id=p1",
                "error.ConnectionRefused",
                "state=CONNECTED rc=-4 CONN_FAILED",
                "libsoftether 0.3.15",
                "dns=<auto>",
                "name=profile-1",
                "user=false",
                "(server unreachable?)",
                "check the hub name, the user and its auth type",
                "MethodAndArgsCaller.run(",
                "softether.log",
        };
        for (String line : keep) {
            assertEquals("must not change: " + line, line, LogOb.mask(line));
        }
        // the engine frame keeps its Zig error name, only the address goes
        assertEquals("L0 TLS: TCP connect to 192.##.##.##:33*** failed: error.ConnectionRefused",
                LogOb.mask("L0 TLS: TCP connect to 192.168.5.2:33457 failed:"
                        + " error.ConnectionRefused"));
    }

    /** Masking twice must be a no-op, or the port disappears (LOG-3). */
    @Test
    public void idempotent() {
        String[] once = {
                "123.##.##.##",
                "server=***:***",
                "mac: stable **:**:**:**:**:**",
                "hub ***, user ***",
                "192.##.##.##:33***",
                "2a02:****",
        };
        for (String line : once) {
            assertEquals(line, LogOb.mask(line));
        }
    }

    /** LOG-7: the marker is stripped, the body is masked, the tail is kept. */
    @Test
    public void markedLineIsMasked() {
        assertEquals("12-05 19:20:14.636 L0 TLS: TCP connect to 192.##.##.##:33*** failed",
                LogOb.maskLine("@> 12-05 19:20:14.636 L0 TLS: TCP connect to"
                        + " 192.168.5.2:33457 failed"));
        assertTrue(LogOb.isMarked("@> 12-05 19:20:14.636 I/SeVpnService: x"));
        assertFalse(LogOb.isMarked("12-05 19:20:14.636 I/SeVpnService: x"));
        assertEquals("12-05 19:20:14.636 I/SeVpnService: x",
                LogOb.stripMark("@> 12-05 19:20:14.636 I/SeVpnService: x"));
    }

    /** A marked line that still looks like a leak is withheld, not shipped. */
    @Test
    public void brokenMarkedLineIsWithheld() {
        assertTrue(LogOb.leaks("@> 12-05 19:20:14.636 L0 TLS: 1.2.3.4 failed"));
        assertEquals("12-05 19:20:14.636 L0 TLS: " + LogOb.WITHHELD,
                LogOb.withhold("12-05 19:20:14.636 L0 TLS: 1.2.3.4 failed"));
        assertEquals(LogOb.WITHHELD, LogOb.withhold("1.2.3.4"));
    }

    /** A marked line is only withheld when masking really failed. */
    @Test
    public void normalMarkedLineIsNotWithheld() {
        String out = LogOb.maskLine("@> 12-05 19:20:14.636 L0 DHCP: assigned 10.10.8.93");
        assertEquals("12-05 19:20:14.636 L0 DHCP: assigned 10.##.##.##", out);
    }

    /** LOG-7: what the debug build watches for. */
    @Test
    public void sensitiveDetection() {
        assertTrue(LogOb.looksSensitive("connect: server=kedr.sknt.ru:33457 hub=home8"));
        assertTrue(LogOb.looksSensitive("TLS: TCP connect to 192.168.5.2:33457 failed"));
        assertFalse(LogOb.looksSensitive("state=CONNECTED :: Connected to the hub"));
        assertFalse(LogOb.looksSensitive("at android.os.Handler.handleCallback(Handler.java:1027)"));
    }

    /** LOG-3 extension: the MCP session key is a credential, not a diagnostic. */
    @Test
    public void sessionKeyIsMasked() {
        assertEquals("window open for 5 min, key ***, paired to 192.##.##.##,"
                        + " url http://192.##.##.##:9***/mcp",
                LogOb.mask("window open for 5 min, key ixcd4pbpzu4v, paired to 192.168.5.52,"
                        + " url http://192.168.5.187:9701/mcp"));
    }

    /** Nothing that looks like an address survives a real-shaped line. */
    @Test
    public void noLeakOnRealShape() {
        String[] leaky = {
                "connect: name=profile-1 server=kedr.sknt.ru:33457 hub=home8 user=tv pass=***"
                        + " mac=stable(4E:F2:AD:50:BC:90)",
                "DHCP: addr=10.10.8.93 mask=255.255.255.0 gw=10.10.8.1 dns=10.10.8.1",
                "Server: 89.127.195.35:5559 reached",
                "static ip=192.168.5.2/24 gw=192.168.5.1",
        };
        for (String line : leaky) {
            assertFalse("still leaking: " + LogOb.mask(line), LogOb.leaks(LogOb.mask(line)));
        }
    }
}
