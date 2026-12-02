package com.myfm.radio;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 主界面：四个 Tab（音乐台 / 历史 / 收藏 / 搜索）。
 * 搜索 Tab 的输入框固定底部，列表区占剩余空间——避开系统导航栏与软键盘。
 */
public class MainActivity extends Activity implements RadioService.Callback, Updater.Listener {

    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private View tabMusic, tabHistory, tabFav, tabSearch;
    private LinearLayout tabBar;
    private TextView status, hotTitle, resultTitle;
    private LinearLayout musicList, historyList, favList, hotList, resultList;
    private ScrollView searchScroll;
    private EditText query;
    private Button searchBtn;
    private RadioData.Station playing;
    private long timerRemain = 0L;          // 定时关闭剩余毫秒
    private String playingName = "";         // 当前播放的台名（倒计时时显示）
    private String pendingTag = "", pendingNotes = "", pendingUrl = "";  // 待更新的版本信息
    private final TimerTick tick = new TimerTick(this);

    /**
     * 倒计时刷新任务。**必须是 static 嵌套类**：d8 8.2.2 处理任何带 this$0
     * （持有外部实例引用）的内部类都会 NPE 崩溃——匿名类和非静态命名内部类都不行。
     */
    private static final class TimerTick implements Runnable {
        private final MainActivity act;
        TimerTick(MainActivity act) { this.act = act; }
        @Override public void run() {
            act.timerRemain = RadioService.timerRemainMs();
            act.updateStatus();
            if (act.timerRemain > 0) act.main.postDelayed(this, 1000L);
        }
    }

    private static final int T_MUSIC = 0, T_HISTORY = 1, T_FAV = 2, T_SEARCH = 3;
    private int currentTab = T_MUSIC;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        tabMusic = findViewById(R.id.tab_music);
        tabHistory = findViewById(R.id.tab_history);
        tabFav = findViewById(R.id.tab_fav);
        tabSearch = findViewById(R.id.tab_search);
        tabBar = findViewById(R.id.tabbar);
        status = findViewById(R.id.status);
        hotTitle = findViewById(R.id.hottitle);
        resultTitle = findViewById(R.id.resulttitle);
        musicList = findViewById(R.id.musiclist);
        historyList = findViewById(R.id.historylist);
        favList = findViewById(R.id.favlist);
        hotList = findViewById(R.id.hotlist);
        resultList = findViewById(R.id.resultlist);
        searchScroll = findViewById(R.id.searchscroll);
        query = findViewById(R.id.query);
        searchBtn = findViewById(R.id.searchbtn);

        RadioService.setCallback(this);

