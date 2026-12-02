package cn.edu.sdpt.kebiao.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.widget.NestedScrollView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.google.android.material.card.MaterialCardView;

import java.util.ArrayList;
import java.util.List;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.AutoLogin;
import cn.edu.sdpt.kebiao.core.Campus;
import cn.edu.sdpt.kebiao.core.CampusException;
import cn.edu.sdpt.kebiao.core.Logx;
import cn.edu.sdpt.kebiao.core.Occurrence;
import cn.edu.sdpt.kebiao.core.Repo;
import cn.edu.sdpt.kebiao.core.Schedule;
import cn.edu.sdpt.kebiao.notify.ReminderScheduler;
import cn.edu.sdpt.kebiao.core.TokenStore;
import cn.edu.sdpt.kebiao.core.Skin;

/**
 * 主页：今日课程卡 + 功能入口，分三页用底部导航切换。
 *
 * 设计要点（对应需求）：
 *   · 一屏别堆满：首页只放课表 / 校区指引两个入口，其余功能进「更多功能」页
 *   · 功能分区：更多功能按教务教学 / 智慧学工 / 学校通知 / 校园服务 / 系统与账号 分组，
 *     第一屏就能看全，不用滚三屏找按钮
 *   · 关于独立成页：版本、数据来源、隐私说明、检查更新、权限检查都在这里，
 *     连续点击标题 5 次仍可进入开发者模式（入口逻辑原样保留）
 *   · 进入课表要"丝滑"：主页顺手把课表预热进缓存，点开直接出画面
 *   · 通知权限必开：未授权时挂一条醒目的提示卡，点一下就跳系统设置
 *   · 首次登录之后不该再让人登录：令牌过期先静默续期（见 gateOrProceed）
 */
public class MainActivity extends AppCompatActivity {

    public static final String EXTRA_JUMP_TODAY = "jump_today";
    public static final String EXTRA_FORCE_LOGIN = "force_login";

    private Repo repo;
    private Handler ui;
    private SwipeRefreshLayout refresh;
    private android.widget.LinearLayout cardsHome;
    /** 更多功能页的内容容器（分区 + 瓦片，代码里动态铺） */
    private android.widget.LinearLayout moreContent;
    private android.widget.LinearLayout tipsBox;
    private TextView todayWeek, homeTitle, homeDate;
    private View statusDot;
    private android.widget.LinearLayout todaySlots;
    /** 顶部状态区：什么时候上课/下课、下一节是什么、在哪 */
    private TextView statusTitle, statusHint, statusRoom;
    private android.view.View statusRoomRow;
    private android.widget.ProgressBar statusProgress;
    private MaterialCardView todayCard;
    private android.view.View paneMore, paneAbout, header;
    private TextView aboutName, aboutSlogan, aboutVersion, aboutDevState, aboutDevHint;
    private android.widget.LinearLayout aboutActions;
    /** 首页「学校公告」卡：列表容器 + 右上角「全部」胶囊 + 卡片本体 */
    private android.widget.LinearLayout homeNoticeList;
    private TextView homeNoticeMore;
    private View homeNoticeCard;
    /** 公告区当前渲染签名：内容没变就不重建，避免切页白闪 */
    private String noticeSignature;
    /** 公告是否正在拉取 / 拉取失败，供点击重试用 */
    private boolean noticeLoading, noticeFailed;
    private com.google.android.material.bottomnavigation.BottomNavigationView bottomNav;
    /** 配色预览提示条（只在预览态可见，见 {@code Skin.previewing()}）。 */
    private View pvBar;

    /** 底部导航的三页：首页 / 更多功能 / 关于 */
    private static final int PAGE_HOME = 0, PAGE_MORE = 1, PAGE_ABOUT = 2;
    private int page = PAGE_HOME;

    /**
     * 瓦片索引：titleRes → 瓦片根 View。
     * 用于在 {@link #renderCards()} 里回填角标（登录状态、课表周次、提醒状态），
     * 不必每次遍历整棵树。
     */
    private final java.util.LinkedHashMap<Integer, View> tiles = new java.util.LinkedHashMap<>();

    /**
     * 今日卡 / 提示区的"结构签名"。内容与上次渲染完全一致时，render 方法直接返回，
     * 不再 removeAllViews() + 重新 inflate —— 这是切页"静默刷新"的核心。
     * 首次渲染为 null，必然走完整流程。
     */
    private String slotsSignature;
    private String tipsSignature;
    private String cardsSignature;

    private boolean pendingForceLogin;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 换肤：必须在 setContentView 之前 —— View 在 inflate 时就把
        // ?attr/kb_xxx 解析成具体颜色了，之后再叠主题不会重画。
        Skin.apply(this);
        setContentView(R.layout.activity_main);
        Skin.mark(this);
        ui = new Handler(Looper.getMainLooper());
        repo = Repo.get(this);

        refresh = findViewById(R.id.refresh);
        cardsHome = findViewById(R.id.cardsHome);
        moreContent = findViewById(R.id.moreContent);
        tipsBox = findViewById(R.id.tips);
        todaySlots = findViewById(R.id.todaySlots);
        todayWeek = findViewById(R.id.todayWeek);
        todayCard = findViewById(R.id.todayCard);
        paneMore = findViewById(R.id.paneMore);
        paneAbout = findViewById(R.id.paneAbout);
        header = findViewById(R.id.header);
        homeTitle = findViewById(R.id.homeTitle);
        homeDate = findViewById(R.id.homeDate);
        statusDot = findViewById(R.id.homeStatusDot);
        statusTitle = findViewById(R.id.homeStatusTitle);
        statusHint = findViewById(R.id.homeStatusHint);
        statusRoom = findViewById(R.id.homeStatusRoom);
        statusRoomRow = findViewById(R.id.homeStatusRoomRow);
        statusProgress = findViewById(R.id.homeStatusProgress);
        aboutName = findViewById(R.id.aboutName);
        aboutSlogan = findViewById(R.id.aboutSlogan);
        aboutVersion = findViewById(R.id.aboutVersion);
        aboutDevState = findViewById(R.id.aboutDevState);
        aboutDevHint = findViewById(R.id.aboutDevHint);
        aboutActions = findViewById(R.id.aboutActions);
        bindAboutGithub();
        homeNoticeList = findViewById(R.id.homeNoticeList);
        homeNoticeMore = findViewById(R.id.homeNoticeMore);
        homeNoticeCard = findViewById(R.id.homeNoticeCard);
        bottomNav = findViewById(R.id.bottomNav);
        // 配色预览条：预览态下让用户能在这里直接保存或退出，不用再跑回配色页
        pvBar = findViewById(R.id.previewBar);
        if (pvBar != null) {
            pvBar.findViewById(R.id.pvBarApply).setOnClickListener(v -> {
                int pvId = Skin.previewId();
                boolean pal = cn.edu.sdpt.kebiao.core.Palette.previewing();
                boolean changed = Skin.commitPreview(this);
                // ★ 渐变调色板的预览也要在这里能保存 —— 否则用户在首页看到
                //   「正在预览自定义渐变」，点保存却只存了配色方案，渐变丢了。
                if (pal) changed |= cn.edu.sdpt.kebiao.core.Palette.commit(this);
                if (pvId >= 0) {
                    toast(getString(R.string.skin_applied, Skin.byId(pvId).name));
                } else if (pal) {
                    toast(getString(R.string.palette_applied));
                }
                if (changed) recreate();
            });
            pvBar.findViewById(R.id.pvBarCancel).setOnClickListener(v -> {
                // 退出预览：两个预览源都要清掉，否则点「退出」只退了一半
                Skin.endPreview();
                cn.edu.sdpt.kebiao.core.Palette.endPreview();
                recreate();
            });
        }
        bottomNav.setOnItemSelectedListener(item -> {
            int id = item.getItemId();
            if (id == R.id.nav_more) showPage(PAGE_MORE);
            else if (id == R.id.nav_about) showPage(PAGE_ABOUT);
            else showPage(PAGE_HOME);
            return true;
        });
        // 顶栏地图圆钮：一键进校园地图
        findViewById(R.id.btnHeaderMap).setOnClickListener(v ->
                startActivity(new Intent(this, CampusMapActivity.class)));

