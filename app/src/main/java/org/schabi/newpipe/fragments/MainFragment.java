package org.schabi.newpipe.fragments;

import static android.widget.RelativeLayout.ABOVE;
import static android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM;
import static android.widget.RelativeLayout.ALIGN_PARENT_TOP;
import static android.widget.RelativeLayout.BELOW;
import static com.google.android.material.tabs.TabLayout.INDICATOR_GRAVITY_BOTTOM;
import static com.google.android.material.tabs.TabLayout.INDICATOR_GRAVITY_TOP;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RelativeLayout;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentStatePagerAdapterMenuWorkaround;
import androidx.preference.PreferenceManager;
import androidx.viewpager.widget.ViewPager;

import com.google.android.material.tabs.TabLayout;

import org.schabi.newpipe.BaseFragment;
import org.schabi.newpipe.R;
import org.schabi.newpipe.databinding.FragmentMainBinding;
import org.schabi.newpipe.error.ErrorInfo;
import org.schabi.newpipe.error.ErrorUtil;
import org.schabi.newpipe.error.UserAction;
import org.schabi.newpipe.local.playlist.LocalPlaylistFragment;
import org.schabi.newpipe.settings.tabs.Tab;
import org.schabi.newpipe.settings.tabs.TabsManager;
import org.schabi.newpipe.util.NavigationHelper;
import org.schabi.newpipe.util.ServiceHelper;
import org.schabi.newpipe.util.ThemeHelper;
import org.schabi.newpipe.views.ScrollableTabLayout;

import java.util.ArrayList;
import java.util.List;

public class MainFragment extends BaseFragment implements TabLayout.OnTabSelectedListener {
    private FragmentMainBinding binding;
    private SelectedTabsPagerAdapter pagerAdapter;

    private final List<Tab> tabsList = new ArrayList<>();
    private TabsManager tabsManager;

    private boolean hasTabsChanged = false;

    private SharedPreferences prefs;
    private boolean youtubeRestrictedModeEnabled;
    private String youtubeRestrictedModeEnabledKey;
    private boolean mainTabsPositionBottom;
    private String mainTabsPositionKey;

