package app.template.extension.saavn;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Plays JioSaavn's copy of the current song in step with YouTube Music, and mutes
 * YouTube's own audio while the two are in sync.
 *
 * YouTube's player stays the clock: its MediaSession state (playing, position, speed)
 * says where JioSaavn's copy should be, and the copy is re-seeked when it drifts.
 * YouTube's audio comes straight back whenever anything is off: no match, the setting
 * is off for this connection, casting, a load error, a stall, or the copy ending early.
 *
 * Everything runs on one background thread, so no state here needs locking.
 */
final class SaavnPlayback {

    private SaavnPlayback() {
    }

    private static final long TICK_MS = 500;
    /** The browser extension's threshold; seeking and lyrics share YouTube's timeline. */
    private static final long MAX_DRIFT_MS = 300;
    /** Past this, YouTube's audio is heard until the copy is back in sync. */
    private static final long AUDIBLE_DRIFT_MS = 1000;
    private static final long RESEEK_COOLDOWN_MS = 1500;
    private static final long STALL_MS = 1500;
    /** YouTube plays the last moment itself when JioSaavn's copy is a little shorter. */
    private static final long END_MARGIN_MS = 300;
    /**
     * A jump back to the start of the song may be the next song starting before its
     * metadata arrives. The old copy is held silent this long to find out.
     */
    private static final long TRACK_CHANGE_HOLD_MS = 1500;
    /** Playing this long with no AudioTrack playing on the phone means casting. */
    private static final long NO_LOCAL_AUDIO_MS = 2000;

    private static final Handler handler;
    private static final ExecutorService network = Executors.newSingleThreadExecutor();

