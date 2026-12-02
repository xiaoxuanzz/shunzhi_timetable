package cn.edu.sdpt.kebiao.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Process;
import android.view.KeyEvent;
import android.view.View;

import androidx.appcompat.app.AlertDialog;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.Logx;
import cn.edu.sdpt.kebiao.core.Updater;

/**
 * "发现新版本"公告弹窗 —— 强制更新版。
 *
 * <h3>行为</h3>
 * <ul>
 *   <li>进入主页时检查，<b>有新版才弹</b>，没有就什么都不弹</li>
 *   <li><b>没有"暂不更新"</b>：产品决定"有新版必须更新"，
 *       旧版的「暂不更新 + 倒三角延后菜单（1 小时 / 1 天 / 3 天 / 7 天 / 不再提醒）」
 *       连代码一起删了，{@code Updater.snooze()} 不再有 UI 入口</li>
 *   <li>唯一正向按钮「立即更新」→ 跳 {@link UpdateActivity} 并自动开下载</li>
 *   <li><b>弹窗关不掉</b>：{@code cancelable(false)}，返回键被 {@code setOnKeyListener} 拦下</li>
 *   <li>关闭出口一律走 {@link #hardExit}：<b>结束整个进程</b>，
 *       不是 finish 回桌面留个空壳</li>
 * </ul>
 *
 * <h3>★ 1.11.17：外观换成 {@link KbDialog} 自绘卡片</h3>
 * 原来用的是 {@code AlertDialog.setCustomTitle()} 手搓标题栏 + 系统按钮区 ——
 * 那套在「所有弹窗统一重做」之后会成为整个 App 里唯一的异类：
 * 别的弹窗是圆角卡片 + 竖排按钮，只有它还是系统标题栏 + 右对齐按钮。
 * 现在统一走 KbDialog，靠 {@code tag("强制更新")} 和
 * {@code iconTint(红色)} 把"这不是普通提示"表达出来。
 *
 * <p>★ 为什么"关弹窗"必须是杀进程，见 {@link #hardExit} 的注释。
 *
 * <p>这是刻意的、产品要求的行为，不是异常退出。日志记 info 不记 error，
 * 免得每次强制更新都在崩溃统计里多一条"疑似崩溃"。
 */
public final class UpdateDialog {

    private UpdateDialog() {}

