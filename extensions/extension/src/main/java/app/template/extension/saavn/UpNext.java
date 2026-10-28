package app.template.extension.saavn;

import android.media.MediaDescription;
import android.media.session.MediaSession;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Looks up the next song while the current one plays, so it switches to JioSaavn's
 * 320 kbps copy sooner when it starts.
 *
 * The next song comes from the "Up next" queue YouTube Music publishes to its media
 * session (for the lock screen and Android Auto): title and artist of each song, mix and
 * radio suggestions included. The playing entry is the playback state's active queue item.
 *
 * Only JioSaavn's search runs early, because the song's length isn't known until it plays.
 * When it starts, the match against its length is done on the phone with no network call.
 * Only when JioSaavn 320 kbps is on for the connection in use.
 */
final class UpNext {

    private UpNext() {
    }

    private static final class Entry {
        final long queueId;
        final String title;
        final String artist;

        Entry(long queueId, String title, String artist) {
            this.queueId = queueId;
            this.title = title;
            this.artist = artist;
        }
    }

    private static final ExecutorService worker = Executors.newSingleThreadExecutor();

    // Only touched on the worker thread.
    private static List<Entry> queue = new ArrayList<>();
    private static long activeId = MediaSession.QueueItem.UNKNOWN_ID;
    private static String prefetched;

    /** From MediaSession.setQueue. Any thread. */
    static void onQueue(List<?> items) {
        List<Entry> copy = new ArrayList<>();
        if (items != null) {
            for (Object item : items) {
                if (!(item instanceof MediaSession.QueueItem)) continue;
                MediaSession.QueueItem queueItem = (MediaSession.QueueItem) item;
                MediaDescription description = queueItem.getDescription();
                copy.add(new Entry(queueItem.getQueueId(),
                        text(description.getTitle()), artist(text(description.getSubtitle()))));
            }
        }
        run(() -> {
            if (copy.size() != queue.size()) SaavnLog.i("Up next: " + copy.size() + " songs");
            queue = copy;
            prefetchNext();
        });
    }

    /** From each playback state. Any thread. */
    static void onActiveItem(long queueId) {
        run(() -> {
            if (queueId == activeId) return;
            activeId = queueId;
            prefetchNext();
        });
    }

    private static void run(Runnable task) {
        worker.execute(() -> {
            try {
                task.run();
            } catch (Throwable ex) {
                SaavnLog.e("Up next failed", ex);
            }
        });
    }

    private static void prefetchNext() {
        if (activeId == MediaSession.QueueItem.UNKNOWN_ID) return;
        Entry next = null;
        for (int i = 0; i < queue.size() - 1; i++) {
            if (queue.get(i).queueId == activeId) {
                next = queue.get(i + 1);
                break;
            }
        }
        if (next == null || next.title.isEmpty()) return;
        String key = next.title + '\n' + next.artist;
        if (key.equals(prefetched) || !SaavnSettings.enabledNow()) return;
        prefetched = key;
        JioSaavn.prefetch(next.title, next.artist);
        SaavnLog.i("Looked up the next song early: \"" + next.title + "\" by " + next.artist);
    }

    private static String text(CharSequence value) {
        return value == null ? "" : value.toString().trim();
    }

    /** The subtitle may add more after a bullet ("Artist • Album"); the artist comes first. */
    private static String artist(String subtitle) {
        int bullet = subtitle.indexOf('•');
        return (bullet >= 0 ? subtitle.substring(0, bullet) : subtitle).trim();
    }
}
