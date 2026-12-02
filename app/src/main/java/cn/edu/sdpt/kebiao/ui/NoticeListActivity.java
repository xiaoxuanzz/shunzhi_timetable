package cn.edu.sdpt.kebiao.ui;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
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
 * 学生公告：融合门户（eip）的公告列表，分页加载。
 *
 * <p>eip 走独立 SSO 落地，CampusApi 里已经处理了跳转链；这里只负责展示与重试。
 */
public class NoticeListActivity extends PageActivity {

    private static final int PAGE_SIZE = 15;

    private CampusApi api;
    private LinearLayout listBox;
    private TextView footView;
    private final List<Models.Notice> items = new ArrayList<>();
    private int page = 1;
    private boolean loading, end;

    @Override
    protected void onCreatePage(@Nullable Bundle state) {
        setPageTitle(R.string.notice_title);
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
            List<Models.Notice> got = null;
            try {
                got = api.fetchNotices(target, PAGE_SIZE);
            } catch (CampusException e) {
                err = e.getMessage();
            } catch (Exception e) {
                err = e.getMessage() == null ? getString(R.string.load_failed) : e.getMessage();
            }
            final List<Models.Notice> data = got;
            final String error = err;
            ui.post(() -> {
                loading = false;
                if (error != null && (data == null || data.isEmpty())) {
                    if (first) showError(friendly(error), this::reload);
                    else if (footView != null) footView.setText(R.string.retry);
                    return;
                }
                List<Models.Notice> list = data == null ? new ArrayList<>() : data;
                if (list.size() < PAGE_SIZE) end = true;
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
            TextView empty = text(getString(R.string.notice_empty), 13.5f,
                    getColor(R.color.text_muted), false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(56), 0, dp(20));
            listBox.addView(empty);
            return;
        }
        for (Models.Notice n : items) {
            listBox.addView(noticeCard(n));
        }
        footView = text(end ? "没有更多公告了" : getString(R.string.loading), 12f,
                getColor(R.color.text_dim), false);
        footView.setGravity(Gravity.CENTER);
        footView.setPadding(0, dp(10), 0, dp(16));
        footView.setOnClickListener(v -> {
            if (!end && !loading) { page++; load(false); }
        });
        listBox.addView(footView);
    }

    private View noticeCard(Models.Notice n) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeRound(Color.WHITE, dp(16), getColor(R.color.line)));
        card.setPadding(dp(15), dp(14), dp(15), dp(14));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cp.bottomMargin = dp(10);
        card.setLayoutParams(cp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView cat = text(n.category == null || n.category.isEmpty() ? "通知" : n.category,
                10.5f, Skin.brand(this), true);
        cat.setPadding(dp(8), dp(3), dp(8), dp(3));
        cat.setBackground(makeRound(Skin.brandSoft(this), dp(9), 0));
        row.addView(cat);

        View gap = new View(this);
        row.addView(gap, new LinearLayout.LayoutParams(0, 1, 1f));
        row.addView(text(n.date == null ? "" : n.date, 11f,
                getColor(R.color.text_dim), false));
        card.addView(row);

        TextView title = text(n.title == null || n.title.isEmpty() ? "--" : n.title,
                15f, getColor(R.color.text_main), true);
        title.setLineSpacing(dp(2), 1f);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tp.topMargin = dp(10);
        title.setLayoutParams(tp);
        card.addView(title);

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mp.topMargin = dp(9);
        meta.setLayoutParams(mp);

        if (n.department != null && !n.department.isEmpty()) {
            meta.addView(text(n.department, 11.5f, getColor(R.color.text_muted), false));
        }
        View gap2 = new View(this);
        meta.addView(gap2, new LinearLayout.LayoutParams(0, 1, 1f));
        if (n.views != null && !n.views.isEmpty()) {
            meta.addView(text(getString(R.string.notice_views, n.views), 11f,
                    getColor(R.color.text_dim), false));
        }
        card.addView(meta);

        card.setOnClickListener(v -> {
            Intent it = new Intent(this, NoticeDetailActivity.class);
            it.putExtra(NoticeDetailActivity.EXTRA_ID, n.id);
            it.putExtra(NoticeDetailActivity.EXTRA_TITLE, n.title);
            startActivity(it);
        });
        return card;
    }

    private GradientDrawable makeRound(int color, int radius, int stroke) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(radius);
        if (stroke != 0) gd.setStroke(dp(1), stroke);
        return gd;
    }
}
