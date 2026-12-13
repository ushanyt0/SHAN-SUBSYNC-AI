# SHAN SUBSYNC AI — Offline Sync Engine Architecture

Status: AI-0 design complete; AI-1 decoder prototype and AI-2 streaming VAD prototype implemented (device validation and UI/job integration pending)
Target: Android API 24+, including low-memory 4 GB devices
Principle: preserve the existing player and manual subtitle controls; AI suggestions are preview-only until the user applies them.

## 1. Proposed pipeline

1. Input validation: obtain persisted SAF access to the selected video and SRT. Fail clearly if either URI is no longer readable.
2. Audio track discovery: use Android MediaExtractor to find the selected audio track and read compressed samples incrementally.
3. Decode: use MediaCodec to decode audio incrementally. Do not decode the complete movie into a byte array or PCM array.
4. Normalize: convert decoded PCM to mono float PCM at 16 kHz. Handle PCM encoding, channel layout and sample-rate conversion explicitly; test resampling and downmixing. Keep a bounded reusable buffer.
5. VAD: run a pinned Silero VAD ONNX model using ONNX Runtime Android. Feed fixed-size streaming windows and carry recurrent state between windows. Store only speech intervals/probabilities and timestamps, not the full PCM.
6. Subtitle activity timeline: parse cues and create a time-binned activity/confidence series from cue intervals. Exclude empty/invalid cues and avoid treating long overlaps as multiple independent voices.
7. Global offset: calculate normalized cross-correlation over a bounded offset search. Report the best offset, peak sharpness and confidence; do not auto-apply weak or ambiguous matches.
8. Drift: split the programme into windows and estimate local offsets. Fit a robust linear model first; use piecewise-linear correction only when enough reliable anchors exist. Clamp implausible corrections and preserve monotonic cue order.
9. Preview: show original vs proposed offset/drift, confidence and sample cue changes. User must Apply or Reject.
10. Export: write a new UTF-8 SRT via SAF. Never overwrite the original file.

## 2. Important accuracy limitation

VAD detects speech versus non-speech; it does not recognize words, identify speakers, or understand Sinhala/English translation. Cross-correlation can estimate a global shift and broad drift only when subtitle activity roughly follows speech activity. It can fail on action scenes, narration, songs, long dialogue gaps, heavily paraphrased subtitles, and scenes with speech not represented in the subtitle file.

Therefore:
- expose confidence and uncertainty;
- reject low-confidence / multi-peak results;
- never claim word-level alignment from VAD alone;
- evaluate optional ASR / forced alignment only after VAD-based alignment has measurable test results.

## 3. Android implementation choices

- Kotlin owns orchestration, SAF, MediaExtractor/MediaCodec, WorkManager, progress, cancellation, persistence and UI.
- ONNX Runtime Android Java/Kotlin API is the first inference integration. ONNX Runtime already uses native code internally; a separate JNI/C++ layer is not justified for the first implementation.
- Consider C++/JNI only if profiling shows a real bottleneck in PCM conversion, resampling or timeline correlation, or if a required native decoder cannot be accessed safely from Kotlin.
- Do not add Whisper/Vosk or large model files in this milestone.
- Use a single bounded producer/consumer pipeline. PCM chunks must be released/reused immediately after VAD inference.
- Heavy processing runs off the main thread through WorkManager for deferrable work, or a foreground service when user-visible long-running processing requires it. Support cancellation and checkpoint/resume at chunk boundaries.

## 4. Initial module boundaries

Suggested package structure (introduce incrementally, do not rewrite MainActivity at once):

- ai/model: AudioChunk, SpeechInterval, SubtitleActivityPoint, SyncEstimate, SyncConfidence
- ai/audio: AudioTrackSelector, MediaCodecPcmDecoder, PcmDownmixer, PcmResampler
- ai/vad: SpeechActivityDetector, SileroOnnxVad
- ai/alignment: SubtitleActivityBuilder, OffsetCorrelator, DriftEstimator, ConfidenceScorer
- ai/work: SubtitleSyncWorker, SyncProgress, SyncJobRepository
- ai/export: CorrectedSrtWriter

Interfaces should be testable without Android framework or ONNX model where possible. Keep the existing SRT parser isolated until it has unit tests.

## 5. Memory and performance budgets

- Never load the whole audio track into RAM.
- Stream small fixed-duration PCM windows; reuse buffers.
- Keep VAD state and compact timestamp/probability arrays only.
- Avoid holding ExoPlayer and LibVLC active simultaneously during analysis/playback.
- Limit ONNX intra-op threads conservatively on low-end devices; benchmark before enabling NNAPI.
- Pause/cancel cleanly on storage errors, user cancellation, and process recreation.
- Do not run AI processing while the video player is actively decoding unless the user explicitly requests it and the device can sustain both.

## 6. Model and dependency acceptance checklist