    /*//////////////////////////////////////////////////////////////////////////
    // Fragment's LifeCycle
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);
        tabsManager = TabsManager.getManager(activity);
        tabsManager.setSavedTabsListener(() -> {
            if (DEBUG) {
                Log.d(TAG, "TabsManager.SavedTabsChangeListener: "
                        + "onTabsChanged called, isResumed = " + isResumed());
            }
            if (isResumed()) {
                setupTabs();
            } else {
                hasTabsChanged = true;
            }
        });

        prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        youtubeRestrictedModeEnabledKey = getString(R.string.youtube_restricted_mode_enabled);
        youtubeRestrictedModeEnabled = prefs.getBoolean(youtubeRestrictedModeEnabledKey, false);
        mainTabsPositionKey = getString(R.string.main_tabs_position_key);
        mainTabsPositionBottom = prefs.getBoolean(mainTabsPositionKey, false);
    }

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater,
                             @Nullable final ViewGroup container,
                             @Nullable final Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_main, container, false);
    }

    @Override
    protected void initViews(final View rootView, final Bundle savedInstanceState) {
        super.initViews(rootView, savedInstanceState);

        binding = FragmentMainBinding.bind(rootView);

        binding.mainTabLayout.setupWithViewPager(binding.pager);
        binding.mainTabLayout.addOnTabSelectedListener(this);

        setupTabs();
        updateTabLayoutPosition();
    }

    @Override
    public void onResume() {
        super.onResume();

        final boolean newYoutubeRestrictedModeEnabled =
                prefs.getBoolean(youtubeRestrictedModeEnabledKey, false);
        if (youtubeRestrictedModeEnabled != newYoutubeRestrictedModeEnabled || hasTabsChanged) {
            youtubeRestrictedModeEnabled = newYoutubeRestrictedModeEnabled;
            setupTabs();
        }

        final boolean newMainTabsPosition = prefs.getBoolean(mainTabsPositionKey, false);
        if (mainTabsPositionBottom != newMainTabsPosition) {
            mainTabsPositionBottom = newMainTabsPosition;
            updateTabLayoutPosition();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        tabsManager.unsetSavedTabsListener();
        if (binding != null) {
            binding.pager.setAdapter(null);
            binding = null;
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Menu
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void onCreateOptionsMenu(@NonNull final Menu menu,
                                    @NonNull final MenuInflater inflater) {
        super.onCreateOptionsMenu(menu, inflater);
        if (DEBUG) {
            Log.d(TAG, "onCreateOptionsMenu() called with: "
                    + "menu = [" + menu + "], inflater = [" + inflater + "]");
        }
        inflater.inflate(R.menu.menu_main_fragment, menu);
        final MenuItem translate = menu.findItem(R.id.action_r_translate);
        if (translate != null) {
            translate.setChecked(org.schabi.newpipe.util.RTranslate.enabled(requireContext()));
        }

        final ActionBar supportActionBar = activity.getSupportActionBar();
        if (supportActionBar != null) {
            supportActionBar.setDisplayHomeAsUpEnabled(false);
        }
    }

    @Override
    public boolean onOptionsItemSelected(final MenuItem item) {
        if (item.getItemId() == R.id.action_r_report) {
            final String body = "**Mô tả lỗi / góp ý:**\n\n\n"
                    + "**Các bước để gặp lỗi:**\n1. \n\n"
                    + "_Kéo thả hoặc bấm vào khung này để đính kèm ảnh chụp màn hình, video, file._"
                    + "\n\n---\n"
                    + "* Phiên bản: " + org.schabi.newpipe.BuildConfig.VERSION_NAME + "\n"
                    + "* Máy: " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL
                    + ", Android " + android.os.Build.VERSION.RELEASE + "\n";
            org.schabi.newpipe.util.external_communication.ShareUtils.openUrlInApp(
                    requireContext(),
                    org.schabi.newpipe.error.ErrorActivity.newIssueUrl("[Góp ý] ", body));
            return true;
        }
        if (item.getItemId() == R.id.action_r_send_log) {
            shareOwnLog();
            return true;
        }
        if (item.getItemId() == R.id.action_r_not_bot) {
            // NewPipe's captcha page: a real YouTube page in a WebView, its cookies are then
            // sent with every YouTube request, so the app looks like that browser session
            new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                    .setTitle("Xác nhận không phải bot")
                    .setMessage("Khi YouTube báo \"Sign in to confirm you're not a bot\":\n\n"
                            + "1. Bấm \"Mở YouTube\". Trang YouTube thật sẽ mở trong app.\n"
                            + "2. Chờ trang tải xong. Nếu có bảng cookie thì bấm Chấp nhận. Nếu "
                            + "có ô \"Tôi không phải là người máy\" thì làm theo.\n"
                            + "3. Bấm mở một video bất kỳ, để chạy khoảng 10 giây.\n"
                            + "4. Bấm dấu ✓ ở góc trên bên phải để lưu.\n\n"
                            + "Không cần đăng nhập. Nếu vẫn bị chặn thì YouTube đang chặn theo "
                            + "mạng, cần đợi hoặc đổi mạng (ví dụ phát 4G từ điện thoại).")
                    .setPositiveButton("Mở YouTube", (d, w) -> {
                        final android.content.Intent i = new android.content.Intent(
                                requireContext(), org.schabi.newpipe.error.ReCaptchaActivity.class);
                        i.putExtra(org.schabi.newpipe.error.ReCaptchaActivity.RECAPTCHA_URL_EXTRA,
                                "https://m.youtube.com/");
                        startActivity(i);
                    })
                    .setNegativeButton("Hủy", null)
                    .show();
            return true;
        }
        if (item.getItemId() == R.id.action_r_gemini) {
            showGeminiSettings();
            return true;
        }
        if (item.getItemId() == R.id.action_r_translate) {
            final boolean on = !item.isChecked();
            item.setChecked(on);
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext())
                    .edit().putBoolean(org.schabi.newpipe.util.RTranslate.PREF, on).apply();
            android.widget.Toast.makeText(requireContext(), on
                    ? "Sẽ dịch tiêu đề và bình luận sang tiếng Việt"
                    : "Đã tắt dịch tiêu đề và bình luận", android.widget.Toast.LENGTH_SHORT).show();
            return true;
        }
        if (item.getItemId() == R.id.action_r_open_link) {
            final android.content.Context ctx = requireContext();
            final android.widget.EditText input = new android.widget.EditText(ctx);
            input.setHint("Dán link YouTube vào đây");
            input.setSingleLine(true);
            final String copied = org.schabi.newpipe.util.RLinks.findAny(
                    org.schabi.newpipe.util.RLinks.clipboardText(ctx));
            if (copied != null) {
                input.setText(copied);
                input.selectAll();
            }
            final int pad = (int) (20 * ctx.getResources().getDisplayMetrics().density);
            final android.widget.FrameLayout box = new android.widget.FrameLayout(ctx);
            box.setPadding(pad, pad / 2, pad, 0);
            box.addView(input);
            new androidx.appcompat.app.AlertDialog.Builder(ctx)
                    .setTitle("Mở link")
                    .setView(box)
                    .setPositiveButton("Mở", (d, w) -> {
                        final String url = org.schabi.newpipe.util.RLinks.findAny(
                                input.getText().toString());
                        if (url == null) {
                            android.widget.Toast.makeText(ctx, "Không thấy link trong ô",
                                    android.widget.Toast.LENGTH_SHORT).show();
                        } else {
                            NavigationHelper.openRouterActivity(ctx, url);
                        }
                    })
                    .setNegativeButton("Hủy", null)
                    .show();
            return true;
        }
        if (item.getItemId() == R.id.action_r_check_update) {
            android.widget.Toast.makeText(requireContext(), R.string.r_checking_update,
                    android.widget.Toast.LENGTH_SHORT).show();
            org.schabi.newpipe.NewVersionWorker
                    .enqueueNewVersionCheckingWork(requireContext(), true);
            return true;
        }
        if (item.getItemId() == R.id.action_search) {
            try {
                NavigationHelper.openSearchFragment(getFM(),
                        ServiceHelper.getSelectedServiceId(activity), "");
            } catch (final Exception e) {
                ErrorUtil.showUiErrorSnackbar(this, "Opening search fragment", e);
            }
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Tabs
    //////////////////////////////////////////////////////////////////////////*/

