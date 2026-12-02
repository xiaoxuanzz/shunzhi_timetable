package cn.edu.sdpt.kebiao;

import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import java.util.concurrent.TimeUnit;

import cn.edu.sdpt.kebiao.core.AutoLogin;
import cn.edu.sdpt.kebiao.core.Config;
import cn.edu.sdpt.kebiao.core.Logx;
import cn.edu.sdpt.kebiao.core.Repo;
import cn.edu.sdpt.kebiao.core.TokenStore;
import cn.edu.sdpt.kebiao.notify.Notify;
import cn.edu.sdpt.kebiao.notify.ReminderScheduler;
import cn.edu.sdpt.kebiao.notify.SyncWorker;
import cn.edu.sdpt.kebiao.notify.UpdateWorker;

/**
 * 应用入口。
 *
 * 启动时只做三件必须立刻做的事（其余留给 Activity，避免拖慢冷启动）：
 *   1. 建通知渠道
 *   2. 注册后台同步（WorkManager 周期任务）
 *   3. 用磁盘缓存重建提醒闹钟 —— 这样"装了没打开"和"重启手机"都不会漏提醒
 */
public class KebiaoApp extends Application {

    private static final String TAG = "KebiaoApp";

    @Override
    public void onCreate() {
        super.onCreate();
        Logx.get().init(this);
        Logx.i(Logx.CAT_APP, "应用启动：Android API " + Build.VERSION.SDK_INT
                + "，厂商=" + Build.MANUFACTURER + "，机型=" + Build.MODEL);
        Notify.ensureChannels(this);
        scheduleBackgroundSync();
        scheduleUpdateCheck();
        // 每次回到前台（含冷启动）都静默重登一次，见 core/AutoLogin
        AutoLogin.install(this);

        // 后台线程重建闹钟：开机时 Keystore 可能还没解锁，不能卡主线程
        Thread t = new Thread(() -> {
            try {
                TokenStore store = new TokenStore(this);
                // 冷启动也走同一条"凭保存的密码真登一次"的路：
                // 课表 JWT 只有约 4 小时，过期是常态，与其算时间不如每次进来就换新。
                // （没保存密码时它会退回原来的"按需续期"。）
                AutoLogin.ensure(this, "冷启动");
                if (!store.hasSession()) {
                    Logx.i(Logx.CAT_APP, "启动时没有有效登录会话，跳过提醒重建");
                    return;
                }
                if (ReminderScheduler.alertsEnabled(this)) {
                    ReminderScheduler.rescheduleAll(this);
                }
            } catch (Exception e) {
                Logx.e(Logx.CAT_APP, "启动时重建提醒失败", e);
            }
        }, "kb-boot-schedule");
        t.setDaemon(true);
        t.start();
    }

    private void scheduleBackgroundSync() {
        try {
            Constraints c = new Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build();
            PeriodicWorkRequest req = new PeriodicWorkRequest.Builder(
                    SyncWorker.class, Config.REFRESH_PERIOD_HOURS, TimeUnit.HOURS)
                    .setConstraints(c)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build();
            // KEEP：已有任务就沿用，不因为每次启动都重置周期窗口
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                    SyncWorker.WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, req);
        } catch (Exception e) {
            Log.w(TAG, "注册后台同步失败", e);
        }
    }

    /**
     * 注册后台检查更新。
     *
     * <p>周期同为 6 小时，但和 {@link SyncWorker} 分开成两个 Worker：
     * <ul>
     *   <li>SyncWorker 依赖登录态（没有会话就跳过），更新检查完全不依赖登录 ——
     *       登录过期的人更需要知道有新版本（新版可能就修了他遇到的问题）；</li>
     *   <li>失败语义不同：同步失败要 retry（下次还得拉到课表），
     *       更新检查失败直接成功返回（不是关键路径，下个周期再问）。</li>
     * </ul>
     *
     * <p>{@code ExistingPeriodicWorkPolicy.UPDATE}：老版本装过之后升级上来时，
     * 这里的周期定义可能变了（比如从 12 小时改 6 小时），UPDATE 会让新定义生效；
     * 用 KEEP 的话旧周期会被一直沿用，改了也白改。
     */
    private void scheduleUpdateCheck() {
        try {
            Constraints c = new Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build();
            PeriodicWorkRequest req = new PeriodicWorkRequest.Builder(
                    UpdateWorker.class, Config.UPDATE_CHECK_PERIOD_HOURS, TimeUnit.HOURS)
                    .setConstraints(c)
                    // 首次不等满一个周期：装好后约 10 分钟内就会问一次，
                    // 否则用户装完新版要等 6 小时才可能收到下一条推送
                    .setInitialDelay(10, TimeUnit.MINUTES)
                    .build();
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                    UpdateWorker.WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req);
            Logx.i(Logx.CAT_APP, "已注册后台检查更新：每 "
                    + Config.UPDATE_CHECK_PERIOD_HOURS + " 小时一次");
        } catch (Exception e) {
            Log.w(TAG, "注册后台检查更新失败", e);
        }
    }

    /** 国产 ROM 省电策略会杀后台，需要引导用户加白名单 */
    public static boolean needsBatteryHint(Context ctx) {
        String man = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase();
        boolean vendorRom = man.contains("huawei") || man.contains("honor")
                || man.contains("xiaomi") || man.contains("redmi") || man.contains("oppo")
                || man.contains("vivo") || man.contains("realme") || man.contains("oneplus")
                || man.contains("meizu");
        return vendorRom || !ReminderScheduler.isIgnoringBatteryOptimizations(ctx);
    }
}
