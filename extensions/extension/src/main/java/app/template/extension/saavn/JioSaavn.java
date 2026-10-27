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

        private Result(String url, int kbps, String title, String album, String reason) {
            this.url = url;
            this.kbps = kbps;
            this.title = title;
            this.album = album;
            this.reason = reason;
        }

        static Result miss(String reason) {
            return new Result(null, 0, null, null, reason);
        }
    }

    private static final class CacheEntry {
        final long at;
        final Result result;

        CacheEntry(long at, Result result) {
            this.at = at;
            this.result = result;
        }
    }

    private static final Map<String, CacheEntry> cache =
            new LinkedHashMap<String, CacheEntry>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                    return size() > CACHE_SIZE;
                }
            };

    /** Blocking; call off the main thread. */
    static Result resolve(TrackMatcher.Track track) {
        String key = track.title + '|' + track.artists + '|' + Math.round(track.durationSec);
        synchronized (cache) {
            CacheEntry hit = cache.get(key);
            if (hit != null && System.currentTimeMillis() - hit.at < CACHE_MS) return hit.result;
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
        return result;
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