    private void setupTabs() {
        tabsList.clear();
        tabsList.addAll(tabsManager.getTabs());

        if (pagerAdapter == null || !pagerAdapter.sameTabs(tabsList)) {
            pagerAdapter = new SelectedTabsPagerAdapter(requireContext(),
                    getChildFragmentManager(), tabsList);
        }

        binding.pager.setAdapter(null);
        binding.pager.setAdapter(pagerAdapter);

        updateTabsIconAndDescription();
        updateTitleForTab(binding.pager.getCurrentItem());

        hasTabsChanged = false;
    }

    private void updateTabsIconAndDescription() {
        for (int i = 0; i < tabsList.size(); i++) {
            final TabLayout.Tab tabToSet = binding.mainTabLayout.getTabAt(i);
            if (tabToSet != null) {
                final Tab tab = tabsList.get(i);
                tabToSet.setIcon(tab.getTabIconRes(requireContext()));
                tabToSet.setContentDescription(tab.getTabName(requireContext()));
            }
        }
    }

    private void updateTitleForTab(final int tabPosition) {
        setTitle(tabsList.get(tabPosition).getTabName(requireContext()));
    }

    public void commitPlaylistTabs() {
        pagerAdapter.getLocalPlaylistFragments()
                .stream()
                .forEach(LocalPlaylistFragment::saveImmediate);
    }

