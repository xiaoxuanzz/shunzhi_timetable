package cn.edu.sdpt.kebiao.ui;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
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
 * 活动报名：搜索 + 筛选（近期热门 / 今日活动 / 日期）+ 分页列表。
 *
 * <p>数据来自智慧学工 xshdapp 的 queryStudentApplyAction。注意 xg 域名在校外
 * 连不上，所以这里对网络错误必须给出「校园网不可用」的可重试态，不能只转圈。
 */
public class ActivityListActivity extends PageActivity {

    private static final int PAGE_SIZE = 20;

    private CampusApi api;
    private LinearLayout listBox;
    private EditText search;
    private TextView chipHot, chipToday, chipDate;
    private TextView footMore;

    private final List<Models.Activity> items = new ArrayList<>();
    private int page = 1;
    private boolean loading, more, end;
    private String keyword = "";
    private int filter = 0;   // 0=近期热门 1=今日活动 2=日期筛选
    private String beginDate = "";   // yyyy-MM-dd，空表示不限
    private String endDate = "";

    @Override
    protected void onCreatePage(@Nullable Bundle state) {
        setPageTitle(R.string.act_title);
        setAction(R.string.act_records, v ->
                startActivity(new Intent(this, MyActivityActivity.class)));
        api = new CampusApi(this);

        add(buildSearchBar());
        add(buildFilters());

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        listBox.setLayoutParams(lp);
        add(listBox);

        showLoading(R.string.loading);
        reload();
        bindAutoLoad();
    }

    // ------------------------------------------------------------ 滚到底自动翻页

    /**
     * ★ 2026-11-25 新增：滚到底自动加载下一页。
     *
     * <p>之前全项目没有任何滚动监听，页脚那句「加载中…」永远不会变成真正在加载 ——
     * 用户滚到底就只能盯着它，看起来像卡死。现在两种触发方式都能用：
     * 滚到距底部 160dp 内自动翻页，或者点页脚文字手动翻页。
     *
     * <p>为什么留 160dp 余量而不是到底才触发：手指还在惯性滑动时就开始请求，
     * 等滑到真正的底部，数据往往已经到了，观感上就没有"等"。
     */
    private void bindAutoLoad() {
        androidx.core.widget.NestedScrollView sv = scrollView();
        if (sv == null) return;
        sv.setOnScrollChangeListener(
                (androidx.core.widget.NestedScrollView.OnScrollChangeListener) (v, sx, sy, oldSx, oldSy) -> {
                    View child = v.getChildAt(0);
                    if (child == null) return;
                    int viewBottom = v.getHeight() + sy;
                    int contentBottom = child.getBottom();
                    if (contentBottom - viewBottom > dp(160)) return;   // 还没接近底部
                    if (end || loading) return;
                    page++;
                    load(false);
                });
    }

    // ------------------------------------------------------------ 顶部控件

    private View buildSearchBar() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(makeRound(Color.WHITE, dp(14), getColor(R.color.line)));
        box.setPadding(dp(12), 0, dp(12), 0);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        box.setLayoutParams(bp);

        android.widget.ImageView icon = new android.widget.ImageView(this);
        icon.setImageResource(R.drawable.ic_search);
        icon.setColorFilter(getColor(R.color.text_dim));
        box.addView(icon, new LinearLayout.LayoutParams(dp(17), dp(17)));