        // 首页公告：右上「全部」与整卡都进公告列表；失败态点卡片重试
        if (homeNoticeMore != null) homeNoticeMore.setOnClickListener(v -> openNotices());
        if (homeNoticeCard != null) homeNoticeCard.setOnClickListener(v -> {
            if (noticeFailed) loadHomeNotices(true);
            else openNotices();
        });

        buildCards();

        todayCard.setOnClickListener(v -> openSchedule(false));

        Skin.tintRefresh(refresh, this);
        refresh.setOnRefreshListener(() -> {
            background(() -> {
                try {
                    repo.refresh(true);
                    ReminderScheduler.rescheduleAll(this);
                } catch (CampusException e) {
                    if (e.isAuthFailure()) needLogin(e.getMessage());
                    else ui.post(() -> toast(e.getMessage()));
                } catch (Exception e) {
                    ui.post(() -> toast("刷新失败：" + e.getMessage()));
                }
                ui.post(() -> {
                    refresh.setRefreshing(false);
                    renderToday();
                    renderTips();
                });
                // 每次刷新也检查一次更新（用户要求），放到后台刷新结束后，不抢网络
                checkUpdateQuietly(true);
            });
        });

        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        if (intent.getBooleanExtra(EXTRA_FORCE_LOGIN, false)) {
            pendingForceLogin = true;
        }
        if (intent.getBooleanExtra(EXTRA_JUMP_TODAY, false)) {
            ui.post(() -> openSchedule(false));
        }
    }

    // ------------------------------------------------------ 通知权限硬门禁

    private androidx.appcompat.app.AlertDialog gate;

    /**
     * 第一步：没有通知权限就不往下走。
     *
     * 上课提醒是本应用的核心能力，收不到通知等于功能不可用，
     * 所以做成**不可取消**的门禁：只有"去开启"和"退出应用"两条路。
     * 授权返回后 onResume 重新检查，通过才放行进登录流程。
     */
    private void showNotificationGate() {
        if (gate != null && gate.isShowing()) return;
        Logx.i(Logx.CAT_PERM, "通知权限未开启，拦住主流程");
        // ★ 1.11.17：换成 KbDialog。这是全 App 唯一的"不可取消"门禁，
        //   所以两个按钮都不是 cancel 语义：一个是"去开启"，一个是"退出应用"。
        //   用 danger 画「退出应用」是在告诉用户"这是一条会结束 App 的路"，
        //   而不是伪装成普通取消 —— 点了直接 kill，用户得知道自己在做什么。
        gate = KbDialog.create(this)
                .tag(getString(R.string.gate_tag))
                .icon(R.drawable.ic_bell)
                .iconTint(0xFFD97706)
                .title(getString(R.string.gate_title))
                .body(getString(R.string.gate_body))
                .primary(getString(R.string.gate_open), v -> requestNotif())
                .danger(getString(R.string.gate_quit), v -> {
                    finishAffinity();
                    System.exit(0);
                })
                .notCancelable()
                .show();
    }

    private void dismissGate() {
        if (gate != null && gate.isShowing()) gate.dismiss();
        gate = null;
    }

    /**
     * 刷新配色预览提示条。
     *
     * <p>★ 为什么要这条提示条：用户的原话是「可以做个预览效果再决定更换」。
     * 只在配色页里换色，用户看到的是配色页自己 —— 而他真正想知道的是
     * 「我的课表配这个颜色好不好看」。所以预览必须能带出配色页，跟着用户
     * 去看首页、更多页、通知页，而一旦能带出去，就必须有个地方让他
     * 随时保存或退出 —— 否则预览态会跟着他到进程结束，等于偷偷换了色。
     */
    private void refreshPreviewBar() {
        if (pvBar == null) return;
        int pv = Skin.previewId();
        boolean pal = cn.edu.sdpt.kebiao.core.Palette.previewing();
        if (pv < 0 && !pal) {
            pvBar.setVisibility(View.GONE);
            return;
        }
        pvBar.setVisibility(View.VISIBLE);
        TextView t = pvBar.findViewById(R.id.pvBarText);
        if (t == null) return;
        // ★ 两个预览源都要说到：渐变调色板的预览和配色方案预览是两件事，
        //   只显示其中一个会让另一个的「保存/退出」看起来点错了东西。
        if (pal && pv >= 0) {
            t.setText(getString(R.string.skin_preview_bar, Skin.byId(pv).name) + " + 自定义渐变");
        } else if (pal) {
            t.setText(getString(R.string.palette_preview_bar));
        } else {
            t.setText(getString(R.string.skin_preview_bar, Skin.byId(pv).name));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 预览退出后本页可能还是预览色，比对一次，不一致就重建
        Skin.maybeRefresh(this);
        // 预览条：从配色页返回时才知道到底在不在预览态
        refreshPreviewBar();
        // ★ 先用本地缓存把界面画出来，再去联网。
        //   以前这里只有 gateOrProceed()，而它内部要先跑完
        //   "凭密码重登 + 整条 SSO 链 + 拉课表"（1~3 秒，学校服务器还偶尔更慢），
        //   这段时间首页一次都没渲染过 —— 用户看到的就是好几秒的白屏/旧内容。
        //   refreshHome() 只读内存与磁盘缓存、绝不联网，主线程调用是安全的。
        renderFromCacheNow();
        gateOrProceed();
        scheduleMinuteTick();
        scheduleSecondTick();
        checkUpdateQuietly(false);
    }

    /**
     * 静默检查更新：进入主页时（onResume）与下拉刷新后各调一次。
     *
     * 只在"有新版本且用户没推迟"时才弹公告框，其余情况（已是最新、网络不通、
     * 用户关了自动检查）一声不响 —— 用户明确要求"没有就不弹"。
     * 真正的网络请求在 UpdateDialog 内部的后台线程里跑，不阻塞首页渲染。
     */
    private void checkUpdateQuietly(boolean force) {
        try {
            UpdateDialog.checkSilently(this, force);
        } catch (Exception e) {
            Logx.w(Logx.CAT_APP, "检查更新失败（不影响主流程）：" + e.getMessage());
        }
    }

    /**
     * 立刻用本地缓存渲染一屏（零网络）。
     *
     * 目的：冷启动/回前台时让用户"秒看到"上周次、今日课程、卡片角标，
     * 后台再悄悄把数据换成最新的。有缓存时肉眼看不到任何延迟；
     * 完全没缓存（首次安装）时才需要等网络，那时也只能等。
     */
    private void renderFromCacheNow() {
        long t0 = System.currentTimeMillis();
        try {
            if (repo.currentTermId() == null) return;   // 还没登录过，没什么可画
            refreshHome();
            long cost = System.currentTimeMillis() - t0;
            // 这条日志用来盯"缓存渲染本身是不是又成了新的卡顿源"
            // （peekSchedule 冷启动要读磁盘 + Keystore 解密，是有成本的）
            if (cost > 60) {
                Logx.w(Logx.CAT_UI, "缓存预热渲染耗时偏大：" + cost + "ms");
            }
        } catch (Exception e) {
            Logx.w(Logx.CAT_UI, "缓存预热渲染失败（不影响后续联网刷新）：" + e.getMessage());
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(minuteTick);
        // 秒级倒计时在后台跑纯属耗电，回前台时 onResume 会重新排上
        ui.removeCallbacks(secondTick);
    }

    /**
     * 顶部提示精确到分钟（"还有 N 分钟上课/下课"），
     * 所以每分钟对齐刷新一次 —— 用户看着它自己往下走，而不是停在进页面那一刻。
     */
    private final Runnable minuteTick = new Runnable() {
        @Override public void run() {
            if (isFinishing()) return;
            refreshHome();
            scheduleMinuteTick();
        }
    };

    private void scheduleMinuteTick() {
        ui.removeCallbacks(minuteTick);
        long delay = 60000L - (System.currentTimeMillis() % 60000L) + 250L;
        ui.postDelayed(minuteTick, delay);
    }

    // ------------------------------------------------------------ 卡片

    /**
     * 铺设三页入口。
     *
     * <p>首页只放两张卡（课表 / 校区指引），其余全部收进「更多功能」，按业务域分区：
     * 教务教学 / 智慧学工 / 学校通知 / 校园服务 / 系统与账号，开发者模式额外多一组。
     * 关于页三项：关于与帮助、检查更新、权限检查。
     */
    private void buildCards() {
        cardsHome.removeAllViews();
        moreContent.removeAllViews();
        aboutActions.removeAllViews();
        tiles.clear();
        // 卡片是新 View 了，角标签名必须作废，否则 renderCards 会以为"没变"而跳过，
        // 结果新卡片上的角标是空的（踩过一次）
        cardsSignature = null;

        addCard(R.drawable.ic_class, R.string.card_schedule, R.string.card_schedule_desc,
                v -> openSchedule(false));
        addCard(R.drawable.ic_map, R.string.card_campus, R.string.card_campus_desc,
                v -> startActivity(new Intent(this, CampusActivity.class)));

        // ---- 更多功能：按业务域分组 ----
        group(R.string.grp_study, R.color.acc_study);
        addTile(R.drawable.ic_class, R.string.card_schedule, R.string.card_schedule_desc,
                v -> openSchedule(false));
        addTile(R.drawable.ic_school, R.string.tile_grade, R.string.tile_grade_desc,
                v -> startActivity(new Intent(this, GradeActivity.class)));

        group(R.string.grp_life, R.color.acc_life);
        addTile(R.drawable.ic_event, R.string.tile_activity, R.string.tile_activity_desc,
                v -> startActivity(new Intent(this, ActivityListActivity.class)));
        addTile(R.drawable.ic_list, R.string.tile_my_activity, R.string.tile_my_activity_desc,
                v -> startActivity(new Intent(this, MyActivityActivity.class)));
        addTile(R.drawable.ic_assessment, R.string.tile_evaluation, R.string.tile_evaluation_desc,
                v -> startActivity(new Intent(this, EvaluationActivity.class)));

        group(R.string.grp_notice, R.color.acc_notice);
        addTile(R.drawable.ic_campaign, R.string.tile_notice, R.string.tile_notice_desc,
                v -> startActivity(new Intent(this, NoticeListActivity.class)));

        group(R.string.grp_campus, R.color.acc_social);
        addTile(R.drawable.ic_map, R.string.card_campus_map, R.string.tile_map_desc,
                v -> startActivity(new Intent(this, CampusMapActivity.class)));
        addTile(R.drawable.ic_place, R.string.tile_campus, R.string.tile_campus_desc,
                v -> startActivity(new Intent(this, CampusActivity.class)));
        addTile(R.drawable.ic_bell, R.string.card_remind, R.string.card_remind_desc,
                v -> startActivity(new Intent(this, ReminderActivity.class)));

        group(R.string.grp_sys, R.color.acc_sys);
        addTile(R.drawable.ic_user, R.string.card_account, R.string.card_account_desc,
                v -> startActivity(new Intent(this, AccountActivity.class)));

        // ★ 开源版：这里原来有一组"开发者"分区，只在开发者模式激活时露出
        //   「热水控制」卡片。开发者模式与热水模块已整体移出开源版，
        //   所以这段条件分支连同 grp_dev / card_hot_water 两组文案一起删掉。

        // ---- 关于页动作 ----
        // 设置与更新都收进关于页（用户要求「设置放在关于里，更新合并进去，少一个入口」），
        // 所以「更多功能」里不再单列「设置与日志」和「检查更新」两张卡。
        addTile(aboutActions, R.drawable.ic_help, R.string.card_about, R.string.about_help_desc,
                v -> AboutDialog.show(this));
        addTile(aboutActions, R.drawable.ic_settings, R.string.card_settings, R.string.card_settings_desc,
                v -> startActivity(new Intent(this, SettingsActivity.class)));
        addTile(aboutActions, R.drawable.ic_warning, R.string.about_perm, R.string.about_perm_desc,
                v -> startActivity(new Intent(this, PermissionCheckActivity.class)));

        renderAbout();
    }

    /** 一个分区标题：竖条 + 分组名 */
    private void group(int titleRes, int accentRes) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rp.topMargin = dp(16);
        rp.bottomMargin = dp(8);
        row.setLayoutParams(rp);

        View bar = new View(this);
        bar.setBackgroundColor(getColor(accentRes));
        row.addView(bar, new LinearLayout.LayoutParams(dp(3), dp(12)));

        TextView tv = new TextView(this);
        tv.setText(titleRes);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(getColor(accentRes));
        tv.setLetterSpacing(0.06f);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tp.leftMargin = dp(7);
        tv.setLayoutParams(tp);
        row.addView(tv);

        moreContent.addView(row);
    }

    private void addCard(int icon, int title, int desc, View.OnClickListener click) {
        View v = LayoutInflater.from(this).inflate(R.layout.item_home_card, cardsHome, false);
        ((android.widget.ImageView) v.findViewById(R.id.itemIcon)).setImageResource(icon);
        ((TextView) v.findViewById(R.id.itemTitle)).setText(title);
        ((TextView) v.findViewById(R.id.itemDesc)).setText(desc);
        v.setOnClickListener(click);
        v.setTag(title);
        cardsHome.addView(v);
    }

    private void addTile(int icon, int title, int desc, View.OnClickListener click) {
        addTile(moreContent, icon, title, desc, click);
    }

    private void addTile(LinearLayout parent, int icon, int title, int desc,
                         View.OnClickListener click) {
        View v = LayoutInflater.from(this).inflate(R.layout.item_tile, parent, false);
        ((android.widget.ImageView) v.findViewById(R.id.tileIcon)).setImageResource(icon);
        ((TextView) v.findViewById(R.id.tileTitle)).setText(title);
        ((TextView) v.findViewById(R.id.tileDesc)).setText(desc);
        v.setOnClickListener(click);
        v.setTag(title);
        parent.addView(v);
        tiles.put(title, v);
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    /**
     * 底部导航切页：首页 / 更多功能 / 关于。
     *
     * <p>以前这里有两处会造成"刷新感"的东西，都已经去掉（用户要求「切换主页和更多实现静默刷新，
     * 减少刷新动画」）：
     * <ol>
     *   <li>{@code setAlpha(0f) + setTranslationY(8dp) + animate()} —— 每次切页整个页面淡入上移。
     *       底栏切页是"换一屏看"，不是"页面进场"，动画反而显得卡；现在直接切 visibility。</li>
     *   <li>无条件 {@code refreshHome()} —— 它会 {@code removeAllViews()} 重建今日卡 6 行、
     *       重建整条提示区，肉眼看到的就是"白一下再出来"。现在 {@code refreshHome} 内部
     *       会做结构签名比对，内容没变就一个 View 都不动。</li>
     * </ol>
     */
    private void showPage(int p) {
        if (page == p && visiblePane(p) != null && visiblePane(p).getVisibility() == View.VISIBLE) {
            return;      // 已经在目标页了，别白刷一遍
        }
        page = p;
        View[] panes = {refresh, paneMore, paneAbout};
        for (int i = 0; i < panes.length; i++) {
            View v = panes[i];
            if (v == null) continue;
            v.animate().cancel();
            v.setVisibility(i == p ? View.VISIBLE : View.GONE);
            v.setAlpha(1f);
            v.setTranslationY(0f);
        }
        // 渐变顶栏只属于首页：它展示的是"今天上不上课"这种首页专属信息，
        // 带到更多功能页会把整屏往下压一截、还占着最值钱的顶部空间（用户明确要求去掉）。
        // 关于页同理（自己有 hero 标识区）。所以只有首页才显示。
        header.setVisibility(p == PAGE_HOME ? View.VISIBLE : View.GONE);
        if (p == PAGE_HOME) homeTitle.setText(R.string.home_title);
        if (p == PAGE_ABOUT) renderAbout();
        refreshHome();
    }

    private View visiblePane(int p) {
        if (p == PAGE_HOME) return refresh;
        if (p == PAGE_MORE) return paneMore;
        return paneAbout;
    }

    /**
     * 刷新当前页的内容（含入口角标）。
     *
     * <p>三个 render 方法内部都做了「结构签名」比对：内容没变就一行 View 都不重建。
     * 这是「切页静默刷新」的关键 —— 从更多页切回首页时，今日卡本来一模一样，
     * 以前却 removeAllViews() 全部重来一遍，屏幕会白闪一下。
     */
    private void refreshHome() {
        if (page == PAGE_HOME) {
            renderToday();
            renderTips();
            loadHomeNotices(false);
        }
        renderCards();
    }

    /** 关于页：版本号、开发者模式状态 */
    private void renderAbout() {
        String ver = "";
        long code = 0;
        try {
            android.content.pm.PackageInfo pi = getPackageManager()
                    .getPackageInfo(getPackageName(), 0);
            ver = pi.versionName;
            code = android.os.Build.VERSION.SDK_INT >= 28
                    ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception ignored) {
        }
        aboutVersion.setText(getString(R.string.about_version, ver, (int) code));
        aboutName.setText(R.string.app_name);
        aboutSlogan.setText(R.string.about_slogan);
        // ★ 开源版无开发者模式：这个"开发者模式已开启"状态位恒隐藏。
        //   控件本身还留在布局里（aboutDevState），留着是为了将来若要加回
        //   类似开关不用改布局；这里显式 GONE 而不是删控件，改动面最小。
        aboutDevState.setVisibility(View.GONE);
    }

    // ------------------------------------------------------ 关于页开源卡

    /** 开源仓库地址 —— 卡片与 AboutDialog 共用同一份，避免两处各写一串。 */
    static final String GITHUB_URL = "https://github.com/xiaoxuanzz/shunzhi_timetable";

    /**
     * 绑定「关于」页里那张开源卡：填文案 + 整块点击跳仓库。
     *
     * <p>★ 为什么整块可点：卡片上就那么两行字，让用户去命中其中 11sp 的一行
     * 是交互设计的反面教材。整块给 ripple、点哪儿都跳，语义也更准
     * ——「这张卡代表这个开源项目」。
     *
     * <p>★ 1.11.17 第三版：卡片上不再显示仓库地址（用户："既然可以做跳转了，
     * 地址就不用写在下面了"）。整块可点之后，写出来的 URL 既占高度又抢不到重点，
     * 用户不需要"读"它，只需要"点"它。
     *
     * <p>★ 为什么 setup 放在 onCreate 而不是 renderAbout：这张卡的文案是常量，
     * 一次设好就不再变；只有版本号与开发者状态需要每次刷新（见 renderAbout）。
     * 重复 removeAllViews + 重建只会让 showPage 切回关于页时多一次无谓布局。
     */
    private void bindAboutGithub() {
        View card = findViewById(R.id.aboutGithubCard);
        if (card == null) return;

        TextView fw = findViewById(R.id.aboutGithubFrameworks);
        if (fw != null) fw.setText(R.string.about_gh_frameworks);

        card.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(GITHUB_URL)));
            } catch (Exception e) {
                // 极少数精简 ROM 没有浏览器；这里不能静默 —— 用户点了没反应会以为卡坏了
                Toast.makeText(this, R.string.about_gh_no_browser, Toast.LENGTH_SHORT).show();
            }
        });
    }

    // ------------------------------------------------------ 首页学校公告

    private void openNotices() {
        startActivity(new Intent(this, NoticeListActivity.class));
    }

    /**
     * 拉首页三条公告。
     *
     * <p>它跑在页面刷新路径上，所以三重保护：已有内容且不是强制刷新 → 直接返回
     * （切页回来不该再打一次网络）；正在拉 → 返回；失败 → 卡里显示"点击重试"。
     *
     * <p>门户站（eip）在校园网外不可达，失败是常态而不是异常，因此失败态要能自解释，
     * 不要弹 toast 打断用户。
     */
    private void loadHomeNotices(boolean force) {
        if (homeNoticeList == null) return;
        if (noticeLoading) return;
        if (!force && homeNoticeList.getChildCount() > 0 && !noticeFailed) return;
        noticeLoading = true;
        noticeFailed = false;
        if (homeNoticeList.getChildCount() == 0) {
            renderNoticeState(getString(R.string.home_notice_loading), false);
        }
        final String user = repo.store().username();
        background(() -> {
            List<cn.edu.sdpt.kebiao.data.Models.Notice> got = null;
            String err = null;
            try {
                got = new cn.edu.sdpt.kebiao.data.CampusApi(this).fetchNotices(1, 2);
            } catch (Exception e) {
                err = e.getMessage();
            }
            final List<cn.edu.sdpt.kebiao.data.Models.Notice> data = got;
            final String error = err;
            ui.post(() -> {
                noticeLoading = false;
                if (data == null || data.isEmpty()) {
                    noticeFailed = true;
                    renderNoticeState(getString(R.string.home_notice_fail),
                            true);
                    if (error != null) {
                        Logx.w(Logx.CAT_NET, "首页公告拉取失败：" + error);
                    }
                } else {
                    noticeFailed = false;
                    renderNotices(data);
                }
            });
        });
    }

    /** 单行状态（加载中 / 失败 / 空） */
    private void renderNoticeState(String text, boolean retryable) {
        noticeSignature = null;          // 强制下次重建
        homeNoticeList.removeAllViews();
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(13f);
        tv.setTextColor((retryable ? Skin.brand(this) : getColor(R.color.text_muted)));
        tv.setPadding(dp(14), dp(16), dp(14), dp(16));
        homeNoticeList.addView(tv, new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    /** 三条公告：标题一行 + 「分类 · 日期」小字，条目之间细分隔线 */
    private void renderNotices(List<cn.edu.sdpt.kebiao.data.Models.Notice> list) {
        StringBuilder sig = new StringBuilder(64);
        for (cn.edu.sdpt.kebiao.data.Models.Notice n : list) {
            sig.append(n.id).append('/').append(n.title).append('/').append(n.date).append('\u0001');
        }
        String now = sig.toString();
        if (now.equals(noticeSignature)) return;   // 内容没变，别重建（切页白闪的来源）
        noticeSignature = now;
        homeNoticeList.removeAllViews();

        boolean first = true;
        for (cn.edu.sdpt.kebiao.data.Models.Notice n : list) {
            if (!first) {
                View line = new View(this);
                line.setBackgroundColor(getColor(R.color.divider_soft));
                android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
                lp.leftMargin = dp(14);
                lp.rightMargin = dp(14);
                homeNoticeList.addView(line, lp);
            }
            first = false;

            android.widget.LinearLayout row = new android.widget.LinearLayout(this);
            row.setOrientation(android.widget.LinearLayout.VERTICAL);
            row.setPadding(dp(14), dp(11), dp(14), dp(11));
            row.setBackground(getDrawable(R.drawable.ripple_row));
            row.setOnClickListener(v -> openNotices());

            TextView title = new TextView(this);
            title.setText(n.title);
            title.setTextSize(13.5f);
            title.setTextColor(getColor(R.color.text_main));
            title.setMaxLines(1);
            title.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(title);

            TextView meta = new TextView(this);
            StringBuilder m = new StringBuilder();
            if (!TextUtils.isEmpty(n.category)) m.append(n.category);
            if (!TextUtils.isEmpty(n.date)) {
                if (m.length() > 0) m.append(" · ");
                m.append(shortDate(n.date));
            }
            meta.setText(m.toString());
            meta.setTextSize(11f);
            meta.setTextColor(getColor(R.color.text_dim));
            android.widget.LinearLayout.LayoutParams mp = new android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
            mp.topMargin = dp(3);
            row.addView(meta, mp);

            homeNoticeList.addView(row, new android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));
        }
    }

    /** 「2026-11-10 16:20」→「11-10」 */
    private String shortDate(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        int sp = t.indexOf(' ');
        if (sp > 0) t = t.substring(0, sp);
        if (t.length() >= 10) return t.substring(5, 10);
        return t;
    }

    private View tileAt(int titleRes) {
        return tiles.get(titleRes);
    }

    private void renderCards() {
        TokenStore st = repo.store();
        // 角标文字先算出来，和上次一样就不 setText（setText 会触发 requestLayout）
        Schedule sc = cachedThisWeek();
        String accText = st.describeState();
        String schText = null;
        if (sc != null) {
            int dw = displayWeek(sc);
            schText = "第 " + dw + " 周 · " + sc.distinctCoursesInWeek(dw) + " 门课";
        }
        boolean remOn = ReminderScheduler.alertsEnabled(this) && notificationsEnabled(this);
        String remText = remOn ? "提醒已开启" : "提醒未就绪";

        StringBuilder csig = new StringBuilder(64);
        csig.append(accText).append('\u0001')
            .append(schText == null ? "-" : schText).append('\u0001')
            .append(remText);
        String cardsNow = csig.toString();
        if (cardsNow.equals(cardsSignature)) {
            Logx.i(Logx.CAT_UI, "入口角标：内容未变，跳过");
            return;
        }
        cardsSignature = cardsNow;

        badge(tileAt(R.string.card_account), accText, 0);
        badge(tileAt(R.string.card_schedule), schText, 0);
        badge(tileAt(R.string.card_remind), remText, getColor(remOn ? R.color.ok : R.color.warn));
    }

    /** 给瓦片挂角标；文本为 null 时隐藏 */
    private void badge(View tile, String text, int color) {
        if (tile == null) return;
        TextView badge = tile.findViewById(R.id.tileBadge);
        if (badge == null) return;
        if (text == null || text.isEmpty()) {
            badge.setVisibility(View.GONE);
        } else {
            badge.setVisibility(View.VISIBLE);
            badge.setText(text);
            if (color != 0) badge.setTextColor(color);
        }
    }


    /** 只读缓存，主线程安全（联网刷新由 onResume 的后台线程负责） */
    @Nullable
    private Schedule cachedThisWeek() {
        try {
            Integer w = repo.detectedWeek();
            return repo.peekSchedule(w == null ? -1 : w);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 显示用周次：优先"今天实际在第几周"，其次内容自带的 currentWeek，
     * 再不行用基准周一反推，最后才是 sc.week（那份数据是按哪周拉的）。
     */
    private int displayWeek(Schedule sc) {
        Integer det = repo.detectedWeek();
        if (det != null && det >= 1) return det;
        if (sc == null) return 1;
        // ★ 交给 Schedule.weekOfToday()：它只在"接口真给了日期表"时才反推，
        //   兜底猜出来的周一会返回 null —— 以前这里的行内 diff 不看
        //   weekMondayGuessed，猜出来的基准也能算出一个周次，首页就显示错的周。
        Integer byDates = sc.weekOfToday();
        if (byDates != null && byDates >= 1) return byDates;
        if (sc.currentWeek != null && sc.currentWeek >= 1) return sc.currentWeek;
        return sc.week;
    }

    // ------------------------------------------------------------ 今日卡

    private void renderToday() {
        List<Occurrence> today = repo.upcomingOccurrences(1);
        long now = System.currentTimeMillis();
        int dow = java.time.LocalDate.now().getDayOfWeek().getValue();

        Schedule sc = cachedThisWeek();
        // 标题里的周次：**永远优先"今天实际在第几周"**（网络/缓存里服务端日期表推出来的），
        // 而不是 sc.week（那份数据是按哪一周拉回来的）。
        // 冷启动时 detectedWeek 还没就位，缓存兜底回来的可能是"探路的第 1 周"，
        // 直接显示 sc.week 就会出现在周日显示"第 1 周 · 周日"这种驴唇不对马嘴的组合
        // （顺职第 1~3 周是军训/实践周，第 1 周数据还是空的，更迷惑）。
        todayWeek.setText(sc == null ? ""
                : "第 " + displayWeek(sc) + " 周 · " + dayName(dow) + todayCountSuffix(today, now));
        if (homeDate != null) homeDate.setText(dateLine(dow));

        // 今日卡：今天有哪些课（固定 6 个大节的高度）
        renderTodaySlots(today, now);

        // 顶部状态区：什么时候上课/下课、下一节是什么、在哪
        Occurrence current = null, next = null;
        for (Occurrence o : today) {
            if (now >= o.startEpochMs() && now < o.endEpochMs()) current = o;
            else if (now < o.startEpochMs() && next == null) next = o;
        }

        if (current != null) {
            statusTitle.setText("正在上课 · " + current.courseName);
            showStatusRoom(Campus.describe(current.room));
            cdKind = 1;
            cdTarget = current.endEpochMs();
            cdBarStart = current.startEpochMs();
            cdBarEnd = current.endEpochMs();
            cdSuffix = next != null
                    ? "　下一节 " + fmt(next.startMinutes) + " " + next.courseName : "";
            statusProgress.setVisibility(View.VISIBLE);
            applyCountdownText(now);
        } else if (next != null) {
            statusTitle.setText("下一节 " + fmt(next.startMinutes) + " · " + next.courseName);
            showStatusRoom(Campus.describe(next.room));
            cdKind = 2;
            cdTarget = next.startEpochMs();
            cdBarStart = cdBarEnd = 0;
            cdSuffix = "";
            statusProgress.setVisibility(View.VISIBLE);
            int done = today.size() - countRemaining(today, now);
            statusProgress.setProgress(done * 100 / today.size());
            applyCountdownText(now);
        } else if (!today.isEmpty()) {
            cdKind = 0;
            statusTitle.setText("今天的课都上完了，辛苦了");
            statusRoomRow.setVisibility(View.GONE);
            statusHint.setText(nextTomorrow());
            statusProgress.setVisibility(View.GONE);
        } else {
            cdKind = 0;
            statusTitle.setText(R.string.today_none);
            statusRoomRow.setVisibility(View.GONE);
            statusHint.setText(nextTomorrow());
            statusProgress.setVisibility(View.GONE);
        }
    }

    // ------------------------------------------------------------ 顶部倒计时

    /**
     * 顶部"还有多久上课/下课"改成 **小时·分·秒** 三级，并每秒刷新一次。
     *
     * 用户要求：「还有多久上课这里改成小时分钟秒，不要全部按分钟」——
     * 原来只剩 217 分钟这种一整坨数字，看不出到底还要多久；
     * 现在是「3 小时 37 分 12 秒」，秒位自己在跳，观感上是真的在倒计时。
     *
     * 关键设计：秒级刷新**只改 statusHint 一行文字**（和下课进度条的百分比），
     * 不调 refreshHome()。后者会重新排序、重新 inflate 今日卡 6 行，
     * 每秒来一次纯属浪费；真正的重排只在整分钟（minuteTick）和跨过
     * 上课/下课时刻时发生。
     */
    private long cdTarget;          // 倒计时目标时刻（ms）
    private int cdKind;             // 0=无倒计时 1=倒计时到下节课结束 2=倒计时到下节课开始
    private long cdBarStart, cdBarEnd;  // 下课倒计时用的进度条区间
    private String cdSuffix = "";   // 下课倒计时后面接的"下一节 …"尾巴

    private final Runnable secondTick = new Runnable() {
        @Override public void run() {
            if (isFinishing()) return;
            long now = System.currentTimeMillis();
            if (cdKind != 0) {
                if (cdTarget - now <= 0) {
                    // 正好跨过上课/下课时刻：排序、下一节、进度条都要重算
                    refreshHome();
                } else {
                    applyCountdownText(now);
                }
            }
            // 对齐到下一个整秒，避免长时间运行后累积漂移
            ui.postDelayed(this, 1000L - (now % 1000L) + 40L);
        }
    };

    private void scheduleSecondTick() {
        ui.removeCallbacks(secondTick);
        long now = System.currentTimeMillis();
        ui.postDelayed(secondTick, 1000L - (now % 1000L) + 40L);
    }

    /** 按当前 cdKind 重算顶部提示文字（秒级，开销只够一次 setText + 一次进度） */
    private void applyCountdownText(long now) {
        if (cdKind == 1) {
            statusHint.setText("还有 " + fmtDuration(cdTarget - now) + " 下课" + cdSuffix);
            if (cdBarEnd > cdBarStart) {
                long pct = (now - cdBarStart) * 100L / (cdBarEnd - cdBarStart);
                statusProgress.setProgress((int) Math.max(0, Math.min(100, pct)));
            }
        } else if (cdKind == 2) {
            statusHint.setText("还有 " + fmtDuration(cdTarget - now) + " 上课");
        }
    }

    /** 「3 小时 37 分 12 秒」；满一分钟才带秒，不足一分钟只给秒 */
    private static String fmtDuration(long ms) {
        long total = Math.max(0L, ms) / 1000L;
        long h = total / 3600, m = (total % 3600) / 60, s = total % 60;
        if (h > 0) return h + " 小时 " + m + " 分 " + s + " 秒";
        if (m > 0) return m + " 分 " + s + " 秒";
        return s + " 秒";
    }

    /** 卡片角标用的紧凑写法：「3 小时 36 分后」/「48 分钟后」/「即将开始」 */
    private static String fmtShortDuration(long ms) {
        long total = Math.max(0L, ms) / 1000L;
        long h = total / 3600, m = (total % 3600) / 60;
        if (h > 0) return h + " 小时 " + m + " 分后";
        if (m > 0) return m + " 分钟后";
        return "即将开始";
    }

    private void showStatusRoom(String room) {
        boolean has = room != null && !room.isEmpty();
        statusRoomRow.setVisibility(has ? View.VISIBLE : View.GONE);
        if (has) statusRoom.setText(room);
    }

    /**
     * 今日课程清单。
     *
     * 排序策略（用户要求的「上过的课自动往后排」）：
     *   正在上的排第 1 → 下一节排第 2 → 其余待上的按时间 → 已上完的按时间垫底。
     * 这样打开首页第一眼看到的一定是"眼下/马上要上的那节"，而不是早上已经上完的课。
     *
     * 视觉上给每行三种差别（用户要求的「卡片要有点区别」）：
     *   正在上 —— 品牌淡蓝底 + 左侧实心蓝条 + 「正在上」角标
     *   下一节 —— 更淡的蓝底 + 左侧蓝条 + 「下一节 · N 分钟后」角标
     *   已上完 —— 文字整体淡出 + 左侧浅灰条 + 「已结束」角标（几乎不可见，只作占位）
     *   其余待上 —— 无底色，左侧淡蓝条，无角标
     *
     * 卡片高度仍按"学校一天最多 6 个大节"固定成 6 行，排序不改变高度。
     */
    private void renderTodaySlots(List<Occurrence> today, long now) {
        // ---- 排序：正在进行 → 下一节 → 其余待上 → 已上完 ----
        final List<Occurrence> ordered = new ArrayList<>(today);
        final long n = now;
        java.util.Collections.sort(ordered, (a, b) -> {
            int ra = rank(a, n), rb = rank(b, n);
            if (ra != rb) return ra - rb;
            return a.startMinutes - b.startMinutes;
        });

        int total = ordered.size();
        boolean overflow = total > 6;
        int rows = overflow ? 5 : total;
        final int nextIdx = indexOfNext(ordered, n);

        // ---- 结构签名：内容一模一样就直接返回，别 removeAllViews 再 inflate 六遍 ----
        // 签名里带上"这一刻的状态"（正在上/下一节/已上完）与角标文字，
        // 只要没有任何一行的任何一处会变，重建出来的结果与现在完全相同，跳过是安全的。
        StringBuilder sig = new StringBuilder(128);
        sig.append(rows).append('|').append(overflow ? total : 0).append('|');
        for (int i = 0; i < rows; i++) {
            Occurrence o = ordered.get(i);
            boolean running = now >= o.startEpochMs() && now < o.endEpochMs();
            boolean done = now >= o.endEpochMs();
            boolean isNext = (i == nextIdx);
            sig.append(o.courseName).append('\u0001')
               .append(o.startMinutes).append('\u0001')
               .append(Campus.describe(o.room)).append('\u0001')
               .append(running ? 'R' : isNext ? 'N' : done ? 'D' : 'P');
            if (isNext && !running && !done) {
                // 下一节角标是"还剩多久"，跨分钟就会变，必须进签名
                sig.append(fmtShortDuration(o.startEpochMs() - now));
            }
            sig.append('\u0002');
        }
        String signature = sig.toString();
        if (signature.equals(slotsSignature) && todaySlots.getChildCount() > 0) {
            Logx.i(Logx.CAT_UI, "今日卡：结构未变，跳过重建");
            return;
        }
        slotsSignature = signature;
        Logx.i(Logx.CAT_UI, "今日卡：重建 " + rows + " 行");

        todaySlots.removeAllViews();

        for (int i = 0; i < rows; i++) {
            Occurrence o = ordered.get(i);
            boolean running = now >= o.startEpochMs() && now < o.endEpochMs();
            boolean done = now >= o.endEpochMs();
            boolean isNext = (i == nextIdx);

            View row = LayoutInflater.from(this)
                    .inflate(R.layout.item_today_slot, todaySlots, false);

            TextView time = row.findViewById(R.id.slotTime);
            TextView name = row.findViewById(R.id.slotName);
            TextView room = row.findViewById(R.id.slotRoom);
            TextView badge = row.findViewById(R.id.slotBadge);
            View bar = row.findViewById(R.id.slotBar);

            time.setText(fmt(o.startMinutes));
            name.setText(o.courseName);
            room.setText(Campus.describe(o.room));

            if (running) {
                row.setBackgroundResource(R.drawable.bg_today_row_now);
                bar.setBackgroundResource(R.drawable.bg_today_bar);
                badge.setText(R.string.today_badge_now);
                badge.setVisibility(View.VISIBLE);
            } else if (isNext) {
                row.setBackgroundResource(R.drawable.bg_today_row_next);
                bar.setBackgroundResource(R.drawable.bg_today_bar);
                // 角标也跟着换成"小时+分"，别再一坨 217 分钟
                badge.setText(fmtShortDuration(o.startEpochMs() - now));
                badge.setVisibility(View.VISIBLE);
            } else if (done) {
                bar.setBackgroundResource(R.drawable.bg_today_bar_done);
                // 已上完：只把文字降成次级灰，不再对整行 setAlpha。
                // 原来是 row.setAlpha(0.42f)，叠在 text_muted 上后课程名几乎读不出来
                // （用户反馈"字看不清"），改成 alpha 1 + 文字色 text_muted 就够弱化了。
                row.setAlpha(1f);
                time.setTextColor(getColor(R.color.text_muted));
                name.setTextColor(getColor(R.color.text_muted));
                room.setTextColor(getColor(R.color.text_muted));
                badge.setVisibility(View.GONE);
            } else {
                // 后面还有课要上，但不紧接：正常色 + 淡蓝条
                bar.setBackgroundResource(R.drawable.bg_today_bar);
                bar.setAlpha(0.6f);
                badge.setVisibility(View.GONE);
            }

            todaySlots.addView(row);
        }

        if (overflow) {
            TextView more = new TextView(this);
            more.setLayoutParams(new android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));
            more.setGravity(android.view.Gravity.CENTER_VERTICAL);
            more.setPadding(dp(8), 0, dp(8), 0);
            more.setText(getString(R.string.today_more, total - 5));
            more.setTextColor(getColor(R.color.text_muted));
            more.setTextSize(13f);
            todaySlots.addView(more);
        }
        // 补空行到 6 行 —— 用户要的是「课程这里显示的就多一点，跟之前一样」：
        // 一天六个大节的格子铺满，卡片高度稳定，不会因为两节课就缩成半张。
        // 空行只留那条淡灰的分隔线，不加文字，视觉上就是"这节没课"。
        int filled = overflow ? 6 : rows;
        for (int i = filled; i < 6; i++) {
            View spacer = new View(this);
            spacer.setLayoutParams(new android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));
            spacer.setBackground(getDrawable(R.drawable.bg_slot_line));
            todaySlots.addView(spacer);
        }
        if (rows == 0) {
            TextView quiet = new TextView(this);
            quiet.setLayoutParams(new android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
            quiet.setGravity(android.view.Gravity.CENTER_VERTICAL);
            quiet.setPadding(dp(6), 0, dp(6), 0);
            quiet.setText(R.string.today_none);
            quiet.setTextColor(getColor(R.color.text_muted));
            quiet.setTextSize(13f);
            todaySlots.addView(quiet);
        }
    }

    /** 卡片头部右侧的"· 还剩 N 节"：全上完时不显示，避免一屏都是字 */
    private String todayCountSuffix(List<Occurrence> today, long now) {
        if (today == null || today.isEmpty()) return "";
        int left = countRemaining(today, now);
        if (left == 0) return " · 已全部结束";
        return " · 还剩 " + left + " 节";
    }

    /** 排序权重：0=正在上 1=下一节（本轮第一个还没开始的） 2=更晚的待上 3=已上完 */
    private static int rank(Occurrence o, long now) {
        if (now >= o.startEpochMs() && now < o.endEpochMs()) return 0;
        if (now < o.startEpochMs()) return 1;   // 具体谁是"下一节"由 indexOfNext 定，这里同权
        return 3;
    }

    /** 在已排序列表里找出"下一节"的下标（第一个 start > now 的）；没有则 -1 */
    private static int indexOfNext(List<Occurrence> ordered, long now) {
        for (int i = 0; i < ordered.size(); i++) {
            if (now < ordered.get(i).startEpochMs()) return i;
        }
        return -1;
    }

    /** 顶栏副标题的日期行：2026 年 11 月 10 日 · 周二 */
    /**
     * 顶栏日期。★ 只用短格式「11-10 · 周二」。
     * 原来写「2026 年 11 月 10 日 · 周二」，一共 18 个字，10.5sp 在 393dp 宽的屏上
     * 顶满后正好压到右边 40dp 的地图圆钮上（实测截图上「周二」两个字和圆钮重叠）。
     * 年份对课表没有信息量 —— 学期里永远是同一年 —— 砍掉后既够短也更好读。
     */
    private String dateLine(int dow) {
        java.time.LocalDate d = java.time.LocalDate.now();
        return String.format(java.util.Locale.CHINA, "%02d-%02d · %s",
                d.getMonthValue(), d.getDayOfMonth(), dayName(dow));
    }

    private String nextTomorrow() {
        List<Occurrence> t2 = repo.upcomingOccurrences(2);
        String today = java.time.LocalDate.now().toString();
        for (Occurrence o : t2) {
            if (!today.equals(o.date)) {
                return "明天第一节课 " + fmt(o.startMinutes) + " · " + o.courseName;
            }
        }
        return "";
    }

    private int countRemaining(List<Occurrence> today, long now) {
        int n = 0;
        for (Occurrence o : today) if (o.endEpochMs() > now) n++;
        return n;
    }

    private String dayName(int dow) {
        String[] names = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};
        return names[Math.max(0, Math.min(6, dow - 1))];
    }

    private static String fmt(int minutes) {
        return minutes / 60 + ":" + String.format("%02d", minutes % 60);
    }

    // ------------------------------------------------------------ 提示区

    private void renderTips() {
        // 先算出"这一段该显示哪几条提示"，把结果压成签名；与上次一致就完全不碰 View 树。
        // 提示区内容很少变（授权状态、令牌状态），切页时基本永远命中缓存。
        StringBuilder tsig = new StringBuilder(64);
        boolean needNotif = !notificationsEnabled(this);
        boolean needExact = android.os.Build.VERSION.SDK_INT >= 31 && !ReminderScheduler.canExact(this);
        boolean needRenew = repo.store().canSilentRenew();
        tsig.append(needNotif ? '1' : '0')
            .append(needExact ? '1' : '0')
            .append(needRenew ? '1' : '0');
        String tipsNow = tsig.toString();
        boolean becameEmpty = !needNotif && !needExact && !needRenew;
        // 签名没变，且（上次已经画过内容 或 本来就是空的）→ 重复重建没有任何意义
        if (tipsNow.equals(tipsSignature) && (tipsBox.getChildCount() > 0 || becameEmpty)) {
            Logx.i(Logx.CAT_UI, "提示区：内容未变，跳过重建");
            return;
        }
        tipsSignature = tipsNow;

        tipsBox.removeAllViews();
        tipsBox.setVisibility(View.VISIBLE);

        if (needNotif) {
            addTip("通知权限还没开，收不到上课提醒",
                    "App 需要通知权限才能推送课前提醒。点「去开启」到系统里允许，允许后自动恢复排程。",
                    "去开启", v -> requestNotif());
        }
        if (needExact) {
            addTip("缺少「闹钟和提醒」权限",
                    "Android 12 起精确闹钟要单独授权，否则课前 1 小时的提醒会不准点。",
                    "去授权", v -> ReminderScheduler.openExactAlarmSettings(this));
        }
        
        if (needRenew) {
            addTip("课表令牌已过期，正在自动续期",
                    "App 保存了统一认证会话，会自动换新的令牌，通常不需要你重新登录。",
                    "立即续期", v -> background(() -> {
                        boolean ok = repo.api().silentRenew();
                        ui.post(() -> {
                            toast(ok ? "已续期" : "续期失败，请重新登录");
                            if (!ok) showLogin();
                            else { renderToday(); renderTips(); renderCards(); }
                        });
                    }));
        }
        if (tipsBox.getChildCount() == 0) tipsBox.setVisibility(View.GONE);
    }

    private void addTip(String title, String body, String action, View.OnClickListener click) {
        android.widget.LinearLayout row = new android.widget.LinearLayout(this);
        row.setOrientation(android.widget.LinearLayout.VERTICAL);
        row.setBackgroundResource(R.drawable.bg_warn_card);
        int pad = dp(14);
        row.setPadding(pad, pad, pad, pad);
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        row.setLayoutParams(lp);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(14f);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setTextColor(Skin.todayText(this));
        row.addView(t);

        TextView b = new TextView(this);
        b.setText(body);
        b.setTextSize(12.5f);
        b.setTextColor(getColor(R.color.text_muted));
        android.widget.LinearLayout.LayoutParams blp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(4);
        b.setLayoutParams(blp);
        row.addView(b);

        TextView a = new TextView(this);
        a.setText(action);
        a.setTextSize(13f);
        a.setTypeface(a.getTypeface(), android.graphics.Typeface.BOLD);
        a.setTextColor(Skin.brand(this));
        android.widget.LinearLayout.LayoutParams alp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(9);
        a.setLayoutParams(alp);
        a.setOnClickListener(click);
        row.addView(a);

        tipsBox.addView(row);
    }

    // ------------------------------------------------------------ 权限 / 导航

    private static final int REQ_NOTIF = 41;

    private boolean notificationsEnabled(Context ctx) {
        android.app.NotificationManager nm =
                ctx.getSystemService(android.app.NotificationManager.class);
        return nm != null && nm.areNotificationsEnabled();
    }

    private void requestNotif() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        } else {
            openNotifSettings();
        }
    }

    private void openNotifSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            ReminderScheduler.openAppSettings(this);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(requestCode, perms, grants);
        if (requestCode == REQ_NOTIF) {
            // 权限回调可能早于/晚于 onResume，统一走同一条判定路径，避免漏掉放行
            ui.post(this::gateOrProceed);
        }
    }

    /** 权限判定 + 放行：onResume 与权限回调都调这个，逻辑只有一份 */
    private void gateOrProceed() {
        if (isFinishing()) return;
        if (!notificationsEnabled(this)) {
            showNotificationGate();
            return;
        }
        boolean wasGated = gate != null;
        dismissGate();
        if (wasGated) toast(getString(R.string.gate_done));
        background(() -> {
            // 注意：缓存在 onResume 里已经先画过一屏了（renderFromCacheNow），
            // 这里只负责"把数据换成最新的"。所以下面的等待/联网都在用户已经看到内容之后发生。
            //
            // ★ "每次回到 App 就自动登录一次"：保存了密码就凭它真登一遍、把课表令牌也换新
            //   （AutoLogin 自带节流与防锁号）。冷启动时 KebiaoApp 那边可能已经在跑了，
            //   ensure() 会等它跑完而不是重复登录。
            long tLogin = System.currentTimeMillis();
            AutoLogin.ensure(this, "进入主页");
            long tAfterLogin = System.currentTimeMillis();
            try {
                if (!repo.store().hasSession()) {
                    Logx.i(Logx.CAT_LOGIN, "没有可用的长期会话，引导登录");
                    ui.post(this::showLogin);
                    return;
                }
                repo.schedule(-1, false);
            } catch (CampusException e) {
                if (e.isAuthFailure()) {
                    // 服务端明确不认了：绕过节流再登一次；确实换不到（改过密码/被强制下线）才引导登录
                    if (!AutoLogin.ensure(this, "拉课表撞 401", true)) {
                        repo.api().dropDeadToken();
                        ui.post(() -> needLogin(e.getMessage()));
                        return;
                    }
                }
            } catch (Exception ignored) { }
            long tEnd = System.currentTimeMillis();
            Logx.i(Logx.CAT_UI, "首页后台刷新完成：登录等待 " + (tAfterLogin - tLogin)
                    + "ms，拉课表 " + (tEnd - tAfterLogin) + "ms，合计 " + (tEnd - tLogin) + "ms");
            ui.post(this::refreshHome);
        });
        if (pendingForceLogin) {
            pendingForceLogin = false;
            showLogin();
        }
    }

    private void openSchedule(boolean todayFirst) {
        Intent i = new Intent(this, ScheduleActivity.class);
        if (todayFirst) i.putExtra(ScheduleActivity.EXTRA_DAY_MODE, true);
        startActivity(i);
    }

    private void showLogin() {
        startActivity(new Intent(this, LoginActivity.class));
    }

    private void needLogin(String why) {
        if (isFinishing()) return;
        // ★ 1.11.17：换成 KbDialog 卡片，文案也一并收进 strings ——
        //   这里原来三句都是硬编码中文，跟全 App 的文案管理方式不一致。
        KbDialog.create(this)
                .icon(R.drawable.ic_user)
                .iconTint(0xFFDC2626)
                .title(getString(R.string.kbdialog_auth_title))
                .body(getString(R.string.kbdialog_auth_body,
                        why == null || why.trim().isEmpty()
                                ? getString(R.string.kbdialog_auth_reason_unknown)
                                : why))
                .primary(getString(R.string.kbdialog_go_login), v -> showLogin())
                .ghost(getString(R.string.kbdialog_later), null)
                .notCancelable()
                .show();
    }

    // ------------------------------------------------------------ 工具

    private void background(Runnable r) {
        Thread t = new Thread(r, "kb-ui-bg");
        t.setDaemon(true);
        t.start();
    }

    private void toast(String s) {
        if (s == null || isFinishing()) return;
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
