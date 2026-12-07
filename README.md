# Answer Machine

**Answer Machine** is an Android voice-interaction prototype that listens through the phone microphone, segments speech locally, sends audio or transcripts to the Gemini API, and presents concise responses on screen or through Android Text-to-Speech.

The project began as a port of a desktop live-audio question/answer workflow and was adapted for Android devices, including testing notes for the Samsung Galaxy A04s.

> **Prototype scope:** This is an experimental conversational assistant, not a certified transcription, emergency, medical, legal, or accessibility service. Review generated answers before relying on them. Do not record people without appropriate consent.

## Features

- Microphone capture with `AudioRecord` using mono PCM audio.
- Local voice-activity detection and utterance segmentation, including adaptive VAD options.
- Gemini API requests for transcription and answer generation, with one-pass and two-pass modes.
- Session context, duplicate/loop protection, and configurable answer behavior.
- Optional spoken answers using Android Text-to-Speech.
- Optional repeat-by-answer-prefix commands and interruption handling for spoken playback.
- Configurable language, speech rate, model behavior notes, audio thresholds, output length, and request settings.
- A small Java implementation with no desktop-only Python audio stack.

The app captures the **phone microphone**. It does not provide unrestricted capture of system audio, third-party app audio, or telephone-call audio. For a meeting, the microphone may hear nearby speaker output, but quality depends on the room, phone, and device processing.

## How it works

```text
Phone microphone
      |
      v
AudioRecord + local VAD
      |
      v
Utterance / WAV preparation
      |
      v
Gemini API (HTTPS)
  - transcription
  - answer generation
      |
      v
Session routing and response handling
      |
      +----> on-screen transcript / answer
      |
      +----> Android Text-to-Speech (optional)
```

### Main source files

| File | Responsibility |
|---|---|
| `AnswerMachine.java` | Audio capture, VAD, utterance queueing, API orchestration, context, repeat routing, and callbacks |
| `GeminiClient.java` | Gemini HTTP requests, audio/transcript prompts, structured response parsing, and retry behavior |
| `MainActivity.java` | UI, permissions, settings persistence, Text-to-Speech, playback controls, and app lifecycle |
| `JsonUtils.java` | JSON helpers and response parsing support |
| `WavUtil.java` | PCM-to-WAV utility functions |

## Requirements

- Android Studio.
- JDK 17 for the Android Gradle Plugin / Java compile configuration.
- Android SDK Platform 35.
- Android 8.0 / API 26 or later on the device.
- Microphone permission.
- Internet access and a Gemini API key from Google AI Studio / the Google AI developer platform.

Build configuration currently declares `compileSdk = 35`, `minSdk = 26`, `targetSdk = 35`, Java 17, Android Gradle Plugin 8.5.2, and Gradle 8.7 via the wrapper.

## Build

1. Clone this repository and open its root folder in Android Studio.
2. Install Android SDK Platform 35 if prompted and allow Gradle sync to finish.
3. Build the debug APK:

   ```bash
   ./gradlew :app:assembleDebug
   ```

   On Windows:

   ```bat
   gradlew.bat :app:assembleDebug
   ```

The APK is normally created at `app/build/outputs/apk/debug/app-debug.apk`.

## Run

1. Install the debug APK on the Android device.
2. Open Answer Machine and grant microphone access.
3. Enter a Gemini API key and select a compatible model. The app defaults to `gemini-2.5-flash`; the rhythm/follower path defaults to `gemini-2.5-flash-lite` when enabled.
4. Choose the answer language and whether to use one-pass or two-pass processing.
5. Enable spoken answers to use Android Text-to-Speech, then choose a voice/language and speed supported by the device.
6. Tap **Start Listening**, speak a short prompt, and review the transcript and answer.

The default VAD and output values are defined in `AnswerMachine.Config`. A selected device, microphone environment, TTS engine, network quality, and Gemini model can materially affect latency and recognition quality.

## Configuration

The main settings are available in the app UI and are persisted using Android `SharedPreferences`.

| Setting | Current default in source | Purpose |
|---|---:|---|
| Sample rate | 16,000 Hz | Microphone PCM sample rate |
| Frame size | 20 ms | VAD processing frame duration |
| Speech start window | 120 ms | How quickly a candidate utterance can begin |
| Speech end window | 450 ms | Silence window used to close an utterance |
| Minimum utterance | 200 ms | Reject very short captures |
| Maximum utterance | 10 s | Upper bound for one captured segment |
| Adaptive VAD | Enabled | Adjusts detection to observed input/noise level |
| Two-pass mode | Disabled | Separate audio transcription and answer generation when enabled |
| Answer language | Auto | Follow the language detected from the user |
| Spoken answers | Disabled | Use local Android Text-to-Speech when enabled |
| Repeat by answer prefix | Enabled | Supports explicit repeated cues matching remembered answers |
| Max answer words | 45 | Prompt-level answer-length guidance |
| Max output tokens | 1,024 | Gemini response token budget |
| Thinking budget | 0 | Requests the configured fast/no-thinking behavior |

See [Configuration reference](docs/CONFIGURATION.md) for additional detail and the original tuning notes in `docs/development-notes/`.

## API key and privacy

- The Gemini key is entered in the app UI and saved in ordinary Android `SharedPreferences` for convenience. This storage is not an encrypted secret vault.
- Do not share a device backup, debug build, or app data containing a personal key. Clear app data and revoke/rotate the key if it is exposed.
- For a public or multi-user release, move provider access behind an authenticated backend rather than distributing a shared API key in a client application.
- Audio is sent to Gemini for transcription/answer processing. Avoid capturing confidential conversations and review the provider's current data-handling terms.
- The Android manifest requests microphone and internet access and declares microphone hardware as required.

See [SECURITY.md](SECURITY.md).

## Limitations and troubleshooting

- The app listens through the phone microphone; Android does not grant general access to other apps' audio or private call audio.
- Speech detection varies by microphone, distance, background noise, device audio processing, and VAD settings.
- TTS voices and Spanish/English pronunciation depend on the voice data installed on the device.
- Acoustic echo cancellation and noise suppression are device-dependent; the source defaults leave the optional hardware processing path disabled.
- Network/model errors, API quotas, unsupported model settings, and truncated structured responses can affect results.

For tuning guidance, see [Configuration reference](docs/CONFIGURATION.md) and the original notes in `docs/development-notes/`.

## Repository layout

```text
answer-machine/
├── app/                         # Android application and Java source
├── docs/
│   ├── development-notes/       # Original tuning and patch notes
│   └── CONFIGURATION.md         # Current source defaults and tuning guidance
├── gradle/wrapper/              # Gradle wrapper
├── build.gradle
├── settings.gradle
└── README.md
```

## Validation status

This package is a source/documentation cleanup of the supplied archive. It does not claim a successful Android build or device test. Build and exercise the app on the intended phone before relying on it.

## License

Released under the MIT License. See [LICENSE](LICENSE).
