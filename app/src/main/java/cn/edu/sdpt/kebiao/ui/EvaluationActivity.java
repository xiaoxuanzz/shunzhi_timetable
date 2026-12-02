package cn.edu.sdpt.kebiao.ui;

import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import java.util.ArrayList;
import java.util.List;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.CampusException;
import cn.edu.sdpt.kebiao.data.CampusApi;
import cn.edu.sdpt.kebiao.data.Models;

/**
 * 综合测评：学期下拉 + 总分卡（总分 / 班级排名 / 专业排名）。
 *
 * <p>学期列表与成绩数据分两次请求：先拿可选学期，再按选中学期取统计。
 * 没有学期时直接给「暂无综测数据」，选了学期但没结果时给「未查询到该学期综测成绩」。
 */
public class EvaluationActivity extends PageActivity {

    private CampusApi api;
    private LinearLayout body;
    private final List<String[]> terms = new ArrayList<>();
    private int index = 0;
    private Models.Evaluation current;
    private boolean loading;

    @Override
    protected void onCreatePage(@Nullable Bundle state) {
        setPageTitle(R.string.eval_title);
        api = new CampusApi(this);

        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        add(body);

        showLoading(R.string.loading);
        loadTerms();
    }

    private void loadTerms() {
        runBg(() -> {
            String err = null;
            List<String[]> got = null;
            try {
                got = api.fetchEvaluationTerms();
            } catch (CampusException e) {
                err = e.getMessage();
            } catch (Exception e) {
                err = e.getMessage() == null ? getString(R.string.load_failed) : e.getMessage();
            }
            final List<String[]> data = got;
            final String error = err;
            ui.post(() -> {
                if (error != null && (data == null || data.isEmpty())) {
                    showError(friendly(error), this::loadTerms);
                    return;
                }
                terms.clear();
                if (data != null) terms.addAll(data);
                if (terms.isEmpty()) {
                    showEmpty(getString(R.string.eval_empty));
                    return;
                }
                index = 0;
                showContent();
                render();
                loadOne();
            });
        });
    }

    private void loadOne() {
        if (terms.isEmpty() || loading) return;
        loading = true;
        current = null;
        render();
        String[] t = terms.get(index);
        final String xn = t.length > 0 ? t[0] : "";
        final String xq = t.length > 1 ? t[1] : "";
        runBg(() -> {
            String err = null;
            Models.Evaluation got = null;
            try {
                got = api.fetchEvaluation(xn, xq);
            } catch (CampusException e) {
                err = e.getMessage();
            } catch (Exception e) {
                err = e.getMessage() == null ? getString(R.string.load_failed) : e.getMessage();
            }
            final Models.Evaluation e = got;
            final String error = err;
            ui.post(() -> {
                loading = false;
                current = e;
                lastError = error;
                render();
            });
        });
    }

    private String lastError;

    /** 底层异常文本 → 用户能看懂的提示（校园网/重试），见基类 netFriendly */
    private String friendly(String raw) {
        return netFriendly(raw);
    }

    // ------------------------------------------------------------ 渲染

    private void render() {
        body.removeAllViews();
        body.addView(selector());

        if (loading) {
            LinearLayout box = new LinearLayout(this);
            box.setGravity(Gravity.CENTER);
            box.setPadding(0, dp(60), 0, dp(20));
            android.widget.ProgressBar pb = new android.widget.ProgressBar(this);
            pb.setIndeterminate(true);
            if (pb.getIndeterminateDrawable() != null) pb.getIndeterminateDrawable().setTint(getColor(R.color.ev_purple));
            box.addView(pb, new LinearLayout.LayoutParams(dp(28), dp(28)));
            body.addView(box);
            return;
        }
        if (lastError != null && current == null) {
            body.addView(stateText(friendly(lastError), true));
            return;
        }
        if (current == null || current.empty()) {
            body.addView(stateText(getString(R.string.eval_none), false));
            return;
        }
        body.addView(scoreCard(current));
    }

