package cn.edu.sdpt.kebiao.notify;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import cn.edu.sdpt.kebiao.core.Logx;
import cn.edu.sdpt.kebiao.core.Updater;
import cn.edu.sdpt.kebiao.ui.MainActivity;

/**
 * 开机 / 应用被替换 / 改时间改时区后重建闹钟。
 *
 * AlarmManager 的闹钟在**重启后会全部丢失**（这是系统行为，不是 bug），
 * 所以必须监听 BOOT_COMPLETED 重新排程；否则用户重启手机当天就可能漏掉提醒。
 * 改系统时间、换时区同样会让已排的时刻失准，一并重建。
 *
 * 另外这里还负责**应用内更新装完之后把界面拉回来**：
 * 覆盖安装时系统会杀掉旧进程，装完再发 MY_PACKAGE_REPLACED 给新版本的自己。
 * 如果这次替换是我们自己的更新流程发起的（Updater 事先落了标记），
 * 就主动把 MainActivity 拉起来，用户看到的就是"更新完自动重启回到应用"；
 * 用户手动装包或应用商店更新时没有这个标记，不会乱跳界面。
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (action == null) return;
        final Context app = ctx.getApplicationContext();
        Log.i(TAG, "收到 " + action + "，重建提醒排程");

        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            relaunchAfterSelfUpdate(app);
        }

        // 结果接收器里跑网络/磁盘操作会拖住广播，丢到线程做
        Thread t = new Thread(() -> {
            try {
                ReminderScheduler.ensureChannels(app);
                if (!ReminderScheduler.alertsEnabled(app)) return;
                // 开机时不联网拉课表（可能没网/没解锁 Keystore），
                // 先用磁盘缓存把闹钟排上，App 打开或 WorkManager 跑起来后再校准。
                int n = ReminderScheduler.rescheduleAll(app);
                Log.i(TAG, "重启后排了 " + n + " 条提醒");
            } catch (Exception e) {
                Log.w(TAG, "重建排程失败", e);
            }
        }, "kb-boot-reschedule");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 我们自己的更新装完了 → 把应用拉回前台，让用户"更新完直接就在应用里"。
     *
     * 只认自己落的标记（{@link Updater#takePendingInstall}）：
     * 从应用商店或手动安装包更新时不该擅自弹出界面。
     *
     * <p>注意：{@code MY_PACKAGE_REPLACED} 是广播接收器里的后台上下文，Android 10 起
     * 后台启动 Activity 会被系统拦截（日志 {@code Background activity launch blocked} /
     * {@code BAL_BLOCK}），在 Android 14 上更是直接 {@code result code=102}。
     * 所以这里分两步：先尝试直接拉起（旧系统、以及恰好还有可见窗口时能成），
     * 被拦了就发一条高优先级通知当兜底——点一下即回到应用，体验接近"自动打开"。
     */
    private static void relaunchAfterSelfUpdate(Context app) {
        try {
            String pending = Updater.takePendingInstall(app);
            if (pending == null) {
                Log.i(TAG, "本次是外部安装（非应用内更新），不自动拉起界面");
                return;
            }
            String ver = Updater.currentVersion(app);
            Logx.i(Logx.CAT_APP, "应用已更新到 " + ver + "，尝试自动重新打开");
            Intent i = new Intent(app, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            try {
                app.startActivity(i);
            } catch (Exception e) {
                Logx.w(Logx.CAT_APP, "后台拉起被系统拒绝：" + e.getMessage());
            }
            // 无论拉起是否被拦都发一条通知：被拦时它是唯一入口，
            // 拉起成功时它顺手提示"已经是最新版"，用户划掉即可。
            Notify.postUpdateDone(app, ver);
        } catch (Exception e) {
            Logx.w(Logx.CAT_APP, "更新后自动拉起失败：" + e.getMessage());
        }
    }
}
