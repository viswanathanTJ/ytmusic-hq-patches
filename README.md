# v2k patches

[Morphe](https://morphe.software) patches for **YouTube Music** on Android.

## ❓ About

### JioSaavn 320 kbps

Plays **JioSaavn's 320 kbps AAC copy** of the song you're listening to, when JioSaavn has the same recording. YouTube Music keeps working exactly as before: queue, seek bar, lyrics, likes and the notification are all its own. The only thing that changes is where the sound comes from. It's the Android version of the [YT Music HQ](https://github.com/viswanathanTJ/yt-music-hd-web) browser extension.

- **Settings:** Morphe settings → Player → **JioSaavn 320 kbps**
  - **On Wi-Fi**: on by default
  - **On mobile data**: off by default (320 kbps is about 2.4 MB a minute)
  - **Prefer song version**: off by default. A music video that starts is swapped for its song version in the same spot in the queue, so JioSaavn 320 kbps can play. A video you switch to yourself stays a video. Needs Morphe's *Enable audio/video switch* patch in the same patching run.
- **On the player page**, a **High Quality** pill after the artist name shows the source: **green** while JioSaavn's 320 kbps copy is playing, **grey** for YouTube's own audio.
- **YouTube's own audio plays instead** when JioSaavn has no matching recording, when the switch is off for the connection you're on, while casting, and whenever JioSaavn's copy fails to load, stalls or ends early.

**What counts as a match:** the same title (ignoring brackets, "feat." credits and soundtrack credits like *(From "Master")*), the same version (a *live*, *remix*, *slowed* or *female* take never matches the studio track), at least one shared artist, and a length within **±2 s**, because JioSaavn's audio follows YouTube Music's playback position. Music videos are usually a different cut from the album track, so they stay on YouTube audio unless *Prefer song version* is on.

**How it works:** one search call to JioSaavn per song, the stream link decrypted on the phone, then JioSaavn's audio is played in sync with YouTube Music's player (re-seeked if it drifts more than 0.3 s) while YouTube's own output is muted. Lookups are remembered on the phone (matches for 30 days, misses for 3; a few hundred bytes a song, never audio), so a repeated song switches without searching. The next song in *Up next* is searched while the current one plays. The patch hooks Android's media session and audio output, not YouTube's internal code, so it should keep working on newer app versions.

> [!IMPORTANT]
> This uses JioSaavn's private web API, not a public or documented one. It can stop working whenever JioSaavn changes it; every song then simply stays on YouTube audio. Using it this way is against JioSaavn's terms of service. For personal use only. Not affiliated with YouTube, Google, JioSaavn or Morphe.

### How to use these patches

Requires the official **Morphe patches** in the same patching run: they provide the Morphe settings screen these switches are added to.

- **Morphe Manager:** download `patches-<version>.mpp` from [Releases](https://github.com/viswanathanTJ/ytmusic-hq-patches/releases), add it as a patch source next to the Morphe patches, and patch YouTube Music.
- **Morphe Desktop / CLI:** pass the `.mpp` with `--patches`, together with the Morphe patches.

**Troubleshooting:** `adb logcat -s YTMusicHQ` shows each lookup, the match or why there wasn't one, and every switch between JioSaavn and YouTube audio.

## 🩹 Patches list

<!-- PATCHES_START EXPANDED -->
> **[v1.1.2-dev.1](https://github.com/viswanathanTJ/ytmusic-hq-patches/releases/tag/v1.1.2-dev.1)**&nbsp;&nbsp;•&nbsp;&nbsp;`dev`&nbsp;&nbsp;•&nbsp;&nbsp;1 patches total
<details open>
<summary>📦 YouTube Music&nbsp;&nbsp;•&nbsp;&nbsp;1 patch</summary>
<br>

**🎯 Supported versions:**

| 9.20.53 |
| :---: |

| 💊&nbsp;Patch | 📜&nbsp;Description | ⚙️&nbsp;Options |
|----------|----------------|-----------|
| [JioSaavn 320 kbps](#jiosaavn-320-kbps) | Plays JioSaavn's 320 kbps AAC copy of the song when JioSaavn has the same recording, in step with YouTube Music's own player. A High Quality pill on the player page turns green while it plays. Turn it on for Wi-Fi and mobile data separately, and optionally swap music videos for their song version, in Morphe settings > Player > JioSaavn 320 kbps. Uses JioSaavn's private web API. |  |

</details>

<!-- PATCHES_END -->

### 🛠️ Building locally

- Run `./gradlew buildAndroid`. Gradle needs `ANDROID_HOME` and a GitHub token with `read:packages` (`GITHUB_ACTOR` and `GITHUB_TOKEN`, or `gpr.user` and `gpr.key` in `~/.gradle/gradle.properties`) to fetch the Morphe patcher.
- The built patches .mpp file is found in `patches/build/libs/patches-*.mpp`
- Patch the mpp file using [Morphe-Desktop](https://github.com/MorpheApp/morphe-desktop)
  like any other patch bundle.

The former **Always high audio quality** patch is kept on the [`always-high-audio-quality`](https://github.com/viswanathanTJ/ytmusic-hq-patches/tree/always-high-audio-quality) branch.

### 📚 How it works

Two illustrated guides, as HTML pages in [`docs/`](docs/) (download and open in a browser):
- [`morphe-engineering.html`](docs/morphe-engineering.html): how a patch project is built into an `.mpp`, released, and applied by Morphe Manager and the patcher.
- [`morphe-patch-explained.html`](docs/morphe-patch-explained.html): for beginners, how the JioSaavn patch finds and edits YouTube Music's code, merges its own, and changes the screen.

See the [Morphe documentation](https://github.com/MorpheApp/morphe-documentation) for more information.

## 📜 License

v2k patches are licensed under the [GNU General Public License v3.0](LICENSE)
