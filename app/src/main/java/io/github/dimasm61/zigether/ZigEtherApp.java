package io.github.dimasm61.zigether;

import android.app.Application;

/**
 * Process entry point: initializes the log sink and installs the crash handler
 * before any activity or service exists, so a crash during startup is recorded too.
 */
public final class ZigEtherApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        LogSink.init(this);
        Crash.install(this);
        int crashes = Crash.count();
        if (crashes > 0) {
            LogSink.w("Crash", "previous runs left " + crashes
                    + " crash report(s); they are shown at the end of the Log dialog");
        }
    }
}
