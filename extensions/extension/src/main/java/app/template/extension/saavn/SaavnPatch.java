package app.template.extension.saavn;

import android.media.AudioTrack;
import android.media.MediaMetadata;
import android.media.session.PlaybackState;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Entry points the patch injects into YouTube Music. Every hook is on an Android
 * framework call, not on YouTube's obfuscated classes:
 *
 * - MediaSession.setMetadata: what is playing (title, artist, album, length)
 * - MediaSession.setPlaybackState: playing or paused, position, speed
 * - AudioTrack.Builder.build and AudioTrack.setVolume: YouTube's own audio output,
 *   muted while JioSaavn's copy plays
 *
 * YouTube Music keeps playing as before: queue, seek bar, lyrics, notification.
 * Only the sound comes from JioSaavn, the same trick as the browser extension.
 *
 * No hook may throw into YouTube Music; any failure leaves YouTube's audio on.
 */
@SuppressWarnings("unused")
public final class SaavnPatch {

    private SaavnPatch() {
    }

    /** Every AudioTrack YouTube created, with the volume YouTube last asked for. */
    private static final Map<AudioTrack, Float> tracks = new WeakHashMap<>();
    private static volatile boolean youTubeMuted;

    /** Injection point, just before MediaSession.setMetadata(metadata). */
    public static void onSetMetadata(MediaMetadata metadata) {
        try {
            if (metadata == null) return;
            String title = firstText(metadata, MediaMetadata.METADATA_KEY_TITLE,
                    MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
            String artist = firstText(metadata, MediaMetadata.METADATA_KEY_ARTIST,
                    MediaMetadata.METADATA_KEY_ALBUM_ARTIST, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
            String album = firstText(metadata, MediaMetadata.METADATA_KEY_ALBUM);
            long durationMs = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION);
            SaavnPlayback.onTrack(title, artist, album, durationMs);
            QueueWatcher.onTrack();
        } catch (Throwable ex) {
            SaavnLog.e("onSetMetadata failure", ex);
        }
    }

    /** Injection point, just before MediaSession.setPlaybackState(state). */
    public static void onSetPlaybackState(PlaybackState state) {
        try {
            if (state == null) return;
            SaavnPlayback.onState(state.getState(), state.getPosition(),
                    state.getLastPositionUpdateTime(), state.getPlaybackSpeed());
            UpNext.onActiveItem(state.getActiveQueueItemId());
        } catch (Throwable ex) {
            SaavnLog.e("onSetPlaybackState failure", ex);
        }
    }

    /** Injection point, just before MediaSession.setQueue(queue). */
    public static void onSetQueue(List<?> queue) {
        try {
            UpNext.onQueue(queue);
        } catch (Throwable ex) {
            SaavnLog.e("onSetQueue failure", ex);
        }
    }

    /** Injection point. Replaces YouTube's AudioTrack.Builder.build() call. */
    public static AudioTrack buildAudioTrack(AudioTrack.Builder builder) {
        AudioTrack track = builder.build(); // Its exceptions are YouTube's to handle, as before.
        try {
            synchronized (tracks) {
                tracks.put(track, 1f);
            }
            if (youTubeMuted) track.setVolume(0f);
        } catch (Throwable ex) {
            SaavnLog.e("buildAudioTrack failure", ex);
        }
        return track;
    }

    /**
     * Injection point. Runs just before YouTube's AudioTrack.setVolume(volume) call and returns
     * the volume that call should apply. The call itself stays in place, so other patches that
     * hook it (Morphe's Sonos Cast) still find it, before or after this one.
     */
    public static float filterVolume(AudioTrack track, float volume) {
        try {
            synchronized (tracks) {
                tracks.put(track, volume);
            }
            // Ducking for a notification lowers YouTube's volume; JioSaavn's copy follows.
            SaavnPlayback.onYouTubeVolume(volume);
        } catch (Throwable ex) {
            SaavnLog.e("filterVolume failure", ex);
        }
        return youTubeMuted ? 0f : volume;
    }

    /**
     * Whether YouTube is playing through this phone's audio output, muted or not.
     * Not while casting: the cast device plays the sound, and no AudioTrack plays here.
     */
    static boolean isYouTubeAudioPlaying() {
        synchronized (tracks) {
            for (AudioTrack track : tracks.keySet()) {
                try {
                    if (track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) return true;
                } catch (Throwable ex) {
                    // A released track.
                }
            }
        }
        return false;
    }

    /** Mutes or restores YouTube's own audio output. */
    static void setYouTubeMuted(boolean muted) {
        if (youTubeMuted == muted) return;
        youTubeMuted = muted;
        List<Map.Entry<AudioTrack, Float>> snapshot;
        synchronized (tracks) {
            snapshot = new ArrayList<>(tracks.entrySet());
        }
        for (Map.Entry<AudioTrack, Float> entry : snapshot) {
            try {
                entry.getKey().setVolume(muted ? 0f : entry.getValue());
            } catch (Throwable ex) {
                // A released track; nothing to restore.
            }
        }
    }

    private static String firstText(MediaMetadata metadata, String... keys) {
        for (String key : keys) {
            CharSequence text = metadata.getText(key);
            if (text != null && text.length() > 0) return text.toString();
        }
        return "";
    }
}
