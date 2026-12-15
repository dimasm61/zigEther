package io.github.dimasm61.zigether;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The page served to a phone during a QR session.
 *
 * <p>The markup lives in {@code res/raw/web.html}: one file instead of Java
 * string concatenation, which makes it practical to keep it ES5-clean (Android
 * 6 = Chrome 44) and to restyle. This class only substitutes
 * {@code {{placeholders}}} with localized strings and the profile values, so
 * every label still comes from {@code strings.xml} and follows the app language.
 */
final class WebPage {

    private WebPage() {
    }

    /** "DHCP, 10.10.8.30/24" / "Static, …" / empty when nothing is known yet. */
    private static String ipLine(Context c, Profile p) {
        if (p.ipMode == Profile.IP_STATIC) {
            String addr = p.staticIp == null ? "" : p.staticIp.trim();
            return addr.isEmpty() ? "" : c.getString(R.string.val_static) + ", " + addr
                    + "/" + prefixOf(p.staticMask);
        }
        boolean up = p.id.equals(SeVpnService.profileId()) && SeVpnService.sState == SeVpnService.STATE_CONNECTED;
        if (!up || SeVpnService.sIp == null || SeVpnService.sIp.isEmpty()) {
            return "";
        }
        int prefix = SeVpnService.sPrefix > 0 && SeVpnService.sPrefix <= 32
                ? SeVpnService.sPrefix : 24;
        return c.getString(R.string.val_dhcp) + ", " + SeVpnService.sIp + "/" + prefix;
    }

    private static String gwLine(Profile p) {
        if (p.ipMode == Profile.IP_STATIC) {
            return p.staticGw == null ? "" : p.staticGw.trim();
        }
        boolean up = p.id.equals(SeVpnService.profileId()) && SeVpnService.sState == SeVpnService.STATE_CONNECTED;
        return up && SeVpnService.sGw != null ? SeVpnService.sGw : "";
    }

    private static int prefixOf(String mask) {
        if (mask == null) {
            return 24;
        }
        String[] parts = mask.trim().split("\\.");
        if (parts.length != 4) {
            return 24;
        }
        int bits = 0;
        for (String part : parts) {
            int b;
            try {
                b = Integer.parseInt(part);
            } catch (NumberFormatException e) {
                return 24;
            }
            if (b < 0 || b > 255) {
                return 24;
            }
            for (int i = 7; i >= 0; i--) {
                if ((b & (1 << i)) != 0) {
                    bits++;
                }
            }
        }
        return bits == 0 ? 24 : bits;
    }

    /** One line per policy question, worded for the person, not for the log. */
    private static String routesLine(Context c, Profile p) {
        if (p.routingMode == Profile.ROUTE_ONLY) {
            String list = p.include4 == null ? "" : p.include4.trim();
            return list.isEmpty() ? c.getString(R.string.val_all_ipv4) : list;
        }
        if (p.routingMode == Profile.ROUTE_EXCEPT) {
            String list = p.exclude4 == null ? "" : p.exclude4.trim();
            return list.isEmpty() ? c.getString(R.string.val_all_ipv4)
                    : c.getString(R.string.val_all_except, list);
        }
        String all = c.getString(R.string.val_all_ipv4);
        return p.ipv6 ? all + c.getString(R.string.val_plus_ipv6) : all;
    }

    private static String appsLine(Context c, Profile p) {
        boolean allow = p.appMode == Profile.APP_ALLOW;
        boolean block = p.appMode == Profile.APP_BLOCK;
        if (!allow && !block) {
            return c.getString(R.string.val_no_filter);
        }
        java.util.List<String> pkgs = NetLists.splitPackages(allow ? p.appsAllow : p.appsBlock);
        if (pkgs.isEmpty()) {
            return c.getString(R.string.val_no_filter);
        }
        StringBuilder names = new StringBuilder();
        int shown = 0;
        for (String pkg : pkgs) {
            if (shown >= 3) {
                break;
            }
            if (names.length() > 0) {
                names.append(", ");
            }
            names.append(appLabel(c, pkg));
            shown++;
        }
        if (pkgs.size() > shown) {
            names.append(c.getString(R.string.val_more, pkgs.size() - shown));
        }
        return block ? c.getString(R.string.val_all_except, names.toString()) : names.toString();
    }

