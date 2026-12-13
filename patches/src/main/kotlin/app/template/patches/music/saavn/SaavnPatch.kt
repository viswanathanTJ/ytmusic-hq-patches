package app.template.patches.music.saavn

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.template.patches.shared.Constants.COMPATIBILITY_YOUTUBE_MUSIC
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val EXTENSION_CLASS = "Lapp/template/extension/saavn/SaavnPatch;"

/**
 * Where an add-on bundle declares its preferences. Morphe's settings patch merges the
 * file into its settings screens and deletes it.
 *
 * See ADD_ON_PREFERENCES_FILE_PATH in morphe-patches, shared/misc/settings/SettingsPatch.kt.
 * Without Morphe's settings patch the file is left in the APK root, where it does nothing,
 * and the defaults apply: 320 kbps on Wi-Fi, YouTube's audio on mobile data.
 */
private const val ADD_ON_PREFERENCES_FILE = "morphe_addon_prefs.xml"
private const val ADD_ON_PREFERENCES_ROOT = "morphe-add-on-preferences"

// Keys and defaults must match SaavnSettings in the extension.
private val SAAVN_PREFERENCES = """
    <screen key="morphe_settings_music_screen_4_player">
        <PreferenceScreen
            android:key="ythq_saavn_320_screen"
            android:title="JioSaavn 320 kbps"
            android:summary="Play JioSaavn's 320 kbps copy of the song when it has the same recording">
            <SwitchPreference
                android:key="ythq_saavn_320_wifi"
                android:defaultValue="true"
                android:title="On Wi-Fi"
                android:summaryOn="JioSaavn 320 kbps when JioSaavn has the song"
                android:summaryOff="YouTube audio" />
            <SwitchPreference
                android:key="ythq_saavn_320_mobile"
                android:defaultValue="false"
                android:title="On mobile data"
                android:summaryOn="JioSaavn 320 kbps when JioSaavn has the song. About 2.4 MB a minute"
                android:summaryOff="YouTube audio" />
            <SwitchPreference
                android:key="ythq_prefer_song_version"
                android:defaultValue="false"
                android:title="Prefer song version"
                android:summaryOn="A music video that starts is swapped for its song version, so JioSaavn 320 kbps can play. A video you switch to yourself stays a video. Needs Morphe's Enable audio/video switch patch"
                android:summaryOff="Music videos play as they are" />
            <Preference
                android:key="ythq_saavn_320_about"
                android:selectable="false"
                android:summary="YouTube Music keeps its queue, seek bar, lyrics and controls. Only the sound comes from JioSaavn, and only when JioSaavn has the same recording at the same length. Otherwise, and while casting, you hear YouTube's audio. This uses JioSaavn's private web API, which can stop working at any time." />
        </PreferenceScreen>
    </screen>
""".trimIndent()

private val saavnSettingsPatch = resourcePatch {
    execute {
        val declaration = get(ADD_ON_PREFERENCES_FILE)
        if (declaration.exists()) {
            // Another add-on declared preferences first; add ours to its list.
            val existing = declaration.readText()
            val closing = existing.lastIndexOf("</$ADD_ON_PREFERENCES_ROOT>")
            check(closing >= 0) { "Unexpected $ADD_ON_PREFERENCES_FILE: no closing tag" }
            declaration.writeText(existing.substring(0, closing) + SAAVN_PREFERENCES + "\n" + existing.substring(closing))
        } else {
            declaration.writeText(
                """
                |<?xml version="1.0" encoding="utf-8"?>
                |<$ADD_ON_PREFERENCES_ROOT xmlns:android="http://schemas.android.com/apk/res/android">
                |$SAAVN_PREFERENCES
                |</$ADD_ON_PREFERENCES_ROOT>
                |""".trimMargin(),
            )
        }
    }
}

