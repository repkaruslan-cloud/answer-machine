package com.example.answermachine;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

public class GeminiClient {
    private final AnswerMachine.Config cfg;
    private volatile boolean rhythmModelUnavailable = false;

    public GeminiClient(AnswerMachine.Config cfg) {
        this.cfg = cfg;
    }

    public JSONObject transcribeAudio(String sourceName, byte[] wavBytes) throws Exception {
        String prompt = buildTranscribePrompt(sourceName);
        JSONArray contents = makeAudioContents(prompt, wavBytes);
        return generateJson(contents, cfg.transcribeOutputTokens, transcriptSchema());
    }

    /**
     * Small, target-aware transcription-and-routing request for the natural rhythm
     * follower. Local code verifies pronunciation and doubled replay cues.
     */
    public JSONObject transcribeRhythmAttempt(
            String sourceName, byte[] wavBytes, String expectedPhrase)
            throws Exception {
        String prompt = buildRhythmAttemptPrompt(sourceName, expectedPhrase);
        JSONArray contents = makeAudioContents(prompt, wavBytes);
        int tokens = Math.max(48,
                Math.min(384, cfg.rhythmTranscribeOutputTokens));
        String fastModel = cfg.rhythmModel == null
                ? "" : cfg.rhythmModel.trim();

        if (!rhythmModelUnavailable
                && !fastModel.isEmpty()
                && !sameModel(fastModel, cfg.model)) {
            try {
                return generateFastJson(
                        contents, tokens, rhythmTurnSchema(), fastModel);
            } catch (HttpException http) {
                if (http.code != 400
                        && http.code != 403
                        && http.code != 404) throw http;
                rhythmModelUnavailable = true;
            }
        }

        return generateFastJson(
                contents, tokens, rhythmTurnSchema(), null);
    }

    public JSONObject answerTranscript(String contextText, String sourceName, String transcript) throws Exception {
        String prompt = buildAnswerPrompt(contextText, sourceName, transcript);
        JSONArray contents = makeTextContents(prompt);
        return generateJson(contents, cfg.maxOutputTokens, answerSchema());
    }

    public JSONObject onePassAudio(String contextText, String sourceName, byte[] wavBytes) throws Exception {
        String prompt = buildOnePassPrompt(contextText, sourceName);
        JSONArray contents = makeAudioContents(prompt, wavBytes);
        return generateJson(contents, cfg.maxOutputTokens, answerSchema());
    }

    private JSONObject generateFastJson(
            JSONArray contents, int maxTokens, JSONObject schema,
            String modelOverride) throws Exception {
        try {
            return generateJsonInternal(
                    contents, maxTokens, schema, false, modelOverride);
        } catch (HttpException http) {
            if (http.code != 400 || schema == null) throw http;
            return generateJsonInternal(
                    contents, maxTokens, null, false, modelOverride);
        }
    }

    private JSONObject generateJson(
            JSONArray contents, int maxTokens, JSONObject schema)
            throws Exception {
        return generateJson(contents, maxTokens, schema, null);
    }

    private JSONObject generateJson(
            JSONArray contents, int maxTokens, JSONObject schema,
            String modelOverride) throws Exception {
        boolean useThinking = cfg.thinkingBudget >= 0;
        HttpException lastBadRequest = null;

        try {
            return generateJsonInternal(
                    contents, maxTokens, schema, useThinking, modelOverride);
        } catch (HttpException http) {
            if (http.code != 400) throw http;
            lastBadRequest = http;
        }

        if (schema != null) {
            try {
                return generateJsonInternal(
                        contents, maxTokens, null, useThinking, modelOverride);
            } catch (HttpException http) {
                if (http.code != 400) throw http;
                lastBadRequest = http;
            }
        }

        if (useThinking) {
            try {
                return generateJsonInternal(
                        contents, maxTokens, schema, false, modelOverride);
            } catch (HttpException http) {
                if (http.code != 400) throw http;
                lastBadRequest = http;
            }

            if (schema != null) {
                try {
                    return generateJsonInternal(
                            contents, maxTokens, null, false, modelOverride);
                } catch (HttpException http) {
                    if (http.code != 400) throw http;
                    lastBadRequest = http;
                }
            }
        }

        if (lastBadRequest != null) throw lastBadRequest;
        throw new IOException("Gemini request failed.");
    }

