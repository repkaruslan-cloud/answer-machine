package com.example.answermachine;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class AnswerMachine {
    public static class Config {
        public String apiKey = "";
        public String model = "gemini-2.5-flash";

        public int sampleRate = 16000;
        public int frameMs = 20;

        public int startMs = 120;
        public int endMs = 450;
        public double startRatio = 0.60;
        public double endRatio = 0.08;

        public int minUttMs = 200;
        public double maxUttSeconds = 10.0;

        public double energyThreshold = 90.0;
        public double utteranceEnergyThreshold = 35.0;

        /*
         * Adaptive VAD prevents "stuck on Listening" on devices where Android
         * voice processing / echo cancellation makes microphone levels much lower
         * than the old fixed threshold expected.
         */
        public boolean adaptiveVad = true;
        public double adaptiveMinEnergyThreshold = 12.0;
        public double adaptiveNoiseMultiplier = 1.9;
        public double adaptiveNoiseMargin = 10.0;

        public boolean twoPass = false;

        /*
         * UI/output options. spokenAnswers and spokenAnswerSpeed are mainly used by
         * MainActivity for TextToSpeech, while modelBehaviorNotes is injected into
         * Gemini answer prompts as optional extra behavior guidance.
         */
        public boolean spokenAnswers = false;
        public float spokenAnswerSpeed = 1.0f;
        public String spokenAnswerLanguage = "auto"; // "auto", "en", or "es"
        public boolean selfReplyEchoFilter = true;
        public long selfReplyEchoWindowMs = 45000L;
        public double selfReplyEchoSimilarity = 0.90;
        public volatile String selfReplyIgnoreText = "";
        public String modelBehaviorNotes = "";

        /*
         * Repeat-answer commands are deliberately explicit: a cue must be spoken
         * twice in succession and must match a remembered answer phrase. A single
         * matching phrase is never consumed as a replay command, so ordinary
         * requests and pronunciation/follower turns remain available to the router.
         * The legacy field name is retained for saved-setting compatibility.
         */
        public boolean repeatByAnswerPrefix = true;
        public int repeatHistoryLimit = 80;
        public int repeatPrefixMinWords = 2;
        public int repeatPrefixMinChars = 6;
        public int repeatPrefixMaxWords = 24;
        public int repeatBargeInSliceMs = 1000;

        /*
         * When the follower is off, a human shadowing the current/recent TTS
         * answer is deliberately treated like silence. This closes the acoustic
         * feedback loop without preventing a real, unrelated barge-in request.
         */
        public long disabledFollowerSilenceWindowMs = 10000L;

        /*
         * Generated replies are never allowed to replay the same resolved
         * question/answer pair in a tight loop. Explicit doubled cues and the
         * special "emm, emm" command bypass this guard.
         */
        public long generatedReplyLoopGuardMs = 90000L;

        /*
         * Rhythm follower v3 is punctuation-first and intent-aware. TextToSpeech
         * says a natural clause/sentence rather than cutting mechanically at a word
         * count. The dedicated audio turn returns both a transcript and a route:
         * practice follow-up, real conversational request, explicit repeat command,
         * or unclear. Local matching remains the final authority for practice and
         * doubled replay cues.
         */
        public boolean rhythmFollowEnabled = false;
        public int rhythmPhraseWords = 7;       // soft target, not a hard cut
        public int rhythmPhraseMinWords = 3;
        public int rhythmPhraseMaxWords = 12;
        public double rhythmMatchRatio = 0.50;
        public int rhythmMatchMinWords = 1;
        public int rhythmMatchMinChars = 4;
        public int rhythmAttemptStartMs = 60;
        public int rhythmAttemptEndMs = 180;
        public int rhythmAttemptMinMs = 100;
        public int rhythmAttemptMaxMs = 6000;
        public int rhythmTranscribeOutputTokens = 96;
        public int rhythmAdvanceDelayMs = 0;
        public String rhythmModel = "gemini-2.5-flash-lite";

        /*
         * Legacy v1 rewind values remain so an older saved configuration or a
         * customized caller still compiles. The v2 follower does not use them.
         */
        @Deprecated public long rhythmMemoryMs = 120000L;
        @Deprecated public int rhythmMinWords = 1;
        @Deprecated public int rhythmMinChars = 6;
        @Deprecated public int rhythmMaxCueWords = 24;
        @Deprecated public int rhythmRewindMinWords = 3;
        @Deprecated public double rhythmReferenceWordsPerSecond = 2.45;
        @Deprecated public double rhythmMinSpeechRate = 0.45;
        @Deprecated public double rhythmMaxSpeechRate = 1.60;

        /*
         * Hardware communication processing is opt-in. Some Samsung devices
         * initialize this path but deliver severely attenuated microphone audio.
         */
        public boolean useVoiceCommunicationForSpokenAnswers = false;
        public boolean acousticEchoCanceler = false;
        public boolean noiseSuppressor = false;

        /*
         * Separate pools keep later transcription moving while older answers run.
         * Playback slices enter through a bounded lane to prevent TTS echo floods.
         */
        public int transcriptionWorkers = 3;
        public int answerWorkers = 3;
        /*
         * Bound the normal answer/one-pass queue. When a noisy room produces more
         * work than the network can drain, the oldest waiting capture is discarded
         * so a fresh request cannot sit behind an unbounded stale backlog.
         */
        public int answerBacklog = 12;
        public int playbackProbeBacklog = 1;

        public double temperature = 0.0;
        public int maxItems = 3;
        public int maxAnswerWords = 45;
        public int maxOutputTokens = 1024;
        public int transcribeOutputTokens = 180;
        public int apiTimeoutMs = 25000;
        public int apiMaxRetries = 2;
        public int apiRetryBaseMs = 350;

        /**
         * Gemini 2.5 reasoning/thinking budget.
         *
         * -1 = do not send thinkingConfig; use model/API default.
         *  0 = disable/fastest; often best for strict JSON reliability.
         *  500 = low, 1000 = medium, 4000 = high.
         */
        public int thinkingBudget = 0;

        public String answerLanguage = "auto";
        public int contextUtterances = 10;
        public int contextChars = 1600;
        public long resetContextMs = 900000L;
        public long dedupeTtlMs = 0L;
    }

    public interface Listener {
        void onStatus(String message);

        void onTranscript(String source, String transcript, String note);

        void onReply(String source, String question, String answer);

        void onRepeatReply(String source, String cue, String answer, int repeatCount, boolean interrupt);

        void onRhythmAttempt(String source, long sessionId, int phraseIndex,
                             String expected, String heard, double matchScore,
                             boolean accepted);

        /**
         * Fired when a microphone turn reserved for pronunciation is instead routed
         * as a real request or an explicit doubled replay command.
         */
        void onRhythmSessionInterrupted(String source, long sessionId,
                                        int phraseIndex, String transcript,
                                        String reason);

        void onError(String message, Throwable error);
    }

    private final Config cfg;
    private final Listener listener;
    private final ExecutorService transcriptionExecutor;
    private final ThreadPoolExecutor answerExecutor;
    private final ExecutorService rhythmExecutor;
    private final AtomicInteger transcriptionWork = new AtomicInteger();
    private final AtomicInteger answerWork = new AtomicInteger();
    private final AtomicInteger rhythmWork = new AtomicInteger();
    private final AtomicLong nextCaptureId = new AtomicLong(1L);
    /*
     * Incrementing this epoch invalidates every queued/in-flight result from the
     * previous context. A late HTTP response can no longer speak an old answer
     * after Reset Context or after a stop/restart.
     */
    private final AtomicLong processingEpoch = new AtomicLong(1L);
    private final Object playbackProbeLock = new Object();
    private final ArrayDeque<CapturedUtterance> pendingPlaybackProbes = new ArrayDeque<>();
    private boolean playbackProbeRunning = false;
    private long playbackProbeEpoch = 0L;
    private final Object rhythmLaneLock = new Object();
    private CapturedUtterance pendingRhythmAttempt;
    private boolean rhythmAttemptRunning = false;
    private final Object contextLock = new Object();
    private final ArrayDeque<String> context = new ArrayDeque<>();
    private final Map<String, Long> answeredAt = new HashMap<>();
    private final Map<String, Long> deliveredReplyAt = new HashMap<>();
    private final Object selfReplyLock = new Object();
    private final ArrayDeque<SelfReply> selfReplies = new ArrayDeque<>();
    private final Object answerHistoryLock = new Object();
    private final ArrayDeque<SessionAnswer> answerHistory = new ArrayDeque<>();
    private int nextAnswerId = 1;
    private final Object playbackStateLock = new Object();
    private SpokenPlayback lastPronouncedPlayback;
    private long nextPlaybackId = 1L;

    private final Object rhythmFollowerLock = new Object();
    private RhythmExpectation rhythmExpectation;
    private long rhythmFollowerSessionId = 0L;
    private long nextRhythmExpectationToken = 1L;
    private volatile boolean rhythmFollowerEngaged = false;
    private volatile boolean rhythmFollowerAwaiting = false;
    private final AtomicLong segmentationEpoch = new AtomicLong(1L);

    private volatile boolean running = false;
    private Thread recorderThread;
    private AudioRecord audioRecord;
    private AcousticEchoCanceler acousticEchoCanceler;
    private NoiseSuppressor noiseSuppressor;
    private GeminiClient geminiClient;
    private volatile boolean spokenPlaybackActive = false;
    private long lastActivityMs = 0L;

    public AnswerMachine(Config cfg, Listener listener) {
        this.cfg = cfg;
        this.listener = listener;
        int transcribers = Math.max(1, Math.min(8, cfg.transcriptionWorkers));
        int answerers = Math.max(1, Math.min(8, cfg.answerWorkers));
        this.transcriptionExecutor = Executors.newFixedThreadPool(transcribers);
        int answerBacklog = Math.max(1, Math.min(128, cfg.answerBacklog));
        this.answerExecutor = new ThreadPoolExecutor(
                answerers, answerers, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(answerBacklog),
                new ThreadPoolExecutor.DiscardOldestPolicy());
        this.rhythmExecutor = Executors.newSingleThreadExecutor();
    }

    public void setSpokenPlaybackActive(boolean active) {
        spokenPlaybackActive = active;
        synchronized (playbackStateLock) {
            if (lastPronouncedPlayback != null) {
                lastPronouncedPlayback.active = active;
                if (!active) lastPronouncedPlayback.endedAtMs = System.currentTimeMillis();
            }
        }
    }

    public void beginSpokenReply(String answer, float speechRate) {
        if (answer == null || answer.trim().isEmpty()) return;
        String text = answer.trim();
        NormalizedText normalized = normalizeForRepeat(text);
        synchronized (playbackStateLock) {
            lastPronouncedPlayback = new SpokenPlayback(
                    nextPlaybackId++, text, normalized, System.currentTimeMillis(),
                    sanitizeSpeechRate(speechRate));
        }
        rememberSpokenReply(text);
        spokenPlaybackActive = true;
    }

    public void updateSpokenPlaybackRange(int startChar, int endChar) {
        synchronized (playbackStateLock) {
            SpokenPlayback playback = lastPronouncedPlayback;
            if (playback == null || !playback.active) return;
            playback.reportedStartChar = Math.max(0, Math.min(playback.text.length(), startChar));
            playback.reportedEndChar = Math.max(playback.reportedStartChar,
                    Math.min(playback.text.length(), endChar));
            playback.reportedWord = wordIndexAtOrBeforeChar(
                    playback.wordStarts, playback.reportedStartChar);
        }
    }

    public void endSpokenReply() {
        spokenPlaybackActive = false;
        synchronized (playbackStateLock) {
            if (lastPronouncedPlayback != null) {
                lastPronouncedPlayback.active = false;
                lastPronouncedPlayback.endedAtMs = System.currentTimeMillis();
            }
        }
    }

    /**
     * Reserve microphone turns for one call-and-response answer. While a follower
     * session is engaged, TTS echo and transition audio are discarded locally
     * instead of becoming ordinary Gemini questions.
     */
    public void beginRhythmFollowerSession(long sessionId) {
        if (!cfg.rhythmFollowEnabled || !cfg.spokenAnswers || sessionId <= 0L) return;
        synchronized (rhythmFollowerLock) {
            rhythmFollowerSessionId = sessionId;
            rhythmExpectation = null;
            rhythmFollowerEngaged = true;
            rhythmFollowerAwaiting = false;
        }
        clearPendingRhythmAttempt();
        segmentationEpoch.incrementAndGet();
    }

    /**
     * Open the user's turn only after TextToSpeech has completely finished the
     * phrase. Returning false means that the UI session is no longer current.
     */
    public boolean armRhythmFollowerPhrase(
            long sessionId, int phraseIndex, String phrase) {
        if (!cfg.rhythmFollowEnabled || !cfg.spokenAnswers
                || phrase == null || phrase.trim().isEmpty()) return false;
        NormalizedText normalized = normalizeForRepeat(phrase);
        if (normalized.words.length == 0) return false;

        synchronized (rhythmFollowerLock) {
            if (!rhythmFollowerEngaged || rhythmFollowerSessionId != sessionId) {
                return false;
            }
            rhythmExpectation = new RhythmExpectation(
                    nextRhythmExpectationToken++, sessionId,
                    Math.max(0, phraseIndex), phrase.trim(), normalized);
            rhythmFollowerAwaiting = true;
        }

        clearPendingRhythmAttempt();
        /*
         * Flush any VAD segment or pre-roll left by the phone speaker. The next
         * frame starts a clean, low-latency user attempt.
         */
        segmentationEpoch.incrementAndGet();
        return true;
    }

    public void endRhythmFollowerSession(long sessionId) {
        boolean changed = false;
        synchronized (rhythmFollowerLock) {
            if (!rhythmFollowerEngaged) return;
            if (sessionId > 0L && rhythmFollowerSessionId != sessionId) return;
            rhythmExpectation = null;
            rhythmFollowerSessionId = 0L;
            rhythmFollowerAwaiting = false;
            rhythmFollowerEngaged = false;
            changed = true;
        }
        if (changed) {
            clearPendingRhythmAttempt();
            segmentationEpoch.incrementAndGet();
        }
    }

    private RhythmExpectation captureRhythmExpectation() {
        synchronized (rhythmFollowerLock) {
            return rhythmFollowerAwaiting ? rhythmExpectation : null;
        }
    }

    private boolean isCurrentRhythmExpectation(RhythmExpectation expected) {
        if (expected == null) return false;
        synchronized (rhythmFollowerLock) {
            return rhythmFollowerEngaged && rhythmFollowerAwaiting
                    && rhythmExpectation != null
                    && rhythmExpectation.token == expected.token
                    && rhythmExpectation.sessionId == expected.sessionId
                    && rhythmExpectation.phraseIndex == expected.phraseIndex;
        }
    }

    private void clearPendingRhythmAttempt() {
        synchronized (rhythmLaneLock) {
            pendingRhythmAttempt = null;
        }
    }

    public void rememberSpokenReply(String answer) {
        if (!cfg.spokenAnswers || !cfg.selfReplyEchoFilter) return;
        if (answer == null || answer.trim().isEmpty()) return;

        String normalized = normalizeSelfReplyKey(answer);

        if (normalized.isEmpty()) return;

        long now = System.currentTimeMillis();

        synchronized (selfReplyLock) {
            pruneSelfRepliesLocked(now);

            selfReplies.addLast(new SelfReply(answer.trim(), normalized, now));

            while (selfReplies.size() > 5) {
                selfReplies.removeFirst();
            }

            updateSelfReplyIgnoreTextLocked();
        }
    }

    public void clearSpokenReplyMemory() {
        synchronized (selfReplyLock) {
            selfReplies.clear();
            cfg.selfReplyIgnoreText = "";
        }
        synchronized (playbackStateLock) {
            lastPronouncedPlayback = null;
            nextPlaybackId = 1L;
        }
        spokenPlaybackActive = false;
        endRhythmFollowerSession(0L);
    }

    public void start() {
        if (running) return;

        running = true;
        geminiClient = new GeminiClient(cfg);

        recorderThread = new Thread(this::recordLoop, "AnswerMachine-AudioRecord");
        recorderThread.start();

        listener.onStatus("Listening");
    }

    public void stop() {
        running = false;
        processingEpoch.incrementAndGet();
        segmentationEpoch.incrementAndGet();

        try {
            if (audioRecord != null) {
                audioRecord.stop();
            }
        } catch (Exception ignored) {
        }

        try {
            if (audioRecord != null) {
                audioRecord.release();
            }
        } catch (Exception ignored) {
        }

        audioRecord = null;
        releaseAudioEffects();

        if (recorderThread != null) {
            recorderThread.interrupt();
            try {
                recorderThread.join(500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            recorderThread = null;
        }

        synchronized (playbackProbeLock) {
            pendingPlaybackProbes.clear();
            playbackProbeRunning = false;
            playbackProbeEpoch = 0L;
        }
        endRhythmFollowerSession(0L);
        synchronized (rhythmLaneLock) {
            pendingRhythmAttempt = null;
            rhythmAttemptRunning = false;
        }
        transcriptionExecutor.shutdownNow();
        answerExecutor.shutdownNow();
        rhythmExecutor.shutdownNow();
    }

    public void clearContext() {
        /*
         * Invalidate first. Network calls already in progress may finish, but their
         * epoch check prevents them from publishing stale transcripts or replies.
         */
        processingEpoch.incrementAndGet();
        segmentationEpoch.incrementAndGet();

        synchronized (playbackProbeLock) {
            pendingPlaybackProbes.clear();
            playbackProbeRunning = false;
            playbackProbeEpoch = 0L;
        }
        clearPendingRhythmAttempt();

        /*
         * Queued tasks have not acquired their running-work counters. Removing
         * them makes Reset Context an immediate recovery operation instead of
         * waiting for a stale queue to drain.
         */
        answerExecutor.getQueue().clear();
        if (transcriptionExecutor instanceof ThreadPoolExecutor) {
            ((ThreadPoolExecutor) transcriptionExecutor).getQueue().clear();
        }

        synchronized (contextLock) {
            context.clear();
            answeredAt.clear();
            deliveredReplyAt.clear();
            lastActivityMs = 0L;
        }

        clearSpokenReplyMemory();
        clearAnswerHistory();

        listener.onStatus(running ? "Listening - context cleared" : "Context cleared");
    }

    private boolean isCurrentEpoch(long epoch) {
        return running && epoch > 0L && processingEpoch.get() == epoch;
    }

    @SuppressLint("MissingPermission")
    private void recordLoop() {
        int frameSamples = cfg.sampleRate * cfg.frameMs / 1000;
        int minBuffer = AudioRecord.getMinBufferSize(
                cfg.sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);

        if (frameSamples <= 0) {
            listener.onError("Invalid audio frame settings.", null);
            running = false;
            return;
        }

        if (minBuffer == AudioRecord.ERROR || minBuffer == AudioRecord.ERROR_BAD_VALUE) {
            listener.onError("Unsupported audio settings on this device.", null);
            running = false;
            return;
        }

        int bufferSizeBytes = Math.max(minBuffer, frameSamples * 2 * 10);

        Segmenter segmenter = new Segmenter();

        try {
            audioRecord = createAudioRecord(bufferSizeBytes);

            if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                throw new IllegalStateException("AudioRecord failed to initialize.");
            }

            enableAudioEffects(audioRecord.getAudioSessionId());

            audioRecord.startRecording();
            listener.onStatus("Listening");

            short[] frame = new short[frameSamples];

            while (running && !Thread.currentThread().isInterrupted()) {
                int total = 0;

                while (running && total < frameSamples) {
                    int read = audioRecord.read(frame, total, frameSamples - total, AudioRecord.READ_BLOCKING);

                    if (read < 0) {
                        throw new IllegalStateException("AudioRecord read error: " + read);
                    }

                    if (read == 0) {
                        continue;
                    }

                    total += read;
                }

                if (running && total == frameSamples) {
                    short[] copy = new short[frameSamples];
                    System.arraycopy(frame, 0, copy, 0, frameSamples);
                    segmenter.accept(copy);
                }
            }
        } catch (Throwable t) {
            boolean report = running;
            running = false;
            if (report) listener.onError("Microphone capture failed.", t);
        } finally {
            try {
                if (audioRecord != null) audioRecord.stop();
            } catch (Exception ignored) {
            }

            try {
                if (audioRecord != null) audioRecord.release();
            } catch (Exception ignored) {
            }

            audioRecord = null;
            releaseAudioEffects();
        }
    }

    private AudioRecord createAudioRecord(int bufferSizeBytes) {
        int preferredSource = (cfg.spokenAnswers && cfg.useVoiceCommunicationForSpokenAnswers)
                ? MediaRecorder.AudioSource.VOICE_COMMUNICATION
                : MediaRecorder.AudioSource.VOICE_RECOGNITION;

        AudioRecord record = new AudioRecord(
                preferredSource,
                cfg.sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSizeBytes);

        if (record.getState() == AudioRecord.STATE_INITIALIZED
                || preferredSource == MediaRecorder.AudioSource.VOICE_RECOGNITION) {
            return record;
        }

        try {
            record.release();
        } catch (Exception ignored) {
        }

        return new AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                cfg.sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSizeBytes);
    }

    private synchronized void enableAudioEffects(int audioSessionId) {
        releaseAudioEffects();

        if (audioSessionId <= 0) {
            return;
        }

        if (cfg.acousticEchoCanceler && AcousticEchoCanceler.isAvailable()) {
            try {
                acousticEchoCanceler = AcousticEchoCanceler.create(audioSessionId);

                if (acousticEchoCanceler != null) {
                    acousticEchoCanceler.setEnabled(true);
                }
            } catch (Throwable ignored) {
                acousticEchoCanceler = null;
            }
        }

        if (cfg.noiseSuppressor && NoiseSuppressor.isAvailable()) {
            try {
                noiseSuppressor = NoiseSuppressor.create(audioSessionId);

                if (noiseSuppressor != null) {
                    noiseSuppressor.setEnabled(true);
                }
            } catch (Throwable ignored) {
                noiseSuppressor = null;
            }
        }
    }

    private synchronized void releaseAudioEffects() {
        if (acousticEchoCanceler != null) {
            try {
                acousticEchoCanceler.release();
            } catch (Exception ignored) {
            }
            acousticEchoCanceler = null;
        }

        if (noiseSuppressor != null) {
            try {
                noiseSuppressor.release();
            } catch (Exception ignored) {
            }
            noiseSuppressor = null;
        }
    }

    private boolean needsTranscriptFirst() {
        /*
         * Respect the user's speed/reliability choice. One-pass still returns a
         * verbatim transcript, so explicit doubled replay cues can be handled
         * locally before any generated item is presented.
         */
        return cfg.twoPass;
    }

    private void submitUtterance(
            short[] audioPcm,
            boolean playbackActiveDuringUtterance,
            boolean rhythmReservedAtStart,
            RhythmExpectation rhythmExpectedAtStart) {
        if (!running || audioPcm == null || audioPcm.length == 0) return;
        PlaybackSnapshot playback = capturePlaybackSnapshot();
        long epoch = processingEpoch.get();
        CapturedUtterance capture = new CapturedUtterance(
                nextCaptureId.getAndIncrement(), epoch,
                audioPcm, System.currentTimeMillis(),
                Math.max(1L, Math.round(audioPcm.length * 1000.0 / Math.max(1, cfg.sampleRate))),
                playbackActiveDuringUtterance || (playback != null && playback.active),
                playback, rhythmReservedAtStart, rhythmExpectedAtStart);

        if (capture.rhythmReservedAtCapture) {
            /*
             * During a follower session, only a clean user turn opened after TTS
             * completion may reach the dedicated transcription lane. Speaker echo
             * and between-phrase transition audio are discarded without an API call.
             */
            if (capture.rhythmExpectation != null
                    && !capture.playbackActiveAtCapture
                    && isCurrentRhythmExpectation(capture.rhythmExpectation)) {
                enqueueRhythmAttempt(capture);
            }
            return;
        }

        /*
         * Never send TTS-time audio directly to one-pass answer generation.
         * Playback slices first enter one bounded transcription lane, where echo,
         * disabled-follower shadowing, noise, and explicit replay commands are
         * resolved before an answer request can be created. This is the primary
         * feedback-loop and worker-starvation fix.
         */
        if (capture.playbackActiveAtCapture) {
            enqueuePlaybackProbe(capture);
        } else if (needsTranscriptFirst()) {
            submitTranscription(capture, false);
        } else {
            submitOnePass(capture);
        }
    }

    private void enqueuePlaybackProbe(CapturedUtterance capture) {
        if (capture == null || !isCurrentEpoch(capture.epoch)) return;
        CapturedUtterance startNow = null;
        synchronized (playbackProbeLock) {
            if (!isCurrentEpoch(capture.epoch)) return;
            if (!playbackProbeRunning || playbackProbeEpoch != capture.epoch) {
                pendingPlaybackProbes.clear();
                playbackProbeRunning = true;
                playbackProbeEpoch = capture.epoch;
                startNow = capture;
            } else {
                int limit = Math.max(1, Math.min(32, cfg.playbackProbeBacklog));
                while (pendingPlaybackProbes.size() >= limit) {
                    pendingPlaybackProbes.removeFirst();
                }
                pendingPlaybackProbes.addLast(capture);
            }
        }
        if (startNow != null) submitTranscription(startNow, true);
    }

    private void finishPlaybackProbe(long epoch) {
        CapturedUtterance next = null;
        synchronized (playbackProbeLock) {
            /*
             * A late completion from an invalidated context must not clear or
             * advance the lane currently serving a newer context.
             */
            if (epoch != playbackProbeEpoch) return;
            if (!isCurrentEpoch(epoch)) {
                pendingPlaybackProbes.clear();
                playbackProbeRunning = false;
                playbackProbeEpoch = 0L;
                return;
            }
            while (!pendingPlaybackProbes.isEmpty()) {
                // Newest first; discard stale older echo slices.
                CapturedUtterance candidate = pendingPlaybackProbes.removeLast();
                pendingPlaybackProbes.clear();
                if (candidate.epoch == epoch) {
                    next = candidate;
                }
                break;
            }
            if (next == null) {
                playbackProbeRunning = false;
                playbackProbeEpoch = 0L;
            }
        }
        if (next != null) submitTranscription(next, true);
    }

    private void enqueueRhythmAttempt(CapturedUtterance capture) {
        if (capture == null || capture.rhythmExpectation == null
                || !isCurrentRhythmExpectation(capture.rhythmExpectation)) return;

        CapturedUtterance startNow = null;
        synchronized (rhythmLaneLock) {
            if (!running) return;
            if (!rhythmAttemptRunning) {
                rhythmAttemptRunning = true;
                startNow = capture;
            } else {
                // One newest retry is enough; do not build an expensive API backlog.
                pendingRhythmAttempt = capture;
            }
        }
        if (startNow != null) submitRhythmAttempt(startNow);
    }

    private void submitRhythmAttempt(CapturedUtterance capture) {
        if (capture == null || capture.rhythmExpectation == null
                || !isCurrentEpoch(capture.epoch)) {
            finishRhythmAttempt();
            return;
        }

        rhythmWork.incrementAndGet();
        try {
            rhythmExecutor.submit(() -> {
                try {
                    processRhythmAttemptCapture(capture);
                } finally {
                    rhythmWork.decrementAndGet();
                    finishRhythmAttempt();
                    updateIdleStatus();
                }
            });
        } catch (RejectedExecutionException ignored) {
            rhythmWork.decrementAndGet();
            finishRhythmAttempt();
        }
    }

    private void finishRhythmAttempt() {
        CapturedUtterance next = null;
        synchronized (rhythmLaneLock) {
            if (!running) {
                pendingRhythmAttempt = null;
                rhythmAttemptRunning = false;
                return;
            }
            if (pendingRhythmAttempt != null) {
                next = pendingRhythmAttempt;
                pendingRhythmAttempt = null;
            } else {
                rhythmAttemptRunning = false;
            }
        }

        if (next != null) {
            if (isCurrentRhythmExpectation(next.rhythmExpectation)) {
                submitRhythmAttempt(next);
            } else {
                synchronized (rhythmLaneLock) {
                    rhythmAttemptRunning = false;
                }
            }
        }
    }

    private void submitTranscription(CapturedUtterance capture, boolean playbackLane) {
        if (capture == null || !isCurrentEpoch(capture.epoch)) {
            if (playbackLane && capture != null) finishPlaybackProbe(capture.epoch);
            return;
        }
        try {
            transcriptionExecutor.execute(() -> {
                transcriptionWork.incrementAndGet();
                try {
                    processTranscription(capture);
                } finally {
                    transcriptionWork.decrementAndGet();
                    if (playbackLane) finishPlaybackProbe(capture.epoch);
                    updateIdleStatus();
                }
            });
        } catch (RejectedExecutionException ignored) {
            if (playbackLane) finishPlaybackProbe(capture.epoch);
        }
    }

    private void submitOnePass(CapturedUtterance capture) {
        if (capture == null || !isCurrentEpoch(capture.epoch)) return;
        try {
            answerExecutor.execute(() -> {
                answerWork.incrementAndGet();
                try {
                    processOnePassCapture(capture);
                } finally {
                    answerWork.decrementAndGet();
                    updateIdleStatus();
                }
            });
        } catch (RejectedExecutionException ignored) {
            // The executor is stopping; no work counter was acquired.
        }
    }

    private void processRhythmAttemptCapture(CapturedUtterance capture) {
        if (capture == null || capture.rhythmExpectation == null
                || !isCurrentEpoch(capture.epoch)) return;
        RhythmExpectation expected = capture.rhythmExpectation;
        if (!isCurrentRhythmExpectation(expected)) return;

        try {
            listener.onStatus("Checking your turn");
            byte[] wavBytes = WavUtil.pcm16ToWav(capture.audioPcm, cfg.sampleRate);
            JSONObject data = geminiClient.transcribeRhythmAttempt(
                    "mic", wavBytes, expected.phrase);
            String transcript = data.optString("transcript", "").trim();
            String note = data.optString("note", "").trim();
            String turnType = normalizeRhythmTurnType(
                    data.optString("turn_type", ""));
            double turnConfidence = Math.max(0.0, Math.min(1.0,
                    data.optDouble("confidence", 0.0)));

            if (!isCurrentEpoch(capture.epoch)
                    || !isCurrentRhythmExpectation(expected)) return;
            if (transcript.isEmpty()) {
                listener.onStatus("Your turn - I did not catch that");
                return;
            }

            RepeatDecision fillerRepeat = findEmmRepeatDecision(
                    transcript, capture.playbackActiveAtCapture);
            if (fillerRepeat != null) {
                listener.onTranscript("mic/rhythm", transcript,
                        appendNote(note, "explicit emm-emm repeat-last command"));
                endRhythmFollowerSession(expected.sessionId);
                listener.onRhythmSessionInterrupted(
                        "mic/rhythm", expected.sessionId, expected.phraseIndex,
                        transcript, "repeat_command");
                dispatchRepeatDecision("mic/rhythm",
                        forceInterrupt(fillerRepeat));
                return;
            }

            RepeatDecision explicitRepeat = findExplicitRepeatDecision(
                    transcript, capture.playbackActiveAtCapture);
            if (explicitRepeat != null) {
                listener.onTranscript("mic/rhythm", transcript,
                        appendNote(note, "explicit doubled repeat command"));
                endRhythmFollowerSession(expected.sessionId);
                listener.onRhythmSessionInterrupted(
                        "mic/rhythm", expected.sessionId, expected.phraseIndex,
                        transcript, "repeat_command");
                dispatchRepeatDecision("mic/rhythm",
                        forceInterrupt(explicitRepeat));
                return;
            }

            RhythmAttemptDecision decision =
                    evaluateRhythmAttempt(expected, transcript);
            if (decision == null) return;

            if (shouldRouteRhythmAsRequest(
                    expected, transcript, turnType, turnConfidence, decision)) {
                listener.onTranscript("mic/request", transcript,
                        appendNote(note, "routed as a conversational request"));
                endRhythmFollowerSession(expected.sessionId);
                listener.onRhythmSessionInterrupted(
                        "mic/request", expected.sessionId, expected.phraseIndex,
                        transcript, "new_request");

                String contextText = contextBeforeNewRequest();
                rememberTranscript("mic", transcript);
                submitAnswer(capture.id, capture.epoch, contextText,
                        "mic/rhythm-request", transcript);
                listener.onStatus("Request understood - answering");
                return;
            }

            boolean accepted = decision.accepted;
            if (accepted && !completeRhythmExpectation(expected)) return;

            String routeNote;
            if (accepted) {
                routeNote = "practice follow-up accepted";
            } else if ("repeat_command".equals(turnType)) {
                routeNote = "unverified repeat cue; say the same remembered phrase twice";
            } else {
                routeNote = "practice follow-up not sufficient yet";
            }

            listener.onTranscript("mic/rhythm", transcript,
                    appendNote(note, routeNote));
            listener.onRhythmAttempt(
                    "mic/rhythm",
                    expected.sessionId,
                    expected.phraseIndex,
                    expected.phrase,
                    transcript,
                    decision.score,
                    accepted);
            listener.onStatus(accepted
                    ? "Matched - continuing now"
                    : "Try that phrase again, or ask a new question");
        } catch (Throwable t) {
            if (isCurrentEpoch(capture.epoch)
                    && isCurrentRhythmExpectation(expected)) {
                listener.onError("Rhythm follower transcription failed.", t);
                listener.onStatus("Your turn - try again");
            }
        }
    }

    private RepeatDecision forceInterrupt(RepeatDecision decision) {
        if (decision == null) return null;
        return new RepeatDecision(
                decision.cueText, decision.answerText, decision.repeatCount,
                true, decision.ignoreShadow);
    }

    private boolean completeRhythmExpectation(RhythmExpectation expected) {
        if (expected == null) return false;
        synchronized (rhythmFollowerLock) {
            if (!rhythmFollowerEngaged || !rhythmFollowerAwaiting
                    || rhythmExpectation == null
                    || rhythmExpectation.token != expected.token) {
                return false;
            }
            rhythmExpectation = null;
            rhythmFollowerAwaiting = false;
        }
        clearPendingRhythmAttempt();
        segmentationEpoch.incrementAndGet();
        return true;
    }

    private String normalizeRhythmTurnType(String value) {
        String type = value == null ? "" : value.trim()
                .toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        if ("follow_attempt".equals(type) || "practice_follow_up".equals(type)
                || "practice".equals(type) || "imitation".equals(type)) {
            return "follow_attempt";
        }
        if ("new_request".equals(type) || "request".equals(type)
                || "conversational_request".equals(type)
                || "context_follow_up".equals(type)
                || "question".equals(type) || "command".equals(type)) {
            return "new_request";
        }
        if ("repeat_command".equals(type) || "replay_command".equals(type)
                || "repeat_answer".equals(type)) {
            return "repeat_command";
        }
        if ("unclear".equals(type) || "noise".equals(type)
                || "silence".equals(type)) {
            return "unclear";
        }
        return "unknown";
    }

    private boolean shouldRouteRhythmAsRequest(
            RhythmExpectation expected,
            String transcript,
            String turnType,
            double confidence,
            RhythmAttemptDecision decision) {
        if (decision == null) return false;

        boolean tightPractice = decision.accepted
                && decision.coverage >= 0.78
                && decision.precision >= 0.90;

        if ("new_request".equals(turnType)) {
            return !tightPractice;
        }
        if ("follow_attempt".equals(turnType)) {
            return !decision.accepted
                    && confidence < 0.55
                    && looksLikeConversationalRequest(transcript);
        }
        if ("repeat_command".equals(turnType)) {
            return !tightPractice;
        }
        if ("unclear".equals(turnType)) {
            return !tightPractice
                    && confidence < 0.45
                    && looksLikeConversationalRequest(transcript);
        }

        return !tightPractice
                && looksLikeConversationalRequest(transcript);
    }

    private boolean looksLikeConversationalRequest(String transcript) {
        if (transcript == null || transcript.trim().isEmpty()) return false;
        if (transcript.indexOf('?') >= 0 || transcript.indexOf('¿') >= 0) {
            return true;
        }

        String normalized = normalizeSelfReplyKey(transcript);
        if (normalized.isEmpty()) return false;
        String padded = " " + normalized + " ";

        String[] starts = new String[]{
                "who ", "what ", "when ", "where ", "why ", "how ",
                "can ", "could ", "would ", "will ", "should ",
                "is ", "are ", "do ", "does ", "did ",
                "tell ", "explain ", "show ", "give ", "help ",
                "please ", "stop ", "cancel ", "skip ", "change ",
                "answer ", "also ", "and ", "what about ", "how about ",
                "quien ", "que ", "cuando ", "donde ", "por que ",
                "como ", "cuanto ", "puedes ", "podrias ", "dime ",
                "explica ", "muestra ", "dame ", "ayuda ", "por favor ",
                "para ", "detente ", "cambia ", "responde ",
                "tambien ", "y "
        };
        for (String prefix : starts) {
            if (normalized.startsWith(prefix)) return true;
        }

        return padded.contains(" tell me ")
                || padded.contains(" i want ")
                || padded.contains(" i need ")
                || padded.contains(" quiero ")
                || padded.contains(" necesito ");
    }

    private void processTranscription(CapturedUtterance capture) {
        if (capture == null || !isCurrentEpoch(capture.epoch)) return;
        String sourceName = "mic";
        refreshSelfReplyIgnoreText();
        try {
            listener.onStatus("Transcribing speech (" + activeWorkCount() + " active)");
            byte[] wavBytes = WavUtil.pcm16ToWav(capture.audioPcm, cfg.sampleRate);
            JSONObject data = geminiClient.transcribeAudio(sourceName, wavBytes);
            if (!isCurrentEpoch(capture.epoch)) return;

            String transcript = data.optString("transcript", "").trim();
            String note = data.optString("note", "").trim();
            String audioEvent = normalizeAudioEvent(
                    data.optString("audio_event", ""));

            /*
             * "emm, emm" is an intentional local command even though an ASR model
             * may label hesitation sounds as filler/noise.
             */
            RepeatDecision fillerRepeat = findEmmRepeatDecision(
                    transcript, capture.playbackActiveAtCapture);
            if (fillerRepeat != null) {
                listener.onTranscript(sourceName, transcript,
                        appendNote(note, "explicit emm-emm repeat-last command"));
                dispatchRepeatDecision(sourceName, fillerRepeat);
                return;
            }

            if (transcript.isEmpty()
                    || isNonSpeechAudioEvent(audioEvent)
                    || transcriptLooksLikeNoiseLabel(transcript)) {
                if (!transcript.isEmpty()) {
                    listener.onTranscript(sourceName, transcript,
                            appendNote(note, "treated as silence/noise"));
                }
                listener.onStatus("Listening - silence/noise ignored");
                return;
            }

            RepeatDecision explicitRepeat = findExplicitRepeatDecision(
                    transcript, capture.playbackActiveAtCapture);
            if (explicitRepeat != null) {
                listener.onTranscript(sourceName, transcript,
                        appendNote(note, "explicit doubled repeat cue"));
                dispatchRepeatDecision(sourceName, explicitRepeat);
                return;
            }

            boolean playbackRelated = isPlaybackRelated(capture);
            if (playbackRelated) {
                /*
                 * Do not depend on a probabilistic note flag here. Locally remove
                 * known recent TTS text every time the audio was captured during or
                 * immediately after playback. A deliberate doubled replay command
                 * has already been handled above.
                 */
                SelfEchoResult echo = filterSelfReplyEchoFromTranscript(transcript);
                if (echo.onlyEcho) {
                    listener.onTranscript(sourceName, transcript,
                            appendNote(note, "ignored spoken-reply echo/shadow"));
                    listener.onStatus("Listening - echo/shadow counted as silence");
                    return;
                }
                if (echo.changed) {
                    transcript = echo.cleanedText;
                    note = appendNote(note, "removed spoken-reply echo/shadow");
                }
            }

            if (transcript.isEmpty()) return;

            /*
             * With follow-after disabled, saying along with the current answer has
             * no conversational meaning. Treat a strong local phrase match as
             * silence, but leave unrelated requests routable.
             */
            if (isDisabledFollowerShadow(transcript, capture)) {
                listener.onTranscript(sourceName, transcript,
                        appendNote(note, "disabled follow-after speech treated as silence"));
                listener.onStatus("Listening - follow-after counted as silence");
                return;
            }

            /*
             * Echo stripping can expose the special command in a mixed TTS/user
             * transcript, so check it once more after local cleaning.
             */
            fillerRepeat = findEmmRepeatDecision(transcript, false);
            if (fillerRepeat != null) {
                listener.onTranscript(sourceName, transcript,
                        appendNote(note, "explicit emm-emm repeat-last command"));
                dispatchRepeatDecision(sourceName, fillerRepeat);
                return;
            }

            if (!isCurrentEpoch(capture.epoch)) return;
            listener.onTranscript(sourceName, transcript, note);

            String contextText = contextBeforeNewRequest();
            if (!isCurrentEpoch(capture.epoch)) return;
            rememberTranscript(sourceName, transcript);
            submitAnswer(capture.id, capture.epoch,
                    contextText, sourceName, transcript);
        } catch (Throwable t) {
            if (isCurrentEpoch(capture.epoch)) listener.onError(
                    "Gemini transcription failed for request #" + capture.id + ".", t);
        }
    }

    private void submitAnswer(long captureId, long epoch, String contextText,
                              String sourceName, String transcript) {
        if (!isCurrentEpoch(epoch)) return;
        try {
            answerExecutor.execute(() -> {
                answerWork.incrementAndGet();
                try {
                    if (!isCurrentEpoch(epoch)) return;
                    listener.onStatus("Answering request #" + captureId
                            + " (" + activeWorkCount() + " active)");
                    JSONObject data = geminiClient.answerTranscript(
                            contextText, sourceName, transcript);
                    if (!isCurrentEpoch(epoch)) return;
                    printItems(sourceName, data, false, epoch);
                } catch (Throwable t) {
                    if (isCurrentEpoch(epoch)) listener.onError(
                            "Gemini answer failed for request #" + captureId + ".", t);
                } finally {
                    answerWork.decrementAndGet();
                    updateIdleStatus();
                }
            });
        } catch (RejectedExecutionException ignored) {
            // The executor is stopping; no work counter was acquired.
        }
    }

    private void processOnePassCapture(CapturedUtterance capture) {
        if (capture == null || !isCurrentEpoch(capture.epoch)) return;
        String sourceName = "mic";
        String contextText = contextBeforeNewRequest();
        if (!isCurrentEpoch(capture.epoch)) return;
        refreshSelfReplyIgnoreText();
        try {
            listener.onStatus("Processing request #" + capture.id);
            byte[] wavBytes = WavUtil.pcm16ToWav(capture.audioPcm, cfg.sampleRate);
            JSONObject data = geminiClient.onePassAudio(contextText, sourceName, wavBytes);
            if (!isCurrentEpoch(capture.epoch)) return;

            String transcript = data.optString("transcript", "").trim();
            String note = data.optString("note", "").trim();
            String audioEvent = normalizeAudioEvent(
                    data.optString("audio_event", ""));
            String turnType = normalizeAnswerTurnType(
                    data.optString("turn_type", ""));

            RepeatDecision fillerRepeat = findEmmRepeatDecision(
                    transcript, capture.playbackActiveAtCapture);
            if (fillerRepeat != null) {
                listener.onTranscript(sourceName, transcript,
                        appendNote(note, "explicit emm-emm repeat-last command"));
                dispatchRepeatDecision(sourceName, fillerRepeat);
                return;
            }

            /*
             * Enforce the model's silence/noise route locally. Even if malformed
             * output contains an item, not_a_request must never become speech.
             */
            if (transcript.isEmpty()
                    || isNonSpeechAudioEvent(audioEvent)
                    || transcriptLooksLikeNoiseLabel(transcript)) {
                if (!transcript.isEmpty()) {
                    listener.onTranscript(sourceName, transcript,
                            appendNote(note, "treated as silence/noise"));
                }
                listener.onStatus("Listening - silence/noise ignored");
                return;
            }

            RepeatDecision repeat = findExplicitRepeatDecision(
                    transcript, capture.playbackActiveAtCapture);
            if (repeat != null) {
                listener.onTranscript(sourceName, transcript,
                        appendNote(note, "explicit doubled repeat cue"));
                dispatchRepeatDecision(sourceName, repeat);
                return;
            }

            if ("not_a_request".equals(turnType)) {
                listener.onTranscript(sourceName, transcript,
                        appendNote(note, "filler/background turn treated as silence"));
                listener.onStatus("Listening - silence/noise ignored");
                return;
            }

            boolean playbackRelated = isPlaybackRelated(capture);
            if (playbackRelated) {
                SelfEchoResult echo =
                        filterSelfReplyEchoFromTranscript(transcript);
                if (echo.onlyEcho) {
                    listener.onTranscript(sourceName, transcript,
                            appendNote(note, "ignored spoken-reply echo/shadow"));
                    listener.onStatus("Listening - echo/shadow counted as silence");
                    return;
                }
                if (echo.changed) {
                    transcript = echo.cleanedText;
                    note = appendNote(note,
                            "removed spoken-reply echo/shadow");
                }
            }

            if (transcript.isEmpty()) return;
            if (isDisabledFollowerShadow(transcript, capture)) {
                listener.onTranscript(sourceName, transcript,
                        appendNote(note, "disabled follow-after speech treated as silence"));
                listener.onStatus("Listening - follow-after counted as silence");
                return;
            }

            fillerRepeat = findEmmRepeatDecision(transcript, false);
            if (fillerRepeat != null) {
                listener.onTranscript(sourceName, transcript,
                        appendNote(note, "explicit emm-emm repeat-last command"));
                dispatchRepeatDecision(sourceName, fillerRepeat);
                return;
            }

            listener.onTranscript(sourceName, transcript, note);
            rememberTranscript(sourceName, transcript);

            if (playbackRelated) {
                /*
                 * If a recent TTS fragment was removed, the one-pass generated
                 * items were based on contaminated input. Answer the clean human
                 * remainder instead of publishing those stale items.
                 */
                submitAnswer(capture.id, capture.epoch,
                        contextText, sourceName, transcript);
                return;
            }

            printItems(sourceName, data, false, capture.epoch);
        } catch (Throwable t) {
            if (isCurrentEpoch(capture.epoch)) listener.onError(
                    "Gemini one-pass processing failed for request #" + capture.id + ".", t);
        }
    }

    private String contextBeforeNewRequest() {
        String contextText;
        synchronized (contextLock) {
            long now = System.currentTimeMillis();
            if (cfg.resetContextMs > 0 && lastActivityMs > 0
                    && now - lastActivityMs > cfg.resetContextMs) {
                context.clear();
                answeredAt.clear();
                deliveredReplyAt.clear();
                clearAnswerHistory();
                listener.onStatus("Listening - context reset");
            }
            lastActivityMs = now;
            contextText = contextToTextLocked();
        }
        return contextText;
    }

    private int activeWorkCount() {
        return Math.max(0, transcriptionWork.get())
                + Math.max(0, answerWork.get())
                + Math.max(0, rhythmWork.get());
    }

    private void updateIdleStatus() {
        if (!running) return;
        int active = activeWorkCount();
        if (rhythmFollowerAwaiting) {
            listener.onStatus(active > 0
                    ? "Rhythm follower - checking your phrase"
                    : "Your turn - repeat the phrase");
        } else if (rhythmFollowerEngaged) {
            listener.onStatus("Rhythm follower - continuing");
        } else {
            listener.onStatus(active > 0
                    ? "Listening - " + active + " request"
                        + (active == 1 ? "" : "s") + " processing"
                    : "Listening");
        }
    }

    private void printItems(
            String sourceName, JSONObject data,
            boolean echoGuardActive, long epoch) {
        if (data == null || !isCurrentEpoch(epoch)) return;
        JSONArray items = data.optJSONArray("items");
        if (items == null) return;

        String turnType = normalizeAnswerTurnType(
                data.optString("turn_type", ""));
        String routedSource = sourceName == null ? "mic" : sourceName;

        /*
         * Schema/prompt violations must fail closed: silence, filler, background
         * bustle/rustling, and other not-a-request turns cannot publish items.
         */
        if ("not_a_request".equals(turnType)
                || isNonSpeechAudioEvent(normalizeAudioEvent(
                    data.optString("audio_event", "")))) {
            listener.onStatus("Listening - silence/noise ignored");
            return;
        }

        if ("context_follow_up".equals(turnType)) {
            routedSource += "/follow-up";
            listener.onStatus("Understood as a conversational follow-up");
        } else if ("new_request".equals(turnType)) {
            routedSource += "/request";
        }

        ArrayList<String> answerContextBits = new ArrayList<>();
        int limit = Math.min(items.length(), Math.max(0, cfg.maxItems));

        for (int i = 0; i < limit; i++) {
            JSONObject obj = items.optJSONObject(i);
            if (obj == null) continue;

            String q = obj.optString("q", "").trim();
            String a = obj.optString("a", "").trim();
            if (q.isEmpty() || a.isEmpty()) continue;

            if (echoGuardActive) {
                SelfEchoResult qEcho =
                        filterSelfReplyEchoFromTranscript(q);
                if (qEcho.onlyEcho) {
                    listener.onStatus("Ignored own spoken reply");
                    continue;
                }
                if (qEcho.changed) q = qEcho.cleanedText;
                if (q.isEmpty() || isSelfReplyEcho(q)) {
                    listener.onStatus("Ignored own spoken reply");
                    continue;
                }
            }

            if (cfg.dedupeTtlMs > 0
                    && !"context_follow_up".equals(turnType)) {
                String key = normalizeKey(q);
                long now = System.currentTimeMillis();
                synchronized (contextLock) {
                    Long previous = answeredAt.get(key);
                    if (previous != null && now - previous < cfg.dedupeTtlMs) {
                        continue;
                    }
                    answeredAt.put(key, now);
                }
            }

            if (!isCurrentEpoch(epoch)) return;
            if (isGeneratedReplyLoop(q, a)) {
                listener.onStatus("Listening - blocked duplicate answer loop");
                continue;
            }

            rememberSessionAnswer(q, a);
            listener.onReply(routedSource, q, a);
            answerContextBits.add("Q: " + q + " A: " + a);
        }

        if (!answerContextBits.isEmpty()) {
            rememberContextLine("assistant: "
                    + join(answerContextBits, " | "));
        }
    }

    private boolean isGeneratedReplyLoop(String question, String answer) {
        long ttl = Math.max(0L, cfg.generatedReplyLoopGuardMs);
        if (ttl <= 0L) return false;

        String q = normalizeSelfReplyKey(question);
        String a = normalizeSelfReplyKey(answer);
        if (q.isEmpty() || a.isEmpty()) return false;
        /*
         * Long automatic answers are guarded by answer text itself, because an
         * acoustic feedback loop can make the model paraphrase q while returning
         * the same a. Tiny answers remain keyed with q to avoid over-suppressing
         * ordinary words such as "yes".
         */
        String key = a.length() >= 12
                ? "answer:" + a
                : "pair:" + q + "\n" + a;
        long now = System.currentTimeMillis();

        synchronized (contextLock) {
            Iterator<Map.Entry<String, Long>> it =
                    deliveredReplyAt.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Long> entry = it.next();
                Long at = entry.getValue();
                if (at == null || now - at > ttl) it.remove();
            }

            Long previous = deliveredReplyAt.get(key);
            if (previous != null && now - previous <= ttl) {
                return true;
            }
            deliveredReplyAt.put(key, now);

            if (deliveredReplyAt.size() > 128) {
                String oldestKey = null;
                long oldest = Long.MAX_VALUE;
                for (Map.Entry<String, Long> entry : deliveredReplyAt.entrySet()) {
                    long at = entry.getValue() == null ? Long.MIN_VALUE
                            : entry.getValue();
                    if (at < oldest) {
                        oldest = at;
                        oldestKey = entry.getKey();
                    }
                }
                if (oldestKey != null) deliveredReplyAt.remove(oldestKey);
            }
        }
        return false;
    }

    private String normalizeAnswerTurnType(String value) {
        String type = value == null ? "" : value.trim()
                .toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        if ("follow_up".equals(type) || "contextual_follow_up".equals(type)
                || "context_followup".equals(type)) {
            return "context_follow_up";
        }
        if ("context_follow_up".equals(type)) return type;
        if ("request".equals(type) || "independent_request".equals(type)) {
            return "new_request";
        }
        if ("new_request".equals(type) || "not_a_request".equals(type)) {
            return type;
        }
        return "unknown";
    }

    private void rememberSessionAnswer(String question, String answer) {
        if (answer == null || answer.trim().isEmpty()) return;

        NormalizedText normalized = normalizeForRepeat(answer);
        if (normalized.words.length == 0) return;
        long now = System.currentTimeMillis();

        synchronized (answerHistoryLock) {
            if (!answerHistory.isEmpty()) {
                SessionAnswer last = answerHistory.peekLast();
                if (last != null && last.normalized.equals(normalized.normalized)) {
                    return;
                }
            }

            answerHistory.addLast(new SessionAnswer(
                    nextAnswerId++,
                    question == null ? "" : question.trim(),
                    answer.trim(),
                    normalized,
                    now));

            /*
             * Keep one latest answer even when prefix replay is disabled or its
             * history limit is zero: "emm, emm" is an unconditional repeat-last
             * command. The larger history remains controlled by the prefix option.
             */
            int limit = cfg.repeatByAnswerPrefix && cfg.repeatHistoryLimit > 0
                    ? cfg.repeatHistoryLimit : 1;
            while (answerHistory.size() > Math.max(1, limit)) {
                answerHistory.removeFirst();
            }
        }
    }

    private void clearAnswerHistory() {
        synchronized (answerHistoryLock) {
            answerHistory.clear();
            nextAnswerId = 1;
        }
    }

    private void dispatchRepeatDecision(String sourceName, RepeatDecision decision) {
        if (decision == null || decision.ignoreShadow) return;
        String source = sourceName == null || sourceName.trim().isEmpty()
                ? "repeat" : sourceName + "/repeat";
        listener.onRepeatReply(source, decision.cueText, decision.answerText,
                decision.repeatCount, decision.interrupt);
        listener.onStatus(decision.interrupt
                ? "Repeating from cue" : "Repeating previous answer");
    }

    private RepeatDecision findEmmRepeatDecision(
            String transcript, boolean allowInsidePlaybackTranscript) {
        if (transcript == null || transcript.trim().isEmpty()) return null;

        NormalizedText cue = normalizeForRepeat(transcript);
        int pairStart = -1;
        if (cue.words.length == 2
                && isEmmToken(cue.words[0])
                && isEmmToken(cue.words[1])) {
            pairStart = 0;
        } else if (allowInsidePlaybackTranscript) {
            for (int i = 0; i + 1 < cue.words.length; i++) {
                if (isEmmToken(cue.words[i])
                        && isEmmToken(cue.words[i + 1])) {
                    pairStart = i;
                    break;
                }
            }
        }
        if (pairStart < 0) return null;

        RepeatMatch latest = findLatestAnswerForRepeat(true);
        if (latest == null || latest.answerText.isEmpty()) return null;
        return new RepeatDecision("emm, emm", latest.answerText,
                latest.repeatCount,
                allowInsidePlaybackTranscript || spokenPlaybackActive, false);
    }

    private boolean isEmmToken(String word) {
        if (word == null) return false;
        switch (word) {
            /*
             * Gemini/ASR commonly spells the same hesitation sound differently.
             * Keep the set deliberately narrow; "uh" and ordinary "hmm" remain
             * silence/filler and cannot trigger a replay.
             */
            case "em": case "emm": case "emmm":
            case "um": case "umm": case "ummm":
            case "mm": case "mmm":
                return true;
            default:
                return false;
        }
    }

    private RepeatMatch findLatestAnswerForRepeat(boolean consumeRepeat) {
        synchronized (answerHistoryLock) {
            SessionAnswer answer = answerHistory.peekLast();
            if (answer == null || answer.text.isEmpty()) return null;
            int count = answer.repeatCount;
            if (consumeRepeat) {
                answer.repeatCount++;
                answer.lastRepeatedAtMs = System.currentTimeMillis();
                count = answer.repeatCount;
            }
            return new RepeatMatch(answer.id, answer.text, count, false);
        }
    }

    private String normalizeAudioEvent(String value) {
        String type = value == null ? "" : value.trim()
                .toLowerCase(Locale.ROOT)
                .replace('-', '_').replace(' ', '_');
        if ("human_speech".equals(type) || "voice".equals(type)
                || "request".equals(type)) return "speech";
        if ("no_speech".equals(type) || "none".equals(type)
                || "quiet".equals(type)) return "silence";
        if ("background_noise".equals(type) || "handling_noise".equals(type)
                || "rustling".equals(type) || "bustle".equals(type)
                || "hustle_noise".equals(type)) return "noise";
        if ("own_echo".equals(type) || "speaker_echo".equals(type)
                || "loudspeaker_echo".equals(type)) return "echo";
        if ("unintelligible".equals(type) || "too_quiet".equals(type)) {
            return "unclear";
        }
        return type;
    }

    private boolean isNonSpeechAudioEvent(String event) {
        return "silence".equals(event)
                || "noise".equals(event)
                || "echo".equals(event)
                || "unclear".equals(event);
    }

    private boolean transcriptLooksLikeNoiseLabel(String transcript) {
        if (transcript == null || transcript.trim().isEmpty()) return false;
        String raw = transcript.trim().toLowerCase(Locale.ROOT);
        boolean bracketed = (raw.startsWith("[") && raw.endsWith("]"))
                || (raw.startsWith("(") && raw.endsWith(")"))
                || (raw.startsWith("<") && raw.endsWith(">"));
        String n = normalizeSelfReplyKey(raw);
        if (n.isEmpty()) return true;

        switch (n) {
            case "noise": case "background noise": case "ambient noise":
            case "handling noise": case "rustling": case "rustle":
            case "shuffling": case "bustle": case "hustle noise":
            case "wind noise": case "static": case "silence":
            case "no speech": case "unintelligible": case "inaudible":
            case "cough": case "breathing": case "breath":
                return true;
            default:
                return bracketed && (n.contains("noise")
                        || n.contains("rustl")
                        || n.contains("shuffl")
                        || n.contains("silence")
                        || n.contains("inaudible")
                        || n.contains("unintelligible"));
        }
    }

    private boolean isPlaybackRelated(CapturedUtterance capture) {
        if (capture == null || capture.playback == null) return false;
        if (capture.playbackActiveAtCapture || capture.playback.active) return true;
        long window = Math.max(0L, cfg.disabledFollowerSilenceWindowMs);
        if (window <= 0L) return false;
        long ended = Math.max(capture.playback.startedAtMs,
                capture.playback.endedAtMs);
        return ended > 0L
                && capture.capturedAtMs >= ended
                && capture.capturedAtMs - ended <= window;
    }

    private boolean isDisabledFollowerShadow(
            String transcript, CapturedUtterance capture) {
        if (cfg.rhythmFollowEnabled || !cfg.spokenAnswers
                || !isPlaybackRelated(capture)
                || transcript == null || transcript.trim().isEmpty()) {
            return false;
        }

        PlaybackSnapshot target = capture.playback;
        if (target == null || target.words.length == 0) return false;
        NormalizedText cue = normalizeForRepeat(transcript);
        if (cue.words.length == 0 || cue.compact.isEmpty()) return false;

        RhythmRun run = findBestRhythmRun(target.words, cue.words);
        if (run == null) return false;
        double coverage = (double) run.length
                / (double) Math.max(1, cue.words.length);
        boolean strongPhrase = run.length >= 2
                && run.chars >= Math.max(6, cfg.rhythmMatchMinChars)
                && coverage >= 0.72;
        boolean distinctiveSingleWord = cue.words.length == 1
                && run.length == 1
                && run.chars >= 8
                && !looksLikeConversationalRequest(transcript);

        if (!strongPhrase && !distinctiveSingleWord) return false;
        /*
         * Preserve a mixed, clearly directed request unless virtually the whole
         * turn is the prompted text.
         */
        return !looksLikeConversationalRequest(transcript)
                || coverage >= 0.90;
    }

    private RepeatDecision findExplicitRepeatDecision(
            String transcript, boolean playbackActiveAtCapture) {
        if (!cfg.repeatByAnswerPrefix || cfg.repeatHistoryLimit <= 0
                || transcript == null || transcript.trim().isEmpty()) return null;
        NormalizedText cue = normalizeForRepeat(transcript);
        NormalizedText doubled = duplicatedCueAnywhere(cue);
        if (doubled == null || !isUsableRepeatCue(doubled)) return null;

        if (!playbackActiveAtCapture
                && cue.words.length != doubled.words.length * 2) {
            return null;
        }

        RepeatMatch match = findRepeatMatch(doubled, true, true);
        if (match == null) return null;
        return new RepeatDecision(cleanCueText(transcript, doubled.normalized),
                match.answerText, match.repeatCount,
                playbackActiveAtCapture || spokenPlaybackActive, false);
    }

    private RhythmAttemptDecision evaluateRhythmAttempt(
            RhythmExpectation expected, String transcript) {
        if (expected == null || transcript == null || transcript.trim().isEmpty()) {
            return null;
        }

        NormalizedText heard = normalizeForRepeat(transcript);
        if (heard.words.length == 0 || heard.compact.isEmpty()) return null;

        RhythmMatchStats stats = rhythmMatchStats(
                expected.normalized.words, heard.words);
        int expectedWords = Math.max(1, expected.normalized.words.length);
        int heardWords = Math.max(1, heard.words.length);
        double requestedRatio = Math.max(0.10, Math.min(1.0, cfg.rhythmMatchRatio));
        int ratioWords = Math.max(1,
                (int) Math.ceil(expectedWords * requestedRatio - 0.000001));
        int requiredWords = Math.min(expectedWords,
                Math.max(Math.max(1, cfg.rhythmMatchMinWords), ratioWords));

        int requiredChars = Math.min(expected.normalized.compact.length(),
                Math.max(1, cfg.rhythmMatchMinChars));
        double coverage = (double) stats.words / (double) expectedWords;
        double precision = (double) stats.words / (double) heardWords;

        double compactCoverage = 0.0;
        if (expected.normalized.compact.contains(heard.compact)) {
            compactCoverage = Math.min(1.0,
                    (double) heard.compact.length()
                            / (double) Math.max(1, expected.normalized.compact.length()));
        } else if (heard.compact.contains(expected.normalized.compact)) {
            compactCoverage = 1.0;
        } else {
            int min = Math.min(expected.normalized.compact.length(), heard.compact.length());
            int max = Math.max(expected.normalized.compact.length(), heard.compact.length());
            if (min > 0 && ((double) min / (double) max) >= 0.55) {
                compactCoverage = Math.max(0.0,
                        normalizedSimilarity(
                                expected.normalized.compact, heard.compact));
            }
        }

        boolean wordMatch = stats.words >= requiredWords
                && stats.chars >= requiredChars
                && (precision >= 0.30 || stats.bestRun >= requiredWords);
        boolean compactPartial = heard.compact.length() >= requiredChars
                && compactCoverage >= requestedRatio
                && (heard.words.length <= expectedWords + 2
                    || expected.normalized.compact.equals(heard.compact));

        boolean accepted = wordMatch || compactPartial;
        double score = Math.max(coverage, compactCoverage) * 0.75
                + Math.min(1.0, precision) * 0.25;
        score = Math.max(0.0, Math.min(1.0, score));

        return new RhythmAttemptDecision(
                score, accepted, coverage, precision);
    }

    private RhythmMatchStats rhythmMatchStats(
            String[] expectedWords, String[] heardWords) {
        if (expectedWords == null || heardWords == null
                || expectedWords.length == 0 || heardWords.length == 0) {
            return new RhythmMatchStats(0, 0, 0);
        }

        int rows = expectedWords.length + 1;
        int cols = heardWords.length + 1;
        int[][] wordDp = new int[rows][cols];
        int[][] charDp = new int[rows][cols];
        int bestRun = 0;
        int[][] runDp = new int[rows][cols];

        for (int i = 1; i < rows; i++) {
            for (int j = 1; j < cols; j++) {
                int bestWords = wordDp[i - 1][j];
                int bestChars = charDp[i - 1][j];

                if (wordDp[i][j - 1] > bestWords
                        || (wordDp[i][j - 1] == bestWords
                            && charDp[i][j - 1] > bestChars)) {
                    bestWords = wordDp[i][j - 1];
                    bestChars = charDp[i][j - 1];
                }

                if (rhythmWordsEquivalent(
                        expectedWords[i - 1], heardWords[j - 1])) {
                    int candidateWords = wordDp[i - 1][j - 1] + 1;
                    int candidateChars = charDp[i - 1][j - 1]
                            + Math.min(expectedWords[i - 1].length(),
                                       heardWords[j - 1].length());
                    if (candidateWords > bestWords
                            || (candidateWords == bestWords
                                && candidateChars > bestChars)) {
                        bestWords = candidateWords;
                        bestChars = candidateChars;
                    }
                    runDp[i][j] = runDp[i - 1][j - 1] + 1;
                    bestRun = Math.max(bestRun, runDp[i][j]);
                }

                wordDp[i][j] = bestWords;
                charDp[i][j] = bestChars;
            }
        }

        return new RhythmMatchStats(
                wordDp[rows - 1][cols - 1],
                charDp[rows - 1][cols - 1],
                bestRun);
    }

    private PlaybackSnapshot capturePlaybackSnapshot() {
        synchronized (playbackStateLock) {
            SpokenPlayback playback = lastPronouncedPlayback;
            if (playback == null || playback.words.length == 0) return null;
            long now = System.currentTimeMillis();
            long recent = playback.active ? now
                    : Math.max(playback.startedAtMs, playback.endedAtMs);
            if (!playback.active && cfg.rhythmMemoryMs > 0
                    && now - recent > cfg.rhythmMemoryMs) return null;
            return new PlaybackSnapshot(playback.id, playback.text,
                    playback.normalized, playback.compact, playback.words,
                    playback.wordStarts, playback.compactStarts,
                    playback.startedAtMs, playback.endedAtMs,
                    playback.active && spokenPlaybackActive,
                    effectivePlaybackWordLocked(playback, now), playback.speechRate);
        }
    }

    private int effectivePlaybackWordLocked(SpokenPlayback playback, long now) {
        if (playback == null || playback.words.length == 0) return 0;
        if (!playback.active) return playback.words.length;
        double elapsed = Math.max(0.0,
                (now - playback.startedAtMs - 150L) / 1000.0);
        int estimated = (int) Math.floor(elapsed
                * Math.max(0.5, cfg.rhythmReferenceWordsPerSecond)
                * sanitizeSpeechRate(playback.speechRate));
        return Math.max(0, Math.min(playback.words.length,
                Math.max(playback.reportedWord, estimated)));
    }

    private int wordIndexAtOrBeforeChar(int[] starts, int charIndex) {
        if (starts == null || starts.length == 0) return 0;
        int result = 0;
        for (int i = 0; i < starts.length; i++) {
            if (starts[i] > charIndex) break;
            result = i;
        }
        return result;
    }

    private RhythmDecision findRhythmDecision(
            String transcript, CapturedUtterance capture) {
        if (!cfg.rhythmFollowEnabled || !cfg.spokenAnswers
                || transcript == null || transcript.trim().isEmpty()) return null;
        PlaybackSnapshot target = capture == null ? null : capture.playback;
        if (target == null) target = capturePlaybackSnapshot();
        if (target == null || target.words.length == 0) return null;

        long now = capture == null ? System.currentTimeMillis() : capture.capturedAtMs;
        long recent = target.active ? now
                : Math.max(target.startedAtMs, target.endedAtMs);
        if (!target.active && cfg.rhythmMemoryMs > 0
                && now - recent > cfg.rhythmMemoryMs) return null;

        NormalizedText cue = normalizeForRepeat(transcript);
        RhythmRun run = findBestRhythmRun(target.words, cue.words);
        if (run == null || !isUsableRhythmRun(cue, run)) return null;

        int startChar = run.answerStart < target.wordStarts.length
                ? target.wordStarts[run.answerStart] : 0;
        if (startChar < 0 || startChar >= target.text.length()) startChar = 0;
        String suffix = target.text.substring(startChar).trim();
        if (suffix.isEmpty()) suffix = target.text;

        boolean activeAtCapture = capture != null && capture.playbackActiveAtCapture;
        int matchedEnd = run.answerStart + run.length;
        if (activeAtCapture
                && matchedEnd > target.currentWord - Math.max(1, cfg.rhythmRewindMinWords)) {
            return new RhythmDecision(cleanCueText(transcript, cue.normalized),
                    "", sanitizeSpeechRate(target.speechRate), true);
        }

        return new RhythmDecision(cleanCueText(transcript, cue.normalized), suffix,
                estimateRhythmSpeechRate(run, capture, target), false);
    }

    private RhythmRun findBestRhythmRun(String[] answerWords, String[] cueWords) {
        if (answerWords == null || cueWords == null) return null;
        RhythmRun best = null;
        for (int ai = 0; ai < answerWords.length; ai++) {
            for (int ci = 0; ci < cueWords.length; ci++) {
                int len = 0, chars = 0;
                while (ai + len < answerWords.length
                        && ci + len < cueWords.length
                        && rhythmWordsEquivalent(answerWords[ai + len],
                                cueWords[ci + len])) {
                    chars += cueWords[ci + len].length();
                    len++;
                }
                if (len > 0 && (best == null || len > best.length
                        || (len == best.length && chars > best.chars))) {
                    best = new RhythmRun(ai, ci, len, chars);
                }
            }
        }
        return best;
    }

    private boolean rhythmWordsEquivalent(String left, String right) {
        if (left == null || right == null) return false;
        if (left.equals(right)) return true;
        int max = Math.max(left.length(), right.length());
        int min = Math.min(left.length(), right.length());
        return min >= 5 && max - min <= 1
                && levenshteinDistance(left, right) <= 1;
    }

    private boolean isUsableRhythmRun(NormalizedText cue, RhythmRun run) {
        if (cue == null || run == null || cue.words.length == 0) return false;
        if (run.length < Math.max(1, cfg.rhythmMinWords)
                || run.chars < Math.max(1, cfg.rhythmMinChars)) return false;
        if (run.length == 1 && (run.cueStart < 0
                || run.cueStart >= cue.words.length
                || isAmbiguousSingleRhythmWord(cue.words[run.cueStart]))) return false;
        double coverage = (double) run.length / cue.words.length;
        int unmatched = cue.words.length - run.length;
        if (coverage < 0.70 && !(run.length >= 5 && unmatched <= 2)) return false;
        return cfg.rhythmMaxCueWords <= 0
                || cue.words.length <= cfg.rhythmMaxCueWords || coverage >= 0.90;
    }

    private boolean isAmbiguousSingleRhythmWord(String word) {
        if (word == null || word.length() < Math.max(1, cfg.rhythmMinChars)) return true;
        switch (word) {
            case "about": case "after": case "again": case "answer":
            case "because": case "before": case "could": case "desde":
            case "donde": case "entonces": case "hello": case "later":
            case "maybe": case "please": case "porque": case "puede":
            case "puedes": case "question": case "should": case "thanks":
            case "their": case "there": case "these": case "thing":
            case "those": case "through": case "where": case "which":
            case "would": return true;
            default: return false;
        }
    }

    private float estimateRhythmSpeechRate(
            RhythmRun run, CapturedUtterance capture, PlaybackSnapshot target) {
        float base = target == null ? sanitizeSpeechRate(cfg.spokenAnswerSpeed)
                : sanitizeSpeechRate(target.speechRate);
        if (capture == null || run == null || run.length < 2) return clampRhythmRate(base);
        double duration = Math.max(250.0, capture.durationMs);
        if (!capture.playbackActiveAtCapture) {
            duration -= Math.min(Math.max(0.0, cfg.endMs * 0.70), duration * 0.45);
        }
        duration = Math.max(250.0, duration);
        double measured = (run.length / (duration / 1000.0))
                / Math.max(0.5, cfg.rhythmReferenceWordsPerSecond);
        return clampRhythmRate((float) (measured * 0.72 + base * 0.28));
    }

    private float clampRhythmRate(float rate) {
        float min = (float) Math.max(0.10, Math.min(3.0, cfg.rhythmMinSpeechRate));
        float max = (float) Math.max(min, Math.min(3.0, cfg.rhythmMaxSpeechRate));
        if (Float.isNaN(rate) || Float.isInfinite(rate) || rate <= 0.0f) {
            rate = sanitizeSpeechRate(cfg.spokenAnswerSpeed);
        }
        return Math.max(min, Math.min(max, rate));
    }

    private float sanitizeSpeechRate(float rate) {
        if (Float.isNaN(rate) || Float.isInfinite(rate) || rate <= 0.0f) return 1.0f;
        return Math.max(0.10f, Math.min(3.0f, rate));
    }

    private boolean mayBeDuplicatedRepeatCue(String transcript) {
        if (!cfg.repeatByAnswerPrefix || transcript == null || transcript.trim().isEmpty()) {
            return false;
        }

        NormalizedText cue = normalizeForRepeat(transcript);

        /*
         * While TTS is speaking, the recognizer may return some of the phone's own
         * words before the user's command. Accept a doubled cue anywhere in the
         * transcript, not just at the beginning, so "own TTS ... cue cue" can still
         * interrupt promptly.
         */
        return duplicatedCueAnywhere(cue) != null;
    }

    private boolean handleRepeatCue(String sourceName, String transcript, boolean playbackActiveAtCapture) {
        RepeatDecision decision = findRepeatDecision(transcript, playbackActiveAtCapture);

        if (decision == null) {
            return false;
        }

        if (decision.ignoreShadow) {
            listener.onStatus("Listening - ignored shadowed repeat cue");
            return true;
        }

        dispatchRepeatDecision(sourceName, decision);
        return true;
    }

    private RepeatDecision findRepeatDecision(
            String transcript, boolean playbackActiveAtCapture) {
        return findExplicitRepeatDecision(
                transcript, playbackActiveAtCapture);
    }

    private String cleanCueText(String transcript, String fallback) {
        String cue = transcript == null ? "" : transcript.trim();

        if (!cue.isEmpty()) {
            return cue;
        }

        return fallback == null ? "" : fallback.trim();
    }

    private boolean isUsableRepeatCue(NormalizedText cue) {
        if (cue == null || cue.words.length == 0) return false;

        int minWords = Math.max(1, cfg.repeatPrefixMinWords);
        int minChars = Math.max(1, cfg.repeatPrefixMinChars);
        int maxWords = cfg.repeatPrefixMaxWords;

        if (cue.words.length < minWords) return false;
        if (cue.compact.length() < minChars) return false;
        if (maxWords > 0 && cue.words.length > maxWords) return false;

        return true;
    }

    private NormalizedText duplicatedCueAnywhere(NormalizedText cue) {
        if (cue == null || cue.words.length < 2) return null;

        int minWords = Math.max(1, cfg.repeatPrefixMinWords);
        int minChars = Math.max(1, cfg.repeatPrefixMinChars);
        int lastStart = cue.words.length - (minWords * 2);

        for (int start = 0; start <= lastStart; start++) {
            int maxLen = (cue.words.length - start) / 2;

            if (cfg.repeatPrefixMaxWords > 0) {
                maxLen = Math.min(maxLen, cfg.repeatPrefixMaxWords);
            }

            for (int len = maxLen; len >= minWords; len--) {
                if (!wordSequenceMatches(cue.words, start, cue.words, start + len, len)) {
                    continue;
                }

                NormalizedText repeated = sliceNormalizedText(cue, start, len);

                if (repeated.compact.length() >= minChars) {
                    return repeated;
                }
            }
        }

        return null;
    }

    private NormalizedText duplicatedLeadingCue(NormalizedText cue) {
        if (cue == null || cue.words.length < 2) return null;

        int minWords = Math.max(1, cfg.repeatPrefixMinWords);
        int maxLen = cue.words.length / 2;

        if (cfg.repeatPrefixMaxWords > 0) {
            maxLen = Math.min(maxLen, cfg.repeatPrefixMaxWords);
        }

        for (int len = maxLen; len >= minWords; len--) {
            if (!wordSequenceMatches(cue.words, 0, cue.words, len, len)) {
                continue;
            }

            NormalizedText firstHalf = sliceNormalizedText(cue, 0, len);

            if (firstHalf.compact.length() >= Math.max(1, cfg.repeatPrefixMinChars)) {
                return firstHalf;
            }
        }

        return null;
    }

    private RepeatMatch findRepeatMatch(NormalizedText cue, boolean allowInside, boolean consumeRepeat) {
        if (cue == null || cue.words.length == 0 || cue.compact.isEmpty()) {
            return null;
        }

        synchronized (answerHistoryLock) {
            Iterator<SessionAnswer> it = answerHistory.descendingIterator();

            while (it.hasNext()) {
                SessionAnswer answer = it.next();
                int startWord = findCueStartWord(answer, cue, allowInside);

                if (startWord < 0) {
                    continue;
                }

                int repeatCount = answer.repeatCount;

                if (consumeRepeat) {
                    answer.repeatCount++;
                    answer.lastRepeatedAtMs = System.currentTimeMillis();
                    repeatCount = answer.repeatCount;
                }

                int startChar = 0;

                if (startWord >= 0 && startWord < answer.wordStarts.length) {
                    startChar = answer.wordStarts[startWord];
                }

                if (startChar < 0 || startChar >= answer.text.length()) {
                    startChar = 0;
                }

                String answerText = answer.text.substring(startChar).trim();

                if (answerText.isEmpty()) {
                    answerText = answer.text;
                }

                return new RepeatMatch(answer.id, answerText, repeatCount, startWord > 0);
            }
        }

        return null;
    }

    private int findCueStartWord(SessionAnswer answer, NormalizedText cue, boolean allowInside) {
        if (answer == null || cue == null || cue.words.length == 0 || cue.compact.isEmpty()) {
            return -1;
        }

        if (!allowInside) {
            if (wordSequenceMatches(answer.words, 0, cue.words, 0, cue.words.length)) {
                return 0;
            }

            /*
             * Compact matching covers harmless transcription differences such as
             * "sun's" -> "suns" while still requiring the beginning of an answer.
             */
            if (answer.compact.startsWith(cue.compact)) {
                return 0;
            }

            return -1;
        }

        int maxStart = answer.words.length - cue.words.length;

        for (int i = 0; i <= maxStart; i++) {
            if (wordSequenceMatches(answer.words, i, cue.words, 0, cue.words.length)) {
                return i;
            }
        }

        int idx = -1;

        while ((idx = answer.compact.indexOf(cue.compact, idx + 1)) >= 0) {
            int word = wordIndexForCompactStart(answer, idx);

            if (word >= 0) {
                return word;
            }
        }

        return -1;
    }

    private boolean wordSequenceMatches(String[] left, int leftStart, String[] right, int rightStart, int len) {
        if (left == null || right == null || len < 0) return false;
        if (leftStart < 0 || rightStart < 0) return false;
        if (leftStart + len > left.length || rightStart + len > right.length) return false;

        for (int i = 0; i < len; i++) {
            if (!left[leftStart + i].equals(right[rightStart + i])) {
                return false;
            }
        }

        return true;
    }

    private int wordIndexForCompactStart(SessionAnswer answer, int compactStart) {
        if (answer == null || answer.compactStarts == null) return -1;

        for (int i = 0; i < answer.compactStarts.length; i++) {
            if (answer.compactStarts[i] == compactStart) {
                return i;
            }
        }

        return -1;
    }

    private NormalizedText normalizeForRepeat(String text) {
        if (text == null || text.trim().isEmpty()) {
            return emptyNormalizedText();
        }

        ArrayList<String> words = new ArrayList<>();
        ArrayList<Integer> starts = new ArrayList<>();
        StringBuilder token = new StringBuilder();
        int tokenStart = -1;

        for (int offset = 0; offset < text.length(); ) {
            int cp = text.codePointAt(offset);
            String raw = new String(Character.toChars(cp));
            String normalized = Normalizer.normalize(raw.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                    .replaceAll("\\p{M}+", "");

            StringBuilder alnum = new StringBuilder();

            for (int nOffset = 0; nOffset < normalized.length(); ) {
                int nCp = normalized.codePointAt(nOffset);

                if (Character.isLetterOrDigit(nCp)) {
                    alnum.appendCodePoint(Character.toLowerCase(nCp));
                }

                nOffset += Character.charCount(nCp);
            }

            if (alnum.length() > 0) {
                if (token.length() == 0) {
                    tokenStart = offset;
                }

                token.append(alnum);
            } else if (token.length() > 0) {
                words.add(token.toString());
                starts.add(tokenStart);
                token.setLength(0);
                tokenStart = -1;
            }

            offset += Character.charCount(cp);
        }

        if (token.length() > 0) {
            words.add(token.toString());
            starts.add(tokenStart);
        }

        return makeNormalizedText(words, starts);
    }

    private NormalizedText sliceNormalizedText(NormalizedText source, int start, int len) {
        if (source == null || start < 0 || len <= 0 || start >= source.words.length) {
            return emptyNormalizedText();
        }

        int end = Math.min(source.words.length, start + len);
        ArrayList<String> words = new ArrayList<>();
        ArrayList<Integer> starts = new ArrayList<>();

        for (int i = start; i < end; i++) {
            words.add(source.words[i]);
            starts.add(i < source.wordStarts.length ? source.wordStarts[i] : 0);
        }

        return makeNormalizedText(words, starts);
    }

    private NormalizedText makeNormalizedText(ArrayList<String> wordsList, ArrayList<Integer> startsList) {
        if (wordsList == null || wordsList.isEmpty()) {
            return emptyNormalizedText();
        }

        String[] words = new String[wordsList.size()];
        int[] wordStarts = new int[wordsList.size()];
        int[] compactStarts = new int[wordsList.size()];
        StringBuilder normalized = new StringBuilder();
        StringBuilder compact = new StringBuilder();

        for (int i = 0; i < wordsList.size(); i++) {
            String word = wordsList.get(i) == null ? "" : wordsList.get(i).trim();

            words[i] = word;
            wordStarts[i] = (startsList != null && i < startsList.size() && startsList.get(i) != null)
                    ? startsList.get(i)
                    : 0;
            compactStarts[i] = compact.length();

            if (normalized.length() > 0) normalized.append(' ');
            normalized.append(word);
            compact.append(word);
        }

        return new NormalizedText(
                normalized.toString().trim(),
                compact.toString(),
                words,
                wordStarts,
                compactStarts);
    }

    private NormalizedText emptyNormalizedText() {
        return new NormalizedText("", "", new String[0], new int[0], new int[0]);
    }

    private void rememberTranscript(String sourceName, String transcript) {
        if (transcript == null || transcript.trim().isEmpty()) return;
        rememberContextLine(sourceName + ": " + transcript.trim());
    }

    private void rememberContextLine(String line) {
        if (cfg.contextUtterances <= 0 || cfg.contextChars <= 0) {
            return;
        }

        synchronized (contextLock) {
            if (!context.isEmpty() && context.peekLast().equals(line)) return;

            while (context.size() >= cfg.contextUtterances && !context.isEmpty()) {
                context.removeFirst();
            }

            context.addLast(line);
        }
    }

    private String contextToTextLocked() {
        if (cfg.contextChars <= 0 || cfg.contextUtterances <= 0) {
            return "";
        }

        StringBuilder sb = new StringBuilder();

        for (String entry : context) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(entry);
        }

        if (sb.length() > cfg.contextChars) {
            return sb.substring(sb.length() - cfg.contextChars);
        }

        return sb.toString();
    }

    private boolean noteMarksOwnEcho(String note) {
        String value = note == null ? "" : note.trim()
                .toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        return value.contains("own_echo")
                || value.contains("echo_only")
                || value.contains("speaker_echo")
                || value.contains("loudspeaker_echo");
    }

    private String appendNote(String note, String extra) {
        String n = note == null ? "" : note.trim();

        if (n.isEmpty()) {
            return extra;
        }

        return n + "; " + extra;
    }

    private void refreshSelfReplyIgnoreText() {
        if (!cfg.selfReplyEchoFilter) {
            cfg.selfReplyIgnoreText = "";
            return;
        }

        synchronized (selfReplyLock) {
            pruneSelfRepliesLocked(System.currentTimeMillis());
            updateSelfReplyIgnoreTextLocked();
        }
    }

    private SelfEchoResult filterSelfReplyEchoFromTranscript(String text) {
        String original = text == null ? "" : text.trim();

        if (!cfg.selfReplyEchoFilter || original.isEmpty()) {
            return new SelfEchoResult(original, false, false);
        }

        String cleaned = normalizeSelfReplyKey(original);

        if (cleaned.isEmpty()) {
            return new SelfEchoResult(original, false, false);
        }

        boolean changed = false;

        synchronized (selfReplyLock) {
            pruneSelfRepliesLocked(System.currentTimeMillis());
            updateSelfReplyIgnoreTextLocked();

            for (SelfReply reply : selfReplies) {
                String own = reply.normalized;

                if (own.length() < 12) continue;

                String before = cleaned;
                String stripped = stripSelfReplyFromNormalizedCandidate(cleaned, own);

                if (!stripped.equals(before)) {
                    cleaned = stripped;
                    changed = true;

                    if (cleaned.isEmpty()) {
                        return new SelfEchoResult("", true, true);
                    }

                    continue;
                }

                if (looksLikeEntireSelfReply(cleaned, own)) {
                    return new SelfEchoResult("", true, true);
                }
            }
        }

        if (!changed) {
            return new SelfEchoResult(original, false, false);
        }

        cleaned = cleaned.replaceAll("\\s+", " ").trim();

        if (cleaned.isEmpty()) {
            return new SelfEchoResult("", true, true);
        }

        return new SelfEchoResult(cleaned, true, false);
    }

    private boolean looksLikeEntireSelfReply(String candidate, String own) {
        if (candidate == null || own == null) return false;
        if (candidate.length() < 12 || own.length() < 12) return false;

        if (candidate.equals(own)) {
            return true;
        }

        int min = Math.min(candidate.length(), own.length());
        int max = Math.max(candidate.length(), own.length());

        if (max == 0) return false;

        double lengthRatio = (double) min / (double) max;

        if (lengthRatio >= 0.80
                && normalizedSimilarity(candidate, own) >= cfg.selfReplyEchoSimilarity) {
            return true;
        }

        /*
         * The recognizer may return only a large fragment of the app's spoken
         * answer. If the whole transcript is just a substantial substring of the
         * recent TTS reply, it is still self-echo, not a new request.
         */
        return own.contains(candidate) && ((double) candidate.length() / (double) own.length()) >= 0.65;
    }

    private String stripSelfReplyFromNormalizedCandidate(String candidate, String own) {
        if (candidate == null || candidate.isEmpty() || own == null || own.isEmpty()) {
            return candidate == null ? "" : candidate;
        }

        String out = candidate;

        while (out.contains(own)) {
            int idx = out.indexOf(own);
            String left = out.substring(0, idx).trim();
            String right = out.substring(idx + own.length()).trim();
            out = (left + " " + right).replaceAll("\\s+", " ").trim();
        }

        if (out.isEmpty()) {
            return "";
        }

        if (!out.equals(candidate)) {
            return out;
        }

        return stripEchoByNormalizedWords(candidate, own);
    }

    private String stripEchoByNormalizedWords(String candidate, String own) {
        String[] c = candidate.split("\\s+");
        String[] o = own.split("\\s+");

        if (c.length == 0 || o.length == 0) {
            return candidate;
        }

        int bestI = -1;
        int bestLen = 0;
        int bestChars = 0;

        for (int i = 0; i < c.length; i++) {
            for (int j = 0; j < o.length; j++) {
                int len = 0;

                while (i + len < c.length
                        && j + len < o.length
                        && c[i + len].equals(o[j + len])) {
                    len++;
                }

                if (len > 0) {
                    int chars = wordRunChars(c, i, len);

                    if (chars > bestChars || (chars == bestChars && len > bestLen)) {
                        bestI = i;
                        bestLen = len;
                        bestChars = chars;
                    }
                }
            }
        }

        int minWords = o.length <= 3 ? o.length : 4;

        if (bestI < 0 || bestLen < minWords || bestChars < 12) {
            return candidate;
        }

        double ownCoverage = (double) bestLen / (double) o.length;

        if (ownCoverage < 0.50 && bestLen < 6 && bestChars < 36) {
            return candidate;
        }

        StringBuilder sb = new StringBuilder();

        for (int i = 0; i < c.length; i++) {
            if (i >= bestI && i < bestI + bestLen) {
                continue;
            }

            if (sb.length() > 0) sb.append(' ');
            sb.append(c[i]);
        }

        return sb.toString().trim();
    }

    private int wordRunChars(String[] words, int start, int len) {
        int chars = 0;

        for (int i = 0; i < len; i++) {
            chars += words[start + i].length();
        }

        return chars;
    }

    private boolean isSelfReplyEcho(String text) {
        if (!cfg.selfReplyEchoFilter) return false;
        if (text == null || text.trim().isEmpty()) return false;

        String candidate = normalizeSelfReplyKey(text);

        /*
         * Very short replies like "yes" or "ok" are too ambiguous in a live room;
         * suppressing them would be more likely to hide real user speech.
         */
        if (candidate.length() < 12) return false;

        synchronized (selfReplyLock) {
            pruneSelfRepliesLocked(System.currentTimeMillis());
            updateSelfReplyIgnoreTextLocked();

            for (SelfReply reply : selfReplies) {
                String own = reply.normalized;

                if (own.length() < 12) continue;

                if (candidate.equals(own)) {
                    return true;
                }

                int min = Math.min(candidate.length(), own.length());
                int max = Math.max(candidate.length(), own.length());

                if (max == 0) continue;

                double lengthRatio = (double) min / (double) max;

                if (lengthRatio >= 0.80
                        && normalizedSimilarity(candidate, own) >= cfg.selfReplyEchoSimilarity) {
                    return true;
                }
            }
        }

        return false;
    }

    private void pruneSelfRepliesLocked(long now) {
        if (cfg.selfReplyEchoWindowMs <= 0) {
            selfReplies.clear();
            cfg.selfReplyIgnoreText = "";
            return;
        }

        while (!selfReplies.isEmpty()
                && now - selfReplies.peekFirst().createdAtMs > cfg.selfReplyEchoWindowMs) {
            selfReplies.removeFirst();
        }

        while (selfReplies.size() > 5) {
            selfReplies.removeFirst();
        }
    }

    private void updateSelfReplyIgnoreTextLocked() {
        if (selfReplies.isEmpty()) {
            cfg.selfReplyIgnoreText = "";
            return;
        }

        StringBuilder sb = new StringBuilder();

        for (SelfReply reply : selfReplies) {
            String text = reply.text;

            if (text.length() > 240) {
                text = text.substring(0, 240) + "...";
            }

            if (sb.length() > 0) sb.append('\n');
            sb.append("- ").append(text);
        }

        cfg.selfReplyIgnoreText = sb.toString();
    }

    private String normalizeSelfReplyKey(String s) {
        if (s == null) return "";

        String out = Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        out = out.replaceAll("\\p{M}+", "");
        out = out.replaceAll("[^\\p{L}\\p{N}]+", " ");
        out = out.replaceAll("\\s+", " ").trim();

        return out;
    }

    private double normalizedSimilarity(String a, String b) {
        if (a.equals(b)) return 1.0;

        int max = Math.max(a.length(), b.length());

        if (max == 0) return 1.0;

        return 1.0 - ((double) levenshteinDistance(a, b) / (double) max);
    }

    private int levenshteinDistance(String a, String b) {
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];

        for (int j = 0; j <= b.length(); j++) {
            previous[j] = j;
        }

        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;

            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(
                        Math.min(current[j - 1] + 1, previous[j] + 1),
                        previous[j - 1] + cost);
            }

            int[] tmp = previous;
            previous = current;
            current = tmp;
        }

        return previous[b.length()];
    }

    private String normalizeKey(String s) {
        return s.toLowerCase(Locale.US).replaceAll("[\\s\\W]+", " ").trim();
    }

    private String join(ArrayList<String> values, String sep) {
        StringBuilder sb = new StringBuilder();

        for (String value : values) {
            if (sb.length() > 0) sb.append(sep);
            sb.append(value);
        }

        return sb.toString();
    }

    private double meanAbsEnergy(short[] samples) {
        if (samples == null || samples.length == 0) return 0.0;

        long sum = 0L;
        for (short sample : samples) {
            sum += Math.abs((int) sample);
        }

        return (double) sum / (double) samples.length;
    }

    private class Segmenter {
        private final int normalStartWindowFrames = framesForMs(cfg.startMs);
        private final int followerStartWindowFrames = framesForMs(
                Math.max(cfg.frameMs, cfg.rhythmAttemptStartMs));
        private final int normalEndWindowFrames = framesForMs(cfg.endMs);
        private final int followerEndWindowFrames = framesForMs(
                Math.max(cfg.frameMs, cfg.rhythmAttemptEndMs));
        private final int normalMinSamples =
                cfg.sampleRate * Math.max(0, cfg.minUttMs) / 1000;
        private final int followerMinSamples =
                cfg.sampleRate * Math.max(0, cfg.rhythmAttemptMinMs) / 1000;
        private final int normalMaxFrames = Math.max(1,
                (int) Math.round(cfg.maxUttSeconds * 1000.0
                        / Math.max(1, cfg.frameMs)));
        private final int followerMaxFrames = framesForMs(
                Math.max(cfg.rhythmAttemptMinMs, cfg.rhythmAttemptMaxMs));
        private final int bargeInFrames = framesForMs(
                Math.max(250, cfg.repeatBargeInSliceMs));

        private final ArrayDeque<VadFrame> pre = new ArrayDeque<>();
        private final ArrayDeque<Boolean> tail = new ArrayDeque<>();
        private final ArrayList<short[]> utteranceFrames = new ArrayList<>();

        private boolean inSpeech = false;
        private boolean utterancePlaybackActive = false;
        private boolean utteranceRhythmReserved = false;
        private RhythmExpectation utteranceRhythmExpectation;
        private long observedSegmentationEpoch = segmentationEpoch.get();
        private double noiseFloor =
                Math.max(1.0, Math.min(60.0, cfg.energyThreshold * 0.25));
        private double lastSpeechThreshold = cfg.energyThreshold;

        void accept(short[] frame) {
            refreshSegmentationEpoch();

            double energy = meanAbsEnergy(frame);
            boolean speech = isSpeechFrame(energy);

            if (!inSpeech) {
                int startFrames = rhythmFollowerAwaiting
                        ? followerStartWindowFrames : normalStartWindowFrames;
                pushPre(new VadFrame(frame, speech), startFrames);

                if (pre.size() == startFrames
                        && speechRatioPre() >= cfg.startRatio) {
                    inSpeech = true;
                    utterancePlaybackActive = spokenPlaybackActive;
                    utteranceRhythmReserved = rhythmFollowerEngaged;
                    utteranceRhythmExpectation = utteranceRhythmReserved
                            ? captureRhythmExpectation() : null;
                    utteranceFrames.clear();

                    for (VadFrame vf : pre) {
                        utteranceFrames.add(vf.frame);
                    }

                    pre.clear();
                    tail.clear();
                    listener.onStatus(utteranceRhythmExpectation != null
                            ? "Rhythm follower - heard your attempt"
                            : "Speech detected");
                }
            } else {
                utteranceFrames.add(frame);
                int endFrames = utteranceRhythmExpectation != null
                        ? followerEndWindowFrames : normalEndWindowFrames;
                pushTail(speech, endFrames);
                utterancePlaybackActive =
                        utterancePlaybackActive || spokenPlaybackActive;

                int maxFrames = utteranceRhythmExpectation != null
                        ? followerMaxFrames : normalMaxFrames;
                boolean forceBargeInEnd = !utteranceRhythmReserved
                        && (cfg.repeatByAnswerPrefix || cfg.rhythmFollowEnabled)
                        && spokenPlaybackActive
                        && utteranceFrames.size() >= bargeInFrames;
                boolean forceEnd = utteranceFrames.size() >= maxFrames
                        || forceBargeInEnd;

                if (forceEnd || tail.size() == endFrames) {
                    double ratio = tail.isEmpty() ? 0.0 : speechRatioTail();

                    if (forceEnd || ratio <= cfg.endRatio) {
                        finishUtterance();
                    }
                }
            }
        }

        private int framesForMs(int milliseconds) {
            return Math.max(1, (int) Math.round(
                    Math.max(1, milliseconds)
                            / (double) Math.max(1, cfg.frameMs)));
        }

        private void refreshSegmentationEpoch() {
            long current = segmentationEpoch.get();
            if (current == observedSegmentationEpoch) return;
            observedSegmentationEpoch = current;
            resetCurrentSegment();
        }

        private void resetCurrentSegment() {
            inSpeech = false;
            utterancePlaybackActive = false;
            utteranceRhythmReserved = false;
            utteranceRhythmExpectation = null;
            utteranceFrames.clear();
            tail.clear();
            pre.clear();
        }

        private boolean isSpeechFrame(double energy) {
            if (!cfg.adaptiveVad) {
                lastSpeechThreshold = cfg.energyThreshold;
                return energy >= cfg.energyThreshold;
            }

            /*
             * Estimate background level only outside a speech segment. Do not let
             * sudden speech spikes become the noise floor, otherwise the threshold
             * chases the speaker and speech is missed.
             */
            if (!inSpeech) {
                if (noiseFloor <= 0.0) {
                    noiseFloor = Math.max(1.0, energy);
                } else if (energy < noiseFloor * 4.0 + 80.0) {
                    noiseFloor = (noiseFloor * 0.95) + (energy * 0.05);
                } else {
                    noiseFloor = (noiseFloor * 0.995)
                            + (Math.min(energy, noiseFloor) * 0.005);
                }
            }

            double adaptive = (noiseFloor * cfg.adaptiveNoiseMultiplier)
                    + cfg.adaptiveNoiseMargin;
            double threshold = Math.max(
                    cfg.adaptiveMinEnergyThreshold,
                    Math.min(cfg.energyThreshold, adaptive));

            lastSpeechThreshold = threshold;
            return energy >= threshold;
        }

        private void finishUtterance() {
            short[] audio = concatFrames(utteranceFrames);
            boolean playbackDuring = utterancePlaybackActive;
            boolean rhythmReserved = utteranceRhythmReserved;
            RhythmExpectation expected = utteranceRhythmExpectation;
            int minimumSamples = expected != null
                    ? followerMinSamples : normalMinSamples;
            double energy = meanAbsEnergy(audio);
            double accepted = acceptedUtteranceEnergyThreshold();

            resetCurrentSegment();

            if (audio.length >= minimumSamples && energy >= accepted) {
                submitUtterance(audio, playbackDuring, rhythmReserved, expected);
            } else {
                updateIdleStatus();
            }
        }

        private double acceptedUtteranceEnergyThreshold() {
            if (!cfg.adaptiveVad) {
                return Math.max(0.0, cfg.utteranceEnergyThreshold);
            }
            double adaptive = Math.max(4.0, (noiseFloor * 1.15) + 3.0);
            return Math.max(0.0,
                    Math.min(cfg.utteranceEnergyThreshold, adaptive));
        }

        private void pushPre(VadFrame frame, int limit) {
            int safeLimit = Math.max(1, limit);
            while (pre.size() >= safeLimit) {
                pre.removeFirst();
            }
            pre.addLast(frame);
        }

        private void pushTail(boolean speech, int limit) {
            int safeLimit = Math.max(1, limit);
            while (tail.size() >= safeLimit) {
                tail.removeFirst();
            }
            tail.addLast(speech);
        }

        private double speechRatioPre() {
            int speech = 0;
            for (VadFrame vf : pre) {
                if (vf.speech) speech++;
            }
            return pre.isEmpty() ? 0.0
                    : (double) speech / (double) pre.size();
        }

        private double speechRatioTail() {
            int speech = 0;
            for (Boolean b : tail) {
                if (Boolean.TRUE.equals(b)) speech++;
            }
            return tail.isEmpty() ? 0.0
                    : (double) speech / (double) tail.size();
        }

        private short[] concatFrames(ArrayList<short[]> frames) {
            int total = 0;
            for (short[] frame : frames) total += frame.length;

            short[] out = new short[total];
            int offset = 0;

            for (short[] frame : frames) {
                System.arraycopy(frame, 0, out, offset, frame.length);
                offset += frame.length;
            }

            return out;
        }
    }

    private static class NormalizedText {
        final String normalized;
        final String compact;
        final String[] words;
        final int[] wordStarts;
        final int[] compactStarts;

        NormalizedText(String normalized, String compact, String[] words, int[] wordStarts, int[] compactStarts) {
            this.normalized = normalized == null ? "" : normalized;
            this.compact = compact == null ? "" : compact;
            this.words = words == null ? new String[0] : words;
            this.wordStarts = wordStarts == null ? new int[0] : wordStarts;
            this.compactStarts = compactStarts == null ? new int[0] : compactStarts;
        }
    }

    private static class SessionAnswer {
        final int id;
        final String question;
        final String text;
        final String normalized;
        final String compact;
        final String[] words;
        final int[] wordStarts;
        final int[] compactStarts;
        final long createdAtMs;
        int repeatCount = 0;
        long lastRepeatedAtMs = 0L;

        SessionAnswer(int id, String question, String text, NormalizedText normalized, long createdAtMs) {
            this.id = id;
            this.question = question == null ? "" : question;
            this.text = text == null ? "" : text;
            this.normalized = normalized == null ? "" : normalized.normalized;
            this.compact = normalized == null ? "" : normalized.compact;
            this.words = normalized == null ? new String[0] : normalized.words;
            this.wordStarts = normalized == null ? new int[0] : normalized.wordStarts;
            this.compactStarts = normalized == null ? new int[0] : normalized.compactStarts;
            this.createdAtMs = createdAtMs;
        }
    }

    private static class RepeatMatch {
        final int answerId;
        final String answerText;
        final int repeatCount;
        final boolean fromInsideAnswer;

        RepeatMatch(int answerId, String answerText, int repeatCount, boolean fromInsideAnswer) {
            this.answerId = answerId;
            this.answerText = answerText == null ? "" : answerText.trim();
            this.repeatCount = repeatCount;
            this.fromInsideAnswer = fromInsideAnswer;
        }
    }

    private static class RepeatDecision {
        final String cueText;
        final String answerText;
        final int repeatCount;
        final boolean interrupt;
        final boolean ignoreShadow;

        RepeatDecision(String cueText, String answerText, int repeatCount, boolean interrupt, boolean ignoreShadow) {
            this.cueText = cueText == null ? "" : cueText.trim();
            this.answerText = answerText == null ? "" : answerText.trim();
            this.repeatCount = repeatCount;
            this.interrupt = interrupt;
            this.ignoreShadow = ignoreShadow;
        }
    }

    private static class CapturedUtterance {
        final long id; final long epoch;
        final short[] audioPcm; final long capturedAtMs;
        final long durationMs; final boolean playbackActiveAtCapture;
        final PlaybackSnapshot playback;
        final boolean rhythmReservedAtCapture;
        final RhythmExpectation rhythmExpectation;

        CapturedUtterance(long id, long epoch,
                          short[] audioPcm, long capturedAtMs,
                          long durationMs, boolean active,
                          PlaybackSnapshot playback,
                          boolean rhythmReservedAtCapture,
                          RhythmExpectation rhythmExpectation) {
            this.id = id;
            this.epoch = epoch;
            this.audioPcm = audioPcm == null ? new short[0] : audioPcm;
            this.capturedAtMs = capturedAtMs;
            this.durationMs = durationMs;
            this.playbackActiveAtCapture = active;
            this.playback = playback;
            this.rhythmReservedAtCapture = rhythmReservedAtCapture;
            this.rhythmExpectation = rhythmExpectation;
        }
    }

    private static class RhythmExpectation {
        final long token;
        final long sessionId;
        final int phraseIndex;
        final String phrase;
        final NormalizedText normalized;

        RhythmExpectation(long token, long sessionId, int phraseIndex,
                          String phrase, NormalizedText normalized) {
            this.token = token;
            this.sessionId = sessionId;
            this.phraseIndex = phraseIndex;
            this.phrase = phrase == null ? "" : phrase.trim();
            this.normalized = normalized == null
                    ? new NormalizedText("", "", new String[0],
                        new int[0], new int[0])
                    : normalized;
        }
    }

    private static class RhythmMatchStats {
        final int words;
        final int chars;
        final int bestRun;

        RhythmMatchStats(int words, int chars, int bestRun) {
            this.words = Math.max(0, words);
            this.chars = Math.max(0, chars);
            this.bestRun = Math.max(0, bestRun);
        }
    }

    private static class RhythmAttemptDecision {
        final double score;
        final boolean accepted;
        final double coverage;
        final double precision;

        RhythmAttemptDecision(
                double score, boolean accepted,
                double coverage, double precision) {
            this.score = Math.max(0.0, Math.min(1.0, score));
            this.accepted = accepted;
            this.coverage = Math.max(0.0, Math.min(1.0, coverage));
            this.precision = Math.max(0.0, Math.min(1.0, precision));
        }
    }

    private static class SpokenPlayback {
        final long id; final String text; final String normalized; final String compact;
        final String[] words; final int[] wordStarts; final int[] compactStarts;
        final long startedAtMs; final float speechRate;
        boolean active = true; long endedAtMs = 0L;
        int reportedStartChar = 0, reportedEndChar = 0, reportedWord = 0;
        SpokenPlayback(long id, String text, NormalizedText n,
                       long startedAtMs, float speechRate) {
            this.id = id; this.text = text == null ? "" : text;
            this.normalized = n == null ? "" : n.normalized;
            this.compact = n == null ? "" : n.compact;
            this.words = n == null ? new String[0] : n.words;
            this.wordStarts = n == null ? new int[0] : n.wordStarts;
            this.compactStarts = n == null ? new int[0] : n.compactStarts;
            this.startedAtMs = startedAtMs; this.speechRate = speechRate;
        }
    }

    private static class PlaybackSnapshot {
        final long id; final String text; final String normalized; final String compact;
        final String[] words; final int[] wordStarts; final int[] compactStarts;
        final long startedAtMs, endedAtMs; final boolean active;
        final int currentWord; final float speechRate;
        PlaybackSnapshot(long id, String text, String normalized, String compact,
                         String[] words, int[] wordStarts, int[] compactStarts,
                         long startedAtMs, long endedAtMs, boolean active,
                         int currentWord, float speechRate) {
            this.id=id; this.text=text==null?"":text;
            this.normalized=normalized==null?"":normalized;
            this.compact=compact==null?"":compact;
            this.words=words==null?new String[0]:words;
            this.wordStarts=wordStarts==null?new int[0]:wordStarts;
            this.compactStarts=compactStarts==null?new int[0]:compactStarts;
            this.startedAtMs=startedAtMs; this.endedAtMs=endedAtMs;
            this.active=active; this.currentWord=Math.max(0,currentWord);
            this.speechRate=speechRate;
        }
    }

    private static class RhythmRun {
        final int answerStart, cueStart, length, chars;
        RhythmRun(int answerStart, int cueStart, int length, int chars) {
            this.answerStart=answerStart; this.cueStart=cueStart;
            this.length=length; this.chars=chars;
        }
    }

    private static class RhythmDecision {
        final String cueText, answerText; final float speechRate;
        final boolean ignoreShadow;
        RhythmDecision(String cueText, String answerText,
                       float speechRate, boolean ignoreShadow) {
            this.cueText=cueText==null?"":cueText.trim();
            this.answerText=answerText==null?"":answerText.trim();
            this.speechRate=speechRate; this.ignoreShadow=ignoreShadow;
        }
    }

    private static class SelfEchoResult {
        final String cleanedText;
        final boolean changed;
        final boolean onlyEcho;

        SelfEchoResult(String cleanedText, boolean changed, boolean onlyEcho) {
            this.cleanedText = cleanedText == null ? "" : cleanedText.trim();
            this.changed = changed;
            this.onlyEcho = onlyEcho;
        }
    }

    private static class SelfReply {
        final String text;
        final String normalized;
        final long createdAtMs;

        SelfReply(String text, String normalized, long createdAtMs) {
            this.text = text;
            this.normalized = normalized;
            this.createdAtMs = createdAtMs;
        }
    }

    private static class VadFrame {
        final short[] frame;
        final boolean speech;

        VadFrame(short[] frame, boolean speech) {
            this.frame = frame;
            this.speech = speech;
        }
    }
}
