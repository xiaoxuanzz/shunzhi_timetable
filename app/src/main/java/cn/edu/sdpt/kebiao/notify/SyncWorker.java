package cn.edu.sdpt.kebiao.notify;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import cn.edu.sdpt.kebiao.core.AutoLogin;
import cn.edu.sdpt.kebiao.core.Repo;
import cn.edu.sdpt.kebiao.core.Schedule;

/**
 * 后台兜底任务（WorkManager）：
 *   1. 联网刷新课表缓存（学校临时调课、换周次，用户不开 App 也能同步到）
 *   2. 重排提醒闹钟
 *   3. 每 6 小时凭保存的密码把整套凭据换新一次（AutoLogin：用户不开 App 时也保持新鲜）
 *
 * 这是"闹钟链断裂"时的保险丝：每 6 小时跑一次，
 * 用 PeriodicWork 的柔性窗口，不要求准点。
 */
public class SyncWorker extends Worker {

    private static final String TAG = "SyncWorker";
    public static final String WORK_NAME = "kb_sync";

    public SyncWorker(@NonNull Context ctx, @NonNull WorkerParameters params) {
        super(ctx, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context app = getApplicationContext();
        try {
            Repo repo = Repo.get(app);
            // 与"回到前台自动登录"同一条路：有保存的密码就真登一次换新（失败会自己暂停，不会刷锁号）
            if (!AutoLogin.ensure(app, "后台定时同步")) {
                // 没有登录、或长期会话也被学校作废了：不打扰用户
                Log.i(TAG, "无有效会话且无法静默续期，跳过同步");
                return Result.success();
            }
            Schedule sc = repo.refresh(false);
            Log.i(TAG, "后台同步完成：第 " + sc.week + " 周，" + sc.count() + " 条课程记录");

            if (ReminderScheduler.alertsEnabled(app)) {
                int n = ReminderScheduler.rescheduleAll(app);
                Log.i(TAG, "重排 " + n + " 条提醒");
            }
            return Result.success();
        } catch (Exception e) {
            Log.w(TAG, "后台同步失败", e);
            // 网络类失败让 WorkManager 按退避策略重试
            return Result.retry();
        }
    }
}
