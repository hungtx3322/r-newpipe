package org.schabi.newpipe.player.rvi;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import org.schabi.newpipe.player.notification.NotificationConstants;

import java.lang.ref.WeakReference;

/** Stops the player after a while or at the end of the current video. Lives across player UIs. */
public final class SleepTimer {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int[] MINUTES = {0, 15, 30, 45, 60, 90, -1};
    private static final String[] LABELS = {"Tắt hẹn giờ", "15 phút", "30 phút", "45 phút",
            "60 phút", "90 phút", "Hết video này"};

    private static long endAt = 0;
    private static boolean endOfVideo = false;
    private static Context app;
    private static WeakReference<TextView> label = new WeakReference<>(null);

    private static final Runnable FIRE = SleepTimer::fire;
    private static final Runnable REFRESH = new Runnable() {
        @Override
        public void run() {
            updateLabel();
            if (endAt > 0) {
                MAIN.postDelayed(this, 30_000);
            }
        }
    };

    private SleepTimer() {
    }

    public static void attach(@NonNull final TextView button) {
        app = button.getContext().getApplicationContext();
        label = new WeakReference<>(button);
        button.setOnClickListener(v -> ViDubManager.dialog(v.getContext())
                .setTitle("Hẹn giờ tắt")
                .setItems(LABELS, (d, w) -> set(MINUTES[w]))
                .show());
        updateLabel();
    }

    private static void set(final int minutes) {
        MAIN.removeCallbacks(FIRE);
        MAIN.removeCallbacks(REFRESH);
        endOfVideo = minutes < 0;
        endAt = minutes > 0 ? SystemClock.elapsedRealtime() + minutes * 60_000L : 0;
        if (endAt > 0) {
            MAIN.postDelayed(FIRE, minutes * 60_000L);
            MAIN.postDelayed(REFRESH, 30_000);
        }
        updateLabel();
        Toast.makeText(app, minutes == 0 ? "Đã tắt hẹn giờ"
                : minutes < 0 ? "Dừng khi hết video này"
                : "Dừng sau " + minutes + " phút", Toast.LENGTH_SHORT).show();
    }

    /** @return true once if the player should stop now that the current video ended */
    public static boolean consumeEndOfVideo() {
        if (!endOfVideo) {
            return false;
        }
        endOfVideo = false;
        updateLabel();
        return true;
    }

    private static void fire() {
        endAt = 0;
        updateLabel();
        if (app != null) {
            app.sendBroadcast(new Intent(NotificationConstants.ACTION_CLOSE)
                    .setPackage(app.getPackageName()));
        }
    }

    private static void updateLabel() {
        final TextView t = label.get();
        if (t == null) {
            return;
        }
        if (endOfVideo) {
            t.setText("hết");
        } else if (endAt > 0) {
            final long left = endAt - SystemClock.elapsedRealtime();
            t.setText(Math.max(1, (left + 59_999) / 60_000) + "'");
        } else {
            t.setText("");
        }
        t.setAlpha(endAt > 0 || endOfVideo ? 1f : 0.5f);
    }
}
