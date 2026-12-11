# Coding Lyrics

A 100% offline Android app that turns a song into a 9:16 "coding lyrics" video.
Lyrics become stylized TypeScript, then get typed out in a glowing 3D scene and
exported as an MP4 saved to `Movies/CodingLyrics`.

No accounts, no APIs, no paid services. Audio decoding/encoding and video
encoding use the platform `MediaCodec` / `MediaMuxer` / OpenGL ES 3.0 stack.

## Features

- **Input & sync** — pick a local audio or video file with the system document
  picker, type a title and lyrics, and either tap a button while the song plays
  or let **Auto Sync** analyse the audio on-device and place every line on a
  detected phrase/onset. A fine offset slider nudges the result.
- **Automatic trimming** — the export can start at the first lyric (cutting the
  intro) and optionally remove long silent pauses between phrases. Trimming is
  applied to the exported MP4; the in-app preview keeps the full song.
- **Poetic TypeScript** — each phrase becomes a call such as
  `semua("phrase")` wrapped in a neon method chain inside
  `async function <songTitle>() { ... }`, matching the flat TikTok code-video
  look. No timestamps or comments are shown on screen.
- **TikTok Neon 2D renderer (default)** — pure `#000000` background, flat
  orthographic code, neon rainbow tokens, JetBrains Mono Bold, smooth vertical
  scrolling that keeps the cursor around 42% of the frame, older lines fading
  with distance, white-hot glow on characters typed in the last `0.55s`, and a
  glowing white block cursor. The **3D Cinematic** style keeps the original
  yaw `-22°` / pitch `+8°` perspective camera, spring tracking, and end
  zoom-out.
- **Offline MP4 export** — 720 x 1280 at 24 fps rendered directly into a
  `MediaCodec` H.264 input Surface, with audio decoded to PCM, trimmed and
  faded (1.2s in / 2.2s out), re-encoded to AAC, and muxed with `MediaMuxer`.
  On Android 10+ the result is published through `MediaStore`; on API 26–28 it
  is written to the public Movies folder.

## Requirements

- Android 8.0 (API 26) or newer, with OpenGL ES 3.0
- JDK 17 and the Android SDK (compile SDK 34) to build
- No internet permission is declared by the app

## Build

```bash
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
GitHub Actions builds the same APK on every push and uploads it as the
`app-debug-apk` artifact.

## How to use

1. Choose an audio or video file.
2. Enter the song title and paste the lyrics, one phrase per line.
3. Press **Auto Sync from Audio** to analyse the song and place every line, or
   press **Play** and tap **Tap to sync** manually. The fine offset slider and
   **Undo** / **Reset** fix mistakes.
4. Leave **Trim intro / outro** on to start the export at the first lyric, and
   enable **Remove long pauses** to cut silent gaps longer than 1.5 seconds.
5. Choose **TikTok Neon 2D** (default) or **3D Cinematic** in **Visual style**,
   then open **Preview** to watch the typing animation.
6. Press **Export MP4**. The file appears in `Movies/CodingLyrics` and in the
   gallery.

## Project layout

```
app/src/main/java/com/codinglyrics/app/
├── MainActivity.kt
├── audio/AudioPlayer.kt           MediaPlayer wrapper for preview + sync
├── audio/AudioAnalyzer.kt         PCM decode, RMS energy, silence/onset map
├── audio/TrimPlan.kt              Original <-> trimmed timeline mapping
├── audio/TrimPlanner.kt           Intro/outro + long-pause cut list
├── data/ProjectStore.kt           JSON persistence
├── export/EglEnv.kt               EGL 3.0 context on the encoder Surface
├── export/VideoExporter.kt        MediaCodec/MediaMuxer + trim + audio fade + MediaStore
├── lyrics/LyricsTokenizer.kt      Lyrics -> poetic TypeScript tokens
├── lyrics/AutoSync.kt             Places lines on detected onsets
├── lyrics/TimingResolver.kt       Fills unsynced timestamps
├── model/Models.kt
├── render/AppFont.kt              Bundled JetBrains Mono loader
├── render/CodeLayout.kt           Wrapping + per-character typing timeline
├── render/CodeRenderer.kt         Flat neon 2D / 3D cinematic GL renderer
├── render/GlyphAtlas.kt           Runtime Unicode monospace atlas
├── render/SyntaxColors.kt         Dark + neon token palettes
└── ui/                            Compose screens + ViewModel

app/src/main/assets/fonts/         JetBrains Mono Bold (SIL OFL)
```