    private View stateText(String msg, boolean retry) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(0, dp(60), 0, dp(24));
        TextView t = text(msg, 13.5f, getColor(R.color.text_muted), false);
        t.setGravity(Gravity.CENTER);
        box.addView(t);
        if (retry) {
            TextView btn = text(getString(R.string.retry), 13f, getColor(R.color.ev_purple), true);
            btn.setPadding(dp(18), dp(8), dp(18), dp(8));
            btn.setBackground(makeRound(Color.WHITE, dp(10), getColor(R.color.line)));
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            bp.topMargin = dp(12);
            btn.setLayoutParams(bp);
            btn.setOnClickListener(v -> loadOne());
            box.addView(btn);
        }
        return box;
    }

    /** 学期下拉：灰底胶囊，点击弹单选 */
    private View selector() {
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(makeRound(getColor(R.color.soft_grey), dp(22), 0));
        pill.setPadding(dp(7), dp(6), dp(13), dp(6));
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pill.setLayoutParams(pp);

        LinearLayout circle = new LinearLayout(this);
        circle.setGravity(Gravity.CENTER);
        circle.setBackground(makeRound(Color.WHITE, dp(16), 0));
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageResource(R.drawable.ic_event);
        iv.setColorFilter(getColor(R.color.ev_purple));
        circle.addView(iv, new LinearLayout.LayoutParams(dp(17), dp(17)));
        pill.addView(circle, new LinearLayout.LayoutParams(dp(32), dp(32)));

        String label = terms.isEmpty() ? getString(R.string.eval_pick) : terms.get(index)[2];
        TextView tv = text(label, 13f, getColor(R.color.text_main), true);
        // ★ 原来这里只有 WRAP_CONTENT，没有单行 / 省略 / 宽度上限。
        //   学期名来自 CPXN_DISPLAY + CPXQ_DISPLAY，实测值是「2026-2027学年 不分学期」
        //   这种 13 个全角字，13sp 粗体下约 175~190dp。
        //   胶囊内的固定件是：左 padding 7 + 圆标 32 + 间距 9 + 箭头 15 + 箭头左距 7 + 右 padding 13
        //   = 83dp，加上文字就是 258~273dp。body 可用宽在 360dp 屏上是 332dp，看着还有余量，
        //   但只要系统字体放大一档（1.15×→ 文字 200dp+）、或学期名长到 15 字
        //   （如「2026-2027学年第一学期」），总宽就冲破 332dp。
        //   冲破之后 LinearLayout 只给子 View AT_MOST，单行又没 ellipsize，
        //   多出来的字直接被硬裁掉 —— 文字贴在右边的展开箭头上，就是用户看到的「挤压」。
        //   这一处不是主因（主因见 rankCell 的注释），但同一个毛病留着就是隐患。
        // 改：限单行 + 尾部省略号 + 宽度上限（上限 = body 可用宽 减去上面那 83dp 固定件）。
        //   胶囊仍是 WRAP_CONTENT，短学期名还是一颗短胶囊，视觉不变；
        //   只有名字长到装不下时才收成省略号，箭头始终有它自己的 22dp 空间。
        // ★ 上限用「屏幕宽 - 28dp - 83dp」直接算，不读 body.getWidth()：
        //   首次 loadTerms 时 body 还没测量过，getWidth() 返回 0，上限会退成 72dp，
        //   首屏的学期名就被截成「2026-2…」。28dp 是 activity_page.xml 里
        //   container 的左右 padding（各 14dp），83dp 是胶囊内的固定件。
        int screenW = getResources().getDisplayMetrics().widthPixels;
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setMaxWidth(Math.max(dp(72), screenW - dp(28) - dp(83)));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tp.leftMargin = dp(9);
        tv.setLayoutParams(tp);
        pill.addView(tv);

        android.widget.ImageView arrow = new android.widget.ImageView(this);
        arrow.setImageResource(R.drawable.ic_chev_r);
        arrow.setRotation(90f);
        arrow.setColorFilter(getColor(R.color.text_dim));
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(dp(15), dp(15));
        ap.leftMargin = dp(7);
        arrow.setLayoutParams(ap);
        pill.addView(arrow);

        pill.setOnClickListener(v -> pickTerm());
        return pill;
    }

    private void pickTerm() {
        if (terms.size() <= 1) return;
        String[] labels = new String[terms.size()];
        for (int i = 0; i < terms.size(); i++) labels[i] = terms.get(i)[2];

        // ★ KbDialog 没有 setSingleChoiceItems，单选列表用 custom() 塞一个 RadioGroup。
        final RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);
        for (int i = 0; i < labels.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(labels[i]);
            rb.setTextSize(14.5f);
            rb.setTextColor(getColor(R.color.text_main));
            rb.setPadding(0, dp(7), 0, dp(7));
            rb.setChecked(i == index);
            group.addView(rb, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        // ★ 交互与原 setSingleChoiceItems 一致：点条目立刻关闭并切换学期，没有确认键；
        //   所以按钮区只留一个「取消」。
        final AlertDialog dlg = KbDialog.create(this)
                .icon(R.drawable.ic_help)
                .title(getString(R.string.eval_pick))
                .custom(group)
                .ghost(getString(R.string.cancel), null)
                .show();

        // ★ 选项是普通 View 不是 KbDialog 的按钮，所以没有"点击自动关窗"，
        //   这里自己 dismiss。★ 不用 holder 数组：先 show() 拿到 dlg，再挂监听，
        //   lambda 捕获的是初始化完成的 final 变量，比 holder 干净。
        for (int i = 0; i < labels.length; i++) {
            final int which = i;
            group.getChildAt(i).setOnClickListener(v -> {
                dlg.dismiss();
                if (which == index) return;
                index = which;
                loadOne();
            });
        }
    }

    /** 总分卡：总分 + 两个排名 */
    private View scoreCard(Models.Evaluation e) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = makeRound(Color.WHITE, dp(20), 0);
        card.setBackground(bg);
        card.setElevation(dp(3));
        card.setPadding(dp(22), dp(22), dp(22), dp(20));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cp.topMargin = dp(16);
        card.setLayoutParams(cp);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.TOP);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        left.setLayoutParams(lp);

        left.addView(text(getString(R.string.eval_total), 12.5f,
                getColor(R.color.text_muted), false));

        LinearLayout num = new LinearLayout(this);
        num.setOrientation(LinearLayout.HORIZONTAL);
        num.setGravity(Gravity.BOTTOM);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        np.topMargin = dp(6);
        num.setLayoutParams(np);

        TextView total = text(e.total.isEmpty() ? "--" : e.total, 38f,
                getColor(R.color.text_main), true);
        num.addView(total);
        TextView unit = text(getString(R.string.eval_point), 14f,
                getColor(R.color.text_muted), false);
        LinearLayout.LayoutParams up = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        up.leftMargin = dp(4);
        up.bottomMargin = dp(5);
        unit.setLayoutParams(up);
        num.addView(unit);
        left.addView(num);
        top.addView(left);

        String termLabel = terms.isEmpty() ? "" : terms.get(index)[2];
        TextView pill = text(termLabel, 11.5f, getColor(R.color.ev_purple), true);
        pill.setPadding(dp(10), dp(5), dp(10), dp(5));
        pill.setBackground(makeRound(getColor(R.color.ev_purple_bg), dp(16), 0));
        // ★ 这里和上面的学期胶囊是同一类毛病：top 是水平 LinearLayout，
        //   左边那块（「总分」+ 38sp 大号分数）带 weight=1 负责让位，右边这颗学期标签
        //   却是 WRAP_CONTENT。LinearLayout 的测量顺序是先测无 weight 的子 View ——
        //   于是标签按 11.5sp 的完整文字宽度占满，13 个全角字的学期名 ≈170dp（含 padding），
        //   窄屏（320dp 宽）上卡片内宽只剩 ≈248dp，留给分数的那 1 weight 就接近 0，
        //   「88.5」这种大号数字会被裁掉半个 —— 看起来同样是「字挤在一起」。
        // 改：标签自己也让一步 —— 限单行 + 尾部省略 + 宽度上限（卡片内宽 减去
        //   给左侧分数预留的 110dp），并加 8dp 左间距，保证再挤也不会贴住分数。
        //   学期名短时上限远大于实际宽度，WRAP_CONTENT 仍然生效，观感不变。
        //   卡片内宽 = 屏幕宽 - 28dp（activity_page.xml 的 container 左右 padding）
        //     - 44dp（本卡 padding 22+22）；这里同样不读 getWidth()，原因见 selector()。
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int cardInner = screenW - dp(28) - dp(44);
        pill.setSingleLine(true);
        pill.setEllipsize(TextUtils.TruncateAt.END);
        pill.setMaxWidth(Math.max(dp(96), cardInner - dp(110)));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = dp(8);
        pill.setLayoutParams(plp);
        top.addView(pill);
        card.addView(top);

        // 排名
        LinearLayout ranks = new LinearLayout(this);
        ranks.setOrientation(LinearLayout.HORIZONTAL);
        ranks.setBackground(makeRound(getColor(R.color.soft_grey), dp(16), 0));
        ranks.setPadding(dp(14), dp(14), dp(14), dp(14));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rp.topMargin = dp(18);
        ranks.setLayoutParams(rp);

        ranks.addView(rankCell(R.drawable.ic_class, getString(R.string.eval_class_rank),
                e.classRank, getColor(R.color.ev_purple), getColor(R.color.ev_purple_bg)));
        View line = new View(this);
        line.setBackgroundColor(getColor(R.color.line));
        // ★ 原来这根 1dp 分隔竖线是紧贴两边加的：左边 rankCell 的「班级」文字刚好顶到线，
        //   右边 rankCell 开头的 32dp 圆标直接压在线旁边 —— 零间距，视觉上就是
        //   「字和图标挤在一起」。给竖线自己加左右各 10dp 外边距最省事：
        //   两边内容同时被推开，而分隔线本身的 1dp 粗细、32dp 高度都不变，
        //   也不用去动 rankCell 内部已经正确的 weight 分配。
        LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(dp(1), dp(32));
        lineLp.leftMargin = dp(10);
        lineLp.rightMargin = dp(10);
        ranks.addView(line, lineLp);
        ranks.addView(rankCell(R.drawable.ic_school, getString(R.string.eval_major_rank),
                e.majorRank, getColor(R.color.ev_orange), 0xFFFDF0E0));
        card.addView(ranks);

        if (e.className != null && !e.className.isEmpty()) {
            TextView cls = text(e.className, 11f, getColor(R.color.text_dim), false);
            LinearLayout.LayoutParams cp2 = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            cp2.topMargin = dp(10);
            cls.setLayoutParams(cp2);
            card.addView(cls);
        }
        return card;
    }

    private View rankCell(int icon, String label, String value, int fg, int bg) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        // ★ 这里是整页挤压的主因：原来 rp 建好了却没人用 ——
        //   `LinearLayout.LayoutParams rp = new LayoutParams(0, WRAP_CONTENT, 1f);`
        //   建完之后既没 row.setLayoutParams(rp)，ranks.addView(rankCell(...)) 又是单参调用，
        //   于是 row 落到 LinearLayout.generateDefaultLayoutParams()（WRAP_CONTENT / WRAP_CONTENT），
        //   这个 weight=1 从来没生效过。
        //   后果不是「按内容宽度排」，而是更糟：row 以 WRAP_CONTENT 被父级用 AT_MOST 测量，
        //   而 row 内部那个 mid（宽 0 + weight=1）会把 AT_MOST 里剩下的空间全部吃满，
        //   于是**每一个 rankCell 都量成整行宽**（ranks 内宽 ~260dp）。
        //   两格 260 + 260 + 中间 1dp 竖线 = 521dp，远超 260dp 的容器宽；
        //   水平 LinearLayout 对无 weight 的子 View 只会按序摆放、不会缩小，
        //   于是第二格（专业排名）被推出右边界直接裁掉 ——
        //   留在画面上的就是「班级排名」文字顶到竖线、右边圆标压在线上、专业排名只剩半截，
        //   正是用户说的「文字图标挤压」。
        // 改：把 rp 真正挂到 row 上。width=0 + weight=1 让两格严格各占一半
        //   （竖线和它的 10dp 外边距先被扣掉），内容永远在界内，不会再越界被裁。
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        row.setLayoutParams(rp);

        LinearLayout box = new LinearLayout(this);
        box.setGravity(Gravity.CENTER);
        box.setBackground(makeRound(bg, dp(16), 0));
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(fg);
        box.addView(iv, new LinearLayout.LayoutParams(dp(16), dp(16)));
        row.addView(box, new LinearLayout.LayoutParams(dp(32), dp(32)));

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        mp.leftMargin = dp(9);
        mid.setLayoutParams(mp);
        // ★ 上面让 row 变成 1/2 等分之后，mid 拿到的就是一个「有确定上限」的宽（weight=1），
        //   但里面的两行文字仍然没设单行/省略：名次串要是出现「12/45（年级）」这种长文本，
        //   TextView 会竖向换行，把 32dp 高的圆标挤到中线以下、整格高度被撑歪。
        //   这里统一限单行 + 尾部省略，跟项目里 MainActivity / NoticeList 的做法一致。
        TextView rkLabel = text(label, 10.5f, getColor(R.color.text_muted), false);
        rkLabel.setSingleLine(true);
        rkLabel.setEllipsize(TextUtils.TruncateAt.END);
        mid.addView(rkLabel);
        TextView rkValue = text(value == null || value.isEmpty() ? "--" : value, 15f,
                getColor(R.color.text_main), true);
        rkValue.setSingleLine(true);
        rkValue.setEllipsize(TextUtils.TruncateAt.END);
        mid.addView(rkValue);
        row.addView(mid);
        return row;
    }

    private GradientDrawable makeRound(int color, int radius, int stroke) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(radius);
        if (stroke != 0) gd.setStroke(dp(1), stroke);
        return gd;
    }
}
