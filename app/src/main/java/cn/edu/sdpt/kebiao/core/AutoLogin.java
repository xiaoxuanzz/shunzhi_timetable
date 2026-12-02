package cn.edu.sdpt.kebiao.core;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;

import cn.edu.sdpt.kebiao.net.ApiClient;

/**
 * "每次回到 App 就自动登录一次"。
 *
 * 为什么这么做：课表 JWT 只有约 4 小时、统一认证 access_token 自己也会过期，
 * 与其算着时间"快过期了才续"，不如**每次回到前台就凭保存的学号密码真登一次**，
 * 顺手把课表令牌也换新 —— 用户永远不会看到"令牌失效/请重新登录"。
 *
 * 三条自我保护（都是必须的，不能省）：
 *   1. **同时只跑一次**：连着切前后台不会并发打好几遍登录接口；
 *   2. **节流**：距上次登录成功不到 {@link #MIN_INTERVAL_MS} 且手里还有可用令牌时直接跳过；
 *      被服务端明确拒绝（401/令牌无效）时可以 force 绕过，见 {@link #ensure(Context, String, boolean)}；
 *   3. **失败即停**：保存的密码一旦登不上（改过密码 / 被要求验证码 / 账号被锁），
 *      立刻置"暂停"标记不再自动重登 —— 否则每次切前台都撞一次，
 *      会一路把学校的失败计数刷到锁号（`login_failed_will_lock_N`）。
 *      用户手动登录成功后自动解除暂停（见 LoginActivity）。
 *
 * 前后台判定用 Application.ActivityLifecycleCallbacks 数"已 start 的 Activity 个数"，
 * 0 → 1 就是回到前台（冷启动也算），不引入额外依赖。
 */
public final class AutoLogin {

    /** 两次自动重登之间的最小间隔：防连点、防狂切前后台把登录接口打爆 */
    public static final long MIN_INTERVAL_MS = 20_000L;

    /** 等待"别人正在跑的那一次"的上限 */
    private static final long WAIT_MAX_MS = 30_000L;

    private static final Object LOCK = new Object();
    private static boolean running;

    /** 已 start 的 Activity 计数（只在主线程读写） */
    private static int startedCount;

    private AutoLogin() { }

    /** 在 Application.onCreate 里挂上前后台监听 */
    public static void install(Application app) {
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityStarted(Activity activity) {
                if (++startedCount == 1) {
                    // 0 → 1：整个 App 回到前台（冷启动第一屏也算）
                    onEnterForeground(activity.getApplicationContext());
                }
            }

            @Override
            public void onActivityStopped(Activity activity) {
                if (startedCount > 0) startedCount--;
            }

            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityResumed(Activity a) { }
            @Override public void onActivityPaused(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) { }
        });
    }

    /** App 回到前台：丢到后台线程做一次静默重登，绝不阻塞 UI */
    public static void onEnterForeground(Context ctx) {
        final Context app = ctx.getApplicationContext();
        Thread t = new Thread(() -> {
            try {
                ensure(app, "回到前台");
            } catch (Exception e) {
                Logx.w(Logx.CAT_LOGIN, "回前台自动重登异常：" + e.getMessage());
            }
        }, "kb-autologin");
        t.setDaemon(true);
        t.start();
    }

    public static boolean ensure(Context ctx, String why) {
        return ensure(ctx, why, false);
    }

    /**
     * 保证手里有一份新鲜凭据；已经有一次在跑就等它跑完，不叠加请求。
     *
     * 会发网络请求，**必须在后台线程调用**（已在跑的那次最多等 {@link #WAIT_MAX_MS}）。
     *
     * @param force true = 绕过节流（服务端刚回 401 时用；否则"看着没过期"会被跳过）
     * @return true = 现在有可用的课表令牌
     */
    public static boolean ensure(Context ctx, String why, boolean force) {
        Context app = ctx.getApplicationContext();
        synchronized (LOCK) {
            if (running) {
                long deadline = System.currentTimeMillis() + WAIT_MAX_MS;
                while (running && System.currentTimeMillis() < deadline) {
                    try {
                        LOCK.wait(500L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                // 别人刚跑完：直接用结果，不再打一遍
                return Repo.get(app).store().hasSession();
            }
            running = true;
        }
        try {
            return doLogin(app, why, force);
        } finally {
            synchronized (LOCK) {
                running = false;
                LOCK.notifyAll();
            }
        }
    }

    private static boolean doLogin(Context app, String why, boolean force) {
        ApiClient api = Repo.get(app).api();
        TokenStore store = api.store();

        // 没保存密码：退回原来的"快过期才续期"，不硬来
        if (!store.hasSavedCredential()) {
            return api.renewAnyWay();
        }
        if (store.autoLoginPaused()) {
            Logx.w(Logx.CAT_LOGIN, "自动重登已暂停（保存的密码登不上过），需要手动登录一次");
            return store.hasSession();
        }
        long since = System.currentTimeMillis() - store.lastLoginMs();
        if (!force && store.hasSession() && since < MIN_INTERVAL_MS) {
            return true;   // 刚登过没几秒，别重复打接口
        }

        try {
            boolean ok = api.freshLogin();
            if (ok) {
                Logx.i(Logx.CAT_LOGIN, "已静默重登（" + why + "），课表令牌已换新");
            } else {
                Logx.w(Logx.CAT_LOGIN, "静默重登没换到课表令牌（" + why + "）");
            }
            return ok;
        } catch (CampusException e) {
            if (isCredentialProblem(e)) {
                // 账密这一关被服务端明确拒了：立刻停手，别把失败次数刷成锁号
                store.setAutoLoginPaused(true);
                Logx.w(Logx.CAT_LOGIN, "保存的密码登录失败，已暂停自动重登（避免锁号）：" + e.getMessage());
                return false;
            }
            // 网络不通 / 服务端 5xx 之类：凭据没问题，旧凭据留着，下次回前台再试
            Logx.w(Logx.CAT_LOGIN, "静默重登失败（" + why + "），沿用旧凭据：" + e.getMessage());
            return store.hasSession();
        } catch (Exception e) {
            Logx.w(Logx.CAT_LOGIN, "静默重登异常（" + why + "），沿用旧凭据：" + e.getMessage());
            return store.hasSession();
        }
    }

    /**
     * 这次失败到底是"凭据不行"还是"网络/服务端临时抽风"？
     *
     * 关键：ApiClient.login() 把 IOException 也包成了 CampusException（"网络错误：…"），
     * 所以不能见 CampusException 就暂停自动重登 —— 那样一次地铁里没信号，
     * 就会把自动登录永久停掉。判据只看"服务端真的回过 4xx"：
     *   · needCaptcha：登录接口明确说要验证码 / 密码错（invalid_grant、will_lock_N）
     *   · code 为 4xx：服务端明确拒绝（含"账号已被锁定"）
     * 网络错误的 code 是 null，一律不算。
     */
    private static boolean isCredentialProblem(CampusException e) {
        if (e.needCaptcha) return true;
        Integer c = e.code;
        return c != null && c >= 400 && c < 500;
    }
}
