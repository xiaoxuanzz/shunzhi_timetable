package cn.edu.sdpt.kebiao.ui;

import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.CampusException;
import cn.edu.sdpt.kebiao.data.CampusApi;
import cn.edu.sdpt.kebiao.data.Models;
import cn.edu.sdpt.kebiao.core.Skin;

/**
 * 我的活动：报名记录列表，显示审核状态与申请时间。
 */
public class MyActivityActivity extends PageActivity {

    private static final int PAGE_SIZE = 20;
    /** 签到时间的本地存储（服务端不保存，只能自己记）。 */
    private static final String PREF_SIGN = "kb_sign";
    /**
     * 签退状态 + 时间的本地存储。
     *
     * <p>★ 服务端连「是否签退」都不记：{@code hdsqjlbg.do} 在签退成功后 QDZT 仍是 "1"
     * （2026-11-16 真机会话 curl 实测）。所以这张表是签退状态的唯一来源，
     * 键是活动 ID，值形如 "07:56"；只签退成功但没解析到时间时存 "-"。
     */
    private static final String PREF_SIGN_OUT = "kb_signout";

    private CampusApi api;
    private LinearLayout listBox;
    private TextView footView;
    private final List<Models.ApplyRecord> items = new ArrayList<>();
    private int page = 1;
    private boolean loading, end;

    @Override
    protected void onCreatePage(@Nullable Bundle state) {
        setPageTitle(R.string.act_my_title);
        api = new CampusApi(this);

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        add(listBox);

        showLoading(R.string.loading);
        reload();
    }

    private void reload() {
        page = 1;
        end = false;
        items.clear();
        load(true);
    }

    private void load(boolean first) {
        if (loading) return;
        loading = true;
        if (first) showLoading(R.string.loading);
        else if (footView != null) footView.setText(R.string.loading);
        final int target = page;
        runBg(() -> {
            String err = null;
            List<Models.ApplyRecord> got = null;
            try {
                got = api.fetchMyActivities(target, PAGE_SIZE);
            } catch (CampusException e) {
                err = e.getMessage();
            } catch (Exception e) {
                err = e.getMessage() == null ? getString(R.string.load_failed) : e.getMessage();
            }
            final List<Models.ApplyRecord> data = got;
            final String error = err;
            ui.post(() -> {
                loading = false;
                if (error != null && (data == null || data.isEmpty())) {
                    if (first) showError(friendly(error), this::reload);
                    else if (footView != null) footView.setText(R.string.retry);
                    return;
                }
                List<Models.ApplyRecord> list = data == null ? new ArrayList<>() : data;
                if (list.size() < PAGE_SIZE) end = true;
                fillSignTimes(list);
                items.addAll(list);
                showContent();
                render();
            });
        });
    }

    /** 底层异常文本 → 用户能看懂的提示（校园网/重试），见基类 netFriendly */
    private String friendly(String raw) {
        return netFriendly(raw);
    }

    private void render() {
        listBox.removeAllViews();
        if (items.isEmpty()) {
            TextView empty = text(getString(R.string.act_my_empty), 13.5f,
                    getColor(R.color.text_muted), false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(56), 0, dp(20));
            listBox.addView(empty);
            return;
        }
        for (Models.ApplyRecord r : items) {
            listBox.addView(recordCard(r));
        }
        footView = text(end ? getString(R.string.act_no_more) : getString(R.string.loading),
                12f, getColor(R.color.text_dim), false);
        footView.setGravity(Gravity.CENTER);
        footView.setPadding(0, dp(10), 0, dp(16));
        footView.setOnClickListener(v -> {
            if (!end && !loading) { page++; load(false); }
        });
        listBox.addView(footView);
    }

