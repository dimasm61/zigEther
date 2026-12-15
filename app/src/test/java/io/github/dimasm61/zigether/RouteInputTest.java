package io.github.dimasm61.zigether;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class RouteInputTest {
    @Test public void zeroIsAnAddressNotAnError() {
        List<String> bad = new ArrayList<>();
        List<NetLists.Cidr> routes = NetLists.parse("0.0.0.0/0 0.0.0.0/32 broken/0 0.0.0.0./0", bad);
        assertEquals(2, routes.size());
        assertEquals("0.0.0.0/0", NetLists.fmt(routes.get(0)));
        assertEquals("0.0.0.0/32", NetLists.fmt(routes.get(1)));
        assertEquals(2, bad.size());
    }
}
