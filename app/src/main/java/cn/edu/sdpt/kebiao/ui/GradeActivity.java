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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.CampusException;
import cn.edu.sdpt.kebiao.data.CampusApi;
import cn.edu.sdpt.kebiao.data.Models;
import cn.edu.sdpt.kebiao.core.Skin;

/**
 * 学业中心：成绩列表 / 成绩分析 / 教学计划 / 学业统计。
 *
 * <p>数据来自两份互不相干的接口，所以分两次拉、各自失败各自报错：
 * <ul>
 *   <li>成绩 —— ydjw 的 termGPA，一次返回全部学期，按学期分组</li>
 *   <li>教学计划 —— 教务处的 pyfa_query，翻页拉全量后按学期聚合</li>
 * </ul>
 * 切分段不重新联网，只有下拉式「重试」或首次进入才请求。
 */
public class GradeActivity extends PageActivity {

    private static final int TAB_LIST = 0, TAB_ANALYSIS = 1, TAB_PLAN = 2, TAB_STAT = 3;

    private final int[] tabIcons = {R.drawable.ic_list, R.drawable.ic_assessment,
            R.drawable.ic_school, R.drawable.ic_class};
    private final int[] tabLabels = {R.string.grade_tab_list, R.string.grade_tab_analysis,
            R.string.grade_tab_plan, R.string.grade_tab_stat};

    private LinearLayout tabBar, body;
    private int tab = TAB_LIST;

    private CampusApi api;
    private LinkedHashMap<String, List<Models.Grade>> grades;
    private List<Models.PlanCourse> plan = new ArrayList<>();
    private boolean gradesLoading, planLoading;
    private String gradesError, planError;
    private String currentTerm = "";

    @Override
    protected void onCreatePage(@Nullable Bundle state) {
        setPageTitle(R.string.grade_title);
        api = new CampusApi(this);

        tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackground(makeRound(Color.WHITE, dp(14), 0x00000000));
        tabBar.setPadding(dp(3), dp(3), dp(3), dp(3));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tabBar.setLayoutParams(bp);
        for (int i = 0; i < tabLabels.length; i++) {
            tabBar.addView(makeTab(i));
        }
        add(tabBar);

        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams bop = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bop.topMargin = dp(12);
        body.setLayoutParams(bop);
        add(body);

        showLoading(R.string.grade_loading);
        loadGrades();
    }

    // ------------------------------------------------------------ 分段控件

    private View makeTab(int index) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(0, dp(8), 0, dp(8));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        box.setLayoutParams(p);
        box.setTag(index);

        TextView label = new TextView(this);
        label.setText(tabLabels[index]);
        label.setTextSize(11.5f);
        label.setGravity(Gravity.CENTER);
        label.setTag("label");
        box.addView(label);

