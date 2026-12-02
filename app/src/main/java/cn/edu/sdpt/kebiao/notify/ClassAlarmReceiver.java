package cn.edu.sdpt.kebiao.notify;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.List;

import cn.edu.sdpt.kebiao.core.Occurrence;
import cn.edu.sdpt.kebiao.core.Repo;

/**
 * 提醒闹钟的落点。
 *
 * 由 AlarmManager 在"上课前 1 小时"精确唤醒 —— 这条路径**不经过 App 进程**，
 * 用户从没打开过软件也会收到；进程被划掉（从最近任务滑走）同样有效，
 * 因为闹钟登记在系统的 AlarmManagerService 里，不依赖进程存活。
 *
 * 唤醒后：
 *   1. 从加密磁盘缓存读当天课表（不联网，学校服务器挂了也能提醒）
 *   2. 校验这节课确实还没上（防系统延迟唤醒导致"迟到的提醒"）
 *   3. 发通知，并记下"这一节已提醒"，避免重复
 *   4. 重排后续闹钟（链式，保证不断档）
 *
 * ACTION_TICK 是"上课中进度提醒"闹钟：上课后每 30 分钟触发一次，
 * 发一条"还有多久下课"的普通通知，并续上下一个 30 分钟；下课即不再续（链断）。
 */
public class ClassAlarmReceiver extends BroadcastReceiver {

    private static final String TAG = "ClassAlarm";

    public static final String ACTION_ALERT = "cn.edu.sdpt.kebiao.ALERT";
    public static final String ACTION_TICK = "cn.edu.sdpt.kebiao.TICK";
    public static final String ACTION_DISMISS = "cn.edu.sdpt.kebiao.DISMISS";
    public static final String EXTRA_KEY = "key";
    public static final String EXTRA_START = "start";
    public static final String EXTRA_NOTIFY_ID = "notify_id";

    /** 已经过了上课时间还差不到一刻钟，就不再打扰 */
    private static final long LATE_GRACE_MS = 15 * 60 * 1000L;

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (action == null) return;
        final Context app = ctx.getApplicationContext();

        if (ACTION_DISMISS.equals(action)) {
            int id = intent.getIntExtra(EXTRA_NOTIFY_ID, -1);
            if (id > 0) {
                android.app.NotificationManager nm =
                        app.getSystemService(android.app.NotificationManager.class);
                if (nm != null) nm.cancel(id);
                cn.edu.sdpt.kebiao.core.Logx.notifyEvent("用户点掉提醒", "通知id=" + id);
            }
            return;
        }

        if (ACTION_TICK.equals(action)) {
            handleTick(app, intent);
            return;
        }

        if (!ACTION_ALERT.equals(action)) return;
        if (!ReminderScheduler.alertsEnabled(app)) {
            cn.edu.sdpt.kebiao.core.Logx.i(cn.edu.sdpt.kebiao.core.Logx.CAT_ALARM,
                    "闹钟触发但提醒总开关已关闭，跳过");
            return;
        }

        final String key = intent.getStringExtra(EXTRA_KEY);
        final long expectedStart = intent.getLongExtra(EXTRA_START, 0L);
        cn.edu.sdpt.kebiao.core.Logx.i(cn.edu.sdpt.kebiao.core.Logx.CAT_ALARM,
                "系统闹钟唤醒：检查提醒 " + (key == null || key.isEmpty() ? "(无 key)" : key));

