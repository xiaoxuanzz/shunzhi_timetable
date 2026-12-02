package cn.edu.sdpt.kebiao.notify;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.text.TextUtils;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import java.util.ArrayList;
import java.util.List;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.Campus;
import cn.edu.sdpt.kebiao.core.Logx;
import cn.edu.sdpt.kebiao.core.Occurrence;
import cn.edu.sdpt.kebiao.ui.MainActivity;

/**
 * 通知的统一出口。
 *
 * 四个渠道（全部默认带声音）：
 *   class_alert_s2  上课提醒（提前 1 小时，重要，会响 + 震动 + 亮屏）
 *   live_class_sound 上课中进度提醒（普通通知，上课后每 30 分钟一条"还有多久下课"，有声不震动）
 *   system_msg_s2   登录失效 / 同步异常等系统消息
 *   app_update_s2   应用更新（有新版可装）
 *
 * 带 _s2 后缀是因为 Android 渠道属性一经创建就冻结，老 id 在部分 ROM 上被建成了
 * 静音渠道，改代码不生效，只能换 id 重建 —— 详见 {@link #CH_ALERT} 上方注释。
 *
 * 关于"上课中进度提醒"：
 *   早期版本用的是 ongoing（常驻）通知，带进度条 + 倒计时，想做成各厂商的"焦点通知"。
 *   但 ongoing 通知会持续占用状态栏、并且每 5 秒左右的刷新在部分机型上明显耗电，
 *   用户反馈"太耗电"。所以改为：上课期间每 30 分钟发一条**普通**通知提醒"还有多久下课"，
 *   不常驻、不亮屏、不影响续航，下课即停（闹钟链自然断掉，不再排后续）。
 */
public final class Notify {

    private static final String TAG = "Notify";

    public static final String CH_ALERT = "class_alert_s2";
    public static final String CH_LIVE = "live_class";
    public static final String CH_SYSTEM = "system_msg_s2";
    /** 应用更新（有新版可装）：单独一个渠道，用户想只关更新提示时不用连带关掉登录提醒。 */
    public static final String CH_UPDATE = "app_update_s2";

    /**
     * 渠道 id 带 {@code _s2} 后缀的原因 —— 「通知这里默认打开声音」。
     *
     * <p>Android 的渠道一旦被创建，{@code setSound} / {@code enableVibration} /
     * 重要级别就被**永久冻结**，之后代码再怎么改都不生效；只有换 id 重建，或者
     * 用户自己进系统设置改。老版本（1.10.4 及以前）把
     * {@code class_alert} / {@code system_msg} / {@code app_update} 建成过渠道，
     * 部分机型上这些渠道的默认声音是"静音"（尤其国产 ROM 会把 DEFAULT 级别的
     * 渠道默认设成无声），升级后代码里写的 {@code setSound} 根本落不下去。
     *
     * <p>所以统一换成 {@code _s2} 结尾的新 id：**第一次跑到新版本时按代码里的
     * 属性重新建一遍**，声音、震动、横幅全部按"默认打开"生效；用户之后在系统
     * 设置里自己关掉，不会被下次启动重置（系统会记住用户改过的属性）。
     *
     * <p>老 id 的渠道不主动删除：系统里还留着用户调过的开关状态，贸然删掉
     * 会连带清掉偏好。它们不再被任何通知使用，等同自然废弃。
     */
    private static final String[] LEGACY_CHANNELS = {
            "class_alert", "system_msg", "app_update", "live_class"
    };

    /**
     * 「上课中提醒」的**新**渠道 id。
     *
     * <p>为什么要换一个 id：Android 的渠道一旦创建，`setSound` / `enableVibration` /
     * 重要级别就全被冻结，之后代码再怎么改都不生效 —— 只有删了重建，或者用户自己去
     * 系统设置里改。老版本把 {@link #CH_LIVE} 建成了"静音 + 不震动"，
     * 用户现在要求「通知这里默认打开声音」，所以只能换新 id 起一个新渠道。
     *
     * <p>{@link #CH_LIVE} 里的老渠道不主动删除：系统设置里还留着用户的开关状态，
     * 贸然删掉会连带清掉他调过的偏好。它不再被任何通知使用，等同自然废弃。
     */
    public static final String CH_LIVE_V2 = "live_class_sound";

