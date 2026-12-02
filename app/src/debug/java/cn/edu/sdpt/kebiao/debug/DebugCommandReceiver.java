package cn.edu.sdpt.kebiao.debug;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.widget.Toast;

import java.util.List;

import cn.edu.sdpt.kebiao.core.Logx;
import cn.edu.sdpt.kebiao.core.Occurrence;
import cn.edu.sdpt.kebiao.core.Repo;
import cn.edu.sdpt.kebiao.notify.ClassAlarmReceiver;
import cn.edu.sdpt.kebiao.notify.ReminderScheduler;

/**
 * 仅 debug 构建存在的自测入口（release 包不含此组件）。
 *
 * 用来在没有真实账号 / 学校接口不可达时，端到端验证通知链路：
 *   adb shell am broadcast -a cn.edu.sdpt.kebiao.DEBUG_SEED    -p cn.edu.sdpt.kebiao
 *   adb shell am broadcast -a cn.edu.sdpt.kebiao.DEBUG_NOTIFY  -p cn.edu.sdpt.kebiao
 *   adb shell am broadcast -a cn.edu.sdpt.kebiao.DEBUG_ALARM   -p cn.edu.sdpt.kebiao
 *
 * 三个命令分别覆盖：
 *   SEED   灌假课表 + 排闹钟，验证排程数量与时刻
 *   NOTIFY 直接发一条课前提醒 + 刷新常驻，验证通知排版
 *   ALARM  模拟系统闹钟到点唤醒，验证 ClassAlarmReceiver 全链路
 */
public class DebugCommandReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent intent) {
        Context app = ctx.getApplicationContext();
        String action = intent == null ? null : intent.getAction();
        if (action == null) return;

