package org.schabi.newpipe.util;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;

import androidx.annotation.Nullable;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds a video link in copied text, e.g. "xem cái này https://youtu.be/abc nhé". */
public final class RLinks {
    private static final Pattern YOUTUBE = Pattern.compile(
            "https?://(?:[\\w-]+\\.)?(?:youtube\\.com|youtu\\.be|youtube-nocookie\\.com)/[^\\s<>\"]+",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ANY = Pattern.compile("https?://[^\\s<>\"]+",
            Pattern.CASE_INSENSITIVE);

    private RLinks() {
    }

    @Nullable
    public static String clipboardText(final Context context) {
        final ClipboardManager cm = (ClipboardManager)
                context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            return null;
        }
        try {
            final ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) {
                return null;
            }
            final CharSequence text = clip.getItemAt(0).coerceToText(context);
            return text == null ? null : text.toString();
        } catch (final SecurityException e) {
            return null; // Android only lets the focused app read the clipboard
        }
    }

    @Nullable
    public static String findYoutube(@Nullable final String text) {
        return find(YOUTUBE, text);
    }

    @Nullable
    public static String findAny(@Nullable final String text) {
        return find(ANY, text);
    }

    @Nullable
    private static String find(final Pattern p, @Nullable final String text) {
        if (text == null) {
            return null;
        }
        final Matcher m = p.matcher(text);
        return m.find() ? m.group() : null;
    }
}
