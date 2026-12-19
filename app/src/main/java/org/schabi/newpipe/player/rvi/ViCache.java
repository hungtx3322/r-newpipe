package org.schabi.newpipe.player.rvi;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Stores finished translations per video so watching again costs nothing. */
final class ViCache {
    private static final int MAX_FILES = 200;

    private ViCache() {
    }

    private static File dir(final Context context) {
        final File d = new File(context.getCacheDir(), "r_vi");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    private static File file(final Context context, final String videoId) {
        return new File(dir(context), videoId.replaceAll("[^A-Za-z0-9_-]", "_") + "."
                + org.schabi.newpipe.util.RGemini.engine(context) + ".v2.tsv");
    }

    @Nullable
    static List<ViSegment> read(@NonNull final Context context, @NonNull final String videoId) {
        final File f = file(context, videoId);
        if (!f.exists()) {
            return null;
        }
        final List<ViSegment> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                final String[] p = line.split("\t", 4);
                if (p.length == 4) {
                    final ViSegment s = new ViSegment(Long.parseLong(p[0]), Long.parseLong(p[1]),
                            p[2]);
                    s.vi = p[3];
                    out.add(s);
                }
            }
        } catch (final Exception e) {
            return null;
        }
        return out.isEmpty() ? null : out;
    }

    static void write(@NonNull final Context context, @NonNull final String videoId,
                      @NonNull final List<ViSegment> segments) {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(file(context, videoId)),
                StandardCharsets.UTF_8)) {
            for (final ViSegment s : segments) {
                w.write(s.startMs + "\t" + s.endMs + "\t" + clean(s.source) + "\t"
                        + clean(s.vi == null ? s.source : s.vi) + "\n");
            }
        } catch (final Exception ignored) {
            return;
        }
        trim(context);
    }

    private static String clean(final String s) {
        return s.replace('\t', ' ').replace('\n', ' ');
    }

    private static void trim(final Context context) {
        final File[] files = dir(context).listFiles();
        if (files == null || files.length <= MAX_FILES) {
            return;
        }
        java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (int i = 0; i < files.length - MAX_FILES; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }
}
