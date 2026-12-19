package org.schabi.newpipe.player.rvi;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.Log;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.PreferenceManager;

import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.text.Cue;
import com.google.android.exoplayer2.ui.SubtitleView;

import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.SubtitlesStream;
import org.schabi.newpipe.player.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Vietnamese subtitles (ML Kit translation) and text-to-speech dubbing for one player.
 * Nothing runs while the mode is off; TTS is only started in dubbing mode.
 */
public final class ViDubManager {
    private static final String TAG = "ViDub";
    public static final int MODE_OFF = 0;
    public static final int MODE_SUBS = 1;
    public static final int MODE_DUB = 2;

    private static final String K_MODE = "r_vi_mode";
    private static final String K_ENGINE = "r_vi_engine";
    private static final String K_VOICE = "r_vi_voice";
    private static final String K_RATE = "r_vi_rate";
    /** Film sound level while dubbing, constant like a TV voice-over (no ducking per line). */
    private static final String K_BG = "r_vi_bg";
    private static final String K_VOICE_VOL = "r_vi_voice_vol";
    private static final long TICK_MS = 200;
    // Vietnamese TTS speaks roughly this many characters per second at rate 1.0
    private static final float CHARS_PER_SEC = 14f;

    private final Player player;
    private final Context context;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ViTranslator translator = new ViTranslator();
    /** Source text is only shown while waiting when it is English (readable for the user). */

    @Nullable
    private SubtitleView subtitleView;
    @Nullable
    private TextView button;
    @Nullable
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private String ttsEngine;

    private int mode;
    @Nullable
    private String videoId;
    private StreamInfo lastInfo;
    private volatile List<ViSegment> segments = Collections.emptyList();
    private volatile long lastPositionMs = 0;
    @Nullable
    private Future<?> job;
    private int shownIndex = -2;
    private int spokenIndex = -1;
    private boolean bgLowered = false;
    /** true while one line waits behind the one being spoken */
    private volatile boolean lineQueued = false;
    private boolean ticking = false;

    private ViDubManager(@NonNull final Player player) {
        this.player = player;
        this.context = player.getContext().getApplicationContext();
        this.prefs = PreferenceManager.getDefaultSharedPreferences(context);
        this.mode = prefs.getInt(K_MODE, MODE_OFF);
        translator.onDownloadStart = () ->
                toast("Đang tải gói dịch tiếng Việt lần đầu (~30MB), vui lòng chờ…");
    }

    @NonNull
    public static ViDubManager of(@NonNull final Player player) {
        if (player.rViManager == null) {
            player.rViManager = new ViDubManager(player);
        }
        return player.rViManager;
    }

    public boolean isActive() {
        return mode != MODE_OFF;
    }

    // ---------------------------------------------------------------------------------------
    // Views
    // ---------------------------------------------------------------------------------------

    public void attach(@NonNull final SubtitleView view, @NonNull final TextView modeButton) {
        subtitleView = view;
        button = modeButton;
        modeButton.setOnClickListener(v -> cycleMode());
        modeButton.setOnLongClickListener(v -> {
            showSettings(v.getContext());
            return true;
        });
        shownIndex = -2;
        updateButton();
        startTicking();
    }

    public void detach(@NonNull final SubtitleView view) {
        if (subtitleView == view) {
            subtitleView = null;
            button = null;
        }
    }

    private void updateButton() {
        if (button == null) {
            return;
        }
        button.setText(mode == MODE_DUB ? "VI ♪" : mode == MODE_SUBS ? "VI CC" : "VI");
        button.setAlpha(mode == MODE_OFF ? 0.5f : 1f);
    }

