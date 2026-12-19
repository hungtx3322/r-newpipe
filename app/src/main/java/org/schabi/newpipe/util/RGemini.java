package org.schabi.newpipe.util;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonWriter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;

/**
 * Translation with Gemini using the user's own free AI Studio key. Callers fall back to Google
 * Translate / ML Kit whenever this throws (no key, quota hit, network...).
 */
public final class RGemini {
    public static final String K_KEY = "r_gemini_key";
    public static final String K_MODEL = "r_gemini_model";
    public static final String DEFAULT_MODEL = "gemini-flash-latest";
    private static final String FALLBACK_MODEL = "gemini-flash-lite-latest";

    /** after a quota error the free tier is left alone for a minute */
    private static volatile long blockedUntil = 0;
    /**
     * How thinking is switched off: 0 thinkingLevel "minimal" (Gemini 3), 1 thinkingBudget 0
     * (Gemini 2.5), 2 nothing. Moves on when the model refuses one.
     */
    private static volatile int thinkMode = 0;

    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .build();

    private RGemini() {
    }

    public static final String K_ENGINE = "r_translate_engine";
    public static final String GOOGLE = "google";
    public static final String GEMINI = "gemini";
    public static final String MIX = "mix";

    /** Which translations the user wants: only Google, only Gemini, or Gemini then Google. */
    public static String engine(@NonNull final Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context)
                .getString(K_ENGINE, MIX);
    }

    public static String engineLabel(@NonNull final Context context) {
        switch (engine(context)) {
            case GOOGLE: return "Google";
            case GEMINI: return "Gemini";
            default: return "Kết hợp";
        }
    }

    public static boolean hasKey(@NonNull final Context context) {
        return !key(context).isEmpty();
    }

    /** Whether to ask Gemini now. Only in "mix" a quota error pauses it for a minute. */
    public static boolean useGemini(@NonNull final Context context) {
        final String e = engine(context);
        return !GOOGLE.equals(e) && hasKey(context)
                && (GEMINI.equals(e) || System.currentTimeMillis() > blockedUntil);
    }

    /** In "Gemini" mode Google is never used, so the two are not mixed. */
    public static boolean googleAllowed(@NonNull final Context context) {
        return !GEMINI.equals(engine(context));
    }

    private static String key(final Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context)
                .getString(K_KEY, "").trim();
    }

    /** One block of subtitles plus the notes on how characters address each other. */
    public static final class SubtitleResult {
        public final List<String> lines;
        public final String notes;

        SubtitleResult(final List<String> lines, final String notes) {
            this.lines = lines;
            this.notes = notes;
        }
    }

    /**
     * Subtitle lines of one video, translated for a spoken voice-over. {@code notes} and
     * {@code previous} come from the block before, so forms of address stay the same across
     * blocks (a father and son must not turn into "bạn" halfway).
     */
    public static SubtitleResult translateSubtitles(@NonNull final Context context,
                                                    @NonNull final List<String> lines,
                                                    final String videoTitle,
                                                    final String notes,
                                                    final String previous) throws Exception {
        final StringBuilder p = new StringBuilder()
                .append("Bạn là người dịch thuyết minh phim chuyên nghiệp. Dịch từng dòng phụ đề "
                        + "trong mảng \"src\" sang tiếng Việt tự nhiên như lời thuyết minh trên "
                        + "TV, câu gọn để đọc thành tiếng, giữ giọng điệu (đùa, mỉa mai, nghiêm "
                        + "túc), giữ nguyên tên riêng.\n\n"
                        + "QUAN TRỌNG NHẤT là xưng hô:\n"
                        + "- Từ nội dung, đoán ai đang nói với ai và quan hệ của họ (cha mẹ - con, "
                        + "ông bà - cháu, anh chị - em, vợ chồng, người yêu, bạn bè, thầy - trò, "
                        + "sếp - nhân viên, kẻ thù, người lạ...), tuổi tác, giới tính.\n"
                        + "- Chọn cặp xưng hô hợp quan hệ: cha/bố - con, mẹ - con, ông - cháu, "
                        + "anh - em, chị - em, anh - em hoặc mình - em cho vợ chồng/người yêu, tao "
                        + "- mày khi bạn thân suồng sã hoặc cãi nhau, tôi - anh/chị/cô/ông với "
                        + "người lạ, ngài khi trang trọng.\n"
                        + "- TUYỆT ĐỐI không dùng \"bạn\" giữa người trong gia đình, vợ chồng, người "
                        + "yêu. Hạn chế \"bạn\" nói chung, chỉ dùng khi nói với khán giả hoặc "
                        + "người ngang hàng lịch sự.\n"
                        + "- Một cặp nhân vật đã chọn cách xưng hô thì GIỮ NGUYÊN suốt phim, trừ "
                        + "khi quan hệ thay đổi rõ ràng (ví dụ đang thân rồi cãi nhau).\n"
                        + "- \"I/you\" không có chủ ngữ rõ thì có thể lược bớt cho tự nhiên.\n\n")
                .append("Tên video: \"").append(videoTitle).append("\".\n");
        if (notes != null && !notes.isEmpty()) {
            p.append("Ghi chú xưng hô đã dùng ở các đoạn trước, phải tuân theo: ")
                    .append(notes).append("\n");
        }
        if (previous != null && !previous.isEmpty()) {
            p.append("Mấy câu ngay trước đoạn này (gốc => đã dịch), để nối mạch:\n")
                    .append(previous).append("\n");
        }
        p.append("\nTrả về DUY NHẤT một đối tượng JSON: {\"notes\": \"ghi chú ngắn các nhân vật, "
                + "quan hệ và cặp xưng hô đang dùng, gộp với ghi chú cũ, tối đa 600 ký tự\", "
                + "\"lines\": [mảng đúng ").append(lines.size())
                .append(" chuỗi, đúng thứ tự, không gộp, không bỏ dòng]}\n")
                .append(JsonWriter.string().object().value("src", toArray(lines)).end().done());
        final JsonObject o = JsonParser.object().from(generate(context, p.toString()));
        final JsonArray arr = o.getArray("lines");
        if (arr == null || arr.size() != lines.size()) {
            throw new IllegalStateException("Gemini returned "
                    + (arr == null ? 0 : arr.size()) + " of " + lines.size());
        }
        final String n = o.getString("notes", "");
        return new SubtitleResult(strings(arr), n == null ? "" : n.trim());
    }

    /** Titles and comments; an item already in Vietnamese comes back as "". */
    public static List<String> translateTexts(@NonNull final Context context,
                                              @NonNull final List<String> texts)
            throws Exception {
        final String prompt = "Dịch từng phần tử trong mảng JSON dưới đây (tiêu đề video, bình "
                + "luận YouTube) sang tiếng Việt tự nhiên, đúng ngữ cảnh, hiểu cả tiếng lóng. "
                + "Giữ nguyên tên riêng, tên kênh, hashtag. Phần tử nào đã là tiếng Việt thì "
                + "trả về chuỗi rỗng. Trả về DUY NHẤT một mảng JSON gồm đúng " + texts.size()
                + " chuỗi theo đúng thứ tự.\n" + JsonWriter.string(toArray(texts));
        return call(context, prompt, texts.size());
    }

    /** Sends a test request, returns the translation of "Hello, how are you?". */
    public static String test(@NonNull final Context context) throws Exception {
        blockedUntil = 0;
        return translateTexts(context, Collections.singletonList("Hello, how are you?")).get(0);
    }

    private static String body(final String prompt, final int mode) {
        final com.grack.nanojson.JsonStringWriter w = JsonWriter.string()
                .object()
                    .array("contents")
                        .object()
                            .array("parts")
                                .object().value("text", prompt).end()
                            .end()
                        .end()
                    .end()
                    .object("generationConfig")
                        .value("responseMimeType", "application/json")
                        .value("temperature", 0.3);
        // translation needs no reasoning; thinking made replies take 30-50 s
        if (mode == 0) {
            w.object("thinkingConfig").value("thinkingLevel", "minimal").end();
        } else if (mode == 1) {
            w.object("thinkingConfig").value("thinkingBudget", 0).end();
        }
        return w.end().end().done();
    }

    private static String[] post(final String url, final String key, final String body)
            throws Exception {
        final Request request = new Request.Builder().url(url)
                .header("x-goog-api-key", key)
                .post(RequestBody.create(body, JSON))
                .build();
        try (okhttp3.Response r = CLIENT.newCall(request).execute()) {
            return new String[]{String.valueOf(r.code()),
                    r.body() == null ? "" : r.body().string()};
        }
    }

    private static JsonArray toArray(final List<String> items) {
        final JsonArray a = new JsonArray();
        a.addAll(items);
        return a;
    }

    private static List<String> call(final Context context, final String prompt,
                                     final int expected) throws Exception {
        final JsonArray arr = JsonParser.array().from(generate(context, prompt));
        if (arr.size() != expected) {
            throw new IllegalStateException("Gemini returned " + arr.size() + " of " + expected);
        }
        return strings(arr);
    }

    private static List<String> strings(final JsonArray arr) {
        final List<String> out = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            final String v = arr.getString(i);
            out.add(v == null ? "" : v.trim());
        }
        return out;
    }

    /** Returns the model's text answer (JSON as asked in the prompt). */
    private static String generate(final Context context, final String prompt)
            throws Exception {
        final String chosen = PreferenceManager.getDefaultSharedPreferences(context)
                .getString(K_MODEL, DEFAULT_MODEL).trim();
        // "high demand" (503) and per-minute limits (429) pass quickly: wait and retry, then
        // try the lighter model, which has its own capacity and quota
        final String[] models = {chosen.isEmpty() ? DEFAULT_MODEL : chosen, FALLBACK_MODEL};
        final long[] waits = {0, 3000, 8000};
        String[] res = null;
        outer:
        for (final String model : models) {
            final String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                    + model + ":generateContent";
            for (final long wait : waits) {
                if (wait > 0) {
                    Thread.sleep(wait);
                }
                res = post(url, key(context), body(prompt, thinkMode));
                while (res[0].equals("400") && thinkMode < 2 && res[1].contains("hinking")) {
                    thinkMode++;
                    res = post(url, key(context), body(prompt, thinkMode));
                }
                if (!res[0].equals("503") && !res[0].equals("429")) {
                    break outer;
                }
                android.util.Log.w("RGemini", model + " busy: HTTP " + res[0]);
            }
        }
        final int code = Integer.parseInt(res[0]);
        if (code == 429 || code == 503) {
            blockedUntil = System.currentTimeMillis() + 60_000;
        }
        if (code != 200) {
            throw new IllegalStateException("Gemini HTTP " + code + ": "
                    + res[1].substring(0, Math.min(300, res[1].length())));
        }
        final JsonObject root = JsonParser.object().from(res[1]);
        return root.getArray("candidates").getObject(0).getObject("content")
                .getArray("parts").getObject(0).getString("text");
    }
}
