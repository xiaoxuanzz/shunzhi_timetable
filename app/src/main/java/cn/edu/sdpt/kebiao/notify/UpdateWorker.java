package cn.edu.sdpt.kebiao.notify;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import cn.edu.sdpt.kebiao.core.Logx;
import cn.edu.sdpt.kebiao.core.Updater;

/**
 * 后台检查更新（WorkManager）。
 *
 * <p>为什么要单独一个 Worker：以前"检查更新"只挂在 {@code MainActivity.onResume()} 上，
 * 用户不开 App 就永远不知道有新版本，等于没有推送。这个 Worker 每 6 小时（系统柔性窗口）
 * 在后台问一次更新源，有新版就发一条<b>可点即装</b>的高优先级通知。
 *
 * <p>三层防打扰，缺一层都会让人烦：
 * <ol>
 *   <li>{@link Updater#autoCheck} —— 用户在更新页把"自动检查"关掉就彻底安静；</li>
 *   <li>{@link Updater#shouldPrompt} —— 用户点过"暂不更新/1 天后提醒"就尊重推迟；
 *       但推迟期间出了更高版本仍然提示（否则一次推迟等于永久静音）；</li>
 *   <li>{@link Updater#shouldNotify} —— 同一版本最多每 12 小时推一条，
 *       避免每 6 小时轮询都在状态栏刷一遍同样的话。</li>
 * </ol>
 *
 * <p>失败一律 {@code Result.success()} 而不是 retry：检查更新不是关键路径，
 * 网络抖一下不值得让 WorkManager 退避重试去耗电，下一个周期自然会再试。
 */
public class UpdateWorker extends Worker {

    public static final String WORK_NAME = "kb_update_check";

    public UpdateWorker(@NonNull Context ctx, @NonNull WorkerParameters params) {
        super(ctx, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context app = getApplicationContext();
        try {
            if (!Updater.autoCheck(app)) {
                Logx.i(Logx.CAT_APP, "后台检查更新：用户已关闭自动检查，跳过");
                return Result.success();
            }

            Updater.Result r = Updater.check(app);
            if (!r.ok()) {
                // noVersion=项目还没上传过版本，属发布前正常状态，不当故障刷日志
                if (!r.noVersion) Logx.w(Logx.CAT_APP, "后台检查更新失败：" + r.error);
                return Result.success();
            }
            if (!r.hasUpdate) {
                Logx.i(Logx.CAT_APP, "后台检查更新：已是最新 " + r.currentVersion);
                // 已经升上来（或更新源回退了），清掉"已推送过"标记，
                // 下次真有新版本时能立刻推，不用等 12 小时冷却
                Updater.clearNotified(app);
                Notify.cancelUpdateAvailable(app);
                return Result.success();
            }

            Updater.Info info = r.info;
            if (!Updater.shouldPrompt(app, info.version)) {
                Logx.i(Logx.CAT_APP, "后台检查更新：新版本 " + info.version + " 已被用户推迟，不推送");
                return Result.success();
            }
            if (!Updater.shouldNotify(app, info.version)) {
                Logx.i(Logx.CAT_APP, "后台检查更新：版本 " + info.version + " 刚推送过，不重复");
                return Result.success();
            }

            Notify.postUpdateAvailable(app, info.version, info.changelog, info.filesize);
            Updater.markNotified(app, info.version);
            Logx.i(Logx.CAT_APP, "后台检查更新：已推送新版本通知 " + info.version);
            return Result.success();
        } catch (Exception e) {
            Logx.e(Logx.CAT_APP, "后台检查更新异常（下个周期再试）", e);
            return Result.success();
        }
    }
}