    private View recordCard(Models.ApplyRecord r) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeRound(Color.WHITE, dp(16), getColor(R.color.line)));
        card.setPadding(dp(15), dp(14), dp(15), dp(14));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cp.bottomMargin = dp(10);
        card.setLayoutParams(cp);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.TOP);

        TextView name = text(r.name.isEmpty() ? "--" : r.name, 15f,
                getColor(R.color.text_main), true);
        name.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        np.rightMargin = dp(9);
        name.setLayoutParams(np);
        top.addView(name);

        String st = r.status == null ? "" : r.status;
        int fg, bg;
        if (st.contains("通过") || st.contains("无需")) {
            fg = 0xFF2E7D32; bg = 0xFFE8F5E9;
        } else if (st.contains("驳回") || st.contains("未通过") || st.contains("不通过")) {
            fg = 0xFFC62828; bg = 0xFFFFEBEE;
        } else if (st.isEmpty()) {
            fg = getColor(R.color.idle_fg); bg = getColor(R.color.idle_bg);
        } else {
            fg = 0xFFEF6C00; bg = 0xFFFFF3E0;
        }
        TextView status = text(st.isEmpty() ? "已提交" : st, 10.5f, fg, true);
        status.setPadding(dp(8), dp(3), dp(8), dp(3));
        status.setBackground(makeRound(bg, dp(8), 0));
        top.addView(status);
        card.addView(top);

        if (r.applyTime != null && !r.applyTime.isEmpty()) {
            TextView time = text(getString(R.string.act_apply_time, r.applyTime), 11.5f,
                    getColor(R.color.text_muted), false);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            tp.topMargin = dp(9);
            time.setLayoutParams(tp);
            card.addView(time);
        }
        if (r.type != null && !r.type.isEmpty()) {
            TextView type = text(r.type, 11f, getColor(R.color.text_dim), false);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            tp.topMargin = dp(4);
            type.setLayoutParams(tp);
            card.addView(type);
        }

        // ---- 操作行 ----
        // ★ 开源版（2026-12）裁剪：签到 / 签退的**动作按钮**已整体移除。
        //   原来的实现是"按钮挂在开发者模式开关下"，而开发者模式本身
        //   也被移出开源版了 —— 开关没了，按钮自然一起走。
        //
        // ★ 保留的是**状态徽标**：未签到 / 已签到 / 签退成功，仍然照常显示。
        //   理由是它表达的是"这条记录处于什么状态"，不是"能对它做什么"。
        //   把徽标也删掉的话，用户看到的就只是一条报名记录，反而丢了信息。
        //
        // ★ 所以下面三个分支现在都传 withBtn = false，signResultRow 里那条
        //   挂按钮的代码路径变成了死代码。这里没有顺手删掉它 —— 它自带完整的
        //   窄屏/已签退/语义区分处理，将来要把按钮加回来时直接传 true 即可，
        //   删掉反而要重写一遍。死代码 + 一条注释，比删掉再重建便宜。
        if (r.signedOut) {
            card.addView(signResultRow(r, STATE_OUT, false));
            return card;
        }
        if (r.signed) {
            card.addView(signResultRow(r, STATE_SIGNED, false));
            return card;
        }
        card.addView(signResultRow(r, STATE_NONE, false));
        return card;
    }

    /** 未签到 */
    private static final int STATE_NONE = 0;
    /** 已签到（未签退） */
    private static final int STATE_SIGNED = 1;
    /** 已签退 */
    private static final int STATE_OUT = 2;

    /**
     * 状态行：徽标 + 时间 [+ 行尾动作按钮]。
     *
     * <p>★ 时间不是从列表接口拿的（{@code hdsqjlbg.do} 只有 QDZT 状态位，没有时间字段），
     * 而是操作那一刻从结果页「签到时间: 12:53」/「签退时间: 07:56」解析出来、
     * 存进 {@link #PREF_SIGN} / {@link #PREF_SIGN_OUT} 的。
     * 所以老记录（换设备/清数据前签的）只有状态没有时间，这里就只显示状态词。
     *
     * @param state    {@link #STATE_NONE} / {@link #STATE_SIGNED} / {@link #STATE_OUT}
     * @param withBtn  是否在行尾挂动作按钮（未签到挂「签到」，已签到挂「签退」）；
     *                 已签退无论传什么都挂不出来。
     *                 ★ 调用方传的是开发者模式开关（{@code isDevModeOn}），不是常量 true：
     *                 徽标照画（那是状态），按钮只有开发者模式下才挂（那是入口）。
     */
    private View signResultRow(Models.ApplyRecord r, int state, boolean withBtn) {
        boolean out = state == STATE_OUT;
        boolean none = state == STATE_NONE;
        String when = out
                ? (r.signOutTime == null ? "" : r.signOutTime.trim())
                : (r.signTime == null ? "" : r.signTime.trim());
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        row.setLayoutParams(lp);

        String label;
        int fg, bg;
        if (none) {
            label = getString(R.string.act_unsigned);
            fg = getColor(R.color.text_muted);
            bg = getColor(R.color.line);
        } else if (out) {
            label = when.isEmpty() ? getString(R.string.act_signed_out)
                    : getString(R.string.act_sign_out_ok);
            fg = 0xFF1565C0;
            bg = 0xFFE3F2FD;
        } else {
            label = when.isEmpty() ? getString(R.string.act_signed) : getString(R.string.act_sign_ok);
            fg = 0xFF2E7D32;
            bg = 0xFFE8F5E9;
        }
        TextView badge = text(label, 11.5f, fg, true);
        badge.setPadding(dp(9), dp(4), dp(9), dp(4));
        badge.setBackground(makeRound(bg, dp(8), 0));
        row.addView(badge);

        if (!when.isEmpty()) {
            TextView t = text(getString(out ? R.string.act_sign_out_time : R.string.act_sign_time, when),
                    11.5f, getColor(R.color.text_muted), false);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            tp.leftMargin = dp(8);
            t.setLayoutParams(tp);
            row.addView(t);
        }

        // 行尾挂动作按钮：未签到挂「签到」，已签到挂「签退」。
        // 用一个 weight=1 的空 View 把按钮顶到最右，保证徽标在左、按钮在同一行右端。
        // ★ 按钮文案不能看 out：out 只表示「已签退」（那种情况根本不挂按钮）。
        //   已签到的卡片（STATE_SIGNED）out 是 false，照 out 取文案就会错挂成「签到」。
        // ★★ 这里原来写的是 `if (withBtn && !none)`（2026-11-17 修）：none 为真时 !none 恒假，
        //   整个按钮块永远不执行 —— 结果就是「未签到的记录一个按钮都没有，签到入口从来没出现过」。
        //   同块内 `none ? R.string.act_sign_in : R.string.act_sign_out` 与 `if (none) confirmSign(...)`
        //   也因此成了死代码。1.11.10 那一轮验证时账号里没有未签到记录，这条分支没人真点过。
        //   withBtn 由调用方控制（已签退恒 false；已签到/未签到传 dev），这里只认 withBtn。
        if (withBtn) {
            View pad = new View(this);
            pad.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
            row.addView(pad);

            TextView btn = text(getString(none ? R.string.act_sign_in : R.string.act_sign_out),
                    12.5f, getColor(R.color.text_muted), true);
            btn.setPadding(dp(14), dp(7), dp(14), dp(7));
            btn.setBackground(makeRound(Skin.brandSoft(this), dp(16), 0));
            btn.setOnClickListener(v -> {
                if (none) confirmSign(r); else confirmSignOut(r);
            });
            row.addView(btn);
        }
        return row;
    }

    /** 把签到时间记到本地：服务端不保存这个时间，只有结果页上有。 */
    private void rememberSignTime(String activityId, String when) {
        if (activityId == null || activityId.isEmpty()) return;
        if (when == null || when.isEmpty()) return;
        getSharedPreferences(PREF_SIGN, MODE_PRIVATE).edit().putString(activityId, when).apply();
    }

    /** 把签退时间记到本地。★ 服务端连签退状态都不记，只能靠这张表。 */
    private void rememberSignOut(String activityId, String when) {
        if (activityId == null || activityId.isEmpty()) return;
        getSharedPreferences(PREF_SIGN_OUT, MODE_PRIVATE).edit()
                .putString(activityId, when == null || when.isEmpty() ? "-" : when).apply();
    }

    /** 列表返回后，为记录补上本地存过的签到/签退时间，并在服务端状态滞后时用本地记录兜底。 */
    private void fillSignTimes(List<Models.ApplyRecord> list) {
        if (list == null || list.isEmpty()) return;
        android.content.SharedPreferences sp = getSharedPreferences(PREF_SIGN, MODE_PRIVATE);
        android.content.SharedPreferences so = getSharedPreferences(PREF_SIGN_OUT, MODE_PRIVATE);
        for (Models.ApplyRecord r : list) {
            if (r.activityId == null) continue;
            // ★ 签退状态完全取自本地：服务端签退后 QDZT 仍是 1，
            //   不查本地的话界面会一直显示「已签到」+ 签退按钮，用户会重复点。
            String soTime = so.getString(r.activityId, null);
            if (soTime != null) {
                r.signedOut = true;
                r.signOutTime = "-".equals(soTime) ? "" : soTime;
                continue;
            }
            // ★ 签到状态兜底（2026-11-17）：服务端 QDZT 更新有延迟 —— 刚签完的那几秒
            //   拉列表还是空值，界面就会把用户明明签过的记录显示成「未签到」。
            //   本地 kb_sign 里已经记着这条的时间，就以本地为准抬成已签到。
            String local = sp.getString(r.activityId, null);
            if (local != null && !local.isEmpty()) {
                r.signed = true;
                if (r.signTime == null || r.signTime.isEmpty()) r.signTime = local;
            }
        }
    }

    /** 签到：官方文案「请确认您已到达活动现场，是否立即进行签到？」 */
    private void confirmSign(Models.ApplyRecord r) {
        if (r.activityId == null || r.activityId.isEmpty()) {
            toast("这条记录没有活动 ID");
            return;
        }
        // ★ 签到是二次确认 + 一个正向动作，用 primary(确认) + ghost(取消)
        KbDialog.create(this)
                .icon(R.drawable.ic_check)
                .title(getString(R.string.act_sign_in))
                .body(getString(R.string.act_sign_in_confirm))
                .primary(getString(R.string.confirm), v -> doSign(r.activityId))
                .ghost(getString(R.string.cancel), null)
                .show();
    }

    private void doSign(String activityId) {
        showLoading(R.string.loading);
        runBg(() -> {
            String when = null, err = null;
            try {
                when = api.signActivity(activityId, true);
            } catch (CampusException e) {
                err = e.getMessage();
            } catch (Exception e) {
                err = e.getMessage() == null ? getString(R.string.load_failed) : e.getMessage();
            }
            final String w = when, e2 = err;
            ui.post(() -> {
                showContent();
                if (e2 != null) { toast(e2); return; }
                rememberSignTime(activityId, w);
                toast(w == null || w.isEmpty()
                        ? getString(R.string.act_sign_ok)
                        : getString(R.string.act_sign_time, w));
                reload();
            });
        });
    }

    /** 签退：官方结果页文案是「签退成功 / 签退时间: 07:56」 */
    private void confirmSignOut(Models.ApplyRecord r) {
        if (r.activityId == null || r.activityId.isEmpty()) {
            toast("这条记录没有活动 ID");
            return;
        }
        // ★ 签退语义偏"结束本次参与"、且服务端状态不可回滚 → 图标用 clock，
        //   动作本身仍是一次确认，按钮组合与签到保持一致（primary + ghost）
        KbDialog.create(this)
                .icon(R.drawable.ic_clock)
                .title(getString(R.string.act_sign_out))
                .body(getString(R.string.act_sign_out_confirm))
                .primary(getString(R.string.confirm), v -> doSignOut(r.activityId))
                .ghost(getString(R.string.cancel), null)
                .show();
    }

    private void doSignOut(String activityId) {
        showLoading(R.string.loading);
        runBg(() -> {
            String when = null, err = null;
            try {
                when = api.signActivity(activityId, false);
            } catch (CampusException e) {
                err = e.getMessage();
            } catch (Exception e) {
                err = e.getMessage() == null ? getString(R.string.load_failed) : e.getMessage();
            }
            final String w = when, e2 = err;
            ui.post(() -> {
                showContent();
                if (e2 != null) { toast(e2); return; }
                rememberSignOut(activityId, w);
                toast(w == null || w.isEmpty()
                        ? getString(R.string.act_sign_out_ok)
                        : getString(R.string.act_sign_out_time, w));
                reload();
            });
        });
    }

    // ★「取消报名」入口已按需求移除（2026-11-11）：学工没有稳定的取消接口，
    //   CampusApi.cancelActivity 仍然保留（网页端同款探测逻辑），但界面不再提供按钮。
    //   需要取消报名请到智慧学工网页端操作。
    //
    // ★「签到」「签退」两个入口都绑开发者模式（2026-11-16 首设，2026-12-02 收回）：
    //   第一轮说「有签退就加进去，然后不要去签到」→ 只留签退；
    //   第二轮说「签退也要隐藏，热水、签到签退都是开发者才能用的」→ 两个都藏进开发者模式；
    //   1.11.14 一度改成「默认对所有人显示」，现在按「开发者模式未激活时我的活动里
    //   不能出现签到和签退」收回：没开开发者模式时，卡片只画状态徽标
    //   （未签到 / 已签到 / 签退成功），一个可点的动作按钮都不画。
    //   徽标是状态、按钮是入口 —— 状态对所有用户可见，入口只在开发者模式下出现。

    private GradientDrawable makeRound(int color, int radius, int stroke) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(radius);
        if (stroke != 0) gd.setStroke(dp(1), stroke);
        return gd;
    }
}
