package io.github.dimasm61.zigether;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LOG-3/LOG-6/LOG-7: obfuscation of a log excerpt before it leaves the device.
 *
 * <p>Pure string to string, no Android API: it is unit tested on a JVM
 * ({@code app/src/test/.../LogObTest}) and on a real log excerpt, because a
 * masking rule that misses one format is a leak and not a cosmetic bug.
 *
 * <p>Order matters and is not a style choice: a timestamp reads as IPv6, an
 * already masked MAC reads as IPv6, and a name that is part of a stack frame
 * reads as a host. So the order is: freeze timestamps and MACs, then
 * host:port / ip:port, then IPv4, then IPv6, then values after keys, then the
 * remaining DNS names.
 *
 * <p>What is never masked: device model, app version, API level, our own
 * package and class names, file names and stack frames, method calls, Zig
 * error names ({@code error.ConnectionRefused}), state codes, timestamps.
 */
final class LogOb {

    /** Prefix of a line written through the sensitive channel (LOG-7). */
    static final String MARK = "@>";

    /** Body of a marked line that still looked like a leak after masking. */
    static final String WITHHELD = "*** (line withheld)";

    private static final Pattern TIME =
            Pattern.compile("\\b\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{3})?\\b");

    private static final Pattern MAC =
            Pattern.compile("\\b(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\\b");
    private static final String MAC_MASK = "**:**:**:**:**:**";

    /** A DNS name: at least one dot, labels, a letter-only TLD. */
    private static final String HOST =
            "(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\\.)+[A-Za-z]{2,}";

    private static final Pattern HOST_PORT = Pattern.compile(
            "(?<![\\w.-])(" + HOST + "|(?:\\d{1,3}\\.){3}\\d{1,3}):(\\d{2,5})(?!\\d)");

    private static final Pattern IPV4 =
            Pattern.compile("\\b(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\b");

    private static final Pattern IPV6_BRACKETED =
            Pattern.compile("\\[([0-9A-Fa-f:]{4,})\\](?::\\d{2,5})?");

    /** Candidate IPv6 token: two or more colons, hex groups only. */
    private static final Pattern IPV6 =
            Pattern.compile("(?<![0-9A-Za-z:.\\[\\]])([0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){2,7})"
                    + "(?![0-9A-Za-z:.])");

    /** {@code key=value} and {@code key: value} forms. */
    private static final Pattern KV_SEP = Pattern.compile(
            "\\b(server|hub|user|login|key|token)(\\s*[=:]\\s*)([^\\s,;)\\]]+)",
            Pattern.CASE_INSENSITIVE);

