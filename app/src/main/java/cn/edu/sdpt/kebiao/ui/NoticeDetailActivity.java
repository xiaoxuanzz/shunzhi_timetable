package cn.edu.sdpt.kebiao.ui;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.CampusException;
import cn.edu.sdpt.kebiao.data.CampusApi;
import cn.edu.sdpt.kebiao.data.Models;
import cn.edu.sdpt.kebiao.core.Skin;

/**
 * 公告详情：标题头 + 正文卡。
 *
 * <p>正文是门户返回的 HTML，这里做最小化清洗（去标签、解实体、压缩空行），
 * 不做富文本渲染 —— 学校公告多是纯段落，清洗后读起来更干净。
 */
public class NoticeDetailActivity extends PageActivity {

    public static final String EXTRA_ID = "notice_id";
    public static final String EXTRA_TITLE = "notice_title";

    private CampusApi api;
    private String id;

    @Override
    protected void onCreatePage(@Nullable Bundle state) {
        id = getIntent().getStringExtra(EXTRA_ID);
        String title = getIntent().getStringExtra(EXTRA_TITLE);
        setPageTitle(R.string.notice_detail);
        api = new CampusApi(this);
        showLoading(R.string.loading);
        load(title);
    }

    private void load(String fallbackTitle) {
        if (id == null || id.isEmpty()) {
            showError(getString(R.string.load_failed), null);
            return;
        }
        runBg(() -> {
            String err = null;
            Models.Notice got = null;
            try {
                got = api.fetchNoticeDetail(id);
            } catch (CampusException e) {
                err = e.getMessage();
            } catch (Exception e) {
                err = e.getMessage() == null ? getString(R.string.load_failed) : e.getMessage();
            }
            final Models.Notice n = got;
            final String error = err;
            ui.post(() -> {
                if (n == null) {
                    showError(friendly(error), () -> load(fallbackTitle));
                    return;
                }
                if (n.title.isEmpty() && fallbackTitle != null) n.title = fallbackTitle;
                showContent();
                render(n);
            });
        });
    }

    private String friendly(String raw) {
        // 统一走基类的判定：网络类 + 会话类都收敛成「需要校园网」，
        // 否则学生看到的是 OkHttp 原文 / 「返回非 JSON」，会以为 App 坏了。
        return netFriendly(raw);
    }

    private void render(Models.Notice n) {
        clearContent();

        TextView cat = text(n.category.isEmpty() ? "通知" : n.category, 11f,
                Skin.brand(this), true);
        cat.setPadding(dp(9), dp(3), dp(9), dp(3));
        cat.setBackground(makeRound(Skin.brandSoft(this), dp(9), 0));
        add(cat);

        TextView title = text(n.title.isEmpty() ? "--" : n.title, 21f,
                getColor(R.color.text_main), true);
        title.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tp.topMargin = dp(12);
        title.setLayoutParams(tp);
        add(title);

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        meta.setPadding(0, dp(10), 0, dp(12));
        if (!n.department.isEmpty()) meta.addView(text(n.department, 11.5f,
                getColor(R.color.text_muted), false));
        View g = new View(this);
        meta.addView(g, new LinearLayout.LayoutParams(dp(12), 1));
        if (!n.date.isEmpty()) meta.addView(text(n.date, 11.5f,
                getColor(R.color.text_muted), false));
        if (!n.views.isEmpty()) {
            View g2 = new View(this);
            meta.addView(g2, new LinearLayout.LayoutParams(dp(12), 1));
            meta.addView(text(getString(R.string.notice_views, n.views), 11.5f,
                    getColor(R.color.text_muted), false));
        }
        add(meta);

        View line = new View(this);
        line.setBackgroundColor(getColor(R.color.divider_soft));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        lp.bottomMargin = dp(12);
        line.setLayoutParams(lp);
        add(line);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeRound(Color.WHITE, dp(16), getColor(R.color.line)));
        card.setPadding(dp(16), dp(16), dp(16), dp(18));

        boolean hasBody = n.content != null && !n.content.trim().isEmpty()
                && !"无内容".equals(n.content.trim());
        TextView body = text(hasBody ? clean(n.content)
                : getString(R.string.notice_body_missing), 14f,
                getColor(hasBody ? R.color.text_body : R.color.text_muted), false);
        body.setLineSpacing(dp(5), 1f);
        card.addView(body);
        add(card);

