package cn.edu.sdpt.kebiao.ui;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.switchmaterial.SwitchMaterial;

import java.io.File;
import java.util.Locale;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.Logx;
import cn.edu.sdpt.kebiao.core.Updater;
import cn.edu.sdpt.kebiao.core.Skin;

/**
 * 应用内更新页。
 *
 * 交互对齐网页版 {@code cloud/admin/update.php}：
 * 当前版本 / 最新版本 → 更新说明 → 进度 → 立即更新 / 检查更新 → 更新源设置。
 *
 * 与网页版最大的不同是"更新"这个动作本身：网页版解压覆盖文件，
 * 这里必须下载整包 APK 再交给系统安装器（原因见 {@link Updater} 的类注释）。
 *
 * <h3>★ 强制更新（本次重做的核心）</h3>
 * 产品决定：<b>只要服务端有更高版本，用户就必须更新</b>，没有"稍后"这个选项。
 * 由此产生三条硬规则，全部落在这个类里：
 * <ol>
 *   <li><b>更新源不可改</b>：命中新版后整块「高级设置」{@code GONE}。
 *       更新源可改 = 可以指向一个"没有新版"的假源来绕开强制，这条路必须封死。</li>
 *   <li><b>返回键不是出口</b>：强制态下按返回（或顶栏返回）弹二次确认，
 *       确认"仍然退出"走 {@link UpdateDialog#hardExit} —— 结束进程，不是退到桌面留个壳。</li>
 *   <li><b>下载失败只剩两条路</b>：重试 / 退出应用。旧的"关掉进度框回主页继续用旧版"
 *       等于绕过强制，已删除。</li>
 * </ol>
 * 没有可更新版本时（已是最新 / 检查失败 / 更新源还没上传包）本页仍是普通设置页，
 * 「高级设置」照常可见可改 —— 强制的是"升级"这件事，不是"不许进设置"。
 */
public class UpdateActivity extends AppCompatActivity {

    /** 从主页弹窗跳进来时带这个 extra，进入就自动开下载。 */
    public static final String EXTRA_AUTO_DOWNLOAD = "auto_download";
    public static final String EXTRA_VERSION = "version";

    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView tvCurrent, tvCurLabel, tvLatest, tvStatus, tvChangelog, tvChangelogLabel,
            tvProgress, tvProgressPct, tvSource, tvFailMsg, advHeader, btnQuit, btnRetry;
    private LinearLayout progressBox, changelogBox, failBox, advBox;
    private ProgressBar progressBar;
    /** ★ 主按钮已从 MaterialButton 换成 TextView（要渐变背景，详见 bg_upd_btn.xml）。 */
    private TextView btnUpdateNow;
    private MaterialButton btnCheck;
    private SwitchMaterial swAuto;

    private Updater.Result lastResult;
    private Updater.Cancel cancel;
    private boolean busy;

    /**
     * ★ 强制更新锁：命中新版（或从弹窗/通知带着版本号进来）后置 true。
     *
     * <p>锁住之后：返回键改走二次确认、高级设置隐藏、检查更新按钮隐藏、
     * 下载失败只剩重试/退出。解锁只在"检查完成且确认没有新版"时发生 ——
     * 这条路径是真实存在的：用户从旧的通知点进来，而应用其实已经在别处更新过了。
     */
    private boolean forceLocked;

    /** 返回键拦截器。只在 {@link #forceLocked} 时 enabled，否则走系统默认 finish。 */
    private OnBackPressedCallback backCallback;

    /** 正在显示的"必须更新才能继续使用"确认框（防连点叠出多个）。 */
    private AlertDialog exitDlg;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 换肤：必须在 setContentView 之前 —— View 在 inflate 时就把
        // ?attr/kb_xxx 解析成具体颜色了，之后再叠主题不会重画。
        Skin.apply(this);
        setContentView(R.layout.activity_update);

        Skin.mark(this);
        bindViews();
        wireActions();

        tvCurrent.setText(Updater.currentVersion(this));
        // 主数字给版本名，build 号退到下面那行小字里 —— 两者都要，但主次分明
        tvCurLabel.setText(getString(R.string.upd_cur_label)
                + " · " + getString(R.string.upd_build_fmt, Updater.currentVersionCode(this)));
        refreshSourceText();