    private void cycleMode() {
        mode = (mode + 1) % 3;
        prefs.edit().putInt(K_MODE, mode).apply();
        updateButton();
        toast(mode == MODE_DUB ? "Phụ đề + lồng tiếng Việt"
                : mode == MODE_SUBS ? "Phụ đề tiếng Việt" : "Tắt tiếng Việt");
        if (mode != MODE_DUB) {
            stopSpeech();
            restoreFilmVolume();
        }
        if (mode == MODE_OFF) {
            showCue(null);
            if (tts != null) {
                tts.shutdown();
                tts = null;
                ttsReady = false;
            }
            return;
        }
        if (mode == MODE_DUB) {
            ensureTts();
            capResolutionForDub();
        }
        shownIndex = -2;
        spokenIndex = -1;
        if (segments.isEmpty()) {
            final StreamInfo info = player.getCurrentStreamInfo().orElse(null);
            if (info != null) {
                onStream(info);
            }
        }
        startTicking();
    }

    /** Decoding 720p+ and speaking at once is too much for a weak device. */
    private void capResolutionForDub() {
        final int height = player.getSelectedVideoStream()
                .map(org.schabi.newpipe.extractor.stream.VideoStream::getHeight).orElse(0);
        if (height > 480 && !player.popupPlayerSelected()) {
            player.setPlaybackQuality("480p");
            toast("Hạ xuống 480p để đọc giọng mượt hơn");
        }
    }

    // ---------------------------------------------------------------------------------------
    // Loading and translation
    // ---------------------------------------------------------------------------------------

    public void onStream(@NonNull final StreamInfo info) {
        lastInfo = info;
        if (info.getId().equals(videoId) && !segments.isEmpty()) {
            return;
        }
        videoId = info.getId();
        segments = Collections.emptyList();
        shownIndex = -2;
        spokenIndex = -1;
        showCue(null);
        if (job != null) {
            job.cancel(true);
        }
        if (mode == MODE_OFF) {
            return;
        }
        final String id = videoId;
        job = worker.submit(() -> load(info, id));
    }

