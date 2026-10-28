package app.template.extension.saavn;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Lookup results kept on the phone across app restarts, so a song that comes round again
 * switches to 320 kbps without searching. Only small JSON (a stream URL and a few names,
 * about 300 bytes a song), never audio.
 *
 * Each entry carries its own expiry. Past {@link #MAX_ENTRIES} the oldest are dropped.
 */
final class LookupCache {

    private LookupCache() {
    }

    static final long DAY_MS = 24L * 60 * 60 * 1000;
    private static final String PREFERENCES_NAME = "ythq_lookup_cache";
    private static final int MAX_ENTRIES = 3000;
    private static final int PRUNE_TO = 2500;

    private static SharedPreferences preferences;

    private static synchronized SharedPreferences preferences() {
        if (preferences == null) {
            Context context = SaavnSettings.context();
            if (context == null) return null;
            preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE);
        }
        return preferences;
    }

    /** The stored value, or null when missing or expired. */
    static synchronized JSONObject get(String key) {
        SharedPreferences prefs = preferences();
        if (prefs == null) return null;
        String stored = prefs.getString(key, null);
        if (stored == null) return null;
        try {
            JSONObject entry = new JSONObject(stored);
            if (System.currentTimeMillis() > entry.getLong("until")) {
                prefs.edit().remove(key).apply();
                return null;
            }
            return entry.getJSONObject("value");
        } catch (Exception ex) {
            prefs.edit().remove(key).apply();
            return null;
        }
    }

    static synchronized void put(String key, JSONObject value, long keepMs) {
        SharedPreferences prefs = preferences();
        if (prefs == null) return;
        try {
            long now = System.currentTimeMillis();
            JSONObject entry = new JSONObject().put("at", now).put("until", now + keepMs).put("value", value);
            SharedPreferences.Editor editor = prefs.edit().putString(key, entry.toString());
            Map<String, ?> all = prefs.getAll();
            if (all.size() >= MAX_ENTRIES) prune(all, editor);
            editor.apply();
        } catch (Exception ex) {
            SaavnLog.e("Could not save lookup", ex);
        }
    }

    static synchronized void remove(String key) {
        SharedPreferences prefs = preferences();
        if (prefs != null) prefs.edit().remove(key).apply();
    }

    /** Drops the oldest entries until {@link #PRUNE_TO} are left. */
    private static void prune(Map<String, ?> all, SharedPreferences.Editor editor) {
        List<Map.Entry<Long, String>> byAge = new ArrayList<>();
        for (Map.Entry<String, ?> entry : all.entrySet()) {
            long at = 0;
            try {
                at = new JSONObject(String.valueOf(entry.getValue())).optLong("at");
            } catch (Exception ignored) {
            }
            byAge.add(new java.util.AbstractMap.SimpleEntry<>(at, entry.getKey()));
        }
        Collections.sort(byAge, (a, b) -> Long.compare(a.getKey(), b.getKey()));
        for (int i = 0; i < byAge.size() - PRUNE_TO; i++) editor.remove(byAge.get(i).getValue());
    }
}
