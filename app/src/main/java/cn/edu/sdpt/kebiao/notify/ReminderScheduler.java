package cn.edu.sdpt.kebiao.notify;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import cn.edu.sdpt.kebiao.core.Config;
import cn.edu.sdpt.kebiao.core.Logx;
import cn.edu.sdpt.kebiao.core.Occurrence;
import cn.edu.sdpt.kebiao.core.Repo;

/**
 * 提醒调度器 —— "不打开软件也能实时发送"的实现核心。
 *
 * 为什么不用 WorkManager 单独扛：
 *   WorkManager 只保证" eventually 会跑"，窗口是分钟到小时级，
 *   做不到"上课前 1 小时"这种准点语义。
 *
 * 所以这里用 **AlarmManager 精确闹钟** 逐节排程：
 *   · setExactAndAllowWhileIdle —— 能穿透 Doze，进程被杀、手机待机也照响
 *   · 闹钟登记在系统 AlarmManagerService 里，与 App 进程生死无关
 *   · 每次触发后自动排下一节（链式），不依赖 App 在前台
 *   · 开机 / 换时区 / 改系统时间后由 BootReceiver 重建
 *   · WorkManager 每 6 小时兜底一次（防止某次链路断裂）
 *
 * 两类闹钟：
 *   1. 课前提醒（ALERT）：上课前 1 小时触发，发高优先级上课提醒。
 *   2. 上课中进度提醒（TICK）：上课后每 30 分钟触发一次，发"还有多久下课"的普通通知，
 *      下课即停止排后续（链自然断掉）。
 *
 * 权限降级：用户关掉"闹钟和提醒"（API 31+ 可关）时，
 * 退化成 setWindow 的近似闹钟，并在首页提示去设置里打开。
 */
public final class ReminderScheduler {

    private static final String TAG = "Reminder";
    private static final String PREF = "kb_reminder";
    private static final String KEY_SCHEDULED = "scheduled_keys";
    private static final String KEY_ALERTED = "alerted_keys";

    /** 上课中进度提醒的间隔：30 分钟 */
    public static final long TICK_INTERVAL_MS = 30 * 60_000L;

    /** 一次排多少天：14 天足够覆盖两周，又不至于排几千个闹钟 */
    private static final int HORIZON_DAYS = 14;

    private ReminderScheduler() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static AlarmManager am(Context ctx) {
        return ctx.getSystemService(AlarmManager.class);
    }

    // ------------------------------------------------------------ 排程

    /**
     * 重建全部闹钟。课表刷新后、开机后、权限变化后调用。
     * @return 实际排上的课程数
     */
    public static int rescheduleAll(Context ctx) {
        ctx = ctx.getApplicationContext();
        try {
            ensureChannels(ctx);
            AlarmManager mgr = am(ctx);
            if (mgr == null) return 0;

            Repo repo = Repo.get(ctx);
            List<Occurrence> upcoming = repo.upcomingOccurrences(HORIZON_DAYS);
            long now = System.currentTimeMillis();

            // 清掉上一轮排程里已经不在计划内的 PendingIntent
            Set<String> previous = keys(prefs(ctx).getStringSet(KEY_SCHEDULED, null));
            Set<String> current = new HashSet<>();

            int scheduled = 0;
            for (Occurrence o : upcoming) {
                long startMs = o.startEpochMs();
                long alertAt = startMs - Config.REMIND_AHEAD_MINUTES * 60_000L;
                current.add(o.key);

                // 上课中进度提醒：每节先排首个 TICK（上课后 30 分钟），
                // 后续由 ClassAlarmReceiver 在每次 TICK 里续排，下课即断链。
                // 放在"课前提醒已过/已提醒"判断之前，保证 App 正在上课时重启也补得上。
                long firstTick = startMs + TICK_INTERVAL_MS;
                if (firstTick > now && o.endEpochMs() > now) {
                    scheduleAt(ctx, mgr, firstTick, tickIntent(ctx, o), tickRequestCode(o, firstTick));
                }

                if (alertAt <= now) {
                    previous.remove(o.key);
                    continue;                       // 提醒时刻已过，不再排
                }
                if (wasAlerted(ctx, o.key)) {
                    previous.remove(o.key);
                    continue;                       // 已经提醒过，不重复
                }

                scheduleAt(ctx, mgr, alertAt, alertIntent(ctx, o), alertRequestCode(o));
                scheduled++;
            }

            // 撤销本轮没排上的旧闹钟
            for (String stale : previous) {
                if (current.contains(stale)) continue;
                Occurrence fake = new Occurrence();
                fake.key = stale;
                cancel(ctx, mgr, alertIntent(ctx, fake), alertRequestCode(fake));
            }

            SharedPreferences.Editor ed = prefs(ctx).edit();
            ed.putStringSet(KEY_SCHEDULED, current).apply();
            trimAlerted(ctx);

            Logx.i(Logx.CAT_ALARM, "排程完成：排上 " + scheduled + " 条课前提醒（未来 "
                    + HORIZON_DAYS + " 天），课程总数 " + upcoming.size()
                    + "，精确闹钟权限=" + (canExact(ctx) ? "有" : "无（退化为窗口闹钟，可能不准点）")
                    + "，通知权限=" + (notifEnabled(ctx) ? "有" : "无（通知会被系统丢弃）"));
            if (!upcoming.isEmpty()) {
                Occurrence first = upcoming.get(0);
                long alertAt = first.startEpochMs() - Config.REMIND_AHEAD_MINUTES * 60_000L;
                Logx.i(Logx.CAT_ALARM, "最早一节：" + first.courseName + " " + first.date
                        + " " + (first.startMinutes / 60) + ":"
                        + String.format("%02d", first.startMinutes % 60)
                        + "，将在 " + fmtTime(alertAt) + " 提醒（距今 "
                        + Math.max(0, (alertAt - now) / 60000L) + " 分钟）");
            }
            return scheduled;
        } catch (Exception e) {
            Logx.e(Logx.CAT_ALARM, "排程失败", e);
            return 0;
        }
    }

