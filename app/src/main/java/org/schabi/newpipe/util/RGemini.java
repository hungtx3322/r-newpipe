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

    /** after a quota error the free tier is left alone for a minute */
    private static volatile long blockedUntil = 0;
    /** set when the model refuses thinkingConfig, so later calls skip it */
    private static volatile boolean noThinkingConfig = false;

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

    /** Subtitle lines of one video, translated for a spoken voice-over. */
    public static List<String> translateSubtitles(@NonNull final Context context,
                                                  @NonNull final List<String> lines,
                                                  final String videoTitle) throws Exception {
        final String prompt = "Bạn là người dịch thuyết minh phim chuyên nghiệp. Dịch từng dòng "
                + "phụ đề trong mảng JSON dưới đây sang tiếng Việt tự nhiên như lời thuyết minh "
                + "trên TV: đúng ngữ cảnh, xưng hô hợp với nhân vật và tình huống (anh/em, "
                + "tao/mày, ông/cháu, mình/bạn...), giữ giọng điệu (đùa, mỉa mai, nghiêm túc), "
                + "câu gọn để đọc thành tiếng. Giữ nguyên tên riêng. Tên video: \""
                + videoTitle + "\". Trả về DUY NHẤT một mảng JSON gồm đúng " + lines.size()
                + " chuỗi theo đúng thứ tự, không gộp, không bỏ dòng.\n"
                + JsonWriter.string(toArray(lines));
        return call(context, prompt, lines.size());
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

    private static String body(final String prompt, final boolean noThinking) {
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
        if (noThinking) {
            // translation needs no reasoning; thinking made replies take over 30 s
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
        final String model = PreferenceManager.getDefaultSharedPreferences(context)
                .getString(K_MODEL, DEFAULT_MODEL).trim();
        final String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                + (model.isEmpty() ? DEFAULT_MODEL : model) + ":generateContent";
        String[] res = post(url, key(context), body(prompt, !noThinkingConfig));
        if (res[0].equals("400") && !noThinkingConfig && res[1].contains("hinking")) {
            noThinkingConfig = true;
            res = post(url, key(context), body(prompt, false));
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
        final String text = root.getArray("candidates").getObject(0).getObject("content")
                .getArray("parts").getObject(0).getString("text");
        final JsonArray arr = JsonParser.array().from(text);
        if (arr.size() != expected) {
            throw new IllegalStateException("Gemini returned " + arr.size() + " of " + expected);
        }
        final List<String> out = new ArrayList<>(expected);
        for (int i = 0; i < arr.size(); i++) {
            final String v = arr.getString(i);
            out.add(v == null ? "" : v.trim());
        }
        return out;
    }
}
