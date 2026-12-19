package org.schabi.newpipe.fragments.list.discover;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import java.util.function.Supplier;

import org.schabi.newpipe.R;
import org.schabi.newpipe.error.ErrorInfo;
import org.schabi.newpipe.error.UserAction;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.fragments.list.BaseListFragment;
import org.schabi.newpipe.util.ThemeHelper;

import java.util.ArrayList;
import java.util.List;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

/** "Khám phá" home page: a mix of for-you, topic discovery and worldwide trending videos. */
public class DiscoverFragment extends BaseListFragment<List<InfoItem>, List<InfoItem>> {
    private static final String CHIP_ALL = "__all";
    private static final String CHIP_FOR_YOU = "__for_you";
    private static final String CHIP_HOT = "__hot";

    private DiscoverEngine engine;
    private Disposable worker;
    private String selectedChip = CHIP_ALL;
    private final List<TextView> chipViews = new ArrayList<>();

    @Override
    public void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        engine = new DiscoverEngine(requireContext());
    }

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater,
                             @Nullable final ViewGroup container,
                             @Nullable final Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_kiosk, container, false);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (useAsFrontPage) {
            setTitle(getString(R.string.r_discover_title));
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (worker != null) {
            worker.dispose();
        }
        if (engine != null) {
            engine.shutdown();
        }
    }

    // ---------------------------------------------------------------------------------------
    // Header with topic chips
    // ---------------------------------------------------------------------------------------

    @Nullable
    @Override
    protected Supplier<View> getListHeaderSupplier() {
        return this::buildChipBar;
    }

    private View buildChipBar() {
        final Context ctx = requireContext();
        final HorizontalScrollView scroll = new HorizontalScrollView(ctx);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        final LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final int pad = dp(8);
        row.setPadding(pad, pad, pad, pad);
        scroll.addView(row);

        chipViews.clear();
        addChip(row, CHIP_ALL, "Tất cả");
        addChip(row, CHIP_FOR_YOU, "Dành cho bạn");
        addChip(row, CHIP_HOT, "Đang hot thế giới");
        for (final DiscoverTopics.Topic t : DiscoverTopics.ALL) {
            addChip(row, t.id, t.name);
        }
        refreshChips();
        return scroll;
    }

    private void addChip(final LinearLayout row, final String id, final String label) {
        final TextView chip = new TextView(requireContext());
        chip.setText(label);
        chip.setTag(id);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(dp(14), dp(6), dp(14), dp(6));
        final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(8));
        chip.setLayoutParams(lp);
        chip.setOnClickListener(v -> {
            if (!id.equals(selectedChip)) {
                selectedChip = id;
                refreshChips();
                engine.reset();
                startLoading(true);
            }
        });
        chipViews.add(chip);
        row.addView(chip);
    }

    private void refreshChips() {
        final Context ctx = requireContext();
        final int accent = ThemeHelper.resolveColorFromAttr(ctx, android.R.attr.colorAccent);
        final int text = ThemeHelper.resolveColorFromAttr(ctx, android.R.attr.textColorPrimary);
        for (final TextView chip : chipViews) {
            final boolean on = selectedChip.equals(chip.getTag());
            final GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(16));
            if (on) {
                bg.setColor(accent);
                chip.setTextColor(ContextCompat.getColor(ctx, android.R.color.white));
                chip.setTypeface(null, Typeface.BOLD);
            } else {
                bg.setColor(ColorStateList.valueOf(text).withAlpha(28));
                chip.setTextColor(text);
                chip.setTypeface(null, Typeface.NORMAL);
            }
            chip.setBackground(bg);
        }
    }

    private int dp(final int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ---------------------------------------------------------------------------------------
    // Loading
    // ---------------------------------------------------------------------------------------

    private Single<List<InfoItem>> nextBatch() {
        final DiscoverEngine.Mode mode;
        String topic = null;
        switch (selectedChip) {
            case CHIP_ALL:
                mode = DiscoverEngine.Mode.ALL;
                break;
            case CHIP_FOR_YOU:
                mode = DiscoverEngine.Mode.FOR_YOU;
                break;
            case CHIP_HOT:
                mode = DiscoverEngine.Mode.HOT;
                break;
            default:
                mode = DiscoverEngine.Mode.TOPIC;
                topic = selectedChip;
                break;
        }
        final String topicId = topic;
        return Single.fromCallable(() -> engine.nextBatch(mode, topicId))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread());
    }

    @Override
    protected void doInitialLoadLogic() {
        startLoading(false);
    }

    @Override
    protected void startLoading(final boolean forceLoad) {
        super.startLoading(forceLoad);
        showListFooter(false);
        infoListAdapter.clearStreamItemList();
        if (worker != null) {
            worker.dispose();
        }
        worker = nextBatch().subscribe(items -> {
            isLoading.set(false);
            handleResult(items);
        }, t -> showError(new ErrorInfo(t, UserAction.REQUESTED_KIOSK, "Discover")));
    }

    @Override
    public void handleResult(@NonNull final List<InfoItem> result) {
        super.handleResult(result);
        if (result.isEmpty()) {
            showEmptyState();
            return;
        }
        infoListAdapter.addInfoItemList(result);
        showListFooter(true);
    }

    private long lastMoreAt = 0;

    @Override
    protected void loadMoreItems() {
        // scrolling fast must not fire search after search at YouTube
        final long now = System.currentTimeMillis();
        if (now - lastMoreAt < 4000) {
            return;
        }
        lastMoreAt = now;
        isLoading.set(true);
        if (worker != null) {
            worker.dispose();
        }
        worker = nextBatch().subscribe(this::handleNextItems, t -> {
            isLoading.set(false);
            showSnackBarError(new ErrorInfo(t, UserAction.REQUESTED_KIOSK, "Discover more"));
        });
    }

    @Override
    public void handleNextItems(final List<InfoItem> result) {
        super.handleNextItems(result);
        infoListAdapter.addInfoItemList(result);
        showListFooter(true);
    }

    @Override
    protected boolean hasMoreItems() {
        return true;
    }
}
