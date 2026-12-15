package io.github.dimasm61.zigether;

import java.util.Map;

/** Shared write boundary for the two plain HTTP configuration interfaces. */
final class RemoteProfilePolicy {
    private RemoteProfilePolicy() { }

    private static boolean present(String value) { return value != null && !value.isEmpty(); }

    static boolean secretInput(Map<String, String> fields, boolean passwordAllowed) {
        return present(fields.get("keyPem")) || present(fields.get("certPem"))
                || (!passwordAllowed && present(fields.get("password")));
    }

    private static boolean changed(Map<String, String> f, String key, String old) {
        return f.containsKey(key) && !f.get(key).trim().equals(old);
    }

    static String check(Profile old, Map<String, String> f, boolean passwordAllowed) {
        if (secretInput(f, passwordAllowed)) { return "Enter credentials on the device"; }
        if (present(old.password) || present(old.keyPath) || present(old.certPath)) {
            String mode = old.tlsMode == Profile.TLS_VERIFY ? "verify" : old.tlsMode == Profile.TLS_PIN ? "pin" : "off";
            if (changed(f, "server", old.server) || changed(f, "port", String.valueOf(old.port))
                    || changed(f, "hub", old.hub) || changed(f, "user", old.user)
                    || changed(f, "authMode", String.valueOf(old.authMode))
                    || changed(f, "tlsMode", mode) || changed(f, "tlsPin", old.tlsPin)) {
                return "This profile has stored credentials. Change its destination or trust on the device.";
            }
        }
        return null;
    }
}
