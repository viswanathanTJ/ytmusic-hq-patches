package app.template.extension.saavn;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Same-recording matching, ported from the browser extension's lib/matcher.js
 * (itself a port of BitChord's TrackMatcher). The rules are kept verbatim:
 *
 * - titles compared on their cleaned "core", brackets and dash tails split off
 * - a version marker (live, remix, acoustic, slowed …) on one side only refuses
 * - length within ±2 s, because JioSaavn's audio has to follow YouTube Music's
 *   playback position, so both must share one timeline
 * - at least one shared artist when both sides name one
 */
final class TrackMatcher {

    private TrackMatcher() {
    }

    static final double MAX_DRIFT_SEC = 2;

    private static final Set<String> VERSION_WORDS = new HashSet<>(Arrays.asList(
            "remix", "remixes", "rmx", "refix", "flip", "bootleg", "mashup", "medley",
            "live", "concert", "unplugged", "acoustic", "instrumental", "karaoke",
            "vocals", "vocal", "acapella", "acappella", "backing", "stems", "stem",
            "cover", "demo", "reprise", "remake", "rework", "extended", "edit",
            "version", "mix", "dub", "vip", "session", "sessions",
            "sped", "slowed", "reverb", "nightcore", "lofi", "orchestral", "symphonic",
            "part", "pt", "chapter",
            // Indian-catalogue takes: a "(Female)" or "(Sad)" version is a different recording.
            "unreleased", "female", "male", "duet", "sad", "reprised"
    ));
    private static final Set<String> TRAILING_TAKES = new HashSet<>(Arrays.asList(
            "instrumental", "karaoke", "acapella", "acappella", "remix", "rmx", "nightcore"
    ));
    private static final Set<String> NEUTRAL_SEGMENTS = new HashSet<>(Arrays.asList(
            "albumversion", "originalversion", "originalmix", "singleversion", "radioversion", "radioedit",
            "stereoversion", "monoversion", "studioversion", "fullversion", "standardversion", "explicitversion",
            "deluxeversion", "originaltrack", "officialaudio", "officialvideo", "audio", "lyricvideo",
            "officiallyricvideo", "lyrical", "lyricalvideo", "fullsong", "fullaudio", "audiosong"
    ));

    private static final Pattern ARTIST_SEPARATORS = Pattern.compile(
            "\\s*(?:[,&/;·|、，×]|\\band\\b|\\bx\\b|\\bvs\\.?\\b|\\bfeat\\.?\\b|\\bft\\.?\\b|\\bfeaturing\\b|\\bwith\\b)\\s*");
    private static final Pattern FEAT = Pattern.compile("\\s+(?:feat\\.?|ft\\.?|featuring)\\s.*$");
    private static final Pattern BRACKETED = Pattern.compile("[(\\[{]([^()\\[\\]{}]*)[)\\]}]");
    private static final Pattern DASH = Pattern.compile("\\s+[-–—|]\\s+");
    private static final Pattern NOT_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern FROM_CREDIT = Pattern.compile("^from\\b");
    private static final Pattern FEAT_SEGMENT = Pattern.compile("^(?:feat|ft|featuring|with)\\b");

    /** A track on either side of the comparison. */
    static final class Track {
        final String title;
        final List<String> artists;
        final String album;
        /** Length in seconds, NaN when unknown. */
        final double durationSec;

        Track(String title, List<String> artists, String album, double durationSec) {
            this.title = title == null ? "" : title;
            this.artists = artists == null ? new ArrayList<>() : artists;
            this.album = album == null ? "" : album;
            this.durationSec = durationSec;
        }
    }

    /** Why a candidate failed, in the order the gates run. */
    enum Reason { TITLE, VERSION, ARTIST, LENGTH }

    /** Points on a match; otherwise the first gate that failed. */
    static final class Verdict {
        final Integer points;
        final Reason reason;
        final double drift;

        private Verdict(Integer points, Reason reason, double drift) {
            this.points = points;
            this.reason = reason;
            this.drift = drift;
        }

        static Verdict match(int points) {
            return new Verdict(points, null, 0);
        }

        static Verdict fail(Reason reason) {
            return new Verdict(null, reason, Double.NaN);
        }

        static Verdict length(double drift) {
            return new Verdict(null, Reason.LENGTH, drift);
        }
    }

    private static final class ParsedTitle {
        final String core;
        final Set<String> versions;

        ParsedTitle(String core, Set<String> versions) {
            this.core = core;
            this.versions = versions;
        }
    }

    static String norm(String s) {
        if (s == null) return "";
        return Normalizer.normalize(s, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replace("&", " and ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static String compact(String s) {
        return NOT_WORD.matcher(norm(s)).replaceAll("");
    }

    private static List<String> words(String s) {
        List<String> out = new ArrayList<>();
        for (String w : NOT_WORD.split(norm(s))) {
            if (!w.isEmpty()) out.add(w);
        }
        return out;
    }

    private static ParsedTitle parseTitle(String title) {
        String t = norm(title)
                .replaceAll("[（【「『]", "(")
                .replaceAll("[）】」』]", ")");
        List<String> segments = new ArrayList<>();
        for (int pass = 0; pass < 3; pass++) {
            Matcher m = BRACKETED.matcher(t);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                segments.add(m.group(1));
                m.appendReplacement(sb, " ");
            }
            m.appendTail(sb);
            t = sb.toString();
        }
        String[] dash = DASH.split(t, -1);
        t = dash[0];
        segments.addAll(Arrays.asList(dash).subList(1, dash.length));
        t = FEAT.matcher(t).replaceAll("");

        Set<String> versions = new HashSet<>();
        for (String seg : segments) {
            String c = compact(seg);
            if (c.isEmpty() || NEUTRAL_SEGMENTS.contains(c)) continue;
            // Soundtrack credits, (From "Brahmastra"), name the film, not a take.
            if (FROM_CREDIT.matcher(norm(seg)).find()) continue;
            if (FEAT_SEGMENT.matcher(norm(seg)).find()) continue;
            for (String w : words(seg)) {
                if (VERSION_WORDS.contains(w)) versions.add(w);
            }
        }
        List<String> coreWords = words(t);
        if (coreWords.size() > 1) {
            String last = coreWords.get(coreWords.size() - 1);
            if (TRAILING_TAKES.contains(last)) {
                versions.add(last);
                coreWords.remove(coreWords.size() - 1);
            }
        }
        return new ParsedTitle(String.join("", coreWords), versions);
    }

    private static List<String> splitArtists(List<String> names) {
        List<String> out = new ArrayList<>();
        for (String name : names) {
            for (String part : ARTIST_SEPARATORS.split(norm(name))) {
                String c = compact(part);
                if (!c.isEmpty()) out.add(c);
            }
        }
        return out;
    }

    private static boolean artistsOverlap(List<String> a, List<String> b) {
        for (String x : a) {
            for (String y : b) {
                if (x.equals(y)) return true;
                if (x.length() > 3 && y.length() > 3 && (x.contains(y) || y.contains(x))) return true;
            }
        }
        return false;
    }

    /**
     * Whether [candidate] is the same recording as [target]. The gates run in order, so
     * {@link Reason#LENGTH} means everything else agreed: the same song, a different cut.
     */
    static Verdict diagnose(Track target, Track candidate) {
        ParsedTitle a = parseTitle(target.title);
        ParsedTitle b = parseTitle(candidate.title);
        if (a.core.isEmpty() || b.core.isEmpty()) return Verdict.fail(Reason.TITLE);
        boolean titleOk = a.core.equals(b.core)
                || (a.core.length() > 3 && b.core.length() > 3
                && (a.core.contains(b.core) || b.core.contains(a.core)));
        if (!titleOk) return Verdict.fail(Reason.TITLE);
        if (!a.versions.equals(b.versions)) return Verdict.fail(Reason.VERSION);

        List<String> ta = splitArtists(target.artists);
        List<String> ca = splitArtists(candidate.artists);
        int points = 100;
        if (!ta.isEmpty() && !ca.isEmpty()) {
            if (!artistsOverlap(ta, ca)) return Verdict.fail(Reason.ARTIST);
            points += new HashSet<>(ta).equals(new HashSet<>(ca)) ? 25 : 10;
        }

        double drift = Math.abs(target.durationSec - candidate.durationSec);
        // NaN, an unknown length, also fails here.
        if (!(drift <= MAX_DRIFT_SEC)) return Verdict.length(drift);

        points += drift <= 1 ? 40 : 20;
        if (a.core.equals(b.core)) points += 15;
        if (!target.album.isEmpty() && !candidate.album.isEmpty()
                && compact(target.album).equals(compact(candidate.album))) {
            points += 35;
        }
        return Verdict.match(points);
    }

    /** Search queries in BitChord's order: "<title> <first artist>", then the title alone. */
    static List<String> queries(Track target) {
        if (parseTitle(target.title).core.isEmpty()) return new ArrayList<>();
        String cleanTitle = BRACKETED.matcher(norm(target.title)).replaceAll(" ");
        cleanTitle = DASH.split(cleanTitle, -1)[0];
        cleanTitle = FEAT.matcher(cleanTitle).replaceAll("")
                .replaceAll("[^\\p{L}\\p{N}' ]+", " ")
                .replaceAll("\\s+", " ")
                .trim();
        String first = "";
        if (!target.artists.isEmpty()) {
            String[] named = ARTIST_SEPARATORS.split(norm(target.artists.get(0)));
            // Punctuation goes, like in the title: "G.V. Prakash" and "G. V. Prakash" must give
            // the same query, so a search prefetched from the YouTube channel name is reused.
            if (named.length > 0) first = named[0].replaceAll("[^\\p{L}\\p{N}' ]+", " ").replaceAll("\\s+", " ").trim();
        }
        Set<String> out = new LinkedHashSet<>();
        if (!first.isEmpty()) out.add((cleanTitle + " " + first).trim());
        if (!cleanTitle.isEmpty()) out.add(cleanTitle);
        return new ArrayList<>(out);
    }
}
