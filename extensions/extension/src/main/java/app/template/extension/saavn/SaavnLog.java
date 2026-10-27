package app.template.extension.saavn;

import android.util.Log;

/** Logcat output under one tag: adb logcat -s YTMusicHQ */
final class SaavnLog {

    private SaavnLog() {
    }

    private static final String TAG = "YTMusicHQ";

    static void i(String message) {
        Log.i(TAG, message);
    }

    static void e(String message, Throwable ex) {
        Log.e(TAG, message, ex);
    }
}
