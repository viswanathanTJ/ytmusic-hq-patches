package app.template.patches.shared

import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility

object Constants {
    val COMPATIBILITY_YOUTUBE_MUSIC = Compatibility(
        name = "YouTube Music",
        packageName = "com.google.android.apps.youtube.music",
        apkFileType = ApkFileType.APK,
        appIconColor = 0xFF0000,
        targets = listOf(
            // Developed and checked against this version.
            AppTarget(version = "9.20.53"),
            // The patch matches on stable strings, so newer versions will likely work.
            AppTarget(version = null, isExperimental = true),
        ),
    )
}