    private void load(final StreamInfo info, final String id) {
        try {
            final List<ViSegment> cached = ViCache.read(context, id);
            if (cached != null) {
                segments = cached;
                return;
            }
            final SubtitlesStream stream = ViSubtitleLoader.pick(info);
            Log.i(TAG, "subtitle tracks=" + info.getSubtitles().size() + " picked="
                    + (stream == null ? "none" : stream.getLanguageTag()
                    + (stream.isAutoGenerated() ? " (auto)" : "")));
            if (stream == null) {
                toast("Video này không có phụ đề để dịch");
                return;
            }
            final String engine = org.schabi.newpipe.util.RGemini.engine(context);
            if (org.schabi.newpipe.util.RGemini.GEMINI.equals(engine)
                    && !org.schabi.newpipe.util.RGemini.hasKey(context)) {
                toast("Chưa có khóa Gemini. Ở màn hình chính bấm ⋮ → Dịch bằng AI (Gemini)");
                return;
            }
            final boolean gemini = org.schabi.newpipe.util.RGemini.useGemini(context);
            final ViSubtitleLoader.Track track = ViSubtitleLoader.load(stream, !gemini);
            Log.i(TAG, "segments=" + track.segments.size());
            if (track.segments.isEmpty()) {
                toast("Không đọc được phụ đề của video này");
                return;
            }
            if (!id.equals(videoId)) {
                return;
            }
            final boolean alreadyVi = track.language != null && track.language.startsWith("vi");
            if (alreadyVi) {
                for (final ViSegment s : track.segments) {
                    s.vi = s.source;
                }
                segments = track.segments;
                ViCache.write(context, id, track.segments);
                return;
            }
            segments = track.segments; // shows source text until translated
            if (gemini && translateWithGemini(track.segments, id, info.getName(),
                    info.getDescription() == null ? "" : info.getDescription().content())) {
                Log.i(TAG, "translated by Gemini");
                if (id.equals(videoId)) {
                    ViCache.write(context, id, track.segments);
                }
                return;
            }
            if (!org.schabi.newpipe.util.RGemini.googleAllowed(context)) {
                toast("Gemini chưa dịch được, thử lại sau hoặc chọn bản dịch Google");
                return;
            }
            if (!translator.prepare(track.language)) {
                toast("Không dịch được ngôn ngữ này");
                return;
            }
            Log.i(TAG, "translator ready for " + track.language);
            translateFromPosition(track.segments, id);
            Log.i(TAG, "translation finished");
            if (id.equals(videoId)) {
                ViCache.write(context, id, track.segments);
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (final Exception e) {
            Log.w(TAG, "Vietnamese subtitles failed", e);
            toast("Không tải được phụ đề tiếng Việt");
        }
    }

    /**
     * Gemini gets whole blocks of lines so it sees the context; the block being watched goes
     * first. Returns false on any failure, the remaining lines then go to ML Kit.
     */
    private boolean translateWithGemini(final List<ViSegment> list, final String id,
                                        final String title, final String description)
            throws InterruptedException {
        final int block = 80;
        String notes = "";
        String previous = "";
        // a short first request so the lines being watched come back quickly, then big
        // blocks in order (Gemini sees the story flow), then the part before the position
        int p = 0;
        while (p < list.size() && list.get(p).endMs < lastPositionMs) {
            p++;
        }
        final List<int[]> ranges = new java.util.ArrayList<>();
        final int firstEnd = Math.min(list.size(), p + 20);
        if (p < firstEnd) {
            ranges.add(new int[]{p, firstEnd});
        }
        for (int i = firstEnd; i < list.size(); i += block) {
            ranges.add(new int[]{i, Math.min(list.size(), i + block)});
        }
        for (int i = 0; i < p; i += block) {
            ranges.add(new int[]{i, Math.min(p, i + block)});
        }
        boolean bookDone = false;
        int failures = 0;
        for (int b = 0; b < ranges.size(); b++) {
            if (b == 1 && !bookDone) {
                // after the first lines are out, read the whole script for the character book
                bookDone = true;
                try {
                    final List<String> all = new java.util.ArrayList<>();
                    for (final ViSegment s : list) {
                        all.add(s.source);
                    }
                    final String book = org.schabi.newpipe.util.RGemini.characterBook(context,
                            all, title, description);
                    if (!book.isEmpty()) {
                        notes = book;
                        // the first lines were done without it: redo them at the end
                        ranges.add(ranges.get(0));
                    }
                    Log.i(TAG, "character book: " + book);
                } catch (final InterruptedException e) {
                    throw e;
                } catch (final Exception e) {
                    Log.w(TAG, "character book failed", e);
                }
            }
            final int[] range = ranges.get(b);
            final int from = range[0];
            if (!id.equals(videoId) || Thread.currentThread().isInterrupted()) {
                return false;
            }
            final List<ViSegment> part = list.subList(from, range[1]);
            final long t0 = System.currentTimeMillis();
            final List<String> src = new java.util.ArrayList<>();
            for (final ViSegment s : part) {
                src.add(s.source);
            }
            try {
                final org.schabi.newpipe.util.RGemini.SubtitleResult r =
                        org.schabi.newpipe.util.RGemini.translateSubtitles(context, src, title,
                                description, notes, previous);
                for (int i = 0; i < part.size(); i++) {
                    if (!r.lines.get(i).isEmpty()) {
                        part.get(i).vi = r.lines.get(i);
                    }
                }
                if (!r.notes.isEmpty()) {
                    notes = r.notes;
                }
                Log.i(TAG, "Gemini lines " + from + "-" + range[1] + " in "
                        + (System.currentTimeMillis() - t0) + " ms, notes: " + notes);
                final StringBuilder tail = new StringBuilder();
                for (int i = Math.max(0, part.size() - 6); i < part.size(); i++) {
                    tail.append(part.get(i).source).append(" => ")
                            .append(r.lines.get(i)).append('\n');
                }
                previous = tail.toString();
            } catch (final InterruptedException e) {
                throw e;
            } catch (final Exception e) {
                Log.w(TAG, "Gemini failed", e);
                if (org.schabi.newpipe.util.RGemini.googleAllowed(context)) {
                    return false; // "mix": the rest goes to Google
                }
                // "Gemini only": keep trying this block, Gemini is usually back within minutes
                if (++failures > 20) {
                    toast("Gemini vẫn lỗi, tạm dừng dịch. Chọn \"Kết hợp\" để dùng Google khi "
                            + "Gemini lỗi");
                    return false;
                }
                if (failures == 1) {
                    toast("Gemini đang quá tải, app sẽ tự thử lại…");
                }
                Thread.sleep(20_000);
                b--;
                continue;
            }
        }
        return true;
    }

    /** Translates what is about to be heard first, then the rest. */
    private void translateFromPosition(final List<ViSegment> list, final String id)
            throws Exception {
        int remaining = list.size();
        while (remaining > 0 && id.equals(videoId) && !Thread.currentThread().isInterrupted()) {
            final long pos = lastPositionMs;
            ViSegment next = null;
            for (final ViSegment s : list) {
                if (s.vi == null && s.endMs >= pos) {
                    next = s;
                    break;
                }
            }
            if (next == null) {
                for (final ViSegment s : list) {
                    if (s.vi == null) {
                        next = s;
                        break;
                    }
                }
            }
            if (next == null) {
                return;
            }
            next.vi = translator.translate(next.source);
            remaining--;
        }
    }

    // ---------------------------------------------------------------------------------------
    // Playback sync
    // ---------------------------------------------------------------------------------------

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (mode == MODE_OFF || (subtitleView == null && mode != MODE_DUB)) {
                ticking = false;
                return;
            }
            onTick();
            main.postDelayed(this, TICK_MS);
        }
    };

