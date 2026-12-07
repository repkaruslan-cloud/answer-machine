package com.example.answermachine;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.media.AudioAttributes;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class MainActivity extends Activity implements AnswerMachine.Listener {
    private static final int REQ_RECORD_AUDIO = 1001;
    private static final String CFG_PREFIX = "cfg_";
    private static final String NATURAL_LATIN_TTS_V5 = "natural-latin-tts-v5";
    private static final float[] SPOKEN_SPEED_VALUES = new float[]{
            0.50f, 0.60f, 0.65f, 0.70f, 0.75f,
            0.80f, 0.85f, 0.90f, 0.95f, 1.00f,
            1.05f, 1.10f, 1.15f, 1.20f, 1.25f,
            1.30f, 1.40f, 1.50f, 1.75f, 2.00f
    };
    private static final String[] SPOKEN_SPEED_LABELS = new String[]{
            "0.50x · paced and clear", "0.60x · very slow", "0.65x",
            "0.70x · careful", "0.75x", "0.80x · relaxed", "0.85x",
            "0.90x", "0.95x · natural", "1.00x · natural",
            "1.05x", "1.10x", "1.15x · lively", "1.20x", "1.25x",
            "1.30x", "1.40x", "1.50x · fast", "1.75x", "2.00x · very fast"
    };
    private static final int DEFAULT_SPOKEN_SPEED_INDEX = 9;
    private static final String[] SPOKEN_LANGUAGE_LABELS = new String[]{
            "Auto · best natural voice",
            "English · United States",
            "Español latino · México",
            "Español latino · Estados Unidos",
            "Español · España"
    };
    private static final String[] SPOKEN_LANGUAGE_CODES = new String[]{
            "auto", "en-US", "es-MX", "es-US", "es-ES"
    };
    private static final long TTS_WATCHDOG_MIN_MS = 8000L;
    private static final long TTS_WATCHDOG_MAX_MS = 120000L;


    private final Handler ui = new Handler(Looper.getMainLooper());

    private EditText apiKeyEdit;
    private EditText modelEdit;
    private CheckBox twoPassBox;
    private Spinner languageSpinner;
    private CheckBox spokenAnswersBox;
    private CheckBox naturalTtsBox;
    private Spinner speedSpinner;
    private Spinner spokenLanguageSpinner;
    private CheckBox selfReplyEchoFilterBox;
    private CheckBox repeatByPrefixBox;
    private CheckBox rhythmFollowBox;
    private EditText modelBehaviorEdit;
    private Button startButton;
    private Button stopButton;
    private Button settingsButton;
    private Button resetContextButton;
    private Button clearButton;
    private TextView statusView;
    private TextView logView;
    private ScrollView logScroll;

    private SharedPreferences prefs;
    private AnswerMachine machine;
    private AnswerMachine.Config activeConfig;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private final ArrayDeque<SpeechItem> speechQueue = new ArrayDeque<>();
    private boolean ttsSpeaking = false;
    private String activeTtsUtteranceId = "";
    private SpeechItem activeSpeechItem;
    private long nextTtsUtteranceId = 1L;
    private String lastTtsWarning = "";
    private RhythmFollowerSession activeRhythmSession;
    private boolean rhythmAwaitingUser = false;
    private long nextRhythmSessionId = 1L;
    private NaturalSpeechPlan activeSpeechPlan;
    private String lastAppliedVoiceKey = "";
    private Runnable ttsWatchdog;
    private volatile long callbackGeneration = 1L;
    private String lastAutomaticSpeechKey = "";
    private long lastAutomaticSpeechAtMs = 0L;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        prefs = getSharedPreferences("answer_machine_prefs", MODE_PRIVATE);
        setContentView(buildUi());
        migrateReliabilityV11Settings();
        migrateProactiveNaturalV3Settings();
        migrateSilenceRepeatRecoveryV4Settings();
        migrateNaturalLatinTtsV5Settings();
        loadPrefs();
        initTextToSpeech();

        startButton.setOnClickListener(v -> startWithPermissionCheck());
        stopButton.setOnClickListener(v -> stopMachine());
        settingsButton.setOnClickListener(v -> showSettingsDialog());
        resetContextButton.setOnClickListener(v -> resetContext());
        clearButton.setOnClickListener(v -> logView.setText(""));

        appendLog("Ready. Enter your Gemini API key, then tap Start Listening.");
        appendLog("Use Settings to change audio, VAD, context, output-token, and reasoning-effort values without rebuilding the app.");
    }

    private View buildUi() {
        int pad = dp(12);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(0xFFFFFFFF);

        TextView title = new TextView(this);
        title.setText("Answer Machine");
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF111111);
        root.addView(title, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView subtitle = new TextView(this);
        subtitle.setText("Fast turn routing -> natural, context-aware spoken replies");
        subtitle.setTextSize(13);
        subtitle.setTextColor(0xFF555555);
        subtitle.setPadding(0, 0, 0, dp(8));
        root.addView(subtitle);

        TextView keyLabel = label("Gemini API key");
        root.addView(keyLabel);

        apiKeyEdit = new EditText(this);
        apiKeyEdit.setSingleLine(true);
        apiKeyEdit.setHint("AIza...");
        apiKeyEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        root.addView(apiKeyEdit, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView modelLabel = label("Model");
        root.addView(modelLabel);

        modelEdit = new EditText(this);
        modelEdit.setSingleLine(true);
        modelEdit.setHint("gemini-2.5-flash");
        root.addView(modelEdit, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        twoPassBox = new CheckBox(this);
        twoPassBox.setText("Two-pass mode (slower; enable only for difficult audio)");
        twoPassBox.setChecked(false);
        twoPassBox.setTextColor(0xFF222222);
        root.addView(twoPassBox);

        TextView languageLabel = label("Answer language");
        root.addView(languageLabel);

        languageSpinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this,
                android.R.layout.simple_spinner_item,
                new String[]{"Auto", "English", "Spanish"});
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        languageSpinner.setAdapter(adapter);
        root.addView(languageSpinner, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        spokenAnswersBox = new CheckBox(this);
        spokenAnswersBox.setText("Spoken answers (read replies out loud)");
        spokenAnswersBox.setTextColor(0xFF222222);
        root.addView(spokenAnswersBox);

        naturalTtsBox = new CheckBox(this);
        naturalTtsBox.setText("Natural / Latin TTS (clean phrasing, humane pauses, best voice)");
        naturalTtsBox.setTextColor(0xFF222222);
        naturalTtsBox.setChecked(true);
        root.addView(naturalTtsBox);

        TextView speedLabel = label("Spoken pace (clarity-preserving)");
        root.addView(speedLabel);

        speedSpinner = new Spinner(this);
        ArrayAdapter<String> speedAdapter = new ArrayAdapter<>(
                this,
                android.R.layout.simple_spinner_item,
                SPOKEN_SPEED_LABELS);
        speedAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        speedSpinner.setAdapter(speedAdapter);
        root.addView(speedSpinner, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView spokenLanguageLabel = label("Spoken reply language");
        root.addView(spokenLanguageLabel);

        spokenLanguageSpinner = new Spinner(this);
        ArrayAdapter<String> spokenLanguageAdapter = new ArrayAdapter<>(
                this,
                android.R.layout.simple_spinner_item,
                SPOKEN_LANGUAGE_LABELS);
        spokenLanguageAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spokenLanguageSpinner.setAdapter(spokenLanguageAdapter);
        root.addView(spokenLanguageSpinner, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        selfReplyEchoFilterBox = new CheckBox(this);
        selfReplyEchoFilterBox.setText("Ignore own spoken replies, but keep listening");
        selfReplyEchoFilterBox.setTextColor(0xFF222222);
        selfReplyEchoFilterBox.setChecked(true);
        root.addView(selfReplyEchoFilterBox);

        repeatByPrefixBox = new CheckBox(this);
        repeatByPrefixBox.setText("Past-answer phrase replay: require it twice (emm, emm always = latest)");
        repeatByPrefixBox.setTextColor(0xFF222222);
        repeatByPrefixBox.setChecked(true);
        root.addView(repeatByPrefixBox);

        rhythmFollowBox = new CheckBox(this);
        rhythmFollowBox.setText("Follow-after (off: saying along with an answer counts as silence)");
        rhythmFollowBox.setTextColor(0xFF222222);
        rhythmFollowBox.setChecked(false);
        root.addView(rhythmFollowBox);

        TextView behaviorLabel = label("Model behavior notes");
        root.addView(behaviorLabel);

        modelBehaviorEdit = new EditText(this);
        modelBehaviorEdit.setSingleLine(false);
        modelBehaviorEdit.setMinLines(3);
        modelBehaviorEdit.setGravity(Gravity.TOP | Gravity.START);
        modelBehaviorEdit.setHint("Optional extra instructions, e.g. keep answers Socratic, show steps for math, be concise...");
        modelBehaviorEdit.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        root.addView(modelBehaviorEdit, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout buttons1 = new LinearLayout(this);
        buttons1.setOrientation(LinearLayout.HORIZONTAL);
        buttons1.setGravity(Gravity.CENTER_VERTICAL);
        buttons1.setPadding(0, dp(8), 0, dp(4));

        startButton = new Button(this);
        startButton.setText("Start");
        buttons1.addView(startButton, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        stopButton = new Button(this);
        stopButton.setText("Stop");
        stopButton.setEnabled(false);
        buttons1.addView(stopButton, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        root.addView(buttons1);

        LinearLayout buttons2 = new LinearLayout(this);
        buttons2.setOrientation(LinearLayout.HORIZONTAL);
        buttons2.setGravity(Gravity.CENTER_VERTICAL);
        buttons2.setPadding(0, 0, 0, dp(8));

        settingsButton = new Button(this);
        settingsButton.setText("Settings");
        buttons2.addView(settingsButton, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        resetContextButton = new Button(this);
        resetContextButton.setText("Reset Ctx");
        buttons2.addView(resetContextButton, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        clearButton = new Button(this);
        clearButton.setText("Clear Log");
        buttons2.addView(clearButton, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        root.addView(buttons2);

        statusView = new TextView(this);
        statusView.setText("Idle");
        statusView.setTextColor(0xFF1565C0);
        statusView.setTypeface(Typeface.DEFAULT_BOLD);
        statusView.setPadding(0, 0, 0, dp(8));
        root.addView(statusView);

        logView = new TextView(this);
        logView.setTextSize(14);
        logView.setTextColor(0xFF111111);
        logView.setTextIsSelectable(true);
        logView.setPadding(dp(8), dp(8), dp(8), dp(8));
        logView.setBackgroundColor(0xFFF5F7FA);

        logScroll = new ScrollView(this);
        logScroll.addView(logView, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));

        root.addView(logScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1));

        return root;
    }

    private TextView label(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFF333333);
        tv.setTextSize(12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(8), 0, 0);
        return tv;
    }

    private TextView help(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFF666666);
        tv.setTextSize(11);
        tv.setPadding(0, 0, 0, dp(5));
        return tv;
    }

    private TextView section(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFF1565C0);
        tv.setTextSize(15);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(12), 0, dp(4));
        return tv;
    }

    private void migrateReliabilityV11Settings() {
        if (prefs.getBoolean("reliabilityV11Migrated", false)) return;
        SharedPreferences.Editor editor = prefs.edit();
        String vc = prefs.getString(CFG_PREFIX + "useVoiceCommunicationForSpokenAnswers", "");
        String aec = prefs.getString(CFG_PREFIX + "acousticEchoCanceler", "");
        String ns = prefs.getString(CFG_PREFIX + "noiseSuppressor", "");
        if ("1".equals(vc) && "1".equals(aec) && "1".equals(ns)) {
            editor.putString(CFG_PREFIX + "useVoiceCommunicationForSpokenAnswers", "0");
            editor.putString(CFG_PREFIX + "acousticEchoCanceler", "0");
            editor.putString(CFG_PREFIX + "noiseSuppressor", "0");
        }
        if ("25000".equals(prefs.getString(CFG_PREFIX + "dedupeTtlMs", ""))) {
            editor.putString(CFG_PREFIX + "dedupeTtlMs", "5000");
        }
        editor.putBoolean("reliabilityV11Migrated", true);
        editor.apply();
    }

    private void migrateProactiveNaturalV3Settings() {
        if (prefs.getBoolean("proactiveNaturalV3Migrated", false)) return;

        SharedPreferences.Editor editor = prefs.edit();
        migrateStoredDefault(editor, "startMs", "200", "120");
        migrateStoredDefault(editor, "endMs", "650", "450");
        migrateStoredDefault(editor, "minUttMs", "350", "200");
        migrateStoredDefault(editor, "resetContextMs", "35000", "900000");
        migrateStoredDefault(editor, "dedupeTtlMs", "5000", "0");
        migrateStoredDefault(editor, "rhythmPhraseWords", "4", "7");
        migrateStoredDefault(editor, "rhythmPhraseMinWords", "2", "3");
        migrateStoredDefault(editor, "rhythmPhraseMaxWords", "6", "12");
        migrateStoredDefault(editor, "rhythmAttemptStartMs", "80", "60");
        migrateStoredDefault(editor, "rhythmAttemptEndMs", "240", "180");
        migrateStoredDefault(editor, "rhythmAttemptMinMs", "120", "100");
        migrateStoredDefault(editor, "rhythmAttemptMaxMs", "3200", "6000");
        migrateStoredDefault(editor, "rhythmTranscribeOutputTokens", "64", "96");

        editor.putBoolean("twoPass", false);
        editor.putBoolean("proactiveNaturalV3Migrated", true);
        editor.apply();
    }

    private void migrateSilenceRepeatRecoveryV4Settings() {
        if (prefs.getBoolean("silenceRepeatRecoveryV4Migrated", false)) return;

        SharedPreferences.Editor editor = prefs.edit();
        /*
         * This release intentionally ships with follow-after disabled. Shadowing a
         * spoken answer is silence unless the user gives an explicit replay command.
         */
        editor.putBoolean("rhythmFollowEnabled", false);
        migrateStoredDefault(editor, "playbackProbeBacklog", "8", "1");
        editor.putBoolean("silenceRepeatRecoveryV4Migrated", true);
        editor.apply();
    }

    private void migrateNaturalLatinTtsV5Settings() {
        if (prefs.getBoolean("naturalLatinTtsV5Migrated", false)) return;

        int oldIndex = prefs.getInt("spokenSpeedIndex", 2);
        int[] oldToGranular = new int[]{0, 4, 9, 14, 17, 19};
        int newIndex = (oldIndex >= 0 && oldIndex < oldToGranular.length)
                ? oldToGranular[oldIndex] : DEFAULT_SPOKEN_SPEED_INDEX;

        prefs.edit()
                .putInt("spokenSpeedIndex", newIndex)
                .putBoolean("naturalTts", true)
                .putBoolean("naturalLatinTtsV5Migrated", true)
                .apply();
    }

    private void migrateStoredDefault(
            SharedPreferences.Editor editor,
            String key, String oldValue, String newValue) {
        String current = prefs.getString(CFG_PREFIX + key, null);
        if (oldValue.equals(current)) {
            editor.putString(CFG_PREFIX + key, newValue);
        }
    }

    private void loadPrefs() {
        apiKeyEdit.setText(prefs.getString("apiKey", ""));
        modelEdit.setText(prefs.getString("model", "gemini-2.5-flash"));
        twoPassBox.setChecked(prefs.getBoolean("twoPass", false));

        int langIndex = prefs.getInt("languageIndex", 0);
        if (langIndex < 0 || langIndex > 2) langIndex = 0;
        languageSpinner.setSelection(langIndex);

        spokenAnswersBox.setChecked(prefs.getBoolean("spokenAnswers", false));
        naturalTtsBox.setChecked(prefs.getBoolean("naturalTts", true));

        int speedIndex = prefs.getInt(
                "spokenSpeedIndex", DEFAULT_SPOKEN_SPEED_INDEX);
        if (speedIndex < 0 || speedIndex >= SPOKEN_SPEED_VALUES.length) {
            speedIndex = DEFAULT_SPOKEN_SPEED_INDEX;
        }
        speedSpinner.setSelection(speedIndex);

        int spokenLangIndex = prefs.getInt("spokenLanguageIndex", 0);
        if (spokenLangIndex < 0
                || spokenLangIndex >= SPOKEN_LANGUAGE_CODES.length) {
            spokenLangIndex = 0;
        }
        spokenLanguageSpinner.setSelection(spokenLangIndex);

        selfReplyEchoFilterBox.setChecked(prefs.getBoolean("selfReplyEchoFilter", true));
        repeatByPrefixBox.setChecked(prefs.getBoolean("repeatByAnswerPrefix", true));
        rhythmFollowBox.setChecked(prefs.getBoolean("rhythmFollowEnabled", false));
        modelBehaviorEdit.setText(prefs.getString("modelBehaviorNotes", ""));
    }

    private void savePrefs() {
        prefs.edit()
                .putString("apiKey", apiKeyEdit.getText().toString().trim())
                .putString("model", modelEdit.getText().toString().trim())
                .putBoolean("twoPass", twoPassBox.isChecked())
                .putInt("languageIndex", languageSpinner.getSelectedItemPosition())
                .putBoolean("spokenAnswers", spokenAnswersBox.isChecked())
                .putBoolean("naturalTts", naturalTtsBox.isChecked())
                .putInt("spokenSpeedIndex", speedSpinner.getSelectedItemPosition())
                .putInt("spokenLanguageIndex", spokenLanguageSpinner.getSelectedItemPosition())
                .putBoolean("selfReplyEchoFilter", selfReplyEchoFilterBox.isChecked())
                .putBoolean("repeatByAnswerPrefix", repeatByPrefixBox.isChecked())
                .putBoolean("rhythmFollowEnabled", rhythmFollowBox.isChecked())
                .putString("modelBehaviorNotes", modelBehaviorEdit.getText().toString().trim())
                .apply();
    }

    private void startWithPermissionCheck() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
            return;
        }

        startMachine();
    }

    private void startMachine() {
        String apiKey = apiKeyEdit.getText().toString().trim();
        String model = modelEdit.getText().toString().trim();

        if (apiKey.isEmpty()) {
            Toast.makeText(this, "Enter a Gemini API key first.", Toast.LENGTH_LONG).show();
            return;
        }

        if (model.isEmpty()) {
            model = "gemini-2.5-flash";
            modelEdit.setText(model);
        }

        savePrefs();

        callbackGeneration++;
        stopAllSpeech();
        clearAutomaticSpeechGuard();

        if (machine != null) {
            machine.stop();
        }

        AnswerMachine.Config cfg = configFromUiAndPrefs(apiKey, model);

        activeConfig = cfg;
        configureTtsAudioAttributes(cfg.spokenAnswers
                && cfg.useVoiceCommunicationForSpokenAnswers);
        machine = new AnswerMachine(cfg, this);
        machine.start();

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRunningUi(true);
        appendLog("Listening started.");
        appendLog(configSummary(cfg));
    }

    private AnswerMachine.Config configFromUiAndPrefs(String apiKey, String model) {
        AnswerMachine.Config cfg = new AnswerMachine.Config();

        cfg.apiKey = apiKey;
        cfg.model = model;
        cfg.twoPass = twoPassBox.isChecked();
        cfg.answerLanguage = selectedLanguageCode();
        cfg.spokenAnswers = spokenAnswersBox.isChecked();
        cfg.spokenAnswerSpeed = selectedSpeechRate();
        cfg.spokenAnswerLanguage = selectedSpokenLanguageCode();
        cfg.selfReplyEchoFilter = selfReplyEchoFilterBox.isChecked();
        cfg.repeatByAnswerPrefix = repeatByPrefixBox.isChecked();
        cfg.rhythmFollowEnabled = rhythmFollowBox.isChecked();
        cfg.modelBehaviorNotes = modelBehaviorEdit.getText().toString().trim();

        cfg.useVoiceCommunicationForSpokenAnswers = getIntSetting(
                "useVoiceCommunicationForSpokenAnswers",
                cfg.useVoiceCommunicationForSpokenAnswers ? 1 : 0) != 0;
        cfg.acousticEchoCanceler = getIntSetting(
                "acousticEchoCanceler",
                cfg.acousticEchoCanceler ? 1 : 0) != 0;
        cfg.noiseSuppressor = getIntSetting(
                "noiseSuppressor",
                cfg.noiseSuppressor ? 1 : 0) != 0;

        cfg.sampleRate = getIntSetting("sampleRate", cfg.sampleRate);
        cfg.frameMs = getIntSetting("frameMs", cfg.frameMs);
        cfg.startMs = getIntSetting("startMs", cfg.startMs);
        cfg.endMs = getIntSetting("endMs", cfg.endMs);
        cfg.startRatio = getDoubleSetting("startRatio", cfg.startRatio);
        cfg.endRatio = getDoubleSetting("endRatio", cfg.endRatio);
        cfg.minUttMs = getIntSetting("minUttMs", cfg.minUttMs);
        cfg.maxUttSeconds = getDoubleSetting("maxUttSeconds", cfg.maxUttSeconds);
        cfg.energyThreshold = getDoubleSetting("energyThreshold", cfg.energyThreshold);
        cfg.utteranceEnergyThreshold = getDoubleSetting("utteranceEnergyThreshold", cfg.utteranceEnergyThreshold);
        cfg.adaptiveVad = getIntSetting("adaptiveVad", cfg.adaptiveVad ? 1 : 0) != 0;
        cfg.adaptiveMinEnergyThreshold = getDoubleSetting("adaptiveMinEnergyThreshold", cfg.adaptiveMinEnergyThreshold);
        cfg.adaptiveNoiseMultiplier = getDoubleSetting("adaptiveNoiseMultiplier", cfg.adaptiveNoiseMultiplier);
        cfg.adaptiveNoiseMargin = getDoubleSetting("adaptiveNoiseMargin", cfg.adaptiveNoiseMargin);

        cfg.temperature = getDoubleSetting("temperature", cfg.temperature);
        cfg.maxItems = getIntSetting("maxItems", cfg.maxItems);
        cfg.maxAnswerWords = getIntSetting("maxAnswerWords", cfg.maxAnswerWords);
        cfg.maxOutputTokens = getIntSetting("maxOutputTokens", cfg.maxOutputTokens);
        cfg.transcribeOutputTokens = getIntSetting("transcribeOutputTokens", cfg.transcribeOutputTokens);
        cfg.apiTimeoutMs = getIntSetting("apiTimeoutMs", cfg.apiTimeoutMs);
        cfg.apiMaxRetries = getIntSetting("apiMaxRetries", cfg.apiMaxRetries);
        cfg.apiRetryBaseMs = getIntSetting("apiRetryBaseMs", cfg.apiRetryBaseMs);
        cfg.thinkingBudget = getIntSetting("thinkingBudget", cfg.thinkingBudget);

        cfg.contextUtterances = getIntSetting("contextUtterances", cfg.contextUtterances);
        cfg.contextChars = getIntSetting("contextChars", cfg.contextChars);
        cfg.resetContextMs = getLongSetting("resetContextMs", cfg.resetContextMs);
        cfg.dedupeTtlMs = getLongSetting("dedupeTtlMs", cfg.dedupeTtlMs);

        cfg.repeatHistoryLimit = getIntSetting("repeatHistoryLimit", cfg.repeatHistoryLimit);
        cfg.repeatPrefixMinWords = getIntSetting("repeatPrefixMinWords", cfg.repeatPrefixMinWords);
        cfg.repeatPrefixMinChars = getIntSetting("repeatPrefixMinChars", cfg.repeatPrefixMinChars);
        cfg.repeatPrefixMaxWords = getIntSetting("repeatPrefixMaxWords", cfg.repeatPrefixMaxWords);
        cfg.repeatBargeInSliceMs = getIntSetting("repeatBargeInSliceMs", cfg.repeatBargeInSliceMs);
        cfg.disabledFollowerSilenceWindowMs = getLongSetting(
                "disabledFollowerSilenceWindowMs",
                cfg.disabledFollowerSilenceWindowMs);
        cfg.generatedReplyLoopGuardMs = getLongSetting(
                "generatedReplyLoopGuardMs",
                cfg.generatedReplyLoopGuardMs);
        cfg.rhythmPhraseWords = getIntSetting("rhythmPhraseWords", cfg.rhythmPhraseWords);
        cfg.rhythmPhraseMinWords = getIntSetting("rhythmPhraseMinWords", cfg.rhythmPhraseMinWords);
        cfg.rhythmPhraseMaxWords = getIntSetting("rhythmPhraseMaxWords", cfg.rhythmPhraseMaxWords);
        cfg.rhythmMatchRatio = getDoubleSetting("rhythmMatchRatio", cfg.rhythmMatchRatio);
        cfg.rhythmMatchMinWords = getIntSetting("rhythmMatchMinWords", cfg.rhythmMatchMinWords);
        cfg.rhythmMatchMinChars = getIntSetting("rhythmMatchMinChars", cfg.rhythmMatchMinChars);
        cfg.rhythmAttemptStartMs = getIntSetting("rhythmAttemptStartMs", cfg.rhythmAttemptStartMs);
        cfg.rhythmAttemptEndMs = getIntSetting("rhythmAttemptEndMs", cfg.rhythmAttemptEndMs);
        cfg.rhythmAttemptMinMs = getIntSetting("rhythmAttemptMinMs", cfg.rhythmAttemptMinMs);
        cfg.rhythmAttemptMaxMs = getIntSetting("rhythmAttemptMaxMs", cfg.rhythmAttemptMaxMs);
        cfg.rhythmTranscribeOutputTokens = getIntSetting(
                "rhythmTranscribeOutputTokens", cfg.rhythmTranscribeOutputTokens);
        cfg.rhythmAdvanceDelayMs = getIntSetting(
                "rhythmAdvanceDelayMs", cfg.rhythmAdvanceDelayMs);
        cfg.rhythmModel = getStringSetting(
                "rhythmModel", cfg.rhythmModel);
        cfg.transcriptionWorkers = getIntSetting("transcriptionWorkers", cfg.transcriptionWorkers);
        cfg.answerWorkers = getIntSetting("answerWorkers", cfg.answerWorkers);
        cfg.answerBacklog = getIntSetting("answerBacklog", cfg.answerBacklog);
        cfg.playbackProbeBacklog = getIntSetting("playbackProbeBacklog", cfg.playbackProbeBacklog);

        return cfg;
    }

    private String selectedLanguageCode() {
        int pos = languageSpinner.getSelectedItemPosition();
        if (pos == 1) return "en";
        if (pos == 2) return "es";
        return "auto";
    }

    private String selectedSpokenLanguageCode() {
        int pos = spokenLanguageSpinner == null
                ? 0 : spokenLanguageSpinner.getSelectedItemPosition();
        if (pos < 0 || pos >= SPOKEN_LANGUAGE_CODES.length) pos = 0;
        return SPOKEN_LANGUAGE_CODES[pos];
    }

    private float selectedSpeechRate() {
        int pos = speedSpinner == null
                ? DEFAULT_SPOKEN_SPEED_INDEX
                : speedSpinner.getSelectedItemPosition();
        if (pos < 0 || pos >= SPOKEN_SPEED_VALUES.length) {
            pos = DEFAULT_SPOKEN_SPEED_INDEX;
        }
        return SPOKEN_SPEED_VALUES[pos];
    }

    private Locale localeForLanguageCode(String code) {
        if (code == null) return null;
        switch (code) {
            case "en": case "en-US":
                return Locale.forLanguageTag("en-US");
            case "es": case "es-MX":
                return Locale.forLanguageTag("es-MX");
            case "es-US":
                return Locale.forLanguageTag("es-US");
            case "es-ES":
                return Locale.forLanguageTag("es-ES");
            default:
                return null;
        }
    }

    private Locale resolveSpokenLocale(String answer) {
        Locale explicitlySelected =
                localeForLanguageCode(selectedSpokenLanguageCode());
        if (explicitlySelected != null) return explicitlySelected;

        /*
         * Auto follows the answer language, but generic Spanish deliberately maps
         * to neutral Latin American Spanish (Mexico) instead of Spain.
         */
        if (answer != null && !answer.trim().isEmpty()) {
            Locale detected = localeForLanguageCode(detectLanguageCode(answer));
            if (detected != null) return detected;
        }

        Locale selectedAnswerLanguage =
                localeForLanguageCode(selectedLanguageCode());
        if (selectedAnswerLanguage != null) return selectedAnswerLanguage;

        Locale fallback = Locale.getDefault();
        return fallback == null ? Locale.US : fallback;
    }

    private String detectLanguageCode(String text) {
        if (text == null || text.trim().isEmpty()) {
            return "auto";
        }

        String lower = text.toLowerCase(Locale.ROOT);
        String words = " " + lower.replaceAll("[^\\p{L}\\p{N}]+", " ").replaceAll("\\s+", " ").trim() + " ";

        int esScore = lower.matches(".*[áéíóúñü¿¡].*") ? 4 : 0;
        int enScore = 0;

        esScore += countMarkers(words, new String[]{
                " el ", " la ", " los ", " las ", " un ", " una ", " unos ", " unas ",
                " de ", " del ", " que ", " qué ", " cual ", " cuál ", " para ", " por ",
                " con ", " sin ", " sobre ", " entre ", " porque ", " también ", " tambien ",
                " es ", " son ", " está ", " esta ", " están ", " estan ", " estoy ",
                " puedo ", " puedes ", " puede ", " podemos ", " quiero ", " necesito ",
                " dime ", " explica ", " claro ", " correcto ", " gracias ", " hola "
        });

        enScore += countMarkers(words, new String[]{
                " the ", " a ", " an ", " and ", " or ", " of ", " to ", " in ", " on ",
                " for ", " with ", " without ", " about ", " because ", " also ", " then ",
                " is ", " are ", " am ", " was ", " were ", " can ", " could ", " would ",
                " should ", " what ", " why ", " how ", " when ", " where ", " please ",
                " thanks ", " hello ", " yes "
        });

        /*
         * Single-word Spanish replies such as "claro", "gracias", or "correcto"
         * should already get a Spanish hit. Require a small margin for longer mixed
         * text so an English explanation containing a Spanish word does not flip.
         */
        if (esScore >= enScore + 2) {
            return "es";
        }

        if (enScore >= esScore + 2) {
            return "en";
        }

        if (esScore > 0 && enScore == 0) {
            return "es";
        }

        if (enScore > 0 && esScore == 0) {
            return "en";
        }

        return "auto";
    }

    private int countMarkers(String words, String[] markers) {
        int hits = 0;

        for (String marker : markers) {
            if (words.contains(marker)) {
                hits++;
            }
        }

        return hits;
    }

    private void initTextToSpeech() {
        tts = new TextToSpeech(this, status -> ui.post(() -> {
            ttsReady = status == TextToSpeech.SUCCESS;

            if (ttsReady && tts != null) {
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override
                    public void onStart(String utteranceId) {
                    }

                    @Override
                    public void onDone(String utteranceId) {
                        ui.post(() -> onTtsUtteranceFinished(utteranceId, true));
                    }

                    @Override
                    public void onError(String utteranceId) {
                        ui.post(() -> onTtsUtteranceFinished(utteranceId, false));
                    }

                    @Override
                    public void onError(String utteranceId, int errorCode) {
                        ui.post(() -> onTtsUtteranceFinished(utteranceId, false));
                    }

                    @Override
                    public void onStop(String utteranceId, boolean interrupted) {
                        ui.post(() -> onTtsUtteranceFinished(utteranceId, false));
                    }

                    @Override
                    public void onRangeStart(
                            String utteranceId, int start, int end, int frame) {
                        ui.post(() -> {
                            if (machine == null || utteranceId == null
                                    || !utteranceId.equals(activeTtsUtteranceId)) {
                                return;
                            }
                            int offset = activeSpeechPlan == null ? 0
                                    : activeSpeechPlan.currentOffset();
                            machine.updateSpokenPlaybackRange(
                                    offset + start, offset + end);
                        });
                    }
                });

                configureTtsAudioAttributes(activeConfig != null
                        && activeConfig.spokenAnswers
                        && activeConfig.useVoiceCommunicationForSpokenAnswers);
                tts.setSpeechRate(effectiveArticulationRate(
                        selectedSpeechRate(), isNaturalTtsEnabled()));
                tts.setPitch(isNaturalTtsEnabled() ? 0.98f : 1.0f);
                applyTtsLanguage(resolveSpokenLocale(""));
                drainSpeechQueue();
            } else if (spokenAnswersBox != null
                    && spokenAnswersBox.isChecked()) {
                appendLog("[TTS] TextToSpeech initialization failed.");
            }
        }));
    }

    private void configureTtsAudioAttributes(boolean communicationMode) {
        if (tts == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return;
        try {
            int usage = communicationMode
                    ? AudioAttributes.USAGE_VOICE_COMMUNICATION
                    : AudioAttributes.USAGE_MEDIA;
            tts.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
        } catch (Throwable ignored) {
        }
    }

    private boolean applyTtsLanguage(Locale locale) {
        if (tts == null || locale == null) return false;

        Locale requested = locale;
        Locale applied = requested;
        int result = tts.setLanguage(applied);

        if (result == TextToSpeech.LANG_MISSING_DATA
                || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            applied = Locale.forLanguageTag(requested.getLanguage());
            result = tts.setLanguage(applied);
        }

        if (result == TextToSpeech.LANG_MISSING_DATA
                || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            applied = Locale.getDefault();
            result = tts.setLanguage(applied);
        }

        if (result == TextToSpeech.LANG_MISSING_DATA
                || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            warnTtsOnce("[TTS] Selected voice language is unavailable.");
            return false;
        }

        Voice voice = findBestVoice(
                requested, applied, isNaturalTtsEnabled());
        if (voice != null) {
            try {
                tts.setVoice(voice);
                logSelectedVoice(voice);
            } catch (Throwable ignored) {
            }
        } else {
            warnTtsOnce("[TTS] No matching installed voice was found; "
                    + "using the engine default.");
        }

        if (!requested.getLanguage().equals(applied.getLanguage())) {
            warnTtsOnce("[TTS] Requested "
                    + requested.getDisplayLanguage()
                    + " voice is unavailable; using "
                    + applied.getDisplayLanguage() + ".");
        }
        return true;
    }

    private Voice findBestVoice(
            Locale requested, Locale applied, boolean naturalMode) {
        if (tts == null || requested == null || applied == null) return null;

        Set<Voice> voices;
        try {
            voices = tts.getVoices();
        } catch (Throwable ex) {
            return null;
        }
        if (voices == null || voices.isEmpty()) return null;

        String wantedLanguage = requested.getLanguage();
        if (wantedLanguage == null || wantedLanguage.isEmpty()) {
            wantedLanguage = applied.getLanguage();
        }
        String wantedCountry = requested.getCountry() == null
                ? "" : requested.getCountry().toUpperCase(Locale.ROOT);
        boolean wantsLatinSpanish = "es".equals(wantedLanguage)
                && !"ES".equals(wantedCountry);

        Voice best = null;
        int bestScore = Integer.MIN_VALUE;
        for (Voice voice : voices) {
            if (voice == null || voice.getLocale() == null) continue;
            Locale voiceLocale = voice.getLocale();
            if (!wantedLanguage.equals(voiceLocale.getLanguage())) continue;

            String country = voiceLocale.getCountry() == null
                    ? "" : voiceLocale.getCountry().toUpperCase(Locale.ROOT);
            String name = voice.getName() == null
                    ? "" : voice.getName().toLowerCase(Locale.ROOT);

            int score = voice.getQuality() * 6 - voice.getLatency();
            if (!wantedCountry.isEmpty() && wantedCountry.equals(country)) {
                score += 1400;
            } else if (wantsLatinSpanish) {
                score += isLatinSpanishCountry(country) ? 650 : 0;
                if ("ES".equals(country)) score -= 350;
            } else if ("es".equals(wantedLanguage)
                    && "ES".equals(wantedCountry)
                    && "ES".equals(country)) {
                score += 900;
            }

            if (naturalMode) {
                if (containsNaturalVoiceHint(name)) score += 650;
                if (voice.isNetworkConnectionRequired()) score += 170;
                else score += 45;
                if (name.contains("compact") || name.contains("embedded")
                        || name.contains("legacy")) {
                    score -= 180;
                }
            } else {
                score += voice.isNetworkConnectionRequired() ? -700 : 300;
            }

            if (score > bestScore) {
                best = voice;
                bestScore = score;
            }
        }
        return best;
    }

    private boolean containsNaturalVoiceHint(String name) {
        if (name == null) return false;
        return name.contains("neural")
                || name.contains("wavenet")
                || name.contains("natural")
                || name.contains("premium")
                || name.contains("enhanced")
                || name.contains("studio")
                || name.contains("online");
    }

    private boolean isLatinSpanishCountry(String country) {
        if (country == null || country.isEmpty()) return true;
        switch (country.toUpperCase(Locale.ROOT)) {
            case "MX": case "US": case "419": case "AR": case "BO":
            case "CL": case "CO": case "CR": case "CU": case "DO":
            case "EC": case "GT": case "HN": case "NI": case "PA":
            case "PE": case "PR": case "PY": case "SV": case "UY":
            case "VE":
                return true;
            default:
                return false;
        }
    }

    private void logSelectedVoice(Voice voice) {
        if (voice == null) return;
        String name = voice.getName() == null
                ? "(unnamed)" : voice.getName();
        Locale locale = voice.getLocale();
        String localeTag = locale == null ? "unknown" : locale.toLanguageTag();
        String key = name + "|" + localeTag + "|"
                + voice.isNetworkConnectionRequired();
        if (key.equals(lastAppliedVoiceKey)) return;
        lastAppliedVoiceKey = key;
        appendLog("[TTS voice] " + name + " · " + localeTag
                + " · quality " + voice.getQuality()
                + (voice.isNetworkConnectionRequired()
                    ? " · network/high-quality" : " · on-device"));
    }

    private boolean isNaturalTtsEnabled() {
        return naturalTtsBox == null || naturalTtsBox.isChecked();
    }

    private float effectiveArticulationRate(
            float requestedPace, boolean naturalMode) {
        float pace = Math.max(0.40f, Math.min(2.00f, requestedPace));
        if (!naturalMode) return pace;

        /*
         * Very low/high Android rate values stretch or crush phonemes. Keep the
         * articulation in a clean band and create the remaining pace difference
         * with phrase length and real silent pauses.
         */
        if (pace <= 0.50f) return 0.72f;
        if (pace < 0.80f) {
            return 0.72f + (pace - 0.50f) * 0.40f;
        }
        if (pace <= 1.25f) return pace;
        return Math.min(1.58f,
                1.25f + (pace - 1.25f) * 0.44f);
    }

    private void startActiveSpeechSegment() {
        NaturalSpeechPlan plan = activeSpeechPlan;
        SpeechItem item = activeSpeechItem;
        if (plan == null || item == null
                || plan.index < 0 || plan.index >= plan.segments.size()) {
            ttsSpeaking = false;
            activeTtsUtteranceId = "";
            activeSpeechItem = null;
            activeSpeechPlan = null;
            if (machine != null) machine.endSpokenReply();
            drainSpeechQueue();
            return;
        }

        SpeechSegment segment = plan.segments.get(plan.index);
        tts.setSpeechRate(plan.articulationRate);
        tts.setPitch(plan.pitch);

        String utteranceId = "reply-" + (nextTtsUtteranceId++);
        activeTtsUtteranceId = utteranceId;
        int result = tts.speak(
                segment.text, TextToSpeech.QUEUE_FLUSH, null, utteranceId);

        if (result == TextToSpeech.SUCCESS) {
            armTtsWatchdog(utteranceId, item);
        } else {
            appendLog("[TTS] Could not start a natural speech phrase.");
            onTtsUtteranceFinished(utteranceId, false);
        }
    }

    private NaturalSpeechPlan buildNaturalSpeechPlan(SpeechItem item) {
        boolean naturalMode = isNaturalTtsEnabled() && !item.rhythmChunk;
        String spoken = naturalMode
                ? cleanTextForNaturalSpeech(item.text) : item.text.trim();
        if (spoken.isEmpty()) return null;

        float articulation = effectiveArticulationRate(
                item.speechRate, naturalMode);
        float pitch = naturalMode
                ? ("es".equals(item.locale.getLanguage()) ? 0.98f : 0.99f)
                : 1.0f;

        ArrayList<String> chunks = naturalMode
                ? splitNaturalSpeechSegments(spoken, item.speechRate)
                : new ArrayList<>();
        if (!naturalMode) chunks.add(spoken);
        if (chunks.isEmpty()) chunks.add(spoken);

        ArrayList<SpeechSegment> segments = new ArrayList<>();
        StringBuilder full = new StringBuilder();
        for (int i = 0; i < chunks.size(); i++) {
            String chunk = chunks.get(i) == null
                    ? "" : chunks.get(i).trim();
            if (chunk.isEmpty()) continue;
            if (full.length() > 0) full.append(' ');
            int offset = full.length();
            full.append(chunk);
            int pause = i + 1 < chunks.size()
                    ? naturalPauseAfter(chunk, item.speechRate) : 0;
            segments.add(new SpeechSegment(chunk, offset, pause));
        }
        return new NaturalSpeechPlan(
                full.toString(), segments, articulation, pitch);
    }

    private String cleanTextForNaturalSpeech(String text) {
        if (text == null || text.trim().isEmpty()) return "";
        String source = text.replace("**", "")
                .replace("__", "")
                .replace(String.valueOf((char) 96), "")
                .replace(" ", " ");
        String[] lines = source.split("\\r?\\n+");
        StringBuilder out = new StringBuilder();

        for (String raw : lines) {
            String line = raw == null ? "" : raw.trim();
            line = line.replaceFirst(
                    "^\\s*(?:#{1,6}\\s*|[-*•]+\\s+|\\d+[.)]\\s+)", "");
            if (line.isEmpty()) continue;

            if (out.length() > 0) {
                char last = out.charAt(out.length() - 1);
                if (last == '.' || last == '!' || last == '?'
                        || last == ';' || last == ':' || last == ',') {
                    out.append(' ');
                } else {
                    out.append(". ");
                }
            }
            out.append(line);
        }

        String cleaned = out.toString()
                .replaceAll("\\s+([,.;:!?])", "$1")
                .replaceAll("\\s+", " ")
                .trim();
        return cleaned.isEmpty() ? text.trim() : cleaned;
    }

    private ArrayList<String> splitNaturalSpeechSegments(
            String text, float requestedPace) {
        ArrayList<String> out = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) return out;

        String[] tokens = text.trim().split("\\s+");
        int target;
        if (requestedPace <= 0.65f) target = 6;
        else if (requestedPace <= 0.80f) target = 8;
        else if (requestedPace <= 1.05f) target = 12;
        else if (requestedPace <= 1.30f) target = 15;
        else target = 18;

        int minimum = 3;
        int maximum = Math.min(24, target + 5);
        int start = 0;
        while (start < tokens.length) {
            int remaining = tokens.length - start;
            if (remaining <= maximum) {
                out.add(joinTokens(tokens, start, tokens.length - 1));
                break;
            }

            int limit = Math.min(tokens.length - 1,
                    start + maximum - 1);
            int endChoice = -1;

            // Preserve the first complete sentence/clause.
            for (int end = start + minimum - 1; end <= limit; end++) {
                if (punctuationStrength(tokens[end]) >= 3) {
                    endChoice = end;
                    break;
                }
            }

            // A long comma/dash clause is the next-cleanest breath point.
            if (endChoice < 0) {
                int bestDistance = Integer.MAX_VALUE;
                for (int end = start + Math.max(minimum, target - 3) - 1;
                     end <= limit; end++) {
                    if (punctuationStrength(tokens[end]) != 2) continue;
                    int words = end - start + 1;
                    int distance = Math.abs(words - target);
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        endChoice = end;
                    }
                }
            }

            if (endChoice < 0) endChoice = limit;
            String chunk = joinTokens(tokens, start, endChoice);
            if (!chunk.isEmpty()) out.add(chunk);
            start = endChoice + 1;
        }
        return out;
    }

    private int naturalPauseAfter(String segment, float requestedPace) {
        int strength = finalPunctuationStrength(segment);
        int base;
        if (strength >= 4) base = 285;
        else if (strength == 3) base = 220;
        else if (strength == 2) base = 135;
        else base = 85;

        double scale = requestedPace < 1.0f
                ? 1.0 + (1.0 - requestedPace) * 1.45
                : Math.max(0.45, 1.0 - (requestedPace - 1.0) * 0.55);
        return Math.max(45, Math.min(700,
                (int) Math.round(base * scale)));
    }

    private void warnTtsOnce(String message) {
        if (message == null || message.isEmpty()) return;

        if (!message.equals(lastTtsWarning)) {
            lastTtsWarning = message;
            appendLog(message);
        }
    }

    private void speakAnswer(String answer) {
        speakAnswer(answer, selectedSpeechRate(), false, false);
    }

    private void speakAnswer(
            String answer, float speechRate, boolean interrupt) {
        speakAnswer(answer, speechRate, interrupt, true);
    }

    private void speakAnswer(
            String answer,
            float speechRate,
            boolean interrupt,
            boolean repeatRequest) {
        if (answer == null || answer.trim().isEmpty()) return;
        if (spokenAnswersBox == null || !spokenAnswersBox.isChecked()) return;

        boolean waitForTts = tts == null || !ttsReady;
        if (waitForTts) {
            appendLog("[TTS] TextToSpeech is recovering/not ready; reply queued.");
        }

        String cleanAnswer = answer.trim();
        if (!repeatRequest && shouldSuppressAutomaticSpeech(cleanAnswer)) {
            appendLog("[TTS] Suppressed a duplicate automatic reply; use a doubled "
                    + "answer phrase or say \"emm, emm\" to replay it.");
            return;
        }

        SpeechItem newItem = new SpeechItem(
                cleanAnswer,
                resolveSpokenLocale(cleanAnswer),
                clampSpeechRate(speechRate));

        if (interrupt) {
            /*
             * A local repeat command may replace the item currently being spoken.
             * An interrupted follower session is not resumed; already queued normal
             * answers remain in speechQueue.
             */
            cancelTtsWatchdog();
            activeSpeechPlan = null;
            cancelActiveRhythmFollowerSession();
            ttsSpeaking = false;
            activeTtsUtteranceId = "";
            activeSpeechItem = null;
            if (machine != null) machine.endSpokenReply();
            if (tts != null) tts.stop();
        }

        if (repeatRequest) {
            speechQueue.addFirst(newItem);
        } else {
            rememberAutomaticSpeech(cleanAnswer);
            speechQueue.addLast(newItem);
        }

        drainSpeechQueue();
    }

    private String automaticSpeechKey(String text) {
        if (text == null) return "";
        return text.toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ")
                .replaceAll("\\s+", " ").trim();
    }

    private boolean shouldSuppressAutomaticSpeech(String text) {
        String key = automaticSpeechKey(text);
        if (key.isEmpty()) return false;

        if (activeSpeechItem != null
                && key.equals(automaticSpeechKey(activeSpeechItem.text))) {
            return true;
        }
        for (SpeechItem queued : speechQueue) {
            if (queued != null
                    && key.equals(automaticSpeechKey(queued.text))) {
                return true;
            }
        }

        long guard = activeConfig == null ? 90000L
                : Math.max(0L, activeConfig.generatedReplyLoopGuardMs);
        return guard > 0L
                && key.equals(lastAutomaticSpeechKey)
                && System.currentTimeMillis() - lastAutomaticSpeechAtMs <= guard;
    }

    private void rememberAutomaticSpeech(String text) {
        lastAutomaticSpeechKey = automaticSpeechKey(text);
        lastAutomaticSpeechAtMs = System.currentTimeMillis();
    }

    private void clearAutomaticSpeechGuard() {
        lastAutomaticSpeechKey = "";
        lastAutomaticSpeechAtMs = 0L;
    }

    private float repeatSpeechRate(int repeatCount) {
        float base = selectedSpeechRate();

        if (repeatCount <= 1) {
            return base;
        }

        int steps = Math.min(8, repeatCount - 1);
        float multiplier = (float) Math.pow(0.85, steps);
        return clampSpeechRate(Math.max(0.45f, base * multiplier));
    }

    private float clampSpeechRate(float rate) {
        if (Float.isNaN(rate) || Float.isInfinite(rate) || rate <= 0.0f) {
            return selectedSpeechRate();
        }

        return Math.max(0.10f, Math.min(3.0f, rate));
    }

    private void drainSpeechQueue() {
        if (tts == null || !ttsReady || ttsSpeaking
                || rhythmAwaitingUser || activeRhythmSession != null
                || speechQueue.isEmpty()) {
            return;
        }

        SpeechItem item = speechQueue.removeFirst();
        if (shouldUseRhythmFollower(item)) {
            startRhythmFollowerSession(item);
        } else {
            startTtsItem(item);
        }
    }

    private boolean shouldUseRhythmFollower(SpeechItem item) {
        return item != null
                && !item.rhythmChunk
                && activeConfig != null
                && activeConfig.spokenAnswers
                && activeConfig.rhythmFollowEnabled
                && rhythmFollowBox != null
                && rhythmFollowBox.isChecked();
    }

    private void startRhythmFollowerSession(SpeechItem fullItem) {
        ArrayList<String> phrases = splitIntoRhythmPhrases(fullItem.text);
        if (phrases.isEmpty() || machine == null) {
            startTtsItem(fullItem);
            return;
        }

        long sessionId = nextRhythmSessionId++;
        activeRhythmSession = new RhythmFollowerSession(
                sessionId, fullItem.text, phrases,
                fullItem.locale, fullItem.speechRate);
        rhythmAwaitingUser = false;
        machine.beginRhythmFollowerSession(sessionId);

        appendLog("[Natural follower] " + phrases.size()
                + " punctuation-aware phrase"
                + (phrases.size() == 1 ? "" : "s")
                + "; real requests and doubled replay commands stay routable.");
        speakCurrentRhythmPhrase();
    }

    private void speakCurrentRhythmPhrase() {
        RhythmFollowerSession session = activeRhythmSession;
        if (session == null) {
            drainSpeechQueue();
            return;
        }
        if (session.phraseIndex < 0
                || session.phraseIndex >= session.phrases.size()) {
            finishRhythmFollowerSession(session.sessionId);
            return;
        }

        String phrase = session.phrases.get(session.phraseIndex);
        rhythmAwaitingUser = false;
        appendLog("[Rhythm phrase " + (session.phraseIndex + 1)
                + "/" + session.phrases.size() + "] " + phrase);
        startTtsItem(new SpeechItem(
                phrase,
                session.locale,
                session.speechRate,
                true,
                session.sessionId,
                session.phraseIndex,
                session.phrases.size()));
    }

    private void startTtsItem(SpeechItem item) {
        if (item == null || item.text.isEmpty()) {
            drainSpeechQueue();
            return;
        }
        if (tts == null || !ttsReady) {
            appendLog("[TTS] TextToSpeech is not ready yet.");
            if (item.rhythmChunk) cancelActiveRhythmFollowerSession();
            drainSpeechQueue();
            return;
        }

        applyTtsLanguage(item.locale);
        NaturalSpeechPlan plan = buildNaturalSpeechPlan(item);
        if (plan == null || plan.segments.isEmpty()) {
            appendLog("[TTS] Nothing pronounceable remained after cleanup.");
            drainSpeechQueue();
            return;
        }

        activeSpeechItem = item;
        activeSpeechPlan = plan;
        ttsSpeaking = true;
        if (machine != null) {
            machine.beginSpokenReply(
                    plan.spokenText, plan.articulationRate);
        }
        startActiveSpeechSegment();
    }

    private void armTtsWatchdog(String utteranceId, SpeechItem item) {
        cancelTtsWatchdog();
        if (utteranceId == null || utteranceId.isEmpty() || item == null) return;

        String watchedText = item.text;
        NaturalSpeechPlan plan = activeSpeechPlan;
        if (plan != null && plan.index >= 0
                && plan.index < plan.segments.size()) {
            watchedText = plan.segments.get(plan.index).text;
        }
        int words = Math.max(1, countWords(watchedText));
        float rate = plan == null
                ? item.speechRate : plan.articulationRate;
        double wordsPerSecond = Math.max(0.55,
                2.35 * Math.max(0.10f, rate));
        long estimatedMs = Math.round(
                (words / wordsPerSecond) * 1000.0);
        long timeoutMs = Math.max(TTS_WATCHDOG_MIN_MS,
                Math.min(TTS_WATCHDOG_MAX_MS,
                        estimatedMs * 2L + 6000L));

        Runnable watchdog = () -> {
            if (!ttsSpeaking
                    || !utteranceId.equals(activeTtsUtteranceId)) {
                return;
            }

            SpeechItem stalled = activeSpeechItem;
            appendLog("[TTS] Phrase callback timed out; recovering the "
                    + "speech engine without restarting listening.");

            ttsSpeaking = false;
            activeTtsUtteranceId = "";
            activeSpeechItem = null;
            activeSpeechPlan = null;
            ttsWatchdog = null;
            if (machine != null) machine.endSpokenReply();

            if (stalled != null && stalled.rhythmChunk) {
                cancelActiveRhythmFollowerSession();
            }

            TextToSpeech broken = tts;
            tts = null;
            ttsReady = false;
            if (broken != null) {
                try {
                    broken.stop();
                    broken.shutdown();
                } catch (Throwable ignored) {
                }
            }

            setStatus("Listening - recovered stalled speech");
            initTextToSpeech();
        };
        ttsWatchdog = watchdog;
        ui.postDelayed(watchdog, timeoutMs);
    }

    private void cancelTtsWatchdog() {
        Runnable watchdog = ttsWatchdog;
        ttsWatchdog = null;
        if (watchdog != null) ui.removeCallbacks(watchdog);
    }

    private void onTtsUtteranceFinished(
            String utteranceId, boolean completedNormally) {
        if (utteranceId == null
                || activeTtsUtteranceId.isEmpty()
                || !utteranceId.equals(activeTtsUtteranceId)) {
            return;
        }

        cancelTtsWatchdog();
        NaturalSpeechPlan plan = activeSpeechPlan;
        if (completedNormally && plan != null
                && plan.index + 1 < plan.segments.size()) {
            SpeechSegment completed = plan.segments.get(plan.index);
            int pauseMs = completed.pauseAfterMs;
            plan.index++;
            activeTtsUtteranceId = "";

            ui.postDelayed(() -> {
                if (!ttsSpeaking || activeSpeechPlan != plan
                        || activeSpeechItem == null) {
                    return;
                }
                startActiveSpeechSegment();
            }, pauseMs);
            return;
        }

        SpeechItem finished = activeSpeechItem;
        ttsSpeaking = false;
        activeTtsUtteranceId = "";
        activeSpeechItem = null;
        activeSpeechPlan = null;
        if (machine != null) machine.endSpokenReply();

        if (finished != null && finished.rhythmChunk) {
            RhythmFollowerSession session = activeRhythmSession;
            boolean current = session != null
                    && session.sessionId == finished.rhythmSessionId
                    && session.phraseIndex == finished.rhythmPhraseIndex;

            if (!completedNormally || !current || machine == null) {
                appendLog("[Rhythm follower] Phrase playback failed; "
                        + "session cancelled.");
                cancelActiveRhythmFollowerSession();
                drainSpeechQueue();
                return;
            }

            boolean armed = machine.armRhythmFollowerPhrase(
                    session.sessionId, session.phraseIndex, finished.text);
            if (!armed) {
                cancelActiveRhythmFollowerSession();
                drainSpeechQueue();
                return;
            }

            rhythmAwaitingUser = true;
            setStatus("Your turn " + (session.phraseIndex + 1)
                    + "/" + session.phrases.size()
                    + " - follow it, or ask a new question");
            return;
        }

        drainSpeechQueue();
    }

    private void finishRhythmFollowerSession(long sessionId) {
        RhythmFollowerSession session = activeRhythmSession;
        if (session == null || session.sessionId != sessionId) return;

        rhythmAwaitingUser = false;
        activeRhythmSession = null;
        if (machine != null) machine.endRhythmFollowerSession(sessionId);
        appendLog("[Natural follower] Completed.");
        setStatus("Natural follower completed");
        drainSpeechQueue();
    }

    private void cancelActiveRhythmFollowerSession() {
        RhythmFollowerSession session = activeRhythmSession;
        activeRhythmSession = null;
        rhythmAwaitingUser = false;
        if (machine != null && session != null) {
            machine.endRhythmFollowerSession(session.sessionId);
        }
    }

    /**
     * Punctuation-first planner. Word count is a soft target; complete clauses win.
     */
    private ArrayList<String> splitIntoRhythmPhrases(String text) {
        ArrayList<String> out = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) return out;

        int target = activeConfig == null ? 7
                : Math.max(1, Math.min(20, activeConfig.rhythmPhraseWords));
        int minimum = activeConfig == null ? 3
                : Math.max(1, Math.min(target,
                    activeConfig.rhythmPhraseMinWords));
        int maximum = activeConfig == null ? 12
                : Math.max(target, Math.min(30,
                    activeConfig.rhythmPhraseMaxWords));

        String cleaned = text.trim().replaceAll("\\s+", " ");
        String[] tokens = cleaned.split("\\s+");
        int start = 0;

        while (start < tokens.length) {
            int remaining = tokens.length - start;
            int limit = Math.min(tokens.length - 1, start + maximum - 1);
            int bestEnd = -1;
            int bestScore = Integer.MIN_VALUE;

            for (int end = start + minimum - 1; end <= limit; end++) {
                int strength = punctuationStrength(tokens[end]);
                if (strength < 3) continue;
                int tailWords = tokens.length - end - 1;
                boolean tinyUnpunctuatedTail = tailWords > 0
                        && tailWords < minimum
                        && punctuationStrength(tokens[tokens.length - 1]) < 3;
                if (!tinyUnpunctuatedTail) {
                    bestEnd = end;
                    break;
                }
            }

            if (bestEnd < 0) {
                for (int end = start + minimum - 1; end <= limit; end++) {
                    int strength = punctuationStrength(tokens[end]);
                    if (strength <= 0) continue;
                    int words = end - start + 1;
                    int tailWords = tokens.length - end - 1;
                    int score = strength * 100
                            - Math.abs(words - target) * 8;
                    if (end == tokens.length - 1) score += 30;
                    if (tailWords > 0 && tailWords < minimum
                            && punctuationStrength(tokens[tokens.length - 1]) < 3) {
                        score -= 220;
                    }
                    if (score > bestScore) {
                        bestScore = score;
                        bestEnd = end;
                    }
                }
            }

            if (bestEnd < 0) {
                for (int next = start + minimum; next <= limit; next++) {
                    if (!isSoftBreakBefore(tokens[next])) continue;
                    int end = next - 1;
                    int words = end - start + 1;
                    int score = 100 - Math.abs(words - target) * 6;
                    if (score > bestScore) {
                        bestScore = score;
                        bestEnd = end;
                    }
                }
            }

            if (bestEnd < 0) {
                bestEnd = remaining <= maximum
                        ? tokens.length - 1 : limit;
            }

            String phrase = joinTokens(tokens, start, bestEnd);
            if (!phrase.isEmpty()) out.add(phrase);
            start = bestEnd + 1;
        }

        if (out.size() >= 2) {
            int last = out.size() - 1;
            String tail = out.get(last);
            String previous = out.get(last - 1);
            int combinedWords = countWords(previous) + countWords(tail);
            if (countWords(tail) < minimum
                    && finalPunctuationStrength(tail) < 3
                    && combinedWords <= maximum + 2) {
                out.set(last - 1, (previous + " " + tail).trim());
                out.remove(last);
            }
        }
        return out;
    }

    private String joinTokens(String[] tokens, int start, int endInclusive) {
        if (tokens == null || start < 0
                || endInclusive < start || start >= tokens.length) return "";
        StringBuilder sb = new StringBuilder();
        int end = Math.min(tokens.length - 1, endInclusive);
        for (int i = start; i <= end; i++) {
            if (tokens[i] == null || tokens[i].isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(tokens[i]);
        }
        return sb.toString().trim();
    }

    private int countWords(String text) {
        if (text == null || text.trim().isEmpty()) return 0;
        return text.trim().split("\\s+").length;
    }

    private int finalPunctuationStrength(String phrase) {
        if (phrase == null || phrase.trim().isEmpty()) return 0;
        String[] tokens = phrase.trim().split("\\s+");
        return punctuationStrength(tokens[tokens.length - 1]);
    }

    private int punctuationStrength(String token) {
        if (token == null || token.isEmpty()) return 0;
        if (looksLikeAbbreviation(token)) return 0;
        for (int i = token.length() - 1; i >= 0; i--) {
            char c = token.charAt(i);
            if (c == '"' || c == '\'' || c == ')' || c == ']'
                    || c == '}' || c == '’' || c == '”' || c == '»') continue;
            if (c == '.' || c == '!' || c == '?' || c == '…') return 4;
            if (c == ';' || c == ':') return 3;
            if (c == ',' || c == '—' || c == '–') return 2;
            return 0;
        }
        return 0;
    }

    private boolean looksLikeAbbreviation(String token) {
        String bare = token == null ? "" : token.toLowerCase(Locale.ROOT);
        while (!bare.isEmpty()) {
            char end = bare.charAt(bare.length() - 1);
            if (end == '"' || end == '\'' || end == '’' || end == '”'
                    || end == '»' || end == ')' || end == '}'
                    || end == ']') {
                bare = bare.substring(0, bare.length() - 1);
            } else {
                break;
            }
        }
        if (bare.matches("[\\p{L}]\\.")) return true;
        switch (bare) {
            case "e.g.": case "i.e.": case "etc.": case "vs.":
            case "mr.": case "mrs.": case "ms.": case "dr.":
            case "prof.": case "sr.": case "jr.":
            case "p.ej.": case "ej.": case "sra.": case "dra.":
            case "ud.": case "uds.": return true;
            default: return false;
        }
    }

    private boolean isSoftBreakBefore(String token) {
        if (token == null || token.trim().isEmpty()) return false;
        String word = token.toLowerCase(Locale.ROOT)
                .replaceAll("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$", "");
        switch (word) {
            case "and": case "but": case "because": case "although":
            case "while": case "which": case "that": case "then":
            case "so": case "or": case "y": case "pero": case "porque":
            case "aunque": case "mientras": case "entonces": case "o":
                return true;
            default: return false;
        }
    }

    private void stopAllSpeech() {
        cancelTtsWatchdog();
        speechQueue.clear();
        activeSpeechPlan = null;
        cancelActiveRhythmFollowerSession();

        ttsSpeaking = false;
        activeTtsUtteranceId = "";
        activeSpeechItem = null;
        if (machine != null) machine.endSpokenReply();
        if (tts != null) tts.stop();
    }

    private void stopMachine() {
        callbackGeneration++;
        stopAllSpeech();
        clearAutomaticSpeechGuard();

        if (machine != null) {
            machine.clearSpokenReplyMemory();
            machine.stop();
            machine = null;
        }

        activeConfig = null;
        configureTtsAudioAttributes(false);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRunningUi(false);
        setStatus("Stopped");
        appendLog("Listening stopped.");
    }

    private void resetContext() {
        if (machine != null) {
            callbackGeneration++;
            stopAllSpeech();
            clearAutomaticSpeechGuard();
            machine.clearContext();
            appendLog("Conversation context, duplicate-answer memory, and repeat-answer memory cleared.");
        } else {
            appendLog("No active context to clear. Starting listening creates a fresh context.");
        }
    }

    private void setRunningUi(boolean running) {
        startButton.setEnabled(!running);
        stopButton.setEnabled(running);
        settingsButton.setEnabled(!running);
        apiKeyEdit.setEnabled(!running);
        modelEdit.setEnabled(!running);
        twoPassBox.setEnabled(!running);
        languageSpinner.setEnabled(!running);
        spokenAnswersBox.setEnabled(!running);
        naturalTtsBox.setEnabled(!running);
        speedSpinner.setEnabled(!running);
        spokenLanguageSpinner.setEnabled(!running);
        selfReplyEchoFilterBox.setEnabled(!running);
        repeatByPrefixBox.setEnabled(!running);
        rhythmFollowBox.setEnabled(!running);
        modelBehaviorEdit.setEnabled(!running);
    }

    private String configSummary(AnswerMachine.Config cfg) {
        String thinking = cfg.thinkingBudget < 0
                ? "model default"
                : String.valueOf(cfg.thinkingBudget);
        String spoken = cfg.spokenAnswers
                ? ("on@" + cfg.spokenAnswerSpeed + "x/" + cfg.spokenAnswerLanguage)
                : "off";
        String selfEcho = cfg.selfReplyEchoFilter ? "on" : "off";
        String repeatPrefix = cfg.repeatByAnswerPrefix
                ? ("on/" + cfg.repeatHistoryLimit) : "off";
        String rhythmFollower = cfg.rhythmFollowEnabled
                ? ("on/natural~" + cfg.rhythmPhraseWords + "w/"
                    + Math.round(cfg.rhythmMatchRatio * 100.0) + "%/"
                    + cfg.rhythmModel)
                : "off";
        String echoCancel = (cfg.useVoiceCommunicationForSpokenAnswers ? "voiceComm" : "voiceRec")
                + "/aec=" + (cfg.acousticEchoCanceler ? "on" : "off")
                + "/ns=" + (cfg.noiseSuppressor ? "on" : "off");
        String behavior = (cfg.modelBehaviorNotes == null || cfg.modelBehaviorNotes.trim().isEmpty())
                ? "none"
                : "custom";

        return "Config: sr=" + cfg.sampleRate
                + ", frameMs=" + cfg.frameMs
                + ", startMs=" + cfg.startMs
                + ", endMs=" + cfg.endMs
                + ", minUttMs=" + cfg.minUttMs
                + ", maxUttSec=" + cfg.maxUttSeconds
                + ", threshold=" + cfg.energyThreshold
                + ", mode=" + (cfg.twoPass ? "two-pass" : "one-pass")
                + ", answerLanguage=" + cfg.answerLanguage
                + ", contextChars=" + cfg.contextChars
                + ", contextUtts=" + cfg.contextUtterances
                + ", resetMs=" + cfg.resetContextMs
                + ", thinkingBudget=" + thinking
                + ", maxOut=" + cfg.maxOutputTokens
                + ", temp=" + cfg.temperature
                + ", spoken=" + spoken
                + ", selfEcho=" + selfEcho
                + ", repeatPrefix=" + repeatPrefix
                + ", loopGuardMs=" + cfg.generatedReplyLoopGuardMs
                + ", shadowSilenceMs=" + cfg.disabledFollowerSilenceWindowMs
                + ", answerBacklog=" + cfg.answerBacklog
                + ", rhythmFollower=" + rhythmFollower
                + ", echoCancel=" + echoCancel
                + ", behaviorNotes=" + behavior + ".";
    }

    private String defaultString(String key) {
        AnswerMachine.Config d = new AnswerMachine.Config();

        switch (key) {
            case "sampleRate": return String.valueOf(d.sampleRate);
            case "frameMs": return String.valueOf(d.frameMs);
            case "useVoiceCommunicationForSpokenAnswers": return d.useVoiceCommunicationForSpokenAnswers ? "1" : "0";
            case "acousticEchoCanceler": return d.acousticEchoCanceler ? "1" : "0";
            case "noiseSuppressor": return d.noiseSuppressor ? "1" : "0";
            case "startMs": return String.valueOf(d.startMs);
            case "endMs": return String.valueOf(d.endMs);
            case "startRatio": return String.valueOf(d.startRatio);
            case "endRatio": return String.valueOf(d.endRatio);
            case "minUttMs": return String.valueOf(d.minUttMs);
            case "maxUttSeconds": return String.valueOf(d.maxUttSeconds);
            case "energyThreshold": return String.valueOf(d.energyThreshold);
            case "utteranceEnergyThreshold": return String.valueOf(d.utteranceEnergyThreshold);
            case "adaptiveVad": return d.adaptiveVad ? "1" : "0";
            case "adaptiveMinEnergyThreshold": return String.valueOf(d.adaptiveMinEnergyThreshold);
            case "adaptiveNoiseMultiplier": return String.valueOf(d.adaptiveNoiseMultiplier);
            case "adaptiveNoiseMargin": return String.valueOf(d.adaptiveNoiseMargin);
            case "temperature": return String.valueOf(d.temperature);
            case "maxItems": return String.valueOf(d.maxItems);
            case "maxAnswerWords": return String.valueOf(d.maxAnswerWords);
            case "maxOutputTokens": return String.valueOf(d.maxOutputTokens);
            case "transcribeOutputTokens": return String.valueOf(d.transcribeOutputTokens);
            case "apiTimeoutMs": return String.valueOf(d.apiTimeoutMs);
            case "apiMaxRetries": return String.valueOf(d.apiMaxRetries);
            case "apiRetryBaseMs": return String.valueOf(d.apiRetryBaseMs);
            case "thinkingBudget": return String.valueOf(d.thinkingBudget);
            case "contextUtterances": return String.valueOf(d.contextUtterances);
            case "contextChars": return String.valueOf(d.contextChars);
            case "resetContextMs": return String.valueOf(d.resetContextMs);
            case "dedupeTtlMs": return String.valueOf(d.dedupeTtlMs);
            case "repeatHistoryLimit": return String.valueOf(d.repeatHistoryLimit);
            case "repeatPrefixMinWords": return String.valueOf(d.repeatPrefixMinWords);
            case "repeatPrefixMinChars": return String.valueOf(d.repeatPrefixMinChars);
            case "repeatPrefixMaxWords": return String.valueOf(d.repeatPrefixMaxWords);
            case "repeatBargeInSliceMs": return String.valueOf(d.repeatBargeInSliceMs);
            case "disabledFollowerSilenceWindowMs": return String.valueOf(d.disabledFollowerSilenceWindowMs);
            case "generatedReplyLoopGuardMs": return String.valueOf(d.generatedReplyLoopGuardMs);
            case "rhythmPhraseWords": return String.valueOf(d.rhythmPhraseWords);
            case "rhythmPhraseMinWords": return String.valueOf(d.rhythmPhraseMinWords);
            case "rhythmPhraseMaxWords": return String.valueOf(d.rhythmPhraseMaxWords);
            case "rhythmMatchRatio": return String.valueOf(d.rhythmMatchRatio);
            case "rhythmMatchMinWords": return String.valueOf(d.rhythmMatchMinWords);
            case "rhythmMatchMinChars": return String.valueOf(d.rhythmMatchMinChars);
            case "rhythmAttemptStartMs": return String.valueOf(d.rhythmAttemptStartMs);
            case "rhythmAttemptEndMs": return String.valueOf(d.rhythmAttemptEndMs);
            case "rhythmAttemptMinMs": return String.valueOf(d.rhythmAttemptMinMs);
            case "rhythmAttemptMaxMs": return String.valueOf(d.rhythmAttemptMaxMs);
            case "rhythmTranscribeOutputTokens": return String.valueOf(d.rhythmTranscribeOutputTokens);
            case "rhythmAdvanceDelayMs": return String.valueOf(d.rhythmAdvanceDelayMs);
            case "rhythmModel": return d.rhythmModel;
            case "transcriptionWorkers": return String.valueOf(d.transcriptionWorkers);
            case "answerWorkers": return String.valueOf(d.answerWorkers);
            case "answerBacklog": return String.valueOf(d.answerBacklog);
            case "playbackProbeBacklog": return String.valueOf(d.playbackProbeBacklog);
            default: return "";
        }
    }

    private String settingString(String key) {
        return prefs.getString(CFG_PREFIX + key, defaultString(key));
    }

    private String getStringSetting(String key, String fallback) {
        String value = settingString(key);
        if (value == null || value.trim().isEmpty()) {
            return fallback == null ? "" : fallback;
        }
        return value.trim();
    }

    private int getIntSetting(String key, int fallback) {
        try {
            return Integer.parseInt(settingString(key).trim());
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private long getLongSetting(String key, long fallback) {
        try {
            return Long.parseLong(settingString(key).trim());
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private double getDoubleSetting(String key, double fallback) {
        try {
            return Double.parseDouble(settingString(key).trim());
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private void showSettingsDialog() {
        if (machine != null) {
            Toast.makeText(this, "Stop listening before changing settings.", Toast.LENGTH_LONG).show();
            return;
        }

        SettingsForm form = buildSettingsForm();

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Advanced settings")
                .setView(form.view)
                .setPositiveButton("Save", null)
                .setNegativeButton("Cancel", null)
                .create();

        dialog.setOnShowListener(d -> {
            Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            save.setOnClickListener(v -> {
                if (saveAdvancedSettings(form)) {
                    dialog.dismiss();
                    appendLog("Settings saved. They will be used the next time you tap Start.");
                }
            });
        });

        dialog.show();
    }

    private SettingsForm buildSettingsForm() {
        SettingsForm form = new SettingsForm();
        form.edits = new HashMap<>();

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(12), dp(8), dp(12), dp(8));
        scroll.addView(body, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));

        TextView intro = help("Saved on device. Stop listening, change values, tap Save, then Start again. Times are milliseconds unless noted.");
        body.addView(intro);

        LinearLayout presetButtons = new LinearLayout(this);
        presetButtons.setOrientation(LinearLayout.HORIZONTAL);
        presetButtons.setGravity(Gravity.CENTER_VERTICAL);
        presetButtons.setPadding(0, 0, 0, dp(6));

        Button defaults = new Button(this);
        defaults.setText("Defaults");
        presetButtons.addView(defaults, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        Button tutor = new Button(this);
        tutor.setText("Tutor");
        presetButtons.addView(tutor, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        Button fast = new Button(this);
        fast.setText("Fast");
        presetButtons.addView(fast, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        body.addView(presetButtons);

        defaults.setOnClickListener(v -> applyDefaultPreset(form));
        tutor.setOnClickListener(v -> applyTutorPreset(form));
        fast.setOnClickListener(v -> applyFastPreset(form));

        body.addView(section("Audio capture"));
        addSetting(body, form.edits, "sampleRate", "sampleRate", "16000 is recommended on Samsung A04s. Try 8000 only if audio init fails.", false);
        addSetting(body, form.edits, "frameMs", "frameMs", "Audio frame length. 20 is recommended.", false);

        body.addView(section("TTS echo cancellation while listening"));
        addSetting(body, form.edits, "useVoiceCommunicationForSpokenAnswers", "useVoiceCommunicationForSpokenAnswers", "1 = use Android VOICE_COMMUNICATION capture while spoken answers are enabled. This usually gives the echo canceller a better chance to ignore phone speaker TTS.", false);
        addSetting(body, form.edits, "acousticEchoCanceler", "acousticEchoCanceler", "1 = enable Android AcousticEchoCanceler if this device exposes it. Recommended when using spoken answers.", false);
        addSetting(body, form.edits, "noiseSuppressor", "noiseSuppressor", "1 = enable Android NoiseSuppressor if this device exposes it. Recommended for barge-in while the phone is speaking.", false);

        body.addView(section("Voice activity detection / segmentation"));
        addSetting(body, form.edits, "startMs", "startMs", "Speech start decision window. Higher = less false starts.", false);
        addSetting(body, form.edits, "endMs", "endMs", "Silence before an utterance ends. For math/tutoring, try 900-1000.", false);
        addSetting(body, form.edits, "startRatio", "startRatio", "0.0-1.0. Portion of start window that must be speech.", true);
        addSetting(body, form.edits, "endRatio", "endRatio", "0.0-1.0. End when speech portion in tail falls below this.", true);
        addSetting(body, form.edits, "minUttMs", "minUttMs", "Minimum accepted utterance length.", false);
        addSetting(body, form.edits, "maxUttSeconds", "maxUttSeconds", "Maximum utterance length in seconds.", true);
        addSetting(body, form.edits, "energyThreshold", "energyThreshold", "Lower if quiet speech is missed; raise if noise triggers it.", true);
        addSetting(body, form.edits, "utteranceEnergyThreshold", "utteranceEnergyThreshold", "Whole-utterance energy ceiling; adaptive VAD also adapts this final gate.", true);
        addSetting(body, form.edits, "adaptiveVad", "adaptiveVad", "1 = adaptive frame and completed-utterance gates.", false);
        addSetting(body, form.edits, "adaptiveMinEnergyThreshold", "adaptiveMinEnergyThreshold", "Lowest adaptive frame threshold.", true);
        addSetting(body, form.edits, "adaptiveNoiseMultiplier", "adaptiveNoiseMultiplier", "Noise-floor multiplier.", true);
        addSetting(body, form.edits, "adaptiveNoiseMargin", "adaptiveNoiseMargin", "Margin above measured noise.", true);

        body.addView(section("Gemini output / JSON reliability"));
        addSetting(body, form.edits, "temperature", "temperature", "0.0 is most deterministic. Typical range 0.0-1.0.", true);
        addSetting(body, form.edits, "maxItems", "maxItems", "Maximum answer-worthy items per utterance.", false);
        addSetting(body, form.edits, "maxAnswerWords", "maxAnswerWords", "Maximum words per answer item.", false);
        addSetting(body, form.edits, "maxOutputTokens", "maxOutputTokens", "Raise if JSON is truncated. Try 2048 or 4096.", false);
        addSetting(body, form.edits, "transcribeOutputTokens", "transcribeOutputTokens", "Token budget for the audio->transcript pass.", false);
        addSetting(body, form.edits, "apiTimeoutMs", "apiTimeoutMs", "Network/read timeout. Raise on slow connections.", false);
        addSetting(body, form.edits, "apiMaxRetries", "apiMaxRetries", "Retries for timeout, 429, and temporary 5xx responses.", false);
        addSetting(body, form.edits, "apiRetryBaseMs", "apiRetryBaseMs", "Initial retry delay.", false);

        body.addView(section("Concurrent pipeline"));
        addSetting(body, form.edits, "transcriptionWorkers", "transcriptionWorkers", "Parallel transcription slots.", false);
        addSetting(body, form.edits, "answerWorkers", "answerWorkers", "Parallel answer slots.", false);
        addSetting(body, form.edits, "answerBacklog", "answerBacklog", "Maximum waiting normal audio/answer tasks. When full, the oldest waiting task is replaced by the newest so listening cannot jam behind noise.", false);
        addSetting(body, form.edits, "playbackProbeBacklog", "playbackProbeBacklog", "Bounded recent TTS-time listening slices.", false);

        body.addView(section("Reasoning effort"));
        addSetting(body, form.edits, "thinkingBudget", "thinkingBudget / reasoning effort", "-1 = do not send / model default. 0 = off/fast. 500 = low. 1000 = medium. 4000 = high. Higher may need more maxOutputTokens.", false);

        body.addView(section("Context memory"));
        addSetting(body, form.edits, "contextUtterances", "contextUtterances", "Number of recent user/assistant lines to remember. 0 disables context.", false);
        addSetting(body, form.edits, "contextChars", "contextChars", "Character cap for context sent to Gemini. For math tutoring, try 8000.", false);
        addSetting(body, form.edits, "resetContextMs", "resetContextMs", "Idle time before context resets. 0 disables automatic reset. 900000 = 15 minutes.", false);
        addSetting(body, form.edits, "dedupeTtlMs", "dedupeTtlMs", "Suppress repeated resolved intents for this long. 0 disables dedupe.", false);

        body.addView(section("Repeat answers by prefix"));
        addSetting(body, form.edits, "repeatHistoryLimit", "repeatHistoryLimit", "How many replies can be matched by a doubled answer phrase. 0 disables phrase matching; the latest reply is still kept for emm, emm.", false);
        addSetting(body, form.edits, "repeatPrefixMinWords", "repeatPrefixMinWords", "Minimum words in the spoken cue. 2 lets cues like \"The sun's...\" work; raise to reduce false triggers.", false);
        addSetting(body, form.edits, "repeatPrefixMinChars", "repeatPrefixMinChars", "Minimum compact characters in the cue. 6 is a practical default.", false);
        addSetting(body, form.edits, "repeatPrefixMaxWords", "repeatPrefixMaxWords", "Maximum words accepted as a repeat cue. Higher allows longer cues but may catch ordinary speech.", false);
        addSetting(body, form.edits, "repeatBargeInSliceMs", "repeatBargeInSliceMs", "TTS-time listening slice duration.", false);
        addSetting(body, form.edits, "disabledFollowerSilenceWindowMs", "disabledFollowerSilenceWindowMs", "After TTS ends, matching shadow/follow speech inside this window is still silence when follow-after is off.", false);
        addSetting(body, form.edits, "generatedReplyLoopGuardMs", "generatedReplyLoopGuardMs", "Blocks the same automatically generated resolved Q/A pair from being spoken again. Explicit doubled cues and emm, emm bypass it. 0 disables.", false);

        body.addView(section("Natural follower - punctuation and turn routing"));
        addSetting(body, form.edits, "rhythmPhraseWords", "rhythmPhraseWords", "Soft target only; punctuation wins. 6-8 is natural.", false);
        addSetting(body, form.edits, "rhythmPhraseMinWords", "rhythmPhraseMinWords", "Preferred minimum natural chunk.", false);
        addSetting(body, form.edits, "rhythmPhraseMaxWords", "rhythmPhraseMaxWords", "Fallback ceiling when punctuation is absent.", false);
        addSetting(body, form.edits, "rhythmMatchRatio", "rhythmMatchRatio", "Required prompted-phrase fraction.", true);
        addSetting(body, form.edits, "rhythmMatchMinWords", "rhythmMatchMinWords", "Absolute minimum matching words.", false);
        addSetting(body, form.edits, "rhythmMatchMinChars", "rhythmMatchMinChars", "Minimum matching compact characters.", false);
        addSetting(body, form.edits, "rhythmAttemptStartMs", "rhythmAttemptStartMs", "Fast VAD start while waiting.", false);
        addSetting(body, form.edits, "rhythmAttemptEndMs", "rhythmAttemptEndMs", "Silence before submitting the turn.", false);
        addSetting(body, form.edits, "rhythmAttemptMinMs", "rhythmAttemptMinMs", "Minimum user-turn duration.", false);
        addSetting(body, form.edits, "rhythmAttemptMaxMs", "rhythmAttemptMaxMs", "Maximum turn duration; allows a real request.", false);
        addSetting(body, form.edits, "rhythmTranscribeOutputTokens", "rhythmTranscribeOutputTokens", "Budget for transcript plus route.", false);
        addSetting(body, form.edits, "rhythmAdvanceDelayMs", "rhythmAdvanceDelayMs", "0 continues immediately.", false);
        addTextSetting(body, form.edits, "rhythmModel", "rhythmModel", "Fast follower model; falls back to main model.");

        form.view = scroll;
        return form;
    }

    private void addTextSetting(
            LinearLayout parent, Map<String, EditText> edits,
            String key, String title, String description) {
        parent.addView(label(title));
        EditText edit = new EditText(this);
        edit.setSingleLine(true);
        edit.setText(settingString(key));
        edit.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        parent.addView(edit, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        if (description != null && !description.isEmpty()) {
            parent.addView(help(description));
        }
        edits.put(key, edit);
    }

    private void addSetting(LinearLayout parent, Map<String, EditText> edits, String key, String title, String description, boolean decimal) {
        TextView tv = label(title);
        parent.addView(tv);

        EditText edit = new EditText(this);
        edit.setSingleLine(true);
        edit.setText(settingString(key));

        if (decimal) {
            edit.setInputType(InputType.TYPE_CLASS_NUMBER
                    | InputType.TYPE_NUMBER_FLAG_DECIMAL
                    | InputType.TYPE_NUMBER_FLAG_SIGNED);
        } else {
            edit.setInputType(InputType.TYPE_CLASS_NUMBER
                    | InputType.TYPE_NUMBER_FLAG_SIGNED);
        }

        parent.addView(edit, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        if (description != null && !description.isEmpty()) {
            parent.addView(help(description));
        }

        edits.put(key, edit);
    }

    private void applyDefaultPreset(SettingsForm form) {
        for (String key : form.edits.keySet()) {
            EditText edit = form.edits.get(key);
            if (edit != null) edit.setText(defaultString(key));
        }
        Toast.makeText(this, "Default preset loaded. Tap Save to keep it.", Toast.LENGTH_SHORT).show();
    }

    private void applyTutorPreset(SettingsForm form) {
        applyDefaultPresetSilently(form);

        setForm(form, "endMs", "900");
        setForm(form, "contextUtterances", "50");
        setForm(form, "contextChars", "8000");
        setForm(form, "resetContextMs", "900000");
        setForm(form, "maxOutputTokens", "2048");
        setForm(form, "transcribeOutputTokens", "256");
        setForm(form, "maxAnswerWords", "120");
        setForm(form, "apiTimeoutMs", "45000");
        setForm(form, "thinkingBudget", "0");

        Toast.makeText(this, "Tutor preset loaded. Tap Save to keep it.", Toast.LENGTH_SHORT).show();
    }

    private void applyFastPreset(SettingsForm form) {
        applyDefaultPresetSilently(form);

        setForm(form, "endMs", "450");
        setForm(form, "contextUtterances", "10");
        setForm(form, "contextChars", "1600");
        setForm(form, "resetContextMs", "35000");
        setForm(form, "maxOutputTokens", "1024");
        setForm(form, "transcribeOutputTokens", "160");
        setForm(form, "maxAnswerWords", "45");
        setForm(form, "apiTimeoutMs", "25000");
        setForm(form, "thinkingBudget", "0");

        Toast.makeText(this, "Fast preset loaded. Tap Save to keep it.", Toast.LENGTH_SHORT).show();
    }

    private void applyDefaultPresetSilently(SettingsForm form) {
        for (String key : form.edits.keySet()) {
            EditText edit = form.edits.get(key);
            if (edit != null) edit.setText(defaultString(key));
        }
    }

    private void setForm(SettingsForm form, String key, String value) {
        EditText edit = form.edits.get(key);
        if (edit != null) edit.setText(value);
    }

    private boolean saveAdvancedSettings(SettingsForm form) {
        try {
            Map<String, String> values = new HashMap<>();

            parseIntField(form, values, "sampleRate", "sampleRate", 8000, 48000);
            parseIntField(form, values, "frameMs", "frameMs", 10, 100);

            parseIntField(form, values, "useVoiceCommunicationForSpokenAnswers", "useVoiceCommunicationForSpokenAnswers", 0, 1);
            parseIntField(form, values, "acousticEchoCanceler", "acousticEchoCanceler", 0, 1);
            parseIntField(form, values, "noiseSuppressor", "noiseSuppressor", 0, 1);

            parseIntField(form, values, "startMs", "startMs", 40, 3000);
            parseIntField(form, values, "endMs", "endMs", 100, 5000);
            parseDoubleField(form, values, "startRatio", "startRatio", 0.0, 1.0);
            parseDoubleField(form, values, "endRatio", "endRatio", 0.0, 1.0);
            parseIntField(form, values, "minUttMs", "minUttMs", 100, 30000);
            parseDoubleField(form, values, "maxUttSeconds", "maxUttSeconds", 1.0, 120.0);
            parseDoubleField(form, values, "energyThreshold", "energyThreshold", 0.0, 30000.0);
            parseDoubleField(form, values, "utteranceEnergyThreshold", "utteranceEnergyThreshold", 0.0, 30000.0);
            parseIntField(form, values, "adaptiveVad", "adaptiveVad", 0, 1);
            parseDoubleField(form, values, "adaptiveMinEnergyThreshold", "adaptiveMinEnergyThreshold", 0.0, 30000.0);
            parseDoubleField(form, values, "adaptiveNoiseMultiplier", "adaptiveNoiseMultiplier", 0.1, 20.0);
            parseDoubleField(form, values, "adaptiveNoiseMargin", "adaptiveNoiseMargin", 0.0, 30000.0);

            parseDoubleField(form, values, "temperature", "temperature", 0.0, 2.0);
            parseIntField(form, values, "maxItems", "maxItems", 1, 10);
            parseIntField(form, values, "maxAnswerWords", "maxAnswerWords", 1, 500);
            parseIntField(form, values, "maxOutputTokens", "maxOutputTokens", 64, 8192);
            parseIntField(form, values, "transcribeOutputTokens", "transcribeOutputTokens", 32, 2048);
            parseIntField(form, values, "apiTimeoutMs", "apiTimeoutMs", 5000, 120000);
            parseIntField(form, values, "apiMaxRetries", "apiMaxRetries", 0, 8);
            parseIntField(form, values, "apiRetryBaseMs", "apiRetryBaseMs", 50, 10000);
            parseIntField(form, values, "transcriptionWorkers", "transcriptionWorkers", 1, 8);
            parseIntField(form, values, "answerWorkers", "answerWorkers", 1, 8);
            parseIntField(form, values, "answerBacklog", "answerBacklog", 1, 128);
            parseIntField(form, values, "playbackProbeBacklog", "playbackProbeBacklog", 1, 32);
            parseIntField(form, values, "thinkingBudget", "thinkingBudget", -1, 32768);

            parseIntField(form, values, "contextUtterances", "contextUtterances", 0, 200);
            parseIntField(form, values, "contextChars", "contextChars", 0, 50000);
            parseLongField(form, values, "resetContextMs", "resetContextMs", 0L, 86400000L);
            parseLongField(form, values, "dedupeTtlMs", "dedupeTtlMs", 0L, 600000L);

            parseIntField(form, values, "repeatHistoryLimit", "repeatHistoryLimit", 0, 500);
            parseIntField(form, values, "repeatPrefixMinWords", "repeatPrefixMinWords", 1, 20);
            parseIntField(form, values, "repeatPrefixMinChars", "repeatPrefixMinChars", 1, 80);
            parseIntField(form, values, "repeatPrefixMaxWords", "repeatPrefixMaxWords", 1, 200);
            parseIntField(form, values, "repeatBargeInSliceMs", "repeatBargeInSliceMs", 250, 10000);
            parseLongField(form, values, "disabledFollowerSilenceWindowMs", "disabledFollowerSilenceWindowMs", 0L, 30000L);
            parseLongField(form, values, "generatedReplyLoopGuardMs", "generatedReplyLoopGuardMs", 0L, 3600000L);
            int rhythmPhraseWords = parseIntField(form, values, "rhythmPhraseWords", "rhythmPhraseWords", 1, 20);
            int rhythmPhraseMinWords = parseIntField(form, values, "rhythmPhraseMinWords", "rhythmPhraseMinWords", 1, 20);
            int rhythmPhraseMaxWords = parseIntField(form, values, "rhythmPhraseMaxWords", "rhythmPhraseMaxWords", 1, 30);
            if (rhythmPhraseMinWords > rhythmPhraseWords) throw new IllegalArgumentException(
                    "rhythmPhraseMinWords must be <= rhythmPhraseWords.");
            if (rhythmPhraseMaxWords < rhythmPhraseWords) throw new IllegalArgumentException(
                    "rhythmPhraseMaxWords must be >= rhythmPhraseWords.");
            parseDoubleField(form, values, "rhythmMatchRatio", "rhythmMatchRatio", 0.10, 1.0);
            parseIntField(form, values, "rhythmMatchMinWords", "rhythmMatchMinWords", 1, 20);
            parseIntField(form, values, "rhythmMatchMinChars", "rhythmMatchMinChars", 1, 80);
            parseIntField(form, values, "rhythmAttemptStartMs", "rhythmAttemptStartMs", 20, 1000);
            int rhythmEnd = parseIntField(form, values, "rhythmAttemptEndMs", "rhythmAttemptEndMs", 100, 2000);
            int rhythmMin = parseIntField(form, values, "rhythmAttemptMinMs", "rhythmAttemptMinMs", 60, 3000);
            int rhythmMax = parseIntField(form, values, "rhythmAttemptMaxMs", "rhythmAttemptMaxMs", 300, 15000);
            if (rhythmMax < rhythmMin || rhythmMax < rhythmEnd) throw new IllegalArgumentException(
                    "rhythmAttemptMaxMs must be >= rhythmAttemptMinMs and rhythmAttemptEndMs.");
            parseIntField(form, values, "rhythmTranscribeOutputTokens", "rhythmTranscribeOutputTokens", 32, 384);
            parseIntField(form, values, "rhythmAdvanceDelayMs", "rhythmAdvanceDelayMs", 0, 2000);
            String rhythmModel = fieldText(form, "rhythmModel", "rhythmModel");
            if (!rhythmModel.matches("[A-Za-z0-9._/-]+")) {
                throw new IllegalArgumentException(
                        "rhythmModel contains unsupported characters.");
            }
            values.put("rhythmModel", rhythmModel);

            SharedPreferences.Editor editor = prefs.edit();

            for (Map.Entry<String, String> entry : values.entrySet()) {
                editor.putString(CFG_PREFIX + entry.getKey(), entry.getValue());
            }

            editor.apply();
            return true;
        } catch (IllegalArgumentException ex) {
            Toast.makeText(this, ex.getMessage(), Toast.LENGTH_LONG).show();
            return false;
        }
    }

    private int parseIntField(SettingsForm form, Map<String, String> out, String key, String label, int min, int max) {
        String raw = fieldText(form, key, label);

        try {
            int value = Integer.parseInt(raw);
            if (value < min || value > max) {
                throw new IllegalArgumentException(label + " must be between " + min + " and " + max + ".");
            }
            out.put(key, String.valueOf(value));
            return value;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(label + " must be a whole number.");
        }
    }

    private long parseLongField(SettingsForm form, Map<String, String> out, String key, String label, long min, long max) {
        String raw = fieldText(form, key, label);

        try {
            long value = Long.parseLong(raw);
            if (value < min || value > max) {
                throw new IllegalArgumentException(label + " must be between " + min + " and " + max + ".");
            }
            out.put(key, String.valueOf(value));
            return value;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(label + " must be a whole number.");
        }
    }

    private double parseDoubleField(SettingsForm form, Map<String, String> out, String key, String label, double min, double max) {
        String raw = fieldText(form, key, label);

        try {
            double value = Double.parseDouble(raw);
            if (Double.isNaN(value) || Double.isInfinite(value) || value < min || value > max) {
                throw new IllegalArgumentException(label + " must be between " + min + " and " + max + ".");
            }
            out.put(key, String.valueOf(value));
            return value;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(label + " must be a number.");
        }
    }

    private String fieldText(SettingsForm form, String key, String label) {
        EditText edit = form.edits.get(key);
        if (edit == null) {
            throw new IllegalArgumentException("Missing field: " + label);
        }

        String raw = edit.getText().toString().trim();
        if (raw.isEmpty()) {
            throw new IllegalArgumentException(label + " cannot be empty.");
        }

        return raw;
    }

    @Override
    public void onStatus(String message) {
        setStatus(message);
    }

    @Override
    public void onTranscript(String source, String transcript, String note) {
        String suffix = (note == null || note.isEmpty()) ? "" : "  [" + note + "]";
        appendLog("[Transcript:" + source + "] " + transcript + suffix);
    }

    @Override
    public void onReply(
            String source, String question, String answer) {
        appendLog("\n[Intent:" + source + "] " + question
                + "\n[Reply] " + answer + "\n");
        final long generation = callbackGeneration;
        ui.post(() -> {
            if (generation != callbackGeneration || machine == null) return;
            if (source != null && source.contains("rhythm-request")) {
                cancelActiveRhythmFollowerSession();
            }
            speakAnswer(answer);
        });
    }

    @Override
    public void onRepeatReply(
            String source, String cue, String answer,
            int repeatCount, boolean interrupt) {
        String repeatNote = repeatCount <= 1
                ? "repeat #1" : ("repeat #" + repeatCount + " / slower");
        String mode = interrupt ? "restart" : "repeat";
        appendLog("\n[Repeat cue:" + source + "] " + cue
                + "\n[Repeated reply:" + mode + ", "
                + repeatNote + "] " + answer + "\n");
        final long generation = callbackGeneration;
        ui.post(() -> {
            if (generation != callbackGeneration || machine == null) return;
            boolean followerWasActive = activeRhythmSession != null;
            if (followerWasActive) cancelActiveRhythmFollowerSession();
            speakAnswer(answer, repeatSpeechRate(repeatCount),
                    interrupt || followerWasActive);
        });
    }

    @Override
    public void onRhythmAttempt(
            String source,
            long sessionId,
            int phraseIndex,
            String expected,
            String heard,
            double matchScore,
            boolean accepted) {
        int percent = (int) Math.round(
                Math.max(0.0, Math.min(1.0, matchScore)) * 100.0);
        appendLog("[Rhythm attempt:" + source + "] " + heard
                + "  [" + percent + "%, "
                + (accepted ? "accepted" : "try again") + "]");
        final long generation = callbackGeneration;
        ui.post(() -> {
            if (generation != callbackGeneration || machine == null) return;
            handleRhythmAttempt(
                    sessionId, phraseIndex, expected, accepted);
        });
    }

    private void handleRhythmAttempt(
            long sessionId,
            int phraseIndex,
            String expected,
            boolean accepted) {
        RhythmFollowerSession session = activeRhythmSession;
        if (session == null
                || session.sessionId != sessionId
                || session.phraseIndex != phraseIndex) {
            return;
        }

        if (!accepted) {
            rhythmAwaitingUser = true;
            setStatus("Try phrase " + (phraseIndex + 1)
                    + " again, or ask a new question");
            return;
        }

        rhythmAwaitingUser = false;
        session.phraseIndex++;
        int nextIndex = session.phraseIndex;
        long delay = activeConfig == null ? 0L
                : Math.max(0L, Math.min(2000L,
                    activeConfig.rhythmAdvanceDelayMs));

        ui.postDelayed(() -> {
            RhythmFollowerSession current = activeRhythmSession;
            if (current == null
                    || current.sessionId != sessionId
                    || current.phraseIndex != nextIndex) {
                return;
            }
            if (current.phraseIndex >= current.phrases.size()) {
                finishRhythmFollowerSession(sessionId);
            } else {
                speakCurrentRhythmPhrase();
            }
        }, delay);
    }

    @Override
    public void onRhythmSessionInterrupted(
            String source, long sessionId, int phraseIndex,
            String transcript, String reason) {
        String route = "repeat_command".equals(reason)
                ? "explicit doubled replay command"
                : "new conversational request";
        appendLog("[Natural follower route] " + route + ": " + transcript);
        final long generation = callbackGeneration;
        ui.post(() -> {
            if (generation != callbackGeneration || machine == null) return;
            RhythmFollowerSession current = activeRhythmSession;
            if (current != null && current.sessionId == sessionId) {
                cancelActiveRhythmFollowerSession();
            }
            setStatus("repeat_command".equals(reason)
                    ? "Replay command understood" : "New request understood");
        });
    }

    @Override
    public void onError(String message, Throwable error) {
        String detail = error == null ? "" : " ("
                + error.getClass().getSimpleName() + ": " + error.getMessage() + ")";
        appendLog("[Error] " + message + detail);
        setStatus("Error");
        if (message != null && (message.startsWith("Microphone capture failed")
                || message.startsWith("Invalid audio frame settings")
                || message.startsWith("Unsupported audio settings"))) {
            ui.post(this::recoverFromFatalAudioError);
        }
    }

    private void recoverFromFatalAudioError() {
        callbackGeneration++;
        stopAllSpeech();
        clearAutomaticSpeechGuard();
        AnswerMachine broken = machine;
        machine = null;
        if (broken != null) broken.stop();
        activeConfig = null;
        configureTtsAudioAttributes(false);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRunningUi(false);
        setStatus("Audio stopped - fix settings and tap Start");
        appendLog("Recorder stopped safely; Start is available again.");
    }

    private void setStatus(String text) {
        ui.post(() -> statusView.setText(text));
    }

    private void appendLog(String text) {
        ui.post(() -> {
            String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
            logView.append(ts + "  " + text + "\n");
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        if (machine != null) {
            stopMachine();
        }

        cancelTtsWatchdog();
        if (tts != null) {
            tts.stop();
            tts.shutdown();
            tts = null;
            ttsReady = false;
        }

        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);

        if (requestCode == REQ_RECORD_AUDIO) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startMachine();
            } else {
                Toast.makeText(this, "Microphone permission is required.", Toast.LENGTH_LONG).show();
            }
        }
    }

    private static class SpeechSegment {
        final String text;
        final int offset;
        final int pauseAfterMs;

        SpeechSegment(String text, int offset, int pauseAfterMs) {
            this.text = text == null ? "" : text.trim();
            this.offset = Math.max(0, offset);
            this.pauseAfterMs = Math.max(0, pauseAfterMs);
        }
    }

    private static class NaturalSpeechPlan {
        final String spokenText;
        final ArrayList<SpeechSegment> segments;
        final float articulationRate;
        final float pitch;
        int index = 0;

        NaturalSpeechPlan(
                String spokenText,
                ArrayList<SpeechSegment> segments,
                float articulationRate,
                float pitch) {
            this.spokenText = spokenText == null
                    ? "" : spokenText.trim();
            this.segments = segments == null
                    ? new ArrayList<>() : segments;
            this.articulationRate = articulationRate;
            this.pitch = pitch;
        }

        int currentOffset() {
            if (index < 0 || index >= segments.size()) return 0;
            return segments.get(index).offset;
        }
    }

    private static class SpeechItem {
        final String text;
        final Locale locale;
        final float speechRate;
        final boolean rhythmChunk;
        final long rhythmSessionId;
        final int rhythmPhraseIndex;
        final int rhythmPhraseCount;

        SpeechItem(String text, Locale locale, float speechRate) {
            this(text, locale, speechRate, false, 0L, -1, 0);
        }

        SpeechItem(
                String text,
                Locale locale,
                float speechRate,
                boolean rhythmChunk,
                long rhythmSessionId,
                int rhythmPhraseIndex,
                int rhythmPhraseCount) {
            this.text = text == null ? "" : text.trim();
            Locale fallback = Locale.getDefault();
            this.locale = locale == null
                    ? (fallback == null ? Locale.US : fallback) : locale;
            this.speechRate = speechRate <= 0.0f ? 1.0f : speechRate;
            this.rhythmChunk = rhythmChunk;
            this.rhythmSessionId = rhythmSessionId;
            this.rhythmPhraseIndex = rhythmPhraseIndex;
            this.rhythmPhraseCount = rhythmPhraseCount;
        }
    }

    private static class RhythmFollowerSession {
        final long sessionId;
        final String fullText;
        final ArrayList<String> phrases;
        final Locale locale;
        final float speechRate;
        int phraseIndex = 0;

        RhythmFollowerSession(
                long sessionId,
                String fullText,
                ArrayList<String> phrases,
                Locale locale,
                float speechRate) {
            this.sessionId = sessionId;
            this.fullText = fullText == null ? "" : fullText.trim();
            this.phrases = phrases == null
                    ? new ArrayList<>() : new ArrayList<>(phrases);
            Locale fallback = Locale.getDefault();
            this.locale = locale == null
                    ? (fallback == null ? Locale.US : fallback) : locale;
            this.speechRate = speechRate <= 0.0f ? 1.0f : speechRate;
        }
    }

    private static class SettingsForm {
        View view;
        Map<String, EditText> edits;
    }
}
