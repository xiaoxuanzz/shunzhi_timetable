package cn.edu.sdpt.kebiao.ui;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.annotation.Nullable;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.CampusException;
import cn.edu.sdpt.kebiao.data.CampusApi;
import cn.edu.sdpt.kebiao.data.Models;
import cn.edu.sdpt.kebiao.core.Skin;

/**
 * 活动详情：标题卡（级别 / 状态 / 容量）+ 时间地点卡 + 正文卡 + 底部报名条。
 *
 * <p>报名走两步：先选身份（roleId），再提交。学校接口的 roleId 在详情里给出，
 * 取不到时退回学生的默认角色常量。
 */
public class ActivityDetailActivity extends PageActivity {

    public static final String EXTRA_ID = "activity_id";
    public static final String EXTRA_NAME = "activity_name";

    private CampusApi api;
    private String id;
    private Models.Activity data;
    private TextView bottomBtn;
    private View bottomBar;

    @Override
    protected void onCreatePage(@Nullable Bundle state) {
        id = getIntent().getStringExtra(EXTRA_ID);
        String name = getIntent().getStringExtra(EXTRA_NAME);
        setPageTitle(name == null || name.isEmpty() ? getString(R.string.act_detail) : name);
        api = new CampusApi(this);

        bottomBar = buildBottomBar();
        showLoading(R.string.loading);
        load();
    }

    private void load() {
        if (id == null || id.isEmpty()) {
            showError(getString(R.string.load_failed), null);
            return;
        }
        runBg(() -> {
            String err = null;
            Models.Activity got = null;
            try {
                got = api.fetchActivityDetail(id);
            } catch (CampusException e) {
                err = e.getMessage();
            } catch (Exception e) {
                err = e.getMessage() == null ? getString(R.string.load_failed) : e.getMessage();
            }
            final Models.Activity a = got;
            final String error = err;
            ui.post(() -> {
                if (a == null) {
                    showError(friendly(error), this::load);
                    return;
                }
                data = a;
                showContent();
                render();
            });
        });
    }

    private String friendly(String raw) {
        if (raw == null) return getString(R.string.load_failed);
        if (raw.contains("timeout") || raw.contains("Failed to connect")
                || raw.contains("Unable to resolve")) {
            return getString(R.string.net_unavailable) + "\n" + getString(R.string.net_unavailable_hint);
        }
        return raw;
    }

    // ------------------------------------------------------------ 渲染