    private void startTicking() {
        if (!ticking && mode != MODE_OFF) {
            ticking = true;
            main.postDelayed(tick, TICK_MS);
        }
    }

    private void onTick() {
        final ExoPlayer exo = player.getExoPlayer();
        if (exo == null) {
            return;
        }
        final long pos = exo.getCurrentPosition();
        lastPositionMs = pos;
        final List<ViSegment> list = segments;
        final int idx = find(list, pos);
        final ViSegment seg = idx >= 0 ? list.get(idx) : null;
        // an untranslated line says so instead of showing the source, which looked like
        // the app was translating into English
        final String text = seg == null ? null
                : seg.vi != null ? ViText.clean(seg.vi) : "(đang dịch…)";

        if (idx != shownIndex) {
            showCue(text);
            shownIndex = idx;
            shownTranslated = seg == null || seg.vi != null;
        } else if (seg != null && !shownTranslated && seg.vi != null) {
            // translation arrived while this line was on screen
            showCue(ViText.clean(seg.vi));
            shownTranslated = true;
        }

        if (mode != MODE_DUB) {
            restoreFilmVolume();
            return;
        }
        lowerFilmVolume();
        if (!exo.isPlaying()) {
            stopSpeech();
            return;
        }
        if (seg != null && idx != spokenIndex && seg.vi != null && pos - seg.startMs < 1500) {
            spokenIndex = idx;
            speak(seg, list, idx);
        }
    }

    private boolean shownTranslated = false;