        search = new EditText(this);
        search.setHint(R.string.act_search_hint);
        search.setHintTextColor(getColor(R.color.text_dim));
        search.setTextSize(13.5f);
        search.setTextColor(getColor(R.color.text_main));
        search.setBackground(null);
        search.setSingleLine(true);
        search.setPadding(dp(9), 0, 0, 0);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        search.setLayoutParams(sp);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                keyword = s.toString().trim();
                reloadDelayed();
            }
        });
        box.addView(search);
        return box;
    }

    private long lastType = 0L;
    private final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());

    /** 输入防抖 400ms，避免每敲一个字就发一次请求 */
    private void reloadDelayed() {
        lastType = System.currentTimeMillis();
        h.removeCallbacksAndMessages(null);
        h.postDelayed(() -> {
            if (System.currentTimeMillis() - lastType >= 380) reload();
        }, 400L);
    }

    private View buildFilters() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rp.topMargin = dp(10);
        rp.bottomMargin = dp(2);
        row.setLayoutParams(rp);

        chipHot = chip(R.string.act_hot);
        chipToday = chip(R.string.act_today);
        chipDate = chip(R.string.act_date);
        chipHot.setOnClickListener(v -> { filter = 0; beginDate = ""; endDate = ""; paintChips(); reload(); });
        // 「今日活动」直接把区间钉在今天 —— 官方 App 也是给 BEGINDATE=ENDDATE=今天。
        chipToday.setOnClickListener(v -> {
            filter = 1;
            String today = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
                    .format(new java.util.Date());
            beginDate = today;
            endDate = today;
            paintChips();
            reload();
        });
        chipDate.setOnClickListener(v -> pickDateRange());
        row.addView(chipHot);
        row.addView(chipToday);
        row.addView(chipDate);
        paintChips();
        return row;
    }

    /**
     * 日期筛选：先选开始日，再选结束日。
     *
     * <p>原来这个 chip 只是把 filter 置 2 然后 reload，BEGINDATE/ENDDATE 从头到尾没传过 ——
     * 点下去跟「近期热门」结果一模一样，用户反馈的「无法实现选择时间」就是这个。
     */
    private void pickDateRange() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        new android.app.DatePickerDialog(this, (view, y1, m1, d1) -> {
            final String b = String.format(java.util.Locale.CHINA, "%04d-%02d-%02d", y1, m1 + 1, d1);
            new android.app.DatePickerDialog(this, (v2, y2, m2, d2) -> {
                String e = String.format(java.util.Locale.CHINA, "%04d-%02d-%02d", y2, m2 + 1, d2);
                if (e.compareTo(b) < 0) e = b;   // 结束早于开始就退化成单日
                beginDate = b;
                endDate = e;
                filter = 2;
                paintChips();
                reload();
            }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH),
                    c.get(java.util.Calendar.DAY_OF_MONTH))
                    .show();
        }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH),
                c.get(java.util.Calendar.DAY_OF_MONTH)).show();
    }

    private TextView chip(int label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(12.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(14), dp(7), dp(14), dp(7));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        p.rightMargin = dp(8);
        tv.setLayoutParams(p);
        return tv;
    }

    private void paintChips() {
        TextView[] all = {chipHot, chipToday, chipDate};
        for (int i = 0; i < all.length; i++) {
            boolean on = i == filter;
            if (i == 2) {
                // 日期 chip 有选中区间时直接把区间写进标签，让用户看得见当前筛的是哪一段
                all[i].setText(beginDate.isEmpty()
                        ? getString(R.string.act_date)
                        : beginDate.substring(5) + "~" + endDate.substring(5));
            }
            all[i].setBackground(on
                    ? makeRound(Skin.brand(this), dp(18), 0)
                    : makeRound(Color.WHITE, dp(18), getColor(R.color.line)));
            all[i].setTextColor(on ? Color.WHITE : getColor(R.color.text_body));
            all[i].setTypeface(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    // ------------------------------------------------------------ 数据

    private void reload() {
        page = 1;
        end = false;
        more = false;
        load(true);
    }

    private void load(boolean first) {
        if (loading) return;
        loading = true;
        if (first) {
            items.clear();
            end = false;          // ★ 重新搜索/换筛选时要让分页重新打开，否则上次到底的 end 会卡住后面所有翻页
            showLoading(R.string.loading);
        } else if (footMore != null) {
            // 翻页时把页脚改成「加载中」，配合 render() 里的三态页脚
            footMore.setText(R.string.loading);
        }
        final int target = page;
        runBg(() -> {
            String err = null;
            List<Models.Activity> got = null;
            try {
                got = api.fetchActivities(target, PAGE_SIZE, keyword, beginDate, endDate);
            } catch (CampusException e) {
                err = e.getMessage();
            } catch (Exception e) {
                err = e.getMessage() == null ? getString(R.string.load_failed) : e.getMessage();
            }
            final List<Models.Activity> data = got;
            final String error = err;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;   // ★ 页面已关，别再动已销毁的 View
                loading = false;
                if (error != null && (data == null || data.isEmpty())) {
                    if (first) showError(friendly(error), this::reload);
                    else {
                        more = false;
                        // ★ 失败要把页码退回去，否则用户再点一次会跳过这一页
                        if (page > 1) page--;
                        if (footMore != null) footMore.setText(R.string.retry);
                    }
                    return;
                }
                List<Models.Activity> list = data == null ? new ArrayList<>() : data;
                if (list.size() < PAGE_SIZE) end = true;
                items.addAll(list);
                showContent();
                render();
                // ★ 翻页成功后若列表没变长（服务端重复返回同一页），直接把 end 打开，
                //   否则用户会一直点、一直「加载中」，永远出不来。
                if (!first && list.isEmpty()) end = true;
            });
        });
    }

    /** 底层异常文本 → 用户能看懂的提示（校园网/重试），见基类 netFriendly */
    private String friendly(String raw) {
        return netFriendly(raw);
    }

    // ------------------------------------------------------------ 渲染

    private void render() {
        listBox.removeAllViews();
        if (items.isEmpty()) {
            TextView empty = text(getString(R.string.act_empty), 13.5f,
                    getColor(R.color.text_muted), false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(56), 0, dp(20));
            listBox.addView(empty);
            return;
        }
        for (Models.Activity a : items) {
            listBox.addView(activityCard(a));
        }
        // ★ 页脚三种状态必须分清（2026-11-25 修）：
        //   以前这里无条件写「还没到底就显示 loading」，于是列表加载完、用户还没做任何操作时，
        //   底部就挂着一句「加载中…」。用户滚到底看见它，理所当然认为"卡住了/加载不出来"。
        //   实际上从来没有"自动加载下一页"这回事 —— 这个页脚只是加载下一页的按钮。
        //   现在：到底了显示「没有更多了」；还能翻页显示「点击加载更多」（明确是按钮）；
        //   正在翻页时才显示「加载中…」。
        footMore = text(end ? getString(R.string.act_no_more)
                        : (loading ? getString(R.string.loading) : getString(R.string.act_load_more)),
                12f, getColor(R.color.text_dim), false);
        footMore.setGravity(Gravity.CENTER);
        footMore.setPadding(0, dp(8), 0, dp(14));
        footMore.setOnClickListener(v -> {
            if (!end && !loading) { page++; load(false); }
        });
        listBox.addView(footMore);
    }

    private View activityCard(Models.Activity a) {
        View v = LayoutInflater.from(this).inflate(R.layout.item_activity, listBox, false);

        TextView level = v.findViewById(R.id.actLevel);
        boolean school = a.level.contains("校");
        boolean college = a.level.contains("院");
        level.setText(a.level.isEmpty() ? getString(R.string.act_level_other) : a.level);
        int fg = getColor(school ? R.color.lvl_school
                : college ? R.color.lvl_college : R.color.lvl_other);
        int bg = getColor(school ? R.color.lvl_school_bg
                : college ? R.color.lvl_college_bg : R.color.lvl_other_bg);
        level.setTextColor(fg);
        level.setBackground(makeRound(bg, dp(9), 0));

        TextView status = v.findViewById(R.id.actStatus);
        String st = a.applyStatus;
        if (st != null && !st.isEmpty()) {
            status.setVisibility(View.VISIBLE);
            int sfg, sbg;
            if (st.contains("通过")) { sfg = getColor(R.color.ok_fg); sbg = getColor(R.color.ok_bg); }
            else if (st.contains("驳回") || st.contains("未通过") || st.contains("失败")) {
                sfg = getColor(R.color.fail_fg); sbg = getColor(R.color.fail_bg);
            } else if (st.contains("审核") || st.contains("待")) {
                sfg = getColor(R.color.wait_fg); sbg = getColor(R.color.wait_bg);
            } else { sfg = getColor(R.color.idle_fg); sbg = getColor(R.color.idle_bg); }
            status.setText(st);
            status.setTextColor(sfg);
            status.setBackground(makeRound(sbg, dp(9), 0));
        }

        ((TextView) v.findViewById(R.id.actName)).setText(
                a.name.isEmpty() ? "--" : a.name);
        ((TextView) v.findViewById(R.id.actTime)).setText(joinTime(a));
        ((TextView) v.findViewById(R.id.actPlace)).setText(
                a.location.isEmpty() ? "" : "地点 · " + a.location);

        TextView capText = v.findViewById(R.id.actCapText);
        View fill = v.findViewById(R.id.actCapFill);
        int joined = a.joinedCount(), cap = a.capacityCount();
        if (cap > 0) {
            capText.setText(getString(R.string.act_capacity, joined) + "  ·  "
                    + getString(R.string.act_capacity_full, cap));
            final float ratio = Math.min(1f, joined / (float) cap);
            fill.setVisibility(View.VISIBLE);
            fill.post(() -> {
                View parent = (View) fill.getParent();
                int w = parent == null ? 0 : parent.getWidth();
                android.widget.FrameLayout.LayoutParams lp =
                        new android.widget.FrameLayout.LayoutParams(
                                Math.max(dp(4), Math.round(w * ratio)), dp(6));
                lp.gravity = Gravity.START;
                fill.setLayoutParams(lp);
            });
        } else {
            capText.setText(getString(R.string.act_capacity, joined) + "  ·  "
                    + getString(R.string.act_no_cap));
            fill.setVisibility(View.GONE);
        }

        TextView btn = v.findViewById(R.id.actBtn);
        if (a.applied()) {
            btn.setText(a.applyStatus);
            btn.setBackground(makeRound(getColor(R.color.idle_bg), dp(14), 0));
            btn.setTextColor(getColor(R.color.idle_fg));
            btn.setOnClickListener(x -> openDetail(a));
        } else if (!a.open) {
            btn.setText(R.string.act_closed);
            btn.setBackground(makeRound(getColor(R.color.idle_bg), dp(14), 0));
            btn.setTextColor(getColor(R.color.idle_fg));
            btn.setOnClickListener(x -> openDetail(a));
        } else {
            btn.setText(R.string.act_apply);
            btn.setBackground(makeRound(Skin.brand(this), dp(14), 0));
            btn.setTextColor(Color.WHITE);
            btn.setOnClickListener(x -> openDetail(a));
        }

        v.setOnClickListener(x -> openDetail(a));
        return v;
    }

    private String joinTime(Models.Activity a) {
        // 学工给的是「本周四 15:50」这种现成描述（HDKSSJ），优先用它；
        // 没有才退回报名起止时间（HDBMKSSJ/HDBMJSSJ，形如 2026-11-12 15:50:00）。
        if (a.timeText != null && !a.timeText.isEmpty()) return a.timeText;
        String s = a.startTime;
        if (s == null || s.isEmpty()) return "";
        if (s.length() > 16) s = s.substring(0, 16);
        String e = a.endTime;
        if (e != null && e.length() > 16) e = e.substring(0, 16);
        if (e != null && !e.isEmpty() && !e.equals(a.startTime)) {
            return s + " ~ " + (e.length() >= 16 ? e.substring(11, 16) : e);
        }
        return s;
    }

    private void openDetail(Models.Activity a) {
        Intent it = new Intent(this, ActivityDetailActivity.class);
        it.putExtra(ActivityDetailActivity.EXTRA_ID, a.id);
        it.putExtra(ActivityDetailActivity.EXTRA_NAME, a.name);
        startActivity(it);
    }

    private GradientDrawable makeRound(int color, int radius, int stroke) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(radius);
        if (stroke != 0) gd.setStroke(dp(1), stroke);
        return gd;
    }
}
