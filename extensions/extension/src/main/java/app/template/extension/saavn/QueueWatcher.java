package app.template.extension.saavn;

import android.content.Context;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Watches YouTube Music's queue (through {@link MorpheQueue}) and does two things when a
 * song changes:
 *
 * - "Prefer song version": a music video that starts is replaced by its song version in
 *   the same spot, so JioSaavn's 320 kbps copy can match it. A video you pick yourself
 *   stays a video: going from the song version to its music video is remembered, and that
 *   video is never swapped again in this session.
 * - When the next item is a music video that will be swapped, looks up its song version
 *   early. {@link UpNext} looks up every other next song.
 *
 * Both need Morphe's "Enable audio/video switch" patch, which hooks the queue.
 */
final class QueueWatcher {

    private QueueWatcher() {
    }

    /**
     * The queue's current item can still be the previous song when the new song's metadata
     * arrives, so each check waits this long after the latest metadata update.
     */
    private static final long SETTLE_MS = 1500;
    private static final long NEXT_RETRY_MS = 8000;
    private static final int NEXT_RETRIES = 3;

    private static final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private static ScheduledFuture<?> pending;

    // Only touched on the worker thread.
    private static String currentId;
    private static String previousId;
    private static String prefetchedId;
    private static int nextRetries;
    private static boolean loggedNoQueue;
    /** Music videos you switched to yourself; never swapped again. */
    private static final Set<String> keepAsVideo = new HashSet<>();

    /** Called on every metadata update; finds out on its own whether the song changed. */
    static synchronized void onTrack() {
        if (pending != null) pending.cancel(false);
        pending = worker.schedule(() -> {
            try {
                check();
            } catch (Throwable ex) {
                SaavnLog.e("Queue check failed", ex);
            }
        }, SETTLE_MS, TimeUnit.MILLISECONDS);
    }

    private static void check() throws Exception {
        boolean preferSong = SaavnSettings.preferSongVersion();
        if (!preferSong) return;
        boolean saavnOn = SaavnSettings.enabledNow();

        Object queue = MorpheQueue.get();
        if (queue == null) {
            if (!loggedNoQueue) {
                loggedNoQueue = true;
                SaavnLog.i("YouTube Music's queue isn't available yet");
            }
            return;
        }
        String id = MorpheQueue.currentId(queue);
        if (!SongVersion.isVideoId(id)) return;
        if (!id.equals(currentId)) {
            previousId = currentId;
            currentId = id;
            nextRetries = 0;
            if (preferSong && swapForSongVersion(queue, id)) return; // The next check sees the song version.
        }
        if (saavnOn && preferSong && !prefetchNextSongVersion(queue) && nextRetries < NEXT_RETRIES) {
            // A mix or radio fills the queue a little after its first song starts.
            nextRetries++;
            worker.schedule(QueueWatcher::retry, NEXT_RETRY_MS, TimeUnit.MILLISECONDS);
        }
    }

    private static void retry() {
        try {
            check();
        } catch (Throwable ex) {
            SaavnLog.e("Queue check failed", ex);
        }
    }

    /** @return Whether the queue was changed. */
    private static boolean swapForSongVersion(Object queue, String id) throws Exception {
        if (keepAsVideo.contains(id)) return false;
        SongVersion.Result result = SongVersion.lookupRemembered(id);
        if (!result.isMusicVideoWithSong()) {
            SaavnLog.i("Prefer song version: " + id + " is " + describe(result));
            return false;
        }
        if (result.songVersionId.equals(previousId)) {
            // You went from the song version to its video: that's your choice, keep it.
            keepAsVideo.add(id);
            SaavnLog.i("Keeping the music video you picked: \"" + result.title + "\"");
            return false;
        }
        Context context = SaavnSettings.context();
        if (context == null) return false;
        boolean switched = MorpheQueue.replaceCurrent(context, queue, id, result.songVersionId);
        SaavnLog.i((switched ? "Switched to the song version of \"" : "Could not switch to the song version of \"")
                + result.title + "\" (" + id + " -> " + result.songVersionId + ")");
        return switched;
    }

    /**
     * When the next item is a music video that will be swapped, looks up the song version
     * that will actually play. {@link UpNext} covers every other next song, from the media
     * session's queue, but it only knows the music video's title.
     *
     * @return False while the next item isn't in the queue yet.
     */
    private static boolean prefetchNextSongVersion(Object queue) throws Exception {
        String next = MorpheQueue.nextId(queue);
        if (!SongVersion.isVideoId(next)) return false;
        if (next.equals(prefetchedId)) return true;
        prefetchedId = next;

        SongVersion.Result item = SongVersion.lookupRemembered(next);
        if (!item.isMusicVideoWithSong() || keepAsVideo.contains(next)) return true;
        SongVersion.Result song = SongVersion.lookupRemembered(item.songVersionId);
        if (!song.isSong()) return true;
        JioSaavn.prefetch(song.title, song.artist());
        SaavnLog.i("Looked up the next song's song version early: \"" + song.title + "\" by " + song.artist());
        return true;
    }

    private static String describe(SongVersion.Result result) {
        if (SongVersion.VIDEO_TYPE.equals(result.type)) return "a music video without a song version";
        if (result.isSong()) return "the song version";
        return "not a music video";
    }
}
