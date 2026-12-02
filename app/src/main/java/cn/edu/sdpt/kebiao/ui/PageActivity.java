package cn.edu.sdpt.kebiao.ui;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.widget.NestedScrollView;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.Skin;

/**
 * 内页骨架：统一返回栏 + 可滚动内容区 + 居中状态位（加载 / 错误 / 空）。
 *
 * <p>所有新加的业务页（学业中心、活动、综测、公告）都继承它，省掉重复的
 * setContentView / findViewById / 返回键处理。子类只需要实现 {@link #onCreatePage(Bundle)}
 * 并在需要时调用 {@link #showLoading(int)} / {@link #showError(String)} / {@link #showContent()}。
 */
public abstract class PageActivity extends AppCompatActivity {

    protected Handler ui;
    private TextView pageTitle, pageAction, stateText;
    private View btnBack, stateBox, stateProgress, stateRetry, scroll;
    private LinearLayout container;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 换肤：必须在 setContentView 之前 —— View 在 inflate 时就把
        // ?attr/kb_xxx 解析成具体颜色了，之后再叠主题不会重画。
        Skin.apply(this);
        setContentView(R.layout.activity_page);
        Skin.mark(this);
        ui = new Handler(Looper.getMainLooper());

        btnBack = findViewById(R.id.btnBack);
        pageTitle = findViewById(R.id.pageTitle);
        pageAction = findViewById(R.id.pageAction);
        scroll = findViewById(R.id.scroll);
        container = findViewById(R.id.container);
        stateBox = findViewById(R.id.stateBox);
        stateProgress = findViewById(R.id.stateProgress);
        stateText = findViewById(R.id.stateText);
        stateRetry = findViewById(R.id.stateRetry);

