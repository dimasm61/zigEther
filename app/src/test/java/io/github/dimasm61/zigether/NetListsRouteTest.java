package io.github.dimasm61.zigether;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * A3: routes are handed to VpnService.Builder in network form.
 *
 * <p>From API 24 {@code LinkAddress} rejects host bits ("Bad address"), and the
 * service crash-looped on every reconnect because the fallback route was built
 * from the address the server assigned (192.0.2.37/24). These cases pin the
 * canonicalisation down without a device: the fallback (192.0.2.37/24 with an
 * empty only-list) must become 192.0.2.0/24, and a /32 must keep every octet.
 */
public class NetListsRouteTest {

    @Test
    public void fallbackRouteIsCanonicalised() {
        // 192.0.2.37/24 -> the network address the platform accepts
        int ip = NetLists.ipToInt("192.0.2.37");
        assertEquals("192.0.2.0", NetLists.ipText(NetLists.networkOf(ip, 24)));
    }

    @Test
    public void hostPrefixKeepsAllOctets() {
        int ip = NetLists.ipToInt("192.0.2.37");
        assertEquals("192.0.2.37", NetLists.ipText(NetLists.networkOf(ip, 32)));
    }

    @Test
    public void zeroPrefixIsTheWholeSpace() {
        int ip = NetLists.ipToInt("10.10.8.40");
        assertEquals("0.0.0.0", NetLists.ipText(NetLists.networkOf(ip, 0)));
    }

    @Test
    public void oddPrefixLengths() {
        // 37 = 0b100101: /31 clears the last bit, /30 the last two
        assertEquals("192.0.2.36",
                NetLists.ipText(NetLists.networkOf(NetLists.ipToInt("192.0.2.37"), 31)));
        assertEquals("192.0.2.36",
                NetLists.ipText(NetLists.networkOf(NetLists.ipToInt("192.0.2.37"), 30)));
        assertEquals("192.0.0.0",
                NetLists.ipText(NetLists.networkOf(NetLists.ipToInt("192.0.2.37"), 16)));
    }

    @Test
    public void prefixOutOfRangeIsClamped() {
        int ip = NetLists.ipToInt("192.0.2.37");
        assertEquals("192.0.2.37", NetLists.ipText(NetLists.networkOf(ip, 40)));
        assertEquals("0.0.0.0", NetLists.ipText(NetLists.networkOf(ip, -3)));
    }

    @Test
    public void unusableTextIsZero() {
        assertEquals(0, NetLists.ipToInt(null));
        assertEquals(0, NetLists.ipToInt(""));
        assertEquals(0, NetLists.ipToInt("vpn.example.com"));
        assertEquals(0, NetLists.ipToInt("10.0.0.256"));
        assertEquals("0.0.0.0", NetLists.ipText(0));
    }

    @Test
    public void alreadyCanonicalEntryIsUnchanged() {
        int ip = NetLists.ipToInt("10.10.8.0");
        assertEquals("10.10.8.0", NetLists.ipText(NetLists.networkOf(ip, 24)));
    }
}
