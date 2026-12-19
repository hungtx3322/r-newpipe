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
    private static final java.util.Map<String, Integer> THINK_MODES =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static int modeFor(final String model) {
        final Integer m = THINK_MODES.get(model);
        return m == null ? 0 : m;
    }
    private static volatile long mainOutUntil = 0;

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

    /** Forms of address are what makes a Vietnamese voice-over sound right or wrong. */
    private static final String ADDRESS_RULES = "XƯNG HÔ LÀ ĐIỀU QUAN TRỌNG NHẤT. Làm theo:\n"
            + "A. XÁC ĐỊNH GIỚI TÍNH, không bao giờ mặc định là nam. Dựa vào: từ gọi trong câu "
            + "gốc (Mom/Mother/妈/엄마/お母さん = mẹ; Dad/爸/아빠/お父さん = bố; Grandma/奶奶/"
            + "外婆/할머니 = bà; sister/姐/妹/언니/누나 = chị/em gái; brother/哥/弟/형/오빠 = "
            + "anh/em trai; aunt/阿姨/姑/이모 = cô/dì; uncle/叔/伯/舅/삼촌 = chú/bác/cậu), đại từ "
            + "(she/her/她 = nữ, he/him/他 = nam), Mr/Mrs/Ms/Miss/先生/小姐/女士, tên riêng, sổ "
            + "nhân vật. Từ thân tộc trong câu gốc là căn cứ chắc chắn nhất: \"Mom\" luôn là "
            + "mẹ, không được thành bố/cha. Chưa rõ giới tính thì gọi bằng tên hoặc lược chủ "
            + "ngữ, đừng đoán.\n"
            + "B. XÁC ĐỊNH AI NÓI VỚI AI: dòng bắt đầu bằng \"-\" là người khác nói; câu hỏi "
            + "và câu đáp thường là hai người; người được gọi tên hay gọi bằng từ thân tộc ở "
            + "đầu/cuối câu là người nghe.\n"
            + "C. CHỌN CẶP XƯNG HÔ theo quan hệ (người nói xưng - gọi người nghe):\n"
            + "- Bố/mẹ với con: bố (ba, cha) - con, mẹ (má) - con; con xưng con, gọi bố/mẹ. "
            + "Bố mẹ chồng/vợ với dâu/rể: bố/mẹ - con.\n"
            + "- Ông bà với cháu: ông - cháu, bà - cháu (nội/ngoại như nhau).\n"
            + "- Anh chị em: anh/chị - em; em xưng em. Chinese 哥/姐/弟/妹, Korean 형/오빠/누나/"
            + "언니 cho biết chính xác ai lớn ai nhỏ, ai nam ai nữ.\n"
            + "- Họ hàng: chú/bác/cô/dì/cậu/mợ/thím - cháu (叔叔 chú, 伯伯 bác, 姑姑 cô, 阿姨 "
            + "dì hoặc cô, 舅舅 cậu).\n"
            + "- Vợ chồng, người yêu: anh - em (chồng/bạn trai xưng anh); vợ chồng già: ông - "
            + "bà hoặc mình; khi cãi nhau to có thể tôi - anh/cô.\n"
            + "- Bạn bè cùng tuổi: tớ - cậu (học sinh), mình - cậu/bạn, tao - mày (thân suồng "
            + "sã, giang hồ, côn đồ); nam lớn tuổi hơn chút: anh - em/chú em.\n"
            + "- Người lớn với trẻ em lạ: chú/cô/bác - cháu; trẻ em: cháu/con - chú/cô.\n"
            + "- Thầy cô với học trò: thầy/cô - em (các em); học trò: em - thầy/cô.\n"
            + "- Công việc: sếp với nhân viên trẻ: tôi/anh/chị - cậu/em/cô; nhân viên: em/tôi - "
            + "sếp/anh/chị/giám đốc. Cảnh sát với nghi phạm: tôi - anh/mày; với dân: tôi - "
            + "anh/chị/bác.\n"
            + "- Người lạ, lịch sự: tôi - anh/chị/cô/ông/bà/cậu theo tuổi và giới; phục vụ với "
            + "khách: em/tôi - anh/chị/quý khách.\n"
            + "- Thù địch, khinh miệt: tao - mày, ta - ngươi (cổ trang); kẻ ác nói về người "
            + "khác: hắn, thằng đó, con đó.\n"
            + "- Cổ trang, kiếm hiệp, cung đấu: trẫm - khanh/ái phi, thần/nô tài/nô tì - bệ "
            + "hạ/hoàng thượng/nương nương, bổn cung, ai gia; tại hạ - các hạ; sư phụ - đồ nhi; "
            + "sư huynh/sư tỷ - sư đệ/sư muội; huynh - đệ, tỷ - muội; công tử, cô nương, tiểu "
            + "thư, lão gia, phu nhân. Dùng tên Hán Việt cho phim Trung cổ trang.\n"
            + "- Tiếng Nhật: -san/-kun/-chan/senpai chuyển thành anh/chị/em/cậu/tiền bối hợp "
            + "quan hệ, không giữ hậu tố.\n"
            + "- Người dẫn, vlog, tin tức nói với khán giả: mình/tôi - các bạn/quý vị. Độc "
            + "thoại, tự sự: tôi.\n"
            + "D. NGÔI THỨ BA phải khớp giới và vai: anh ấy, cô ấy, ông ấy, bà ấy, cậu ấy, "
            + "thằng bé, con bé, nó (trẻ con hoặc khinh), hắn (kẻ xấu), họ.\n"
            + "E. NHẤT QUÁN: một cặp nhân vật đã xưng hô thế nào thì giữ nguyên suốt phim, "
            + "kể cả khi câu gốc chỉ là I/you; chỉ đổi khi quan hệ đổi rõ ràng (thân ↔ cãi "
            + "nhau, lạ ↔ quen). Tuyệt đối không dùng \"bạn\" giữa người trong gia đình, vợ "
            + "chồng, người yêu.\n"
            + "F. Giữ tên riêng (phim Trung: tên Hán Việt), có thể lược I/you khi tiếng Việt "
            + "tự nhiên hơn.\n\n";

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
                                                    final String description,
                                                    final String notes,
                                                    final String previous) throws Exception {
        final StringBuilder p = new StringBuilder()
                .append("Bạn là biên dịch viên thuyết minh phim chuyên nghiệp. Dịch từng dòng "
                        + "phụ đề trong mảng \"src\" sang tiếng Việt tự nhiên như lời thuyết minh "
                        + "trên TV: câu gọn, dễ đọc thành tiếng, giữ giọng điệu (đùa, mỉa mai, "
                        + "giận, nghiêm túc). Không viết ký hiệu (>>, <, >, ♪, *, #, [ ], ngoặc "
                        + "chú thích âm thanh): chỉ lời nói, vì câu sẽ được đọc thành tiếng. Dòng "
                        + "chỉ có tiếng động/nhạc thì trả về chuỗi rỗng.\n\n")
                .append(ADDRESS_RULES)
                .append("Tên video: \"").append(videoTitle).append("\".\n");
        if (description != null && !description.isEmpty()) {
            p.append("Mô tả video (để biết thể loại, nhân vật): ")
                    .append(description.length() > 600 ? description.substring(0, 600)
                            : description).append("\n");
        }
        if (notes != null && !notes.isEmpty()) {
            p.append("Ghi chú xưng hô đã dùng ở các đoạn trước, phải tuân theo: ")
                    .append(notes).append("\n");
        }
        if (previous != null && !previous.isEmpty()) {
            p.append("Mấy câu ngay trước đoạn này (gốc => đã dịch), để nối mạch:\n")
                    .append(previous).append("\n");
        }
        p.append("\nTrả về DUY NHẤT một đối tượng JSON: {\"notes\": \"sổ nhân vật cập nhật, gộp "
                + "với sổ cũ (giữ nguyên những gì đã chắc chắn, sửa nếu đoạn này cho thấy sai), "
                + "dạng: THỂ LOẠI: ...; NHÂN VẬT: Tên (nam/nữ, tuổi ước chừng, vai trò); "
                + "XƯNG HÔ: A→B: A xưng x, gọi B là y; ... Tối đa 1200 ký tự\", "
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

    /**
     * Reads the whole script once (input is cheap) and writes the character book: who is male
     * or female, who is whose mother, how each pair addresses each other. Every block is then
     * translated with it, so the first lines are already right.
     */
    public static String characterBook(@NonNull final Context context,
                                       @NonNull final List<String> lines,
                                       final String videoTitle,
                                       final String description) throws Exception {
        final StringBuilder script = new StringBuilder();
        for (int i = 0; i < lines.size() && script.length() < 60_000; i++) {
            script.append(lines.get(i).replace('\n', ' ')).append('\n');
        }
        final String prompt = "Bạn chuẩn bị thuyết minh tiếng Việt cho video dưới đây. Đọc "
                + "TOÀN BỘ phụ đề gốc rồi lập sổ nhân vật để dịch xưng hô cho đúng.\n\n"
                + ADDRESS_RULES
                + "Tên video: \"" + videoTitle + "\".\n"
                + (description == null || description.isEmpty() ? ""
                : "Mô tả: " + (description.length() > 600 ? description.substring(0, 600)
                : description) + "\n")
                + "\nTrả về DUY NHẤT JSON {\"notes\": \"THỂ LOẠI: ... (hiện đại/cổ trang/hoạt "
                + "hình/vlog/tin tức...); NHÂN VẬT: Tên (nam/nữ, tuổi ước chừng, vai trò, căn cứ "
                + "ngắn); XƯNG HÔ: A→B: A xưng x, gọi B là y; ... Tối đa 1500 ký tự\"}\n\n"
                + "PHỤ ĐỀ:\n" + script;
        final JsonObject o = JsonParser.object().from(generate(context, prompt));
        final String n = o.getString("notes", "");
        return n == null ? "" : n.trim();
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
        final String main = chosen.isEmpty() ? DEFAULT_MODEL : chosen;
        // the main model's free quota ran out a moment ago: go straight to the lite one
        final String[] models = System.currentTimeMillis() < mainOutUntil
                ? new String[]{FALLBACK_MODEL} : new String[]{main, FALLBACK_MODEL};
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
                int mode = modeFor(model);
                res = post(url, key(context), body(prompt, mode));
                // models differ in how thinking is switched off, and some answer a setting
                // they do not know with a bare "invalid argument": step down on any 400
                while (res[0].equals("400") && mode < 2) {
                    mode++;
                    res = post(url, key(context), body(prompt, mode));
                    if (!res[0].equals("400")) {
                        THINK_MODES.put(model, mode);
                    }
                }
                if (!res[0].equals("503") && !res[0].equals("429")) {
                    break outer;
                }
                android.util.Log.w("RGemini", model + " busy: HTTP " + res[0]);
                if (res[0].equals("429") && model.equals(main)) {
                    mainOutUntil = System.currentTimeMillis() + 15 * 60_000;
                    continue outer;
                }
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