    private JSONObject generateJsonInternal(
            JSONArray contents, int maxTokens, JSONObject schema,
            boolean includeThinking, String modelOverride) throws Exception {
        JSONObject body = new JSONObject();
        body.put("contents", contents);
        body.put("generationConfig",
                generationConfig(maxTokens, schema, includeThinking));

        String response = postJson(
                endpointUrl(modelOverride), body.toString());
        String modelText = extractText(response);
        if (modelText.trim().isEmpty()) {
            throw new IOException("Gemini returned an empty text response.");
        }
        return JsonUtils.loadJsonMaybe(modelText);
    }

    private JSONObject generationConfig(int maxTokens, JSONObject schema, boolean includeThinking) throws JSONException {
        JSONObject config = new JSONObject();
        config.put("temperature", cfg.temperature);
        config.put("maxOutputTokens", maxTokens);
        config.put("responseMimeType", "application/json");

        if (includeThinking && cfg.thinkingBudget >= 0) {
            JSONObject thinking = new JSONObject();
            thinking.put("thinkingBudget", cfg.thinkingBudget);
            config.put("thinkingConfig", thinking);
        }

        if (schema != null) {
            config.put("responseSchema", schema);
        }

        return config;
    }

    private boolean sameModel(String left, String right) {
        String a = left == null ? "" : left.trim();
        String b = right == null ? "" : right.trim();
        if (a.startsWith("models/")) a = a.substring("models/".length());
        if (b.startsWith("models/")) b = b.substring("models/".length());
        return a.equalsIgnoreCase(b);
    }

    private String endpointUrl(String modelOverride) throws Exception {
        String requested = modelOverride == null
                ? "" : modelOverride.trim();
        String model = !requested.isEmpty()
                ? requested
                : (cfg.model == null || cfg.model.trim().isEmpty()
                    ? "gemini-2.5-flash"
                    : cfg.model.trim());

        String modelPath = model.startsWith("models/") ? model : "models/" + model;
        String encodedKey = URLEncoder.encode(cfg.apiKey, "UTF-8");

        return "https://generativelanguage.googleapis.com/v1beta/"
                + modelPath
                + ":generateContent?key="
                + encodedKey;
    }

    private JSONArray makeTextContents(String prompt) throws JSONException {
        JSONArray contents = new JSONArray();
        JSONObject content = new JSONObject();
        content.put("role", "user");

        JSONArray parts = new JSONArray();
        parts.put(new JSONObject().put("text", prompt));

        content.put("parts", parts);
        contents.put(content);
        return contents;
    }

    private JSONArray makeAudioContents(String prompt, byte[] wavBytes) throws JSONException {
        JSONArray contents = new JSONArray();
        JSONObject content = new JSONObject();
        content.put("role", "user");

        JSONArray parts = new JSONArray();
        parts.put(new JSONObject().put("text", prompt));

        JSONObject inlineData = new JSONObject();
        inlineData.put("mimeType", "audio/wav");
        inlineData.put("data", Base64.encodeToString(wavBytes, Base64.NO_WRAP));

        parts.put(new JSONObject().put("inlineData", inlineData));

        content.put("parts", parts);
        contents.put(content);
        return contents;
    }