Before adding a model or dependency:
- pin an exact release/version and verify its upstream source;
- verify model and runtime licences separately;
- record model SHA-256 and attribution in the repository;
- inspect ONNX input/output names, tensor shapes, sample rate and recurrent-state contract;
- test arm64-v8a first, then other supported ABIs;
- measure APK growth, cold-start time, peak RSS, CPU time and battery impact;
- verify R8 keep rules from the runtime's official Android documentation.

Silero VAD model and ONNX Runtime versions must not be floating/latest dependencies in a release build.

## 7. Milestones and acceptance criteria

### AI-0 — Design and contracts
- This architecture document.
- No changes to the working player or subtitle controls.

### AI-1 — Audio decode prototype
- Select audio track through SAF URI.
- Decode incrementally with MediaExtractor + MediaCodec.
- Produce bounded mono 16 kHz PCM chunks with presentation timestamps.
- Unit/instrumentation tests for channel downmix, resampling, EOS and cancellation.
- No ONNX dependency yet.

### AI-2 — VAD prototype
- Add pinned ONNX Runtime Android dependency and pinned Silero ONNX model.
- Run chunked inference with recurrent state.
- Produce timestamped speech intervals.
- Verify model IO against the exact model file and test real sample audio.

### AI-3 — Alignment engine
- Build subtitle activity timeline.
- Implement bounded normalized cross-correlation and confidence scoring.
- Add synthetic tests for positive/negative offsets, silence, multiple peaks and no-speech inputs.
- Add robust drift estimation tests.

### AI-4 — Background job and preview
- WorkManager/foreground execution as appropriate, progress, cancel, resumability.
- Preview and explicit Apply/Reject.
- Export corrected UTF-8 SRT as a new file.

### AI-5 — Device evaluation
- Measure on a 4 GB RAM device and a modern device.
- Decide whether optional ASR or a JNI/C++ optimization is justified from measurements.

## 8. Definition of done for automatic sync

A sync result is not considered successful merely because the model runs. It must:
- produce reproducible estimates on a labelled test set;
- expose confidence and abstain when uncertain;
- preserve subtitle order and valid SRT timestamps;
- leave the source SRT unchanged;
- run without unbounded memory growth;
- remain cancellable and recoverable;
- pass tests and a real Android device playback check.


## 9. AI-1 implementation status

Initial streaming audio-decoder prototype added:

- `MediaAudioDecoder` selects the first audio track from a SAF URI using `MediaExtractor`.
- `MediaCodec` decodes compressed audio incrementally.
- Decoded PCM16 or PCM_FLOAT is converted to signed PCM16.
- `Pcm16kMonoConverter` downmixes interleaved channels and resamples to mono 16 kHz while preserving resampler state across chunks.
- Output is emitted as timestamped `PcmAudioChunk` callbacks; the decoder does not retain the complete audio stream.
- A cancellation callback is checked during decoding, and codec/extractor resources are released in `finally`.
- Unit tests cover 48 kHz to 16 kHz conversion, stereo downmix, chunk-boundary continuity and incomplete trailing channel frames.

This is an initial decoder prototype, not yet connected to the player UI, WorkManager or VAD. Real-device validation across audio codecs, sample rates, channel layouts, long files, SAF providers and cancellation remains required before considering AI-1 complete.


## 10. AI-2 implementation status — streaming Silero VAD prototype

Pinned model/runtime integration added:

- ONNX Runtime Android is pinned to `1.20.0`; no floating dependency versions.
- Silero VAD model is pinned to upstream `snakers4/silero-vad@v6.2.1`.
- The app downloads the 2.33 MB model once into private app storage, verifies SHA-256, and caches it for subsequent offline inference. The first model installation requires an internet connection.
- Model checksum: `1a153a22f4509e292a94e67d6f9b85e8deb25b4988682b7e174c65279d8788e3`.
- Streaming input contract follows the upstream ONNX wrapper: 512 samples at 16 kHz plus 64 samples of left context, recurrent state `[2,1,128]`, and scalar sample-rate input.
- Inference uses one CPU intra-op thread and one inter-op thread as a conservative low-memory starting point.
- `SileroVadEngine` accepts the existing `PcmAudioChunk` stream and emits compact `SpeechInterval` values. It keeps a single frame, context and recurrent state; it does not buffer the full audio.
- `SpeechIntervalAssembler` applies hysteresis, minimum speech/silence durations and padding. Unit tests cover interval closing, short-noise rejection, hysteresis and end-of-stream behavior.
- Silero VAD and ONNX Runtime licences are recorded under `third_party/licenses`.

Limitations / not yet done:

- This is a VAD inference prototype, not the automatic subtitle-sync feature. It detects speech activity, not words or Sinhala meaning.
- The engine is not yet wired to a WorkManager job or user-facing AI screen.
- Device validation with real media, model download on Android, peak memory/CPU measurement and ABI/APK-size checks remain required.
- Subtitle timeline correlation, confidence scoring, drift correction, preview/apply/reject and corrected SRT export belong to AI-3/AI-4 and are not implemented yet.