    private static String appLabel(Context c, String pkg) {
        try {
            android.content.pm.PackageManager pm = c.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable ignored) {
            return pkg;
        }
    }

    static String render(Context c, Profile p, java.util.List<Profile> all, String pid,
                         boolean readOnly, String root, int secondsLeft,
                         String ip, int port, boolean allowSecrets) {
        String tpl = readRaw(c, R.raw.web);
        Map<String, String> v = new LinkedHashMap<String, String>();

        // ---- chrome
        v.put("lang", LocaleHelper.current(c));
        v.put("title", c.getString(R.string.app_name));
        int state = pid.equals(SeVpnService.profileId()) ? SeVpnService.sState : SeVpnService.STATE_IDLE;
        v.put("state", stateShort(c, state));
        v.put("state_num", String.valueOf(state));
        v.put("revision", String.valueOf(p.storedRevision));
        v.put("left", String.valueOf(Math.max(0, secondsLeft)));
        v.put("clock", String.format(Locale.US, "%d:%02d",
                Math.max(0, secondsLeft) / 60, Math.max(0, secondsLeft) % 60));
        v.put("root", root);
        v.put("lang_options", langOptions(c));
        v.put("profiles_options", profileOptions(all, pid));
        v.put("v_pid", esc(pid));
        // the overview page: which profile is shown, and what it does
        v.put("v_pname", esc(p.name));
        v.put("home_profile_title", esc(c.getString(R.string.profile_label)) + ":");
        v.put("home_sec_policy", esc(c.getString(R.string.home_sec_policy)));
        v.put("home_routes", esc(routesLine(c, p)));
        v.put("home_apps", esc(appsLine(c, p)));
        v.put("home_ip", esc(ipLine(c, p)));
        v.put("home_gw", esc(gwLine(p)));
        v.put("home_hub", esc(p.hub == null ? "" : p.hub));
        v.put("home_server", esc(p.server.trim().isEmpty() ? "" : p.server.trim() + ":" + p.port));
        int required = p.tlsMode == Profile.TLS_PIN ? R.string.tls_pin_required
                : p.tlsMode == Profile.TLS_VERIFY ? R.string.tls_ca_required : R.string.val_not_verified;
        label(c, v, "tls_required", required);
        v.put("ro_num", readOnly ? "1" : "0");
        v.put("ro_banner", esc(c.getString(R.string.web_readonly_banner)));
        // T3: the page may not carry the hub password / a client PEM unless the
        // person at the device allowed it for this session.
        v.put("sec_num", allowSecrets ? "1" : "0");
        v.put("sec_banner", esc(c.getString(R.string.web_secrets_local)));

        // ---- labels
        label(c, v, "card_profile", R.string.card_profile);
        label(c, v, "card_address", R.string.card_address);
        label(c, v, "card_tunnel", R.string.card_tunnel);
        label(c, v, "card_routing", R.string.card_routing);
        label(c, v, "lbl_name", R.string.hint_profile_name);
        label(c, v, "lbl_auth", R.string.lbl_auth);
        label(c, v, "lbl_login", R.string.hint_login);
        label(c, v, "lbl_password", R.string.hint_password);
        label(c, v, "lbl_hub", R.string.hint_hub);
        label(c, v, "lbl_server", R.string.hint_server_short);
        label(c, v, "lbl_mode", R.string.lbl_mode);
        label(c, v, "lbl_ip", R.string.hint_ip);
        label(c, v, "lbl_mask", R.string.hint_mask);
        label(c, v, "lbl_gw", R.string.hint_gateway);
        label(c, v, "lbl_tcp", R.string.hint_tcp_conn);
        label(c, v, "lbl_mtu", R.string.hint_mtu);
        label(c, v, "lbl_dns", R.string.hint_dns_auto);
        label(c, v, "lbl_splitnet", R.string.hint_splitnet);
        label(c, v, "lbl_language", R.string.settings_language);
        label(c, v, "metrics_off", R.string.settings_value_off);
        label(c, v, "auth_anonymous", R.string.auth_anonymous);
        label(c, v, "auth_standard", R.string.auth_standard);
        label(c, v, "auth_cert", R.string.auth_cert);
        label(c, v, "auth_hint_anonymous", R.string.auth_hint_anonymous);
        label(c, v, "auth_hint_standard", R.string.auth_hint_standard);
        label(c, v, "auth_hint_cert", R.string.auth_hint_cert);
        label(c, v, "btn_cert_choose", R.string.btn_cert_choose);
        label(c, v, "btn_key_choose", R.string.btn_key_choose);
        label(c, v, "cert_none", R.string.cert_none);
        label(c, v, "ph_password", R.string.web_password_kept);
        label(c, v, "cb_half", R.string.cb_half);
        label(c, v, "cb_compress", R.string.cb_compress);
        label(c, v, "cb_noudp", R.string.udp_unavailable);
        label(c, v, "cb_reconnect", R.string.cb_reconnect);
        label(c, v, "cb_autoconnect", R.string.cb_autoconnect);
        label(c, v, "cb_split", R.string.cb_split_phone);
        label(c, v, "rb_dhcp", R.string.rb_dhcp);
        label(c, v, "rb_static", R.string.rb_static);
        label(c, v, "btn_save", R.string.action_save);
        label(c, v, "btn_connect", R.string.action_connect);
        label(c, v, "btn_disconnect", R.string.action_disconnect);
        label(c, v, "btn_finish", R.string.web_finish);
        label(c, v, "profile_label", R.string.profile_label);
        label(c, v, "btn_profile_add", R.string.profile_add_short);
        label(c, v, "btn_profile_delete", R.string.action_delete);
        label(c, v, "web_err_readonly", R.string.web_err_readonly);
        label(c, v, "btn_test", R.string.action_test);
        label(c, v, "btn_ping", R.string.action_ping);
        label(c, v, "btn_tunnel", R.string.btn_tunnel);
        label(c, v, "btn_show", R.string.btn_show);
        label(c, v, "btn_extended", R.string.btn_extended);
        label(c, v, "action_edit", R.string.action_edit);
        label(c, v, "row_ip", R.string.row_ip);
        label(c, v, "row_gw", R.string.row_gw);
        label(c, v, "row_routes", R.string.row_routes);
        label(c, v, "row_apps", R.string.row_apps);
        label(c, v, "row_server", R.string.row_server);
        label(c, v, "row_hub", R.string.row_hub);
        label(c, v, "val_static", R.string.val_static);
        label(c, v, "val_dhcp", R.string.val_dhcp);
        label(c, v, "btn_settings", R.string.settings_title);
        label(c, v, "web_diag_hint", R.string.web_diag_hint);
        label(c, v, "diag_title", R.string.diag_title);
        label(c, v, "diag_host_title", R.string.diag_host_title);
        label(c, v, "diag_no_results", R.string.diag_no_results);
        label(c, v, "diag_need_host", R.string.diag_need_host);
        label(c, v, "test_running", R.string.test_running_short);
        label(c, v, "web_done_title", R.string.web_done_title);
        label(c, v, "web_done_text", R.string.web_done_text);
        label(c, v, "web_err_save", R.string.web_err_save);
        label(c, v, "qr_expired", R.string.qr_expired);
        label(c, v, "toast_saved", R.string.toast_saved);
        label(c, v, "status_connected_short", R.string.status_connected_short);
        label(c, v, "status_connecting_short", R.string.status_connecting_short);
        label(c, v, "status_disconnected_short", R.string.status_disconnected_short);
        label(c, v, "status_error_short", R.string.status_error_short);
        label(c, v, "status_reconnecting_short", R.string.status_reconnecting_short);

        // ---- extended parameters screen (one to one with the native one) ----
        label(c, v, "ext_sec_routing", R.string.ext_sec_routing);
        label(c, v, "ext_route_all", R.string.ext_route_all);
        label(c, v, "ext_route_only", R.string.ext_route_only);
        label(c, v, "ext_route_except", R.string.ext_route_except);
        label(c, v, "ext_inc4_label", R.string.ext_inc4_label);
        label(c, v, "ext_inc4_hint", R.string.ext_inc4_hint);
        label(c, v, "ext_exc4_label", R.string.ext_exc4_label);
        label(c, v, "ext_exc4_hint", R.string.ext_exc4_hint);
        label(c, v, "ext_list_example", R.string.ext_list_example);
        label(c, v, "ext_sec_apps", R.string.ext_sec_apps);
        label(c, v, "ext_apps_off", R.string.ext_apps_off);
        label(c, v, "ext_apps_only", R.string.ext_apps_only);
        label(c, v, "ext_apps_except", R.string.ext_apps_except);
        label(c, v, "lbl_apps_packages", R.string.ext_apps_packages);
        label(c, v, "ext_apps_hint", R.string.ext_apps_hint);
        label(c, v, "ext_sec_ipv6", R.string.ext_sec_ipv6);
        label(c, v, "ext_ipv6_toggle", R.string.ext_ipv6_toggle);
        label(c, v, "ext_ipv6_engine_note", R.string.ext_ipv6_engine_note);
        label(c, v, "ext_ipv6_prefix_hint", R.string.ext_ipv6_prefix_hint);
        label(c, v, "ext_ipv6_dns1_hint", R.string.ext_ipv6_dns1_hint);
        label(c, v, "ext_ipv6_dns2_hint", R.string.ext_ipv6_dns2_hint);
        label(c, v, "ext_inc6_hint", R.string.ext_inc6_hint);
        label(c, v, "ext_exc6_hint", R.string.ext_exc6_hint);
        label(c, v, "ext_sec_identity", R.string.ext_sec_identity);
        label(c, v, "ext_mac_random", R.string.ext_mac_random);
        label(c, v, "ext_mac_current", R.string.ext_mac_current);
        label(c, v, "ext_mac_none", R.string.ext_mac_none);
        label(c, v, "ext_mac_new", R.string.ext_mac_new);
        label(c, v, "ext_sec_dead", R.string.ext_sec_dead);
        label(c, v, "ext_dead_window", R.string.ext_dead_window);
        label(c, v, "ext_dead_cooldown", R.string.ext_dead_cooldown);
        label(c, v, "ext_dead_heals", R.string.ext_dead_heals);
        label(c, v, "ext_dead_hint", R.string.ext_dead_hint);
        label(c, v, "ext_applies", R.string.ext_applies);

        // ---- summary line under the Extended button (same strings as native) ----
        label(c, v, "sum_routing_all", R.string.sum_routing_all);
        label(c, v, "sum_routing_only", R.string.sum_routing_only);
        label(c, v, "sum_routing_except", R.string.sum_routing_except);
        label(c, v, "sum_ipv6_on", R.string.sum_ipv6_on);
        label(c, v, "sum_ipv6_off", R.string.sum_ipv6_off);
        label(c, v, "sum_apps_off", R.string.sum_apps_off);
        label(c, v, "sum_apps_only", R.string.sum_apps_only);
        label(c, v, "sum_apps_except", R.string.sum_apps_except);
        label(c, v, "sum_mac_stable", R.string.sum_mac_stable);
        label(c, v, "sum_mac_random", R.string.sum_mac_random);

        // ---- settings screen (Language / Diagnostics / About; MCP and
        //      Metrics are native-only: a phone outside the VPN cannot reach them) ----
        label(c, v, "settings_title", R.string.settings_title);
        label(c, v, "settings_language", R.string.settings_language);
        label(c, v, "settings_row_diagnostics", R.string.settings_row_diagnostics);
        label(c, v, "settings_about", R.string.settings_about);
        label(c, v, "settings_about_text", R.string.settings_about_text);
        label(c, v, "profile_duplicate", R.string.profile_duplicate);

        // ---- diagnostics screen: the same rows the native screen carries
        //      (service / address), curl probe and the opt-in benchmark ----
        label(c, v, "diag_hint", R.string.diag_hint);
        label(c, v, "diag_hint_service", R.string.diag_hint_service);
        label(c, v, "diag_hint_addr", R.string.diag_hint_addr);
        label(c, v, "diag_port_hint", R.string.diag_port_hint);
        label(c, v, "action_curl", R.string.action_curl);
        label(c, v, "bench_title", R.string.bench_title);
        label(c, v, "diag_bench_hint", R.string.diag_bench_hint);
        label(c, v, "bench_target", R.string.bench_target);
        label(c, v, "bench_target_hint", R.string.bench_target_hint);
        label(c, v, "bench_start", R.string.bench_start);
        label(c, v, "bench_note", R.string.bench_note);
        label(c, v, "bench_need_target", R.string.bench_need_target);
        label(c, v, "bench_need_tunnel", R.string.bench_need_tunnel);
        v.put("bench_allow_fmt", esc(c.getString(R.string.bench_allow, SpeedTest.PORT)));
        v.put("chk_bench", chk(AppPrefs.benchServer(c)));
        v.put("v_benchtarget", esc(AppPrefs.benchTarget(c)));

        // ---- values (the password is never sent: the page cannot see it)
        v.put("v_name", esc(p.name));
        v.put("v_server", esc(p.server));
        v.put("v_port", String.valueOf(p.port));
        v.put("v_user", esc(p.user));
        v.put("v_hub", esc(p.hub));
        v.put("v_ip", esc(p.staticIp));
        v.put("v_mask", esc(p.staticMask));
        v.put("v_gw", esc(p.staticGw));
        v.put("v_maxconn", String.valueOf(p.maxConn));
        v.put("v_mtu", String.valueOf(p.mtu));
        v.put("v_dns", esc(p.dns));
        v.put("v_splitnet", esc(p.splitNet));

        v.put("sel_auth_anon", sel(p.authMode == Profile.AUTH_ANONYMOUS));
        v.put("sel_auth_pass", sel(p.authMode == Profile.AUTH_PASSWORD));
        v.put("sel_auth_cert", sel(p.authMode == Profile.AUTH_CERT));
        v.put("sel_dhcp", sel(p.ipMode != Profile.IP_STATIC));
        v.put("sel_static", sel(p.ipMode == Profile.IP_STATIC));
        v.put("chk_half", chk(p.halfDuplex));
        v.put("chk_compress", chk(p.compress));

        v.put("chk_reconnect", chk(p.reconnect));
        v.put("chk_autoconnect", chk(p.autoconnect));
        v.put("chk_split", chk(p.splitTunnel));

        // ---- extended parameters values ----
        v.put("sel_route_all", sel(p.routingMode == Profile.ROUTE_ALL));
        v.put("sel_route_only", sel(p.routingMode == Profile.ROUTE_ONLY));
        v.put("sel_route_except", sel(p.routingMode == Profile.ROUTE_EXCEPT));
        v.put("v_inc4", esc(p.include4));
        v.put("v_exc4", esc(p.exclude4));
        v.put("sel_app_off", sel(p.appMode == Profile.APP_OFF));
        v.put("sel_app_allow", sel(p.appMode == Profile.APP_ALLOW));
        v.put("sel_app_block", sel(p.appMode == Profile.APP_BLOCK));
        v.put("v_appsallow", esc(p.appsAllow));
        v.put("v_appsblock", esc(p.appsBlock));
        v.put("chk_ipv6", chk(p.ipv6));
        v.put("v_ipv6addr", esc(p.ipv6Addr));
        v.put("v_ipv6prefix", String.valueOf(p.ipv6Prefix));
        v.put("v_ipv6gw", esc(p.ipv6Gw));
        v.put("v_ipv6dns1", esc(p.ipv6Dns1));
        v.put("v_ipv6dns2", esc(p.ipv6Dns2));
        v.put("v_inc6", esc(p.include6));
        v.put("v_exc6", esc(p.exclude6));
        v.put("chk_macrand", chk(p.randomMacPerConnect));
        v.put("v_innermac", esc(p.innerMac));
        v.put("v_deadwin", String.valueOf(p.deadWindowSec));
        v.put("v_deadcool", String.valueOf(p.deadCooldownSec));
        v.put("v_deadheals", String.valueOf(p.deadMaxHeals));
        v.put("v_routingmode", Profile.routingModeName(p.routingMode));
        v.put("v_appmode", Profile.appModeName(p.appMode));
        v.put("v_apps_allow_count", String.valueOf(
                NetLists.splitPackages(p.appsAllow).size()));
        v.put("v_apps_block_count", String.valueOf(
                NetLists.splitPackages(p.appsBlock).size()));

        return substitute(tpl, v);
    }

