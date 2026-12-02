package cn.edu.sdpt.kebiao.ui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.List;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.CampusException;
import cn.edu.sdpt.kebiao.core.Config;
import cn.edu.sdpt.kebiao.core.Jwt;
import cn.edu.sdpt.kebiao.core.Logx;
import cn.edu.sdpt.kebiao.core.Repo;
import cn.edu.sdpt.kebiao.net.ApiClient;
import cn.edu.sdpt.kebiao.notify.ReminderScheduler;
import cn.edu.sdpt.kebiao.core.Skin;

/**
 * 登录页。只保留两种方式：
 *
 *  1) 官网登录（推荐）—— App 内 WebView 打开学校统一认证页，自动截课表 Token
 *  2) 手动粘贴 Token —— 兜底
 *
 * 官网登录怎么截 Token（本次修复的核心）：
 *   学校的登录页是单页应用（Vue + hash 路由），登录成功后它自己把
 *   access_token 写进 `localStorage["token"]`，再用前端拼出来的 SSO 地址跳走。
 *   整条链路上能下手的地方只有三处，缺一处就会"登录了却毫无反应"：
 *
 *   A. **绝不改写学校自己的请求。**
 *      登录时那些 POST（`/bff/v1.2/sm2_key`、`/bff/v1.2/rest_token`）必须原样
 *      送到服务器，页面自己才登得上。早期版本把它们吞掉、回一个空 `{}`，
 *      还想在外面"代发"再看响应体 —— 连密码都加密不出来，
 *      结果就是"登录无法截取 token"。
 *   B. **轮询页面存储**（400ms）。发现统一认证 access_token 即视为登录成功，
 *      马上用证书锁定的 OkHttp 跑 SSO 链换课表 Token（首选：不可被抓包中间人）。
 *   C. **WebView 里真跑一遍 SSO 链**。B 换不到时把拼好的 SSO 地址交给 WebView，
 *      落地到移动教务的 `#/casLogin?token=eyJ…` 时由 URL 钩子当场截停。
 *      这里有个坑：`captured` 只代表"课表 Token 到手"，**不能**拿它表示
 *      "页面里发现了 access_token"，否则 C 的钩子会被全部跳过。
 *
 *   同时 shouldInterceptRequest 仍然"旁听"所有子请求的 URL（含 XHR），
 *   里面带课表 token 就直接截。三条都不通时，把跳转轨迹摊在界面上并写进日志。
 */
public class LoginActivity extends AppCompatActivity {

    /** 回传给调用方的 extra 名（不要和 Activity.RESULT_OK 撞名） */
    public static final String EXTRA_OK = "kb.login.ok";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private WebView web;
    private View webGate;
    private TextView webStatus, btnRetrySso, trail;
    private Repo repo;
    private ApiClient api;

    /**
     * 是否已经拿到**课表 Token**（ydjw 的 JWT）。
     *
     * 注意：这个标记只能表示"课表 Token 到手了"，绝不能用来表示
     * "页面存储里发现了统一认证凭据"。两者混用会造成一个致命后果：
     * 轮询一发现 access_token 就把 captured 置位，于是后面 WebView
     * 真正落地到 `#/casLogin?token=eyJ…` 时，URL 拦截全都因为
     * `!captured` 不成立而被跳过 —— 明明地址栏里就是课表 Token，
     * 却一个都没截到（实机就是这样"登录后没反应"的）。
     */
    private boolean captured;
    private boolean finishing;
    private boolean polling;
    private boolean ssoRunning;
    /** 最近一枚已经拿去跑过 SSO 链的统一认证凭据：同一枚不重复触发 */
    private String ssoTriedToken;
    /** 本次登录自动尝试换 token 的次数，防止页面来回跳转时打转 */
    private int ssoAttempts;
    private static final int MAX_SSO_ATTEMPTS = 3;
    /** shouldInterceptRequest 在 WebView 的 IO 线程回调，轨迹表要能并发写 */
    private final List<String> hopTrail =
            java.util.Collections.synchronizedList(new ArrayList<>());

    private static final String STATUS_WAIT =
            "正在打开学校统一认证…\n如果自动跳回登录页，请在页面里完成登录。";

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 换肤：必须在 setContentView 之前 —— View 在 inflate 时就把
        // ?attr/kb_xxx 解析成具体颜色了，之后再叠主题不会重画。
        Skin.apply(this);
        setContentView(R.layout.activity_login);
        Skin.mark(this);
        repo = Repo.get(this);
        api = repo.api();

        // ★ 注意：这里**不动**已有的令牌与会话凭据。
        //   以前进登录页就把课表 token 清掉，导致"点进来看看又退出去"也会掉线；
        //   而真正登录成功后 adoptToken() 本来就会覆盖，没必要提前清。
        //   顺便这也保住了"一直自动登录"：旧会话还在，就能继续静默续期。

        web = findViewById(R.id.web);
        webGate = findViewById(R.id.webGate);
        webStatus = findViewById(R.id.webStatus);
        btnRetrySso = findViewById(R.id.btnRetrySso);
        trail = findViewById(R.id.loginTrail);