    private static int find(final List<ViSegment> list, final long pos) {
        int lo = 0;
        int hi = list.size() - 1;
        int found = -1;
        while (lo <= hi) {
            final int mid = (lo + hi) >>> 1;
            if (list.get(mid).startMs <= pos) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        if (found >= 0 && pos > list.get(found).endMs) {
            return -1;
        }
        return found;
    }

    private void showCue(@Nullable final String text) {
        if (subtitleView == null) {
            return;
        }
        if (text == null) {
            subtitleView.setCues(Collections.emptyList());
        } else {
            final List<Cue> cues = new ArrayList<>(1);
            cues.add(new Cue.Builder().setText(text).build());
            subtitleView.setCues(cues);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Text to speech
    // ---------------------------------------------------------------------------------------

    private void ensureTts() {
        final String engine = prefs.getString(K_ENGINE, "");
        if (tts != null && engine.equals(ttsEngine)) {
            return;
        }
        if (tts != null) {
            tts.shutdown();
        }
        ttsReady = false;
        ttsEngine = engine;
        final TextToSpeech.OnInitListener onInit = status -> {
            if (status != TextToSpeech.SUCCESS || tts == null) {
                toast("Không khởi động được bộ đọc");
                return;
            }
            tts.setLanguage(new Locale("vi", "VN"));
            final String voiceName = prefs.getString(K_VOICE, "");
            if (!voiceName.isEmpty() && tts.getVoices() != null) {
                for (final Voice v : tts.getVoices()) {
                    if (v.getName().equals(voiceName)) {
                        tts.setVoice(v);
                    }
                }
            }
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(final String utteranceId) {
                    lineQueued = false;
                }

                @Override
                public void onDone(final String utteranceId) {
                    if (utteranceId.startsWith("f")) {
                        main.post(() -> onBoostFileReady(utteranceId));
                    }
                }

                @Override
                public void onError(final String utteranceId) {
                    lineQueued = false;
                }
            });
            ttsReady = true;
        };
        tts = engine.isEmpty() ? new TextToSpeech(context, onInit)
                : new TextToSpeech(context, onInit, engine);
    }

    private void speak(final ViSegment seg, final List<ViSegment> list, final int idx) {
        if (tts == null) {
            ensureTts();
            return;
        }
        if (!ttsReady) {
            return;
        }
        final String say = ViText.forSpeech(seg.vi);
        if (say.isEmpty()) {
            return; // only a sound cue or symbols
        }
        final float base = prefs.getFloat(K_RATE, 1.1f);
        final long nextStart = idx + 1 < list.size() ? list.get(idx + 1).startMs : seg.endMs;
        final float available = Math.max(0.8f, (nextStart - seg.startMs) / 1000f);
        final float needed = say.length() / (CHARS_PER_SEC * base);
        // only a mild speed-up for long lines: big jumps in pace sound unnatural
        final float rate = base * Math.min(1.3f, Math.max(1f, needed / available));
        tts.setSpeechRate(rate);
        final Bundle params = new Bundle();
        final float voiceVolume = prefs.getFloat(K_VOICE_VOL, 1f);
        if (voiceVolume > 1f) {
            speakBoosted(say, params, idx);
            return;
        }
        params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, voiceVolume);
        // let the current line finish like a voice-over; cut it only if one is already waiting
        final int queueMode = tts.isSpeaking() && !lineQueued
                ? TextToSpeech.QUEUE_ADD : TextToSpeech.QUEUE_FLUSH;
        lineQueued = queueMode == TextToSpeech.QUEUE_ADD;
        tts.speak(say, queueMode, params, "s" + idx);
    }

    private void stopSpeech() {
        if (tts != null && ttsReady && tts.isSpeaking()) {
            tts.stop();
        }
        lineQueued = false;
        stopBoost();
    }

    // ---------------------------------------------------------------------------------------
    // Louder than 100%: Android caps TTS volume, so the line is rendered to a file and played
    // through our own MediaPlayer with a LoudnessEnhancer
    // ---------------------------------------------------------------------------------------

    @Nullable
    private android.media.MediaPlayer boostPlayer;
    @Nullable
    private android.media.audiofx.LoudnessEnhancer boostFx;
    @Nullable
    private java.io.File boostQueued;
    private String boostWanted = "";

    private java.io.File boostFile(final String utteranceId) {
        final java.io.File dir = new java.io.File(context.getCacheDir(), "r_vi_tts");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return new java.io.File(dir, utteranceId + ".wav");
    }

    private void speakBoosted(final String text, final Bundle params, final int idx) {
        final String id = "f" + idx;
        boostWanted = id;
        tts.synthesizeToFile(text, params, boostFile(id), id);
    }

