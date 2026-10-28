package app.template.extension.saavn;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * Resolves a YouTube Music track to JioSaavn's 320 kbps copy of the same recording.
 * The same flow as the browser extension's background.js and BitChord's JioSaavnService:
 * one search call, match, decrypt the media link locally, rewrite it to the 320 kbps file.
 *
 * Uses JioSaavn's private web API. There is no login or key; it can stop working whenever
 * JioSaavn changes it, and then every song simply stays on YouTube's audio.
 */
final class JioSaavn {

    private JioSaavn() {
    }

    private static final String API = "https://www.jiosaavn.com/api.php";
    /** JioSaavn's own web-player key, see BitChord JioSaavnService.decryptUrl. */
    private static final String DES_KEY = "38346591";
    static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36";
    private static final int TIMEOUT_MS = 10_000;
    private static final long CACHE_MS = 30 * 60 * 1000;
    private static final int CACHE_SIZE = 300;
    private static final Pattern RENDITION =
            Pattern.compile("_(48|96|160|320)\\.(mp4|aac|mp3)(?=[?#]|$)", Pattern.CASE_INSENSITIVE);

    /** The outcome of one lookup. */
    static final class Result {
        /** Stream URL, or null when nothing matched. */
        final String url;
        final int kbps;
        final String title;
        final String album;
        /** Why there is no URL, for the log. */
        final String reason;
        /** Remembered from an earlier lookup rather than searched just now. */
        final boolean remembered;

        private Result(String url, int kbps, String title, String album, String reason, boolean remembered) {
            this.url = url;
            this.kbps = kbps;
            this.title = title;
            this.album = album;
            this.reason = reason;
            this.remembered = remembered;
        }

        private Result(String url, int kbps, String title, String album, String reason) {
            this(url, kbps, title, album, reason, false);
        }

        static Result miss(String reason) {
            return new Result(null, 0, null, null, reason);
        }

        JSONObject toJson() throws Exception {
            return new JSONObject().put("url", url).put("kbps", kbps).put("title", title)
                    .put("album", album).put("reason", reason);
        }

        static Result fromJson(JSONObject json) {
            return new Result(json.optString("url", null), json.optInt("kbps"), json.optString("title", null),
                    json.optString("album", null), json.optString("reason", null), true);
        }
    }

    private static final class CacheEntry {
        final long at;
        final Result result;
        final JSONArray rows;

        CacheEntry(long at, Result result) {
            this.at = at;
            this.result = result;
            this.rows = null;
        }

        CacheEntry(long at, JSONArray rows) {
            this.at = at;
            this.result = null;
            this.rows = rows;
        }
    }

    /** Lookups kept on the phone; a match's stream link doesn't expire, a miss may stop being one. */
    private static final String STORED_PREFIX = "saavn:";
    private static final long KEEP_MATCH_MS = 30 * LookupCache.DAY_MS;
    private static final long KEEP_MISS_MS = 3 * LookupCache.DAY_MS;
    private static final int SEARCH_CACHE_SIZE = 50;

    private static final Map<String, CacheEntry> cache = lru(CACHE_SIZE);
    /** Raw search results by query, from playing songs and from prefetching the next one. */
    private static final Map<String, CacheEntry> searches = lru(SEARCH_CACHE_SIZE);