    // --------------------------------------------------------------- helpers

    private static void label(Context c, Map<String, String> v, String key, int res) {
        v.put(key, esc(c.getString(res)));
    }

    private static String chk(boolean on) {
        return on ? " checked" : "";
    }

    private static String sel(boolean on) {
        return on ? " selected" : "";
    }

    private static String stateShort(Context c, int state) {
        switch (state) {
            case SeVpnService.STATE_CONNECTED:
                return c.getString(R.string.status_connected_short);
            case SeVpnService.STATE_CONNECTING:
                return c.getString(R.string.status_connecting_short);
            case SeVpnService.STATE_RECONNECTING:
                return c.getString(R.string.status_reconnecting_short);
            case SeVpnService.STATE_ERROR:
                return c.getString(R.string.status_error_short);
            default:
                return c.getString(R.string.status_disconnected_short);
        }
    }

    /** The profile list of the page header, active one selected. */
    private static String profileOptions(java.util.List<Profile> all, String pid) {
        StringBuilder sb = new StringBuilder();
        for (Profile p : all) {
            sb.append("<option value=\"").append(esc(p.id)).append('"')
                    .append(p.id.equals(pid) ? " selected" : "").append('>')
                    .append(esc(p.name)).append("</option>");
        }
        return sb.toString();
    }