    private void onBoostFileReady(final String utteranceId) {
        if (!utteranceId.equals(boostWanted)) {
            //noinspection ResultOfMethodCallIgnored
            boostFile(utteranceId).delete(); // a newer line replaced it
            return;
        }
        final java.io.File file = boostFile(utteranceId);
        if (boostPlayer != null && boostPlayer.isPlaying()) {
            if (boostQueued == null) {
                boostQueued = file; // let the current line finish
                return;
            }
            stopBoost(); // already one waiting: we are behind, jump to the newest line
        }
        playBoost(file);
    }

    private void playBoost(final java.io.File file) {
        releaseBoostPlayer();
        try {
            final android.media.MediaPlayer mp = new android.media.MediaPlayer();
            mp.setDataSource(file.getAbsolutePath());
            mp.prepare();
            final float vol = prefs.getFloat(K_VOICE_VOL, 1f);
            try {
                boostFx = new android.media.audiofx.LoudnessEnhancer(mp.getAudioSessionId());
                // gain in millibels: 200% amplitude = +6 dB = 602 mB
                boostFx.setTargetGain((int) Math.round(2000 * Math.log10(vol)));
                boostFx.setEnabled(true);
            } catch (final RuntimeException e) {
                boostFx = null; // effect unavailable on this device: play at 100%
            }
            mp.setOnCompletionListener(done -> {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                final java.io.File next = boostQueued;
                boostQueued = null;
                if (next != null) {
                    playBoost(next);
                } else {
                    releaseBoostPlayer();
                }
            });
            boostPlayer = mp;
            mp.start();
        } catch (final Exception e) {
            Log.w(TAG, "boosted voice failed", e);
            releaseBoostPlayer();
        }
    }

    private void stopBoost() {
        boostWanted = "";
        boostQueued = null;
        releaseBoostPlayer();
    }

    private void releaseBoostPlayer() {
        if (boostFx != null) {
            boostFx.release();
            boostFx = null;
        }
        if (boostPlayer != null) {
            try {
                boostPlayer.stop();
            } catch (final IllegalStateException ignored) {
                // not started yet
            }
            boostPlayer.release();
            boostPlayer = null;
        }
    }

    private void lowerFilmVolume() {
        final ExoPlayer exo = player.getExoPlayer();
        final float target = prefs.getFloat(K_BG, 0.8f);
        if (exo != null && (!bgLowered || exo.getVolume() != target)) {
            exo.setVolume(target);
            bgLowered = true;
        }
    }

    private void restoreFilmVolume() {
        final ExoPlayer exo = player.getExoPlayer();
        if (exo != null && bgLowered) {
            exo.setVolume(1f);
        }
        bgLowered = false;
    }

    // ---------------------------------------------------------------------------------------
    // Settings
    // ---------------------------------------------------------------------------------------

    /** Lets the user pick Google, Gemini or both; the current video is translated again. */
    public void chooseEngine(@NonNull final Context ui, @NonNull final TextView engineButton) {
        final String[] values = {org.schabi.newpipe.util.RGemini.GOOGLE,
                org.schabi.newpipe.util.RGemini.GEMINI, org.schabi.newpipe.util.RGemini.MIX};
        final String[] names = {
                "Google Dịch: nhanh, không cần khóa",
                "Gemini AI: dịch hay hơn, cần khóa Gemini",
                "Kết hợp: dùng Gemini, lỗi hoặc hết lượt thì dùng Google"};
        final int checked = java.util.Arrays.asList(values)
                .indexOf(org.schabi.newpipe.util.RGemini.engine(context));
        dialog(ui).setTitle("Bản dịch (phụ đề, lồng tiếng, tiêu đề, bình luận)")
                .setSingleChoiceItems(names, checked, (d, which) -> {
                    d.dismiss();
                    if (which == checked) {
                        return;
                    }
                    if (which == 1 && !org.schabi.newpipe.util.RGemini.hasKey(context)) {
                        toast("Chưa có khóa Gemini. Ở màn hình chính bấm ⋮ → Dịch bằng AI "
                                + "(Gemini) để lấy khóa trước");
                        return;
                    }
                    PreferenceManager.getDefaultSharedPreferences(context).edit()
                            .putString(org.schabi.newpipe.util.RGemini.K_ENGINE, values[which])
                            .apply();
                    org.schabi.newpipe.util.RTranslate.clear();
                    engineButton.setText(engineButtonText(context));
                    if (lastInfo != null) {
                        stopSpeech();
                        videoId = null;
                        onStream(lastInfo);
                    }
                })
                .setNegativeButton("Đóng", null)
                .show();
    }

