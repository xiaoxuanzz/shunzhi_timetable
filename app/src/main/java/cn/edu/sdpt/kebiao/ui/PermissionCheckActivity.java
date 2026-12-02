package cn.edu.sdpt.kebiao.ui;

import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import java.util.function.Supplier;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.Logx;
import cn.edu.sdpt.kebiao.notify.ReminderScheduler;
import cn.edu.sdpt.kebiao.core.Skin;

/**
 * 权限检查页：一目了然地展示所有必备权限的状态和快捷入口。
 *
 * <p>★ 本页是<b>诊断页</b>：它的存在意义就是"把问题显示出来"，所以任何一项
 * 探测失败都不允许把整页带崩 —— 崩了就什么都没得看。{@link #checkItem} 因此
 * 整项包了 try/catch(Throwable)，失败时只把那一项显示成「读取失败」。
 *
 * <p>★ 本 Activity 必须在 AndroidManifest 里挂 {@code @style/Theme.Kebiao}：
 * 布局与 drawable 引用了 {@code ?attr/kb_*} 系列 attr，它们的默认值只定义在
 * Theme.Kebiao 里。挂系统 AppCompat 主题时这些 attr 解析不到，inflate 阶段
 * 就会抛异常直接闪退。
 */
public class PermissionCheckActivity extends AppCompatActivity {

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 换肤：必须在 setContentView 之前 —— View 在 inflate 时就把
        // ?attr/kb_xxx 解析成具体颜色了，之后再叠主题不会重画。
        Skin.apply(this);

        // ★ 布局加载本身也兜一层：这是诊断页，宁可退出也不能闪退。
        try {
            setContentView(R.layout.activity_permission);
        } catch (Throwable t) {
            Logx.e(Logx.CAT_UI, "权限检查页布局加载失败", t);
            try {
                Toast.makeText(this, "权限检查页加载失败", Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) { }
            finish();
            return;
        }

        Skin.mark(this);

        // ★ 裸调用 findViewById 后直接 setOnClickListener 会在布局缺 id 时 NPE，
        //   这里判空。
        View back = findViewById(R.id.btnBack);
        if (back != null) {
            back.setOnClickListener(v -> finish());
        }
        Logx.i(Logx.CAT_UI, "打开权限检查页");
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 预览退出后本页可能还是预览色，比对一次，不一致就重建
        Skin.maybeRefresh(this);
        refreshAll();
    }

    private void refreshAll() {
        checkItem(R.id.permNotif, R.id.permNotifStatus, R.id.permNotifBtn,
                R.id.permItemTitle, R.id.permItemDesc,
                () -> notificationsEnabled(this), "通知权限",
                "上课提醒的核心依赖，未开启则收不到任何上课通知",
                this::openNotifSettings);

        checkItem(R.id.permExact, R.id.permExactStatus, R.id.permExactBtn,
                R.id.permExactTitle, R.id.permExactDesc,
                () -> ReminderScheduler.canExact(this), "精确闹钟",
                "Android 12+ 需要单独授权，否则提醒时间可能不准点",
                () -> ReminderScheduler.openExactAlarmSettings(this));

        checkItem(R.id.permBattery, R.id.permBatteryStatus, R.id.permBatteryBtn,
                R.id.permBatteryTitle, R.id.permBatteryDesc,
                () -> ReminderScheduler.isIgnoringBatteryOptimizations(this), "电池优化白名单",
                "国产手机系统会杀后台，加入白名单可大幅降低漏提醒概率",
                () -> ReminderScheduler.openAppSettings(this));

        checkItem(R.id.permOverlay, R.id.permOverlayStatus, R.id.permOverlayBtn,
                R.id.permOverlayTitle, R.id.permOverlayDesc,
                () -> true, "后台运行", "应用已在WorkManager注册定时同步，保持后台刷新",
                null);
    }

    /**
     * 渲染一个权限条目。
     *
     * <p>★ 2026-12-02 修：新增 {@code nameRes} / {@code descRes} 两个 id 参数。
     * 以前四个区块一律 {@code row.findViewById(R.id.permItemTitle)}，但布局里
     * 只有 permNotif 那一块用的是 {@code permItemTitle} / {@code permItemDesc}，
     * permExact / permBattery / permOverlay 各自用的是
     * {@code permExactTitle} / {@code permBatteryTitle} / {@code permOverlayTitle}
     * （Desc 同理）。于是后三块的标题与描述<b>从来没被 Java 设置过</b>，界面全靠
     * 布局里写死的默认文案撑着 —— 代码里的文案一改，界面还是旧的，且没有任何
     * 报错。现在由调用点把自己那一对 id 传进来，四块各自找到自己的 View。
     *
     * <p>★ 探测改成 {@link Supplier}：探测动作（查系统服务、查 ROM 定制接口）
     * 本身也可能抛异常。放进 try 里执行，拿不到结果就当成 null → 显示「读取失败」，
     * 而不是让整页崩掉。
     */
    private void checkItem(int rowId, int statusId, int btnId, int nameRes, int descRes,
                           Supplier<Boolean> probe, String title, String desc, Runnable fixAction) {
        // ---- 第一步：探测。失败 = null（区别于 false「未就绪」）----
        Boolean ok = null;
        try {
            ok = (probe == null) ? Boolean.TRUE : probe.get();
        } catch (Throwable t) {
            Logx.w(Logx.CAT_UI, "权限探测失败：" + title + " / " + t);
        }

        // ---- 第二步：渲染。任何一步失败都只影响这一项 ----
        try {
            View row = findViewById(rowId);
            if (row == null) return;
            row.setVisibility(View.VISIBLE);

            TextView nameView = row.findViewById(nameRes);
            TextView descView = row.findViewById(descRes);
            TextView statusView = findViewById(statusId);
            TextView btnView = findViewById(btnId);

            if (nameView != null) nameView.setText(title);
            if (descView != null) descView.setText(desc);
            if (statusView != null) {
                if (ok == null) {
                    statusView.setText("⚠️ 读取失败");
                    statusView.setTextColor(getColor(R.color.warn));
                } else {
                    statusView.setText(ok ? "✅ 已就绪" : "⚠️ 需要设置");
                    statusView.setTextColor(getColor(ok ? R.color.ok : R.color.warn));
                }
            }
            if (btnView != null) {
                // 读取失败/已就绪/没有修复入口 → 不显示按钮
                boolean needFix = (ok != null && !ok && fixAction != null);
                if (!needFix) {
                    btnView.setVisibility(View.GONE);
                } else {
                    btnView.setVisibility(View.VISIBLE);
                    btnView.setOnClickListener(v -> {
                        try {
                            fixAction.run();
                        } catch (Throwable t) {
                            Logx.w(Logx.CAT_UI, "跳转设置失败：" + title + " / " + t);
                        }
                    });
                }
            }
        } catch (Throwable t) {
            Logx.w(Logx.CAT_UI, "权限项渲染失败：rowId=" + rowId + " / " + t);
            try {
                TextView statusView = findViewById(statusId);
                if (statusView != null) {
                    statusView.setText("⚠️ 读取失败");
                    statusView.setTextColor(getColor(R.color.warn));
                }
            } catch (Throwable ignored) { }
        }
    }

    private boolean notificationsEnabled(Context ctx) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        return nm != null && nm.areNotificationsEnabled();
    }

    private void openNotifSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            startActivity(i);
        } catch (Exception e) {
            ReminderScheduler.openAppSettings(this);
        }
    }
}