        findViewById(R.id.btnBack).setOnClickListener(v -> back());
        findViewById(R.id.tabWeb).setOnClickListener(v -> showPane(0));
        findViewById(R.id.tabPwd).setOnClickListener(v -> showPane(1));
        findViewById(R.id.tabManual).setOnClickListener(v -> showPane(2));
        findViewById(R.id.btnOpenWeb).setOnClickListener(v -> openWeb());
        btnRetrySso.setOnClickListener(v -> retrySso());
        findViewById(R.id.btnPwdLogin).setOnClickListener(v -> doPasswordLogin());
        findViewById(R.id.btnManualSave).setOnClickListener(v -> doManualSave());
        findViewById(R.id.btnClearLogin).setOnClickListener(v -> confirmClearLogin());
        findViewById(R.id.btnCaptchaRefresh).setOnClickListener(v -> loadCaptcha());
        // 存过凭据的：学号填好，用户不用再敲一遍
        android.widget.EditText eu = findViewById(R.id.etUser);
        String savedUser = repo.store().username();
        if (savedUser != null && !savedUser.isEmpty() && eu.getText().length() == 0) {
            eu.setText(savedUser);
        }

        setupWebView();
        showPane(1);   // 只保留"账号密码"一种方式（勾了记住密码之后就是全自动）
        Logx.i(Logx.CAT_LOGIN, "进入登录页");
        handleLaunchIntent();
    }

    /**
     * 本 Activity 是 singleTop：已经存在时再被拉起只会回调 onNewIntent，
     * 不会再走 onCreate。两处都要读 intent，否则"重新拉起登录页"会没反应。
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleLaunchIntent();
    }

    private void handleLaunchIntent() {
        Intent in = getIntent();
        if (in == null) return;
        if ("inject".equals(in.getStringExtra("what"))) {
            // 自测钩子（仅 debug 包）：走和真实入口一致的 SSO 地址，
            // 再注入伪造凭据，验证轮询与 native 链路
            openWeb();
            ui.postDelayed(this::debugInjectFakeToken, 6000L);
        }
    }

    /** 模拟学校 SPA 登录成功后写入 localStorage.token，看轮询是否立刻响应 */
    private void debugInjectFakeToken() {
        if (isFinishing()) return;
        final String fake = "eyJhbGciOiJIUzUxMiJ9"
                + ".eyJzdWIiOiJkZWJ1ZyIsImV4cCI6NDcwMDAwMDAwMH0"
                + "." + new java.math.BigInteger(384, new java.security.SecureRandom())
                        .toString(32).replace("-", "");
        web.evaluateJavascript(
                "(function(){try{localStorage.setItem('token','" + fake + "');"
                        + "return 'set';}catch(e){return 'err:'+e.message;}})()",
                v -> {
                    Logx.i(Logx.CAT_LOGIN, "debug：已向页面写入伪造会话凭据 " + v);
                    setStatus("（自测）已模拟登录完成，观察轮询是否接管…");
                });
    }

    private void back() {
        // 没登录成功就返回：已有凭据一直没动过，直接退出即可
        finish();
    }

    // ------------------------------------------------------------ 面板切换

    private void showPane(int which) {
        findViewById(R.id.paneWeb).setVisibility(which == 0 ? View.VISIBLE : View.GONE);
        findViewById(R.id.panePwd).setVisibility(which == 1 ? View.VISIBLE : View.GONE);
        findViewById(R.id.paneManual).setVisibility(which == 2 ? View.VISIBLE : View.GONE);
        tint(which, R.id.tabWeb);
        tint(which, R.id.tabPwd);
        tint(which, R.id.tabManual);
        if (which == 0) {
            // WebView 必须保持可见才会继续渲染；用 gate 覆盖而不是隐藏
            web.setVisibility(View.VISIBLE);
            webGate.setVisibility(captured ? View.GONE : View.VISIBLE);
        }
    }

    private void tint(int which, int id) {
        TextView tv = findViewById(id);
        boolean on = (id == R.id.tabWeb && which == 0) || (id == R.id.tabManual && which == 1);
        tv.setTextColor((on ? Skin.brand(this) : getColor(R.color.text_muted)));
        tv.setTypeface(null, on ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        tv.setBackgroundResource(on ? R.drawable.bg_chip : 0);
    }

    // ------------------------------------------------------------ WebView 官网登录

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebView() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setTextZoom(100);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        web.setBackgroundColor(getColor(R.color.bg));

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);

        web.setWebViewClient(new WebViewClient() {

            /**
             * 通路 A：只"旁听"所有子请求（含 XHR）的 URL，里面带课表 token 就截。
             *
             * ★ 这里**绝对不能改写学校自己的请求**。
             * 之前的版本把带 `/rest_token`、`/login`、`/bff/` 的 POST 全部
             * 吞掉、回一个空 `{}` 给页面，想在外面"代发"再看响应体 —— 结果是灾难：
             *   · 学校登录页第一步 POST /bff/v1.2/sm2_key 拿到的是 `{}`，
             *     密码根本加密不出来，页面自己就登不上；
             *   · 就算硬提交，rest_token 的响应被换成 `{}`，SPA 拿不到
             *     access_token，页面永远停在登录页。
             * 于是"登录截不到 token"。
             * 现在只观察、不干预：让 WebView 把请求原样发出去，
             * 页面登录成功后自己会把 access_token 写进 localStorage，
             * 由轮询接住（见 tick），再走 SSO 链换课表 Token。
             */
            @Override
            @Nullable
            public WebResourceResponse shouldInterceptRequest(WebView view,
                                                              WebResourceRequest req) {
                Uri u = req.getUrl();
                if (u == null) return null;
                String url = u.toString();
                noteHop(url);

                final String tok = grabToken(url);
                if (tok != null && !captured) {
                    Logx.i(Logx.CAT_LOGIN, "在子请求里截到课表 Token：" + hostOf(url));
                    // 本回调在 WebView 的 IO 线程，不能直接碰 View
                    ui.post(() -> {
                        if (captured || finishing || isFinishing()) return;
                        web.stopLoading();
                        onTokenCaptured(tok, "web-subrequest");
                    });
                }
                return null;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                String url = u == null ? "" : u.toString();
                noteHop(url);
                String tok = grabToken(url);
                if (tok != null && !captured) {
                    // 立刻停住：落地页一加载就会把地址栏里的 token 抹掉
                    view.stopLoading();
                    onTokenCaptured(tok, "web-nav");
                    return true;
                }
                // 学校站内的跳转照常走 WebView
                return !(url.contains("sdpt.edu.cn") || url.startsWith(Config.AUTH_BASE));
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                noteHop(url);
                String tok = grabToken(url);
                if (tok != null && !captured) {
                    view.stopLoading();
                    onTokenCaptured(tok, "web-page");
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                CookieManager.getInstance().flush();
                if (captured || finishing) return;
                String tok = grabToken(view.getUrl());
                if (tok == null) tok = grabToken(view.getOriginalUrl());
                if (tok != null) {
                    onTokenCaptured(tok, "web-finish");
                    return;
                }
                // 页面停下来了却没截到 token —— 典型情况就是"学校本来就是登录态"：
                // 学校前端直接把人送进教务系统，token 不经过任何可被我们看到的 URL。
                // 但 WebView 手里已经攥着 authserver 的会话 cookie，
                // 拿它自己跑一遍 SSO 链就能换到课表令牌。
                captureAuthServerSession();
                attemptNativeSso("页面加载完成");
            }

            @Override
            public void onReceivedError(WebView view, int errorCode,
                                         String desc, String failingUrl) {
                if (!captured && failingUrl != null && failingUrl.contains("sdpt.edu.cn")) {
                    Logx.w(Logx.CAT_LOGIN, "学校页面子资源加载失败：" + hostOf(failingUrl));
                }
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (newProgress > 90 && !captured) {
                    String t = grabToken(view.getUrl());
                    if (t != null) onTokenCaptured(t, "web-progress");
                }
            }
        });
    }

    /**
     * 轮询探测：登录页是 Vue SPA，用 hash 路由，
     * 登录成功后**不会再触发整页加载**，所以 onPageFinished 里判 URL 那套永远等不到。
     *
     * 实测它的行为（读 app.js 得到）：
     *   window.localStorage.setItem("token", e.data.access_token)
     *   跳转地址是前端拼的：
     *     /api/bff/v1.2/enduser/portal/sso/go_<uuid>?access_token=<accessToken>
     *
     * 所以"localStorage 里有 token"本身就是最可靠的登录成功信号。
     * 一旦发现，就照着同样的拼法直接进 SSO 链，落地地址里的课表 token 再截下来。
     */
    private void startPolling() {
        stopPolling();
        polling = true;
        ui.postDelayed(tick, 400L);
    }

    private void stopPolling() {
        polling = false;
        ui.removeCallbacks(tick);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!polling || captured || finishing || isFinishing()) return;
            try {
                web.evaluateJavascript(TOKEN_PROBE_JS, v -> {
                    if (captured || finishing || isFinishing()) return;
                    String at = parseProbe(v);
                    if (at != null && !at.equals(ssoTriedToken)) {
                        Logx.i(Logx.CAT_LOGIN, "检测到官网登录完成（页面存储已拿到会话凭据）");
                        ui.post(() -> setStatus("登录成功，正在获取课表令牌…"));
                        runSsoWithAccessToken(at);
                    }
                    // ★ 这里**不**把 captured 置位、也**不**停轮询：
                    //   ① captured 只代表"课表 Token 到手"，占位会影响 URL 拦截；
                    //   ② 换课表 Token 失败时用户往往会在页面里再登一次，
                    //      轮询必须还活着才能发现新写入的凭据，
                    //      否则就是"登录了却毫无反应"。
                    //   同一枚凭据由 ssoTriedToken 去重，不会重复触发。
                    if (polling && !captured) ui.postDelayed(this, 400L);
                });
            } catch (Exception e) {
                if (polling) ui.postDelayed(this, 600L);
            }
        }
    };

    /**
     * 用刚拿到的 access_token 走移动端 SSO 链。
     *
     * 两条路并行，谁先成谁用：
     *   1) 在 WebView 里打开 SSO 地址（带 ?access_token=），
     *      跳转链最后会落到 ydjw 的 #/...?token=eyJ…，由回调截停
     *   2) 同时用证书锁定的 OkHttp 跑同一条链 —— 这条路**不可被抓包中间人**，
     *      拿到的结果优先采用
     */
    private void runSsoWithAccessToken(String accessToken) {
        // 同一枚凭据只跑一次（轮询每 400ms 一轮，没这道闸会重复触发）
        ssoTriedToken = accessToken;
        if (ssoAttempts >= MAX_SSO_ATTEMPTS) {
            stopPolling();
            setStatus("还没换到课表令牌。\n可以点「再试一次」，或用「手动粘贴 Token」兜底。");
            showTrail("自动换取课表 Token 连续失败 " + ssoAttempts + " 次");
            showRetry(true, "再试一次");
            return;
        }
        ssoAttempts++;

        // 顺手把长期会话凭据存好（以后静默续期就靠它，不用重新登录）
        repo.store().setAuthToken(accessToken);
        injectCookie("IDP_SEC_TOKEN", accessToken);

        final String ssoUrl = Config.MOBILE_SSO_URL
                + (Config.MOBILE_SSO_URL.contains("?") ? "&" : "?")
                + "access_token=" + Uri.encode(accessToken);

        new Thread(() -> {
            String t = null;
            String err = null;
            try {
                t = api.fetchMobileToken("IDP_SEC_TOKEN=" + accessToken);
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String ft = t;
            final String fe = err;
            ui.post(() -> {
                if (captured || finishing || isFinishing()) return;
                if (ft != null) {
                    adoptAndFinish(ft, "sso-access-token");
                    return;
                }
                Logx.w(Logx.CAT_LOGIN, "证书锁定通道没换到，改在 WebView 内跑 SSO 链：" + fe);
                // 在 WebView 里把整条 SSO 链真跑一遍：
                // 落地到 #/…?token=eyJ… 时由 onPageStarted / shouldOverrideUrlLoading
                // **当场截停**（captured 此时必须还是 false，否则就被跳过了）
                web.loadUrl(ssoUrl);
                ui.postDelayed(() -> {
                    if (captured || finishing || isFinishing()) return;
                    if (repo.store().ydjwToken() == null) {
                        setStatus("还没换到课表令牌");
                        showTrail(fe == null ? "SSO 链没有返回 token" : fe);
                        showRetry(true, "再试一次");
                    }
                }, 9000L);
            });
        }, "kb-sso-with-at").start();
    }

    /**
     * 在页面里扫一遍 cookie / localStorage / sessionStorage，
     * 找出像统一认证 access_token 的值（优先 IDP_SEC_TOKEN / access_token 这类键名）。
     * 只回传一个字符串，不打印内容，避免凭据进日志。
     *
     * 第一优先直接读 localStorage["token"] —— 这是学校 app.js 里
     * setItem("token", e.data.access_token) 写进去的那个键，最准。
     * 读不到再退化成扫 cookie / 两个 storage（防学校改版换键名）。
     */
    private static final String TOKEN_PROBE_JS =
            "(function(){try{"
            + "function ok(v){return v && typeof v==='string' && v.length>20 && v.length<4000 "
            + "&& !/[\\s<>&\"']/.test(v);}"
            + "var out='';"
            + "try{var t=window.localStorage.getItem('token');if(ok(t))return t;}catch(e){}"
            + "var want=['IDP_SEC_TOKEN','access_token','token','idp_sec_token'];"
            + "function pick(v){ if(!out && ok(v)) out=v; }"
            + "var c=document.cookie||'';c.split(';').forEach(function(p){"
            + "var i=p.indexOf('=');if(i<0)return;var k=p.slice(0,i).trim(),v=p.slice(i+1).trim();"
            + "if(want.indexOf(k)>=0)pick(decodeURIComponent(v));});"
            + "if(out)return out;"
            + "['localStorage','sessionStorage'].forEach(function(n){var st=window[n];if(!st)return;"
            + "for(var i=0;i<st.length;i++){var k=st.key(i);if(!k)continue;"
            + "var v='';try{v=st.getItem(k);}catch(e){continue;}"
            + "if(want.indexOf(k)>=0||/token/i.test(k)){"
            + "try{var j=JSON.parse(v);if(j&&(j.access_token||j.token))v=j.access_token||j.token;}catch(e){}"
            + "pick(v);}}});"
            + "return out||'';}catch(e){return '';}})()";

    /** evaluateJavascript 回传的是 JSON 字面量，去掉引号与转义 */
    private static String parseProbe(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
        }
        s = s.trim();
        if (s.isEmpty() || "null".equals(s) || "undefined".equals(s)) return null;
        if (!s.matches("[A-Za-z0-9._\\-]+")) return null;
        return s;
    }

    private void injectCookie(String name, String value) {
        try {
            CookieManager.getInstance()
                    .setCookie(Config.AUTH_BASE, name + "=" + value + "; Path=/; Secure");
            CookieManager.getInstance().flush();
        } catch (Exception e) {
            Logx.w(Logx.CAT_LOGIN, "注入 cookie 失败：" + e.getMessage());
        }
    }

    /** 把 WebView 的 authserver Cookie 导出并加密保存（长期会话凭据） */
    private void captureAuthServerSession() {
        try {
            CookieManager.getInstance().flush();
            api.captureWebViewCookies();
            Logx.i(Logx.CAT_LOGIN, "已保存统一认证会话凭据");
        } catch (Exception e) {
            Logx.w(Logx.CAT_LOGIN, "保存会话凭据失败：" + e.getMessage());
        }
    }

    private void noteHop(String url) {
        if (url == null || url.isEmpty()) return;
        String brief = hostOf(url) + url.substring(Math.min(url.length(),
                url.indexOf('/', url.indexOf("//") + 2)));
        if (brief.length() > 90) brief = brief.substring(0, 90) + "…";
        if (hopTrail.isEmpty() || !hopTrail.get(hopTrail.size() - 1).equals(brief)) {
            hopTrail.add(brief);
            if (hopTrail.size() > 40) hopTrail.remove(0);
        }
    }

    private static String hostOf(String url) {
        try {
            Uri u = Uri.parse(url);
            return u.getHost() == null ? url : u.getHost();
        } catch (Exception e) {
            return url;
        }
    }

    /** 清除 WebView 中 authserver 的所有 Cookie */
    private void clearWebViewCookies() {
        try {
            CookieManager cm = CookieManager.getInstance();
            String ck = cm.getCookie(Config.AUTH_BASE);
            if (ck != null && !ck.isEmpty()) {
                for (String part : ck.split(";")) {
                    String[] kv = part.split("=", 2);
                    if (kv.length >= 1) {
                        String name = kv[0].trim();
                        cm.setCookie(Config.AUTH_BASE, name + "=; Max-Age=0; Path=/; Secure");
                    }
                }
                cm.flush();
                Logx.i(Logx.CAT_LOGIN, "已清除 WebView 中旧的身份认证 Cookie");
            }
        } catch (Exception e) {
            Logx.w(Logx.CAT_LOGIN, "清除 WebView Cookie 失败：" + e.getMessage());
        }
    }

    private String grabToken(String url) {
        try {
            String t = ApiClient.tokenFromUrlPublic(url);
            return (t != null && Jwt.looksValid(t)) ? t : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 关键通路：用 WebView 已经拿到的 authserver 会话 cookie，
     * 在 native 侧（证书锁定的 OkHttp）自己跑一遍 SSO 链换课表令牌。
     *
     * 为什么必须有这条：用户点开时学校往往**已经是登录态**（会话 cookie 早就在了），
     * 于是根本不出现登录表单，SPA 直接把页面送进教务系统 ——
     * 全程没有任何一次"URL 里带 token"的顶层跳转给我们拦，
     * localStorage 里也不一定有值（那是登录接口当场才写的）。
     * 但 cookie 一定在，而且 CookieManager.getCookie() 能读到 HttpOnly 的
     * IDP_SEC_TOKEN / JSESSIONID —— 这是页面里的 document.cookie 读不到的。
     *
     * ssoRunning 去重，只跑一次；失败就退回等用户手动操作。
     */
    private void attemptNativeSso(String trigger) {
        if (captured || ssoRunning || finishing || isFinishing()) return;
        final String ck = CookieManager.getInstance().getCookie(Config.AUTH_BASE);
        if (TextUtils.isEmpty(ck)) {
            Logx.i(Logx.CAT_LOGIN, trigger + "：WebView 还没有会话 cookie，继续等用户登录");
            return;
        }
        ssoRunning = true;
        Logx.i(Logx.CAT_LOGIN, trigger + "：用 WebView 会话 cookie 走 native SSO 链");
        setStatus("检测到已登录，正在获取课表令牌…");

        new Thread(() -> {
            String t = null;
            String err = null;
            try {
                t = api.fetchMobileToken(ck);
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String ft = t;
            final String fe = err;
            ui.post(() -> {
                ssoRunning = false;
                if (captured || finishing || isFinishing()) return;
                if (ft != null) {
                    onTokenCaptured(ft, "native-sso");
                    return;
                }
                Logx.w(Logx.CAT_LOGIN, "native SSO 链未换到令牌：" + fe);
                setStatus("还没拿到课表令牌"
                        + (fe == null ? "" : "：" + fe)
                        + "\n\n点「再试一次」重试；仍不行就用「手动粘贴 Token」。");
                showRetry(true, "再试一次");
            });
        }, "kb-native-sso").start();
    }

    /**
     * 打开官网登录 —— 核心改进版。
     *
     * 流程：
     *   1. 先检查保险库里有没有之前保存的统一认证凭据（authCookie）
     *   2. 有 → 在后台用证书锁定的 OkHttp 自动跑 SSO 链换课表 token
     *         → 成功：用户完全无感，直接登录成功
     *         → 失败：清除旧凭据，打开登录页让用户手动登录
     *   3. 没有 → 清除 WebView 残留 cookie，打开登录页
     *
     * 这样绝大多数情况下（只要没改过密码）用户点"打开官网"就直接进去了，
     * 不需要再手输密码。
     */
    private void openWeb() {
        captured = false;
        ssoRunning = false;
        ssoTriedToken = null;
        ssoAttempts = 0;
        hopTrail.clear();
        webGate.setVisibility(View.GONE);
        web.setVisibility(View.VISIBLE);
        trail.setVisibility(View.GONE);
        showRetry(false, null);

        // ★ 第一步：尝试用已保存的统一认证凭据自动换 token
        final String savedCookie = repo.store().authCookie();
        if (!TextUtils.isEmpty(savedCookie)) {
            Logx.i(Logx.CAT_LOGIN, "检测到已保存的会话凭据，尝试自动登录…");
            setStatus("正在用已保存的凭据自动登录…");
            new Thread(() -> {
                String t = null;
                String err = null;
                try {
                    t = api.fetchMobileToken(savedCookie);
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final String ft = t;
                final String fe = err;
                ui.post(() -> {
                    if (ft != null) {
                        Logx.i(Logx.CAT_LOGIN, "自动登录成功！用户无需手动输入密码");
                        onTokenCaptured(ft, "auto-login");
                        return;
                    }
                    // 自动登录失败 —— 凭据可能过期了，清理后打开登录页
                    Logx.i(Logx.CAT_LOGIN, "自动登录失败：" + fe + "，清除旧凭据并打开登录页");
                    repo.store().setAuthCookie(null);
                    repo.store().setAuthToken(null);
                    clearWebViewCookies();
                    web.loadUrl(Config.SCHOOL_LOGIN_URL);
                    setStatus(STATUS_WAIT);
                    startPolling();
                });
            }, "kb-auto-login").start();
            return;
        }

        // ★ 没有已保存的凭据 —— 清理 WebView 后打开登录页
        Logx.i(Logx.CAT_LOGIN, "没有已保存的会话凭据，打开登录页");
        clearWebViewCookies();
        web.loadUrl(Config.SCHOOL_LOGIN_URL);
        setStatus(STATUS_WAIT);
        startPolling();
    }

    private void setStatus(String s) {
        ui.post(() -> webStatus.setText(TextUtils.isEmpty(s) ? "" : s));
    }

    private void showRetry(boolean visible, String text) {
        ui.post(() -> {
            btnRetrySso.setVisibility(visible ? View.VISIBLE : View.GONE);
            if (text != null) btnRetrySso.setText(text);
        });
    }

    /** 把跳转轨迹显示出来 + 写进日志，避免"点了没反应"却无从下手 */
    private void showTrail(String why) {
        // 轨迹表可能正被 WebView 的 IO 线程写入，先取快照再遍历
        final List<String> snap;
        synchronized (hopTrail) {
            snap = new ArrayList<>(hopTrail);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("没拿到课表令牌：").append(why).append("\n\n跳转轨迹：\n");
        int from = Math.max(0, snap.size() - 10);
        for (int i = from; i < snap.size(); i++) sb.append("  ").append(snap.get(i)).append('\n');
        sb.append("\n可以点「再试一次」，或改用「手动粘贴 Token」。");
        final String text = sb.toString();
        ui.post(() -> {
            trail.setVisibility(View.VISIBLE);
            trail.setText(text);
            Logx.w(Logx.CAT_LOGIN, "SSO 未取得令牌，轨迹=" + snap);
        });
    }

    private void hideTrail() {
        ui.post(() -> trail.setVisibility(View.GONE));
    }

    /**
     * 截到 token 后统一收尾。
     *
     * 来自 WebView（URL 拦截）的令牌，先走一遍**证书锁定**的通道重新取一次，
     * 成功就用那条不可被中间人的结果；取不到才沿用截获的那枚。
     *
     * 来自 native 链（native-sso / saved-cookie / sso-access-token）的令牌
     * 本身就是从锁定通道拿到的，不再重跑 —— SSO 链里可能有一次性 ticket，
     * 重复跑既慢又可能把凭据用废。
     */
    private void onTokenCaptured(String token, String source) {
        if (captured || finishing) return;
        captured = true;
        stopPolling();
        captureAuthServerSession();
        Logx.i(Logx.CAT_LOGIN, "截到课表令牌，来源=" + source);

        final boolean fromPinnedChannel = "native-sso".equals(source)
                || "saved-cookie".equals(source) || "sso-access-token".equals(source);
        if (fromPinnedChannel) {
            adoptAndFinish(token, source);
            return;
        }

        setStatus("已截获登录信息，正在校验…");
        new Thread(() -> {
            String chosen = token;
            try {
                String ck = CookieManager.getInstance().getCookie(Config.AUTH_BASE);
                if (TextUtils.isEmpty(ck)) ck = repo.store().authCookie();
                if (!TextUtils.isEmpty(ck)) {
                    String fresh = api.fetchMobileToken(ck);
                    if (fresh != null) chosen = fresh;
                }
            } catch (Exception e) {
                Logx.w(Logx.CAT_LOGIN, "二次校验未通过，沿用截获的令牌：" + e.getMessage());
            }
            final String finalToken = chosen;
            ui.post(() -> adoptAndFinish(finalToken, source));
        }, "kb-verify-token").start();
    }

    /** 手动"再试一次"：优先用 WebView 的实时 cookie，退回到已存的那份 */
    private void retrySso() {
        captured = false;
        ssoRunning = false;
        ssoAttempts = 0;      // 手动重试：给自动链路重新记一次预算
        hideTrail();
        attemptNativeSso("用户手动重试");
        // WebView 里还没有会话 cookie 时，attemptNativeSso 会直接返回；
        // 这里再用保险库里存过的那份试一次。
        if (!ssoRunning && !captured && !finishing) {
            final String saved = repo.store().authCookie();
            if (TextUtils.isEmpty(saved)) {
                setStatus("还没有取到统一认证会话。\n"
                        + "请先在打开的页面里完成登录，或改用「手动粘贴 Token」。");
                showTrail("没有可用的统一认证会话");
                return;
            }
            ssoRunning = true;
            setStatus("正在通过统一认证换取课表令牌…");
            new Thread(() -> {
                String t = null;
                String err = null;
                try {
                    t = api.fetchMobileToken(saved);
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final String ft = t;
                final String fe = err;
                ui.post(() -> {
                    ssoRunning = false;
                    if (finishing || isFinishing()) return;
                    if (ft != null) {
                        onTokenCaptured(ft, "saved-cookie");
                    } else {
                        captured = false;
                        setStatus("还没换到令牌：" + fe);
                        showTrail(fe == null ? "未知原因" : fe);
                    }
                });
            }, "kb-sso-retry").start();
        }
    }

    private void adoptAndFinish(String token, String source) {
        try {
            api.adoptToken(token);
            try {
                repo.terms();          // 顺手把学期列表拉好，进主页不用等
            } catch (Exception ignored) { }
            ReminderScheduler.rescheduleAll(this);
            Toast.makeText(this, "登录成功", Toast.LENGTH_SHORT).show();
            Logx.i(Logx.CAT_LOGIN, "登录成功，来源=" + source);
            Intent r = new Intent();
            r.putExtra(EXTRA_OK, true);
            setResult(RESULT_OK, r);
            finish();
        } catch (CampusException e) {
            captured = false;
            setStatus("令牌无效：" + e.getMessage());
            showTrail(e.getMessage());
        }
    }

    // ------------------------------------------------------------ 清除登录记录

    /**
     * 清除本机保存的全部登录记录。
     *
     * 针对"以前登录过，再次登录报验证码失效、根本登不上"：
     * 学校登录页的验证码状态与服务端会话绑定，App 里残留的旧会话
     * （OkHttp Cookie Jar 的 JSESSIONID、WebView 的 cookie/localStorage、
     * 保险库里的 authCookie/authToken）会让新登录沿用半死会话，
     * 验证码校验自然对不上。全部清干净，登录页就是全新状态。
     */
    private void confirmClearLogin() {
        // ★ 清登录记录是不可逆动作：会话、令牌、记住的密码一起没，所以确认键用 danger，
        //   图标配 ic_warning + 红色 tint，与 danger 按钮语义对齐。
        // ★ 取消键传 null：KbDialog 点按钮"先关窗再回调"，null 等于旧
        //   setNegativeButton(text, null) 的只关窗语义。
        KbDialog.create(this)
                .icon(R.drawable.ic_warning)
                .iconTint(0xFFDC2626)
                .title(getString(R.string.login_clear_title))
                .body(getString(R.string.login_clear_body))
                .danger(getString(R.string.login_clear), v -> doClearLogin())
                .ghost(getString(R.string.cancel), null)
                .show();
    }

    private void doClearLogin() {
        try {
            // 1) 保险库：令牌 / 统一认证会话 / 用户名 / 学期 + 记住的密码与自动登录标记
            repo.store().clear();
            repo.store().clearSavedPassword();
            // 2) native 侧 OkHttp 全局 Cookie Jar（authserver / ydjw 的 JSESSIONID）
            cn.edu.sdpt.kebiao.net.Net.clearCookies();
            // 3) WebView：cookie + localStorage（学校 SPA 把旧 token 写在这里）+ HTTP 缓存
            CookieManager cm = CookieManager.getInstance();
            cm.removeAllCookies(null);
            cm.flush();
            android.webkit.WebStorage.getInstance().deleteAllData();
            web.stopLoading();
            web.clearCache(true);   // 含 HTTP 缓存
            web.clearHistory();
            web.loadUrl("about:blank");
            // 4) 界面复位：清掉输入与状态，回到干净的登录页
            ((android.widget.EditText) findViewById(R.id.etUser)).setText("");
            ((android.widget.EditText) findViewById(R.id.etPass)).setText("");
            ((TextView) findViewById(R.id.pwdErr)).setVisibility(View.GONE);
            findViewById(R.id.captchaBox).setVisibility(View.GONE);
            captchaCode = null;
            stopPolling();
            captured = false;
            ssoRunning = false;
            ssoTriedToken = null;
            ssoAttempts = 0;
            Logx.i(Logx.CAT_LOGIN, "用户主动清除登录记录：令牌/会话/Cookie/缓存已全部清空");
            Toast.makeText(this, R.string.login_clear_done, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Logx.e(Logx.CAT_LOGIN, "清除登录记录失败", e);
            Toast.makeText(this, "清除失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------ 账号密码

    /**
     * 账号密码登录。
     *
     * 勾了"记住密码"就把凭据存进本机 Keystore 加密区，之后由
     * [ApiClient.renewAnyWay] 在需要时静默重登 —— 学校每晚 23:00-06:00
     * 断网停机，早上 access_token 必然过期，这是"永远不用再登录"的关键一环。
     */
    private void doPasswordLogin() {
        android.widget.EditText etU = findViewById(R.id.etUser);
        android.widget.EditText etP = findViewById(R.id.etPass);
        android.widget.CheckBox ck = findViewById(R.id.ckRemember);
        TextView err = findViewById(R.id.pwdErr);
        String u = etU.getText().toString().trim();
        String p = etP.getText().toString();
        err.setVisibility(View.GONE);
        if (u.isEmpty()) { err.setText("请输入学号"); err.setVisibility(View.VISIBLE); return; }
        if (p.isEmpty()) { err.setText("请输入密码"); err.setVisibility(View.VISIBLE); return; }

        // 验证码区已显示 → 本次提交必须带上（学校风控要求）
        final boolean captchaShown =
                findViewById(R.id.captchaBox).getVisibility() == View.VISIBLE;
        final String capText = captchaShown
                ? ((android.widget.EditText) findViewById(R.id.etCaptcha)).getText()
                        .toString().trim()
                : "";
        if (captchaShown && capText.isEmpty()) {
            err.setText("请输入验证码"); err.setVisibility(View.VISIBLE); return;
        }
        final String capCode = capText.isEmpty() ? null : captchaCode;

        final boolean remember = ck.isChecked();
        findViewById(R.id.btnPwdLogin).setEnabled(false);
        new Thread(() -> {
            String msg = null;
            boolean ok = false, needCap = false;
            try {
                api.login(u, p, capCode, capText.isEmpty() ? null : capText);
                repo.terms();
                ok = true;
            } catch (CampusException e) {
                msg = e.getMessage();
                needCap = e.needCaptcha;
            } catch (Exception e) {
                msg = e.getMessage();
            }
            if (ok) {
                // 手动登录成功 = 这对凭据是好的：解除 AutoLogin 的"暂停"保护，
                // 并把节流时间戳刷新，避免刚登录完回到主页又立刻重登一遍。
                repo.store().setAutoLoginPaused(false);
                repo.store().setLastLoginMs(System.currentTimeMillis());
            }
            if (ok && remember) {
                repo.store().setUsername(u);
                repo.store().setSavedPassword(p);
                repo.store().setRememberPassword(true);
                Logx.i(Logx.CAT_LOGIN, "已在本机加密保存凭据，之后将自动登录");
            }
            final String fm = msg;
            final boolean fo = ok, fc = needCap;
            ui.post(() -> {
                findViewById(R.id.btnPwdLogin).setEnabled(true);
                if (!fo) {
                    err.setText(fm == null ? "登录失败" : fm);
                    err.setVisibility(View.VISIBLE);
                    // 学校要求验证码：展开验证码区并取一张新图（旧图作废）
                    if (fc) { showCaptcha(); loadCaptcha(); }
                    return;
                }
                ReminderScheduler.rescheduleAll(this);
                Toast.makeText(this, "登录成功", Toast.LENGTH_SHORT).show();
                setResult(RESULT_OK);
                finish();
            });
        }, "kb-pwd").start();
    }

    // ------------------------------------------------------------ 验证码

    /** 当前验证码会话 id（服务端随图片一起下发，提交时回传） */
    private String captchaCode;

    private void showCaptcha() {
        findViewById(R.id.captchaBox).setVisibility(View.VISIBLE);
        ((android.widget.EditText) findViewById(R.id.etCaptcha)).setText("");
    }

    /** 取一张新验证码（换图 / 首次展开都走这里） */
    private void loadCaptcha() {
        android.widget.ImageView img = findViewById(R.id.captchaImg);
        img.setImageDrawable(null);
        new Thread(() -> {
            Object[] out = null;
            String err = null;
            try {
                out = api.fetchCaptcha();
            } catch (Exception e) {
                err = e.getMessage();
            }
            final Object[] f = out;
            final String fe = err;
            ui.post(() -> {
                if (isFinishing()) return;
                if (f == null) {
                    Toast.makeText(this, "验证码加载失败：" + fe, Toast.LENGTH_SHORT).show();
                    return;
                }
                captchaCode = (String) f[0];
                byte[] png = (byte[]) f[1];
                img.setImageBitmap(android.graphics.BitmapFactory.decodeByteArray(png, 0, png.length));
                ((android.widget.EditText) findViewById(R.id.etCaptcha)).setText("");
            });
        }, "kb-captcha").start();
    }

    // ------------------------------------------------------------ 手动粘贴

    private void doManualSave() {
        android.widget.EditText et = findViewById(R.id.etToken);
        String raw = et.getText().toString().trim();
        TextView err = findViewById(R.id.manualErr);
        err.setText("");
        if (raw.isEmpty()) { err.setText("请先粘贴内容"); return; }
        findViewById(R.id.btnManualSave).setEnabled(false);
        new Thread(() -> {
            String msg = null;
            boolean ok = false;
            try {
                api.adoptToken(raw);
                repo.terms();
                ok = true;
            } catch (CampusException e) {
                msg = e.getMessage();
            } catch (Exception e) {
                msg = e.getMessage();
            }
            final String fm = msg;
            final boolean fo = ok;
            ui.post(() -> {
                findViewById(R.id.btnManualSave).setEnabled(true);
                if (!fo) { err.setText(fm == null ? "Token 无效" : fm); return; }
                ReminderScheduler.rescheduleAll(this);
                Toast.makeText(this, "已保存令牌", Toast.LENGTH_SHORT).show();
                setResult(RESULT_OK);
                finish();
            });
        }, "kb-manual").start();
    }

    // ------------------------------------------------------------ 生命周期

    @Override
    protected void onPause() {
        super.onPause();
        if (web != null) web.onPause();
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 预览退出后本页可能还是预览色，比对一次，不一致就重建
        Skin.maybeRefresh(this);
        if (web != null) web.onResume();
    }

    @Override
    protected void onDestroy() {
        finishing = true;
        stopPolling();
        if (web != null) {
            web.stopLoading();
            web.setWebViewClient(null);
            web.setWebChromeClient(null);
            ((android.view.ViewGroup) web.getParent()).removeView(web);
            web.destroy();
        }
        super.onDestroy();
    }
}




