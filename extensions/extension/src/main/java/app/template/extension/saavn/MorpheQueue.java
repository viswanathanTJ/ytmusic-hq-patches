package app.template.extension.saavn;

import android.content.Context;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * YouTube Music's play queue, through the hook Morphe's "Enable audio/video switch" patch
 * adds to it (EnableAudioVideoSwitchPatch.QueueAccess, morphe-patches, GPLv3).
 *
 * This bundle uses that hook by reflection instead of hooking the queue a second time,
 * which would collide with Morphe's patch. Everything returns null or false when the
 * patch isn't in this build, so callers just skip what needs the queue.
 *
 * Morphe Patches 1.48.0 adds the queue methods to YouTube Music's queue class but only
 * hands the queue to its jam bridge (YouTubeMusicBridge.capture), not to the switch patch.
 * The same object implements both, so the jam bridge's copy is used when the switch
 * patch's own is empty.
 */
final class MorpheQueue {

    private MorpheQueue() {
    }

    private static final String SWITCH_CLASS = "app.morphe.extension.music.patches.EnableAudioVideoSwitchPatch";
    private static final String ACCESS_CLASS = SWITCH_CLASS + "$QueueAccess";
    private static final String JAM_BRIDGE_CLASS = "app.morphe.extension.music.patches.jam.YouTubeMusicBridge";

    private static boolean lookedUp;
    private static Class<?> access;
    private static Field switchQueue;
    private static Field jamQueue;
    private static Method currentId;
    private static Method switchInQueue;
    private static Method items;
    private static Method currentIndex;
    private static Method videoId;

    /** The queue, or null when Morphe's patch isn't in this build or the queue isn't created yet. */
    static synchronized Object get() {
        if (!lookedUp) {
            lookedUp = true;
            try {
                Class<?> switchClass = Class.forName(SWITCH_CLASS);
                access = Class.forName(ACCESS_CLASS);
                switchQueue = accessible(switchClass.getDeclaredField("queue"));
                currentId = accessible(switchClass.getDeclaredMethod("currentQueueVideoId", access));
                switchInQueue = accessible(switchClass.getDeclaredMethod("switchInQueue",
                        Context.class, access, String.class, String.class));
                items = access.getMethod("patch_atvItems");
                currentIndex = access.getMethod("patch_atvCurrentIndex");
                videoId = access.getMethod("patch_atvVideoId", Object.class);
            } catch (Throwable ex) {
                access = null;
                SaavnLog.e("The queue needs Morphe's \"Enable audio/video switch\" patch", ex);
            }
            try {
                jamQueue = accessible(Class.forName(JAM_BRIDGE_CLASS).getDeclaredField("queue"));
            } catch (Throwable ex) {
                jamQueue = null; // No jam patch in this build.
            }
        }
        if (access == null) return null;
        Object queue = referent(switchQueue);
        if (queue == null) queue = referent(jamQueue);
        return access.isInstance(queue) ? queue : null;
    }

    /** The videoId playing now. */
    static String currentId(Object queue) {
        try {
            return (String) currentId.invoke(null, queue);
        } catch (Throwable ex) {
            return null;
        }
    }

    /** The videoId that plays after the current one, or null at the end of the queue. */
    static String nextId(Object queue) {
        try {
            Object[] all = (Object[]) items.invoke(queue);
            int next = (Integer) currentIndex.invoke(queue) + 1;
            // A mix adds its next song to this list only as the current one starts.
            if (all == null || next <= 0 || next >= all.length) return null;
            return (String) videoId.invoke(queue, all[next]);
        } catch (Throwable ex) {
            SaavnLog.e("Queue: could not read the next song", ex);
            return null;
        }
    }

    /**
     * Replaces the current item with [targetId] in place, keeping the rest of the queue.
     * Blocks for up to a few seconds; call off the main thread.
     */
    static boolean replaceCurrent(Context context, Object queue, String currentId, String targetId) {
        try {
            return (Boolean) switchInQueue.invoke(null, context, queue, currentId, targetId);
        } catch (Throwable ex) {
            SaavnLog.e("Queue switch failed", ex);
            return false;
        }
    }

    private static <T extends java.lang.reflect.AccessibleObject> T accessible(T member) {
        member.setAccessible(true);
        return member;
    }

    private static Object referent(Field weakReferenceField) {
        if (weakReferenceField == null) return null;
        try {
            Object reference = weakReferenceField.get(null);
            return reference instanceof WeakReference ? ((WeakReference<?>) reference).get() : null;
        } catch (IllegalAccessException ex) {
            return null;
        }
    }
}