        switch (action) {
            case "cn.edu.sdpt.kebiao.DEBUG_SEED": {
                DebugSeedActivity.seed(app);
                int n = ReminderScheduler.rescheduleAll(app);
                Logx.i(Logx.CAT_APP, "debug：手动排程 " + n + " 条");
                Toast.makeText(app, "SEED 完成，排程 " + n + " 条", Toast.LENGTH_LONG).show();
                break;
            }
            case "cn.edu.sdpt.kebiao.DEBUG_SEED_FULL": {
                // 今天 6 大节全满：压测今日卡（固定 6 行）与网格排版
                DebugSeedActivity.seedFullDay(app);
                int n = ReminderScheduler.rescheduleAll(app);
                Logx.i(Logx.CAT_APP, "debug：满课数据已灌入，排程 " + n + " 条");
                Toast.makeText(app, "满课数据已灌入，排程 " + n + " 条", Toast.LENGTH_LONG).show();
                break;
            }
            case "cn.edu.sdpt.kebiao.DEBUG_NOTIFY": {
                DebugSeedActivity.seed(app);
                List<Occurrence> list = Repo.get(app).upcomingOccurrences(2);
                if (list.isEmpty()) {
                    Toast.makeText(app, "没有可提醒的课程", Toast.LENGTH_LONG).show();
                    break;
                }
                Occurrence target = list.get(0);
                cn.edu.sdpt.kebiao.notify.Notify.postClassAlert(app, target);
                ReminderScheduler.rescheduleAll(app);
                Toast.makeText(app, "已发通知：" + target.courseName, Toast.LENGTH_LONG).show();
                break;
            }
            case "cn.edu.sdpt.kebiao.DEBUG_ALARM": {
                DebugSeedActivity.seed(app);
                List<Occurrence> list = Repo.get(app).upcomingOccurrences(2);
                if (list.isEmpty()) {
                    Toast.makeText(app, "没有课程", Toast.LENGTH_LONG).show();
                    break;
                }
                Occurrence target = list.get(0);
                // 把"课前 1 小时"的时刻改到刚刚过去一点，模拟闹钟到点
                Intent fake = new Intent(app, ClassAlarmReceiver.class);
                fake.setAction(ClassAlarmReceiver.ACTION_ALERT);
                fake.putExtra(ClassAlarmReceiver.EXTRA_KEY, target.key);
                fake.putExtra(ClassAlarmReceiver.EXTRA_START,
                        System.currentTimeMillis() - 55 * 60_000L);
                app.sendBroadcast(fake);
                Toast.makeText(app, "已模拟闹钟唤醒：" + target.courseName,
                        Toast.LENGTH_LONG).show();
                break;
            }
            case "cn.edu.sdpt.kebiao.DEBUG_ONEHOUR": {
                // 造一节"60 分钟后上课"的课，验证标题会写"还有 1 小时"
                DebugSeedActivity.seed(app);
                Occurrence o = new Occurrence();
                long soon = System.currentTimeMillis() + 60 * 60_000L;
                java.time.ZonedDateTime z = java.time.ZonedDateTime.ofInstant(
                        java.time.Instant.ofEpochMilli(soon),
                        java.time.ZoneId.systemDefault());
                o.date = z.toLocalDate().toString();
                o.day = z.getDayOfWeek().getValue();
                o.week = 1;
                o.courseName = "临时调课测试";
                o.room = "5-302";
                o.teacher = "测试老师";
                o.startSection = 5;
                o.endSection = 6;
                o.startMinutes = z.getHour() * 60 + z.getMinute();
                o.endMinutes = o.startMinutes + 90;
                o.key = "debug-onehour-" + soon;
                cn.edu.sdpt.kebiao.notify.Notify.postClassAlert(app, o);
                Toast.makeText(app, "已发 1 小时测试通知", Toast.LENGTH_SHORT).show();
                break;
            }
            case "cn.edu.sdpt.kebiao.DEBUG_FIRE": {
                // 真·端到端：向系统登记一个 12 秒后到点的精确闹钟，
                // 然后调用方把 App 强杀；如果 12 秒后通知出现、
                // 日志里出现"系统闹钟唤醒"，就证明提醒不依赖进程存活。
                DebugSeedActivity.seed(app);
                List<Occurrence> list2 = Repo.get(app).upcomingOccurrences(2);
                if (list2.isEmpty()) {
                    Toast.makeText(app, "没有课程", Toast.LENGTH_LONG).show();
                    break;
                }
                Occurrence t2 = list2.get(0);
                long at = System.currentTimeMillis() + 12_000L;
                Intent i2 = new Intent(app, ClassAlarmReceiver.class);
                i2.setAction(ClassAlarmReceiver.ACTION_ALERT);
                i2.setData(android.net.Uri.parse("kbdebug://" + at));
                i2.putExtra(ClassAlarmReceiver.EXTRA_KEY, t2.key);
                i2.putExtra(ClassAlarmReceiver.EXTRA_START,
                        at - cn.edu.sdpt.kebiao.core.Config.REMIND_AHEAD_MINUTES * 60_000L);
                android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(
                        app, 990_001, i2,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT
                                | android.app.PendingIntent.FLAG_IMMUTABLE);
                android.app.AlarmManager am = app.getSystemService(android.app.AlarmManager.class);
                if (am != null) {
                    am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, at, pi);
                }
                Logx.i(Logx.CAT_ALARM, "debug：已登记 12 秒后的真实闹钟，等会儿强杀 App 验证");
                Toast.makeText(app, "12 秒后触发，现在可以强杀 App", Toast.LENGTH_LONG).show();
                break;
            }
            case "cn.edu.sdpt.kebiao.DEBUG_LOGIN": {
                // 从应用内部拉起登录页并注入伪造会话凭据，
                // 用来验证"轮询能否发现 SPA 登录完成"（LoginActivity 本身不导出）
                Intent li = new Intent();
                li.setClassName(app.getPackageName(), "cn.edu.sdpt.kebiao.ui.LoginActivity");
                li.putExtra("what", "inject");
                li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                app.startActivity(li);
                Toast.makeText(app, "已拉起登录页自测", Toast.LENGTH_SHORT).show();
                break;
            }
            case "cn.edu.sdpt.kebiao.DEBUG_UPDATE_CHECK": {
                // 立刻跑一遍后台检查更新（不等 WorkManager 的 6 小时周期），
                // 用来验证"后台推送"整条链路：check → shouldPrompt/shouldNotify → 通知
                Thread t = new Thread(() -> {
                    cn.edu.sdpt.kebiao.core.Updater.Result r =
                            cn.edu.sdpt.kebiao.core.Updater.check(app);
                    String msg = !r.ok()
                            ? ("检查失败：" + r.error)
                            : (r.hasUpdate
                                ? ("发现新版本 " + r.info.version + "（本机 " + r.currentVersion + "）")
                                : ("已是最新：" + r.currentVersion));
                    Logx.i(Logx.CAT_APP, "debug：UPDATE_CHECK → " + msg);
                    if (r.ok() && r.hasUpdate) {
                        boolean prompt = cn.edu.sdpt.kebiao.core.Updater.shouldPrompt(app, r.info.version);
                        boolean notify = cn.edu.sdpt.kebiao.core.Updater.shouldNotify(app, r.info.version);
                        Logx.i(Logx.CAT_APP, "debug：shouldPrompt=" + prompt + " shouldNotify=" + notify);
                        if (prompt && notify) {
                            cn.edu.sdpt.kebiao.notify.Notify.postUpdateAvailable(
                                    app, r.info.version, r.info.changelog, r.info.filesize);
                            cn.edu.sdpt.kebiao.core.Updater.markNotified(app, r.info.version);
                        } else {
                            Logx.i(Logx.CAT_APP, "debug：被去重/推迟规则拦下，未推送");
                        }
                    }
                    new android.os.Handler(app.getMainLooper())
                            .post(() -> Toast.makeText(app, "UPDATE_CHECK：" + msg,
                                    Toast.LENGTH_LONG).show());
                }, "kb-debug-update-check");
                t.setDaemon(true);
                t.start();
                break;
            }
            case "cn.edu.sdpt.kebiao.DEBUG_UPDATE_RESET": {
                // 清掉"已推送过"与"已推迟"标记，方便反复测推送
                cn.edu.sdpt.kebiao.core.Updater.clearNotified(app);
                cn.edu.sdpt.kebiao.core.Updater.clearSnooze(app);
                cn.edu.sdpt.kebiao.notify.Notify.cancelUpdateAvailable(app);
                Logx.i(Logx.CAT_APP, "debug：已清空更新推送去重与推迟标记");
                Toast.makeText(app, "更新标记已重置", Toast.LENGTH_SHORT).show();
                break;
            }
            case "cn.edu.sdpt.kebiao.DEBUG_UPDATE_NOTIFY": {
                // 不发网络，直接渲染一条"发现新版本"通知，验证排版/点击跳转
                cn.edu.sdpt.kebiao.notify.Notify.postUpdateAvailable(app,
                        "9.9.9", "debug 渲染测试\n第二行说明\n第三行说明", 1_831_513L);
                Toast.makeText(app, "已发更新通知（假版本 9.9.9）", Toast.LENGTH_LONG).show();
                break;
            }
            case "cn.edu.sdpt.kebiao.DEBUG_DOWNLOAD_NOW": {
                // 直接走"下载 → 校验签名 → 拉起安装器"，不开界面
                new Thread(() -> {
                    try {
                        cn.edu.sdpt.kebiao.core.Updater.Result r =
                                cn.edu.sdpt.kebiao.core.Updater.check(app);
                        if (!r.ok() || !r.hasUpdate) {
                            new android.os.Handler(app.getMainLooper()).post(() ->
                                    Toast.makeText(app, "没有可下载的新版本", Toast.LENGTH_LONG).show());
                            return;
                        }
                        java.io.File apk = cn.edu.sdpt.kebiao.core.Updater.download(
                                app, r.info, null, null);
                        Logx.i(Logx.CAT_APP, "debug：下载并校验通过 → " + apk.length() + " 字节");
                        boolean ok = cn.edu.sdpt.kebiao.core.Updater.install(app, apk);
                        new android.os.Handler(app.getMainLooper()).post(() ->
                                Toast.makeText(app, ok ? "已拉起安装器" : "拉起安装器失败",
                                        Toast.LENGTH_LONG).show());
                    } catch (Exception e) {
                        Logx.e(Logx.CAT_APP, "debug：下载失败", e);
                        new android.os.Handler(app.getMainLooper()).post(() ->
                                Toast.makeText(app, "下载失败：" + e.getMessage(),
                                        Toast.LENGTH_LONG).show());
                    }
                }, "kb-debug-download").start();
                break;
            }
            default:
                break;
        }
    }
}