        try {
            Repo repo = Repo.get(app);
            long now = System.currentTimeMillis();
            List<Occurrence> today = repo.upcomingOccurrences(1);
            cn.edu.sdpt.kebiao.core.Logx.i(cn.edu.sdpt.kebiao.core.Logx.CAT_ALARM,
                    "读取到今日课程 " + today.size() + " 节"
                            + (repo.lastLoadError() == null ? "" : "（联网失败，用缓存兜底）"));

            if (key == null || key.isEmpty()) {
                // 没有 key 的 ALERT 不处理（旧版常驻通知遗留下来的闹钟已不再排）
                return;
            }

            Occurrence target = null;
            for (Occurrence o : today) {
                if (key.equals(o.key)) { target = o; break; }
            }
            if (target == null) {
                // 缓存里找不到：多半是课表已更新或跨天了，按时刻兜底匹配一次
                for (Occurrence o : today) {
                    if (Math.abs(o.startEpochMs() - (expectedStart + 3600_000L)) < 5 * 60_000L) {
                        target = o;
                        break;
                    }
                }
                if (target != null) {
                    cn.edu.sdpt.kebiao.core.Logx.i(cn.edu.sdpt.kebiao.core.Logx.CAT_ALARM,
                            "按 key 没匹配到，用上课时刻兜底命中：" + target.courseName);
                }
            }
            if (target == null) {
                cn.edu.sdpt.kebiao.core.Logx.w(cn.edu.sdpt.kebiao.core.Logx.CAT_ALARM,
                        "闹钟对应的课程在缓存里找不到（key=" + key
                                + "），跳过并重排。可能课表已更新或已跨天。");
                ReminderScheduler.rescheduleAll(app);
                return;
            }

            if (now > target.startEpochMs() + LATE_GRACE_MS) {
                cn.edu.sdpt.kebiao.core.Logx.i(cn.edu.sdpt.kebiao.core.Logx.CAT_ALARM,
                        "已过上课时间 " + ((now - target.startEpochMs()) / 60000L)
                                + " 分钟，不发迟到的提醒：" + target.courseName);
            } else {
                Notify.postClassAlert(app, target);
                ReminderScheduler.markAlerted(app, target.key);
            }

            ReminderScheduler.rescheduleAll(app);
        } catch (Exception e) {
            cn.edu.sdpt.kebiao.core.Logx.e(cn.edu.sdpt.kebiao.core.Logx.CAT_ALARM,
                    "处理上课提醒失败", e);
        }
    }

    /**
     * 处理"上课中进度提醒"闹钟：发一条"还有多久下课"的普通通知，
     * 并续上下一个 30 分钟（若尚未下课）。下课则不再续、清掉残留通知。
     */
    private void handleTick(Context app, Intent intent) {
        if (!ReminderScheduler.alertsEnabled(app)) {
            cn.edu.sdpt.kebiao.core.Logx.i(cn.edu.sdpt.kebiao.core.Logx.CAT_ALARM,
                    "进度提醒闹钟触发但提醒总开关已关闭，跳过");
            return;
        }
        final String key = intent.getStringExtra(EXTRA_KEY);
        long now = System.currentTimeMillis();
        try {
            Repo repo = Repo.get(app);
            List<Occurrence> today = repo.upcomingOccurrences(1);
            Occurrence target = null;
            for (Occurrence o : today) {
                if (key != null && key.equals(o.key)) { target = o; break; }
            }
            if (target == null) {
                // 课表变了 / 跨天：直接清掉这条进度提醒，下次排程会重新校准
                Notify.cancelClassProgress(app);
                cn.edu.sdpt.kebiao.core.Logx.i(cn.edu.sdpt.kebiao.core.Logx.CAT_ALARM,
                        "进度提醒对应的课在缓存里找不到，清除残留");
                return;
            }
            if (now >= target.endEpochMs()) {
                // 已经下课：清掉，不再续
                Notify.cancelClassProgress(app);
                cn.edu.sdpt.kebiao.core.Logx.i(cn.edu.sdpt.kebiao.core.Logx.CAT_ALARM,
                        "进度提醒：已下课，停止：" + target.courseName);
                return;
            }
            if (now < target.startEpochMs()) {
                // 还没上课（系统提前唤醒）：先清掉，等真正上课那轮的 30 分钟 tick
                Notify.cancelClassProgress(app);
                return;
            }
            // 正在上课：发提醒 + 续下一个 30 分钟
            Notify.postClassProgress(app, target, now);
            ReminderScheduler.scheduleTick(app, target, now);
            cn.edu.sdpt.kebiao.core.Logx.i(cn.edu.sdpt.kebiao.core.Logx.CAT_ALARM,
                    "进度提醒已发并续排下一个 30 分钟：" + target.courseName);
        } catch (Exception e) {
            cn.edu.sdpt.kebiao.core.Logx.e(cn.edu.sdpt.kebiao.core.Logx.CAT_ALARM,
                    "处理进度提醒失败", e);
        }
    }
}
