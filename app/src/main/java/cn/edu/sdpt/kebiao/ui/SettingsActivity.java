package cn.edu.sdpt.kebiao.ui;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import java.io.File;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.Logx;
import cn.edu.sdpt.kebiao.core.Updater;
import cn.edu.sdpt.kebiao.notify.Notify;
import cn.edu.sdpt.kebiao.notify.ReminderScheduler;
import cn.edu.sdpt.kebiao.core.Repo;
import cn.edu.sdpt.kebiao.core.Skin;

/**
 * 设置与日志页。
 *
 * 导出流程：Logx 把最近日志写成一份 .txt（导出前整篇再过一遍脱敏），
 * 通过 FileProvider 换成 content:// URI，用 ACTION_SEND 交给系统分享面板
 * —— 微信 / QQ / 邮件 / 文件都能收，不需要任何存储权限。
 */
public class SettingsActivity extends AppCompatActivity {

    private TextView logStat, logBox;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 换肤：必须在 setContentView 之前 —— View 在 inflate 时就把
        // ?attr/kb_xxx 解析成具体颜色了，之后再叠主题不会重画。
        Skin.apply(this);
        setContentView(R.layout.activity_settings);
        Skin.mark(this);
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());

        logStat = findViewById(R.id.logStat);
        logBox = findViewById(R.id.logBox);

        findViewById(R.id.btnGoReminder).setOnClickListener(v ->
                startActivity(new Intent(this, ReminderActivity.class)));
        findViewById(R.id.btnExportLog).setOnClickListener(v -> exportAndShare());
        findViewById(R.id.btnViewLog).setOnClickListener(v -> toggleView());
        findViewById(R.id.btnClearLog).setOnClickListener(v -> clearLog());
        findViewById(R.id.btnTestNotif).setOnClickListener(v -> testNotification());
        findViewById(R.id.btnLogout).setOnClickListener(v -> doLogout());
        findViewById(R.id.btnCheckUpdate).setOnClickListener(v ->
                startActivity(new Intent(this, UpdateActivity.class)));
        findViewById(R.id.btnClearCache).setOnClickListener(v -> clearCache());
        findViewById(R.id.rowSkin).setOnClickListener(v ->
                startActivity(new Intent(this, ThemeActivity.class)));

        Logx.i(Logx.CAT_UI, "打开设置页");
    }

    /**
     * 把当前配色画到设置页左侧那个三色条上。
     *
     * <p>用三段实色而不是一整块：用户一眼就能看出「顶栏是什么色、主色是什么色、
     * 今天高亮是什么色」，比写一行「晴空书影」这种名字直观得多 ——
     * 名字只有用户已经知道那套方案长什么样时才有信息量。
     */
    private void refreshSkinRow() {
        Skin.Scheme s = Skin.scheme(this);
        int[] ids = new int[]{R.id.sw0, R.id.sw1, R.id.sw2};
        int[] colors = new int[]{s.h0, s.brand, s.today};
        for (int i = 0; i < ids.length; i++) {
            View v = findViewById(ids[i]);
            if (v != null) v.setBackgroundColor(colors[i]);
        }
        TextView now = findViewById(R.id.skinNow);
        if (now != null) now.setText(s.name + " · " + s.desc);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 预览退出后本页可能还是预览色，比对一次，不一致就重建
        Skin.maybeRefresh(this);
        refreshSkinRow();
        TextView rem = findViewById(R.id.remState);
        boolean alerts = ReminderScheduler.alertsEnabled(this);
        boolean notif = notifEnabled(this);
        boolean exact = ReminderScheduler.canExact(this);
        boolean logged = Repo.get(this).store().hasSession();
        StringBuilder sb = new StringBuilder();
        sb.append("课前提醒：").append(alerts ? "已开启" : "已关闭").append('\n');
        sb.append("通知权限：").append(notif ? "已授予" : "未授予（收不到任何通知）").append('\n');
        sb.append("精确闹钟：").append(exact ? "已授予" : "未授予（提醒时间会不准点）").append('\n');
        sb.append("登录状态：").append(logged ? "有效" : "需要登录");
        rem.setText(sb);

        logStat.setText("当前内存中 " + Logx.get().recent().size() + " 条，磁盘保留最近 7 天");

        // 更新区块
        TextView updVersion = findViewById(R.id.updVersion);
        TextView updState = findViewById(R.id.updState);
        updVersion.setText("当前版本 " + Updater.currentVersion(this)
                + "（" + Updater.currentVersionCode(this) + "）");
        long last = Updater.lastCheckMs(this);
        String seen = Updater.lastSeenVersion(this);
        StringBuilder us = new StringBuilder();
        if (last <= 0) {
            us.append("尚未检查过更新");
        } else {
            us.append("上次检查：").append(ago(last));
            if (!seen.isEmpty()) us.append("，发现 ").append(seen);
        }
        us.append(Updater.autoCheck(this) ? "\n自动检查：已开启" : "\n自动检查：已关闭");
        updState.setText(us);

        refreshCacheStat();
    }

    /** 把磁盘上的缓存占用刷新到「存储与缓存」那一行。 */
    private void refreshCacheStat() {
        TextView cacheStat = findViewById(R.id.cacheStat);
        if (cacheStat == null) return;
        long bytes = Repo.get(this).cacheBytes();
        if (bytes <= 0) {
            cacheStat.setText(R.string.set_cache_none);
        } else {
            cacheStat.setText(getString(R.string.set_cache_used, fmtSize(bytes)));
        }
    }

    /** 1024 进制的人类可读大小。 */
    private static String fmtSize(long b) {
        if (b < 1024L) return b + " B";
        if (b < 1024L * 1024L) return String.format(java.util.Locale.CHINA, "%.1f KB", b / 1024.0);
        return String.format(java.util.Locale.CHINA, "%.1f MB", b / 1024.0 / 1024.0);
    }

    /**
     * 清除缓存 —— 只清课表/附件/更新包，<b>不动登录态</b>。
     * 和「退出登录」的区别就在这里：退出会连令牌一起清掉并要求重新登录。
     */
    private void clearCache() {
        final Repo repo = Repo.get(this);
        final long before = repo.cacheBytes();
        if (before <= 0) {
            Toast.makeText(this, R.string.set_cache_none, Toast.LENGTH_SHORT).show();
            return;
        }
        // ★ 清缓存不可逆（课表要重新联网拉），确认键走 danger
        KbDialog.create(this)
                .icon(R.drawable.ic_refresh)
                .title(getString(R.string.set_cache_clear))
                .body(getString(R.string.set_cache_dialog_msg, fmtSize(before)))
                .danger(getString(R.string.set_cache_clear), v -> {
                    Toast.makeText(this, R.string.set_cache_clearing, Toast.LENGTH_SHORT).show();
                    new Thread(() -> {
                        long freed = 0L;
                        String err = null;
                        try {
                            freed = repo.clearCache();
                        } catch (Exception e) {
                            err = e.getMessage();
                            Logx.e(Logx.CAT_DATA, "清除缓存失败", e);
                        }
                        final long f = freed;
                        final String e2 = err;
                        runOnUiThread(() -> {
                            if (e2 != null) {
                                Toast.makeText(this, "清除失败：" + e2, Toast.LENGTH_LONG).show();
                            } else {
                                Toast.makeText(this,
                                        getString(R.string.set_cache_done, fmtSize(f)),
                                        Toast.LENGTH_SHORT).show();
                            }
                            refreshCacheStat();
                        });
                    }, "kb-clear-cache").start();
                })
                .ghost(getString(R.string.cancel), null)
                .show();
    }

    /** "3 分钟前" / "2 小时前" 这种人话时间。 */
    private static String ago(long ms) {
        long d = System.currentTimeMillis() - ms;
        if (d < 60_000L) return "刚刚";
        if (d < 3600_000L) return (d / 60_000L) + " 分钟前";
        if (d < 24 * 3600_000L) return (d / 3600_000L) + " 小时前";
        return (d / (24 * 3600_000L)) + " 天前";
    }

    private boolean notifEnabled(Context ctx) {
        android.app.NotificationManager nm =
                ctx.getSystemService(android.app.NotificationManager.class);
        return nm != null && nm.areNotificationsEnabled();
    }

    private void toggleView() {
        if (logBox.getVisibility() == View.VISIBLE) {
            logBox.setVisibility(View.GONE);
            return;
        }
        java.util.List<String> recent = Logx.get().recent();
        int from = Math.max(0, recent.size() - 200);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < recent.size(); i++) sb.append(recent.get(i)).append('\n');
        logBox.setText(sb.length() == 0 ? "（暂无日志）" : sb);
        logBox.setVisibility(View.VISIBLE);
    }

    private void exportAndShare() {
        try {
            File f = Logx.get().exportSnapshot(this, null);
            Uri uri = FileProvider.getUriForFile(this,
                    getPackageName() + ".fileprovider", f);
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_SUBJECT, "顺职课表运行日志 " + f.getName())
                    .putExtra(Intent.EXTRA_TEXT, "顺职课表运行日志（已脱敏，不含令牌等凭据）")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, getString(R.string.set_export)));
            Toast.makeText(this, R.string.set_exported_ok, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.set_export_fail, e.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------ 退出登录

    
    private void testNotification() {
        Notify.testAlert(this);
        Toast.makeText(this, "已发送测试通知，请下拉通知栏查看", Toast.LENGTH_SHORT).show();
        Logx.i(Logx.CAT_UI, "用户点击了测试通知");
    }
    private void doLogout() {
        // ★ 退出登录会清掉全部凭据 → 危险按钮 + 红色图标
        KbDialog.create(this)
                .icon(R.drawable.ic_user)
                .iconTint(0xFFDC2626)
                .title("退出登录")
                .body("将清除本机保存的全部登录凭据和课表缓存。\n\n之后需要重新登录才能继续使用。")
                .danger("退出登录", v -> {
                    new Thread(() -> {
                        try {
                            Repo.get(this).clearAll();
                        } catch (Exception e) {
                            Logx.e(Logx.CAT_LOGIN, "退出登录时清理数据失败", e);
                        }
                        runOnUiThread(() -> {
                            Toast.makeText(this, "已安全退出登录", Toast.LENGTH_SHORT).show();
                            // 跳回登录页
                            Intent intent = new Intent(this, LoginActivity.class);
                            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(intent);
                            finishAffinity();
                        });
                    }, "kb-logout").start();
                })
                .ghost(getString(R.string.cancel), null)
                .cancelable(true)
                .show();
    }

    private void clearLog() {
        // ★ 清空日志不可恢复 → danger；但只动日志，图标用 info 不用 warning
        KbDialog.create(this)
                .icon(R.drawable.ic_info)
                .title(getString(R.string.set_clear))
                .body("会删除本机保存的全部运行日志，不影响课表与提醒。")
                .danger(getString(R.string.set_clear), v -> {
                    Logx.get().clear();
                    logBox.setText("");
                    logBox.setVisibility(View.GONE);
                    logStat.setText("当前内存中 0 条，磁盘保留最近 7 天");
                    Toast.makeText(this, R.string.set_cleared, Toast.LENGTH_SHORT).show();
                })
                .ghost(getString(R.string.cancel), null)
                .show();
    }
}

