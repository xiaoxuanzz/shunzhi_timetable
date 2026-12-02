package cn.edu.sdpt.kebiao.ui;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.HorizontalScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.AutoLogin;
import cn.edu.sdpt.kebiao.core.Campus;
import cn.edu.sdpt.kebiao.core.CampusException;
import cn.edu.sdpt.kebiao.core.Course;
import cn.edu.sdpt.kebiao.core.Logx;
import cn.edu.sdpt.kebiao.core.Repo;
import cn.edu.sdpt.kebiao.core.Schedule;
import cn.edu.sdpt.kebiao.notify.ReminderScheduler;
import cn.edu.sdpt.kebiao.core.Skin;

/**
 * 课表页：网格视图 + 按天视图。
 *
 * "丝滑"的实现：
 *   1. 进页面先渲染内存/磁盘缓存（0 帧白屏），再后台校准当周
 *   2. 切周次：立即用缓存里"整学期课程 + 周次区间"本地重算并绘制，
 *      同时后台拉该周真实数据，回来再刷新 —— 用户看到的是瞬间切换
 *   3. 网格用 Canvas 绘制，切周次只是一次 invalidate
 *   4. 请求带序号，只有最后一次允许改画面（防止慢请求回来后覆盖新周次）
 *   5. 连点保护：切换期间按钮置灰
 */
public class ScheduleActivity extends AppCompatActivity {

    public static final String EXTRA_DAY_MODE = "day_mode";

    private Repo repo;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private ScheduleGridView grid;
    private RecyclerView dayList;
    private LinearLayout dayTabs;
    private HorizontalScrollView dayTabsScroll;
    private SwipeRefreshLayout gridRefresh, dayRefresh;
    private TextView weekLabel, weekMeta, termChip, empty, title;
    private View loading, btnThisWeek;

    private Schedule data;
    private int week = 1;
    private int totalWeeks = 20;
    private int activeDay = 1;
    private boolean dayMode;

    private int loadSeq = 0;
    private boolean busy;
    /**
     * 下一次 {@link #load} 是否走「自动定位本周」（Repo.schedule(-1)）。
     *
     * <p>首屏、warmUp 之后的校准、「回到本周」都置 true：
     * 这时想要的不是"上次浏览到的那一周"，而是"接口日期表算出来的真周次"。
     * 以前首屏直接拿 week 字段去拉，而 week 初值是 1、恢复态里是上次浏览的周，
     * 于是今天第 8 周也会按第 12 周去拉，页面就显示 12。
     */
    private boolean autoWeekLoad;
    /** true = 本次是 onSaveInstanceState 恢复（旋转/重建），不要覆盖用户选过的星期 */
    private boolean stateRestored;
    /** 翻周次后要执行的那次真实拉取：防抖 220ms，快速连滑只会拉停下来的那一周 */
    private static final long WEEK_LOAD_DEBOUNCE_MS = 220L;
    /**
     * 「加载中」延迟多久才允许出现。
     * 缓存命中一般 60–120ms 就上屏，260ms 的门槛保证常规路径下用户看不到转圈；
     * 只有真没缓存（首装 / 清过数据 / 换学期）时它才会出现。
     */
    private static final long LOADING_SHOW_DELAY_MS = 260L;
    /**
     * 翻周次的防抖任务。
     *
     * ★ 原来这里是裸的 `() -> load(false, true)`：onDestroy 里没人 removeCallbacks，
     *   滑一下翻周立刻退出页面，220ms 后这个 Runnable 照样在主线程醒来，
     *   拿已经 finish 的实例去联网 + 改 View。现在两道保险：
     *   ① onDestroy 里 removeCallbacksAndMessages(null) 清队列；
     *   ② 这里再判一次 isAlive()（旧实例在 recreate 后 isFinishing() 仍是 false）。
     */
    private final Runnable pendingWeekLoad = () -> {
        if (!isAlive()) return;
        load(false, true);
    };
    private float swipeX0 = Float.NaN;
    /** 网格里左右滑切周用的起点（Activity 级观察，不影响子 View 自己的手势） */
    private float gridX0 = Float.NaN, gridY0 = Float.NaN;

    /**
     * 本实例是否已经被销毁过（onDestroy 跑过）。
     *
     * ★ 为什么不能只靠 {@link #isFinishing()}：配色重建走的是
     *   {@code Skin.maybeRefresh(this)} → {@code recreate()}，而 recreate 的序列是
     *   onPause → onStop → onSaveInstanceState → onDestroy → onCreate …
     *   **它不是 finish()**，所以旧实例在 onDestroy 之后 {@code isFinishing()} 依旧返回 false。
     *   原来本页所有异步回调（warmUp / load / loadTermChip / pickTerm）都只判 isFinishing()，
     *   于是一旦后台线程恰好跨过 recreate 那几十毫秒的窗口回来，回调就会在
     *   「已经销毁、View 树已经 detach」的旧实例上继续跑：
     *   · 轻则把数据画到看不见的旧 View 上 —— 新实例白屏、内容闪一下；
     *   · 重则在旧窗口 token 上 AlertDialog.show()，抛
     *     BadTokenException: Unable to add window -- token ... is not valid，进程闪退。
     *   这个标志让 {@link #isAlive()} 在 onDestroy 之后立刻变 false，与
     *   isFinishing()/isDestroyed() 一起构成完整判据（isDestroyed 只在 performDestroy
     *   之后才为 true，挡不住 destroy 之前那一刻的回调）。
     */
    private boolean destroyed;

    /** 学期选择弹窗：留着引用，onDestroy 时收掉，避免窗口泄漏到已销毁的 Activity */
    private androidx.appcompat.app.AlertDialog termDialog;
    /** 需要重新登录的提示弹窗：同上 */
    private androidx.appcompat.app.AlertDialog authDialog;
    /** 课程详情底部弹窗：同上，销毁时要收，否则旧窗口一直挂在 WindowManager 上 */
    private com.google.android.material.bottomsheet.BottomSheetDialog detailSheet;

    /** 现在还能不能安全地碰界面：没被销毁 + 没在结束 + 没被系统回收 */
    private boolean isAlive() {
        return !destroyed && !isFinishing() && !isDestroyed();
    }