        // ★ 返回键拦在 Dispatcher 层（targetSdk 34 下 onBackPressed() 已废弃，
        //   OnBackPressedCallback 才是稳定入口）。默认不拦，锁定后 setEnabled(true)。
        backCallback = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                if (forceLocked) confirmForceExit();
                else finish();
            }
        };
        getOnBackPressedDispatcher().addCallback(this, backCallback);

        // 从弹窗/通知带着版本号跳进来 = 外面已经确认过"有新版"，进页面立刻落锁，
        // 不给"趁检查还没回来赶紧按返回"留窗口。
        boolean fromPrompt = getIntent() != null
                && (getIntent().getBooleanExtra(EXTRA_AUTO_DOWNLOAD, false)
                || getIntent().getStringExtra(EXTRA_VERSION) != null);
        if (fromPrompt) lockForceMode();

        // 主页弹窗点了"立即更新"跳过来：直接开下载
        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_AUTO_DOWNLOAD, false)) {
            doCheck(true);
        } else {
            doCheck();
        }
    }

    private void bindViews() {
        tvCurrent = findViewById(R.id.tvCurrent);
        tvCurLabel = findViewById(R.id.tvCurLabel);
        tvLatest = findViewById(R.id.tvLatest);
        tvStatus = findViewById(R.id.tvStatus);
        tvChangelog = findViewById(R.id.tvChangelog);
        tvChangelogLabel = findViewById(R.id.tvChangelogLabel);
        changelogBox = findViewById(R.id.changelogBox);
        tvProgress = findViewById(R.id.tvProgress);
        tvProgressPct = findViewById(R.id.tvProgressPct);
        tvSource = findViewById(R.id.tvSource);
        progressBox = findViewById(R.id.progressBox);
        progressBar = findViewById(R.id.progressBar);
        failBox = findViewById(R.id.failBox);
        tvFailMsg = findViewById(R.id.tvFailMsg);
        btnRetry = findViewById(R.id.btnRetry);
        btnQuit = findViewById(R.id.btnQuit);
        btnUpdateNow = findViewById(R.id.btnUpdateNow);
        btnCheck = findViewById(R.id.btnCheck);
        swAuto = findViewById(R.id.swAuto);
        advHeader = findViewById(R.id.advHeader);
        advBox = findViewById(R.id.advBox);
    }

    private void wireActions() {
        findViewById(R.id.btnBack).setOnClickListener(v -> {
            // ★ 顶栏返回和系统返回必须同一条语义：锁定态下都不是"出去"，而是"要不要退进程"
            if (forceLocked) confirmForceExit();
            else finish();
        });
        btnCheck.setOnClickListener(v -> doCheck());
        btnUpdateNow.setOnClickListener(v -> startUpdate());
        btnRetry.setOnClickListener(v -> {
            hideFail();
            // ★ 重试不能假定"上次已经拿到过版本信息"：如果是检查阶段就失败了
            //   （网络不通 / 证书过期），lastResult.info 是 null，直接 startUpdate()
            //   会在第一行 return 掉 —— 按钮点了没反应，这是最容易被当成死机的行为。
            //   所以按"有没有可用版本信息"分成两条路：有就直接下，没有先重新检查。
            boolean hasInfo = lastResult != null && lastResult.ok()
                    && lastResult.hasUpdate && lastResult.info != null;
            if (hasInfo) startUpdate();
            else doCheck(forceLocked);
        });
        btnQuit.setOnClickListener(v -> {
            // 强制态下退出 = 结束进程；非强制态（已是最新/检查失败）只是离开本页
            if (forceLocked) UpdateDialog.hardExit(this);
            else finish();
        });

        // 高级设置折叠：默认收起，点标题行展开
        advHeader.setOnClickListener(v -> setAdvExpanded(advBox.getVisibility() != View.VISIBLE));
        findViewById(R.id.btnSource).setOnClickListener(v -> editSource());

        // 自动检查开关：必须在这里挂监听 —— 它现在藏在折叠区里，
        // 不挂的话用户拖开折叠区拨开关是"动了但没存"。
        swAuto.setChecked(Updater.autoCheck(this));
        swAuto.setOnCheckedChangeListener((b, checked) -> {
            Updater.setAutoCheck(this, checked);
            Logx.i(Logx.CAT_APP, "自动检查更新：" + (checked ? "开启" : "关闭"));
        });
    }

    private void setAdvExpanded(boolean expanded) {
        advBox.setVisibility(expanded ? View.VISIBLE : View.GONE);
        advHeader.setText(expanded ? R.string.upd_adv_close : R.string.upd_adv_open);
    }

    private void refreshSourceText() {
        tvSource.setText("接口：" + Updater.baseUrl(this) + Updater.slug(this) + "/check");
    }

    // ------------------------------------------------------------ 强制更新锁

    /**
     * 落锁：隐藏高级设置与检查按钮，返回键改为二次确认。
     *
     * <p>★ 全在 UI 线程调用（check 的回调里）。{@link #swAuto} 的监听器不摘掉 ——
     * 它已经不可见了，摘了反而会在解锁后少了联动。
     */
    private void lockForceMode() {
        if (forceLocked) return;
        forceLocked = true;
        if (backCallback != null) backCallback.setEnabled(true);
        // ★ 整块隐藏而不是 setEnabled(false)：拦住的是"改更新源绕开强制"这个动作本身，
        //   灰着还看得见会被反复戳，也容易被当成 bug 报上来。
        advHeader.setVisibility(View.GONE);
        advBox.setVisibility(View.GONE);
        btnCheck.setVisibility(View.GONE);
        // ★ 主按钮不在这里点亮：这一刻还不知道版本信息（check 还在路上）。
        //   提前显示会得到一个点了没反应的按钮（startUpdate 首行就 return），
        //   由 applyResult 在拿到 hasUpdate 之后再显示。
        Logx.i(Logx.CAT_APP, "进入强制更新态：高级设置与更新源已锁定");
    }

    /** 解锁：检查完成且确认没有新版时调用（例如从旧通知点进来，但应用已经升过了）。 */
    private void unlockForceMode() {
        if (!forceLocked) return;
        forceLocked = false;
        if (backCallback != null) backCallback.setEnabled(false);
        advHeader.setVisibility(View.VISIBLE);
        btnCheck.setVisibility(View.VISIBLE);
    }

    /**
     * 「必须更新才能继续使用」二次确认。
     *
     * <p>★ 为什么还要二次确认而不是按返回直接杀进程：直接杀会让用户以为"按一下就闪退"，
     * 反复重进重按，反而更耗流量。确认框把代价讲清楚（退出不会跳过更新），
     * 用户仍然可以选"仍然退出" —— 那是他的权利，我们只负责不给"继续用旧版"这条路。
     */
    private void confirmForceExit() {
        if (isFinishing()) return;
        if (exitDlg != null && exitDlg.isShowing()) return;

        // ★ 1.11.17：换成 KbDialog 卡片。危险按钮「仍然退出」放下面、红字，
        //   主按钮「继续更新」放上面 —— 拇指最省力的位置留给唯一"正确"的选择。
        //   primary 的回调传 null：点了只关确认框（KbDialog 内部会自动 dismiss，
        //   由 Builder.show() 返回的 AlertDialog 负责），不跳任何页面。
        exitDlg = KbDialog.create(this)
                .tag(getString(R.string.upd_force_tag))
                .icon(R.drawable.ic_warning)
                .iconTint(0xFFDC2626)
                .title(getString(R.string.upd_force_exit_title))
                .body(getString(R.string.upd_force_exit_body))
                .primary(getString(R.string.upd_force_exit_ok), null)  // 继续更新：只关确认框
                .danger(getString(R.string.upd_force_exit_quit), v -> UpdateDialog.hardExit(this))
                .show();
    }

    // ------------------------------------------------------------ 检查

    private void doCheck() { doCheck(false); }

    private void doCheck(boolean thenDownload) {
        if (busy) return;
        busy = true;
        btnCheck.setEnabled(false);
        btnCheck.setText(R.string.upd_checking);
        tvStatus.setText(R.string.upd_checking);
        tvStatus.setTextColor(getColor(R.color.upd_on_hero_soft));

        new Thread(() -> {
            Updater.Result r = Updater.check(this);
            ui.post(() -> {
                busy = false;
                btnCheck.setEnabled(true);
                btnCheck.setText(R.string.upd_check);
                applyResult(r);
                if (thenDownload && r.ok() && r.hasUpdate) startUpdate();
            });
        }, "kb-update-check").start();
    }

    private void applyResult(Updater.Result r) {
        lastResult = r;
        hideFail();     // 新一轮检查回来先收掉上一次的失败卡，避免两套出口同时在场

        if (!r.ok()) {
            tvStatus.setText(r.error);
            // 项目还没上传版本属于"发布前的正常状态"，用柔和的黄而不是报错色
            tvStatus.setTextColor(getColor(r.noVersion
                    ? R.color.upd_on_hero_soft : R.color.upd_status_err));
            if (r.noVersion) tvLatest.setText("—");
            btnUpdateNow.setVisibility(View.GONE);
            changelogBox.setVisibility(View.GONE);

            if (forceLocked) {
                // ★ 已经锁定才知道"有新版"（来自弹窗/通知的版本号），结果这次检查没查成：
                //   绝不能把锁解掉 —— 那等于一次网络故障就能绕过强制更新。
                //   但也不能让页面空着，所以复用失败卡：重试（先重查）或退出应用。
                btnCheck.setVisibility(View.GONE);
                showCheckFail(r.error);
            } else {
                // 未锁定（用户自己点进来看看）：把「检查更新」还给他当重试入口
                btnCheck.setVisibility(View.VISIBLE);
                if (r.noVersion) unlockForceMode();
            }
            return;
        }

        Updater.Info info = r.info;
        tvLatest.setText(info.version);

        if (r.hasUpdate) {
            tvStatus.setText(getString(R.string.upd_status_found, info.version));
            tvStatus.setTextColor(getColor(R.color.upd_status_warn));
            // ★ 所有新版都强制（Updater.isForceUpdate 的语义），这里不再判断"是否可稍后"
            if (Updater.isForceUpdate(this, info.version)) lockForceMode();
            btnUpdateNow.setVisibility(View.VISIBLE);
            // 强制期内不给"再查一次"—— 查到的还是同一个新版，只会让人以为能刷出别的结果
            if (forceLocked) btnCheck.setVisibility(View.GONE);
        } else {
            tvStatus.setText(getString(R.string.upd_is_latest));
            tvStatus.setTextColor(getColor(R.color.upd_status_ok));
            btnUpdateNow.setVisibility(View.GONE);
            btnCheck.setVisibility(View.VISIBLE);
            unlockForceMode();
        }

        String log = info.changelog == null ? "" : info.changelog.trim();
        if (log.isEmpty()) {
            changelogBox.setVisibility(View.GONE);
        } else {
            tvChangelog.setText(log);
            tvChangelogLabel.setVisibility(View.VISIBLE);
            tvChangelog.setVisibility(View.VISIBLE);
            changelogBox.setVisibility(View.VISIBLE);
        }
    }

    // ------------------------------------------------------------ 下载并安装

    private void startUpdate() {
        if (lastResult == null || lastResult.info == null || busy) return;

        if (!Updater.canInstall(this)) {
            // ★ 1.11.17：KbDialog 卡片版。这里必须给「去授权」一个真正的跳转，
            //   所以用 primary（点了自动关窗，随后 startActivity 去系统授权页）。
            KbDialog.create(this)
                    .tag(getString(R.string.upd_force_tag))
                    .icon(R.drawable.ic_warning)
                    .iconTint(0xFFD97706)
                    .title(getString(R.string.upd_install_denied))
                    .body(getString(R.string.upd_install_denied_body))
                    .primary(getString(R.string.upd_go_grant), v ->
                            Updater.openInstallPermission(this))
                    .ghost(getString(R.string.cancel), null)
                    .show();
            return;
        }

        hideFail();
        // ★ 失败卡里的「重试下载」会走到这里，而 showFail 把主按钮 GONE 掉了。
        //   下载期间主按钮应该"在场但禁用"（disabled 态的背景已经在 bg_upd_btn.xml 里
        //   做好了），而不是消失 —— 消失会让人以为页面变了，其实还在同一个流程里。
        btnUpdateNow.setVisibility(View.VISIBLE);
        final Updater.Info info = lastResult.info;
        busy = true;
        cancel = new Updater.Cancel();
        btnUpdateNow.setEnabled(false);
        btnCheck.setEnabled(false);
        progressBox.setVisibility(View.VISIBLE);
        progressBar.setProgress(0);
        tvProgressPct.setText(getString(R.string.upd_progress_pct_done, 0));
        tvProgress.setText(R.string.upd_progress_prepare);
        tvStatus.setText(getString(R.string.upd_finding_downloading, info.version));

        new Thread(() -> {
            try {
                File apk = Updater.download(this, info, (done, total) -> ui.post(() -> {
                    if (total > 0) {
                        progressBar.setProgress((int) (done * 1000L / total));
                        int pct = (int) (done * 100L / total);
                        tvProgressPct.setText(getString(R.string.upd_progress_pct_done, pct));
                        // 三段的"已下载 / 总大小"拆到下面那行小字，百分比单独占右上角
                        tvProgress.setText(getString(R.string.upd_progress_size, bytes(done), bytes(total)));
                    } else {
                        tvProgress.setText("已下载 " + bytes(done));
                    }
                }), cancel);

                ui.post(() -> {
                    tvProgress.setText(R.string.upd_verifying);
                    tvProgressPct.setText(getString(R.string.upd_progress_pct_done, 100));
                    progressBar.setProgress(1000);
                });

                ui.post(() -> {
                    tvProgress.setText(R.string.upd_install_now);
                    tvStatus.setText(getString(R.string.upd_status_ready, info.version));
                    tvStatus.setTextColor(getColor(R.color.upd_status_ok));
                    busy = false;
                    btnUpdateNow.setEnabled(true);
                    btnCheck.setEnabled(true);
                    if (!Updater.install(this, apk)) {
                        progressBox.setVisibility(View.GONE);
                        Toast.makeText(this, R.string.upd_no_installer, Toast.LENGTH_LONG).show();
                        showFail(getString(R.string.upd_no_installer));
                    }
                });
            } catch (Exception e) {
                String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                Logx.e(Logx.CAT_APP, "更新下载失败", e);
                ui.post(() -> {
                    busy = false;
                    btnUpdateNow.setEnabled(true);
                    btnCheck.setEnabled(true);
                    showFail(msg);
                });
            }
        }, "kb-update-dl").start();
    }

    /**
     * 下载 / 检查失败的统一出口。
     *
     * <p>★ 强制态下这里**不能**只把进度框藏掉就完事 —— 那样页面看起来和"还没开始"一样，
     * 用户会在原地反复点主按钮，而失败原因（签名不符 / 证书 / 大小不对）他看不到。
     * 所以固定给一张失败卡：红字原因 + 「重试下载」+「退出应用」。
     */
    private void showFail(String msg) {
        progressBox.setVisibility(View.GONE);
        failBox.setVisibility(View.VISIBLE);
        // ★ 失败卡自带「重试下载」，这里必须把底部主按钮收起来：
        //   两个"重试"同屏出现时，用户会以为一个是"重新下载"一个是"重试别的"，
        //   实际行为完全一样。留一个就够，且失败卡里的那个紧挨着失败原因，更自然。
        btnUpdateNow.setVisibility(View.GONE);
        tvFailMsg.setText(getString(R.string.upd_download_fail, msg));
        tvStatus.setText(getString(R.string.upd_download_fail, msg));
        tvStatus.setTextColor(getColor(R.color.upd_status_err));
    }

    /**
     * 检查阶段的失败（还没拿到版本信息）。
     *
     * <p>★ 与 {@link #showFail} 分开是为了文案：这里没有"下载"这回事，
     * 写"下载失败"会让人以为是网络断了在重试下载，实际是查版本那一步就断了。
     * 出口相同（重试 / 退出应用），只是措辞要对得上现场。
     */
    private void showCheckFail(String msg) {
        progressBox.setVisibility(View.GONE);
        failBox.setVisibility(View.VISIBLE);
        btnUpdateNow.setVisibility(View.GONE);   // 同 showFail：出口只留失败卡里那一个
        tvFailMsg.setText(msg);
        tvStatus.setText(msg);
        tvStatus.setTextColor(getColor(R.color.upd_status_err));
    }

    private void hideFail() {
        failBox.setVisibility(View.GONE);
    }

    private static String bytes(long n) {
        if (n <= 0) return "0 B";
        if (n < 1024) return n + " B";
        double kb = n / 1024.0;
        if (kb < 1024) return String.format(Locale.ROOT, "%.0f KB", kb);
        return String.format(Locale.ROOT, "%.1f MB", kb / 1024.0);
    }

    // ------------------------------------------------------------ 更新源

    private void editSource() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (18 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);

        TextView l1 = new TextView(this);
        l1.setText(R.string.upd_slug_title);
        box.addView(l1);

        final EditText etSlug = new EditText(this);
        etSlug.setHint(R.string.upd_slug_hint);
        etSlug.setText(Updater.slug(this));
        etSlug.setSingleLine(true);
        box.addView(etSlug);

        TextView l2 = new TextView(this);
        // ★ 这一行的文案是「修改更新地址」，和 KbDialog 的标题重复了两次
        //   （徽章 + 标题已经各出现一次）。改成只说明"第二栏填什么"。
        l2.setText(R.string.upd_field_base_label);
        l2.setPadding(0, pad / 2, 0, 0);
        box.addView(l2);

        final EditText etBase = new EditText(this);
        etBase.setHint(R.string.upd_hub_hint);
        // 直接把当前生效的完整地址填进去，用户看到的和实际请求的是同一串
        etBase.setText(Updater.baseUrl(this) + Updater.slug(this) + "/check");
        etBase.setSingleLine(true);
        box.addView(etBase);

        TextView tip = new TextView(this);
        tip.setText(R.string.upd_hub_tip);
        tip.setTextSize(12);
        tip.setPadding(0, dp(4), 0, 0);
        box.addView(tip);

        final AlertDialog[] holder = new AlertDialog[1];

        holder[0] = KbDialog.create(this)
                .tag(getString(R.string.upd_source_tag))
                .icon(R.drawable.ic_settings)
                .title(getString(R.string.upd_hub_title))
                .sub(getString(R.string.upd_source_sub))
                .custom(box)
                // ★ 用 primaryKeepOpen：地址填错（不是 http/https 开头）要留在原地
                //   让用户改，不能点一下就关窗。成功分支自己 dismiss。
                .primaryKeepOpen(getString(R.string.ok), v -> {
                    String raw = etBase.getText().toString().trim();
                    if (!raw.startsWith("http://") && !raw.startsWith("https://")) {
                        Toast.makeText(this, R.string.upd_hub_bad, Toast.LENGTH_LONG).show();
                        return;
                    }
                    // 粘贴 .../api/kebiao/latest 也能认：基址与 slug 一起解析出来
                    Updater.Source src = Updater.parseSource(raw);
                    Updater.setBaseUrl(this, src.base);
                    // 地址里带了 slug 就用地址里的；没带才用输入框里手填的
                    String slug = src.slug != null ? src.slug : etSlug.getText().toString().trim();
                    if (slug != null && !slug.isEmpty()) Updater.setSlug(this, slug);
                    refreshSourceText();
                    Toast.makeText(this, R.string.upd_hub_saved, Toast.LENGTH_SHORT).show();
                    if (holder[0] != null && holder[0].isShowing()) holder[0].dismiss();
                    doCheck();
                })
                .ghost(getString(R.string.cancel), null)
                .show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (cancel != null) cancel.cancel();
        // ★ 二次确认框要在 Activity 销毁时收掉，否则会以 WindowLeaked 的形式留一个
        //   "已失去宿主的对话框"（屏幕上还画着，但点它没有任何反应）。
        //   注意这里**不**调 hardExit：onDestroy 也会在系统回收、换肤 recreate 时触发，
        //   那是"正常销毁"不是"用户退出"，杀进程会连带打断安装器的授权时机。
        if (exitDlg != null && exitDlg.isShowing()) exitDlg.dismiss();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 预览退出后本页可能还是预览色，比对一次，不一致就重建
        Skin.maybeRefresh(this);
    }

}