    private void render() {
        clearContent();
        add(titleCard());
        add(infoCard());
        add(bodyCard());
        // 给底部操作条留出空间
        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(90)));
        add(spacer);

        boolean shown = data.open && !data.applied();
        bottomBar.setVisibility(shown ? View.VISIBLE : View.VISIBLE);
        if (data.applied()) {
            bottomBtn.setText(data.applyStatus);
            bottomBtn.setBackground(makeRound(getColor(R.color.idle_bg), dp(14), 0));
            bottomBtn.setTextColor(getColor(R.color.idle_fg));
            bottomBtn.setOnClickListener(null);
        } else if (!data.open) {
            bottomBtn.setText(R.string.act_closed);
            bottomBtn.setBackground(makeRound(getColor(R.color.idle_bg), dp(14), 0));
            bottomBtn.setTextColor(getColor(R.color.idle_fg));
            bottomBtn.setOnClickListener(null);
        } else {
            bottomBtn.setText(R.string.act_apply);
            bottomBtn.setBackground(makeRound(Skin.brand(this), dp(14), 0));
            bottomBtn.setTextColor(Color.WHITE);
            bottomBtn.setOnClickListener(v -> askRole());
        }
    }

    private View titleCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeRound(Color.WHITE, dp(18), getColor(R.color.line)));
        card.setPadding(dp(18), dp(18), dp(18), dp(16));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        boolean school = data.level.contains("校");
        boolean college = data.level.contains("院");
        TextView level = text(data.level.isEmpty()
                        ? getString(R.string.act_level_other) : data.level,
                11f, getColor(school ? R.color.lvl_school
                        : college ? R.color.lvl_college : R.color.lvl_other), true);
        level.setPadding(dp(9), dp(3), dp(9), dp(3));
        level.setBackground(makeRound(getColor(school ? R.color.lvl_school_bg
                : college ? R.color.lvl_college_bg : R.color.lvl_other_bg), dp(9), 0));
        top.addView(level);

        View gap = new View(this);
        top.addView(gap, new LinearLayout.LayoutParams(0, 1, 1f));

        if (!data.applyStatus.isEmpty()) {
            TextView st = text(data.applyStatus, 11f, getColor(R.color.idle_fg), true);
            st.setPadding(dp(9), dp(3), dp(9), dp(3));
            st.setBackground(makeRound(getColor(R.color.idle_bg), dp(9), 0));
            top.addView(st);
        }
        card.addView(top);

        TextView title = text(data.name.isEmpty() ? "--" : data.name, 20f,
                getColor(R.color.text_main), true);
        title.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tp.topMargin = dp(12);
        title.setLayoutParams(tp);
        card.addView(title);

        // 容量
        int joined = data.joinedCount(), cap = data.capacityCount();
        LinearLayout capRow = new LinearLayout(this);
        capRow.setOrientation(LinearLayout.HORIZONTAL);
        capRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cp.topMargin = dp(14);
        capRow.setLayoutParams(cp);
        capRow.addView(text(getString(R.string.act_capacity, joined), 11.5f,
                getColor(R.color.text_muted), false));
        View g2 = new View(this);
        capRow.addView(g2, new LinearLayout.LayoutParams(0, 1, 1f));
        capRow.addView(text(cap > 0 ? getString(R.string.act_capacity_full, cap)
                : getString(R.string.act_no_cap), 11.5f, getColor(R.color.text_dim), false));
        card.addView(capRow);

        if (cap > 0) {
            android.widget.FrameLayout track = new android.widget.FrameLayout(this);
            track.setBackground(makeRound(getColor(R.color.idle_bg), dp(4), 0));
            LinearLayout.LayoutParams trp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(6));
            trp.topMargin = dp(7);
            track.setLayoutParams(trp);

            View fill = new View(this);
            fill.setBackground(makeRound(Skin.brand(this), dp(4), 0));
            android.widget.FrameLayout.LayoutParams fp =
                    new android.widget.FrameLayout.LayoutParams(dp(4), dp(6));
            fp.gravity = Gravity.START;
            track.addView(fill, fp);
            final float ratio = Math.min(1f, joined / (float) cap);
            track.post(() -> {
                android.widget.FrameLayout.LayoutParams lp =
                        new android.widget.FrameLayout.LayoutParams(
                                Math.max(dp(4), Math.round(track.getWidth() * ratio)), dp(6));
                lp.gravity = Gravity.START;
                fill.setLayoutParams(lp);
            });
            card.addView(track);
        }
        return card;
    }

    private View infoCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeRound(Color.WHITE, dp(18), getColor(R.color.line)));
        card.setPadding(dp(18), dp(6), dp(18), dp(6));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cp.topMargin = dp(12);
        card.setLayoutParams(cp);

        card.addView(infoRow(R.drawable.ic_clock, getString(R.string.act_start),
                data.startTime, 0xFFFDF3E6, 0xFF88C4B4));
        card.addView(divider());
        card.addView(infoRow(R.drawable.ic_event, getString(R.string.act_end),
                data.endTime, 0xFFFFF3E0, 0xFFEF6C00));
        if (!data.location.isEmpty()) {
            card.addView(divider());
            card.addView(infoRow(R.drawable.ic_place, getString(R.string.act_place),
                    data.location, 0xFFE6F3F8, 0xFF2E86AB));
        }
        if (!data.org.isEmpty()) {
            card.addView(divider());
            card.addView(infoRow(R.drawable.ic_school, "主办单位", data.org,
                    0xFFFBF1E2, 0xFF2E86AB));
        }
        if (!data.deadline.isEmpty()) {
            card.addView(divider());
            card.addView(infoRow(R.drawable.ic_warning, "报名截止", data.deadline,
                    0xFFFEF2F2, 0xFFDC2626));
        }
        return card;
    }

    private View infoRow(int icon, String label, String value, int bg, int fg) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(13), 0, dp(13));

        LinearLayout box = new LinearLayout(this);
        box.setGravity(Gravity.CENTER);
        box.setBackground(makeRound(bg, dp(11), 0));
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(fg);
        box.addView(iv, new LinearLayout.LayoutParams(dp(19), dp(19)));
        row.addView(box, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        mp.leftMargin = dp(13);
        mid.setLayoutParams(mp);
        mid.addView(text(label, 11.5f, getColor(R.color.text_muted), false));
        TextView v = text(value == null || value.isEmpty() ? "--" : value, 14f,
                getColor(R.color.text_main), false);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        vp.topMargin = dp(2);
        v.setLayoutParams(vp);
        mid.addView(v);
        row.addView(mid);
        return row;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(getColor(R.color.divider_soft));
        v.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
        return v;
    }

    private View bodyCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeRound(Color.WHITE, dp(18), getColor(R.color.line)));
        card.setPadding(dp(18), dp(16), dp(18), dp(18));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cp.topMargin = dp(12);
        card.setLayoutParams(cp);

        card.addView(text(getString(R.string.act_body), 16f,
                getColor(R.color.text_main), true));
        TextView body = text(data.description.isEmpty() ? "暂无活动说明" : data.description,
                13.5f, getColor(R.color.text_body), false);
        body.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(10);
        body.setLayoutParams(bp);
        card.addView(body);
        return card;
    }

    // ------------------------------------------------------------ 底部操作条

    private View buildBottomBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(Color.WHITE);
        bar.setPadding(dp(16), dp(10), dp(16), dp(14));
        bar.setElevation(dp(8));

        bottomBtn = new TextView(this);
        bottomBtn.setGravity(Gravity.CENTER);
        bottomBtn.setHeight(dp(50));
        bottomBtn.setTextSize(15f);
        bottomBtn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        bottomBtn.setText(R.string.act_apply);
        bar.addView(bottomBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(50)));

        // 直接贴到页面根容器底部：PageActivity 的根是 FrameLayout 之外，
        // 这里改用 window 级别的 overlay —— 简单起见挂到 content 的父容器上
        View root = findViewById(android.R.id.content);
        if (root instanceof android.view.ViewGroup) {
            ((android.view.ViewGroup) root).addView(bar, new android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM));
        }
        return bar;
    }

    /** 选身份 → 提交 */
    /**
     * 报名身份选择。
     *
     * ★ 这里的 CYCD 不是活动里的 roleId，而是金智那套「参与程度」代码：
     *   0=参与者 1=组织者 4=观众（对齐小顺 lib/utils/role_helper.dart）。
     *   以前传的是 activity.roleId（CYCDID），接口收到不认识的码，直接判失败。
     */
    private void askRole() {
        final String[] codes = {"0", "4", "1"};
        final String[] names = {"参与者", "观众", "组织者"};
        final int[] picked = {0};

        // ★ KbDialog 没有 setSingleChoiceItems，单选列表用 custom() 塞一个 RadioGroup。
        //   选项按钮由我们自己 addView，所以外观走 KbDialog 卡片，选中语义与原
        //   setSingleChoiceItems(names, 0, …) 一致：点条目只改 picked，不提交。
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);
        final int[] ids = new int[names.length];
        for (int i = 0; i < names.length; i++) {
            RadioButton rb = new RadioButton(this);
            ids[i] = View.generateViewId();
            rb.setId(ids[i]);
            rb.setText(names[i]);
            rb.setTextSize(14.5f);
            rb.setTextColor(getColor(R.color.text_main));
            rb.setPadding(0, dp(7), 0, dp(7));
            group.addView(rb, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        // 默认选中第一项「参与者」，对齐原 setSingleChoiceItems(names, 0, …) 的初始位置
        group.check(ids[0]);
        group.setOnCheckedChangeListener((g, checkedId) -> {
            for (int i = 0; i < ids.length; i++) {
                if (ids[i] == checkedId) {
                    picked[0] = i;
                    return;
                }
            }
        });

        // ★ 取消键传 null：KbDialog 的按钮点击是"先 dismiss 再跑回调"，null 即只关窗
        KbDialog.create(this)
                .icon(R.drawable.ic_user)
                .title(getString(R.string.act_role_title))
                .custom(group)
                .primary(getString(R.string.act_submit), v -> submit(codes[picked[0]]))
                .ghost(getString(R.string.cancel), null)
                .show();
    }

    private void submit(String cycd) {
        bottomBtn.setText(R.string.act_applying);
        bottomBtn.setEnabled(false);
        runBg(() -> {
            String err = null;
            try {
                api.applyActivity(data.id, cycd);
            } catch (CampusException e) {
                err = e.getMessage();
            } catch (Exception e) {
                err = e.getMessage() == null ? getString(R.string.load_failed) : e.getMessage();
            }
            final String error = err;
            ui.post(() -> {
                bottomBtn.setEnabled(true);
                if (error == null) {
                    toast(R.string.act_apply_ok);
                    load();
                } else {
                    bottomBtn.setText(R.string.act_apply);
                    toast(getString(R.string.act_apply_fail, error));
                }
            });
        });
    }

    private GradientDrawable makeRound(int color, int radius, int stroke) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(radius);
        if (stroke != 0) gd.setStroke(dp(1), stroke);
        return gd;
    }
}