    private static boolean notifEnabled(Context ctx) {
        android.app.NotificationManager nm =
                ctx.getSystemService(android.app.NotificationManager.class);
        return nm != null && nm.areNotificationsEnabled();
    }

    private static String fmtTime(long ms) {
        return new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
                .format(new java.util.Date(ms));
    }

    /** 单节触发后，把下一节的闹钟续上（链式，保证不断档） */
    public static void rescheduleNext(Context ctx) {
        rescheduleAll(ctx);
    }

    private static void scheduleAt(Context ctx, AlarmManager mgr, long atMs,
                                   Intent intent, int requestCode) {
        PendingIntent pi = PendingIntent.getBroadcast(ctx, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            if (canExact(ctx)) {
                mgr.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi);
            } else {
                // 没拿到精确闹钟权限：给一个 10 分钟的窗口，尽量靠准
                mgr.setWindow(AlarmManager.RTC_WAKEUP, atMs, 10 * 60_000L, pi);
            }
        } catch (SecurityException e) {
            // 极少数 ROM 上 setExact 被拒；退到非精确
            mgr.set(AlarmManager.RTC_WAKEUP, atMs, pi);
        }
    }

    /**
     * 排下一个 30 分钟进度提醒（由 ClassAlarmReceiver 在 TICK 时调用）。
     * 直接按"当前触发时刻 + 30 分钟"算，避免用 SystemClock 累加导致的漂移；
     * 不跨过下课时刻 —— 到头了就不排（由调用方判 next >= end）。
     */
    public static void scheduleTick(Context ctx, Occurrence o, long fromMs) {
        ctx = ctx.getApplicationContext();
        long next = fromMs + TICK_INTERVAL_MS;
        if (next >= o.endEpochMs()) {
            // 已经是最后一节之间的尾巴，不再排；下课由时间窗口自然停止。
            return;
        }
        AlarmManager mgr = am(ctx);
        if (mgr == null) return;
        scheduleAt(ctx, mgr, next, tickIntent(ctx, o), tickRequestCode(o, next));
    }

    private static void cancel(Context ctx, AlarmManager mgr, Intent intent, int requestCode) {
        PendingIntent pi = PendingIntent.getBroadcast(ctx, requestCode, intent,
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (pi != null) {
            mgr.cancel(pi);
            pi.cancel();
        }
    }

    private static Intent alertIntent(Context ctx, Occurrence o) {
        Intent i = new Intent(ctx, ClassAlarmReceiver.class);
        i.setAction(ClassAlarmReceiver.ACTION_ALERT);
        i.setData(Uri.parse("kbalert://" + Uri.encode(safeKey(o))));   // 让每个 PendingIntent 各自独立
        i.putExtra(ClassAlarmReceiver.EXTRA_KEY, safeKey(o));
        i.putExtra(ClassAlarmReceiver.EXTRA_START, o.startEpochMs());
        return i;
    }

    private static Intent tickIntent(Context ctx, Occurrence o) {
        Intent i = new Intent(ctx, ClassAlarmReceiver.class);
        i.setAction(ClassAlarmReceiver.ACTION_TICK);
        // 用 key 当 data，让每节课各自的 tick 互不覆盖
        i.setData(Uri.parse("kbtick://" + Uri.encode(safeKey(o))));
        i.putExtra(ClassAlarmReceiver.EXTRA_KEY, safeKey(o));
        return i;
    }

    private static String safeKey(Occurrence o) {
        return o.key == null ? "" : o.key;
    }

    private static int alertRequestCode(Occurrence o) {
        return 1000 + Math.floorMod(safeKey(o).hashCode(), 200000);
    }

    private static int tickRequestCode(Occurrence o, long atMs) {
        // key hash 打底 + 时刻尾数，保证同一节课的不同 tick 各自独立
        return 300_000 + Math.floorMod(safeKey(o).hashCode() * 31L + (atMs / 60_000L), 200000);
    }

    // ------------------------------------------------------------ 已提醒记录

    public static void markAlerted(Context ctx, String key) {
        if (key == null) return;
        Set<String> s = keys(prefs(ctx).getStringSet(KEY_ALERTED, null));
        if (s.add(key)) prefs(ctx).edit().putStringSet(KEY_ALERTED, s).apply();
    }

    private static boolean wasAlerted(Context ctx, String key) {
        return keys(prefs(ctx).getStringSet(KEY_ALERTED, null)).contains(key);
    }

    /** 已提醒记录只留最近的，避免无限增长 */
    private static void trimAlerted(Context ctx) {
        Set<String> s = keys(prefs(ctx).getStringSet(KEY_ALERTED, null));
        if (s.size() <= 400) return;
        List<String> l = new ArrayList<>(s);
        l.sort(String::compareTo);
        Set<String> keep = new HashSet<>(l.subList(Math.max(0, l.size() - 300), l.size()));
        prefs(ctx).edit().putStringSet(KEY_ALERTED, keep).apply();
    }

    private static Set<String> keys(Set<String> in) {
        return in == null ? new HashSet<>() : new HashSet<>(in);
    }

    // ------------------------------------------------------------ 权限

    /** API 31+ 的"闹钟和提醒"权限；31 以下恒为 true */
    public static boolean canExact(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true;
        AlarmManager mgr = am(ctx.getApplicationContext());
        return mgr != null && mgr.canScheduleExactAlarms();
    }

    /** 打开系统"闹钟和提醒"设置页 */
    public static void openExactAlarmSettings(Context ctx) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                Intent i = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
                i.setData(Uri.parse("package:" + ctx.getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                return;
            } catch (Exception ignored) { }
        }
        openAppSettings(ctx);
    }

    public static void openAppSettings(Context ctx) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + ctx.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception e) {
            Log.w(TAG, "打不开应用设置页", e);
        }
    }

    /** 引导用户把 App 加入电池优化白名单（国产 ROM 省电策略常杀后台） */
    public static void openBatterySettings(Context ctx) {
        try {
            Intent i = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception e) {
            openAppSettings(ctx);
        }
    }

    public static boolean isIgnoringBatteryOptimizations(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        try {
            android.os.PowerManager pm = ctx.getSystemService(android.os.PowerManager.class);
            return pm == null || pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
        } catch (Exception e) {
            return true;
        }
    }

    /**
     * 退出登录时用：取消全部闹钟与通知，并把开关归位。
     * 不依赖"先关再开"这种绕法 —— 直接按登记的 key 集合逐个 cancel。
     */
    public static void shutdownAll(Context ctx) {
        ctx = ctx.getApplicationContext();
        Logx.i(Logx.CAT_ALARM, "退出登录：取消全部提醒排程");
        try {
            AlarmManager mgr = am(ctx);
            SharedPreferences p = prefs(ctx);
            Set<String> prev = keys(p.getStringSet(KEY_SCHEDULED, null));
            if (mgr != null) {
                for (String k : prev) {
                    Occurrence o = new Occurrence();
                    o.key = k;
                    cancel(ctx, mgr, alertIntent(ctx, o), alertRequestCode(o));
                }
            }
            p.edit().putStringSet(KEY_SCHEDULED, new HashSet<>())
                    .putStringSet(KEY_ALERTED, new HashSet<>())
                    .putBoolean("alerts_enabled", false)
                    .apply();
        } catch (Exception e) {
            Logx.e(Logx.CAT_ALARM, "取消排程时出错", e);
        }
        Notify.cancelAllAlerts(ctx);
    }

    /** 总开关：关掉时清掉所有闹钟与通知 */
    public static boolean alertsEnabled(Context ctx) {
        return prefs(ctx).getBoolean("alerts_enabled", true);
    }

    public static void setAlertsEnabled(Context ctx, boolean on) {
        Logx.i(Logx.CAT_ALARM, "用户" + (on ? "开启" : "关闭") + "课前提醒总开关");
        prefs(ctx).edit().putBoolean("alerts_enabled", on).apply();
        if (on) {
            rescheduleAll(ctx);
        } else {
            Notify.cancelAllAlerts(ctx);
            try {
                AlarmManager mgr = am(ctx);
                Set<String> prev = keys(prefs(ctx).getStringSet(KEY_SCHEDULED, null));
                for (String k : prev) {
                    Occurrence o = new Occurrence();
                    o.key = k;
                    cancel(ctx, mgr, alertIntent(ctx, o), alertRequestCode(o));
                }
                prefs(ctx).edit().putStringSet(KEY_SCHEDULED, new HashSet<>()).apply();
            } catch (Exception e) {
                Log.w(TAG, "关闭提醒时清闹钟失败", e);
            }
        }
    }

    public static void ensureChannels(Context ctx) {
        Notify.ensureChannels(ctx);
    }
}
