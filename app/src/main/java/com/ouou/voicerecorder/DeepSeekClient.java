package com.ouou.voicerecorder;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Запросы к DeepSeek (https://api-docs.deepseek.com) через обычный HttpURLConnection.
 * Ключ передаётся только в заголовке Authorization и никуда не логируется.
 */
public final class DeepSeekClient {

    private static final String URL_CHAT = "https://api.deepseek.com/chat/completions";
    /** Актуальное имя модели по документации DeepSeek (ноябрь 2026). */
    public static final String MODEL = "deepseek-flash";

    /** Ошибка от сервера: неверный ключ, нет денег на счёте и т.п. Повторять без изменений бессмысленно. */
    public static class ApiException extends Exception {
        public final int code;

        ApiException(int code, String message) {
            super(message);
            this.code = code;
        }

        /** 429 и 5xx — временные проблемы сервера, можно повторить позже. */
        public boolean isTemporary() {
            return code == 429 || code >= 500;
        }
    }

    private DeepSeekClient() {
    }

    /** Крошечный запрос, чтобы проверить ключ. */
    public static void ping(String key) throws IOException, ApiException {
        try {
            JSONObject body = new JSONObject()
                    .put("model", MODEL)
                    .put("max_tokens", 1)
                    .put("messages", new JSONArray().put(message("user", "ping")));
            post(key, body);
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    /** Системная подсказка для краткого содержания (текст записи идёт отдельным сообщением). */
    public static String summaryPrompt(boolean truncated) {
        return "You summarize voice recordings. The user message is raw automatic speech "
                + "recognition output: it has no punctuation, words may be misrecognized"
                + (truncated ? ", and the middle part was cut out because the recording is long" : "")
                + ". Infer the intended meaning, fix obvious recognition errors in your wording, "
                + "and never invent facts that are not in the text. "
                + "Write in the same language as the transcript (Kazakh, Russian or English). "
                + "Reply with JSON only, in this exact form: "
                + "{\"title\": \"one-line title, at most 60 characters\", "
                + "\"summary\": \"a short plain summary of 1-3 sentences\"}";
    }

    /**
     * Краткое содержание расшифровки.
     * Возвращает JSON {"title": "...", "summary": "..."}.
     */
    public static JSONObject summarize(String key, String transcript, boolean truncated)
            throws IOException, ApiException {
        String system = summaryPrompt(truncated);
        try {
            JSONObject body = new JSONObject()
                    .put("model", MODEL)
                    .put("temperature", 0.3)
                    .put("max_tokens", 800)
                    .put("response_format", new JSONObject().put("type", "json_object"))
                    .put("messages", new JSONArray()
                            .put(message("system", system))
                            .put(message("user", transcript)));
            JSONObject response = post(key, body);
            String content = response.getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").getString("content");
            return new JSONObject(content);
        } catch (JSONException e) {
            throw new ApiException(0, "неожиданный ответ сервера");
        }
    }

    private static JSONObject message(String role, String content) throws JSONException {
        return new JSONObject().put("role", role).put("content", content);
    }

    private static JSONObject post(String key, JSONObject body) throws IOException, ApiException {
        HttpURLConnection con = (HttpURLConnection) new URL(URL_CHAT).openConnection();
        try {
            con.setRequestMethod("POST");
            con.setConnectTimeout(15000);
            con.setReadTimeout(90000);   // ответ модели может идти десятки секунд
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "application/json");
            con.setRequestProperty("Authorization", "Bearer " + key);
            try (OutputStream out = con.getOutputStream()) {
                out.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = con.getResponseCode();
            InputStream in = code < 400 ? con.getInputStream() : con.getErrorStream();
            String text = in != null ? readAll(in) : "";
            if (code != 200) throw new ApiException(code, describeError(code, text));
            return new JSONObject(text);
        } catch (JSONException e) {
            throw new ApiException(0, "неожиданный ответ сервера");
        } finally {
            con.disconnect();
        }
    }

    // Понятная причина по коду ответа (коды из документации DeepSeek)
    private static String describeError(int code, String body) {
        switch (code) {
            case 401:
                return "неверный ключ";
            case 402:
                return "на счёте DeepSeek нет средств";
            case 429:
                return "слишком много запросов";
            case 400:
            case 422:
                return "сервер не принял запрос";
            default:
                return code >= 500 ? "сервер DeepSeek недоступен" : "ошибка " + code;
        }
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        in.close();
        return out.toString("UTF-8");
    }
}