    static {
        HandlerThread thread = new HandlerThread("YTMusicHQ");
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    // What YouTube is playing.
    private static String trackKey = "";
    private static TrackMatcher.Track track;
    /** Bumped on every song change, so late callbacks for an earlier song are ignored. */
    private static int generation;
    private static boolean resolving;
    private static JioSaavn.Result result;
    /** A remembered link failed and was searched again; only once per song. */
    private static boolean relookedUp;

    // YouTube's player.
    private static int ytState = PlaybackState.STATE_NONE;
    private static long ytPosition;
    private static long ytUpdatedAt;
    private static float ytSpeed = 1f;
    /** When YouTube's AudioTrack was last seen playing, or YouTube last started playing. */
    private static long ytAudioSeenAt;
    private static float ytVolume = 1f;
    private static long holdUntil;

    // JioSaavn's copy.
    private static MediaPlayer player;
    private static boolean prepared;
    private static boolean failed;
    private static long durationMs;
    private static boolean seeking;
    private static long seekIssuedAt;
    private static long lastSeekAt;
    /** How far ahead to seek, learned from how long seeks take. */
    private static long seekLeadMs = 150;
    private static long lastPlayerPosition = -1;
    private static long lastPlayerMoveAt;
    private static boolean stalled;
    private static float appliedSpeed = 1f;
    private static boolean muted;

    private static final Runnable tick = SaavnPlayback::evaluate;

    // region Inputs, from any thread

    static void onTrack(String title, String artist, String album, long durationMs) {
        handler.post(() -> changeTrack(title, artist, album, durationMs));
    }

    static void onState(int state, long position, long updatedAt, float speed) {
        handler.post(() -> changeState(state, position, updatedAt, speed));
    }

    static void onYouTubeVolume(float volume) {
        handler.post(() -> {
            ytVolume = volume;
            if (player != null) player.setVolume(volume, volume);
        });
    }

    // endregion

    private static void changeTrack(String title, String artist, String album, long length) {
        String key = title + '\n' + artist + '\n' + Math.round(length / 1000.0);
        if (key.equals(trackKey)) return; // The same song; artwork or a like changed.
        trackKey = key;

        release();
        generation++;
        resolving = false;
        result = null;
        failed = false;
        relookedUp = false;
        holdUntil = 0;
        // Without a length there is nothing to match against yet; it comes in a later update.
        track = length > 0 && !title.isEmpty()
                ? new TrackMatcher.Track(title, artist.isEmpty()
                ? new ArrayList<>() : Collections.singletonList(artist), album, length / 1000.0)
                : null;
        // Puts the grey pill on the player page for the new song, if it isn't there yet.
        SaavnBadge.setHq(muted);
        evaluate();
    }

    private static void changeState(int state, long position, long updatedAt, float speed) {
        long previousExpected = expectedPosition();
        boolean wasPlaying = ytState == PlaybackState.STATE_PLAYING;
        ytState = state;
        ytPosition = position;
        ytUpdatedAt = updatedAt;
        ytSpeed = speed > 0 ? speed : 1f;
        if (!wasPlaying && state == PlaybackState.STATE_PLAYING) {
            // YouTube's output may take a moment to start; give it the grace period.
            ytAudioSeenAt = SystemClock.elapsedRealtime();
        }
        if (wasPlaying && position < 1500 && previousExpected > 5000 && player != null) {
            holdUntil = SystemClock.elapsedRealtime() + TRACK_CHANGE_HOLD_MS;
        }
        evaluate();
    }

    private static long expectedPosition() {
        if (ytState != PlaybackState.STATE_PLAYING) return ytPosition;
        return ytPosition + (long) ((SystemClock.elapsedRealtime() - ytUpdatedAt) * ytSpeed);
    }

    /** Brings JioSaavn's copy and YouTube's mute in line with everything known now. */
    private static void evaluate() {
        handler.removeCallbacks(tick);
        try {
            sync();
        } catch (Throwable ex) {
            SaavnLog.e("sync failure", ex);
            failed = true;
            release();
        }
        if (track != null && (ytState == PlaybackState.STATE_PLAYING || resolving)) {
            handler.postDelayed(tick, TICK_MS);
        }
    }

    private static void sync() {
        if (track == null || failed) {
            useYouTube();
            return;
        }
        if (!SaavnSettings.enabledNow() || !youTubePlaysHere()) {
            pausePlayer();
            useYouTube();
            return;
        }
        if (result == null) {
            if (!resolving) resolve();
            useYouTube();
            return;
        }
        if (result.url == null) {
            useYouTube();
            return;
        }
        if (player == null) createPlayer();
        if (!prepared) {
            useYouTube();
            return;
        }

        if (ytState != PlaybackState.STATE_PLAYING) {
            pausePlayer();
            // Paused or loading, both are silent anyway. Keeping the mute stops
            // YouTube's audio blipping in when playback resumes.
            if (ytState != PlaybackState.STATE_PAUSED && ytState != PlaybackState.STATE_BUFFERING) {
                useYouTube();
            }
            return;
        }

        long now = SystemClock.elapsedRealtime();
        if (now < holdUntil) {
            pausePlayer();
            useYouTube();
            return;
        }

        long expected = expectedPosition();
        if (expected >= durationMs - END_MARGIN_MS) {
            pausePlayer();
            useYouTube();
            return;
        }

        if (!player.isPlaying()) {
            seekTo(expected);
            player.start();
            lastPlayerPosition = -1;
            applySpeed();
            return; // Muted once the copy is seen moving in sync.
        }
        applySpeed();
        if (seeking) return;

        long position = player.getCurrentPosition();
        if (position != lastPlayerPosition) {
            lastPlayerPosition = position;
            lastPlayerMoveAt = now;
            if (stalled) {
                stalled = false;
                SaavnLog.i("JioSaavn copy moving again");
            }
        } else if (!stalled && now - lastPlayerMoveAt > STALL_MS) {
            stalled = true;
            SaavnLog.i("JioSaavn copy stalled, YouTube audio until it recovers");
        }
        if (stalled) {
            useYouTube();
            return;
        }

        long drift = position - expected;
        if (Math.abs(drift) > MAX_DRIFT_MS) {
            if (now - lastSeekAt > RESEEK_COOLDOWN_MS) {
                SaavnLog.i("Drift " + drift + " ms, re-seeking");
                seekTo(expected);
            }
            if (Math.abs(drift) > AUDIBLE_DRIFT_MS) useYouTube();
            return;
        }
        useSaavn();
    }

    /**
     * False once YouTube has been playing for a while without its AudioTrack playing on
     * this phone: casting. YouTube's own state can't tell, the session stays local.
     */
    private static boolean youTubePlaysHere() {
        if (ytState != PlaybackState.STATE_PLAYING) return true; // Nothing to judge by.
        long now = SystemClock.elapsedRealtime();
        if (SaavnPatch.isYouTubeAudioPlaying()) {
            ytAudioSeenAt = now;
            return true;
        }
        return now - ytAudioSeenAt < NO_LOCAL_AUDIO_MS;
    }

    private static void resolve() {
        resolving = true;
        final int requestGeneration = generation;
        final TrackMatcher.Track request = track;
        network.execute(() -> {
            JioSaavn.Result found = JioSaavn.resolve(request);
            handler.post(() -> {
                if (requestGeneration != generation) return;
                resolving = false;
                result = found;
                if (found.url == null) {
                    SaavnLog.i("YouTube audio for \"" + request.title + "\": " + found.reason);
                } else {
                    SaavnLog.i("JioSaavn " + found.kbps + " kbps for \"" + request.title + "\": \""
                            + found.title + "\" from " + found.album + (found.remembered ? " (remembered)" : ""));
                }
                evaluate();
            });
        });
    }

    private static void createPlayer() {
        Context context = SaavnSettings.context();
        final int playerGeneration = generation;
        final MediaPlayer created = new MediaPlayer();
        player = created;
        prepared = false;
        try {
            created.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            created.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK);
            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent", JioSaavn.USER_AGENT);
            created.setDataSource(context, Uri.parse(result.url), headers);

            // MediaPlayer calls back on the looper of the thread that created it: this one.
            created.setOnPreparedListener(mp -> {
                if (mp != player || playerGeneration != generation) return;
                prepared = true;
                durationMs = mp.getDuration();
                mp.setVolume(ytVolume, ytVolume);
                evaluate();
            });
            created.setOnSeekCompleteListener(mp -> {
                if (mp != player) return;
                seeking = false;
                long latency = SystemClock.elapsedRealtime() - seekIssuedAt;
                seekLeadMs = Math.max(0, Math.min(1500, (seekLeadMs + latency) / 2));
                lastPlayerPosition = -1;
                evaluate();
            });
            created.setOnInfoListener((mp, what, extra) -> {
                if (mp != player) return false;
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                    stalled = true;
                    useYouTube();
                } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                    stalled = false;
                    lastPlayerPosition = -1;
                    evaluate();
                }
                return false;
            });
            created.setOnCompletionListener(mp -> {
                if (mp != player) return;
                useYouTube();
            });
            created.setOnErrorListener((mp, what, extra) -> {
                if (mp != player) return true;
                if (result.remembered && !relookedUp) {
                    // A remembered link may have moved; search once more before giving up.
                    SaavnLog.i("Remembered JioSaavn link failed (" + what + ", " + extra + "), searching again");
                    relookedUp = true;
                    JioSaavn.forget(track);
                    result = null;
                    release();
                    evaluate();
                    return true;
                }
                SaavnLog.i("JioSaavn copy failed (" + what + ", " + extra + "), YouTube audio");
                failed = true;
                release();
                return true;
            });
            created.prepareAsync();
        } catch (Exception ex) {
            SaavnLog.e("Could not open the JioSaavn copy", ex);
            failed = true;
            release();
        }
    }

    private static void seekTo(long position) {
        long now = SystemClock.elapsedRealtime();
        seeking = true;
        seekIssuedAt = now;
        lastSeekAt = now;
        long target = Math.max(0, Math.min(position + seekLeadMs, durationMs));
        player.seekTo(target, MediaPlayer.SEEK_CLOSEST);
    }

    private static void applySpeed() {
        if (!player.isPlaying() || Math.abs(appliedSpeed - ytSpeed) < 0.001f) return;
        try {
            // Setting a speed on a paused MediaPlayer would start it, hence only while playing.
            player.setPlaybackParams(player.getPlaybackParams().setSpeed(ytSpeed));
            appliedSpeed = ytSpeed;
        } catch (Exception ex) {
            SaavnLog.e("Could not set speed " + ytSpeed, ex);
        }
    }

    private static void pausePlayer() {
        if (player != null && prepared && player.isPlaying()) player.pause();
        lastPlayerPosition = -1;
        stalled = false;
    }

    private static void release() {
        if (player != null) {
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
        prepared = false;
        seeking = false;
        stalled = false;
        lastPlayerPosition = -1;
        appliedSpeed = 1f;
        useYouTube();
    }

    private static void useSaavn() {
        if (muted) return;
        muted = true;
        SaavnPatch.setYouTubeMuted(true);
        SaavnBadge.setHq(true);
        SaavnLog.i("Playing JioSaavn " + result.kbps + " kbps: \"" + result.title + "\"");
    }

    private static void useYouTube() {
        if (!muted) return;
        muted = false;
        SaavnPatch.setYouTubeMuted(false);
        SaavnBadge.setHq(false);
        SaavnLog.i("Playing YouTube audio");
    }
}
