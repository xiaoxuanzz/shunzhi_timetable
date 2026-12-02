package cn.edu.sdpt.kebiao.ui;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

import java.util.List;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.Campus;
import cn.edu.sdpt.kebiao.core.Occurrence;
import cn.edu.sdpt.kebiao.core.Repo;
import cn.edu.sdpt.kebiao.notify.Notify;
import cn.edu.sdpt.kebiao.notify.ReminderScheduler;
import cn.edu.sdpt.kebiao.core.Skin;

/**
 * 提醒设置页。
 *
 * 这个页面的职责是把"为什么收不到提醒"讲清楚并给出一键入口：
 *   · 通知权限（没开就不能用提醒 —— 首页也会拦）
 *   · Android 12+ 的"闹钟和提醒"精确闹钟权限
 *   · 电池优化白名单（国产 ROM 杀后台）
 *   · 通知渠道是否被单独关掉
 * 另外列出未来几条提醒，让用户当场能确认"排程到底生效了没有"。
 */
public class ReminderActivity extends AppCompatActivity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private LinearLayout permBox, previewBox;
    private TextView stateLine, howLine;
    private SwitchCompat swAlert;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 换肤：必须在 setContentView 之前 —— View 在 inflate 时就把
        // ?attr/kb_xxx 解析成具体颜色了，之后再叠主题不会重画。
        Skin.apply(this);
        setContentView(R.layout.activity_reminder);
        Skin.mark(this);
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());

        permBox = findViewById(R.id.permBox);
        previewBox = findViewById(R.id.previewBox);
        stateLine = findViewById(R.id.stateLine);
        howLine = findViewById(R.id.howLine);
        swAlert = findViewById(R.id.swAlert);
        findViewById(R.id.btnChannel).setOnClickListener(v -> openChannels());

        swAlert.setChecked(ReminderScheduler.alertsEnabled(this));
        swAlert.setOnCheckedChangeListener((b, on) -> {
            if (b.isPressed()) {
                ReminderScheduler.setAlertsEnabled(this, on);
                refresh();
            }
        });
    }

    private void openChannels() {
        // 优先开"应用级通知设置"：一屏能看到全部四个渠道（上课提醒 / 上课中提醒 /
        // 系统与登录 / 应用更新），用户想关哪个声音就直接关哪个。
        // 以前这里直接跳 class_alert 单个渠道页，用户改完「上课提醒」就回不来了，
        // 「上课中提醒」的声音根本没地方点。
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            startActivity(i);
            return;
        } catch (Exception ignored) { }
        try {
            Intent i = new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                    .putExtra(Settings.EXTRA_CHANNEL_ID, Notify.CH_LIVE_V2);
            startActivity(i);
        } catch (Exception e) {
            try {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(android.net.Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception ignored) {
                ReminderScheduler.openAppSettings(this);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 预览退出后本页可能还是预览色，比对一次，不一致就重建
        Skin.maybeRefresh(this);
        refresh();
    }

    private void refresh() {
        permBox.removeAllViews();

        boolean notif = notifEnabled();
        if (!notif) {
            addPerm("通知权限未开启",
                    "上课提醒靠系统通知送达。没这个权限，App 无法提醒，也不能算完整可用。",
                    "去开启", v -> {
                        if (android.os.Build.VERSION.SDK_INT >= 33) {
                            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 51);
                        } else {
                            openChannels();
                        }
                    });
        }
        if (android.os.Build.VERSION.SDK_INT >= 31 && !ReminderScheduler.canExact(this)) {
            addPerm("缺少「闹钟和提醒」权限",
                    "课前 1 小时的提醒要用精确闹钟。没有这个权限，系统会把提醒时间挪到不确定的窗口。",
                    "去授权", v -> ReminderScheduler.openExactAlarmSettings(this));
        }
        if (!ReminderScheduler.isIgnoringBatteryOptimizations(this)) {
            addPerm("建议允许后台无限制运行",
                    "部分系统会限制后台活动。提醒用的是系统闹钟（不依赖 App 进程存活），"
                            + "但加入白名单能进一步降低漏提醒的概率。",
                    "去设置", v -> ReminderScheduler.openBatterySettings(this));
        }
        if (!Repo.get(this).store().hasSession()) {
            addPerm("还没登录",
                    "需要先登录顺职大统一认证并拉到课表，才能排上课提醒。",
                    "去登录", v -> startActivity(new Intent(this, LoginActivity.class)));
        }

        boolean ready = notif && ReminderScheduler.alertsEnabled(this)
                && (android.os.Build.VERSION.SDK_INT < 31 || ReminderScheduler.canExact(this));
        // 渠道有没有声音只能问系统：代码里 setSound 只是"创建时的默认值"，
        // 用户在系统设置里关掉之后 App 完全无从感知，得主动查一次再如实告诉他。
        boolean alertSound = Notify.channelHasSound(this, Notify.CH_ALERT);
        boolean liveSound = Notify.channelHasSound(this, Notify.CH_LIVE_V2);

        new Thread(() -> {
            int n = 0;
            List<Occurrence> upcoming = java.util.Collections.emptyList();
            try {
                if (ready) n = ReminderScheduler.rescheduleAll(this);
                upcoming = Repo.get(this).upcomingOccurrences(3);
            } catch (Exception ignored) { }
            final int fn = n;
            final List<Occurrence> fu = upcoming;
            ui.post(() -> {
                stateLine.setText(!ReminderScheduler.alertsEnabled(this)
                        ? "提醒已关闭"
                        : (ready ? getString(R.string.rem_ok, fn) : "还有权限没开，提醒可能不准"));
                stateLine.setTextColor(getColor(ready ? R.color.ok : R.color.warn));
                howLine.setText("通知由系统闹钟在课前 1 小时触发，不依赖 App 是否打开；"
                        + "上课后每 30 分钟还会提醒一次「还有多久下课」（普通通知，不常驻） 。"
                        + "重启手机、改系统时间后会自动重排。课表提前缓存在本机（加密），"
                        + "断网也能正常提醒。\n\n"
                        + "声音："
                        + (alertSound ? "课前提醒 有声" : "课前提醒 已被静音")
                        + " · "
                        + (liveSound ? "上课中提醒 有声" : "上课中提醒 已被静音")
                        + (alertSound && liveSound ? "（默认打开，可在系统通知设置里单独关闭）"
                        : "（去系统通知设置里打开「声音」即可）"));
                renderPreview(fu);
            });
        }, "kb-rem-refresh").start();
    }

    private void renderPreview(List<Occurrence> upcoming) {
        previewBox.removeAllViews();
        if (upcoming.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText(R.string.rem_preview_empty);
            tv.setTextSize(13f);
            tv.setTextColor(getColor(R.color.text_muted));
            tv.setPadding(dp(4), dp(6), dp(4), dp(6));
            previewBox.addView(tv);
            return;
        }
        int shown = 0;
        long now = System.currentTimeMillis();
        for (Occurrence o : upcoming) {
            if (o.startEpochMs() <= now) continue;
            if (shown++ >= 6) break;
            View v = LayoutInflater.from(this).inflate(R.layout.item_remind_preview, previewBox, false);
            ((TextView) v.findViewById(R.id.rpDate)).setText(prettyDate(o.date));
            ((TextView) v.findViewById(R.id.rpTime)).setText(fmt(o.startMinutes));
            ((TextView) v.findViewById(R.id.rpName)).setText(o.courseName);
            ((TextView) v.findViewById(R.id.rpRoom)).setText(Campus.describe(o.room));
            previewBox.addView(v);
        }
    }

    private String prettyDate(String iso) {
        try {
            java.time.LocalDate d = java.time.LocalDate.parse(iso);
            java.time.LocalDate today = java.time.LocalDate.now();
            long diff = java.time.temporal.ChronoUnit.DAYS.between(today, d);
            String[] names = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};
            if (diff == 0) return "今天 " + names[d.getDayOfWeek().getValue() - 1];
            if (diff == 1) return "明天 " + names[d.getDayOfWeek().getValue() - 1];
            return (d.getMonthValue()) + "/" + d.getDayOfMonth() + " " + names[d.getDayOfWeek().getValue() - 1];
        } catch (Exception e) {
            return iso;
        }
    }

    private void addPerm(String title, String body, String action, View.OnClickListener click) {
        View v = LayoutInflater.from(this).inflate(R.layout.item_perm, permBox, false);
        ((TextView) v.findViewById(R.id.permTitle)).setText(title);
        ((TextView) v.findViewById(R.id.permBody)).setText(body);
        TextView a = v.findViewById(R.id.permAction);
        a.setText(action);
        a.setOnClickListener(click);
        permBox.addView(v);
    }

    private boolean notifEnabled() {
        android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
        return nm != null && nm.areNotificationsEnabled();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] g) {
        super.onRequestPermissionsResult(req, p, g);
        refresh();
    }

    private static String fmt(int m) { return m / 60 + ":" + String.format("%02d", m % 60); }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
}
