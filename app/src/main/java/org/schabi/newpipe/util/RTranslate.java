package org.schabi.newpipe.util;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.LruCache;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonParser;

import org.schabi.newpipe.DownloaderImpl;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Vietnamese translation shown under titles and comments, the original text is never changed.
 * Uses Google Translate's free web endpoint (detects the language itself), results are cached.
 */
public final class RTranslate {
    public static final String PREF = "r_translate_ui";

    private static final Pattern VIETNAMESE = Pattern.compile(
            "[ăâđêôơưĂÂĐÊÔƠƯáàảãạắằẳẵặấầẩẫậéèẻẽẹếềểễệíìỉĩịóòỏõọốồổỗộớờởỡợúùủũụứừửữựýỳỷỹỵ]");
    private static final Pattern HAS_LETTERS = Pattern.compile("\\p{L}{2,}");
    /** "" means: nothing to show (already Vietnamese or failed) */
    private static final LruCache<String, String> CACHE = new LruCache<>(600);
    private static final Map<String, List<Consumer<String>>> PENDING = new HashMap<>();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** texts waiting to go to Gemini together in one request (free tier: few requests/min) */
    private static final List<String> BATCH = new ArrayList<>();
    private static final int BATCH_MAX = 15;
    private static Context app;
    private static final Runnable FLUSH = RTranslate::flushBatch;

    private RTranslate() {
    }

    public static boolean enabled(@NonNull final Context context) {
        app = context.getApplicationContext();
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF, true);
    }

    /** Sets {@code original} on the view and appends a translated line under it when ready. */
    public static void titleWithTranslation(@NonNull final TextView view,
                                            @Nullable final String original,
                                            final int maxLinesWithTranslation) {
        view.setText(original);
        view.setTag(original);
        if (original == null || !needsTranslation(view.getContext(), original)) {
            return;
        }
        translate(original, vi -> {
            if (vi.isEmpty() || !original.equals(view.getTag())) {
                return; // view was recycled for another item
            }
            final SpannableStringBuilder sb = new SpannableStringBuilder(original).append('\n');
            final int from = sb.length();
            sb.append(vi);
            sb.setSpan(new RelativeSizeSpan(0.85f), from, sb.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new StyleSpan(Typeface.ITALIC), from, sb.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new ForegroundColorSpan(view.getCurrentTextColor() & 0xB3FFFFFF),
                    from, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (view.getMaxLines() < maxLinesWithTranslation) {
                view.setMaxLines(maxLinesWithTranslation);
            }
            view.setText(sb);
        });
    }

    /** Shows the translation of {@code original} in a separate view, hidden when not needed. */
    public static void into(@NonNull final TextView target, @Nullable final String original) {
        target.setVisibility(View.GONE);
        target.setTag(original);
        if (original == null || !needsTranslation(target.getContext(), original)) {
            return;
        }
        translate(original, vi -> {
            if (!vi.isEmpty() && original.equals(target.getTag())) {
                target.setText(vi);
                target.setVisibility(View.VISIBLE);
            }
        });
    }

    private static boolean needsTranslation(final Context context, final String text) {
        return enabled(context) && HAS_LETTERS.matcher(text).find()
                && !VIETNAMESE.matcher(text).find();
    }

    private static void translate(final String text, final Consumer<String> onMain) {
        final String hit = CACHE.get(text);
        if (hit != null) {
            onMain.accept(hit);
            return;
        }
        synchronized (PENDING) {
            final List<Consumer<String>> waiting = PENDING.get(text);
            if (waiting != null) {
                waiting.add(onMain);
                return;
            }
            final List<Consumer<String>> list = new ArrayList<>();
            list.add(onMain);
            PENDING.put(text, list);
        }
        if (app != null && RGemini.useGemini(app)) {
            synchronized (BATCH) {
                BATCH.add(text);
                MAIN.removeCallbacks(FLUSH);
                // wait a moment so a whole screen of titles goes in one request
                MAIN.postDelayed(FLUSH, BATCH.size() >= BATCH_MAX ? 0 : 600);
            }
            return;
        }
        if (app != null && !RGemini.googleAllowed(app)) {
            finish(text, "", false); // Gemini only, but no key
            return;
        }
        POOL.execute(() -> complete(text, fetchOrEmpty(text)));
    }

    /** Called when the user switches between Google and Gemini. */
    public static void clear() {
        CACHE.evictAll();
    }

    private static void flushBatch() {
        final List<String> texts;
        synchronized (BATCH) {
            texts = new ArrayList<>(BATCH.subList(0, Math.min(BATCH_MAX, BATCH.size())));
            BATCH.subList(0, texts.size()).clear();
            if (!BATCH.isEmpty()) {
                MAIN.postDelayed(FLUSH, 600);
            }
        }
        if (texts.isEmpty()) {
            return;
        }
        POOL.execute(() -> {
            List<String> vi = null;
            try {
                vi = RGemini.translateTexts(app, texts);
            } catch (final Exception e) {
                android.util.Log.w("RTranslate", "Gemini failed, using Google Translate", e);
            }
            final boolean google = RGemini.googleAllowed(app);
            for (int i = 0; i < texts.size(); i++) {
                if (vi != null) {
                    complete(texts.get(i), vi.get(i));
                } else if (google) {
                    complete(texts.get(i), fetchOrEmpty(texts.get(i)));
                } else {
                    finish(texts.get(i), "", false); // not cached: Gemini is retried later
                }
            }
        });
    }

    private static String fetchOrEmpty(final String text) {
        try {
            return fetch(text);
        } catch (final Exception ignored) {
            return ""; // offline or rate limited: just show the original
        }
    }

    private static void complete(final String text, final String vi) {
        finish(text, vi, true);
    }

    private static void finish(final String text, final String vi, final boolean cache) {
        if (cache) {
            CACHE.put(text, vi);
        }
        final List<Consumer<String>> list;
        synchronized (PENDING) {
            list = PENDING.remove(text);
        }
        if (list != null) {
            MAIN.post(() -> {
                for (final Consumer<String> c : list) {
                    c.accept(vi);
                }
            });
        }
    }

    private static String fetch(final String text) throws Exception {
        final String q = text.length() > 1500 ? text.substring(0, 1500) : text;
        final String url = "https://translate.googleapis.com/translate_a/single?client=gtx"
                + "&sl=auto&tl=vi&dt=t&q=" + URLEncoder.encode(q, "UTF-8");
        final String body = DownloaderImpl.getInstance().get(url).responseBody();
        final JsonArray root = JsonParser.array().from(body);
        if ("vi".equals(root.getString(2))) {
            return "";
        }
        final StringBuilder out = new StringBuilder();
        final JsonArray parts = root.getArray(0);
        for (int i = 0; i < parts.size(); i++) {
            final String piece = parts.getArray(i).getString(0);
            if (piece != null) {
                out.append(piece);
            }
        }
        final String vi = out.toString().trim();
        return vi.equalsIgnoreCase(q.trim()) ? "" : vi;
    }
}
