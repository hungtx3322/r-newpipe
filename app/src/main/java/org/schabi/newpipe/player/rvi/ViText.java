package org.schabi.newpipe.player.rvi;

import androidx.annotation.Nullable;

import java.util.regex.Pattern;

/** Removes subtitle markup and symbols that look odd on screen and sound odd when read. */
final class ViText {
    private static final Pattern TAGS = Pattern.compile("<[^>]*>|\\{[^}]*\\}");
    /** sound cues such as [Music], [Cười], ♪ lyrics ♪ are not spoken lines */
    private static final Pattern CUES = Pattern.compile("\\[[^\\]]*\\]|【[^】]*】|♪[^♪]*♪");
    /** speaker marks at the start: ">> ", "- ", "– ", "NAME: " stays (it may be speech) */
    private static final Pattern LEADING = Pattern.compile("^\\s*(>>+|<<+|[-–—]+)\\s*");
    private static final Pattern MID_SPEAKER = Pattern.compile("\\s(>>+|[-–—]{1,2})\\s");
    private static final Pattern SYMBOLS = Pattern.compile(
            "[<>«»♪♫♬♩#*_~^=|\\\\/@•●■□◆◇★☆→←↑↓…]+");
    private static final Pattern EMOJI = Pattern.compile("[\\p{So}\\p{Cs}\\x{FE0F}\\x{200D}]+");
    private static final Pattern PARENS = Pattern.compile("\\([^)]*\\)|（[^）]*）");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private ViText() {
    }

    /** For the screen and for translation. */
    @Nullable
    static String clean(@Nullable final String s) {
        if (s == null) {
            return null;
        }
        String t = TAGS.matcher(s).replaceAll(" ");
        t = CUES.matcher(t).replaceAll(" ");
        t = LEADING.matcher(t).replaceAll("");
        t = MID_SPEAKER.matcher(t).replaceAll(" ");
        t = t.replace("…", "...");
        t = SYMBOLS.matcher(t).replaceAll(" ");
        t = EMOJI.matcher(t).replaceAll(" ");
        return SPACES.matcher(t).replaceAll(" ").trim();
    }

    /** For the voice: also drops (laughs)-style notes. Empty means: nothing to say. */
    static String forSpeech(@Nullable final String s) {
        final String c = clean(s);
        if (c == null) {
            return "";
        }
        final String t = PARENS.matcher(c).replaceAll(" ").replace("\"", " ")
                .replace("“", " ").replace("”", " ");
        final String out = SPACES.matcher(t).replaceAll(" ").trim();
        // a line of only punctuation says nothing
        return out.matches("[\\p{P}\\s]*") ? "" : out;
    }
}