    /** {@code key value} form. */
    private static final Pattern KV_SPACE = Pattern.compile(
            "\\b(hub|user|login|server|key|token)(\\s+)([^\\s,;)\\]]+)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern DNS = Pattern.compile("\\b" + HOST + "\\b");

    /** Values that are not a value: an already masked one, or a flag. */
    private static final Pattern ALREADY_MASKED = Pattern.compile("^[#*.:\\d]+$");

    /** Names that only look like a host because the text is prose. */
    private static final Pattern KEEP_DOTTED = Pattern.compile(
            "^(?:io\\.github\\.dimasm61(?:\\.[\\w$]+)*|android(?:\\.[\\w$]+)*"
                    + "|java(?:\\.[\\w$]+)*|javax(?:\\.[\\w$]+)*|dalvik(?:\\.[\\w$]+)*"
                    + "|com\\.android(?:\\.[\\w$]+)*|libsoftether|libc|libm"
                    + "|androidx(?:\\.[\\w$]+)*)$");

    private static final Pattern FILE_EXT = Pattern.compile(
            "\\.(log|txt|mp4|apk|so|json|xml|html|js|css|png|jpg|jpeg|pem|zip|bin"
                    + "|java|kt|c|cpp|h|md|sh|gradle)$",
            Pattern.CASE_INSENSITIVE);

    /**
     * Words that stand after hub/user/server in our own messages and are prose,
     * not a value: "check the hub name", "(server unreachable?)". The rule
     * refuses towards masking, so this list stays short and only grows when a
     * message changes.
     */
    private static final Set<String> PROSE = new HashSet<String>(Arrays.asList(
            "name", "names", "and", "or", "not", "is", "are", "was", "its", "the",
            "a", "an", "auth", "type", "unreachable", "unreachable?", "failed",
            "password", "certificate", "anonymous", "standard", "error", "hint"));

    private LogOb() {
    }

    // ------------------------------------------------------------------ mask

    /**
     * Masks one line (or a whole block: the line breaks are untouched, every
     * line is processed on its own). Idempotent: masking a masked line changes
     * nothing.
     */
    static String mask(String text) {
        if (text == null || text.length() == 0) {
            return text;
        }
        final List<String> frozen = new ArrayList<String>();

        String out = freezeAll(text, TIME, frozen, false);
        out = MAC.matcher(out).replaceAll(Matcher.quoteReplacement(freeze(frozen, MAC_MASK)));
        out = freezeAll(out, IPV6_BRACKETED, frozen, true);

        out = replaceHostPort(out);
        out = replaceIpv4(out);
        out = replaceIpv6(out);
        out = replaceKeyed(out);
        out = replaceDns(out);

        return restore(out, frozen);
    }

    /**
     * Replaces every match with a placeholder token. {@code ipv6} picks the
     * masked form of a bracketed address instead of keeping the match as is.
     */
    private static String freezeAll(String in, Pattern p, List<String> frozen, boolean ipv6) {
        Matcher m = p.matcher(in);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String keep = m.group(0);
            if (ipv6) {
                String inner = m.group(1);
                if (looksLikeIpv6(inner)) {
                    keep = firstGroup(inner) + ":****";
                }
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(freeze(frozen, keep)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * Hides a value behind a token until the rules that would misread it have
     * run.
     */
    private static String freeze(List<String> frozen, String replacement) {
        frozen.add(replacement);
        return "\u0000" + (frozen.size() - 1) + "\u0000";
    }

    private static String restore(String text, List<String> frozen) {
        StringBuilder sb = new StringBuilder(text);
        int i = 0;
        while (i < sb.length()) {
            if (sb.charAt(i) != '\u0000') {
                i++;
                continue;
            }
            int end = sb.indexOf("\u0000", i + 1);
            if (end < 0) {
                break;
            }
            int idx;
            try {
                idx = Integer.parseInt(sb.substring(i + 1, end));
            } catch (NumberFormatException e) {
                i = end + 1;
                continue;
            }
            String value = idx >= 0 && idx < frozen.size() ? frozen.get(idx) : "";
            sb.replace(i, end + 1, value);
            i += value.length();
        }
        return sb.toString();
    }

    private static String replaceHostPort(String in) {
        Matcher m = HOST_PORT.matcher(in);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String left = m.group(1);
            String port = m.group(2);
            String repl;
            if (FILE_EXT.matcher(left).find()) {
                repl = m.group(0);                       // a stack frame, not a host
            } else if (left.matches("(?:\\d{1,3}\\.){3}\\d{1,3}")) {
                repl = left.replaceFirst("^(\\d{1,3})\\..*$", "$1") + ".##.##.##:"
                        + portMask(port);
            } else if (ALREADY_MASKED.matcher(left).matches()) {
                repl = m.group(0);                       // idempotency
            } else {
                repl = "***:***";
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(repl));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String portMask(String port) {
        return port.length() > 3 ? port.substring(0, port.length() - 3) + "***" : "***";
    }

    private static String replaceIpv4(String in) {
        Matcher m = IPV4.matcher(in);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1) + ".##.##.##"));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String replaceIpv6(final String in) {
        Matcher m = IPV6.matcher(in);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String token = m.group(1);
            String repl = token;
            if (looksLikeIpv6(token)) {
                repl = firstGroup(token) + ":****";
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(repl));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** A token with two colons can still be a sentence ("host :: port"). */
    private static boolean looksLikeIpv6(String token) {
        String[] groups = token.split(":", -1);
        if (groups.length > 8) {
            return false;
        }
        int filled = 0;
        boolean hasWord = false;
        for (String g : groups) {
            if (g.length() == 0) {
                continue;
            }
            filled++;
            if (g.length() >= 2) {
                hasWord = true;
            }
        }
        // "::" and "a::" are not addresses we care about; a real one always has
        // at least one group of two hex digits
        return filled >= 2 && hasWord;
    }

    private static String firstGroup(String token) {
        for (String g : token.split(":", -1)) {
            if (g.length() > 0) {
                return g;
            }
        }
        return "";
    }

    private static String replaceKeyed(String in) {
        Matcher eq = KV_SEP.matcher(in);
        StringBuffer sb = new StringBuffer();
        while (eq.find()) {
            String key = eq.group(1);
            String sep = eq.group(2);
            String value = eq.group(3);
            String repl = eq.group(0);
            if (!isFlag(value) && !ALREADY_MASKED.matcher(value).matches()) {
                repl = key + sep + "***";
            }
            eq.appendReplacement(sb, Matcher.quoteReplacement(repl));
        }
        eq.appendTail(sb);

        Matcher sp = KV_SPACE.matcher(sb.toString());
        StringBuffer sb2 = new StringBuffer();
        while (sp.find()) {
            String key = sp.group(1);
            String sep = sp.group(2);
            String value = sp.group(3);
            boolean hosty = value.indexOf('.') >= 0 || value.indexOf(':') >= 0;
            String repl = sp.group(0);
            if (key.equalsIgnoreCase("server") && !hosty) {
                repl = sp.group(0);                        // "server unreachable?"
            } else if (isProse(value) || ALREADY_MASKED.matcher(value).matches()) {
                repl = sp.group(0);
            } else {
                repl = key + sep + "***";
            }
            sp.appendReplacement(sb2, Matcher.quoteReplacement(repl));
        }
        sp.appendTail(sb2);
        return sb2.toString();
    }

    /** {@code user=false} in the stop line is a flag, not a login. */
    private static boolean isFlag(String value) {
        String v = trimTail(value).toLowerCase(Locale.US);
        return v.equals("true") || v.equals("false");
    }

    private static boolean isProse(String value) {
        String v = trimTail(value).toLowerCase(Locale.US);
        return PROSE.contains(v) || isFlag(v);
    }

    private static String trimTail(String value) {
        int end = value.length();
        while (end > 0 && ",.;)]\"'".indexOf(value.charAt(end - 1)) >= 0) {
            end--;
        }
        return value.substring(0, end);
    }

    private static String replaceDns(String in) {
        Matcher m = DNS.matcher(in);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String name = m.group(0);
            String repl = name;
            boolean lookalike = KEEP_DOTTED.matcher(name).matches()
                    || FILE_EXT.matcher(name).find()
                    // a method or error name: the last segment is capitalised,
                    // domains are lower case ("error.ConnectionRefused")
                    || lastSegmentStartsUpper(name)
                    // a call: "MethodAndArgsCaller.run("
                    || (m.end() < in.length() && in.charAt(m.end()) == '(');
            if (!lookalike) {
                repl = "***";
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(repl));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static boolean lastSegmentStartsUpper(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot + 1 >= name.length()) {
            return false;
        }
        char c = name.charAt(dot + 1);
        return Character.isUpperCase(c);
    }

    // --------------------------------------------------------------- checks

    /**
     * True when the line still carries an IPv4 address, a {@code host:port}
     * pair, an IPv6 address or a MAC after masking - the export withholds such
     * a marked line instead of shipping it (LOG-7).
     */
    static boolean leaks(String line) {
        if (line == null || line.length() == 0) {
            return false;
        }
        if (IPV4.matcher(line).find() || MAC.matcher(line).find()) {
            return true;
        }
        Matcher hp = HOST_PORT.matcher(line);
        while (hp.find()) {
            if (!FILE_EXT.matcher(hp.group(1)).find()
                    && !ALREADY_MASKED.matcher(hp.group(1)).matches()) {
                return true;
            }
        }
        Matcher v6 = IPV6.matcher(line);
        while (v6.find()) {
            if (looksLikeIpv6(v6.group(1))) {
                return true;
            }
        }
        Matcher dns = DNS.matcher(line);
        while (dns.find()) {
            String name = dns.group(0);
            boolean lookalike = KEEP_DOTTED.matcher(name).matches()
                    || FILE_EXT.matcher(name).find()
                    || lastSegmentStartsUpper(name)
                    || (dns.end() < line.length() && line.charAt(dns.end()) == '(');
            if (!lookalike) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when an unmasked line looks sensitive: used by debug builds to
     * report a sensitive message that was written without the marker (LOG-7).
     */
    static boolean looksSensitive(String line) {
        if (leaks(line)) {
            return true;
        }
        Matcher eq = KV_SEP.matcher(line);
        while (eq.find()) {
            String value = eq.group(3);
            if (!isFlag(value) && !ALREADY_MASKED.matcher(value).matches()) {
                return true;
            }
        }
        Matcher sp = KV_SPACE.matcher(line);
        while (sp.find()) {
            String value = sp.group(3);
            if (!isProse(value) && !ALREADY_MASKED.matcher(value).matches()) {
                return true;
            }
        }
        return false;
    }

    // -------------------------------------------------------------- markers

    static boolean isMarked(String line) {
        return line != null && line.startsWith(MARK);
    }

    static String stripMark(String line) {
        if (!isMarked(line)) {
            return line;
        }
        int i = MARK.length();
        while (i < line.length() && line.charAt(i) == ' ') {
            i++;
        }
        return line.substring(i);
    }

    /**
     * Masks one line for the export: the marker is dropped, a marked line is
     * masked and then verified - what still looks like an address is replaced
     * with {@link #WITHHELD} rather than shipped.
     */
    static String maskLine(String line) {
        boolean marked = isMarked(line);
        String body = stripMark(line);
        String masked = mask(body);
        if (marked && leaks(masked)) {
            return withhold(masked);
        }
        return masked;
    }

    /** Keeps the "time tag:" prefix, drops the message. */
    static String withhold(String maskedLine) {
        int idx = maskedLine.indexOf(": ");
        if (idx > 0 && idx < 80) {
            return maskedLine.substring(0, idx + 2) + WITHHELD;
        }
        return WITHHELD;
    }
}