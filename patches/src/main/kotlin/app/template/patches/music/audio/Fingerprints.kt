package app.template.patches.music.audio

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.InstructionLocation.MatchAfterImmediately
import app.morphe.patcher.methodCall
import app.morphe.patcher.opcode
import app.morphe.patcher.string
import com.android.tools.smali.dexlib2.Opcode

/**
 * The method that reads the user's audio quality setting and applies it.
 *
 * It picks the preference key by connection ("BitrateAudioWiFi" or
 * "BitrateAudioMobile"), reads it with "Normal" as the default, looks the name
 * up in a static map of quality ranges and hands the range to
 * [ApplyAudioQualityRangeFingerprint]. Only used to find the class: its strings
 * are stable across versions, the class and method names are not.
 *
 * YouTube Music 9.20.53: `nfg.b()V`.
 *
 * The strings are matched in order on purpose. A settings snapshot reporter
 * (`pgn.run()V` in 9.20.53) also has all three in a `()V` method, but loads
 * them as Mobile, "Normal", WiFi.
 */
internal object AudioQualityPreferenceFingerprint : Fingerprint(
    returnType = "V",
    parameters = listOf(),
    filters = listOf(
        string("BitrateAudioMobile"),
        string("BitrateAudioWiFi"),
        string("Normal"),
        methodCall(
            definingClass = "Landroid/content/SharedPreferences;",
            name = "getString",
        ),
    ),
)

/**
 * Applies an audio quality range (min tier, max tier) to the player.
 *
 * Every path that sets the quality goes through here: the user's setting via
 * [AudioQualityPreferenceFingerprint], and the hard-coded "Normal" range used
 * when a server-side flag turns the setting off. The range object's two int
 * getters are read into registers and written straight into the player's
 * quality bounds, so overriding those two registers covers both paths.
 *
 * YouTube Music 9.20.53: `nfg.c(Lnfe;)V`.
 */
internal object ApplyAudioQualityRangeFingerprint : Fingerprint(
    classFingerprint = AudioQualityPreferenceFingerprint,
    returnType = "V",
    parameters = listOf("L"),
    filters = listOf(
        // Skips the work when the range has not changed.
        methodCall(definingClass = "Ljava/lang/Object;", name = "equals"),
        // range.max()
        methodCall(returnType = "I", parameters = listOf()),
        opcode(Opcode.MOVE_RESULT, MatchAfterImmediately()),
        // range.min()
        methodCall(returnType = "I", parameters = listOf()),
        opcode(Opcode.MOVE_RESULT, MatchAfterImmediately()),
    ),
)
