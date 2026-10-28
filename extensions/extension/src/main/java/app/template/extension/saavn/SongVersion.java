package app.template.extension.saavn;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Whether a YouTube Music item is a music video, and which item is its song version.
 *
 * YouTube Music keeps the two as separate items: the official music video
 * (MUSIC_VIDEO_TYPE_OMV), often a longer cut, and the song from the album
 * (MUSIC_VIDEO_TYPE_ATV), which is the recording JioSaavn has.
 *
 * The lookup follows Morphe's EnableAudioVideoSwitchPatch (morphe-patches, GPLv3):
 * oEmbed for the item's title and channel, then a YouTube Music search whose results
 * carry each item's type. Blocking; call off the main thread.
 */
final class SongVersion {

    private SongVersion() {
    }

    static final String SONG_TYPE = "MUSIC_VIDEO_TYPE_ATV";
    static final String VIDEO_TYPE = "MUSIC_VIDEO_TYPE_OMV";

    private static final String OEMBED_URL = "https://www.youtube.com/oembed?format=json&url="
            + "https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3D";
    private static final String SEARCH_URL =
            "https://music.youtube.com/youtubei/v1/search?key=AIzaSyAOghZGza2MQSZkY_zfZ370N-PUdXEo8AI";
    private static final String USER_AGENT =
            "com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 14)";
    private static final int TIMEOUT_MS = 10_000;
    /** Title overlap a song version needs, so an unrelated search result is never swapped in. */
    private static final double MIN_TITLE_SCORE = 0.6;

    /** What a lookup found. */
    static final class Result {
        /** {@link #SONG_TYPE}, {@link #VIDEO_TYPE}, or empty when unknown. */
        final String type;
        /** For a music video, its song version's videoId; otherwise null. */
        final String songVersionId;
        /** The item's YouTube title and channel, e.g. "Believer" by "Imagine Dragons - Topic". */
        final String title;
        final String channel;

        Result(String type, String songVersionId, String title, String channel) {
            this.type = type;
            this.songVersionId = songVersionId;
            this.title = title;
            this.channel = channel;
        }

        boolean isMusicVideoWithSong() {
            return VIDEO_TYPE.equals(type) && songVersionId != null;
        }

        boolean isSong() {
            return SONG_TYPE.equals(type);
        }

        /** The artist as YouTube Music shows it for a song: the channel without " - Topic". */
        String artist() {
            return channel == null ? "" : channel.replaceFirst("(?i)\\s*-\\s*Topic\\s*$", "").trim();
        }

        JSONObject toJson() throws Exception {
            return new JSONObject().put("type", type).put("song", songVersionId)
                    .put("title", title).put("channel", channel);
        }

        static Result fromJson(JSONObject json) {
            return new Result(json.optString("type", ""), json.optString("song", null),
                    json.optString("title", ""), json.optString("channel", ""));
        }
    }

    /** What an item is rarely changes; kept on the phone this long. */
    private static final long KEEP_MS = 30 * LookupCache.DAY_MS;
    private static final String STORED_PREFIX = "song:";

    /** {@link #lookup}, remembered on the phone. Blocking. */
    static Result lookupRemembered(String videoId) throws Exception {
        JSONObject stored = LookupCache.get(STORED_PREFIX + videoId);
        if (stored != null) return Result.fromJson(stored);
        Result result = lookup(videoId);
        if (!result.type.isEmpty()) LookupCache.put(STORED_PREFIX + videoId, result.toJson(), KEEP_MS);
        return result;
    }

    private static final class Item {
        final String videoId;
        String type;
        String title;

        Item(String videoId, String type, String title) {
            this.videoId = videoId;
            this.type = type;
            this.title = title;
        }
    }

    static Result lookup(String videoId) throws Exception {
        JSONObject oembed = get(OEMBED_URL + videoId);
        String title = oembed.optString("title", "");
        String author = oembed.optString("author_name", "");
        if (title.trim().isEmpty()) return new Result("", null, title, author);

        Map<String, Item> items = new LinkedHashMap<>();
        collectItems(search(buildQuery(title, author)), "", items);

        Item self = items.get(videoId);
        String type = self == null ? "" : self.type;
        if (type.isEmpty() && author.trim().endsWith("- Topic")) type = SONG_TYPE;
        if (!VIDEO_TYPE.equals(type)) return new Result(type, null, title, author);

        Item best = null;
        double bestScore = -1;
        for (Item item : items.values()) {
            if (!SONG_TYPE.equals(item.type) || videoId.equals(item.videoId)) continue;
            double score = score(title, item.title);
            if (score > bestScore) {
                bestScore = score;
                best = item;
            }
        }
        String song = best != null && bestScore >= MIN_TITLE_SCORE ? best.videoId : null;
        return new Result(type, song, title, author);
    }