    /**
     * 展示强制更新弹窗。调用方负责保证在 UI 线程。
     *
     * @param act    宿主 Activity（用于跳转与结束进程）
     * @param result 检查结果（必须 hasUpdate 且 ok）
     */
    public static void show(Activity act, Updater.Result result) {
        if (act == null || act.isFinishing() || result == null || !result.ok() || !result.hasUpdate) {
            return;
        }
        Updater.Info info = result.info;
        if (info == null) return;

        // 正文：版本跳变 + 大小 → 更新说明（截断）→ 一行强制说明。
        // ★ 最后那句必须在：用户第一次见到"没有暂不更新"的弹窗会本能地找取消，
        //   与其让他到处戳，不如直接在正文里说清"这次是强制的、退出也绕不过"。
        String body = act.getString(R.string.upd_found_body,
                result.currentVersion, info.version, info.sizeText());
        String log = info.changelog == null ? "" : info.changelog.trim();
        if (!log.isEmpty()) {
            // 更新说明是"为什么要更新"的唯一解释，弹窗里给前 240 字，全文留给更新页
            String brief = log.length() > 240 ? log.substring(0, 240) + "…" : log;
            body = body + "\n\n" + brief;
        }
        body = body + "\n\n" + act.getString(R.string.upd_force_locked);

        final AlertDialog dlg = KbDialog.create(act)
                .tag(act.getString(R.string.upd_force_tag))
                .icon(R.drawable.ic_refresh)
                .title(act.getString(R.string.upd_found, info.version))
                .sub(act.getString(R.string.upd_force_badge_sub))
                .body(body)
                // 主按钮：唯一的正向出口
                .primary(act.getString(R.string.upd_now), v -> {
                    Logx.i(Logx.CAT_APP, "用户选择立即更新到 " + info.version);
                    Updater.clearSnooze(act);
                    act.startActivity(new Intent(act, UpdateActivity.class)
                            .putExtra(UpdateActivity.EXTRA_AUTO_DOWNLOAD, true)
                            .putExtra(UpdateActivity.EXTRA_VERSION, info.version));
                })
                // 危险按钮「退出应用」：语义上等于拒绝更新，动作是结束进程。
                // ★ 为什么还要给这个按钮：不给的话用户只能按返回键，而那个动作
                //   没有任何可见提示 —— 点了 "返回" 应用直接没了，观感像崩溃。
                //   显式给一个红字按钮，用户知道自己在做什么。
                .danger(act.getString(R.string.upd_quit), v -> hardExit(act))
                // ★ 这是强制的核心：不给"稍后"
                .notCancelable()
                .show();

        // ★ notCancelable() 只是让弹窗"不因返回键消失"，按压仍会被系统消费掉，
        //   用户会觉得弹窗卡死。这里显式截获 BACK，改成"直接结束进程"，动作明确。
        dlg.setOnKeyListener((d, keyCode, e) -> {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (e.getAction() == KeyEvent.ACTION_UP) {
                    Logx.i(Logx.CAT_APP, "强制更新弹窗收到返回键：结束进程");
                    hardExit(act);
                }
                return true;    // DOWN 与 UP 都吃掉，不让系统把它当 dismiss
            }
            return false;
        });
    }

    /**
     * ★ 强制更新的唯一出口：<b>把进程结束掉</b>。
     *
     * <p>三步连打，缺一不可：
     * <ol>
     *   <li>{@code finishAffinity()} —— 先把本任务栈里所有 Activity 全退掉。
     *       只 finish 当前这一个的话，最近任务快照里会留下主页，用户从最近任务
     *       再点进来会直接落到主页（绕过更新），或者看到一张白屏。</li>
     *   <li>{@code Process.killProcess(myPid())} —— 真正杀掉进程。
     *       finishAffinity 只结束界面，进程与它的后台线程（网络、WorkManager、BLE）
     *       都还活着，那等于"界面关了但应用没退"。</li>
     *   <li>{@code System.exit(0)} —— 兜底。killProcess 在部分厂商 ROM 上会被
     *       延迟或忽略，exit 走正常退出路径，把 MainLooper 一起收掉。</li>
     * </ol>
     *
     * <p>调用点四处，语义相同，所以只留这一个方法：
     * 弹窗返回键 / 弹窗「退出应用」/ 更新页强制态的返回确认 / 更新页下载失败卡的「退出应用」。
     *
     * @param act 宿主 Activity，可为 null（此时直接杀进程）
     */
    public static void hardExit(Activity act) {
        Logx.i(Logx.CAT_APP, "强制更新：用户选择退出，结束进程");
        try {
            if (act != null) act.finishAffinity();
        } catch (Exception ignored) { }
        // ★ 杀掉自己之后不会返回；下面两句是保险，不是冗余
        Process.killProcess(Process.myPid());
        System.exit(0);
    }

    // ------------------------------------------------------------ 静默检查

    /**
     * 主页用的静默检查：查完只在"有新版"时弹窗，其余情况一声不响。
     * <b>必须在后台线程调用</b>，内部会切回主线程弹窗。
     *
     * <p>★ <b>2026-12-02 定：残留的推迟窗口在这里清掉，不再让它挡弹窗。</b>
     * 理由不是"顺手清个脏数据"，而是留着它就自相矛盾：
     * <ul>
     *   <li>现在没有任何 UI 能写入推迟值了（延后菜单已随「暂不更新」一起删掉），
     *       所以 {@code shouldPrompt} 在实际运行中本该恒为 true；</li>
     *   <li>唯一的活口是老机器上 <b>旧版本</b> 写进去的那些值 —— 最长挡 7 天。
     *       而带这些值的用户，恰恰是被旧版「暂不更新」挡下来、最该升上来的那批人。
     *       结果就是：越需要更新的人，越会被"强制更新"再挡几天。</li>
     * </ul>
     *
     * <p>★ 为什么清在这里而不是改 {@link Updater#shouldPrompt}：那个判据同时被
     * {@link cn.edu.sdpt.kebiao.notify.UpdateWorker}（后台通知节奏）读取。
     * 改底层等于一个改动波及三处；在调用点清掉，作用域恰好只到"前台强制弹窗"
     * 这一条路径，后台通知的冷却逻辑完全不受影响。
     *
     * <p>★ 清除放在 {@code hasUpdate} 判真之后：没有新版本时不动用户的偏好文件，
     * 避免每次进主页都白写一次 SharedPreferences。
     *
     * @param force 用户主动触发（下拉刷新）时为 true：即使这次检查发现没有更新，
     *              也不打扰；但会清掉"本次会话已弹过"的去重，允许再弹
     */
    public static void checkSilently(Activity act, boolean force) {
        if (act == null || act.isFinishing()) return;
        if (!Updater.autoCheck(act) && !force) return;

        new Thread(() -> {
            Updater.Result r = Updater.check(act);
            if (!r.ok() || !r.hasUpdate) return;

            // ★ 老版本留下的推迟值一律作废：强制更新没有"稍后"，推迟窗口不该再拦人。
            //   清一次之后 shouldPrompt 恒真，下面的判断对本次及后续都成立。
            if (!Updater.shouldPrompt(act, r.info.version)) {
                Logx.i(Logx.CAT_APP, "新版本 " + r.info.version
                        + " 命中旧版推迟窗口，按强制更新策略清除并立即提示");
                Updater.clearSnooze(act);
            }

            act.runOnUiThread(() -> {
                if (act.isFinishing()) return;
                show(act, r);
            });
        }, "kb-update-silent").start();
    }
}
