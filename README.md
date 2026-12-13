# SHAN SUBSYNC AI

**Sinhala Subtitle Synchronization**  
Powered by Shan Codex.

An Android video player and subtitle synchronization project focused on reliable Sinhala SRT playback and practical manual timing controls.

## Implemented

- Android video playback with Media3 ExoPlayer and VLC compatibility fallback.
- SRT subtitle import and on-video subtitle rendering.
- Manual subtitle delay controls, including VOICE HEARD / TEXT SEEN workflow.
- Subtitle text size and vertical position controls.
- Playback position resume and aspect-ratio options.
- Streaming audio decode prototype using MediaExtractor + MediaCodec.
- 16 kHz mono PCM conversion with bounded chunks.
- AI-2 prototype: pinned Silero VAD v6.2.1 ONNX inference and speech-interval extraction.
- One-time verified VAD model download; the cached model can then be used offline.

## AI synchronization status

**Automatic subtitle alignment is not implemented yet.** Silero VAD detects speech versus non-speech; it does not transcribe dialogue or understand Sinhala translations. The next milestone is to compare the detected speech timeline with SRT cue activity, estimate offset/drift, score confidence, and preview proposed corrections before export.

See [AI sync architecture](docs/AI_SYNC_ARCHITECTURE.md) for the staged design and current limitations.

## Technology

- Kotlin, Jetpack Compose and Android platform media APIs
- Media3 ExoPlayer with LibVLC fallback
- ONNX Runtime Android (pinned dependency)
- Silero VAD ONNX model (MIT licence; see `third_party/licenses`)

## Build and test

GitHub Actions runs unit tests, Android lint, and debug/release APK builds. Test APKs are uploaded as workflow artifacts. The release APK is debug-signed for testing only and is not a production-signed release.

Open the project in Android Studio or use the repository's GitHub Actions workflow.