    static boolean isVideoId(String value) {
        if (value == null || value.length() != 11) return false;
        for (int i = 0; i < 11; i++) {
            char c = value.charAt(i);
            boolean valid = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!valid) return false;
        }
        return true;
    }

    // region Matching

    private static String buildQuery(String title, String author) {
        StringBuilder query = new StringBuilder(stripDecorations(title).trim());
        String channel = stripDecorations(author)
                .replaceFirst("(?i)\\s*-\\s*Topic\\s*$", "")
                .replaceFirst("(?i)\\s*VEVO\\s*$", "")
                .trim();
        if (!channel.isEmpty() && !channel.equalsIgnoreCase(query.toString())) {
            if (query.length() > 0) query.append(' ');
            query.append(channel);
        }
        return query.toString().replaceAll("\\s+", " ").trim();
    }

    private static String stripDecorations(String value) {
        if (value == null) return "";
        return value.replaceAll("\\s*[(\\[].*?[)\\]]", " ");
    }

    private static double score(String expected, String actual) {
        String left = normalize(expected);
        String right = normalize(actual);
        if (left.isEmpty() || right.isEmpty()) return 0;
        if (left.contains(right) || right.contains(left)) return 1;
        Set<String> a = new LinkedHashSet<>(Arrays.asList(left.split(" ")));
        Set<String> b = new LinkedHashSet<>(Arrays.asList(right.split(" ")));
        int common = 0;
        for (String token : a) {
            if (b.contains(token)) common++;
        }
        return (double) common / Math.min(a.size(), b.size());
    }

    private static String normalize(String value) {
        String text = stripDecorations(value).toLowerCase(Locale.ROOT);
        text = text.replaceAll("[^\\p{L}\\p{N} ]+", " ");
        return text.replaceAll("\\s+", " ").trim();
    }

    // endregion

    // region Search results

    private static void collectItems(Object node, String nearestTitle, Map<String, Item> out) {
        if (node instanceof JSONObject) {
            JSONObject object = (JSONObject) node;
            String ownTitle = directTitle(object);
            if (!ownTitle.isEmpty()) nearestTitle = ownTitle;
            Iterator<String> keys = object.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Object value = object.opt(key);
                if ("watchEndpoint".equals(key) && value instanceof JSONObject) {
                    addEndpoint((JSONObject) value, nearestTitle, out);
                } else {
                    collectItems(value, nearestTitle, out);
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray array = (JSONArray) node;
            for (int i = 0; i < array.length(); i++) collectItems(array.opt(i), nearestTitle, out);
        }
    }

    private static void addEndpoint(JSONObject endpoint, String nearestTitle, Map<String, Item> out) {
        String videoId = endpoint.optString("videoId", "");
        if (!isVideoId(videoId)) return;
        String type = "";
        JSONObject configs = endpoint.optJSONObject("watchEndpointMusicSupportedConfigs");
        JSONObject music = configs == null ? null : configs.optJSONObject("watchEndpointMusicConfig");
        if (music != null) type = music.optString("musicVideoType", "");

        Item existing = out.get(videoId);
        if (existing == null) {
            out.put(videoId, new Item(videoId, type, nearestTitle));
            return;
        }
        if (existing.type.isEmpty()) existing.type = type;
        if (existing.title.isEmpty()) existing.title = nearestTitle;
    }

    private static String directTitle(JSONObject object) {
        for (String key : new String[]{"title", "flexColumns", "primaryText", "secondaryText"}) {
            if (!object.has(key)) continue;
            String text = flatten(object.opt(key), 0);
            if (!text.isEmpty()) return text;
        }
        return "";
    }

    private static String flatten(Object value, int depth) {
        if (depth > 8) return "";
        if (value instanceof String) return (String) value;
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            if (object.has("simpleText")) return object.optString("simpleText", "");
            for (String key : new String[]{"runs", "flexColumns", "text"}) {
                if (!object.has(key)) continue;
                String text = flatten(object.opt(key), depth + 1);
                if (!text.isEmpty()) return text;
            }
            return "";
        }
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            StringBuilder builder = new StringBuilder();
            for (int i = 0; i < array.length(); i++) {
                String text = flatten(array.opt(i), depth + 1);
                if (text.isEmpty()) continue;
                if (builder.length() > 0) builder.append(' ');
                builder.append(text);
            }
            return builder.toString();
        }
        return "";
    }

    // endregion

    // region HTTP

    private static JSONObject get(String url) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestProperty("User-Agent", "Mozilla/5.0");
            return read(connection);
        } finally {
            connection.disconnect();
        }
    }

    private static JSONObject search(String query) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(SEARCH_URL).openConnection();
        try {
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] body = new JSONObject()
                    .put("query", query)
                    .put("context", new JSONObject().put("client", new JSONObject()
                            .put("clientName", "ANDROID_MUSIC")
                            .put("clientVersion", "7.27.52")
                            .put("androidSdkVersion", 34)
                            .put("hl", "en")
                            .put("gl", "US")))
                    .toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body);
            }
            return read(connection);
        } finally {
            connection.disconnect();
        }
    }

    private static JSONObject read(HttpURLConnection connection) throws Exception {
        int code = connection.getResponseCode();
        if (code >= 400) throw new IllegalStateException("HTTP " + code + " from " + connection.getURL().getHost());
        try (InputStream in = connection.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    // endregion
}
