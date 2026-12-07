# Configuration reference

This page reflects the active defaults in `AnswerMachine.Config` and the current UI wiring. Older tuning notes are retained in `development-notes/`; where a historic recommendation differs from the active source value, the source value is authoritative for the packaged app.

## API and language

| Setting | Active default | Notes |
|---|---|---|
| Model | `gemini-2.5-flash` | Main transcription/answer model |
| Rhythm model | `gemini-2.5-flash-lite` | Used by the optional rhythm-follow path when available |
| Two-pass | `false` | When enabled, transcription and answer generation are separate requests |
| Answer language | `auto` | `auto`, English, or Spanish through the UI |
| Temperature | `0.0` | Favors repeatable responses |
| Max answer words | `45` | Prompt guidance rather than a guaranteed hard limit |
| Max output tokens | `1024` | Gemini output budget |
| Thinking budget | `0` | Fast/no-thinking configuration in the current source |

## Audio and VAD

| Setting | Active default | Meaning |
|---|---:|---|
| `sampleRate` | `16000` | PCM sample rate in Hz |
| `frameMs` | `20` | Frame length for VAD |
| `startMs` | `120` | Speech-start observation window |
| `endMs` | `450` | Silence window used to finish an utterance |
| `startRatio` | `0.60` | Speech ratio needed to begin |
| `endRatio` | `0.08` | Maximum speech ratio for the end window |
| `minUttMs` | `200` | Minimum accepted utterance duration |
| `maxUttSeconds` | `10.0` | Maximum segment length |
| `energyThreshold` | `90.0` | Fixed energy threshold input |
| `utteranceEnergyThreshold` | `35.0` | Whole-utterance energy threshold |
| `adaptiveVad` | `true` | Enables adaptive noise-aware thresholding |
| `adaptiveMinEnergyThreshold` | `12.0` | Lower bound for adaptive threshold |
| `adaptiveNoiseMultiplier` | `1.9` | Noise multiplier |
| `adaptiveNoiseMargin` | `10.0` | Additional noise margin |

### Practical tuning

- Missed quiet speech: lower the relevant energy thresholds gradually and retest in the actual room/device position.
- False triggers: raise thresholds, reduce microphone gain/noise, or increase the start ratio/window.
- Utterances ending too early: increase the end window.
- Replies feeling slow: shorter end windows and one-pass mode can reduce latency, with a possible accuracy/reliability trade-off.

Avoid changing several values at once; record the device, room conditions, and before/after behavior.

## Context, retries, and queues

- `contextUtterances = 10`: recent utterances available to the conversational prompt.
- `contextChars = 1600`: local context character budget.
- `resetContextMs = 900000`: context reset interval (15 minutes).
- `dedupeTtlMs = 0`: no time-based dedupe TTL by default; separate generated-reply loop protection remains active.
- `apiTimeoutMs = 25000`: request timeout.
- `apiMaxRetries = 2`: retry count for retryable requests.
- `transcriptionWorkers = 3`, `answerWorkers = 3`: concurrent processing pools.
- `answerBacklog = 12`: bound for normal answer work.
- `playbackProbeBacklog = 1`: bound for short playback-probe work.

## Speech output and repeat behavior

- Spoken answers default to off.
- Spoken speed defaults to `1.0x` in `Config` (the UI stores a selected speed index).
- Spoken language defaults to `auto`.
- Self-reply echo filtering defaults to enabled.
- Repeat-by-answer-prefix defaults to enabled and requires an explicit doubled cue for intentional replay behavior.
- Rhythm-follow/pronunciation practice defaults to disabled.
- Voice-communication capture, acoustic echo cancellation, and noise suppression default to disabled because support and microphone levels vary by device.

The UI exposes additional options and persists them under app preferences. Consult `AnswerMachine.Config` and `MainActivity` when adding or renaming a setting.