    /**
     * 网格视图也支持左右滑动切周（和按天视图的左右滑切天一致）。
     *
     * 只做"旁观"：不动 super 的返回值、也不消费事件，
     * 所以点课块、上下滚动、下拉刷新都不受影响。
     */
    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (!dayMode) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    gridX0 = ev.getX();
                    gridY0 = ev.getY();
                    break;
                case MotionEvent.ACTION_UP:
                    if (!Float.isNaN(gridX0)) {
                        float dx = ev.getX() - gridX0;
                        float dy = ev.getY() - gridY0;
                        gridX0 = Float.NaN;
                        // 横向为主、位移够大才算切周，避免和上下滚动/点击打架
                        if (Math.abs(dx) > dp(80) && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                            stepWeek(dx < 0 ? 1 : -1);
                        }
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                    gridX0 = Float.NaN;
                    break;
                default:
                    break;
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 换肤：必须在 setContentView 之前 —— View 在 inflate 时就把
        // ?attr/kb_xxx 解析成具体颜色了，之后再叠主题不会重画。
        Skin.apply(this);
        setContentView(R.layout.activity_schedule);
        Skin.mark(this);
        repo = Repo.get(this);
        // 默认进"按天/列表"视图（用户要求：默认列表形式、不要颜色块）。
        // 主页所有入口都不再强制网格；想看网格可手动切到"网格"标签。
        dayMode = getIntent() != null
                && getIntent().getBooleanExtra(EXTRA_DAY_MODE, true);

        grid = findViewById(R.id.gridBox);
        dayList = findViewById(R.id.dayList);
        dayTabs = findViewById(R.id.dayTabs);
        dayTabsScroll = findViewById(R.id.dayTabsScroll);
        gridRefresh = findViewById(R.id.gridRefresh);
        dayRefresh = findViewById(R.id.dayRefresh);
        weekLabel = findViewById(R.id.weekLabel);
        weekMeta = findViewById(R.id.weekMeta);
        termChip = findViewById(R.id.termChip);
        empty = findViewById(R.id.empty);
        loading = findViewById(R.id.loading);
        btnThisWeek = findViewById(R.id.btnThisWeek);
        title = findViewById(R.id.title);

        // ★ 原来这里是 9 行裸的 findViewById(...).setOnClickListener(...)：
        //   findViewById 返回 null 时立刻 NPE，而且全在 onCreate 主路径上；
        //   换肤重建（Skin.maybeRefresh → recreate）后若拿到的是不完整的 View 树，
        //   就变成"某些次进入必崩"。统一走 bindClick，缺哪个控件就只少一个入口。
        bindClick(R.id.btnBack, v -> finish());
        bindClick(R.id.tabGrid, v -> setMode(false));
        bindClick(R.id.tabDay, v -> setMode(true));
        bindClick(R.id.btnThisWeek, v -> jumpThisWeek());
        bindClick(R.id.btnRefresh, v -> load(true));
        bindClick(R.id.wPrev, v -> stepWeek(-1));
        bindClick(R.id.wNext, v -> stepWeek(1));
        bindClick(R.id.termChip, v -> pickTerm());

        // ★ dayList 是"按天"视图的宿主：判空后整体跳过，避免下面 setLayoutManager /
        //   setAdapter / addOnItemTouchListener 三处连环 NPE。
        if (dayList != null) {
            dayList.setLayoutManager(new LinearLayoutManager(this));
            dayList.setAdapter(new DayAdapter());
            dayList.setItemAnimator(null);   // 切周次整表替换，关掉默认动画避免闪烁
        }

        if (grid != null) grid.setListener((course, day, wk) -> showDetail(course, day, wk));

        Skin.tintRefresh(gridRefresh, this);
        Skin.tintRefresh(dayRefresh, this);
        if (gridRefresh != null) {
            gridRefresh.setOnRefreshListener(() -> load(true));
            gridRefresh.setNestedScrollingEnabled(true);
        }
        if (dayRefresh != null) dayRefresh.setOnRefreshListener(() -> load(true));

        // 按天视图左右滑动切星期
        if (dayList != null) dayList.addOnItemTouchListener(new RecyclerView.SimpleOnItemTouchListener() {
            @Override
            public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) swipeX0 = e.getX();
                if (e.getActionMasked() == MotionEvent.ACTION_UP && !Float.isNaN(swipeX0)) {
                    float dx = e.getX() - swipeX0;
                    swipeX0 = Float.NaN;
                    if (Math.abs(dx) > 90) {
                        int d = activeDay + (dx < 0 ? 1 : -1);
                        // 上限跟着 tab 栏走：周六显示（1..6），周日收起后滑不到周日
                        // ★ 2026-12：shownDaysFor 由 5 → 6，这条判断自动跟着变，
                        //   不用再加任何写死的数字。第 6 项（周六）现在可滑到。
                        if (d >= 1 && d <= shownDaysFor(week)) { setActiveDay(d); return true; }
                    }
                }
                return false;
            }
        });

        if (savedInstanceState != null) {
            week = savedInstanceState.getInt("week", week);
            activeDay = savedInstanceState.getInt("day", activeDay);
            dayMode = savedInstanceState.getBoolean("dayMode", dayMode);
            // ★ 原来这三行取完就直接用，一个 clamp 都没有。Bundle 里的周次/星期是
            //   "上一个实例"存下的：配色变更触发 recreate、或从后台被系统回收再恢复时，
            //   这份值可能比新实例的大（totalWeeks 此刻还是初始 20，而存的是第 25 周），
            //   于是 week=25 配 totalWeeks=20 —— 之后 wPrev/wNext 的可用性判断失效、
            //   renderWith 按 25 取周、网格按 25 求日期范围（weekMonday.plusWeeks 越界），
            //   表现就是"有时候一进来就崩"。这里把恢复值先夹进合法区间再交给后面的
            //   setMode/buildDayTabs 使用。
            if (week < 1) week = 1;
            if (week > 40) week = 40;            // 与 Repo 的周次上限一致
            int shownNow = shownDaysFor(week);
            if (activeDay < 1) activeDay = 1;
            if (activeDay > shownNow) activeDay = shownNow;
            stateRestored = true;
        }

        // 先把视图骨架摆好（data 为空时 setMode 只切可见性，不画内容）
        setMode(dayMode);
        loadTermChip();
        // 再用缓存出画面、然后后台校准 —— 两步都放到后台线程串行执行。
        //
        // ★ 原来这里是 `renderFromCache(); load(false);` 同步调用的：
        //   renderFromCache → repo.peekSchedule → loadDisk → Crypto.decrypt（过 Keystore）
        //   → ScheduleParser.normalize（解析整份 JSON）。整条链全在主线程，
        //   冷启动时先卡住首帧一两百毫秒，用户看到的就是"点进课表，页面顿一下才出来"。
        //   紧接着 load() 的后台线程又会把同一个文件再解一次（内存 key 不同），白干一遍。
        //   现在合成一条后台链，缓存出画面之后才去联网，既不抢锁也不留空白。
        warmUp();
    }

    /** 首帧数据：后台读缓存 → 主线程上屏 → 再静默校准 */
    private void warmUp() {
        // ★ 转圈延迟 260ms 才出现。
        //   以前这里一进来就 loading.setVisibility(VISIBLE)，缓存通常 60–120ms 就上屏，
        //   于是用户每次进课表都先看到一个"加载中"闪一下再被内容顶掉 —— 内容并不慢，
        //   是这圈自己制造了"卡"的观感。现在只要缓存来得够快，用户根本看不到转圈。
        showLoadingDelayed();
        new Thread(() -> {
            long t0 = android.os.SystemClock.elapsedRealtime();
            Schedule cached = null;
            int showWeek = 1;
            try {
                // ★ 先进"今天所在的周次"，不是"上次浏览到的那一周"。
                //   以前这里是 peekSchedule(detectedWeek) 之后 applyData 直接用 sc.week 定
                //   标题栏 —— 而磁盘上"最新"的文件是上次翻到的那一周（第 12 周），
                //   于是今天明明是第 8 周，一进页面显示第 12 周、课程也按第 12 周过滤。
                Integer known = repo.detectedWeek();
                if (known != null) {
                    cached = repo.peekSchedule(known);
                    showWeek = known;
                }
                if (cached == null) {
                    cached = repo.peekSchedule(-1);
                    if (cached != null) {
                        Integer wf = cached.weekOfToday();
                        showWeek = wf != null ? wf
                                : (cached.currentWeek != null ? cached.currentWeek : cached.week);
                    }
                }
            } catch (Throwable ignored) {
            }
            final Schedule fc = cached;
            final int fw = showWeek;
            final long warmMs = android.os.SystemClock.elapsedRealtime() - t0;
            ui.post(() -> {
                if (!isAlive()) return;
                // ★ 旋转/重建恢复时保留用户当时翻到的那一周，别把屏幕拽回本周；
                //   冷启动（没有恢复态）才按"今天在第几周"摆首帧。
                if (fc != null) showCachedFirstFrame(fc, stateRestored ? week : fw);
                Logx.i(Logx.CAT_UI, "课表首帧：缓存解密+解析 " + warmMs + "ms，"
                        + (fc == null ? "无缓存" : ("数据第 " + fc.week + " 周，显示第 " + fw
                        + " 周 · " + fc.courses.size() + " 条")));
                // 缓存已经出画面 → 静默拉取，别让"加载中"再闪一下；
                // 没有缓存 → 走非静默，让 loading 转起来，用户知道在等。
                // ★ 冷启动一律 autoWeekLoad：缓存里那份可能是上次翻到的那一周，
                //   这一拉的目的是拿到"今天真正所在的周次"，不是把旧周次再拉一遍。
                //   恢复态则保持当前周次拉，避免把用户正在看的那一周换掉。
                autoWeekLoad = !stateRestored;
                load(false, fc != null);
            });
        }, "kb-warmup").start();
    }

    /**
     * 首帧上屏：把缓存里的那份按「今天所在的第 {@code showWeek} 周」摆出来。
     *
     * <p>缓存文件可能是上次翻到的那一周（比如第 12 周），而今天是第 8 周。
     * 这时不能把标题栏写成 12；但也别为了"正确"就白屏等网络 ——
     * 先把周次、日期区间、星期 tab 全按第 8 周立好（零 IO，一帧完成），
     * 课程内容能过滤出几条就先显示几条，随后的静默拉取会把第 8 周补齐。
     */
    private void showCachedFirstFrame(Schedule fc, int showWeek) {
        // ★ 原来这里第一行就 data = fc 然后接着 fc.totalWeeks —— 调用方虽然判过
        //   "fc != null" 才传进来，但这个方法是 public 语义的首帧入口，被 warmUp 的
        //   后台回包与将来的恢复路径共用；fc 为 null 时下面几行必 NPE，且是主线程。
        //   现在入口直接拦住：没有数据就保持空态，等 load 回来再上屏。
        if (fc == null || !isAlive()) return;
        data = fc;
        week = Math.max(1, Math.min(showWeek, 40));
        totalWeeks = Math.max(week, Math.max(fc.totalWeeks, 20));
        // ★ 首次进入（不是旋转/重建恢复）时，星期直接停在今天。
        //   以前 activeDay 初值恒为 1，今天周三进来也停在周一 ——
        //   用户要的「回到本周就是回到本天」同样适用于"刚进页面"这一刻。
        if (!stateRestored) {
            activeDay = Math.max(1, Math.min(
                    java.time.LocalDate.now().getDayOfWeek().getValue(), shownDaysFor(week)));
        }
        syncWeekUi();
        if (dayMode) {
            buildDayTabs();
            renderDayList();
        } else {
            renderWith(fc, week);
        }
        // ★ weekMeta 判空：metaText/localRangeMeta 都可能返回 "" 或抛过的空串，
        //   而 weekMeta 本身是 findViewById 的字段 —— 布局缺 id 时为 null。
        if (weekMeta == null) return;
        if (fc.week == week) {
            weekMeta.setText(metaText(fc));
        } else {
            // 数据是别的一周的：只报日期区间，别报"几门课"（会数错）
            String range = localRangeMeta(week);
            weekMeta.setText(range);
        }
    }

    /**
     * 延迟显示「加载中」：260ms 内数据到了就压根不显示。
     *
     * <p>缓存命中通常在 100ms 上下，转圈反而成了"卡"的来源；
     * 真没缓存（首装 / 清了数据）时才需要它来交代"在等网络"。
     */
    private void showLoadingDelayed() {
        ui.removeCallbacks(loadingShowTask);
        ui.postDelayed(loadingShowTask, LOADING_SHOW_DELAY_MS);
    }

    private void hideLoading() {
        ui.removeCallbacks(loadingShowTask);
        if (loading != null) loading.setVisibility(View.GONE);
    }

    private final Runnable loadingShowTask = () -> {
        if (!isAlive()) return;
        if (data == null && loading != null) loading.setVisibility(View.VISIBLE);
    };

    /** 学期胶囊：从缓存/网络取当前学期名，不能留空 */
    private void loadTermChip() {
        new Thread(() -> {
            String label = null;
            try {
                java.util.List<org.json.JSONObject> ts = repo.terms();
                String cur = repo.currentTermId();
                for (org.json.JSONObject t : ts) {
                    if (cur != null && cur.equals(t.optString("id"))) {
                        label = t.optString("name");
                        break;
                    }
                }
                if (label == null && !ts.isEmpty()) label = ts.get(0).optString("name");
            } catch (Exception ignored) { }
            final String f = label;
            ui.post(() -> {
                // 原来这里没有任何生命周期判断：学期名要读缓存/网络，失败重试时可能拖到
                // 用户已经退出页面（或配色变更触发 recreate）之后才回来，直接 setText 就
                // 落到已销毁实例的 View 上。现在先判活着，再判 termChip 本身（布局里它是
                // 可选的胶囊，缺 id 时 findViewById 会给 null）。
                if (!isAlive()) return;
                if (termChip == null) return;
                if (f != null && !f.isEmpty()) termChip.setText(f);
                else termChip.setText("选择学期");
            });
        }, "kb-term-chip").start();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("week", week);
        out.putInt("day", activeDay);
        out.putBoolean("dayMode", dayMode);
    }

    // ------------------------------------------------------------ 视图模式

    private void setMode(boolean day) {
        long t0 = android.os.SystemClock.elapsedRealtime();
        dayMode = day;
        // ★ 这一段原来全是 `findViewById(...).setVisibility(...)` / 直接强转成 TextView：
        //   只要布局里少一个 id（改版删元素、或换肤用的另一份 layout 没带这些控件），
        //   findViewById 返回 null 就立刻 NPE —— 而且是 onCreate 主路径上，必崩；
        //   若换肤重建后沿用了残缺的 View 树，就变成"有时崩"。
        //   现在逐个取局部变量、判空后再用，缺控件时只跳过对应的一步。
        View gridScroll = findViewById(R.id.gridScroll);
        if (gridScroll != null) gridScroll.setVisibility(day ? View.GONE : View.VISIBLE);
        if (gridRefresh != null) gridRefresh.setVisibility(day ? View.GONE : View.VISIBLE);
        if (dayRefresh != null) dayRefresh.setVisibility(day ? View.VISIBLE : View.GONE);
        if (dayTabsScroll != null) dayTabsScroll.setVisibility(day ? View.VISIBLE : View.GONE);
        TextView tabGrid = findViewById(R.id.tabGrid);
        TextView tabDay = findViewById(R.id.tabDay);
        if (tabGrid != null) {
            tabGrid.setTextColor(day ? getColor(R.color.text_muted) : Skin.brand(this));
            tabGrid.setTypeface(null, day ? android.graphics.Typeface.NORMAL
                    : android.graphics.Typeface.BOLD);
        }
        if (tabDay != null) {
            tabDay.setTextColor(day ? Skin.brand(this) : getColor(R.color.text_muted));
            tabDay.setTypeface(null, day ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);
        }
        if (day) {
            buildDayTabs();
            renderDayList();
        } else {
            renderGrid();
        }
        long vis = android.os.SystemClock.elapsedRealtime();
        // 标题放最后设：setText 会 requestLayout，放在可见性切换之前会把整棵树测两遍
        if (title != null) title.setText(day ? R.string.sch_day : R.string.card_schedule);
        Logx.i(Logx.CAT_UI, "切视图 " + (day ? "按天" : "网格") + "：切换+内容 "
                + (vis - t0) + "ms，标题 " + (android.os.SystemClock.elapsedRealtime() - vis) + "ms");
    }

    // ------------------------------------------------------------ 数据加载

    private void load(boolean force) {
        load(force, false);
    }

    /**
     * @param force  绕过缓存（下拉刷新/重试）
     * @param silent 静默拉取：不显示「加载中」、不置灰按钮、不动标题栏那行 meta。
     *               翻周次 / 回到本周用它 —— 用户已经看到本地快画的内容了，
     *               再亮一下 loading 或者把"8 门课 · 11:36 更新"改成"加载中…"
     *               反而像卡了。
     *
     * ★ 这里不再用 busy 拦请求。以前 `if (busy && !force) return;` 会让
     *   翻周后紧接着的那次拉取被上一轮请求直接吞掉，表现就是「翻过去只有几个块，
     *   必须手动下拉刷新才补齐」。
     *
     * ★ 即使是非静默（下拉刷新 / 强制重取），只要屏幕上已经有内容，就同样
     *   不动 meta、不置灰按钮 —— 只有"一片空白等数据"时才该出现加载态。
     *   这条以前没做，导致下拉刷新时顶部也会闪"加载中…"。
     */
    private void load(boolean force, boolean silent) {
        if (!silent && busy && !force) return;
        // 屏幕上有内容 = 只需要静默地换数据，任何加载态都是噪音
        final boolean hasContent = data != null;
        final boolean showLoadingUi = !silent && !hasContent;
        if (!silent) {
            if (showLoadingUi) {
                setBusy(true);
                // ★ weekMeta 判空：它是 findViewById 字段，布局缺 id 时是 null，
                //   而这里是进页面后 load() 的第一段主路径。
                if (weekMeta != null) weekMeta.setText(R.string.sch_loading);
                showLoadingDelayed();
            }
            // 有内容时不置灰、不改 meta：转圈交给下拉刷新的 SwipeRefreshLayout 自己转
        }
        final int seq = ++loadSeq;
        // ★ 自动定位：wantWeek = -1 时 Repo 会按接口日期表自算今天的周次再拉那一周，
        //   并把真周次写回 sc.week。首屏与「回到本周」必须走这条路 ——
        //   以前首屏用的是"上次浏览到的那一周"，今天第 8 周也会按第 12 周去拉，
        //   于是显示 12、课程也按 12 过滤。
        final boolean auto = autoWeekLoad;
        autoWeekLoad = false;
        final int wantWeek = auto ? -1 : week;
        Logx.i(Logx.CAT_UI, "课表拉取：" + (auto ? "自动定位本周" : "第 " + wantWeek + " 周")
                + "，force=" + force + "，silent=" + silent
                + "，加载态=" + (showLoadingUi ? "显示" : "不显示"));

        Thread t = new Thread(() -> {
            Schedule sc = null;
            String err = null;
            boolean authFail = false;
            try {
                sc = repo.schedule(wantWeek, force);
            } catch (CampusException e) {
                err = e.getMessage();
                authFail = e.isAuthFailure();
                // 令牌过期是常态（JWT 只有约 4 小时）：先凭保存的密码真登一次再重试，
                // 只有学校真的作废了会话，才提示用户重新登录。
                if (authFail && AutoLogin.ensure(this, "课表拉取撞 401", true)) {
                    try {
                        sc = repo.schedule(wantWeek, true);
                        authFail = false;
                        err = null;
                    } catch (Exception e2) {
                        err = e2.getMessage();
                        authFail = e2 instanceof CampusException
                                && ((CampusException) e2).isAuthFailure();
                    }
                }
                if (authFail) repo.api().dropDeadToken();
            } catch (Exception e) {
                err = e.getMessage();
            }
            final Schedule fsc = sc;
            final String ferr2 = err;
            final boolean fAuth = authFail;
            ui.post(() -> {
                // ★ 不管走哪条分支，先把下拉刷新的转圈收掉，
                //   否则内容早刷新完了、圈还一直在转。
                stopRefresh();
                hideLoading();
                if (!isAlive()) return;
                boolean myTurn = seq == loadSeq;
                if (!silent) setBusy(false);
                if (!myTurn) return;
                if (fAuth) {
                    dismissAuth();
                    // ★ 登录过期：纯提示 + 一个正向出口，不需要"取消"以外的危险语义
                    authDialog = KbDialog.create(this)
                            .icon(R.drawable.ic_user)
                            .iconTint(0xFFDC2626)
                            .title(getString(R.string.kbdialog_auth_title))
                            // ★ ferr2 可能为 null（登录态失效但没拿到错误文本）。
                            //   直接拼进 %1$s 会印出 "null"，这里统一兜一个中性说法。
                            .body(getString(R.string.kbdialog_auth_body,
                                    ferr2 == null || ferr2.trim().isEmpty()
                                            ? getString(R.string.kbdialog_auth_reason_unknown)
                                            : ferr2))
                            .primary(getString(R.string.kbdialog_go_login), v ->
                                    startActivity(new Intent(this, LoginActivity.class)))
                            .ghost(getString(R.string.cancel), null)
                            .show();
                    return;
                }
                if (fsc == null) {
                    // 静默拉取失败就别盖掉原有的"更新于 xx:xx"，否则只是翻页
                    // 翻到没信号的地方，标题栏也被改成一句错误信息。
                    // 非静默也一样：屏幕上有内容就只提示、不改 meta。
                    if (data == null) {
                        // ★ 原来这里直接 weekMeta.setText / empty.setVisibility 都不判空：
                        //   fsc == null 是"每条加载失败路径"的汇合点（断网、接口 5xx、
                        //   解析异常），空态文案要写进 weekMeta 与 empty 两个控件。
                        //   只要其中一个在当前 View 树里缺失（换肤重建期间旧实例的
                        //   View 已 detach、findViewById 拿不到），这里就 NPE —— 而它
                        //   恰好只在"这次请求失败"时执行，于是表现成"偶尔进页面就崩"。
                        if (weekMeta != null) weekMeta.setText(ferr2 == null ? "加载失败" : ferr2);
                        if (!silent) toast(ferr2);
                        if (empty != null) empty.setVisibility(View.VISIBLE);
                    } else {
                        if (weekMeta != null) weekMeta.setText(metaText(data));
                        if (!silent) toast(ferr2);
                    }
                    return;
                }
                // ★ 响应回来时用户已经翻到别的周了：这份结果不能再上屏。
                //   翻周是防抖 220ms 后才发请求，而上一周的请求可能正好在这个
                //   窗口里返回 —— 以前它照样 applyData，把 week 改回旧值、整屏
                //   跳回上一周，看起来就是"翻下一页自己弹回去了"。
                if (!auto && wantWeek != week) {
                    Logx.i(Logx.CAT_UI, "第 " + wantWeek + " 周的响应回迟了，用户已翻到第 "
                            + week + " 周，丢弃");
                    return;
                }
                applyData(fsc, force);
            });
        }, "kb-load-schedule");
        t.setDaemon(true);
        t.start();
    }

    private void applyData(Schedule sc, boolean flash) {
        // ★ 原来这里没有 sc 判空，第一行 sameWeek 就 `data.week == sc.week`：
        //   load() 的 ui.post 里虽然有一条 `if (fsc == null) { ... return; }`，
        //   但那是**可选的**分支——只要将来多一条调用 applyData 的路径（恢复、预取
        //   回填、外部刷新广播），传 null 进来就是主线程 NPE。入口先拦住。
        if (sc == null || !isAlive()) return;
        // ★ sc.week 来自接口/Parser，理论在 1..40；真越界时下面的 week 会被写成
        //   0 或 60，接着 syncWeekUi 的 wPrev/wNext 判据失效、weekSig 按越界周取课、
        //   localRangeMeta 的 plusWeeks 跨度巨大。夹一次，代价是零。
        final int scWeek = Math.max(1, Math.min(40, sc.week));
        // ★ 数据没变就别重画。翻周次时"本地先画 + 后台校准回来再画"会让整屏
        //   色块闪一下（尤其同一周内容一致时，这次重画纯属浪费）。
        //   判断依据：同一个周次 + 同一学期 + 这一周的课程签名一致。
        //   以前只比 courses.size()，撞上"同一周、条数相同但课换了"（换学期、
        //   调课、同一周里 A 课换 B 课）就会误判成"没变"，屏幕留着旧内容。
        boolean sameWeek = data != null && data.week == sc.week;
        // ★ 学期也要一起比：换学期后同一周、课程数恰好也一样时，
        //   只比 week + 条数会把新学期的课判成"没变"而跳过重绘，屏幕上留着旧学期。
        boolean sameTerm = sameWeek && java.util.Objects.equals(data.termId, sc.termId);
        boolean sameContent = sameTerm
                && weekSig(data, sc.week).equals(weekSig(sc, sc.week));
        if (sameContent && !flash) {
            data = sc;                       // 换上新对象（时间戳等），但不触发重绘
            week = scWeek;
            totalWeeks = Math.max(sc.totalWeeks, week);
            syncWeekUi();
            if (weekMeta != null) weekMeta.setText(metaText(sc));
            Logx.i(Logx.CAT_UI, "课表第 " + sc.week + " 周：签名一致，跳过重绘");
            // ★ 早退分支也要预取。
            //   首次进页面走的是「缓存先画 → 网络结果签名一致、跳过重绘」这条路，
            //   而预取原来只写在全量重绘那条路上 —— 结果就是刚进课表时内存里
            //   一个邻居周都没有，第一次翻页必然先缺课再补齐（实测首帧 1 门 → 3 门）。
            prefetchAround(week);
            return;
        }

        data = sc;
        week = scWeek;
        totalWeeks = Math.max(sc.totalWeeks, week);
        syncWeekUi();
        if (dayMode) {
            buildDayTabs();
            renderDayList();
        } else {
            renderGrid();
        }
        if (weekMeta != null) weekMeta.setText(metaText(sc));
        // 当前这一周拉到了，顺手把左右邻居也预取好 —— 用户下一步翻页就是零等待。
        prefetchAround(week);
        if (flash) toast("已更新");
    }

    /**
     * 某一周的内容签名：把这一周每门课的"名 / 老师 / 教室 / 星期 / 节次 / 时间"
     * 拼成一串。签名一致就代表屏幕上的色块完全一样，可以跳过重绘。
     *
     * <p>比 {@code courses.size()} 严格：换学期、调课、同一周里换了一门课而
     * 总条数不变的情况，条数判不出来，签名能判出来。
     */
    private static String weekSig(Schedule sc, int w) {
        if (sc == null) return "";     // ★ 防御：签名函数不该因为空数据把调用方带走
        StringBuilder sb = new StringBuilder(256);
        for (int d = 1; d <= 7; d++) {
            for (Course c : sc.coursesFor(d, w)) {
                if (c == null) continue;   // ★ 防御：脏条目跳过，不然下面拼字段就是 NPE
                sb.append(c.name).append('\u0001').append(c.teacher).append('\u0001')
                        .append(c.room).append('\u0001').append(c.startSection).append('\u0001')
                        .append(c.endSection).append('\u0001').append(c.startTime).append('\u0001')
                        .append(c.endTime).append('\u0002');
            }
            sb.append('\u0003');
        }
        return sb.toString();
    }

    private String metaText(Schedule sc) {
        // ★ 防御：metaText 被 showCachedFirstFrame / applyData / stepWeek / jumpThisWeek
        //   四处调用，其中三处已判过 sc != null，但只要将来多一处忘了判，这里就是
        //   sc.weekDates 的解引用。返回空串让标题栏留白，比整页崩掉合理。
        if (sc == null) return "";
        String range = "";
        String d1 = sc.weekDates.get(1), d7 = sc.weekDates.get(7);
        if (d1 != null && d7 != null) range = d1 + "–" + d7 + " · ";
        int n = sc.distinctCoursesInWeek(sc.week);
        String time = new SimpleDateFormat("HH:mm", Locale.getDefault())
                .format(new Date(sc.fetchedAt));
        String meta = range + (n == 0 ? "本周无课" : n + " 门课") + " · " + time + " 更新";
        // 周日这一列已收起，但真排了课时得让用户知道，否则会以为课表漏课
        // ★ 2026-12：周六这一列已经加回网格与 tab 栏，所以这里只统计**周日**。
        //   以前是把第 6 天和第 7 天的门数加在一起数，周六显示出来之后还把它算进
        //   「已收起」就会重复计数、报出一门其实看得见的课，用户会去找那门
        //   "藏起来的课"却找不到。
        int we = sc.coursesFor(7, sc.week).size();
        if (we > 0) meta += " · 周日另有 " + we + " 门（已收起）";
        return meta;
    }

    private void syncWeekUi() {
        // ★ 原来 weekLabel.setText 与两次 findViewById(...).setEnabled 都不判空。
        //   syncWeekUi 会被 setBusy / applyData / showCachedFirstFrame / stepWeek 反复调用，
        //   其中 setBusy 还在后台回调里被调 —— 一旦这一帧视图树正在重建（换肤 recreate
        //   期间旧实例的 View 已经 detach），findViewById 仍可能拿到 null（或 weekLabel
        //   字段本身为 null），于是刷新回包一到就 NPE，而且是"回包快慢不同才复现"。
        //   现在逐个判空：控件缺失只是少更新一处文案，不影响数据。
        if (weekLabel != null) weekLabel.setText(getString(R.string.week_n, week));
        View prev = findViewById(R.id.wPrev);
        View next = findViewById(R.id.wNext);
        if (prev != null) prev.setEnabled(week > 1 && !busy);
        if (next != null) next.setEnabled(week < totalWeeks && !busy);
    }

    private void setBusy(boolean b) {
        busy = b;
        View prev = findViewById(R.id.wPrev);
        View next = findViewById(R.id.wNext);
        View refresh = findViewById(R.id.btnRefresh);
        if (prev != null) prev.setAlpha(b ? 0.35f : 1f);
        if (next != null) next.setAlpha(b ? 0.35f : 1f);
        if (refresh != null) refresh.setAlpha(b ? 0.4f : 1f);
        syncWeekUi();
    }

    /** 收掉下拉刷新的转圈（所有加载返回路径都要走一次） */
    private void stopRefresh() {
        if (gridRefresh != null) gridRefresh.setRefreshing(false);
        if (dayRefresh != null) dayRefresh.setRefreshing(false);
    }

    private void stepWeek(int delta) {
        int w = week + delta;
        if (w < 1 || w > totalWeeks) return;
        week = w;
        syncWeekUi();
        // ★ 翻到"本次会话已经拉过"的周次：直接拿内存里那份完整数据，
        //   一帧画完、零网络、零磁盘（memSchedule 不碰 Keystore）。
        //   以前这里一律用当前这份数据重画，翻回看过的周次也会先显示
        //   "上一周里恰好也排在这周"的几门课，等网络回来才补齐。
        Schedule known = repo.memSchedule(w);
        if (known != null) {
            // 直接把 data 换成这份：随后网络结果回来时 applyData 会认出来
            // "同一周 + 同样条数"，只换时间戳不重绘，整屏一次都不会闪。
            data = known;
            totalWeeks = Math.max(known.totalWeeks, totalWeeks);
            renderWith(known, w);
            // ★ weekMeta 判空：翻页是最高频的用户操作，这里原来直接 setText，
            //   控件缺失时每翻一周崩一次（且翻得快才容易撞上，看起来又是"概率性"）。
            if (weekMeta != null) weekMeta.setText(metaText(known));
            Logx.i(Logx.CAT_UI, "翻到第 " + w + " 周：内存命中，零网络直出 "
                    + known.courses.size() + " 条");
            // 内存命中就不必再等网络，只在后台轻量校准（静默）
            scheduleWeekLoad();
            prefetchAround(w);
            return;
        }
        // 没拉过的周次：先用当前数据本地快画一遍，翻页"零延迟"；
        // 但**必须**紧接着真的去拉这一周 —— 学校接口 /njwhd/student/curriculum 是
        // 按 week= 参数只返回"那一周"的课程，内存里并没有整学期。
        // 之前这里注释写成"整学期已在内存、翻周纯本地运算、不该再联网"，
        // 于是翻到第 9/10 周就只剩「本周 8 的课表里恰好也排在第 9 周的几门」,
        // 一周只剩三四个块,必须手动下拉刷新才补齐 —— 就是用户报的那个 bug。
        if (data != null) {
            renderWith(data, w);
            // 标题栏给本地推算出来的日期区间（真数据，不是"加载中"）：
            // 用户翻到第 9 周立刻能看到 11/02–11/08，网络回来再补"几门课 · 时间"。
            String range = localRangeMeta(w);
            if (!range.isEmpty() && weekMeta != null) weekMeta.setText(range);
            // 内存里没有这一周 → 现在画的是「上周数据里恰好也排在本周」的那几门，
            // 一定是残缺的。这种情况别等 220ms 防抖，立刻发请求把它补齐。
            scheduleWeekLoad(0);
        } else {
            scheduleWeekLoad();
        }
        prefetchAround(w);
    }

    /**
     * 把当前周次的左右邻居丢到后台预取。
     *
     * <p>学校接口按 week 只返回一周，内存里没有整学期 —— 所以"翻过去只有几个块、
     * 要下拉才补齐"的根因是**翻页那一刻才开始拉**。改成在读当前周时就把 ±1 周
     * 拉好，用户真翻过去时 {@code memSchedule} 直接命中，一帧画完。
     * 预取失败静默忽略，不影响正常翻页路径。
     */
    private void prefetchAround(int w) {
        // ★ 只预取 ±1 时，用户连点两下就跳过了预取窗口，第三周照样得等网络。
        //   实测（_tools/watch_schedule.py 录屏逐帧）第一帧只有 1 门、686ms 后才补齐 3 门。
        //   放宽到 ±3：连翻三周都还在内存里，一帧画完。
        for (int d = -3; d <= 3; d++) {
            int t = w + d;
            if (d == 0 || t < 1 || t > totalWeeks) continue;
            repo.prefetch(t);
        }
    }

    /**
     * 用基准周一本地推算某周的日期区间，形如 {@code "11/02–11/08"}。
     * 翻到还没拉过的周次时先用它顶住标题栏 —— 比"加载中…"有信息量，
     * 也不会让用户以为页面卡住了。推算不出来就返回空串。
     */
    private String localRangeMeta(int w) {
        if (data == null || data.weekMonday == null) return "";
        try {
            java.time.LocalDate mon = data.weekMonday.plusWeeks(w - data.week);
            java.time.format.DateTimeFormatter f =
                    java.time.format.DateTimeFormatter.ofPattern("MM/dd");
            return mon.format(f) + "–" + mon.plusDays(6).format(f);
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 翻周次后的真实拉取：防抖 220ms。
     * 快速连滑 9→10→11 只会拉最终停下来的那一周，不会打出一串并发请求。
     *
     * ★ 静默：这里**不写 weekMeta、不转圈、不置灰**。
     *   以前这里会 `weekMeta.setText("加载中…")`，用户每翻一周就看到
     *   顶部那行字从"10/12–10/18 · 8 门课 · 11:36 更新"闪成"加载中…"，
     *   网络回来再闪回去 —— 内容其实早就画好了，这一闪就是"卡"的全部观感来源。
     *   现在翻周只做本地重绘，网络结果回来时 applyData 直接换 meta，中间不出现任何
     *   "加载"字样。
     */
    private void scheduleWeekLoad() {
        scheduleWeekLoad(WEEK_LOAD_DEBOUNCE_MS);
    }

    /**
     * @param delayMs 0 = 立刻发（内存里没有这一周，越早拉越好，别等防抖）
     */
    private void scheduleWeekLoad(long delayMs) {
        ui.removeCallbacks(pendingWeekLoad);
        if (delayMs <= 0) ui.post(pendingWeekLoad);
        else ui.postDelayed(pendingWeekLoad, delayMs);
    }

    private void jumpThisWeek() {
        // ★ 先拿"这份数据自己的 (week, 真实周一)"反推今天所在周次 —— 零 IO，
        //   而且是自纠正的：哪怕缓存标签被写坏成第 12 周，只要它带着 11/16 那个
        //   真实周一，一减就还原成 8。detectedWeekFast 只在没有数据时兜底。
        Integer w = data != null ? data.weekOfToday() : null;
        if (w == null) w = repo.detectedWeekFast();
        if (w == null) {
            // 连基准周一都没有：交给 Repo 自动定位（week = -1），
            // 它回来时 sc.week 就是真周次，applyData 会把它写进 week/标题栏。
            autoWeekLoad = true;
            load(false, true);
            return;
        }
        week = Math.max(1, Math.min(w, totalWeeks));
        // 「回到本周」必须连"今天"一起回到今天：以前只改周次，
        // 星期还停在用户上次点的那天（经常是周一），点了像没反应。
        int dow = java.time.LocalDate.now().getDayOfWeek().getValue();
        activeDay = Math.max(1, Math.min(dow, shownDaysFor(week)));
        syncWeekUi();
        // 本周这份如果内存里有，先直接上屏 —— 点了立刻变，不等网络。
        Schedule known = repo.memSchedule(week);
        if (known != null) {
            data = known;
            totalWeeks = Math.max(known.totalWeeks, totalWeeks);
            if (dayMode) {
                buildDayTabs();
                renderDayList();
            } else {
                renderWith(known, week);
            }
            // ★ weekMeta 判空：本方法是"回到本周"按钮的整条路径，
            //   布局里没有 weekMeta（或重建瞬间取不到）时原来这里必崩。
            if (weekMeta != null) weekMeta.setText(metaText(known));
        } else {
            // 手里这份是别的一周（比如第 12 周那份）时**不要**拿它按第 8 周重画：
            // 那样会先闪过一片"这天没有课"，等网络回来才补齐。只把周次与日期区间
            // 按本周立好，内容等这一拉回来再填。
            String range = localRangeMeta(week);
            if (!range.isEmpty() && weekMeta != null) weekMeta.setText(range);
        }
        // 回到本周也要真拉一次：本地那份可能不是这一周的数据
        load(false, true);
    }

    private void pickTerm() {
        setBusy(true);
        new Thread(() -> {
            List<JSONObject> terms = null;
            String err = null;
            try {
                terms = repo.terms();
            } catch (Exception e) {
                err = e.getMessage();
            }
            final List<JSONObject> f = terms;
            final String ferrT = err;
            ui.post(() -> {
                if (!isAlive()) return;
                setBusy(false);
                if (f == null || f.isEmpty()) { toast(ferrT == null ? "没有学期数据" : ferrT); return; }
                String[] names = new String[f.size()];
                for (int i = 0; i < f.size(); i++) {
                    names[i] = f.get(i).optString("name")
                            + (f.get(i).optBoolean("current") ? "（当前）" : "");
                }
                dismissTerm();
                // ★ 学期选择原来是系统列表弹窗（setSingleChoiceItems / setItems 的等价物），
                //   KbDialog 没有列表 API，所以用 custom() 自己塞一列可点 TextView。
                //   单选语义靠"当前项高亮 + 点完立即关窗"实现，不用 RadioGroup：
                //   这个列表本身就是一次性选择，多一个 Radio 反而要用户再点"确定"，
                //   比原来点一下就走多一步。
                final String currentId = repo.currentTermId();
                final LinearLayout list = new LinearLayout(this);
                list.setOrientation(LinearLayout.VERTICAL);
                for (int i = 0; i < f.size(); i++) {
                    final int which = i;
                    final boolean sel = currentId != null
                            && currentId.equals(f.get(i).optString("id"));
                    TextView row = new TextView(this);
                    row.setText(names[i]);
                    row.setTextSize(14.5f);
                    row.setPadding(dp(14), dp(13), dp(14), dp(13));
                    row.setBackground(termRowBg(sel));
                    row.setTextColor(sel ? Skin.brand(this) : getColor(R.color.text_main));
                    if (sel) row.setTypeface(null, android.graphics.Typeface.BOLD);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT);
                    if (i > 0) lp.topMargin = dp(6);
                    row.setLayoutParams(lp);
                    row.setOnClickListener(v -> {
                        // ★ custom() 塞进去的 View 不归 KbDialog 的按钮管辖 ——
                        //   "点按钮自动关窗"只作用于 primary/ghost/danger 画出来的
                        //   TextView，所以这里必须自己收窗。
                        // ★ 不收窗的话，用户选完学期弹窗还挂在上面，看起来像没响应。
                        //   不引 holder：lambda 是用户点下去才执行的，那时 show() 早已
                        //   返回，直接调 dismissTerm() 即可（它自己判空 + try/catch）。
                        dismissTerm();
                        // ★ which 恒在 0..names.length-1（本循环内生成）；
                        //   这里再夹一次纯属防将来把 f 换成共享字段后忘记同步。
                        if (which < 0 || which >= f.size()) return;
                        repo.setTermId(f.get(which).optString("id"));
                        // ★ termChip 判空：这个 lambda 是用户点下去才执行的，
                        //   期间配色重建可能已经把这个实例的 View 树换掉。
                        if (termChip != null) termChip.setText(names[which]);
                        load(true);
                    });
                    list.addView(row);
                }

                termDialog = KbDialog.create(this)
                        .icon(R.drawable.ic_event)
                        .title(getString(R.string.sch_term))
                        // ★ 套一层限高 ScrollView，最多露 6 行，超出滚动。
                        //   6 行 ≈ 300dp：加上卡片上下内边距、标题、图标与取消按钮，
                        //   整窗约 520dp，640dp 的窄屏也放得下（7 行就贴边了）。
                        .custom(wrapInScroll(list, 6))
                        .ghost(getString(R.string.cancel), null)
                        .show();
            });
        }, "kb-terms").start();
    }

    // ------------------------------------------------------------ 渲染

    /**
     * 今天对应的星期（1..7）；查看的不是本周时返回 0（不高亮）。
     * 否则翻到第 5 周还会把"周五"标成今天，容易看错日子。
     *
     * ★ 用 {@link Repo#detectedWeekFast()}：只读内存。
     *   这个方法在 onDraw 前后会被反复调用（画网格 / 建星期栏 / 切视图），
     *   以前走的是 detectedWeek()，冷启动那一下内存里还没有值 → 直接落到
     *   peekSchedule → 磁盘解密 + 解析整份课表，全在主线程上，
     *   表现就是"点进课表先顿一下、翻页偶尔掉帧"。拿不到就当作不是本周，
     *   后台 warmUp 填好之后会重画一次，视觉上无感。
     */
    private int todayDowIfCurrentWeek() {
        Integer real = repo.detectedWeekFast();
        if (real == null || real != week) return 0;
        return java.time.LocalDate.now().getDayOfWeek().getValue();
    }

    private void renderGrid() {
        // ★ data 还没到（冷启动首帧）时不要显示空态文案：
        //   以前这里直接 empty.setVisibility(VISIBLE)，用户点进课表先看到
        //   "这天没有课 / 暂无课表"闪一下，缓存几十毫秒后才被真实内容顶掉，
        //   观感上就是"页面卡了一下才出来"。数据为空只代表"还不知道"，不代表"没课"。
        // ★ 另外 grid / empty 都可能为 null（布局缺 id）：原来两个分支都直接解引用，
        //   这里统一判空 —— 少了网格控件，按天列表仍然可用。
        if (data == null) {
            if (empty != null) empty.setVisibility(View.GONE);
            return;
        }
        if (empty != null) empty.setVisibility(View.GONE);
        if (grid != null) grid.setData(data, week, todayDowIfCurrentWeek());
    }

    /** 用当前数据按另一周次重画（本地重算，不等网络） */
    private void renderWith(Schedule sc, int w) {
        // ★ 防御：sc 为 null（调用方在后台回包被丢弃后仍走到了这里）时，
        //   buildDayTabs/renderDayList 还能靠 data 兜，但 grid.setData(null,...)
        //   会在 rebuildBlocks 里 clear 后直接 return，屏幕变空白而不是崩 —— 可接受；
        //   真正的风险是下面的 weekLabel.setText，所以先判 weekLabel。
        if (dayMode) {
            buildDayTabs();
            renderDayList();
        } else if (grid != null) {
            grid.setData(sc, w, todayDowIfCurrentWeek());
        }
        if (weekLabel != null) weekLabel.setText(getString(R.string.week_n, w));
    }

    /**
     * 星期 tab 栏。
     *
     * ★ 以前每次切视图/切周次/切星期都 `dayTabs.removeAllViews()` + new 7 个 TextView
     *   + 重新 setPadding/setTypeface/setBackgroundResource —— 一次切换要新建 7 个 View、
     *   走 7 轮 measure/layout，用户点「网格 / 按天」时就能感到一顿。
     *   现在只在数量不匹配时建一次，之后就地改文字与背景，切视图零分配。
     */
    private void buildDayTabs() {
        String[] names = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};
        int todayDow = todayDowIfCurrentWeek();
        final int shown = shownDaysFor(week);
        // 收起周日（以及将来若再收紧到周五）后，如果当前选中的正好是被收起的那天，
        // 回落到最后一格，否则 tab 栏没有选中项、列表还停在一个看不见的日子里。
        // ★ 2026-12：shown 由 5 → 6，这条判断自动跟着走（activeDay=6 现在合法、不再被裁）。
        if (activeDay > shown) activeDay = shown;
        if (activeDay < 1) activeDay = 1;
        // ★ 原来这里直接 dayTabs.getChildCount() / addView(...)：dayTabs 为 null
        //   （布局缺这个 id、或换肤重建后拿到了残缺的 View 树）时立刻 NPE。
        //   tab 栏缺席只是少了切换入口，列表本身照常能画，所以先退出。
        if (dayTabs == null) return;
        // ★ 周六默认显示、周日默认收起：手机上一排 6 个胶囊才排得下，
        //   周日绝大多数周次没课，占着位置还把工作日压窄。
        //   课程数据一条不删，只是不显示空的那一天。
        if (dayTabs.getChildCount() != shown) {
            dayTabs.removeAllViews();
            for (int d = 1; d <= shown; d++) {
                TextView tv = new TextView(this);
                // ★ 6 个 tab 等分屏宽（393dp 屏每格约 (393-20-6*4)/6 ≈ 58dp），
                //   字号 12sp → 11.5sp、rightMargin 5dp → 4dp：
                //   第二行是「10/19 · 2」这种 9 个字符的串，12sp 下在 58dp 里会折成
                //   第三行把 tab 撑高、整条栏跳动；11.5sp + 4dp 边距刚好一行放下。
                //   maxLines 仍是 2（「周一」+「10/19 · 2」），排版结构不变。
                tv.setTextSize(11.5f);
                tv.setGravity(android.view.Gravity.CENTER);
                tv.setLineSpacing(dp(1), 1f);
                tv.setMaxLines(2);
                // ★ 极窄屏（320dp 及以下）6 格时第二行「10/19 · 2」仍可能超宽。
                //   加省略号而不是硬裁：硬裁会显示成「10/19 ·」，看着像课数丢了；
                //   省略号明确交代"这里被截断了"。不影响行数与栏高（仍是 maxLines=2）。
                tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                tv.setPadding(dp(2), dp(7), dp(2), dp(7));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                lp.rightMargin = dp(4);
                tv.setLayoutParams(lp);
                final int fd = d;
                tv.setOnClickListener(v -> setActiveDay(fd));
                dayTabs.addView(tv);
            }
        }
        for (int d = 1; d <= shown; d++) {
            // ★ 原来这里是 `TextView tv = (TextView) dayTabs.getChildAt(d - 1);` 之后直接
            //   tv.getText() / tv.setText()。两种崩法：
            //   ① getChildAt 越界返回 null —— 上面那段 removeAllViews+addView 的循环只要
            //      一次没跑到 shown（重建期间被别的回调打断、或 addView 抛过异常），
            //      childCount 就少于 shown，强转 null 得 null，下一行 tv.getText() 立刻 NPE；
            //   ② 子 View 若不是 TextView，强转抛 ClassCastException。
            //   现在按 childCount 截断 + null 判 + instanceof 判，缺的那格跳过。
            if (d - 1 >= dayTabs.getChildCount()) break;
            View child = dayTabs.getChildAt(d - 1);
            if (!(child instanceof TextView)) continue;
            TextView tv = (TextView) child;
            int n = data == null ? 0 : data.coursesFor(d, week).size();
            String date = data == null ? null : data.weekDates.get(d);
            String label = names[d - 1] + "\n" + (date != null ? date : "")
                    + (n > 0 ? " · " + n : "");
            // 文字没变就别再 setText（setText 内部会 requestLayout，整条 tab 栏重排）
            CharSequence cur = tv.getText();
            if (cur == null || !label.contentEquals(cur)) tv.setText(label);
            boolean active = d == activeDay;
            tv.setBackgroundResource(active ? R.drawable.bg_pill_active : R.drawable.bg_pill_idle);
            tv.setTextColor(active ? getColor(android.R.color.white)
                    : (d == todayDow ? Skin.todayText(this) : getColor(R.color.text_main)));
            tv.setTypeface(null, active ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);
        }
    }

    /**
     * 这一天要显示几个星期 tab：固定周一到周六（6 个）。
     *
     * ★ 2026-12 改：原来是 5 个（周一~周五）。贵校周六经常是调课/补课日
     *   （「周六补周一的课」那种周次），把周六整列藏掉会让用户以为课表漏课。
     *   周日仍然不显示：周末两天里它几乎没有课，留着只是白占一格。
     *
     * ★ 周日真排了课也**不**会丢：课程数据一条不删，只影响 tab 与列的个数，
     *   那一门会在 weekMeta 里以「周日另有 N 门（已收起）」提示出来，数据可查。
     *
     * ★ 列数只跟"产品要求 + 屏宽"有关，**不看某一周有没有课** ——
     *   否则翻到"周六有课"的周次时 tab 栏会从 5 格变 6 格、每格宽度跳一档，
     *   看起来就是"翻页时 tab 栏抽了一下"。参数 w 保留给将来按周自适应用。
     */
    private int shownDaysFor(int w) {
        return 6;
    }

    private void setActiveDay(int d) {
        activeDay = Math.max(1, Math.min(shownDaysFor(week), d));
        buildDayTabs();
        renderDayList();
        // ★ 原来这里直接 dayList.scrollToPosition(0)：dayList 为 null 时 NPE
        //   （setActiveDay 会被 tab 点击、左右滑动手势、jumpThisWeek 三处调用，
        //   任何一处布局缺失都是必崩，而三处触发的时机不同 → 看起来像"有时崩"）。
        if (dayList != null) dayList.scrollToPosition(0);
    }

    private void renderDayList() {
        adapterItems.clear();
        // ★ data / activeDay / week 三者任一越界，coursesFor 里会空转甚至 NPE；
        //   这里统一夹一次，保证传下去的参数永远在 Schedule 能接受的范围内。
        final int day = Math.max(1, Math.min(7, activeDay));
        final int wk = Math.max(1, week);
        if (data != null) {
            adapterItems.addAll(data.coursesFor(day, wk));
        }
        boolean has = !adapterItems.isEmpty();
        // data == null 只代表"还没读到缓存"，不代表"这天没课"：
        // 这时候显示空态文案会闪一下，等首帧数据到了又被顶掉。
        if (empty != null) {
            empty.setVisibility((has || data == null) ? View.GONE : View.VISIBLE);
            empty.setText(has ? "" : getString(R.string.sch_empty_day));
        }
        // ★ 内容一模一样时不 notifyDataSetChanged。
        //   切回同一个星期、或缓存先画一遍再被网络结果覆盖，列表项其实没变，
        //   全量重绑会把每张卡重新 setText 一次，滑动中都能看到跳。
        StringBuilder sig = new StringBuilder();
        sig.append(activeDay).append('|').append(week).append('|');
        for (Course c : adapterItems) {
            if (c == null) continue;      // 防御：理论上不会有，但签名拼接不能因一条脏数据整页崩
            sig.append(c.name).append(',').append(c.startSection).append(',').append(c.endSection)
                    .append(',').append(c.room).append(';');
        }
        String s = sig.toString();
        // ★ 关键修正：原来这里是
        //     if (s.equals(dayListSig)) return;
        //     ((DayAdapter) dayList.getAdapter()).notifyDataSetChanged();
        //   两个问题：
        //   ① 签名相同就 return —— 但上面 adapterItems 已经被 clear + 重新 fill 过了，
        //      于是"列表数据换了、adapter 却没收到通知"，之后任何一次
        //      onBindViewHolder 拿到的下标都可能超出 adapterItems 的实际长度
        //      （RecyclerView 还按旧 itemCount 布局），INVALID 位置 → IndexOutOfBounds。
        //      这就是"同一周里翻来翻去，偶尔崩一次"的直接来源。
        //   ② dayList.getAdapter() 可能是 null（换肤 recreate 过程中字段与 View 树不同步、
        //      或 setAdapter 还没跑到），强转 null 再 notifyDataSetChanged 直接 NPE。
        //   现在：先拿到 adapter，拿不到就只记签名不通知；能拿到就无条件同步一次
        //   —— 数据变了必须通知，签名只用来决定"要不要跳过"没有意义。
        RecyclerView.Adapter<?> ad = dayList == null ? null : dayList.getAdapter();
        if (!(ad instanceof DayAdapter)) return;
        dayListSig = s;
        ad.notifyDataSetChanged();
    }

    /** 按天列表内容签名：内容不变就不重绑 */
    private String dayListSig;

    private final List<Course> adapterItems = new ArrayList<>();

    private class DayAdapter extends RecyclerView.Adapter<VH> {
        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new VH(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_course_day, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int pos) {
            // ★ 原来这里是 `Course c = adapterItems.get(pos);` 直接取 —— 没有任何边界判断。
            //   RecyclerView 的绑定发生在布局阶段（下一帧），而 adapterItems 是主线程随时
            //   可改的 ArrayList：renderDayList 先 clear() 再 addAll()，中间若有一次
            //   "数据变了但没通知"（就是上面签名早退那个 bug），RecyclerView 仍按旧的
            //   itemCount 布局，pos 就会 >= adapterItems.size() → IndexOutOfBoundsException。
            //   现在越界直接空绑定（把卡片显示成占位），等下一次 notify 重排即可自愈。
            if (pos < 0 || pos >= adapterItems.size()) {
                h.sec.setText("");
                h.time.setText("");
                h.name.setText("");
                h.room.setText("");
                h.teacher.setText("");
                h.teacher.setVisibility(View.GONE);
                h.off.setVisibility(View.GONE);
                h.card.setOnClickListener(null);
                return;
            }
            Course c = adapterItems.get(pos);
            if (c == null) {           // 防脏数据：空条目显示为空白卡，不参与任何字段访问
                h.sec.setText("");
                h.time.setText("");
                h.name.setText("");
                h.room.setText("");
                h.teacher.setText("");
                h.teacher.setVisibility(View.GONE);
                h.off.setVisibility(View.GONE);
                h.card.setOnClickListener(null);
                return;
            }
            // ★ 字段级判空：Course 的 String 字段默认 ""（Parser 保证），但 color 可 null，
            //   且一旦哪天换成别的构造来源（反序列化、外部 new）就可能整片为 null。
            //   这里用本地变量兜底，避免 h.time.setText(c.startTime + ...) 拼出 "null"。
            final String startTime = c.startTime == null ? "" : c.startTime;
            final String endTime = c.endTime == null ? "" : c.endTime;
            final String teacher = c.teacher == null ? "" : c.teacher;
            final String name = c.name == null ? "" : c.name;
            h.sec.setText(c.startSection == c.endSection
                    ? "第" + c.startSection + "节"
                    : getString(R.string.sch_section, c.startSection, c.endSection));
            h.time.setText(startTime.isEmpty() ? "" : startTime + "\n" + endTime);
            h.name.setText(name);
            h.room.setText(Campus.describe(c.room));
            h.teacher.setText(teacher.isEmpty() ? "" : "教师：" + teacher);
            h.teacher.setVisibility(teacher.isEmpty() ? View.GONE : View.VISIBLE);
            boolean inWeek = c.inWeek(week);
            h.off.setVisibility(inWeek ? View.GONE : View.VISIBLE);
            // ★ 去掉按课程名散列的彩色块：统一用品牌色系的强调条 + 中性卡片底，
            //   翻周/换课不再"彩虹乱跳"，阅读更安静。
            int barColor = inWeek ? Skin.brand(ScheduleActivity.this) : getColor(R.color.line);
            h.bar.setBackgroundColor(barColor);
            h.card.setCardBackgroundColor(inWeek
                    ? getColor(R.color.card) : getColor(R.color.card));
            h.card.setOnClickListener(v -> showDetail(c, c.day, week));
        }

        @Override
        public int getItemCount() { return adapterItems.size(); }
    }

    private static class VH extends RecyclerView.ViewHolder {
        final com.google.android.material.card.MaterialCardView card;
        final View bar;
        final TextView sec, time, name, room, teacher, off;
        VH(View v) {
            super(v);
            card = (com.google.android.material.card.MaterialCardView) v;
            bar = v.findViewById(R.id.colorBar);
            sec = v.findViewById(R.id.cSec);
            time = v.findViewById(R.id.cTime);
            name = v.findViewById(R.id.cName);
            room = v.findViewById(R.id.cRoom);
            teacher = v.findViewById(R.id.cTeacher);
            off = v.findViewById(R.id.cOff);
        }
    }

    // ------------------------------------------------------------ 详情（底部吸附弹窗）

    /**
     * 课程详情：从屏幕底部滑上来的吸附弹窗，固定占屏幕下方约 1/3，
     * 可下拉关闭（不再用居中的 AlertDialog）。
     * 网格与按天列表共用这一个入口。
     */
    private void showDetail(Course c, int day, int wk) {
        // ★ 原来这里一进来就 content.findViewById(R.id.sheetTitle)).setText(c.name)：
        //   ① c 为 null（网格的 Block 里 course 字段理论上非空，但 adapterItems 一旦混进
        //      过空条目、或点击回调跨了一次数据替换）→ 立刻 NPE；
        //   ② 后面还有 c.teacher.isEmpty()、c.startTime.isEmpty() 两处 —— Course 的
        //      String 字段默认 ""，但只要对象来自反序列化/外部构造就是 null，同样 NPE。
        //   弹窗本身是"看一眼详情"，没有任何理由为了展示它把整页崩掉，所以这里全部兜住。
        if (!isAlive() || c == null) return;
        final String name = c.name == null ? "" : c.name;
        final String teacher = c.teacher == null ? "" : c.teacher;
        final String room = c.room == null ? "" : c.room;
        final String startTime = c.startTime == null ? "" : c.startTime;
        final String endTime = c.endTime == null ? "" : c.endTime;
        View content = getLayoutInflater().inflate(R.layout.sheet_course_detail, null);
        TextView sheetTitle = content.findViewById(R.id.sheetTitle);
        if (sheetTitle != null) sheetTitle.setText(name);
        LinearLayout rows = content.findViewById(R.id.sheetRows);
        if (rows == null) return;      // 布局里没有容器就没什么可填的，直接不出弹窗
        rows.removeAllViews();
        // 只留真正有用的三项（周次/日期已按需求去掉）
        addDetailRow(rows, R.drawable.ic_user,
                teacher.isEmpty() ? getString(R.string.dt_empty) : teacher);
        addDetailRow(rows, R.drawable.ic_pin, Campus.describe(room));
        // 地点行下面：一键带路 —— 智能定位这间教室在地图的哪栋楼
        if (!room.trim().isEmpty()) {
            TextView where = new TextView(this);
            where.setText(getString(R.string.dt_where_is, Campus.describe(room)));
            where.setTextColor(Skin.brand(this));
            where.setTextSize(13f);
            where.setPadding(dp(28), dp(6), 0, dp(2));
            where.setOnClickListener(v -> {
                Intent it = new Intent(this, CampusMapActivity.class);
                it.putExtra(CampusMapActivity.EXTRA_FOCUS_ROOM, room);
                startActivity(it);
            });
            rows.addView(where);
        }
        // ★ 节次与时间自己拼，不再调 c.sectionText() / c.timeText()：
        //   前者只用 int 字段（安全），后者内部是 `startTime.isEmpty()` ——
        //   startTime 为 null 时那一行就是 NPE。本地已经兜过空的 startTime/endTime
        //   才是唯一可信的来源，所以这里直接用它们拼。
        addDetailRow(rows, R.drawable.ic_clock,
                (c.startSection == c.endSection
                        ? "第" + c.startSection + "节"
                        : "第" + c.startSection + "-" + c.endSection + "节")
                        + (startTime.isEmpty() ? "" : "  " + startTime
                        + (endTime.isEmpty() ? "" : "-" + endTime)));

        dismissDetail();
        final com.google.android.material.bottomsheet.BottomSheetDialog sheet =
                new com.google.android.material.bottomsheet.BottomSheetDialog(this);
        detailSheet = sheet;
        sheet.setContentView(content);
        sheet.setOnShowListener(d -> {
            View bottom = sheet.findViewById(
                    com.google.android.material.R.id.design_bottom_sheet);
            if (bottom == null) return;
            // 固定成"屏幕下方的三分之一"：贴底出现，不占满整屏、也不居中
            int h = Math.round(getResources().getDisplayMetrics().heightPixels / 3f);
            ViewGroup.LayoutParams lp = bottom.getLayoutParams();
            lp.height = h;
            bottom.setLayoutParams(lp);
            com.google.android.material.bottomsheet.BottomSheetBehavior<View> bh =
                    com.google.android.material.bottomsheet.BottomSheetBehavior.from(bottom);
            bh.setPeekHeight(h);
            bh.setState(com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED);
        });
        sheet.show();
    }

    /** 详情里的一行：小图标 + 值 */
    private void addDetailRow(LinearLayout parent, int iconRes, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(11), 0, 0);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);

        android.widget.ImageView icon = new android.widget.ImageView(this);
        icon.setImageResource(iconRes);
        icon.setColorFilter(Skin.brand(this));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(17), dp(17));
        ilp.rightMargin = dp(11);
        icon.setLayoutParams(ilp);
        row.addView(icon);

        TextView val = new TextView(this);
        val.setText(value);
        val.setTextColor(getColor(R.color.text_main));
        val.setTextSize(14.5f);
        val.setLineSpacing(dp(2), 1f);
        val.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(val);
        parent.addView(row);
    }

    private void toast(String s) {
        if (s != null && isAlive()) Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
    private int dp(int v) { return (int)(v * getResources().getDisplayMetrics().density + 0.5f); }

    /**
     * 把自定义 View 套进一个限高可滚的 ScrollView。
     *
     * <p>★ 为什么需要：{@code dialog_kb_common.xml} 的 {@code kbDialogCustom} 是
     *   {@code wrap_content} 的 FrameLayout，<b>本身不滚</b>。正文区
     *   （kbDialogScroll）有 330dp 限高，custom 区没有 —— 学期条数一多
     *   （专插本、往届学期常常十几个），卡片会长出屏幕，底部条目和"取消"
     *   一起被顶没，用户只当弹窗坏了。这个缺口只能在调用侧补。
     *
     * <p>★ 为什么在 {@code onMeasure} 里封顶、而不是 {@code setLayoutParams}：
     *   {@link KbDialog.Builder#custom(View)} 内部用的是
     *   {@code customBox.addView(v, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))}——
     *   传参式 addView 会<b>覆盖</b>我们事先设的 LayoutParams，写在 setLayoutParams 上的
     *   高度限制会被悄无声息地丢掉。只有改写测量过程才拦得住。
     *
     * <p>★ 用 {@code AT_MOST} 而不是固定值：条数少于上限时仍然 wrap_content，
     *   不会在列表很短的时候留一大块空白。
     */
    private View wrapInScroll(View content, int maxVisible) {
        // 每行 ≈ 上下 padding 各 13dp + 一行 14.5sp 文字，再加 6dp 行距
        final int maxPx = (dp(44) + dp(6)) * maxVisible;
        android.widget.ScrollView sv = new android.widget.ScrollView(this) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                super.onMeasure(widthSpec,
                        View.MeasureSpec.makeMeasureSpec(maxPx, View.MeasureSpec.AT_MOST));
            }
        };
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.addView(content, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    /**
     * 学期列表每一行的底：选中态用品牌淡底（{@code ?attr/kb_brand_soft} 的等价色），
     * 未选中透明；外面再包一层 ripple，按下有反馈。
     *
     * <p>★ 为什么要包 ripple：系统列表弹窗自带按下高亮，换成自绘 TextView 之后
     *   如果不补，点下去屏幕毫无反应，用户会怀疑没点中而重复点。
     *
     * <p>★ 为什么在代码里 new 而不是加 drawable xml：本次改动只允许动这五个
     *   Java 文件，新增 res 属于越界；且选中色必须跟着换肤走，
     *   {@link Skin#brandSoft} 已经把 ?attr 解析好了。
     */
    private android.graphics.drawable.Drawable termRowBg(boolean selected) {
        android.graphics.drawable.GradientDrawable shape =
                new android.graphics.drawable.GradientDrawable();
        shape.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        shape.setCornerRadius(dp(10));
        shape.setColor(selected ? Skin.brandSoft(this) : android.graphics.Color.TRANSPARENT);
        // mask 用同一形状，ripple 才不会溢出圆角
        android.graphics.drawable.GradientDrawable mask =
                new android.graphics.drawable.GradientDrawable();
        mask.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        mask.setCornerRadius(dp(10));
        mask.setColor(android.graphics.Color.WHITE);
        return new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x22808080), shape, mask);
    }

    /**
     * 安全地给某个 id 挂点击：控件缺失就跳过，不让一次找不到 View 就整页崩。
     *
     * <p>原来 onCreate 里是 9 行 `findViewById(id).setOnClickListener(...)`，
     * 任何一行返回 null 都是主线程 NPE —— 而这一页经历过「换肤 recreate」，
     * 重建瞬间的 View 树并不保证齐全，这就是"有时一进来就崩"的来源之一。
     */
    private void bindClick(int id, View.OnClickListener l) {
        View v = findViewById(id);
        if (v == null || l == null) return;
        v.setOnClickListener(l);
    }

    /** 收掉学期弹窗；已经不在或已销毁时调用也安全 */
    private void dismissTerm() {
        if (termDialog != null) {
            try { termDialog.dismiss(); } catch (Exception ignored) { }
            termDialog = null;
        }
    }

    /** 收掉课程详情底 sheet；同上 */
    private void dismissDetail() {
        if (detailSheet != null) {
            try { detailSheet.dismiss(); } catch (Exception ignored) { }
            detailSheet = null;
        }
    }

    /** 收掉重新登录弹窗；同上 */
    private void dismissAuth() {
        if (authDialog != null) {
            try { authDialog.dismiss(); } catch (Exception ignored) { }
            authDialog = null;
        }
    }

    /**
     * ★ 闪退的真正触发点（2026-11-16）：配色重建走 recreate()，旧实例在 onDestroy
     *   之后仍在跑后台线程回调。那些回调里 new AlertDialog(...).show() 会去
     *   拿旧 Activity 的窗口 token —— 已经失效 → BadTokenException，进程直接挂。
     *   光加 isAlive() 判据还不够：判据和 show() 之间有几十微秒窗口，而且
     *   BottomSheetDialog / Toast 也各自持窗口。所以 onDestroy 里除了置位
     *   destroyed，还要主动把已经弹出来的两个对话框收掉、把 ui 队列清空。
     */
    @Override
    protected void onDestroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        dismissTerm();
        dismissAuth();
        dismissDetail();
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 预览退出后本页可能还是预览色，比对一次，不一致就重建
        Skin.maybeRefresh(this);
    }

}
