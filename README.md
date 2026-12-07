# WinArch for Android

The WinArch player on your phone: the same main window, 10-band equalizer and
playlist, in Arch blue (#1793D1). It plays **YouTube links** (sound only) and
**MP3 / WAV files** stored on the phone. mpv (libmpv) does the decoding, just like
`mpv --no-video` on the PC.

Needs Android 8.0 or newer.

## Get the APK (no Android Studio needed)

GitHub builds the app for you:

1. Make a new repository on GitHub and upload everything in this folder
   (keep the `.github` folder — it holds the build recipe).
2. Open the **Actions** tab. The "Build APK" job starts by itself
   (or press **Run workflow**). It takes about 5–10 minutes.
3. When it shows a green tick, open it and download **WinArch-apk** at the bottom.
4. Unzip it. Pick the file for your phone:
   * `WinArch-arm64-v8a.apk` — almost every phone from the last 8 years
   * `WinArch-universal.apk` — if you are not sure (bigger, works everywhere)
5. Copy it to the phone, tap it, allow "install unknown apps" when asked.

If the job shows a red cross, open it, copy the red error lines and ask for a fix.

## Using it

| Do this | It does |
|---|---|
| Tap the line at the bottom of the playlist, paste a YouTube link, press Go/Enter | adds the link; the title appears |
| In the YouTube app: **Share → WinArch** | adds and plays that video's sound |
| **ADD** button below the playlist → *Add MP3 / WAV files...* | picks MP3/WAV files from the phone |
| Tap a playlist line | plays it |
| Hold a playlist line | menu: play, move, remove, copy link |
| Swipe the playlist up/down | scrolls |
| Double-tap a slider | puts it back to the middle / zero |
| **EQ** / **PL** buttons | show or hide the equalizer / playlist |
| Notification | play/pause, next, previous, stop while the screen is off |

The playlist, equalizer settings and volume are kept when you close the app.

## If YouTube links stop working

YouTube changes often. The part that reads YouTube is NewPipe Extractor.
Open `app/build.gradle.kts`, change the version in
`com.github.teamnewpipe:NewPipeExtractor:v0.26.5` to the newest one from
https://github.com/TeamNewPipe/NewPipeExtractor/releases, upload the change,
and download the new APK from Actions.

## Your own signing key (optional)

Without it the APK is signed with a throw-away debug key. That is fine for your
own phone, but each new build from a different machine may need the old app
uninstalled first. To sign with your own key, add these repository secrets
(Settings → Secrets → Actions): `KEYSTORE_BASE64` (your `.jks` file, base64),
`KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.

## How it works (for developers)

* `core/` — plain Java, no Android: playlist, player logic, equalizer (biquad
  filters), spectrum (FFT). Tested on a PC against the real mpv.
* mpv decodes into a pipe (`--ao=pcm`), WinArch reads the raw sound, applies
  the equalizer, balance and volume, draws the visualizer and plays it with
  `AudioTrack`. That is why the equalizer and visualizer work for YouTube too.
* `android/` — the skin drawn on a Canvas (`Skin`, `SkinView`), the playback
  service with notification and lock-screen controls (`PlayerService`),
  libmpv glue (`MpvAndroid`), YouTube link resolving (`YouTubeResolver`).

## License

WinArch's own code is MIT (see LICENSE). The APK also contains libmpv and
FFmpeg, which are GPL-3.0-or-later, and NewPipe Extractor (GPL-3.0), so the
**APK as a whole is GPL-3.0**: if you share the APK, share this source with it
(a public GitHub repository does that).

Not affiliated with Winamp, Arch Linux, mpv or YouTube.