        // 导航栏/状态栏 inset：给根容器加内边距，内容永不被系统栏遮挡
        View root = findViewById(R.id.root);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top, bottom;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                top = bars.top; bottom = bars.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(0, top, 0, bottom);
            return insets;
        });

        findViewById(R.id.timerbtn).setOnClickListener(v -> showTimerDialog());
        findViewById(R.id.updatebtn).setOnClickListener(v -> showUpdateDialog());
        findViewById(R.id.stopbtn).setOnClickListener(v -> {
            RadioService.stopService(this);
            playing = null;
            playingName = "";
            timerRemain = 0;
            status.setText("空闲");
        });

        // Tab 切换
        findViewById(R.id.tabbtn_music).setOnClickListener(v -> switchTab(T_MUSIC));
        findViewById(R.id.tabbtn_history).setOnClickListener(v -> switchTab(T_HISTORY));
        findViewById(R.id.tabbtn_fav).setOnClickListener(v -> switchTab(T_FAV));
        findViewById(R.id.tabbtn_search).setOnClickListener(v -> switchTab(T_SEARCH));

        searchBtn.setOnClickListener(v -> doSearch());
        query.setOnEditorActionListener((v, aId, ev) -> { doSearch(); return true; });

        switchTab(T_MUSIC);
        renderMusic();
        loadHot();
        showVersion();

        // 启动 3 秒后静默检查一次：**只有发现有新版本才显示「⬆ 更新」按钮**，
        // 无新版或检查失败都保持隐藏（避免误报）。
        main.postDelayed(() -> Updater.check(this, true, this), 3000);
    }

    private void switchTab(int t) {
        currentTab = t;
        tabMusic.setVisibility(t == T_MUSIC ? View.VISIBLE : View.GONE);
        tabHistory.setVisibility(t == T_HISTORY ? View.VISIBLE : View.GONE);
        tabFav.setVisibility(t == T_FAV ? View.VISIBLE : View.GONE);
        tabSearch.setVisibility(t == T_SEARCH ? View.VISIBLE : View.GONE);
        highlight(t == T_MUSIC ? R.id.tabbtn_music
                : t == T_HISTORY ? R.id.tabbtn_history
                : t == T_FAV ? R.id.tabbtn_fav : R.id.tabbtn_search);
        if (t == T_HISTORY) renderHistory();
        if (t == T_FAV) renderFavorites();
        if (t == T_SEARCH) {
            // 离开搜索页时恢复热门推荐
            hotTitle.setVisibility(View.VISIBLE);
            hotList.setVisibility(View.VISIBLE);
            scrollSearchToTop();
        }
    }

    private void highlight(int id) {
        int[] ids = {R.id.tabbtn_music, R.id.tabbtn_history, R.id.tabbtn_fav, R.id.tabbtn_search};
        for (int i : ids) {
            TextView v = findViewById(i);
            v.setTextColor(i == id ? 0xFFF7811D : 0xFF8B98A5);
            v.setBackgroundColor(i == id ? 0xFF20180F : 0x00000000);
        }
    }

    // ---------- 渲染 ----------
    private void renderMusic() {
        musicList.removeAllViews();
        for (RadioData.Station s : RadioData.builtin(this)) musicList.addView(row(s, false));
    }

    private void renderHistory() {
        historyList.removeAllViews();
        List<RadioData.Station> hs = RadioData.history(this);
        if (hs.isEmpty()) {
            historyList.addView(empty("还没有播放记录"));
            return;
        }
        for (RadioData.Station s : hs) historyList.addView(row(s, false));
        TextView clear = new TextView(this);
        clear.setText("清空历史");
        clear.setTextColor(0xFF6E2C2C);
        clear.setTextSize(14);
        clear.setGravity(Gravity.CENTER);
        clear.setPadding(0, 24, 0, 12);
        clear.setOnClickListener(v -> {
            RadioData.clearHistory(this);
            renderHistory();
        });
        historyList.addView(clear);
    }

    private void renderFavorites() {
        favList.removeAllViews();
        List<RadioData.Station> fs = RadioData.favorites(this);
        if (fs.isEmpty()) {
            favList.addView(empty("还没有收藏，点 ☆ 添加"));
            return;
        }
        for (RadioData.Station s : fs) favList.addView(row(s, true));
    }

    private View empty(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextColor(0xFF8B98A5);
        v.setTextSize(14);
        v.setPadding(16, 32, 16, 32);
        return v;
    }

    private View row(RadioData.Station s, boolean showStar) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(16, 20, 12, 20);
        boolean isPlaying = playing != null && playing.url.equals(s.url);
        box.setBackgroundColor(isPlaying ? 0xFF20180F : 0xFF1A2129);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView name = new TextView(this);
        name.setText(isPlaying ? "▶ " + s.name : s.name);
        name.setTextColor(isPlaying ? 0xFFF7811D : 0xFFE6EDF3);
        name.setTextSize(16);
        left.addView(name);

        TextView sub = new TextView(this);
        String tag = s.tag != null && !s.tag.isEmpty() ? s.tag
                : (s.country != null && !s.country.isEmpty() ? s.country : "");
        String codec = s.codec != null && !s.codec.isEmpty() ? " · " + s.codec : "";
        sub.setText(tag + codec);
        sub.setTextColor(0xFF8B98A5);
        sub.setTextSize(12);
        left.addView(sub);
        box.addView(left);

        TextView star = new TextView(this);
        boolean fav = RadioData.isFavorite(this, s.url);
        star.setText(fav ? "★" : "☆");
        star.setTextColor(fav ? 0xFFF7811D : 0xFF8B98A5);
        star.setTextSize(26);
        star.setPadding(18, 0, 14, 0);
        star.setOnClickListener(v -> {
            RadioData.toggleFavorite(this, s);
            renderFavorites();
            if (currentTab == T_SEARCH) refreshVisibleLists();
        });
        box.addView(star);

        box.setOnClickListener(v -> play(s));
        return box;
    }

    private void refreshVisibleLists() {
        // 搜索结果的星号状态需要刷新
        if (resultList != null) resultList.removeAllViews();
    }

    private void play(RadioData.Station s) {
        playing = s;
        status.setText("正在连接：" + s.name);
        RadioService.play(this, s.name, s.url);
        RadioData.addHistory(this, s);
        if (currentTab == T_HISTORY) renderHistory();
    }

    // ---------- 热门推荐 ----------
    private void loadHot() {
        hotTitle.setText("热门推荐（加载中…）");
        pool.execute(() -> {
            try {
                List<RadioData.Station> hs = RadioData.hot();
                main.post(() -> {
                    hotTitle.setText("热门推荐");
                    hotList.removeAllViews();
                    int n = 0;
                    for (RadioData.Station s : hs) {
                        if (n++ >= 20) break;
                        hotList.addView(row(s, false));
                    }
                    if (n == 0) hotList.addView(empty("暂时取不到热门推荐"));
                });
            } catch (Exception e) {
                main.post(() -> {
                    hotTitle.setText("热门推荐（加载失败）");
                    hotList.removeAllViews();
                });
            }
        });
    }

    /** 搜索结果置顶显示。 */
    private void scrollSearchToTop() {
        if (searchScroll != null) searchScroll.post(() -> searchScroll.fullScroll(ScrollView.FOCUS_UP));
    }

    // ---------- 搜索 ----------
    private void doSearch() {
        final String q = query.getText().toString().trim();
        if (q.isEmpty()) return;
        searchBtn.setEnabled(false);
        resultTitle.setText("搜索中…");
        pool.execute(() -> {
            try {
                List<RadioData.Station> r = RadioData.search(q);
                main.post(() -> {
                    resultTitle.setText("搜索结果（" + r.size() + "）");
                    resultList.removeAllViews();
                    for (RadioData.Station s : r) resultList.addView(row(s, false));
                    // 搜索时隐藏热门推荐，让结果直接置顶可见
                    hotTitle.setVisibility(View.GONE);
                    hotList.setVisibility(View.GONE);
                    searchBtn.setEnabled(true);
                    scrollSearchToTop();
                });
            } catch (Exception e) {
                main.post(() -> {
                    resultTitle.setText("搜索失败：" + e.getMessage());
                    resultList.removeAllViews();
                    hotTitle.setVisibility(View.GONE);
                    hotList.setVisibility(View.GONE);
                    searchBtn.setEnabled(true);
                    scrollSearchToTop();
                });
            }
        });
    }

    // ---------- 服务回调 ----------
    @Override
    public void onPlaying(String name) {
        playingName = name;
        main.post(() -> {
            updateStatus();
            if (currentTab == T_MUSIC) renderMusic();
        });
    }

    @Override
    public void onTimerChanged(long remainMs) {
        timerRemain = remainMs;
        main.post(() -> {
            updateStatus();
            if (timerRemain > 0) {
                main.removeCallbacks(tick);
                main.postDelayed(tick, 1000L);
            }
        });
    }

    /** 状态栏：正在播放 + 定时剩余。 */
    private void updateStatus() {
        if (playingName.isEmpty()) {
            status.setText("空闲");
            return;
        }
        if (timerRemain > 0) {
            long sec = timerRemain / 1000;
            status.setText(String.format("正在播放：%s · 定时剩余 %d:%02d",
                    playingName, sec / 60, sec % 60));
        } else {
            status.setText("正在播放：" + playingName);
        }
    }

    /** 定时关闭对话框。 */
    private void showTimerDialog() {
        long[] opts = {15, 30, 60, 90};
        String[] labels = new String[opts.length + 1];
        labels[opts.length] = "取消定时";
        for (int i = 0; i < opts.length; i++) {
            labels[i] = opts[i] + " 分钟后停止"
                    + (timerRemain > 0 ? String.format("（当前剩 %d 分钟）", timerRemain / 60000) : "");
        }
        new AlertDialog.Builder(this)
                .setTitle("⏱ 定时关闭")
                .setItems(labels, (d, which) -> {
                    if (which == opts.length) {
                        RadioService.setTimerFor(this, 0);
                        timerRemain = 0;
                        updateStatus();
                    } else {
                        RadioService.setTimerFor(this, opts[which]);
                        timerRemain = opts[which] * 60_000L;
                        updateStatus();
                        Toast.makeText(this, "将在 " + opts[which] + " 分钟后停止播放",
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------- Updater.Listener ----------
    @Override
    public void onUpdateAvailable(String tag, String notes, String apkUrl) {
        pendingTag = tag; pendingNotes = notes; pendingUrl = apkUrl;
        main.post(() -> {
            View b = findViewById(R.id.updatebtn);
            if (b != null) b.setVisibility(View.VISIBLE);
        });
    }

    @Override
    public void onUpToDate(String currentVersion) {
        // 已最新：确保按钮隐藏
        main.post(() -> {
            View b = findViewById(R.id.updatebtn);
            if (b != null) b.setVisibility(View.GONE);
        });
    }

    @Override
    public void onFailed(String error) {
        // 检查失败：保持隐藏，不给用户看误报
        main.post(() -> {
            View b = findViewById(R.id.updatebtn);
            if (b != null) b.setVisibility(View.GONE);
        });
    }

    /** 点击「⬆ 更新」：展示新版本信息并确认下载。 */
    private void showUpdateDialog() {
        if (pendingUrl == null || pendingUrl.isEmpty()) {
            // 没有 APK 附件 → 去 Release 页
            new AlertDialog.Builder(this)
                    .setTitle("新版本 " + pendingTag)
                    .setMessage(pendingNotes == null || pendingNotes.isEmpty()
                            ? "该版本没有 APK 附件，将打开下载页。"
                            : pendingNotes)
                    .setPositiveButton("打开下载页", (d, w) -> startActivity(
                            new Intent(Intent.ACTION_VIEW,
                                    Uri.parse("https://github.com/Assen998/myfm-radio/releases"))))
                    .setNegativeButton("稍后", null)
                    .show();
            return;
        }
        String msg = "新版本 " + pendingTag + "（当前 v" + Updater.currentVersion(this) + "）";
        if (pendingNotes != null && !pendingNotes.trim().isEmpty()) {
            String n = pendingNotes.trim();
            if (n.length() > 400) n = n.substring(0, 400) + "…";
            msg += "\n\n" + n;
        }
        new AlertDialog.Builder(this)
                .setTitle("发现新版本 " + pendingTag)
                .setMessage(msg)
                .setPositiveButton("立即更新", (d, w) -> Updater.download(this, pendingUrl, pendingTag))
                .setNegativeButton("稍后", null)
                .show();
    }

    /** 显示版本号（读 PackageInfo，避免与 manifest 不同步）。 */
    private void showVersion() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            TextView v = findViewById(R.id.versiontext);
            if (v != null) v.setText("我的调频 v" + pi.versionName);
        } catch (Exception ignored) { }
    }

    @Override
    public void onStopped() {
        main.post(() -> status.setText("已停止"));
    }

    @Override
    public void onError(String msg) {
        main.post(() -> {
            status.setText("播放出错");
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        });
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(tick);
        RadioService.setCallback(null);
        super.onDestroy();
    }
}