    private static Map<String, CacheEntry> lru(int maxEntries) {
        return new LinkedHashMap<String, CacheEntry>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                return size() > maxEntries;
            }
        };
    }

    private static String key(TrackMatcher.Track track) {
        return track.title + '|' + track.artists + '|' + Math.round(track.durationSec);
    }

    /** Blocking; call off the main thread. */
    static Result resolve(TrackMatcher.Track track) {
        String key = key(track);
        synchronized (cache) {
            CacheEntry hit = cache.get(key);
            if (hit != null && System.currentTimeMillis() - hit.at < CACHE_MS) return hit.result;
        }
        JSONObject stored = LookupCache.get(STORED_PREFIX + key);
        if (stored != null) {
            Result remembered = Result.fromJson(stored);
            synchronized (cache) {
                cache.put(key, new CacheEntry(System.currentTimeMillis(), remembered));
            }
            return remembered;
        }

        Result result;
        try {
            result = lookup(track);
        } catch (Exception ex) {
            // Not cached: a network error should be retried on the next play.
            return Result.miss("lookup failed: " + ex);
        }
        synchronized (cache) {
            cache.put(key, new CacheEntry(System.currentTimeMillis(), result));
        }
        try {
            LookupCache.put(STORED_PREFIX + key, result.toJson(),
                    result.url != null ? KEEP_MATCH_MS : KEEP_MISS_MS);
        } catch (Exception ex) {
            SaavnLog.e("Could not remember lookup", ex);
        }
        return result;
    }

    /** Drops a remembered result, e.g. when its stream link stopped working. */
    static void forget(TrackMatcher.Track track) {
        String key = key(track);
        synchronized (cache) {
            cache.remove(key);
        }
        LookupCache.remove(STORED_PREFIX + key);
    }

    /**
     * Runs the searches for a song that plays later, so when it starts only the local
     * length check is left. The length isn't known yet, so nothing is matched or stored
     * here; the search results are kept for {@link #CACHE_MS}. Blocking.
     */
    static void prefetch(String title, String artist) {
        TrackMatcher.Track track = new TrackMatcher.Track(title,
                artist.isEmpty() ? new ArrayList<>() : java.util.Collections.singletonList(artist), "", Double.NaN);
        try {
            for (String query : TrackMatcher.queries(track)) search(query);
        } catch (Exception ex) {
            SaavnLog.e("Prefetch failed for \"" + title + "\"", ex);
        }
    }

    private static Result lookup(TrackMatcher.Track track) throws Exception {
        int bestPoints = Integer.MIN_VALUE;
        TrackMatcher.Track best = null;
        String bestEncrypted = null;
        boolean bestSupports320 = false;
        // Same song, every other gate passed, only the length is off:
        // usually a music video against the album track.
        double nearMissDrift = Double.NaN;
        TrackMatcher.Track nearMiss = null;

        for (String query : TrackMatcher.queries(track)) {
            JSONArray rows = search(query);
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                String type = row.optString("type", "");
                if (!type.isEmpty() && !type.equals("song")) continue;

                JSONObject info = row.optJSONObject("more_info");
                if (info == null) info = new JSONObject();
                List<String> artists = new ArrayList<>();
                JSONObject artistMap = info.optJSONObject("artistMap");
                JSONArray primary = artistMap == null ? null : artistMap.optJSONArray("primary_artists");
                if (primary != null) {
                    for (int a = 0; a < primary.length(); a++) {
                        JSONObject artist = primary.optJSONObject(a);
                        if (artist != null) artists.add(decodeEntities(artist.optString("name")));
                    }
                }
                double duration;
                try {
                    duration = Double.parseDouble(info.optString("duration"));
                } catch (NumberFormatException ex) {
                    duration = Double.NaN;
                }
                TrackMatcher.Track candidate = new TrackMatcher.Track(
                        decodeEntities(row.optString("title")),
                        artists,
                        decodeEntities(info.optString("album")),
                        duration);

                TrackMatcher.Verdict verdict = TrackMatcher.diagnose(track, candidate);
                String encrypted = info.optString("encrypted_media_url", "");
                if (verdict.points != null && !encrypted.isEmpty()) {
                    if (verdict.points > bestPoints) {
                        bestPoints = verdict.points;
                        best = candidate;
                        bestEncrypted = encrypted;
                        bestSupports320 = "true".equals(info.optString("320kbps"));
                    }
                } else if (verdict.reason == TrackMatcher.Reason.LENGTH && !Double.isNaN(verdict.drift)
                        && (nearMiss == null || verdict.drift < nearMissDrift)) {
                    nearMiss = candidate;
                    nearMissDrift = verdict.drift;
                }
            }
            if (best != null) break; // The first query that finds the recording is enough.
        }

        if (best == null) {
            if (nearMiss != null) {
                return Result.miss("different cut: " + clock(track.durationSec) + " here, "
                        + clock(nearMiss.durationSec) + " on JioSaavn (likely the music video)");
            }
            return Result.miss("no matching recording on JioSaavn");
        }

        String plain = decrypt(bestEncrypted);
        Matcher m = RENDITION.matcher(plain);
        if (!m.find()) return new Result(plain, 0, best.title, best.album, null);
        if (!bestSupports320) {
            return new Result(plain, Integer.parseInt(m.group(1)), best.title, best.album, null);
        }
        String url = plain.substring(0, m.start()) + "_320." + m.group(2) + plain.substring(m.end());
        return new Result(url, 320, best.title, best.album, null);
    }

    private static JSONArray search(String query) throws Exception {
        synchronized (searches) {
            CacheEntry hit = searches.get(query);
            if (hit != null && System.currentTimeMillis() - hit.at < CACHE_MS) return hit.rows;
        }
        JSONArray rows = searchNow(query);
        synchronized (searches) {
            searches.put(query, new CacheEntry(System.currentTimeMillis(), rows));
        }
        return rows;
    }

    private static JSONArray searchNow(String query) throws Exception {
        String url = API + "?__call=search.getResults&_format=json&_marker=0&api_version=4"
                + "&ctx=android&p=1&n=15&q=" + URLEncoder.encode(query, "UTF-8");
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Accept-Language", "en-IN,en;q=0.9");
            connection.setRequestProperty("Cookie", "explicit_content=1");
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) throw new IllegalStateException("JioSaavn search HTTP " + code);
            JSONObject body = new JSONObject(readAll(connection.getInputStream()));
            JSONArray results = body.optJSONArray("results");
            return results == null ? new JSONArray() : results;
        } finally {
            connection.disconnect();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = stream.read(buffer)) != -1) out.write(buffer, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** encrypted_media_url is base64 of a DES-ECB, PKCS5-padded string. */
    private static String decrypt(String encrypted) throws Exception {
        Cipher cipher = Cipher.getInstance("DES/ECB/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(DES_KEY.getBytes(StandardCharsets.UTF_8), "DES"));
        byte[] plain = cipher.doFinal(Base64.decode(encrypted, Base64.DEFAULT));
        String url = new String(plain, StandardCharsets.UTF_8).trim();
        // The app does not allow cleartext traffic; the CDN serves the same file over https.
        return url.startsWith("http://") ? "https://" + url.substring("http://".length()) : url;
    }

    private static String decodeEntities(String s) {
        if (s == null) return "";
        return s.replace("&quot;", "\"").replace("&#039;", "'").replace("&#39;", "'")
                .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">");
    }

    private static String clock(double sec) {
        long s = Math.round(Double.isNaN(sec) ? 0 : sec);
        return String.format(java.util.Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }
}