        btnBack.setOnClickListener(v -> finish());
        onCreatePage(savedInstanceState);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 预览退出后本页可能还是预览色，比对一次，不一致就重建
        Skin.maybeRefresh(this);
        // 学工桥在没有可用窗口时会退化；这里登记前台 Activity 供其兜底挂载
        try {
            cn.edu.sdpt.kebiao.data.XgBridge.CurrentActivity.set(this);
        } catch (Throwable ignored) { }
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            if (cn.edu.sdpt.kebiao.data.XgBridge.CurrentActivity.get() == this) {
                cn.edu.sdpt.kebiao.data.XgBridge.CurrentActivity.set(null);
            }
        } catch (Throwable ignored) { }
    }

    protected abstract void onCreatePage(@Nullable Bundle state);

    // ------------------------------------------------------------ 标题与动作

    protected void setPageTitle(int res) {
        pageTitle.setText(res);
    }

    protected void setPageTitle(CharSequence s) {
        pageTitle.setText(s);
    }

    /** 右上角胶囊动作按钮（如「报名记录」） */
    protected void setAction(int res, View.OnClickListener click) {
        pageAction.setText(res);
        pageAction.setVisibility(View.VISIBLE);
        pageAction.setOnClickListener(click);
    }

    // ------------------------------------------------------------ 内容区

    /** 页面主容器（tabBar 与 body 都在里面），子类切页时可直接操作。 */
    protected LinearLayout container() {
        return container;
    }

    protected LinearLayout content() {
        return container;
    }

    protected NestedScrollView scrollView() {
        return (NestedScrollView) scroll;
    }

    protected void clearContent() {
        container.removeAllViews();
    }

    protected View inflate(int layout) {
        return LayoutInflater.from(this).inflate(layout, container, false);
    }

    protected void add(View v) {
        container.addView(v);
    }

    /**
     * 加一个分区标题：左侧竖条 + 分组名。
     *
     * @param title  标题资源
     * @param accent 竖条与文字颜色资源
     */
    protected void sectionHeader(int title, int accent) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rp.topMargin = dp(16);
        rp.bottomMargin = dp(8);
        row.setLayoutParams(rp);

        View bar = new View(this);
        bar.setBackgroundColor(getColor(accent));
        row.addView(bar, new LinearLayout.LayoutParams(dp(3), dp(12)));

        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(12.5f);
        tv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tv.setTextColor(getColor(accent));
        tv.setLetterSpacing(0.06f);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tp.leftMargin = dp(7);
        tv.setLayoutParams(tp);
        row.addView(tv);
        container.addView(row);
    }

    protected TextView text(CharSequence s, float size, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(size);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return tv;
    }

    protected int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    // ------------------------------------------------------------ 状态位

    protected void showLoading(int msg) {
        stateBox.setVisibility(View.VISIBLE);
        scroll.setVisibility(View.INVISIBLE);
        stateProgress.setVisibility(View.VISIBLE);
        stateText.setText(msg);
        stateRetry.setVisibility(View.GONE);
    }

    protected void showLoading(CharSequence msg) {
        stateBox.setVisibility(View.VISIBLE);
        scroll.setVisibility(View.INVISIBLE);
        stateProgress.setVisibility(View.VISIBLE);
        stateText.setText(msg);
        stateRetry.setVisibility(View.GONE);
    }

    protected void showError(String msg) {
        showError(msg, null);
    }

    /**
     * 错误态：图标换成感叹号、隐藏转圈、出现「重试」。
     *
     * @param msg   错误文案（null 视为「加载失败」）
     * @param retry 重试动作，null 时隐藏按钮
     */
    protected void showError(String msg, Runnable retry) {
        stateBox.setVisibility(View.VISIBLE);
        scroll.setVisibility(View.INVISIBLE);
        stateProgress.setVisibility(View.GONE);
        stateText.setText(msg == null || msg.isEmpty() ? getString(R.string.load_failed) : msg);
        if (retry == null) {
            stateRetry.setVisibility(View.GONE);
        } else {
            stateRetry.setVisibility(View.VISIBLE);
            stateRetry.setOnClickListener(v -> retry.run());
        }
    }

    protected void showEmpty(String msg) {
        stateBox.setVisibility(View.VISIBLE);
        scroll.setVisibility(View.INVISIBLE);
        stateProgress.setVisibility(View.GONE);
        stateText.setText(msg);
        stateRetry.setVisibility(View.GONE);
    }

    protected void showContent() {
        stateBox.setVisibility(View.GONE);
        scroll.setVisibility(View.VISIBLE);
    }

    protected boolean isShowingContent() {
        return scroll.getVisibility() == View.VISIBLE;
    }

    // ------------------------------------------------------------ 线程与提示

    /** 后台线程执行；异常捕获后回到主线程弹 toast */
    protected void runBg(Runnable task) {
        Thread t = new Thread(() -> {
            try {
                task.run();
            } catch (Exception e) {
                ui.post(() -> toast(e.getMessage() == null ? getString(R.string.load_failed)
                        : e.getMessage()));
            }
        }, "kb-page-bg");
        t.setDaemon(true);
        t.start();
    }

    protected void toast(String s) {
        if (s == null || isFinishing()) return;
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    protected void toast(int res) {
        toast(getString(res));
    }

    // ------------------------------------------------------------ 网络错误文案

    /**
     * 把底层异常文本翻译成用户看得懂的话。
     *
     * <p>学校的智慧学工（xg.sdpt.edu.cn）、教务（ydjw / jw）都只对校园网开放，
     * 学生用流量打开时表现就是一串 {@code timeout} / {@code Failed to connect} /
     * {@code Unable to resolve host}。直接把 OkHttp 原文怼到屏幕上，用户只会以为
     * App 坏了 —— 所以统一换成「需要校园网」的说明，并保留重试按钮。
     *
     * <p>其它异常（业务报错、格式异常）原样返回，那些话本来就是给人看的。
     */
    protected String netFriendly(String raw) {
        if (raw == null || raw.isEmpty()) return getString(R.string.load_failed);
        String s = raw.toLowerCase(java.util.Locale.ROOT);
        boolean network = s.contains("timeout") || s.contains("timed out")
                || s.contains("failed to connect") || s.contains("unable to resolve")
                || s.contains("connection reset") || s.contains("connection refused")
                || s.contains("broken pipe") || s.contains("ssl")
                || s.contains("network is unreachable") || s.contains("no route to host")
                || s.contains("unknownhost");
        // ★ 学工那几个 .do 接口在校园网不通时，返回的是 SSO 登录页 HTML，
        //   报错会变成"返回非 JSON（校园网或会话异常）"—— 用户看不懂，
        //   但它本质就是网络/会话问题，统一按"需要校园网"呈现。
        boolean session = s.contains("非 json") || s.contains("会话异常")
                || s.contains("登录凭证已失效") || s.contains("智慧学工会话建立失败")
                || s.contains("尚未登录");
        // ★ 2026-11-11 补：网关拒绝（ResourceNotFound / 403 / 模块会话未建立）
        //   原来是原样透出「智慧学工模块会话未建立（网关拒绝…）」这类字眼还行，
        //   但更常见的是直接暴露 "ResourceNotFound" / "null - null"，用户看不懂。
        boolean gateway = s.contains("resourcenotfound") || s.contains("403")
                || s.contains("会话未建立") || s.contains("网关拒绝");
        if (network || session || gateway) {
            // ★ 2026-11-11 第二十轮：这五种失败原因差别巨大（假查询网关拒绝 / 真断网 /
            //   会话过期 / 桥没起来），以前全压成「连不上校园服务」，导致远端排障时
            //   根本分不清是哪一层。现在把类别和原始片段一起摊在错误态里。
            String kind;
            if (network) kind = "网络不通";
            else if (session) kind = "会话失效";
            else kind = "网关拒绝";
            return getString(R.string.net_need_campus) + "\n\n【诊断】" + kind
                    + "\n" + clip(raw, 220);
        }
        return raw;
    }

    /** 截断长文本，保留头部与尾部，中间省略 —— 日志片段通常头尾都有信息量 */
    private static String clip(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        int head = max * 2 / 3;
        int tail = max - head;
        return s.substring(0, head) + " … " + s.substring(s.length() - tail);
    }
}