    public static String engineButtonText(@NonNull final Context c) {
        return "Dịch: " + org.schabi.newpipe.util.RGemini.engineLabel(c);
    }

    /** In the popup player there is no activity window, so dialogs go on the overlay layer. */
    static AlertDialog.Builder dialog(final Context ui) {
        Context c = ui;
        while (c instanceof android.content.ContextWrapper && !(c instanceof android.app.Activity)) {
            c = ((android.content.ContextWrapper) c).getBaseContext();
        }
        if (c instanceof android.app.Activity) {
            return new AlertDialog.Builder(ui);
        }
        return new OverlayBuilder(new android.view.ContextThemeWrapper(ui,
                androidx.appcompat.R.style.Theme_AppCompat_DayNight_Dialog_Alert));
    }

    private static final class OverlayBuilder extends AlertDialog.Builder {
        OverlayBuilder(final Context c) {
            super(c);
        }

        @Override
        public AlertDialog show() {
            final AlertDialog d = create();
            if (d.getWindow() != null) {
                d.getWindow().setType(android.os.Build.VERSION.SDK_INT >= 26
                        ? android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : android.view.WindowManager.LayoutParams.TYPE_PHONE);
            }
            d.show();
            return d;
        }
    }

    private void showSettings(final Context ui) {
        final String[] items = {
                "Bộ đọc giọng",
                "Giọng đọc",
                "Tốc độ đọc: " + prefs.getFloat(K_RATE, 1.1f) + "x",
                "Âm lượng: phim " + Math.round(prefs.getFloat(K_BG, 0.8f) * 100) + "%, giọng "
                        + Math.round(prefs.getFloat(K_VOICE_VOL, 1f) * 100) + "%",
                "Xóa các bản dịch đã lưu"
        };
        dialog(ui)
                .setTitle("Tiếng Việt")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            chooseEngine(ui);
                            break;
                        case 1:
                            chooseVoice(ui);
                            break;
                        case 2:
                            chooseFloat(ui, K_RATE, "Tốc độ đọc",
                                    new float[]{0.8f, 1f, 1.1f, 1.25f, 1.5f, 1.75f, 2f}, "x");
                            break;
                        case 3:
                            showVolumeSliders(ui);
                            break;
                        default:
                            final java.io.File dir = new java.io.File(context.getCacheDir(),
                                    "r_vi");
                            final java.io.File[] files = dir.listFiles();
                            if (files != null) {
                                for (final java.io.File f : files) {
                                    //noinspection ResultOfMethodCallIgnored
                                    f.delete();
                                }
                            }
                            toast("Đã xóa");
                            break;
                    }
                })
                .show();
    }

    /** Two sliders, applied while dragging so the mix can be judged by ear. */
    private void showVolumeSliders(final Context ui) {
        final float density = ui.getResources().getDisplayMetrics().density;
        final android.widget.LinearLayout box = new android.widget.LinearLayout(ui);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        final int pad = (int) (20 * density);
        box.setPadding(pad, pad / 2, pad, 0);
        addSlider(box, "Tiếng phim", K_BG, 0.8f, 100, v -> {
            final ExoPlayer exo = player.getExoPlayer();
            if (exo != null && mode == MODE_DUB) {
                exo.setVolume(v);
                bgLowered = true;
            }
        });
        addSlider(box, "Giọng đọc", K_VOICE_VOL, 1f, 200, v -> { });
        dialog(ui).setTitle("Âm lượng").setView(box).setPositiveButton("Xong", null).show();
    }

    private void addSlider(final android.widget.LinearLayout box, final String name,
                           final String key, final float def, final int max,
                           final java.util.function.Consumer<Float> onChange) {
        final Context c = box.getContext();
        final TextView label = new TextView(c);
        final android.widget.SeekBar bar = new android.widget.SeekBar(c);
        bar.setMax(max);
        final int start = Math.round(prefs.getFloat(key, def) * 100);
        bar.setProgress(start);
        label.setText(name + ": " + start + "%");
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(final android.widget.SeekBar b, final int value,
                                          final boolean fromUser) {
                label.setText(name + ": " + value + "%");
                prefs.edit().putFloat(key, value / 100f).apply();
                onChange.accept(value / 100f);
            }

            @Override
            public void onStartTrackingTouch(final android.widget.SeekBar b) {
            }

            @Override
            public void onStopTrackingTouch(final android.widget.SeekBar b) {
            }
        });
        box.addView(label);
        box.addView(bar);
    }

    private void chooseFloat(final Context ui, final String key, final String title,
                             final float[] values, final String unit) {
        final String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) {
            labels[i] = "%".equals(unit) ? Math.round(values[i] * 100) + "%" : values[i] + "x";
        }
        dialog(ui).setTitle(title).setItems(labels, (d, w) ->
                prefs.edit().putFloat(key, values[w]).apply()).show();
    }

    private void chooseEngine(final Context ui) {
        final TextToSpeech probe = tts != null ? tts : new TextToSpeech(context, s -> { });
        final List<TextToSpeech.EngineInfo> engines = probe.getEngines();
        final String[] labels = new String[engines.size() + 1];
        labels[0] = "Mặc định của máy";
        for (int i = 0; i < engines.size(); i++) {
            labels[i + 1] = engines.get(i).label;
        }
        dialog(ui).setTitle("Bộ đọc giọng").setItems(labels, (d, w) -> {
            prefs.edit().putString(K_ENGINE, w == 0 ? "" : engines.get(w - 1).name)
                    .putString(K_VOICE, "").apply();
            if (tts != null) {
                tts.shutdown();
                tts = null;
            }
            if (mode == MODE_DUB) {
                ensureTts();
            }
        }).show();
        if (probe != tts) {
            probe.shutdown();
        }
    }

    private void chooseVoice(final Context ui) {
        if (tts == null || !ttsReady || tts.getVoices() == null) {
            ensureTts();
            toast("Bật chế độ lồng tiếng (VI ♪) rồi chọn giọng");
            return;
        }
        final List<Voice> voices = new ArrayList<>();
        for (final Voice v : tts.getVoices()) {
            if ("vi".equals(v.getLocale().getLanguage())) {
                voices.add(v);
            }
        }
        if (voices.isEmpty()) {
            toast("Bộ đọc này chưa có giọng tiếng Việt");
            return;
        }
        final String[] labels = new String[voices.size()];
        for (int i = 0; i < voices.size(); i++) {
            final Voice v = voices.get(i);
            labels[i] = v.getName() + (v.isNetworkConnectionRequired() ? " (cần mạng)" : "");
        }
        dialog(ui).setTitle("Giọng đọc").setItems(labels, (d, w) -> {
            prefs.edit().putString(K_VOICE, voices.get(w).getName()).apply();
            tts.setVoice(voices.get(w));
            tts.speak("Xin chào, đây là giọng đọc tiếng Việt.", TextToSpeech.QUEUE_FLUSH,
                    null, "preview");
        }).show();
    }

    // ---------------------------------------------------------------------------------------

    private void toast(final String msg) {
        main.post(() -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show());
    }

    public void release() {
        main.removeCallbacks(tick);
        ticking = false;
        if (job != null) {
            job.cancel(true);
        }
        worker.shutdownNow();
        translator.close();
        restoreFilmVolume();
        stopBoost();
        if (tts != null) {
            tts.shutdown();
            tts = null;
        }
        subtitleView = null;
        button = null;
    }
}
