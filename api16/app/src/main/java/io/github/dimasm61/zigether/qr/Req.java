package io.github.dimasm61.zigether.qr;

/**
 * Null checks for the QR generator without {@code java.util.Objects}.
 *
 * <p>{@code Objects} only exists from API 19, so on Android 4.2/4.4 (Dalvik) the
 * vendored QR library would die with {@code NoClassDefFoundError} as soon as
 * the QR screen opens. This is the api16 build's replacement for
 * {@code Objects.requireNonNull}.
 */
final class Req {

    private Req() {
    }

    static <T> T nn(T o) {
        if (o == null) {
            throw new NullPointerException();
        }
        return o;
    }
}
