package com.example.answermachine;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayDeque;

public final class JsonUtils {
    private JsonUtils() {
    }

    public static JSONObject loadJsonMaybe(String raw) throws JSONException {
        if (raw == null) {
            return new JSONObject();
        }

        String cleaned = raw.trim();

        if (cleaned.isEmpty()) {
            return new JSONObject();
        }

        try {
            return new JSONObject(cleaned);
        } catch (JSONException ignored) {
        }

        cleaned = stripMarkdownFence(cleaned);

        try {
            return new JSONObject(cleaned);
        } catch (JSONException ignored) {
        }

        String obj = extractFirstJsonObject(cleaned);
        if (obj != null) {
            try {
                return new JSONObject(obj);
            } catch (JSONException ignored) {
            }
        }

        String repaired = tryCloseIncompleteJsonObject(cleaned);
        if (repaired != null) {
            try {
                return new JSONObject(repaired);
            } catch (JSONException ignored) {
            }
        }

        throw new JSONException("Could not parse JSON response: " + raw);
    }

    private static String stripMarkdownFence(String s) {
        String out = s.trim();

        if (out.startsWith("```")) {
            int firstNewline = out.indexOf('\n');
            if (firstNewline >= 0) {
                out = out.substring(firstNewline + 1);
            }
        }

        out = out.trim();

        if (out.endsWith("```")) {
            out = out.substring(0, out.length() - 3);
        }

        return out.trim();
    }

    private static String extractFirstJsonObject(String raw) {
        int start = raw.indexOf('{');
        if (start < 0) return null;

        int depth = 0;
        boolean inString = false;
        boolean escaping = false;

        for (int i = start; i < raw.length(); i++) {
            char ch = raw.charAt(i);

            if (inString) {
                if (escaping) {
                    escaping = false;
                } else if (ch == '\\') {
                    escaping = true;
                } else if (ch == '"') {
                    inString = false;
                }
            } else {
                if (ch == '"') {
                    inString = true;
                } else if (ch == '{') {
                    depth++;
                } else if (ch == '}') {
                    depth--;
                    if (depth == 0) {
                        return raw.substring(start, i + 1);
                    }
                }
            }
        }

        return null;
    }

    /**
     * Best-effort recovery for responses that are valid JSON except for missing final
     * closing brackets/braces due to truncation. It intentionally does not attempt
     * semantic repair; it only appends structural closers when the prefix is otherwise
     * parseable.
     */
    private static String tryCloseIncompleteJsonObject(String raw) {
        int start = raw.indexOf('{');
        if (start < 0) return null;

        String s = raw.substring(start).trim();
        ArrayDeque<Character> stack = new ArrayDeque<>();

        boolean inString = false;
        boolean escaping = false;

        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);

            if (inString) {
                if (escaping) {
                    escaping = false;
                } else if (ch == '\\') {
                    escaping = true;
                } else if (ch == '"') {
                    inString = false;
                }
            } else {
                if (ch == '"') {
                    inString = true;
                } else if (ch == '{') {
                    stack.addLast('}');
                } else if (ch == '[') {
                    stack.addLast(']');
                } else if (ch == '}' || ch == ']') {
                    if (stack.isEmpty() || stack.peekLast() != ch) {
                        return null;
                    }
                    stack.removeLast();
                }
            }
        }

        StringBuilder sb = new StringBuilder(s);

        if (inString) {
            sb.append('"');
        }

        while (!stack.isEmpty()) {
            sb.append(stack.removeLast());
        }

        return sb.toString();
    }
}