    private void updateTabLayoutPosition() {
        final ScrollableTabLayout tabLayout = binding.mainTabLayout;
        final ViewPager viewPager = binding.pager;
        final boolean bottom = mainTabsPositionBottom;

        // change layout params to make the tab layout appear either at the top or at the bottom
        final var tabParams = (RelativeLayout.LayoutParams) tabLayout.getLayoutParams();
        final var pagerParams = (RelativeLayout.LayoutParams) viewPager.getLayoutParams();

        tabParams.removeRule(bottom ? ALIGN_PARENT_TOP : ALIGN_PARENT_BOTTOM);
        tabParams.addRule(bottom ? ALIGN_PARENT_BOTTOM : ALIGN_PARENT_TOP);
        pagerParams.removeRule(bottom ? BELOW : ABOVE);
        pagerParams.addRule(bottom ? ABOVE : BELOW, R.id.main_tab_layout);
        tabLayout.setSelectedTabIndicatorGravity(
                bottom ? INDICATOR_GRAVITY_TOP : INDICATOR_GRAVITY_BOTTOM);

        tabLayout.setLayoutParams(tabParams);
        viewPager.setLayoutParams(pagerParams);

        // change the background and icon color of the tab layout:
        // service-colored at the top, app-background-colored at the bottom
        tabLayout.setBackgroundColor(ThemeHelper.resolveColorFromAttr(requireContext(),
                bottom ? android.R.attr.windowBackground : R.attr.colorPrimary));

        @ColorInt final int iconColor = bottom
                ? ThemeHelper.resolveColorFromAttr(requireContext(), android.R.attr.colorAccent)
                : Color.WHITE;
        tabLayout.setTabRippleColor(ColorStateList.valueOf(iconColor).withAlpha(32));
        tabLayout.setTabIconTint(ColorStateList.valueOf(iconColor));
        tabLayout.setSelectedTabIndicatorColor(iconColor);
    }

    @Override
    public void onTabSelected(final TabLayout.Tab selectedTab) {
        if (DEBUG) {
            Log.d(TAG, "onTabSelected() called with: selectedTab = [" + selectedTab + "]");
        }
        updateTitleForTab(selectedTab.getPosition());
    }

    @Override
    public void onTabUnselected(final TabLayout.Tab tab) { }

    @Override
    public void onTabReselected(final TabLayout.Tab tab) {
        if (DEBUG) {
            Log.d(TAG, "onTabReselected() called with: tab = [" + tab + "]");
        }
        updateTitleForTab(tab.getPosition());
    }

    public static final class SelectedTabsPagerAdapter
            extends FragmentStatePagerAdapterMenuWorkaround {
        private final Context context;
        private final List<Tab> internalTabsList;
        /**
         * Keep reference to LocalPlaylistFragments, because their data can be modified by the user
         * during runtime and changes are not committed immediately. However, in some cases,
         * the changes need to be committed immediately by calling
         * {@link LocalPlaylistFragment#saveImmediate()}.
         * The fragments are removed when {@link LocalPlaylistFragment#onDestroy()} is called.
         */
        private final List<LocalPlaylistFragment> localPlaylistFragments = new ArrayList<>();

        private SelectedTabsPagerAdapter(final Context context,
                                         final FragmentManager fragmentManager,
                                         final List<Tab> tabsList) {
            super(fragmentManager, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT);
            this.context = context;
            this.internalTabsList = new ArrayList<>(tabsList);
        }

        @NonNull
        @Override
        public Fragment getItem(final int position) {
            final Tab tab = internalTabsList.get(position);

            final Fragment fragment;
            try {
                fragment = tab.getFragment(context);
            } catch (final Throwable t) {
                return new BlankFragment(new ErrorInfo(t, UserAction.GETTING_MAIN_SCREEN_TAB,
                        "Tab " + tab.getClass().getSimpleName() + ":" + tab.getTabName(context)));
            }

            if (fragment instanceof BaseFragment) {
                ((BaseFragment) fragment).useAsFrontPage(true);
            }

            if (fragment instanceof LocalPlaylistFragment) {
                localPlaylistFragments.add((LocalPlaylistFragment) fragment);
            }

            return fragment;
        }

        public List<LocalPlaylistFragment> getLocalPlaylistFragments() {
            return localPlaylistFragments;
        }

        @Override
        public int getItemPosition(@NonNull final Object object) {
            // Causes adapter to reload all Fragments when
            // notifyDataSetChanged is called
            return POSITION_NONE;
        }

        @Override
        public int getCount() {
            return internalTabsList.size();
        }

        public boolean sameTabs(final List<Tab> tabsToCompare) {
            return internalTabsList.equals(tabsToCompare);
        }
    }

