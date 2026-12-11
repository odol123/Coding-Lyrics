# Repository notes

Coding Lyrics is a fully offline Android app (Kotlin + Jetpack Compose,
minSdk 26 / targetSdk 34) that renders lyrics as a 3D TypeScript typing scene
and exports a 720x1280 24fps MP4 with MediaCodec + MediaMuxer.

## Build and test

- JDK 17 is required.
- Android SDK: compileSdk 34. Provide `sdk.dir` in `local.properties` or set
  `ANDROID_HOME`.
- Debug APK: `./gradlew assembleDebug`
- Unit tests: `./gradlew testDebugUnitTest`
- Output: `app/build/outputs/apk/debug/app-debug.apk`

## Offline invariant

The manifest intentionally has no `INTERNET` permission. Do not add network
calls, remote fonts, analytics, or SDKs that phone home. All rendering, audio
decoding, encoding, and muxing must use platform APIs.

## Pipeline

1. `lyrics/LyricsTokenizer` turns lyrics into `async function` + `await sing()`
   token lines.
2. `render/CodeLayout` wraps lines to 34 columns and assigns every character a
   typing timestamp.
3. `render/CodeRenderer` draws a runtime monospace glyph atlas with an OpenGL
   ES 3.0 yaw/pitch camera, spring tracking, bloom, recent-character glow, and
   an end-of-song zoom-out.
4. `export/VideoExporter` renders straight into a MediaCodec H.264 input
   Surface through `export/EglEnv`, transcodes audio to AAC with a trim and
   fade, muxes with MediaMuxer, then publishes to `Movies/CodingLyrics` via
   MediaStore (API 29+) or the public Movies directory (API 26-28).

## Gotchas

- Shader sources use `trimIndent()`; `#version 300 es` must remain the first
  token.
- `EGLExt.eglPresentationTimeANDROID` takes nanoseconds.
- `GlyphAtlas` recycles its Bitmap after the GL upload. Use `GlyphAtlas.width`
  and `GlyphAtlas.height`, never the recycled bitmap.
- Video samples must be queued with presentation time `frame * 1_000_000 / 24`
  nanoseconds and muxed in order; audio is flushed up to each video PTS and the
  remainder is written at the end.
- On API 26-28 export needs `WRITE_EXTERNAL_STORAGE`; the UI requests it before
  starting the exporter.