@Suppress("unused")
val saavn320Patch = bytecodePatch(
    name = "JioSaavn 320 kbps",
    description = "Plays JioSaavn's 320 kbps AAC copy of the song when JioSaavn has the same recording, " +
        "in step with YouTube Music's own player. A High Quality pill on the player page turns green " +
        "while it plays. Turn it on for Wi-Fi and mobile data separately, and optionally swap music " +
        "videos for their song version, in Morphe settings > Player > JioSaavn 320 kbps. " +
        "Uses JioSaavn's private web API.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_YOUTUBE_MUSIC)

    dependsOn(saavnSettingsPatch)

    extendWith("extensions/extension.mpe")

    execute {
        // What is playing: observe the metadata just before the session publishes it.
        MediaSessionSetMetadataFingerprint.let {
            val call = it.instructionMatches.first()
            val metadata = call.getInstruction<FiveRegisterInstruction>().registerD
            it.method.addInstruction(
                call.index,
                "invoke-static { v$metadata }, $EXTENSION_CLASS->onSetMetadata(Landroid/media/MediaMetadata;)V",
            )
        }

        // Playing, paused, position and speed: observe the state just before it is published.
        MediaSessionSetPlaybackStateFingerprint.let {
            val call = it.instructionMatches.first()
            val state = call.getInstruction<FiveRegisterInstruction>().registerD
            it.method.addInstruction(
                call.index,
                "invoke-static { v$state }, $EXTENSION_CLASS->" +
                    "onSetPlaybackState(Landroid/media/session/PlaybackState;)V",
            )
        }

        // The songs that follow, to look the next one up early. Every place the queue is set:
        // in 9.20.53 one method has two calls, clearing it (null) and setting the songs.
        MediaSessionSetQueueFingerprint.matchAll().map { it.method }.distinct().forEach { method ->
            method.implementation!!.instructions.withIndex()
                .filter { (_, instruction) ->
                    val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference
                    reference?.definingClass == "Landroid/media/session/MediaSession;" &&
                        reference.name == "setQueue"
                }
                .map { it.index }
                .reversed() // Later insertions first, so earlier indexes stay valid.
                .forEach { index ->
                    val queue = method.getInstruction<FiveRegisterInstruction>(index).registerD
                    method.addInstruction(
                        index,
                        "invoke-static { v$queue }, $EXTENSION_CLASS->onSetQueue(Ljava/util/List;)V",
                    )
                }
        }

        // The player page, for the "High Quality" pill after the artist name.
        // The range form, because onCreate has more registers than invoke-static can address.
        MusicActivityOnCreateFingerprint.method.addInstruction(
            0,
            "invoke-static/range { p0 .. p0 }, Lapp/template/extension/saavn/SaavnBadge;->" +
                "onActivityCreated(Landroid/app/Activity;)V",
        )

        // YouTube's audio output. Both calls are replaced by extension methods that take the
        // same registers and return the same type, so the following move-result still applies.
        AudioTrackBuildFingerprint.let {
            val call = it.instructionMatches.first()
            val builder = call.getInstruction<FiveRegisterInstruction>().registerC
            it.method.replaceInstruction(
                call.index,
                "invoke-static { v$builder }, $EXTENSION_CLASS->" +
                    "buildAudioTrack(Landroid/media/AudioTrack\$Builder;)Landroid/media/AudioTrack;",
            )
        }

        // The volume call is kept and only its volume is filtered first, so Morphe's Sonos Cast,
        // which replaces this same call, still finds it whichever patch runs first.
        // The volume register is free to overwrite: in 9.20.53 to 9.35.54 the call is followed
        // by return-void.
        AudioTrackSetVolumeFingerprint.method.let { method ->
            val index = method.implementation!!.instructions.indexOfFirst(::isAudioTrackSetVolumeCall)
            val call = method.getInstruction<FiveRegisterInstruction>(index)
            method.addInstructions(
                index,
                """
                    invoke-static { v${call.registerC}, v${call.registerD} }, $EXTENSION_CLASS->filterVolume(Landroid/media/AudioTrack;F)F
                    move-result v${call.registerD}
                """,
            )
        }
    }
}
