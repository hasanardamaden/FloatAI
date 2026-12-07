package com.floatai.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Minimal Gemini REST client (no external libraries). Call from a background thread. */
public class GeminiClient {

    private static final String BASE = "https://generativelanguage.googleapis.com/v1beta/";

    public static final String SYSTEM_PROMPT =
            "You are a study assistant shown in a small floating window on an e-ink tablet. "
          + "The user is reading or taking notes and may send screenshots of their screen. "
          + "Answer clearly and concisely. Use plain text only: no markdown symbols such as ** or #, "
          + "no LaTeX. Write math with plain Unicode (x², √, ∫, ≤, π, →). "
          + "Use short paragraphs and simple numbered steps when explaining.";

    /** One turn of the conversation. imageB64 may be null. */
    public static class Turn {
        public final String role; // "user" or "model"
        public final String text;
        public final String imageB64;
        public Turn(String role, String text, String imageB64) {
            this.role = role; this.text = text; this.imageB64 = imageB64;
        }
    }

    public static String generate(String apiKey, String model, List<Turn> history) throws Exception {
        JSONArray contents = new JSONArray();
        for (Turn t : history) {
            JSONArray parts = new JSONArray();
            if (t.imageB64 != null) {
                JSONObject inline = new JSONObject();
                inline.put("mime_type", "image/jpeg");
                inline.put("data", t.imageB64);
                parts.put(new JSONObject().put("inline_data", inline));
            }
            String text = (t.text == null || t.text.isEmpty()) ? "(see image)" : t.text;
            parts.put(new JSONObject().put("text", text));
            contents.put(new JSONObject().put("role", t.role).put("parts", parts));
        }
        JSONObject body = new JSONObject();
        body.put("contents", contents);
        body.put("systemInstruction", new JSONObject().put("parts",
                new JSONArray().put(new JSONObject().put("text", SYSTEM_PROMPT))));

        String url = BASE + "models/" + model + ":generateContent";
        JSONObject resp = new JSONObject(http("POST", url, apiKey, body.toString()));

        JSONArray cands = resp.optJSONArray("candidates");
        if (cands == null || cands.length() == 0) {
            JSONObject fb = resp.optJSONObject("promptFeedback");
            return "(No answer" + (fb != null ? ": " + fb.optString("blockReason", "") : "") + ")";
        }
        JSONObject content = cands.getJSONObject(0).optJSONObject("content");
        StringBuilder sb = new StringBuilder();
        if (content != null) {
            JSONArray parts = content.optJSONArray("parts");
            if (parts != null) {
                for (int i = 0; i < parts.length(); i++) {
                    JSONObject p = parts.getJSONObject(i);
                    if (p.optBoolean("thought", false)) continue;
                    sb.append(p.optString("text", ""));
                }
            }
        }
        String out = sb.toString().trim();
        if (out.isEmpty()) out = "(Empty answer: " + cands.getJSONObject(0).optString("finishReason", "?") + ")";
        return cleanup(out);
    }

    /** Lists model ids that support generateContent, e.g. "gemini-2.5-flash". */
    public static List<String> listModels(String apiKey) throws Exception {
        List<String> out = new ArrayList<>();
        String pageToken = null;
        do {
            String url = BASE + "models?pageSize=1000" + (pageToken != null ? "&pageToken=" + pageToken : "");
            JSONObject resp = new JSONObject(http("GET", url, apiKey, null));
            JSONArray models = resp.optJSONArray("models");
            if (models != null) {
                for (int i = 0; i < models.length(); i++) {
                    JSONObject m = models.getJSONObject(i);
                    JSONArray methods = m.optJSONArray("supportedGenerationMethods");
                    boolean ok = false;
                    if (methods != null) {
                        for (int j = 0; j < methods.length(); j++) {
                            if ("generateContent".equals(methods.optString(j))) { ok = true; break; }
                        }
                    }
                    String name = m.optString("name", "");
                    if (ok && name.startsWith("models/gemini")) out.add(name.substring("models/".length()));
                }
            }
            pageToken = resp.optString("nextPageToken", null);
            if (pageToken != null && pageToken.isEmpty()) pageToken = null;
        } while (pageToken != null);
        return out;
    }

    private static String http(String method, String url, String apiKey, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(20000);
        c.setReadTimeout(120000);
        c.setRequestProperty("x-goog-api-key", apiKey);
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream os = c.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }
        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String text = is == null ? "" : readAll(is);
        c.disconnect();
        if (code >= 400) {
            String msg = text;
            try {
                msg = new JSONObject(text).getJSONObject("error").optString("message", text);
            } catch (Exception ignored) { }
            throw new Exception("HTTP " + code + ": " + msg);
        }
        return text;
    }

    private static String readAll(InputStream is) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        is.close();
        return bos.toString("UTF-8");
    }

    /** Strip leftover markdown so text reads cleanly on e-ink. */
    static String cleanup(String s) {
        s = s.replace("**", "").replace("__", "");
        s = s.replaceAll("(?m)^#{1,6}\\s*", "");
        s = s.replaceAll("(?m)^\\s*[*-]\\s+", "• ");
        s = s.replace("`", "");
        return s;
    }
}