    /**
     * Without a USB cable there is no adb: the app reads its own log (allowed for its own
     * process), keeps the useful lines and hands them to the share sheet (Zalo, Gmail...).
     */
    private void shareOwnLog() {
        final android.content.Context ctx = requireContext();
        new Thread(() -> {
            final StringBuilder out = new StringBuilder("R-NewPipe "
                    + org.schabi.newpipe.BuildConfig.VERSION_NAME + "\n");
            try {
                final Process p = Runtime.getRuntime().exec(new String[]{"logcat", "-d",
                        "-v", "time", "--pid=" + android.os.Process.myPid()});
                final java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.InputStreamReader(p.getInputStream()));
                final java.util.ArrayDeque<String> keep = new java.util.ArrayDeque<>();
                int stack = 0;
                String line;
                while ((line = r.readLine()) != null) {
                    final boolean interesting = line.matches(".*(RNet|ViDub|RGemini|RTranslate"
                            + "|Player|ErrorActivity|Exception|Error|PoToken|DiscoverEngine).*");
                    final boolean frame = line.contains("\tat ");
                    if (frame) {
                        if (stack++ < 4) {
                            keep.add(line);
                        }
                        continue;
                    }
                    stack = 0;
                    if (interesting) {
                        keep.add(line);
                    }
                    while (keep.size() > 600) {
                        keep.removeFirst();
                    }
                }
                for (final String l : keep) {
                    out.append(l.replaceAll("AQ\\.[A-Za-z0-9_-]{10,}", "AQ.<key>")
                            .replaceAll("AIza[A-Za-z0-9_-]{10,}", "AIza<key>")).append('\n');
                }
            } catch (final Exception e) {
                out.append("cannot read log: ").append(e);
            }
            final String text = out.toString();
            // GitHub's "new issue" link only takes ~6 KB: put the newest lines in it, the full
            // log goes to the clipboard so it can be pasted into the issue too
            final String[] all = text.split("\n");
            final StringBuilder tail = new StringBuilder();
            for (int i = all.length - 1; i > 0; i--) {
                if (android.net.Uri.encode(tail.toString()).length()
                        + android.net.Uri.encode(all[i]).length() > 5500) {
                    break;
                }
                tail.insert(0, all[i] + "\n");
            }
            final String body = all[0] + "\n(Log đầy đủ đã được sao chép: bấm giữ vào đây rồi "
                    + "Dán nếu cần)\n\n```\n" + tail + "```\n";
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                final android.content.ClipboardManager cm = (android.content.ClipboardManager)
                        ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("log", text));
                }
                android.widget.Toast.makeText(ctx, "Trang GitHub sẽ mở, bấm \"Create\" / "
                        + "\"Submit new issue\" để gửi", android.widget.Toast.LENGTH_LONG).show();
                startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(org.schabi.newpipe.error.ErrorActivity
                                .newIssueUrl("Log " + org.schabi.newpipe.BuildConfig
                                        .VERSION_NAME, body))));
            });
        }).start();
    }

    /** The user's own free AI Studio key; without it Google Translate / ML Kit are used. */
    private void showGeminiSettings() {
        final android.content.Context ctx = requireContext();
        final android.content.SharedPreferences prefs =
                androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx);
        final float d = ctx.getResources().getDisplayMetrics().density;
        final android.widget.LinearLayout box = new android.widget.LinearLayout(ctx);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setPadding((int) (20 * d), (int) (8 * d), (int) (20 * d), 0);
        final android.widget.TextView help = new android.widget.TextView(ctx);
        help.setText("Gemini là AI của Google, dịch hay hơn Google Dịch (hiểu ngữ cảnh, xưng "
                + "hô). Miễn phí, chỉ cần tài khoản Google. Làm 1 lần là xong:\n\n"
                + "1. Bấm nút \"Lấy khóa\" ở dưới. Trình duyệt sẽ mở trang Google AI Studio.\n\n"
                + "2. Đăng nhập tài khoản Google (Gmail) nếu được hỏi. Lần đầu sẽ có bảng "
                + "điều khoản: tích ô đồng ý rồi bấm \"Continue\" / \"Tiếp tục\".\n\n"
                + "3. Bấm nút \"Create API key\" (Tạo khóa API). Nếu được hỏi chọn dự án "
                + "(project), cứ chọn dự án có sẵn hoặc \"Create API key in new project\".\n\n"
                + "4. Một dãy ký tự dài (bắt đầu bằng AQ. hoặc AIza) hiện ra. Bấm biểu tượng sao chép "
                + "(hai ô vuông chồng nhau) hoặc chữ \"Copy\" bên cạnh.\n\n"
                + "5. Quay lại app này, mở lại mục \"Dịch bằng AI (Gemini)\", bấm \"Dán khóa\" "
                + "rồi bấm \"Lưu và thử\". Hiện chữ \"Gemini hoạt động\" là xong.\n\n"
                + "Lưu ý: khóa như mật khẩu, đừng gửi cho người khác. Hết lượt miễn phí "
                + "trong ngày thì app dùng Google Dịch (nếu chọn Kết hợp), không mất tiền. "
                + "Chọn Google / Gemini / Kết hợp ở nút \"Dịch:\" trên trình phát video. Muốn tắt thì xóa "
                + "trắng ô khóa rồi bấm \"Lưu và thử\".\n");
        final android.widget.EditText key = new android.widget.EditText(ctx);
        key.setHint("Khóa API (AQ... hoặc AIza...)");
        key.setSingleLine(true);
        key.setText(prefs.getString(org.schabi.newpipe.util.RGemini.K_KEY, ""));
        final android.widget.EditText model = new android.widget.EditText(ctx);
        model.setHint("Mô hình");
        model.setSingleLine(true);
        model.setText(prefs.getString(org.schabi.newpipe.util.RGemini.K_MODEL,
                org.schabi.newpipe.util.RGemini.DEFAULT_MODEL));
        final android.widget.Button paste = new android.widget.Button(ctx);
        paste.setText("Dán khóa");
        paste.setOnClickListener(v -> {
            final String clip = org.schabi.newpipe.util.RLinks.clipboardText(ctx);
            if (clip == null || clip.trim().isEmpty()) {
                android.widget.Toast.makeText(ctx, "Chưa sao chép khóa nào",
                        android.widget.Toast.LENGTH_SHORT).show();
            } else {
                key.setText(clip.trim());
            }
        });
        box.addView(help);
        box.addView(key);
        box.addView(paste);
        final android.widget.TextView modelLabel = new android.widget.TextView(ctx);
        modelLabel.setText("Mô hình (không cần sửa):");
        modelLabel.setPadding(0, (int) (12 * d), 0, 0);
        box.addView(modelLabel);
        box.addView(model);
        final android.widget.ScrollView scroll = new android.widget.ScrollView(ctx);
        scroll.addView(box);
        new androidx.appcompat.app.AlertDialog.Builder(ctx)
                .setTitle("Dịch bằng AI (Gemini)")
                .setView(scroll)
                .setPositiveButton("Lưu và thử", (dlg, w) -> {
                    prefs.edit()
                            .putString(org.schabi.newpipe.util.RGemini.K_KEY,
                                    key.getText().toString().trim())
                            .putString(org.schabi.newpipe.util.RGemini.K_MODEL,
                                    model.getText().toString().trim())
                            .apply();
                    if (key.getText().toString().trim().isEmpty()) {
                        android.widget.Toast.makeText(ctx, "Đã tắt dịch bằng AI",
                                android.widget.Toast.LENGTH_SHORT).show();
                        return;
                    }
                    final android.content.Context app = ctx.getApplicationContext();
                    new Thread(() -> {
                        String msg;
                        try {
                            msg = "Gemini hoạt động: \"Hello, how are you?\" → \""
                                    + org.schabi.newpipe.util.RGemini.test(app) + "\"";
                        } catch (final Exception e) {
                            msg = "Gemini lỗi: " + e.getMessage();
                        }
                        final String text = msg;
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                                android.widget.Toast.makeText(app, text,
                                        android.widget.Toast.LENGTH_LONG).show());
                    }).start();
                })
                .setNeutralButton("Lấy khóa", (dlg, w) -> startActivity(new android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://aistudio.google.com/apikey"))))
                .setNegativeButton("Hủy", null)
                .show();
    }
}
