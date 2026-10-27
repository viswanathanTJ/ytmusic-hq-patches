package app.template.patches.music.audio

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.bytecodePatch
import app.template.patches.shared.Constants.COMPATIBILITY_YOUTUBE_MUSIC
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

/**
 * The tier YouTube Music's own "Always High" setting pins both ends of the range to.
 *
 * The app maps its settings to (min, max) tiers: Low (2, 2), Normal (2, 3),
 * High (2, 4) and Always High (4, 4). No setting ever asks for more than 4.
 */
private const val HIGHEST_AUDIO_TIER = 4

@Suppress("unused")
val alwaysHighAudioQualityPatch = bytecodePatch(
    name = "Always high audio quality",
    description = "Always streams the highest audio quality YouTube offers, on Wi-Fi and " +
        "mobile data, whatever the audio quality setting or server-side flags say. " +
        "This is Opus around 160 kbps, or AAC 256 kbps on a Premium account.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_YOUTUBE_MUSIC)

    execute {
        ApplyAudioQualityRangeFingerprint.let {
            // Last match first, so the earlier index stays valid after inserting.
            listOf(4, 2).forEach { filterIndex ->
                val moveResult = it.instructionMatches[filterIndex]
                val register = moveResult.getInstruction<OneRegisterInstruction>().registerA
                it.method.addInstruction(
                    moveResult.index + 1,
                    "const/16 v$register, $HIGHEST_AUDIO_TIER",
                )
            }
        }
    }
}
