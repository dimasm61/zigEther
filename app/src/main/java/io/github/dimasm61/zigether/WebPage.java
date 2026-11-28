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

    static String render(Context c, Profile p, java.util.List<Profile> all, String pid,
                         boolean readOnly, String root, int secondsLeft,
                         String ip, int port) {
        String tpl = readRaw(c, R.raw.web);
        Map<String, String> v = new LinkedHashMap<String, String>();

        // ---- chrome
        v.put("lang", LocaleHelper.current(c));
        v.put("title", c.getString(R.string.app_name));
        v.put("state", stateShort(c, SeVpnService.sState));
        v.put("state_num", String.valueOf(SeVpnService.sState));
        v.put("left", String.valueOf(Math.max(0, secondsLeft)));
        v.put("clock", String.format(Locale.US, "%d:%02d",
                Math.max(0, secondsLeft) / 60, Math.max(0, secondsLeft) % 60));
        v.put("root", root);
        v.put("lang_options", langOptions(c));
        v.put("profiles_options", profileOptions(all, pid));
        v.put("v_pid", esc(pid));
        v.put("ro_num", readOnly ? "1" : "0");
        v.put("ro_banner", esc(c.getString(R.string.web_readonly_banner)));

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
        label(c, v, "cb_noudp", R.string.cb_noudp);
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
        v.put("chk_noudp", chk(!p.udpAccel));
        v.put("chk_reconnect", chk(p.reconnect));
        v.put("chk_autoconnect", chk(p.autoconnect));
        v.put("chk_split", chk(p.splitTunnel));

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