    private static String langOptions(Context c) {
        String[] names = LocaleHelper.labels(c);
        String cur = LocaleHelper.current(c);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < names.length; i++) {
            String code = LocaleHelper.codeAt(i);
            sb.append("<option value=\"").append(code).append('"')
                    .append(code.equals(cur) ? " selected" : "").append('>')
                    .append(esc(names[i])).append("</option>");
        }
        return sb.toString();
    }

    private static String substitute(String tpl, Map<String, String> v) {
        StringBuilder out = new StringBuilder(tpl.length() + 512);
        int i = 0;
        while (true) {
            int open = tpl.indexOf("{{", i);
            if (open < 0) {
                out.append(tpl, i, tpl.length());
                break;
            }
            int close = tpl.indexOf("}}", open + 2);
            if (close < 0) {
                out.append(tpl, i, tpl.length());
                break;
            }
            out.append(tpl, i, open);
            String key = tpl.substring(open + 2, close);
            String val = v.get(key);
            if (val == null) {
                // left visible on purpose: a typo must not silently drop text
                LogSink.w("WebPage", "no value for placeholder " + key);
                val = "?" + key + "?";
            }
            out.append(val);
            i = close + 2;
        }
        return out.toString();
    }

    private static String readRaw(Context c, int res) {
        InputStream in = c.getResources().openRawResource(res);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(32768);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            LogSink.e("WebPage", "cannot read the page template", e);
            return "<!doctype html><html><body>template error</body></html>";
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
        }
    }

    static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '&':
                    b.append("&amp;");
                    break;
                case '<':
                    b.append("&lt;");
                    break;
                case '>':
                    b.append("&gt;");
                    break;
                case '"':
                    b.append("&quot;");
                    break;
                case '\'':
                    b.append("&#39;");
                    break;
                default:
                    b.append(ch);
            }
        }
        return b.toString();
    }
}
