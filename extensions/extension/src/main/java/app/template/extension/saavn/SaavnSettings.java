package app.template.extension.saavn;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.SystemClock;

/**
 * The switches under Morphe settings > Player > JioSaavn 320 kbps: Wi-Fi, mobile data,
 * and "Prefer song version".
 *
 * The preferences are declared as a Morphe add-on (see the patch), so Morphe's settings
 * screen saves them straight into its own SharedPreferences file without a registered
 * Morphe Setting. The keys and defaults here must match the patch's declaration.
 */
final class SaavnSettings {

    private SaavnSettings() {
    }

    /** Morphe's settings file, app.morphe.extension.shared.settings.Setting.preferences. */
    private static final String PREFERENCES_NAME = "morphe_prefs";
    static final String KEY_WIFI = "ythq_saavn_320_wifi";
    static final String KEY_MOBILE = "ythq_saavn_320_mobile";
    static final String KEY_PREFER_SONG = "ythq_prefer_song_version";
    static final boolean DEFAULT_WIFI = true;
    static final boolean DEFAULT_MOBILE = false;
    static final boolean DEFAULT_PREFER_SONG = false;

    /** Connectivity is a binder call; the answer is reused for this long. */
    private static final long NETWORK_CHECK_MS = 2000;
    private static long networkCheckedAt = -NETWORK_CHECK_MS;
    private static boolean onMobileData;

    private static Context context;
    private static SharedPreferences preferences;

    /** The application context, without depending on another patch bundle's extension. */
    @SuppressLint("PrivateApi")
    static Context context() {
        if (context == null) {
            try {
                context = (Context) Class.forName("android.app.ActivityThread")
                        .getMethod("currentApplication")
                        .invoke(null);
            } catch (Exception ex) {
                SaavnLog.e("No application context", ex);
            }
        }
        return context;
    }

    private static synchronized SharedPreferences preferences() {
        if (preferences == null) {
            Context ctx = context();
            if (ctx == null) return null;
            preferences = ctx.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE);
        }
        return preferences;
    }

    /** Whether JioSaavn 320 kbps is switched on for the connection in use right now. */
    static boolean enabledNow() {
        SharedPreferences prefs = preferences();
        if (prefs == null) return false;
        boolean wifi = prefs.getBoolean(KEY_WIFI, DEFAULT_WIFI);
        boolean mobile = prefs.getBoolean(KEY_MOBILE, DEFAULT_MOBILE);
        if (wifi == mobile) return wifi; // No need to ask which connection.
        return isOnMobileData(context()) ? mobile : wifi;
    }

    /** Whether a music video should be swapped for its song version when it starts. */
    static boolean preferSongVersion() {
        SharedPreferences prefs = preferences();
        return prefs != null && prefs.getBoolean(KEY_PREFER_SONG, DEFAULT_PREFER_SONG);
    }

    /**
     * Mobile data is a cellular connection. Wi-Fi and Ethernet count as Wi-Fi.
     * Anything else (a VPN hiding its transport, Bluetooth tethering) is judged
     * by whether Android treats it as metered.
     */
    private static synchronized boolean isOnMobileData(Context ctx) {
        long now = SystemClock.elapsedRealtime();
        if (now - networkCheckedAt < NETWORK_CHECK_MS) return onMobileData;
        networkCheckedAt = now;
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network network = cm.getActiveNetwork();
            NetworkCapabilities caps = network == null ? null : cm.getNetworkCapabilities(network);
            if (caps == null) {
                onMobileData = false;
            } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                onMobileData = false;
            } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                onMobileData = true;
            } else {
                onMobileData = cm.isActiveNetworkMetered();
            }
        } catch (Exception ex) {
            SaavnLog.e("Connectivity check failed", ex);
            onMobileData = true; // The cautious answer: mobile data is usually the switch left off.
        }
        return onMobileData;
    }
}