        if (!n.attachments.isEmpty()) renderAttachments(n);
    }

    /**
     * 附件区。学校公示类公告几乎都把正文放在 PDF 里，接口的 content 直接是「无内容」，
     * 所以附件不是可选项 —— 没有它这两屏就是空白。
     */
    private void renderAttachments(Models.Notice n) {
        TextView head = text(getString(R.string.notice_attachments), 15f,
                getColor(R.color.text_main), true);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hp.topMargin = dp(18);
        hp.bottomMargin = dp(10);
        head.setLayoutParams(hp);
        add(head);

        for (Models.Attachment at : n.attachments) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(13), dp(14), dp(13));
            row.setBackground(makeRound(Color.WHITE, dp(14), getColor(R.color.line)));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rp.bottomMargin = dp(10);
            row.setLayoutParams(rp);

            android.widget.ImageView ic = new android.widget.ImageView(this);
            ic.setImageResource(R.drawable.ic_file);
            ic.setColorFilter(Skin.brand(this));
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(20), dp(20));
            ip.rightMargin = dp(12);
            row.addView(ic, ip);

            LinearLayout mid = new LinearLayout(this);
            mid.setOrientation(LinearLayout.VERTICAL);
            row.addView(mid, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView name = text(at.name.isEmpty() ? "附件" : at.name, 13.5f,
                    getColor(R.color.text_main), false);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            mid.addView(name);

            StringBuilder sub = new StringBuilder(at.typeText());
            String size = at.sizeText();
            if (!size.isEmpty()) sub.append(" · ").append(size);
            TextView meta = text(sub.toString(), 11f, getColor(R.color.text_dim), false);
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            mp.topMargin = dp(3);
            meta.setLayoutParams(mp);
            mid.addView(meta);

            android.widget.ImageView arrow = new android.widget.ImageView(this);
            arrow.setImageResource(R.drawable.ic_chev_r);
            arrow.setColorFilter(getColor(R.color.text_dim));
            row.addView(arrow, new LinearLayout.LayoutParams(dp(18), dp(18)));

            row.setOnClickListener(v -> downloadAttachment(at));
            add(row);
        }
    }

    private void downloadAttachment(Models.Attachment at) {
        toast(getString(R.string.notice_downloading));
        runBg(() -> {
            String err = null;
            java.io.File got = null;
            try {
                got = api.downloadAttachment(at);
            } catch (Exception e) {
                err = e.getMessage() == null ? getString(R.string.notice_download_fail) : e.getMessage();
            }
            final java.io.File f = got;
            final String error = err;
            ui.post(() -> {
                if (f == null) {
                    toast(error);
                    return;
                }
                openFile(f, at.type);
            });
        });
    }

    private void openFile(java.io.File f, String type) {
        String mime = "application/octet-stream";
        String t = type == null ? "" : type.toLowerCase(java.util.Locale.ROOT);
        if ("pdf".equals(t)) mime = "application/pdf";
        else if ("doc".equals(t) || "docx".equals(t)) mime = "application/msword";
        else if ("xls".equals(t) || "xlsx".equals(t)) mime = "application/vnd.ms-excel";
        else if ("ppt".equals(t) || "pptx".equals(t)) mime = "application/vnd.ms-powerpoint";
        else if ("zip".equals(t)) mime = "application/zip";
        else if ("jpg".equals(t) || "jpeg".equals(t)) mime = "image/jpeg";
        else if ("png".equals(t)) mime = "image/png";
        else if ("txt".equals(t)) mime = "text/plain";
        try {
            android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(
                    this, getPackageName() + ".fileprovider", f);
            android.content.Intent it = new android.content.Intent(android.content.Intent.ACTION_VIEW);
            it.setDataAndType(uri, mime);
            it.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(it);
        } catch (Exception e) {
            toast(getString(R.string.notice_no_viewer));
        }
    }

    /** 去标签 + 解实体 + 压缩空行 */
    private String clean(String html) {
        if (html == null || html.trim().isEmpty()) return "暂无正文内容";
        String s = html;
        s = s.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", "");
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)</p>", "\n\n");
        s = s.replaceAll("(?i)</div>", "\n");
        s = s.replaceAll("(?i)<li[^>]*>", "· ");
        s = s.replaceAll("<[^>]+>", "");
        s = s.replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&ldquo;", "“")
                .replace("&rdquo;", "”")
                .replace("&mdash;", "—");
        s = s.replaceAll("[ \\t\\x0B\\f\\r]+", " ");
        s = s.replaceAll("\\n{3,}", "\n\n");
        return s.trim();
    }

    private GradientDrawable makeRound(int color, int radius, int stroke) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(radius);
        if (stroke != 0) gd.setStroke(dp(1), stroke);
        return gd;
    }
}
