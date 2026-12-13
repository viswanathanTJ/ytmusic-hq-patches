package app.template.patches.music.saavn

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.methodCall
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

/*
 * Every hook is on a call to an Android framework method. Framework names are not
 * obfuscated, so these keep matching across YouTube Music versions as long as the
 * app still makes the call.
 *
 * Patch extensions (Morphe's own and this bundle's) make some of the same calls, for
 * Morphe's offline player and lock screen lyrics, so their classes are skipped.
 */

private fun isAppClass(classDef: ClassDef) =
    !classDef.type.startsWith("Lapp/morphe/") && !classDef.type.startsWith("Lapp/template/")

/**
 * MediaSessionCompat publishing the now-playing metadata (title, artist, album, length)
 * to the framework session behind the notification.
 *
 * YouTube Music 9.20.53: a static method of `ii`, `invoke-virtual {p0, p1}`.
 */
internal object MediaSessionSetMetadataFingerprint : Fingerprint(
    filters = listOf(
        methodCall(definingClass = "Landroid/media/session/MediaSession;", name = "setMetadata"),
    ),
    custom = { _, classDef -> isAppClass(classDef) },
)

/**
 * MediaSessionCompat publishing the playback state: playing or paused, position, speed.
 * Updated on every play, pause, seek and buffering change.
 *
 * YouTube Music 9.20.53: a static method of `ii`, `invoke-virtual {p0, p1}`.
 */
internal object MediaSessionSetPlaybackStateFingerprint : Fingerprint(
    filters = listOf(
        methodCall(definingClass = "Landroid/media/session/MediaSession;", name = "setPlaybackState"),
    ),
    custom = { _, classDef -> isAppClass(classDef) },
)

/**
 * MediaSessionCompat publishing the "Up next" queue: the songs that follow, with their
 * titles and artists, mix and radio suggestions included. Used to look up the next song
 * before it starts.
 *
 * YouTube Music 9.20.53: two methods of `ii`, one per way the queue is set.
 */
internal object MediaSessionSetQueueFingerprint : Fingerprint(
    filters = listOf(
        methodCall(definingClass = "Landroid/media/session/MediaSession;", name = "setQueue"),
    ),
    custom = { _, classDef -> isAppClass(classDef) },
)

/**
 * The audio sink creating its AudioTrack, the output YouTube's sound plays through.
 *
 * YouTube Music 9.20.53: `daw`, the AudioTrack provider used by `DefaultAudioSink`.
 */
internal object AudioTrackBuildFingerprint : Fingerprint(
    filters = listOf(
        methodCall(definingClass = "Landroid/media/AudioTrack\$Builder;", name = "build"),
    ),
    custom = { _, classDef -> isAppClass(classDef) },
)

/**
 * The main activity, which holds the player page. The class name is not obfuscated.
 */
internal object MusicActivityOnCreateFingerprint : Fingerprint(
    definingClass = "Lcom/google/android/apps/youtube/music/activities/MusicActivity;",
    name = "onCreate",
    returnType = "V",
    parameters = listOf("Landroid/os/Bundle;"),
)

/**
 * YouTube's `AudioTrack.setVolume(F)I` call, or the same call after Morphe's Sonos Cast patch
 * replaced it with its static `setVolume(AudioTrack, F)I`. Both take the track in register C
 * and the volume in register D.
 */
internal fun isAudioTrackSetVolumeCall(instruction: Instruction): Boolean {
    val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference ?: return false
    if (reference.name != "setVolume" || reference.returnType != "I") return false
    val parameters = reference.parameterTypes.map { it.toString() }
    return when (instruction.opcode) {
        Opcode.INVOKE_VIRTUAL ->
            reference.definingClass == "Landroid/media/AudioTrack;" && parameters == listOf("F")
        Opcode.INVOKE_STATIC -> parameters == listOf("Landroid/media/AudioTrack;", "F")
        else -> false
    }
}

/**
 * The audio sink applying its volume. Also how audio focus ducking lowers the sound.
 *
 * YouTube Music 9.20.53: `dbn.V()V`; 9.35.54: `ccb.T()V` (DefaultAudioSink).
 */
internal object AudioTrackSetVolumeFingerprint : Fingerprint(
    returnType = "V",
    custom = { method, classDef ->
        isAppClass(classDef) &&
            method.implementation?.instructions?.any(::isAudioTrackSetVolumeCall) == true
    },
)