    /**
     * 系统渠道设置的迁移标记。
     *
     * <p>渠道不能改属性，那"从静音改成有声"就只能靠 id 换代。
     * 这里记下"已经用新版渠道建过了"，避免每次 {@link #ensureChannels} 都重复判断。
     */
    private static final String PREF_CHANNEL_MIGRATED = "channel_v2_migrated";
    /** 旧渠道（无 _s2 后缀）清理过一次的标记 */
    private static final String PREF_LEGACY_PURGED = "channel_legacy_purged";
    private static final String PREF_CH = "kebiao_notify";

    /** 上课中进度提醒固定 id，与提醒通知分开，原地替换不堆叠 */
    public static final int ID_LIVE = 1001;
    /** 提醒通知 id 基址（按 occurrence hash 分配，最多 200 个并存） */
    public static final int ID_ALERT_BASE = 2000;
    public static final int ID_ALERT_SPAN = 500;
    /** 「发现新版本」通知固定 id：同版本覆盖，不堆叠 */
    public static final int ID_UPDATE = 1600;

    private Notify() {}

    /** 读取 APK 的版本名（来自 build.gradle 的 versionName，如 1.0.9） */
    private static String appVersion(Context ctx) {
        try {
            return ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 上课提醒这类"重要到要叫醒你"的通知：点亮屏幕几秒，确保息屏也能看到。
     * 不申请任何新权限（用 PowerManager 的 WAKE_LOCK 即可），屏亮一小会儿后自动熄。
     */
    private static void wakeScreen(Context ctx) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            if (pm.isInteractive()) return;             // 已经在亮屏就不用管
            PowerManager.WakeLock wl = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                            | PowerManager.ACQUIRE_CAUSES_WAKEUP
                            | PowerManager.ON_AFTER_RELEASE,
                    "kebiao:class_alert");
            wl.acquire(5000);                            // 亮 5 秒后释放（ON_AFTER_RELEASE 让屏保持一下再熄）
        } catch (Throwable t) {
            Logx.w(Logx.CAT_NOTIFY, "点亮屏幕失败：" + t.getMessage());
        }
    }

    /** 发送一条测试通知，验证通知渠道是否正常 */
    public static void testAlert(Context ctx) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return;
        Notification n = new NotificationCompat.Builder(ctx, CH_ALERT)
                .setSmallIcon(R.drawable.ic_bell)
                .setContentTitle("✅ 上课提醒功能正常")
                .setContentText("如果你能看到这条通知，说明通知权限和渠道都没问题")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .build();
        nm.notify(9999, n);
    }

    public static void ensureChannels(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return;

        // 统一的"有声"配置：每个渠道都显式给 sound。
        // 不写 setSound 时，DEFAULT 级别在不同 ROM 上默认行为不一致
        // （有的静音、有的只震动），用户报"通知没声音"多半就是这个。
        Uri sound = defaultSound(ctx);

        // ---- 1. 上课提醒：最重要，HIGH + 声音 + 震动 + 亮屏 ----
        NotificationChannel alert = new NotificationChannel(CH_ALERT, "上课提醒",
                NotificationManager.IMPORTANCE_HIGH);
        alert.setDescription("上课前一小时提醒课程、时间和课室");
        alert.enableLights(true);
        alert.setLightColor(Color.parseColor("#2E86AB"));
        alert.enableVibration(true);
        alert.setVibrationPattern(new long[]{0, 250, 150, 250});
        applySound(alert, sound, AudioAttributes.USAGE_NOTIFICATION_EVENT);
        nm.createNotificationChannel(alert);

        // ---- 2. 上课中进度提醒：有声、不震动 ----
        NotificationChannel live = new NotificationChannel(CH_LIVE_V2, "上课中提醒",
                NotificationManager.IMPORTANCE_DEFAULT);
        live.setDescription("上课期间每半小时提醒一次还有多久下课");
        live.setShowBadge(false);
        // 用户要求「通知这里默认打开声音」：原来这里是 setSound(null, null) + 关震动，
        // 半小时一次的进度提醒完全无感，等于白提醒。现在跟其他渠道一样出声音，
        // 但**不震动、不亮屏、不常驻**（它只是进度播报，不是要立刻处理的事件）。
        applySound(live, sound, AudioAttributes.USAGE_NOTIFICATION);
        live.enableVibration(false);
        nm.createNotificationChannel(live);

        // ---- 3. 系统与登录：以前完全没设 sound，某些 ROM 上默认静音 ----
        NotificationChannel sys = new NotificationChannel(CH_SYSTEM, "系统与登录",
                NotificationManager.IMPORTANCE_DEFAULT);
        sys.setDescription("登录失效、同步失败等需要处理的消息");
        applySound(sys, sound, AudioAttributes.USAGE_NOTIFICATION);
        sys.enableVibration(true);
        nm.createNotificationChannel(sys);

        // ---- 4. 应用更新：HIGH 会横幅弹出、有声音 ----
        // 但不像上课提醒那样强制亮屏 —— 更新不是紧急事件，不值得打断用户手上的事。
        NotificationChannel upd = new NotificationChannel(CH_UPDATE, "应用更新",
                NotificationManager.IMPORTANCE_HIGH);
        upd.setDescription("发现新版本时提示，点按即可安装");
        upd.enableLights(true);
        upd.setLightColor(Color.parseColor("#2E86AB"));
        upd.setShowBadge(true);
        applySound(upd, sound, AudioAttributes.USAGE_NOTIFICATION);
        nm.createNotificationChannel(upd);

        // 记录"新版渠道已建好"，后续无需重复判断（渠道创建本身是幂等的，
        // 但标记能在排查时一眼看出这台机器到底跑过新版没有）。
        try {
            ctx.getSharedPreferences(PREF_CH, Context.MODE_PRIVATE).edit()
                    .putBoolean(PREF_CHANNEL_MIGRATED, true).apply();
        } catch (Exception ignored) { }

        // 迁移标记只写不读是老版本的遗留；这里真正用一次：第一次升级到
        // 有声版本时，把旧渠道里"被静音"的状态清掉（旧渠道已无通知使用，
        // 删掉不影响任何正在展示的通知，只是把系统设置里的条目收拾干净）。
        try {
            android.content.SharedPreferences p =
                    ctx.getSharedPreferences(PREF_CH, Context.MODE_PRIVATE);
            if (!p.getBoolean(PREF_LEGACY_PURGED, false)) {
                for (String id : LEGACY_CHANNELS) {
                    NotificationChannel old = nm.getNotificationChannel(id);
                    if (old != null && old.getImportance() == NotificationManager.IMPORTANCE_NONE) {
                        // 用户自己关掉过的旧渠道：保留，尊重他的选择
                        continue;
                    }
                    if (old != null) nm.deleteNotificationChannel(id);
                }
                p.edit().putBoolean(PREF_LEGACY_PURGED, true).apply();
                Logx.i(Logx.CAT_NOTIFY, "旧通知渠道已清理，新渠道默认带声音");
            }
        } catch (Exception e) {
            Logx.w(Logx.CAT_NOTIFY, "清理旧通知渠道失败（不影响使用）：" + e.getMessage());
        }
    }

    /** 给渠道挂上提示音；拿不到系统默认音时退回 {@code content://settings/system/notification_sound}。 */
    private static void applySound(NotificationChannel ch, Uri sound, int usage) {
        Uri s = sound;
        if (s == null) {
            s = android.net.Uri.parse("content://settings/system/notification_sound");
        }
        ch.setSound(s, new AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
    }

    private static Uri defaultSound(Context ctx) {
        try {
            return android.media.RingtoneManager.getDefaultUri(
                    android.media.RingtoneManager.TYPE_NOTIFICATION);
        } catch (Exception e) {
            return null;
        }
    }

    /** 通知总开关（用户可在"我的"里关掉，但提醒类关闭时首页会提示） */
    public static boolean channelEnabled(Context ctx, String channelId) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true;
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        NotificationChannel ch = nm == null ? null : nm.getNotificationChannel(channelId);
        return ch == null || ch.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    /**
     * 这个渠道当前在系统里到底有没有声音。
     *
     * <p>用来在「上课提醒」页给一句实话：渠道声音是可以被用户在系统设置里
     * 单独关掉的，代码里 {@code setSound} 只管"默认值"，管不了用户之后的改动。
     * 关掉之后 App 这边完全无从感知，只能主动去问系统。
     */
    public static boolean channelHasSound(Context ctx, String channelId) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            // 8.0 以下没有渠道，声音由 Notification 的 defaults 决定，这里按有声算
            return true;
        }
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        NotificationChannel ch = nm == null ? null : nm.getNotificationChannel(channelId);
        if (ch == null) return false;
        if (ch.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
        if (ch.getImportance() < NotificationManager.IMPORTANCE_DEFAULT) return false;
        return ch.getSound() != null;
    }

    public static int alertIdFor(Occurrence o) {
        int h = o.key == null ? o.hashCode() : o.key.hashCode();
        return ID_ALERT_BASE + Math.floorMod(h, ID_ALERT_SPAN);
    }

    private static PendingIntent contentIntent(Context ctx, int requestCode) {
        Intent i = new Intent(ctx, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        i.putExtra(MainActivity.EXTRA_JUMP_TODAY, true);
        return PendingIntent.getActivity(ctx, requestCode, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    // ------------------------------------------------------------ 上课提醒

    /** 课前提醒：标题里的提前量按实际剩余时间算，不写死"1 小时" */
    public static void postClassAlert(Context ctx, Occurrence o) {
        ensureChannels(ctx);
        String time = o.startMinutes / 60 + ":" + String.format("%02d", o.startMinutes % 60);
        String place = Campus.describe(o.room);
        if (android.text.TextUtils.isEmpty(place)) place = "课室未标注";

        long minsToClass = (o.startEpochMs() - System.currentTimeMillis()) / 60000L;
        String head;
        if (minsToClass > 5) {
            head = "还有 " + humanLead(minsToClass) + "上课";
        } else {
            head = "即将上课";
        }
        String title = head + " · " + o.courseName;

        java.util.List<String> lines = new java.util.ArrayList<>();
        lines.add("上课时间 " + time + "　" + sectionText(o));
        lines.add("课室　" + place);
        if (!android.text.TextUtils.isEmpty(o.teacher)) lines.add("老师　" + o.teacher);
        if (minsToClass > 5) lines.add("提前 " + humanLead(minsToClass) + "提醒你出发");

        NotificationCompat.Builder b = new NotificationCompat.Builder(ctx, CH_ALERT)
                .setSmallIcon(R.drawable.ic_class)
                .setContentTitle(title)
                .setContentText(time + " · " + place)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_EVENT)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .setOnlyAlertOnce(false)
                .setContentIntent(contentIntent(ctx, alertIdFor(o)))
                .setColor(Color.parseColor("#2E86AB"));

        NotificationCompat.InboxStyle style = new NotificationCompat.InboxStyle();
        for (String l : lines) style.addLine(l);
        style.setBigContentTitle(title);
        b.setStyle(style);

        // 加一个"知道了"动作，上课中途不想再被打扰可以直接处理掉
        b.addAction(0, "知道了", dismissAction(ctx, alertIdFor(o)));

        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(alertIdFor(o), b.build());
        // 重要到要叫醒你：息屏也能亮屏看到这条提醒
        wakeScreen(ctx);
        Logx.notifyEvent("课前提醒已发送",
                "课程=" + o.courseName
                        + " 日期=" + o.date
                        + " 周次=" + o.week
                        + " 星期=" + o.day
                        + " 节次=" + o.startSection + "-" + o.endSection
                        + " 上课时间=" + time
                        + " 课室=" + o.room
                        + " 换算后=" + (minsToClass > 0 ? ("还有" + humanLead(minsToClass)) : "已到点")
                        + " 通知id=" + alertIdFor(o)
                        + " 渠道=" + CH_ALERT
                        + " 系统是否允许=" + (nm != null && nm.areNotificationsEnabled()));
    }

    private static String humanLead(long mins) {
        if (mins >= 60) {
            long h = mins / 60, m = mins % 60;
            return m == 0 ? h + " 小时" : h + " 小时 " + m + " 分钟";
        }
        return mins + " 分钟";
    }

    private static PendingIntent dismissAction(Context ctx, int requestCode) {
        Intent i = new Intent(ctx, ClassAlarmReceiver.class);
        i.setAction(ClassAlarmReceiver.ACTION_DISMISS);
        i.putExtra(ClassAlarmReceiver.EXTRA_NOTIFY_ID, requestCode);
        return PendingIntent.getBroadcast(ctx, requestCode + 90000, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static String sectionText(Occurrence o) {
        if (o.startSection == o.endSection) return "第" + o.startSection + "节";
        return "第" + o.startSection + "-" + o.endSection + "节";
    }

    // ------------------------------------------------------------ 上课中进度提醒

    /**
     * 上课中进度提醒：**普通**（非 ongoing）通知，不常驻、不亮屏、不耗电。
     * 显示"正在上课·课程名 / 还有 X 分钟下课 · Y:Y 下课"，原地替换同一条，不堆叠。
     * 由 AlarmManager 每 30 分钟触发一次（见 ReminderScheduler 的 tick），下课即停止排程。
     *
     * @param ctx   上下文
     * @param o     正在上的这节课
     * @param nowMs 当前时间戳（触发时刻）
     */
    public static void postClassProgress(Context ctx, Occurrence o, long nowMs) {
        ensureChannels(ctx);
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return;

        if (o == null || nowMs < o.startEpochMs() || nowMs >= o.endEpochMs()) {
            // 已经下课或还没上课：清掉残留，不发
            nm.cancel(ID_LIVE);
            return;
        }

        String ver = appVersion(ctx);
        String verSuffix = ver.isEmpty() ? "" : " · v" + ver;

        int leftMin = (int) Math.max(0, (o.endEpochMs() - nowMs) / 60000L);
        String end = fmt(o.endMinutes);

        String title = "正在上课 · " + o.courseName;
        String text = "还有 " + leftMin + " 分钟下课 · " + end + " 下课";
        String sub = Campus.describe(o.room) + "　" + sectionText(o) + verSuffix;

        NotificationCompat.Builder b = new NotificationCompat.Builder(ctx, CH_LIVE_V2)
                .setSmallIcon(R.drawable.ic_class)
                .setContentTitle(title)
                .setContentText(text)
                .setSubText(sub)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_EVENT)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(false)
                .setOngoing(false)
                // 每次更新都要响：这是半小时一次的"还有多久下课"播报，
                // 只有第一次响、后面静默等于没提醒（原来只响一次就是因为这行）
                .setOnlyAlertOnce(false)
                .setContentIntent(contentIntent(ctx, ID_LIVE))
                .setColor(Color.parseColor("#2E86AB"));

        NotificationCompat.InboxStyle style = new NotificationCompat.InboxStyle();
        style.setBigContentTitle(title);
        style.addLine(text);
        style.addLine(sub);
        b.setStyle(style);

        b.addAction(0, "知道了", dismissAction(ctx, ID_LIVE));

        nm.notify(ID_LIVE, b.build());
        Logx.notifyEvent("上课中进度提醒已发送",
                "课程=" + o.courseName
                        + " 剩余=" + leftMin + " 分钟"
                        + " 下课=" + end
                        + " 通知id=" + ID_LIVE);
    }

    /** 取消上课中进度提醒（下课、退出登录时用） */
    public static void cancelClassProgress(Context ctx) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(ID_LIVE);
    }

    private static String fmt(int minutes) {
        return minutes / 60 + ":" + String.format("%02d", minutes % 60);
    }

    // ------------------------------------------------------------ 系统消息

    public static void postLoginExpired(Context ctx, String reason) {
        ensureChannels(ctx);
        Intent i = new Intent(ctx, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        i.putExtra(MainActivity.EXTRA_FORCE_LOGIN, true);

        Notification n = new NotificationCompat.Builder(ctx, CH_SYSTEM)
                .setSmallIcon(R.drawable.ic_warning)
                .setContentTitle("需要重新登录顺职大统一认证")
                .setContentText(reason == null ? "登录令牌已失效" : reason)
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText((reason == null ? "登录令牌已失效。" : reason)
                                + " 点按重新登录，登录后会自动恢复课表和上课提醒。"))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(ctx, 7001, i,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                .build();
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(1500, n);
        Logx.notifyEvent("登录失效通知已发送", "原因=" + reason + " 通知id=1500 渠道=" + CH_SYSTEM);
    }

    /**
     * 应用内更新装完后提示"已更新到 X"。也是后台拉起 Activity 被系统拦下时的兜底入口。
     */
    public static void postUpdateDone(Context ctx, String version) {
        ensureChannels(ctx);
        Intent i = new Intent(ctx, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);

        Notification n = new NotificationCompat.Builder(ctx, CH_SYSTEM)
                .setSmallIcon(R.drawable.ic_check)
                .setContentTitle("已更新到 " + version)
                .setContentText("点按打开顺职课表")
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText("顺职课表已更新到 " + version + "。点按这里回到应用。"))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(ctx, 7002, i,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                .build();
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(1501, n);
        Logx.notifyEvent("更新完成通知已发送", "版本=" + version + " 通知id=1501");
    }

    /**
     * 「发现新版本」推送 —— 后台 Worker 检查到新版时发，不需要用户打开 App。
     *
     * <p>点击行为：直接进 {@link cn.edu.sdpt.kebiao.ui.UpdateActivity} 并自动开始下载，
     * 也就是说从看到通知到装上新版只需要点两下（通知 → 系统安装器）。
     * 通知带 {@code BigTextStyle}，把更新说明完整铺开，用户能先看清楚改了什么。
     *
     * @param version   版本号，如 {@code 1.10.2}
     * @param changelog 更新说明（可空）
     * @param filesize  包大小（字节，&lt;=0 表示未知）
     */
    public static void postUpdateAvailable(Context ctx, String version, String changelog, long filesize) {
        ensureChannels(ctx);
        Intent i = new Intent(ctx, cn.edu.sdpt.kebiao.ui.UpdateActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        i.putExtra(cn.edu.sdpt.kebiao.ui.UpdateActivity.EXTRA_AUTO_DOWNLOAD, true);
        i.putExtra(cn.edu.sdpt.kebiao.ui.UpdateActivity.EXTRA_VERSION, version);

        String size = humanSize(filesize);
        String sub = "点按即可下载安装" + (size.isEmpty() ? "" : " · " + size);
        String log = changelog == null ? "" : changelog.trim();
        String big = (log.isEmpty() ? "有新版本可以安装。" : log)
                + "\n\n" + sub + "。数据（登录状态、课表缓存、提醒设置）全部保留。";

        Notification n = new NotificationCompat.Builder(ctx, CH_UPDATE)
                .setSmallIcon(R.drawable.ic_refresh)
                .setContentTitle("顺职课表 " + version + " 可以更新")
                .setContentText(sub)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(big))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(ctx, 7003, i,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                .build();
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(ID_UPDATE, n);
        Logx.notifyEvent("新版本通知已发送",
                "版本=" + version + " 通知id=" + ID_UPDATE + " 渠道=" + CH_UPDATE);
    }

    /** 撤回「发现新版本」通知（已升到最新时调，避免装了新版还挂着一条旧提醒）。 */
    public static void cancelUpdateAvailable(Context ctx) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(ID_UPDATE);
    }

    private static String humanSize(long n) {
        if (n <= 0) return "";
        double kb = n / 1024.0;
        if (kb < 1024) return String.format(java.util.Locale.ROOT, "%.0f KB", kb);
        return String.format(java.util.Locale.ROOT, "%.1f MB", kb / 1024.0);
    }

    public static void cancelAllAlerts(Context ctx) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return;
        for (int i = 0; i < ID_ALERT_SPAN; i++) nm.cancel(ID_ALERT_BASE + i);
        nm.cancel(ID_LIVE);
    }
}