        box.setOnClickListener(v -> switchTab((Integer) v.getTag()));
        return box;
    }

    private void paintTabs() {
        for (int i = 0; i < tabBar.getChildCount(); i++) {
            LinearLayout box = (LinearLayout) tabBar.getChildAt(i);
            boolean on = i == tab;
            TextView label = box.findViewWithTag("label");
            box.setBackground(on ? makeRound(Skin.brand(this), dp(11), 0)
                    : null);
            label.setTextColor(on ? Color.WHITE : getColor(R.color.text_muted));
            label.setTypeface(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    private void switchTab(int index) {
        if (tab == index && isShowingContent()) return;
        tab = index;
        paintTabs();
        render();
    }

    // ------------------------------------------------------------ 加载

    private void loadGrades() {
        gradesLoading = true;
        gradesError = null;
        showLoading(R.string.grade_loading);
        runBg(() -> {
            String err = null;
            LinkedHashMap<String, List<Models.Grade>> data = null;
            try {
                data = api.fetchGrades();
            } catch (CampusException e) {
                err = e.getMessage();
            } catch (Exception e) {
                err = e.getMessage() == null ? "网络异常" : e.getMessage();
            }
            final LinkedHashMap<String, List<Models.Grade>> got = data;
            final String error = err;
            ui.post(() -> {
                gradesLoading = false;
                grades = got;
                gradesError = error;
                if (got != null && !got.isEmpty()) {
                    currentTerm = firstKey(got);
                }
                if (error != null && (got == null || got.isEmpty())) {
                    showError(friendly(error), this::loadGrades);
                } else {
                    showContent();
                    render();
                }
            });
        });
        if (plan == null || plan.isEmpty()) loadPlan();
    }

    private void loadPlan() {
        planLoading = true;
        planError = null;
        runBg(() -> {
            String err = null;
            List<Models.PlanCourse> data = null;
            try {
                data = api.fetchPlan();
            } catch (CampusException e) {
                err = e.getMessage();
            } catch (Exception e) {
                err = e.getMessage() == null ? "网络异常" : e.getMessage();
            }
            final List<Models.PlanCourse> got = data;
            final String error = err;
            ui.post(() -> {
                planLoading = false;
                plan = got == null ? new ArrayList<>() : got;
                planError = error;
                render();
            });
        });
    }

    private String friendly(String raw) {
        // 统一走基类的判定：网络类 + 会话类都收敛成「需要校园网」，
        // 否则学生看到的是 OkHttp 原文 / 「返回非 JSON」，会以为 App 坏了。
        return netFriendly(raw);
    }

    private String firstKey(Map<String, ?> map) {
        for (String k : map.keySet()) return k;
        return "";
    }

    // ------------------------------------------------------------ 渲染

    private void render() {
        // ⚠ 只清 body 是不够的：renderList/renderPlan/renderStat 里有些块是
        //   add(...) 加到 container 上的（学期 chip 条、底部统计、计划提示语），
        //   它们比 body 靠后，切页时不会被清掉 —— 典型表现是切到「成绩分析」
        //   底下还挂着教学计划那句「教学计划来自教务处…」。
        //   这里把 container 里除 tabBar 与 body 之外的全部移除。
        LinearLayout root = container();
        for (int i = root.getChildCount() - 1; i >= 0; i--) {
            View child = root.getChildAt(i);
            if (child == tabBar || child == body) continue;
            root.removeViewAt(i);
        }
        body.removeAllViews();
        switch (tab) {
            case TAB_LIST: renderList(); break;
            case TAB_ANALYSIS: renderAnalysis(); break;
            case TAB_PLAN: renderPlan(); break;
            default: renderStat(); break;
        }
    }

    // ---------- 成绩列表 ----------

    private void renderList() {
        if (gradesLoading && (grades == null || grades.isEmpty())) {
            addState(R.string.grade_loading, true, null);
            return;
        }
        if (gradesError != null && (grades == null || grades.isEmpty())) {
            addState(friendly(gradesError).length() > 0 ? friendly(gradesError) : "加载失败",
                    false, this::loadGrades);
            return;
        }
        if (grades == null || grades.isEmpty()) {
            // 接口成功、但 achievement 是空数组 —— 这是「本学期还没出成绩」，
            // 不是失败，所以不给「重试」按钮（点了也还是空，反而像坏掉了）。
            addState(R.string.grade_empty_newbie, false, null);
            return;
        }

        List<Models.Grade> list = currentGrades();
        View summary = LayoutInflater.from(this).inflate(R.layout.card_grade_summary, body, false);
        ((TextView) summary.findViewById(R.id.sumTerm)).setText(
                currentTerm.isEmpty() ? getString(R.string.grade_term_all) : termLabel(currentTerm));
        float gpaSum = 0f, creditSum = 0f;
        int gpaCount = 0;
        for (Models.Grade g : list) {
            if (g.gpaValue() >= 0) { gpaSum += g.gpaValue(); gpaCount++; }
            creditSum += g.creditValue();
        }
        float avg = gpaCount == 0 ? 0f : gpaSum / gpaCount;
        ((TextView) summary.findViewById(R.id.sumGpa)).setText(String.format("%.2f", avg));
        ((TextView) summary.findViewById(R.id.sumCredit)).setText(fmt1(creditSum));
        ((TextView) summary.findViewById(R.id.sumCount)).setText(String.valueOf(list.size()));
        body.addView(summary);

        // 学期切换
        if (grades.size() > 1) {
            LinearLayout chips = new LinearLayout(this);
            chips.setOrientation(LinearLayout.HORIZONTAL);
            android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            hp.topMargin = dp(12);
            hs.setLayoutParams(hp);
            chips.setOrientation(LinearLayout.HORIZONTAL);
            List<String> terms = new ArrayList<>(grades.keySet());
            for (String t : terms) {
                TextView chip = termChip(t);
                chips.addView(chip);
            }
            hs.addView(chips);
            add(hs);
        }

        for (Models.Grade g : list) {
            body.addView(gradeRow(g));
        }

        TextView foot = text(getString(R.string.grade_studied,
                list.size(), fmt1(creditSum)), 11.5f, getColor(R.color.text_dim), false);
        foot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        fp.topMargin = dp(8);
        fp.bottomMargin = dp(6);
        foot.setLayoutParams(fp);
        add(foot);
    }

    private TextView termChip(String term) {
        boolean on = term.equals(currentTerm);
        TextView tv = new TextView(this);
        tv.setText(termLabel(term));
        tv.setTextSize(12f);
        tv.setPadding(dp(12), dp(6), dp(12), dp(6));
        tv.setBackground(on ? makeRound(Skin.brand(this), dp(14), 0)
                : makeRound(Color.WHITE, dp(14), getColor(R.color.line)));
        tv.setTextColor(on ? Color.WHITE : getColor(R.color.text_muted));
        if (on) tv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.rightMargin = dp(8);
        tv.setLayoutParams(p);
        tv.setOnClickListener(v -> {
            currentTerm = term;
            render();
        });
        return tv;
    }

    private List<Models.Grade> currentGrades() {
        List<Models.Grade> list = grades.get(currentTerm);
        return list == null ? new ArrayList<>() : list;
    }

    private View gradeRow(Models.Grade g) {
        View v = LayoutInflater.from(this).inflate(R.layout.item_grade, body, false);
        TextView score = v.findViewById(R.id.gScore);
        TextView status = v.findViewById(R.id.gStatus);
        TextView nature = v.findViewById(R.id.gNature);

        String s = g.score.isEmpty() ? "--" : g.score;
        score.setText(s);
        boolean pass = g.passed();
        float sv = g.scoreValue();
        if (!pass) {
            score.setTextColor(getColor(R.color.fail_fg));
            score.setBackground(makeRound(getColor(R.color.fail_bg), dp(12), 0));
        } else if (sv >= 90) {
            score.setTextColor(Skin.todayText(this));
            score.setBackground(makeRound(Skin.todayBg(this), dp(12), 0));
        } else {
            score.setTextColor(Skin.brandDark(this));
            score.setBackground(makeRound(Skin.brandSoft(this), dp(12), 0));
        }

        ((TextView) v.findViewById(R.id.gName)).setText(
                g.name.isEmpty() ? "--" : g.name);
        nature.setText(g.nature.isEmpty() ? "课程" : g.nature);
        ((TextView) v.findViewById(R.id.gCredit)).setText(
                getString(R.string.grade_credit_unit, fmt1(g.creditValue())));
        status.setText(pass ? R.string.grade_pass : R.string.grade_fail);
        status.setTextColor(getColor(pass ? R.color.ok : R.color.err));

        View detail = v.findViewById(R.id.gDetail);
        ((TextView) v.findViewById(R.id.gGpa)).setText(
                g.gpaValue() < 0 ? "--" : String.format("%.2f", g.gpaValue()));
        ((TextView) v.findViewById(R.id.gType)).setText(
                g.type.isEmpty() ? "--" : g.type);
        ((TextView) v.findViewById(R.id.gExam)).setText(
                g.examType.isEmpty() ? (g.nature.isEmpty() ? "--" : g.nature) : g.examType);
        v.setOnClickListener(x -> detail.setVisibility(
                detail.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        return v;
    }

    /** 2024-2025-1 → 2024-2025 第 1 学期 */
    private String termLabel(String term) {
        String t = term == null ? "" : term.trim();
        String[] parts = t.split("-");
        if (parts.length >= 3) {
            String half = "1".equals(parts[2]) ? "第一学期" : "2".equals(parts[2]) ? "第二学期"
                    : "第 " + parts[2] + " 学期";
            return parts[0] + "-" + parts[1] + " " + half;
        }
        return t.isEmpty() ? getString(R.string.grade_term_all) : t;
    }

    // ---------- 成绩分析 ----------

    private void renderAnalysis() {
        if (grades == null || grades.isEmpty()) {
            addState(R.string.grade_analysis_empty, false, null);
            return;
        }
        List<Models.Grade> list = currentGrades();
        int excellent = 0, good = 0, mid = 0, low = 0;
        for (Models.Grade g : list) {
            float v = g.scoreValue();
            if (v < 0) { if (g.passed()) good++; else low++; continue; }
            if (v >= 90) excellent++;
            else if (v >= 80) good++;
            else if (v >= 60) mid++;
            else low++;
        }
        int total = Math.max(1, list.size());

        body.addView(sectionTitle(getString(R.string.grade_dist), termLabel(currentTerm)));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeRound(Color.WHITE, dp(18), getColor(R.color.line)));
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cp.topMargin = dp(10);
        card.setLayoutParams(cp);

        // 横向堆积条
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackground(makeRound(getColor(R.color.grid_head_bg), dp(6), 0));
        LinearLayout.LayoutParams barp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(12));
        bar.setLayoutParams(barp);
        int[] counts = {excellent, good, mid, low};
        int[] cols = {0xFF2E86AB, 0xFF88C4B4, 0xFFF0B67F, 0xFF1F6A88};
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] == 0) continue;
            View seg = new View(this);
            seg.setBackground(makeRound(cols[i], i == 0 ? dp(6) : dp(2), 0));
            bar.addView(seg, new LinearLayout.LayoutParams(0, dp(12), counts[i]));
        }
        card.addView(bar);

        String[] names = {getString(R.string.grade_excellent), getString(R.string.grade_good),
                getString(R.string.grade_mid), getString(R.string.grade_low)};
        String[] ranges = {"≥90", "80–89", "60–79", "<60"};
        for (int i = 0; i < 4; i++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rp.topMargin = dp(11);
            row.setLayoutParams(rp);

            View dot = new View(this);
            dot.setBackground(makeRound(cols[i], dp(4), 0));
            row.addView(dot, new LinearLayout.LayoutParams(dp(8), dp(8)));

            TextView name = text(names[i], 13f, getColor(R.color.text_main), false);
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            np.leftMargin = dp(8);
            name.setLayoutParams(np);
            row.addView(name);

            TextView range = text(ranges[i], 11.5f, getColor(R.color.text_dim), false);
            LinearLayout.LayoutParams gpp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            gpp.rightMargin = dp(10);
            range.setLayoutParams(gpp);
            row.addView(range);

            TextView cnt = text(counts[i] + " 门 · " + Math.round(counts[i] * 100f / total) + "%",
                    12.5f, getColor(R.color.text_body), true);
            row.addView(cnt);
            card.addView(row);
        }
        body.addView(card);

        // GPA 趋势
        body.addView(sectionTitle(getString(R.string.grade_trend),
                getString(R.string.grade_trend_sub)));

        LinearLayout trend = new LinearLayout(this);
        trend.setOrientation(LinearLayout.VERTICAL);
        trend.setBackground(makeRound(Color.WHITE, dp(18), getColor(R.color.line)));
        trend.setPadding(dp(16), dp(16), dp(16), dp(14));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tp.topMargin = dp(10);
        trend.setLayoutParams(tp);

        List<String> terms = new ArrayList<>(grades.keySet());
        float max = 0f;
        List<Float> avgs = new ArrayList<>();
        for (String t : terms) {
            List<Models.Grade> gs = grades.get(t);
            float sum = 0f; int n = 0;
            for (Models.Grade g : gs) {
                if (g.gpaValue() >= 0) { sum += g.gpaValue(); n++; }
            }
            float a = n == 0 ? 0f : sum / n;
            avgs.add(a);
            if (a > max) max = a;
        }
        if (max <= 0) max = 4f;

        LinearLayout cols2 = new LinearLayout(this);
        cols2.setOrientation(LinearLayout.HORIZONTAL);
        cols2.setGravity(Gravity.BOTTOM);
        cols2.setMinimumHeight(dp(120));
        for (int i = 0; i < terms.size(); i++) {
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
            LinearLayout.LayoutParams cop = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            cop.leftMargin = dp(4);
            cop.rightMargin = dp(4);
            col.setLayoutParams(cop);

            TextView value = text(String.format("%.2f", avgs.get(i)), 11f,
                    Skin.brandDark(this), true);
            col.addView(value);

            View barV = new View(this);
            int h = Math.max(dp(6), Math.round(dp(92) * (avgs.get(i) / max)));
            GradientDrawable gd = new GradientDrawable(
                    GradientDrawable.Orientation.BOTTOM_TOP,
                    new int[]{Skin.brand(this), Skin.headerEnd(this)});
            gd.setCornerRadius(dp(6));
            barV.setBackground(gd);
            LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(dp(22), h);
            vp.topMargin = dp(4);
            barV.setLayoutParams(vp);
            col.addView(barV);

            TextView name = text(shortTerm(terms.get(i)), 9.5f, getColor(R.color.text_dim), false);
            LinearLayout.LayoutParams namep = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            namep.topMargin = dp(6);
            name.setLayoutParams(namep);
            col.addView(name);

            cols2.addView(col);
        }
        trend.addView(cols2);
        body.addView(trend);

        TextView hint = text(getString(R.string.grade_dist_hint), 11f,
                getColor(R.color.text_dim), false);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hp.topMargin = dp(10);
        hint.setLayoutParams(hp);
        add(hint);
    }

    /** 2024-2025-1 → 24/25-1 */
    private String shortTerm(String term) {
        String[] p = term == null ? new String[0] : term.split("-");
        if (p.length >= 3) {
            String a = p[0].length() >= 4 ? p[0].substring(2) : p[0];
            String b = p[1].length() >= 4 ? p[1].substring(2) : p[1];
            return a + "/" + b + "-" + p[2];
        }
        return term == null ? "" : term;
    }

    // ---------- 教学计划 ----------

    private void renderPlan() {
        if (planLoading && plan.isEmpty()) {
            addState(R.string.loading, true, null);
            return;
        }
        if (plan.isEmpty()) {
            addState(planError != null ? friendly(planError) : getString(R.string.grade_plan_empty),
                    false, this::loadPlan);
            return;
        }
        // 按学期分组
        LinkedHashMap<String, List<Models.PlanCourse>> byTerm = new LinkedHashMap<>();
        float totalCredit = 0f;
        int majorCount = 0, examCount = 0;
        for (Models.PlanCourse c : plan) {
            String t = c.term == null || c.term.isEmpty() ? "未标注学期" : c.term;
            List<Models.PlanCourse> l = byTerm.get(t);
            if (l == null) { l = new ArrayList<>(); byTerm.put(t, l); }
            l.add(c);
            totalCredit += parse(c.credit);
            if (c.type != null && (c.type.contains("必修") || c.type.contains("专业"))) majorCount++;
            if (c.exam != null && c.exam.contains("考试")) examCount++;
        }

        View summary = LayoutInflater.from(this).inflate(R.layout.card_grade_summary, body, false);
        ((TextView) summary.findViewById(R.id.sumTitle)).setText(R.string.grade_tab_plan);
        ((TextView) summary.findViewById(R.id.sumTerm)).setText(
                getString(R.string.grade_plan_terms, byTerm.size(), plan.size()));
        TextView sumGpa = summary.findViewById(R.id.sumGpa);
        sumGpa.setText(fmt1(totalCredit));
        // 三格数字必须同字号，否则 26sp 的那格会把整行撑高、
        // 下面 11.5sp 的标签被顶到不同基线上（截图里「学期学分」明显低一截）。
        sumGpa.setTextSize(20f);
        ((TextView) summary.findViewById(R.id.sumGpaLabel)).setText(R.string.grade_plan_credit);
        ((TextView) summary.findViewById(R.id.sumCredit)).setText(String.valueOf(majorCount));
        ((TextView) summary.findViewById(R.id.sumCreditLabel)).setText(R.string.grade_plan_major);
        ((TextView) summary.findViewById(R.id.sumCount)).setText(String.valueOf(examCount));
        ((TextView) summary.findViewById(R.id.sumCountLabel)).setText(R.string.grade_plan_exam);
        ((TextView) summary.findViewById(R.id.sumGpa)).setTextSize(20f);
        body.addView(summary);

        TextView hint = text(getString(R.string.grade_plan_hint), 11f,
                getColor(R.color.text_dim), false);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hp.topMargin = dp(10);
        hint.setLayoutParams(hp);
        add(hint);

        for (Map.Entry<String, List<Models.PlanCourse>> e : byTerm.entrySet()) {
            body.addView(sectionTitle(e.getKey(),
                    e.getValue().size() + " 门"));
            for (Models.PlanCourse c : e.getValue()) {
                body.addView(planRow(c));
            }
        }
    }

    private View planRow(Models.PlanCourse c) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(makeRound(Color.WHITE, dp(14), getColor(R.color.line)));
        row.setPadding(dp(13), dp(12), dp(13), dp(12));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rp.bottomMargin = dp(9);
        row.setLayoutParams(rp);

        View bar = new View(this);
        boolean required = c.type != null
                && (c.type.contains("必修") || c.type.contains("专业"));
        bar.setBackground(makeRound((required ? Skin.brand(this) : getColor(R.color.line)),
                dp(2), 0));
        LinearLayout.LayoutParams barp = new LinearLayout.LayoutParams(dp(3), dp(30));
        barp.rightMargin = dp(11);
        row.addView(bar, barp);

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        mid.setLayoutParams(mp);

        TextView name = text(c.name.isEmpty() ? "--" : c.name, 14f,
                getColor(R.color.text_main), true);
        mid.addView(name);

        StringBuilder sub = new StringBuilder();
        if (!c.code.isEmpty()) sub.append(c.code);
        if (!c.type.isEmpty()) {
            if (sub.length() > 0) sub.append(" · ");
            sub.append(c.type);
        }
        if (!c.hours.isEmpty()) {
            if (sub.length() > 0) sub.append(" · ");
            sub.append(c.hours).append(" 学时");
        }
        TextView meta = text(sub.toString(), 11.5f, getColor(R.color.text_muted), false);
        LinearLayout.LayoutParams metap = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        metap.topMargin = dp(3);
        meta.setLayoutParams(metap);
        mid.addView(meta);
        row.addView(mid);

        TextView credit = text(fmt1(parse(c.credit)) + "\n学分", 12f,
                Skin.brandDark(this), true);
        credit.setGravity(Gravity.CENTER);
        row.addView(credit);
        return row;
    }

    // ---------- 学业统计 ----------

    private void renderStat() {
        if (plan.isEmpty()) {
            addState(planError != null ? friendly(planError) : getString(R.string.grade_stat_empty),
                    false, this::loadPlan);
            TextView hint = text(getString(R.string.grade_stat_hint), 11.5f,
                    getColor(R.color.text_dim), false);
            hint.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            hp.topMargin = dp(4);
            hint.setLayoutParams(hp);
            add(hint);
            return;
        }

        // 各学期学分
        LinkedHashMap<String, Float> creditByTerm = new LinkedHashMap<>();
        LinkedHashMap<String, Integer> countByType = new LinkedHashMap<>();
        LinkedHashMap<String, Integer> countByExam = new LinkedHashMap<>();
        float maxCredit = 0f;
        for (Models.PlanCourse c : plan) {
            String t = c.term == null || c.term.isEmpty() ? "未标注" : c.term;
            float v = parse(c.credit);
            Float old = creditByTerm.get(t);
            creditByTerm.put(t, (old == null ? 0f : old) + v);
            if (creditByTerm.get(t) > maxCredit) maxCredit = creditByTerm.get(t);
            String type = c.type == null || c.type.isEmpty() ? "未分类" : c.type;
            Integer c1 = countByType.get(type);
            countByType.put(type, c1 == null ? 1 : c1 + 1);
            String exam = c.exam == null || c.exam.isEmpty() ? "未标注" : c.exam;
            Integer c2 = countByExam.get(exam);
            countByExam.put(exam, c2 == null ? 1 : c2 + 1);
        }

        body.addView(sectionTitle(getString(R.string.grade_stat_term),
                creditByTerm.size() + " 个学期"));
        LinearLayout barCard = new LinearLayout(this);
        barCard.setOrientation(LinearLayout.VERTICAL);
        barCard.setBackground(makeRound(Color.WHITE, dp(18), getColor(R.color.line)));
        barCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cp.topMargin = dp(10);
        barCard.setLayoutParams(cp);
        for (Map.Entry<String, Float> e : creditByTerm.entrySet()) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rp.topMargin = dp(9);
            row.setLayoutParams(rp);

            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            TextView name = text(e.getKey(), 12f, getColor(R.color.text_body), false);
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            name.setLayoutParams(np);
            head.addView(name);
            head.addView(text(fmt1(e.getValue()) + " 学分", 12f,
                    Skin.brandDark(this), true));
            row.addView(head);

            View track = new View(this);
            track.setBackground(makeRound(getColor(R.color.grid_head_bg), dp(4), 0));
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(7));
            tp.topMargin = dp(5);
            track.setLayoutParams(tp);
            row.addView(track);

            View fill = new View(this);
            GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[]{Skin.brand(this), Skin.headerEnd(this)});
            gd.setCornerRadius(dp(4));
            fill.setBackground(gd);
            float ratio = maxCredit <= 0 ? 0 : e.getValue() / maxCredit;
            LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(0, dp(7));
            fp.weight = Math.max(0.02f, ratio);
            // 用两层叠放实现百分比宽度
            LinearLayout barRow = new LinearLayout(this);
            barRow.setOrientation(LinearLayout.HORIZONTAL);
            barRow.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(7)));
            barRow.addView(fill, fp);
            View rest = new View(this);
            LinearLayout.LayoutParams restp = new LinearLayout.LayoutParams(0, dp(7));
            restp.weight = Math.max(0.02f, 1f - ratio);
            barRow.addView(rest, restp);
            LinearLayout.LayoutParams brp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            brp.topMargin = -dp(7);
            barRow.setLayoutParams(brp);
            row.addView(barRow);

            barCard.addView(row);
        }
        body.addView(barCard);

        body.addView(sectionTitle(getString(R.string.grade_stat_type), plan.size() + " 门"));
        body.addView(distCard(countByType, 0xFF2E86AB));
        body.addView(sectionTitle(getString(R.string.grade_stat_exam), ""));
        body.addView(distCard(countByExam, 0xFFC97B4A));
    }

    private View distCard(LinkedHashMap<String, Integer> map, int color) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeRound(Color.WHITE, dp(18), getColor(R.color.line)));
        card.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cp.topMargin = dp(10);
        card.setLayoutParams(cp);
        int total = 0;
        for (Integer v : map.values()) total += v;
        for (Map.Entry<String, Integer> e : map.entrySet()) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(9), 0, dp(9));

            View dot = new View(this);
            dot.setBackground(makeRound(color, dp(4), 0));
            row.addView(dot, new LinearLayout.LayoutParams(dp(8), dp(8)));

            TextView name = text(e.getKey(), 13f, getColor(R.color.text_main), false);
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            np.leftMargin = dp(9);
            name.setLayoutParams(np);
            row.addView(name);

            int pct = total == 0 ? 0 : Math.round(e.getValue() * 100f / total);
            row.addView(text(e.getValue() + " 门 · " + pct + "%", 12f,
                    getColor(R.color.text_muted), false));
            card.addView(row);
        }
        return card;
    }

    // ------------------------------------------------------------ 小工具

    private TextView sectionTitle(String title, String sub) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rp.topMargin = dp(16);
        row.setLayoutParams(rp);
        TextView t = text(title, 15f, getColor(R.color.text_main), true);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        t.setLayoutParams(tp);
        row.addView(t);
        if (sub != null && !sub.isEmpty()) {
            row.addView(text(sub, 11.5f, getColor(R.color.text_dim), false));
        }
        body.addView(row);
        return text("", 1f, Color.TRANSPARENT, false);
    }

    private void addState(int msgRes, boolean loading, Runnable retry) {
        addState(getString(msgRes), loading, retry);
    }

    private void addState(String msg, boolean loading, Runnable retry) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(0, dp(48), 0, dp(24));

        if (loading) {
            android.widget.ProgressBar pb = new android.widget.ProgressBar(this);
            pb.setIndeterminate(true);
            if (pb.getIndeterminateDrawable() != null) pb.getIndeterminateDrawable().setTint(Skin.brand(this));
            box.addView(pb, new LinearLayout.LayoutParams(dp(28), dp(28)));
        }

        TextView t = text(msg, 13.5f, getColor(R.color.text_muted), false);
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tp.topMargin = dp(12);
        t.setLayoutParams(tp);
        box.addView(t);

        if (retry != null) {
            TextView btn = text(getString(R.string.retry), 13f, Skin.brand(this), true);
            btn.setPadding(dp(18), dp(8), dp(18), dp(8));
            btn.setBackground(makeRound(Color.WHITE, dp(10), getColor(R.color.line)));
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            bp.topMargin = dp(12);
            btn.setLayoutParams(bp);
            btn.setOnClickListener(v -> retry.run());
            box.addView(btn);
        }
        body.addView(box);
    }

    private GradientDrawable makeRound(int color, int radius, int stroke) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(radius);
        if (stroke != 0) {
            gd.setStroke(dp(1), stroke);
        }
        return gd;
    }

    private float parse(String s) {
        if (s == null || s.trim().isEmpty()) return 0f;
        try {
            return Float.parseFloat(s.trim());
        } catch (Exception e) {
            return 0f;
        }
    }

    private String fmt1(float v) {
        if (Math.abs(v - Math.round(v)) < 0.05f) return String.valueOf(Math.round(v));
        return String.format("%.1f", v);
    }
}
