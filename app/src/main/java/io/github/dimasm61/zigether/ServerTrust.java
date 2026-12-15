package io.github.dimasm61.zigether;

/** Policy for a fresh native client, before the first network handshake. */
final class ServerTrust {
    interface Engine {
        boolean none();
        boolean strict(String host, String ca, String pin);
    }

    static String pin(String input) {
        if (input == null || !(input.matches("[0-9a-fA-F]{64}")
                || input.matches("[0-9a-fA-F]{2}(:[0-9a-fA-F]{2}){31}"))) return null;
        return input.replace(":", "");
    }

    static boolean apply(int mode, String host, String ca, String digest, Engine engine) {
        if (mode == Profile.TLS_NONE) return engine.none();
        if (host == null || host.trim().isEmpty()) return false;
        if (mode == Profile.TLS_VERIFY) return ca != null && !ca.isEmpty()
                && engine.strict(host.trim(), ca, "");
        String pin = pin(digest);
        return mode == Profile.TLS_PIN && pin != null && engine.strict(host.trim(), "", pin);
    }
}