    private String postJson(String urlString, String jsonBody) throws IOException {
        int retries = Math.max(0, Math.min(8, cfg.apiMaxRetries));
        IOException last = null;
        for (int attempt = 0; attempt <= retries; attempt++) {
            try {
                return postJsonOnce(urlString, jsonBody);
            } catch (HttpException http) {
                last = http;
                if (!isTransientStatus(http.code) || attempt >= retries) throw http;
                sleepBeforeRetry(http.retryAfterMs > 0
                        ? http.retryAfterMs : retryDelayMs(attempt));
            } catch (IOException io) {
                last = io;
                if (attempt >= retries) throw io;
                sleepBeforeRetry(retryDelayMs(attempt));
            }
        }
        throw last == null ? new IOException("Gemini request failed.") : last;
    }

    private String postJsonOnce(String urlString, String jsonBody) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlString).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(cfg.apiTimeoutMs);
            conn.setReadTimeout(cfg.apiTimeoutMs);
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json");
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = conn.getOutputStream()) { os.write(bytes); }
            int code = conn.getResponseCode();
            InputStream raw = code >= 200 && code < 300
                    ? conn.getInputStream() : conn.getErrorStream();
            String response = readAll(raw);
            if (code < 200 || code >= 300) {
                throw new HttpException(code, response,
                        parseRetryAfterMs(conn.getHeaderField("Retry-After")));
            }
            return response;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private boolean isTransientStatus(int code) {
        return code == 408 || code == 425 || code == 429 || code == 500
                || code == 502 || code == 503 || code == 504;
    }

    private long retryDelayMs(int attempt) {
        long base = Math.max(50L, Math.min(10000L, cfg.apiRetryBaseMs));
        return Math.min(30000L, base * (1L << Math.max(0, Math.min(6, attempt)))
                + (System.nanoTime() & 0x7fL));
    }

    private long parseRetryAfterMs(String value) {
        if (value == null || value.trim().isEmpty()) return 0L;
        try {
            return Math.max(0L, Math.min(60000L,
                    Math.round(Double.parseDouble(value.trim()) * 1000.0)));
        } catch (NumberFormatException ignored) { return 0L; }
    }

    private void sleepBeforeRetry(long delayMs) throws InterruptedIOException {
        try {
            Thread.sleep(Math.max(1L, Math.min(60000L, delayMs)));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            InterruptedIOException out = new InterruptedIOException(
                    "Interrupted while waiting to retry Gemini.");
            out.initCause(ex);
            throw out;
        }
    }

    private String readAll(InputStream input) throws IOException {
        if (input == null) return "";

        try (BufferedInputStream in = new BufferedInputStream(input);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];

            while (true) {
                int n = in.read(buffer);
                if (n < 0) break;
                out.write(buffer, 0, n);
            }

            return out.toString("UTF-8");
        }
    }

    private String extractText(String responseJson) throws Exception {
        JSONObject root = new JSONObject(responseJson);

        if (root.has("error")) {
            JSONObject error = root.optJSONObject("error");
            throw new IOException(error == null ? root.toString() : error.toString());
        }

        JSONArray candidates = root.optJSONArray("candidates");
        if (candidates == null || candidates.length() == 0) {
            return "";
        }

        StringBuilder sb = new StringBuilder();

        for (int c = 0; c < candidates.length(); c++) {
            JSONObject candidate = candidates.optJSONObject(c);
            if (candidate == null) continue;

            JSONObject content = candidate.optJSONObject("content");
            if (content == null) continue;

            JSONArray parts = content.optJSONArray("parts");
            if (parts == null) continue;

            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part != null && part.has("text")) {
                    sb.append(part.optString("text", ""));
                }
            }

            if (sb.length() > 0) break;
        }

        return sb.toString().trim();
    }

    private String sourceRule(String sourceName) {
        if ("mic".equals(sourceName)) {
            return "The audio source is the local phone microphone.";
        }
        return "The audio source is " + sourceName + ".";
    }

    private String languageRuleForOnePass() {
        if ("es".equals(cfg.answerLanguage)) {
            return "Answer in Spanish.";
        }
        if ("en".equals(cfg.answerLanguage)) {
            return "Answer in English.";
        }
        return "Answer in the same language as the speaker. Use Spanish if the speaker uses Spanish, otherwise English.";
    }

    private String languageRuleForTranscriptAnswer() {
        if ("es".equals(cfg.answerLanguage)) {
            return "Answer in Spanish.";
        }
        if ("en".equals(cfg.answerLanguage)) {
            return "Answer in English.";
        }
        return "Answer in the same language as the speaker. Use Spanish if the latest transcript is Spanish, otherwise English.";
    }

    private String modelBehaviorNotesRule() {
        String notes = cfg.modelBehaviorNotes == null ? "" : cfg.modelBehaviorNotes.trim();

        if (notes.isEmpty()) {
            return "";
        }

        return "Additional model behavior notes from the app user. Follow these notes unless they conflict "
                + "with safety, truthfulness, JSON output, or the required schema:\n"
                + notes
                + "\n\n";
    }

    private String disabledFollowerRule() {
        if (cfg.rhythmFollowEnabled) return "";
        return "Disabled follow-after rule:\n"
                + "- The call-and-response/follower feature is OFF.\n"
                + "- If the human merely says along with, shadows, or recites words "
                + "from the current/recent TTS answer and makes no separate request, "
                + "classify it as not_a_request (equivalent to silence).\n"
                + "- A genuinely unrelated question or instruction remains a request.\n"
                + "- Preserve two consecutive copies of a remembered phrase and "
                + "preserve exactly two human hesitation sounds such as \"emm, emm\"; "
                + "the app handles those explicit replay commands locally.\n\n";
    }

    private String selfReplyEchoRule() {
        if (!cfg.selfReplyEchoFilter) {
            return disabledFollowerRule();
        }

        String recent = cfg.selfReplyIgnoreText == null ? "" : cfg.selfReplyIgnoreText.trim();

        if (recent.isEmpty()) {
            return disabledFollowerRule();
        }

        return "Self-echo rule:\n"
                + "- Use acoustic loudspeaker evidence; text match alone never proves echo.\n"
                + "- Preserve deliberate HUMAN speech, especially two consecutive copies.\n"
                + "- Omit only identified speaker echo and keep overlapping/following human speech.\n"
                + "- If only speaker echo exists, set audio_event=\"echo\", transcript=\"\", "
                + "turn_type=\"not_a_request\", and items=[].\n"
                + "- Do not suppress an unrelated request merely because it occurs near TTS.\n"
                + "Recent TTS text (echo reference only):\n"
                + recent
                + "\n\n"
                + disabledFollowerRule();
    }

    private String selfReplyTranscribeRule() {
        if (!cfg.selfReplyEchoFilter) return disabledFollowerRule();
        String recent = cfg.selfReplyIgnoreText == null
                ? "" : cfg.selfReplyIgnoreText.trim();
        if (recent.isEmpty()) return disabledFollowerRule();
        return "Possible phone-speaker echo (use acoustic evidence, not text alone):\n"
                + "- Omit matching speech only when it is acoustically loudspeaker echo.\n"
                + "- Preserve deliberate human shadow speech in transcript; local code decides "
                + "whether disabled follow-after speech is silence.\n"
                + "- Preserve both copies of a phrase said twice; it can be a replay cue.\n"
                + "- Preserve exactly two human hesitation sounds such as \"emm, emm\" "
                + "(including obvious ASR spellings like \"um, um\").\n"
                + "- If only loudspeaker echo exists, return transcript=\"\", "
                + "audio_event=\"echo\", note=\"own_echo\".\n"
                + "Recent TTS text (reference only):\n" + recent + "\n\n";
    }

    private String buildTranscribePrompt(String sourceName) {
        return ""
                + "You will receive a short AUDIO clip.\n\n"
                + sourceRule(sourceName) + "\n\n"
                + selfReplyTranscribeRule()
                + "Task:\n"
                + "- Transcribe only intelligible HUMAN speech actually present.\n"
                + "- Classify audio_event as speech, silence, noise, echo, or unclear.\n"
                + "- Rustling, shuffling, handling/impact sounds, breath/cough alone, hum, "
                + "wind/static, and environmental hustle/bustle without intelligible directed "
                + "speech are noise: transcript=\"\", audio_event=\"noise\".\n"
                + "- Silence is transcript=\"\", audio_event=\"silence\".\n"
                + "- If both app echo/noise and a real user are present, keep only the user's words "
                + "and use audio_event=\"speech\".\n"
                + "- Preserve an exact human \"emm, emm\" (or obvious ASR spelling) as two tokens; "
                + "do not erase it as filler because it is a local repeat-last command.\n"
                + "- A single emm/um/hmm with no request is filler: return transcript=\"\", "
                + "audio_event=\"silence\".\n"
                + "- Do NOT answer, use outside context, label sounds as words, or guess missing words.\n"
                + "- Clear short topic words are speech, not noise.\n"
                + "- Return only compact JSON.\n\n"
                + "JSON shape:\n"
                + "{\"transcript\":\"...\",\"note\":\"\",\"audio_event\":\"speech\"}";
    }

    private String buildRhythmAttemptPrompt(
            String sourceName, String expectedPhrase) {
        String targetJson = JSONObject.quote(
                expectedPhrase == null ? "" : expectedPhrase.trim());
        return ""
                + "You will receive one short AUDIO turn while a voice assistant is in "
                + "pronunciation call-and-response mode.\n\n"
                + sourceRule(sourceName) + "\n\n"
                + "The assistant invited the human to imitate this exact natural phrase:\n"
                + targetJson + "\n\n"
                + "Transcription rules:\n"
                + "- Transcribe only HUMAN speech actually audible. Do not invent target words.\n"
                + "- Preserve partial attempts, additions, questions, commands, corrections, "
                + "duplicated words, and exactly two hesitation sounds such as \"emm, emm\".\n"
                + "- Ignore residual phone-speaker echo. Rustling/handling/hustle/bustle noise "
                + "without intelligible speech is unclear.\n\n"
                + "Routing rules:\n"
                + "- follow_attempt: human imitates all/part of target, no separate request.\n"
                + "- new_request: human speaks TO assistant with a question, instruction, topic "
                + "change, correction, constraint, or context follow-up.\n"
                + "- repeat_command: same meaningful phrase twice in succession, OR exactly "
                + "two human hesitation sounds \"emm, emm\". The app verifies locally.\n"
                + "- unclear: silence, noise, residual echo, or unintelligible audio.\n"
                + "- Shared target words alone do not make a request a follow_attempt.\n"
                + "- Do not answer. confidence is turn_type confidence from 0.0 to 1.0.\n"
                + "- Return compact JSON.\n\n"
                + "JSON shape:\n"
                + "{\"transcript\":\"...\",\"note\":\"\","
                + "\"turn_type\":\"follow_attempt\",\"confidence\":0.0}";
    }

    private String buildAnswerPrompt(
            String contextText, String sourceName, String transcript) {
        String transcriptJson =
                JSONObject.quote(transcript == null ? "" : transcript);
        return ""
                + "You are a conversational answer machine.\n\n"
                + selfReplyEchoRule()
                + modelBehaviorNotesRule()
                + "Latest HUMAN transcript from " + sourceName + ":\n"
                + transcriptJson + "\n\n"
                + "Recent context BEFORE this transcript:\n"
                + safe(contextText) + "\n\n"
                + "First classify the latest human turn:\n"
                + "- new_request: independently meaningful new topic/action/answer request.\n"
                + "- context_follow_up: meaning genuinely depends on recent context.\n"
                + "- not_a_request: filler, background speech, acknowledgement with no expected "
                + "response, quoted/shadowed recent answer with no request, or unclear input.\n\n"
                + "Critical distinctions:\n"
                + "- Short input or starting with and/also/now/y is not automatically a follow-up.\n"
                + "- A self-contained question/topic is new_request even if it shares prior words.\n"
                + "- 'and the price?', 'what about the second one?', 'make it shorter', and "
                + "'I meant Tuesday' are context_follow_up only when context supplies the referent.\n"
                + "- If a likely request is ambiguous, ask one short clarifying question.\n"
                + "- Replay is local: never answer or infer replay from one quoted phrase, a "
                + "doubled phrase, or \"emm, emm\". Such commands should already be intercepted.\n"
                + "- Pronunciation turns are routed elsewhere.\n\n"
                + "Math/fact rules:\n"
                + "- Use remembered equations only for a real context_follow_up and preserve signs.\n"
                + "- Do not invent obscure/private facts or live data. Qualify approximate prices.\n\n"
                + "Tasks:\n"
                + "1) Keep transcript unchanged.\n"
                + "2) Set audio_event=\"speech\" (this method receives an accepted text transcript).\n"
                + "3) Set turn_type.\n"
                + "4) Resolve context only for context_follow_up.\n"
                + "5) Return up to " + cfg.maxItems + " reply-worthy items.\n"
                + "6) Each q is resolved intent and each a is natural and <= "
                + cfg.maxAnswerWords + " words.\n"
                + "7) Use items=[] for not_a_request.\n\n"
                + languageRuleForTranscriptAnswer() + "\n\n"
                + "Return ONLY compact valid JSON. Required shape:\n"
                + "{\"transcript\":" + transcriptJson
                + ",\"note\":\"\",\"audio_event\":\"speech\","
                + "\"turn_type\":\"new_request\","
                + "\"items\":[{\"q\":\"resolved intent\",\"a\":\"natural reply\"}]}";
    }

    private String buildOnePassPrompt(
            String contextText, String sourceName) {
        return ""
                + "You will receive a short AUDIO clip from a live conversation.\n\n"
                + sourceRule(sourceName) + "\n\n"
                + selfReplyEchoRule()
                + modelBehaviorNotesRule()
                + "Transcribe intelligible HUMAN speech verbatim. Preserve both copies of a "
                + "phrase spoken twice and preserve exactly two human hesitation sounds such as "
                + "\"emm, emm\" (or obvious ASR spellings); the app handles replay locally.\n\n"
                + "Set audio_event:\n"
                + "- speech: intelligible human speech remains after removing echo/noise.\n"
                + "- silence: no speech or only a single filler/hesitation.\n"
                + "- noise: rustling, shuffling, handling/impact sounds, cough/breath alone, hum, "
                + "wind/static, or environmental hustle/bustle without intelligible speech.\n"
                + "- echo: only phone-speaker TTS.\n"
                + "- unclear: possible speech is unintelligible.\n"
                + "For silence/noise/echo/unclear: transcript=\"\", turn_type=\"not_a_request\", "
                + "items=[]. Never describe or answer the sound.\n\n"
                + "Classify a speech turn:\n"
                + "- new_request: independently meaningful request/question/command/topic/social turn.\n"
                + "- context_follow_up: meaning genuinely depends on recent context.\n"
                + "- not_a_request: filler, acknowledgement with no expected reply, or disabled-"
                + "follower shadow speech with no separate request.\n\n"
                + "Do not classify by timing/surface form alone. A self-contained topic is a new "
                + "request even if it shares words with a recent answer. Never infer replay from "
                + "one matching phrase. If a likely request is ambiguous, ask one short clarifier.\n\n"
                + "Tasks:\n"
                + "1) Transcribe verbatim and set audio_event/turn_type.\n"
                + "2) Resolve context only for context_follow_up.\n"
                + "3) Return up to " + cfg.maxItems + " reply-worthy items.\n"
                + "4) Each a is natural and <= " + cfg.maxAnswerWords + " words.\n"
                + "5) Use items=[] for not_a_request.\n\n"
                + languageRuleForOnePass() + "\n\n"
                + "Recent context BEFORE this audio:\n"
                + safe(contextText) + "\n\n"
                + "Return ONLY compact valid JSON. Required shape:\n"
                + "{\"transcript\":\"...\",\"note\":\"\","
                + "\"audio_event\":\"speech\",\"turn_type\":\"new_request\","
                + "\"items\":[{\"q\":\"resolved intent\",\"a\":\"natural reply\"}]}";
    }

    private String safe(String text) {
        return text == null ? "" : text;
    }

    private JSONObject answerSchema() throws JSONException {
        JSONObject itemProps = new JSONObject();
        itemProps.put("q", new JSONObject().put("type", "STRING"));
        itemProps.put("a", new JSONObject().put("type", "STRING"));

        JSONObject item = new JSONObject();
        item.put("type", "OBJECT");
        item.put("properties", itemProps);
        item.put("required", new JSONArray().put("q").put("a"));

        JSONObject items = new JSONObject();
        items.put("type", "ARRAY");
        items.put("items", item);

        JSONObject turnType = new JSONObject().put("type", "STRING");
        turnType.put("enum", new JSONArray()
                .put("new_request")
                .put("context_follow_up")
                .put("not_a_request"));
        JSONObject audioEvent = new JSONObject().put("type", "STRING");
        audioEvent.put("enum", new JSONArray()
                .put("speech").put("silence").put("noise")
                .put("echo").put("unclear"));

        JSONObject props = new JSONObject();
        props.put("transcript", new JSONObject().put("type", "STRING"));
        props.put("note", new JSONObject().put("type", "STRING"));
        props.put("audio_event", audioEvent);
        props.put("turn_type", turnType);
        props.put("items", items);

        JSONObject schema = new JSONObject();
        schema.put("type", "OBJECT");
        schema.put("properties", props);
        schema.put("required", new JSONArray()
                .put("transcript").put("note").put("audio_event")
                .put("turn_type").put("items"));
        return schema;
    }

    private JSONObject rhythmTurnSchema() throws JSONException {
        JSONObject turnType = new JSONObject().put("type", "STRING");
        turnType.put("enum", new JSONArray()
                .put("follow_attempt")
                .put("new_request")
                .put("repeat_command")
                .put("unclear"));

        JSONObject props = new JSONObject();
        props.put("transcript", new JSONObject().put("type", "STRING"));
        props.put("note", new JSONObject().put("type", "STRING"));
        props.put("turn_type", turnType);
        props.put("confidence", new JSONObject().put("type", "NUMBER"));

        JSONObject schema = new JSONObject();
        schema.put("type", "OBJECT");
        schema.put("properties", props);
        schema.put("required", new JSONArray()
                .put("transcript").put("note")
                .put("turn_type").put("confidence"));
        return schema;
    }

    private JSONObject transcriptSchema() throws JSONException {
        JSONObject audioEvent = new JSONObject().put("type", "STRING");
        audioEvent.put("enum", new JSONArray()
                .put("speech").put("silence").put("noise")
                .put("echo").put("unclear"));

        JSONObject props = new JSONObject();
        props.put("transcript", new JSONObject().put("type", "STRING"));
        props.put("note", new JSONObject().put("type", "STRING"));
        props.put("audio_event", audioEvent);

        JSONObject schema = new JSONObject();
        schema.put("type", "OBJECT");
        schema.put("properties", props);
        schema.put("required", new JSONArray()
                .put("transcript").put("note").put("audio_event"));

        return schema;
    }

    private static class HttpException extends IOException {
        final int code;
        final long retryAfterMs;
        HttpException(int code, String body, long retryAfterMs) {
            super("HTTP " + code + ": " + body);
            this.code = code;
            this.retryAfterMs = retryAfterMs;
        }
    }
}
