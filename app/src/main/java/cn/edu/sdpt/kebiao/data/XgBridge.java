package cn.edu.sdpt.kebiao.data;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import cn.edu.sdpt.kebiao.core.Logx;
import cn.edu.sdpt.kebiao.net.Net;

/**
 * 智慧学工请求桥：用内嵌 WebView 在**页面自己的源**里发 XHR。
 *
 * <p>为什么不继续用 OkHttp 直接 POST：
 * 金智学工（WIS）的网关会给每个模块种一个绑定在页面上下文里的角色会话，
 * 我们在外面用 OkHttp 拿着 cookie 直接 POST 模块接口，稳定返回一张只有
 * `403.png` 的异常页（正文全空、标题只有「403」）。而同一套 cookie 在
 * 浏览器里点同一个按钮就是通的 —— 差别只在「请求由谁发出」：
 * WIS 校验的不只是 cookie，还有页面上下文里那份角色状态（changeAppRole
 * 落下去的是 session 内的当前角色，而不是一个可以带走的名值对）。
 *
 * <p>所以这里改成：先把 cookie 灌进系统 WebView，加载模块首页
 * （`/xsfw/sys/{app}/*default/index.do?THEME=purple`，它的内联 JS 会自己完成
 * getAppConfig → changeAppRole → setXgCommonAppRole 这一串），等页面加载完，
 * 再在页面里用 XHR 打业务接口。请求的 Origin / Referer / Cookie / 角色态
 * 全部与浏览器一致，网关就放行了。
 *
 * <p>★ 2026-11-11 修正（真机日志坐实）：原来靠 {@code onPageFinished} 注入，
 * 但模块首页加载完还要从 xgres.sdpt.edu.cn 拉 commonlib.js / appcore.js 与一堆
 * 子资源，onPageFinished 会被多次派发；更要命的是它**只保证 DOM 好了**，不保证
 * 页面内联的 getAppConfig → changeAppRole → location.href 重载这一串跑完了。
 * 结果有三个坏处：
 * <ul>
 *   <li>同一个 XHR 被注入 2~3 次（日志里「页面就绪，注入 XHR」重复三次）；</li>
 *   <li>角色还没落地就发业务请求，网关回 158 字节的
 *       {@code {"success":false,"code":"ResourceNotFound","data":{"referer":"null"}}}；</li>
 *   <li>页面重载把还没回包的 XHR 上下文销毁掉，回调永远不来，只能干等 25 秒超时。</li>
 * </ul>
 * 现在改成：只认 {@code onPageCommitVisible}（首屏可绘，真正的"页面上下文就绪"）
 * 作为一次性触发点，注入前先等 1.2 秒让内联角色流程跑完，并且加一道
 * 「跳转看门狗」—— 注入后若发生主框架跳转，立刻记一笔，下一次重试；
 * 同一份 target 最多重试 2 轮，总时长仍压在 25 秒预算内。
 *
 * <p>用法：**必须在后台线程调用**（内部会阻塞等待结果，最长 25 秒）。
 */
public final class XgBridge {

    private static final String XG_BASE = "https://xg.sdpt.edu.cn";
    private static final long TIMEOUT_MS = 40_000L;   // 整轮（含降级重试）上限
    private static final long LOAD_TIMEOUT_MS = 18_000L; // 单次页面加载上限

    /** 注入脚本前留给页面内联 getAppConfig→changeAppRole 链路的静默时间（含重载） */
    private static final long SETTLE_MS = 3_000L;

    /** 单次 target 最多重试轮数（页面在注入后被 location.href 重载时用得上） */
    private static final int MAX_ATTEMPTS = 2;

    /** 探针无回包后，等多久主动重载一次（兜底：页面既没重载也没就绪） */
    private static final long RELOAD_WAIT_MS = 2_500L;

    /** 轮询 window.__kbx 的间隔与最大次数（26 × 700ms ≈ 18 秒，覆盖 XHR 12 秒超时） */
    private static final long POLL_MS = 700L;
    private static final int POLL_MAX = 26;

    private XgBridge() { }

    /**
     * 在学工页面上下文里 POST 一个业务接口。
     *
     * @param appName 模块名，如 xshdapp / zhcptybbapp
     * @param path    以 / 开头的接口路径
     * @param body    form-urlencoded 请求体（可为空串）
     * @return 响应文本；超时或出错返回 null
     */
    public static String post(Context ctx, String appName, String path, String body) {
        String[] got = postMany(ctx, appName, new String[]{path}, new String[]{body}, null);
        return got.length == 0 ? null : got[0];
    }

    /**
     * 预热的同义入口：只把模块首页加载起来，让 WIS 自己完成
     * getAppConfig → changeAppRole → setXgCommonAppRole，
     * 不额外发业务 XHR。用于「先把角色态坐实，再批量打接口」的场景。
     *
     * @return true = 页面确实进入了模块首页（含 appName 且没有跳到 authserver）
     */
    public static boolean warm(Context ctx, String appName) {
        String[] got = postMany(ctx, appName, new String[0], new String[0], null);
        String out = got.length == 0 ? null : got[0];
        boolean ok = out != null && out.contains(appName);
        Logx.i(Logx.CAT_NET, "学工桥预热(" + appName + ")：" + (ok ? "成功" : "未确认") + " ["
                + (out == null ? -1 : out.length()) + "]");
        return ok;
    }

    /**
     * 在学工页面上下文里，按顺序 POST 若干接口，返回每个接口的响应文本。
     *
     * <p>一次只建一个 WebView：模块首页的加载 + 内联角色流程只付一次代价，
     * 后续接口复用同一个页面上下文，比"一个接口建一个 WebView"快一个数量级
     * （真机实测 3 个接口从 3×~3s 降到 ~3.6s 总计）。
     *
     * @param appName 模块名
     * @param paths   接口路径数组；空数组表示只预热不发请求
     * @param bodies  与 paths 一一对应的请求体；短于 paths 时后续补空串
     * @param report  可选的逐条进度回调（主线程），用于给 UI 显示"正在取第 n 项"
     * @return 与 paths 等长的数组；整体超时/失败时未完成的槽位为 null
     */
    public static String[] postMany(Context ctx, String appName, String[] paths,
                                    String[] bodies, Progress report) {
        final int n = paths == null ? 0 : paths.length;
        final String[] out = new String[Math.max(n, 1)];
        if (n == 0) {
            // 纯预热：只关心页面是否落地，把整页 HTML 放进 out[0]
            Bodies b = new Bodies(new String[]{""});
            runOnPage(ctx, appName, new String[0], b, out, report);
            return new String[]{out[0]};
        }
        Bodies b = new Bodies(bodies == null ? new String[0] : bodies);
        runOnPage(ctx, appName, paths, b, out, report);
        String[] r = new String[n];
        System.arraycopy(out, 0, r, 0, n);
        return r;
    }

    /** 逐条进度回调（主线程） */
    public interface Progress {
        void onItem(int index, int total, String path);
    }

    private static final class Bodies {
        final String[] a;
        Bodies(String[] a) { this.a = a == null ? new String[0] : a; }
        String get(int i) { return i < a.length && a[i] != null ? a[i] : ""; }
    }

    /**
     * 主流程：建 WebView → 灌 cookie → 加载模块首页 → 页面就绪后按序发 XHR。
     * 所有对 out 的写入都在主线程，最后用 latch 交回调用线程。
     */
    private static void runOnPage(final Context ctx, final String appName,
                                  final String[] paths, final Bodies bodies,
                                  final String[] out, final Progress report) {
        final Context app = ctx.getApplicationContext();
        final CountDownLatch latch = new CountDownLatch(1);
        final Handler main = new Handler(Looper.getMainLooper());
        final String index = XG_BASE + "/xsfw/sys/" + appName + "/*default/index.do?THEME=purple";

        main.post(() -> {
            final Runner r = new Runner(app, appName, index, paths, bodies, out, report, latch);
            r.start();
        });

        try {
            if (!latch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                Logx.w(Logx.CAT_NET, "学工桥超时：" + (paths.length == 0 ? "预热 " + appName
                        : join(paths)));
                main.post(XgBridge.WebViewHolder::destroyIfAny);
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            main.post(XgBridge.WebViewHolder::destroyIfAny);
            return;
        }
        main.post(XgBridge.WebViewHolder::destroyIfAny);
    }

    private static String join(String[] a) {
        StringBuilder sb = new StringBuilder();
        for (String s : a) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(s);
        }
        return sb.toString();
    }

    /** 一轮页面生命周期 = 一个 Runner 实例 */
    private static final class Runner extends WebViewClient {
        private final Context app;
        private final String appName;
        private final String indexUrl;
        private final String[] paths;
        private final Bodies bodies;
        private final String[] out;
        private final Progress report;
        private final CountDownLatch latch;

        private WebView wv;
        private int idx;
        private int attempt;
        private int missCount;      // 探针落空次数
        private boolean answered;   // 是否已经真的拿回过包（拿到就不再探测）
        private boolean done;       // 整体是否收工（防止多次 countDown）
        private boolean finished;   // 最后一轮页面加载完（用于超时兜底判断）
        private boolean loaded;     // 是否收到过任意一次就绪回调
        private long loadedAt;      // onPageCommitVisible 的时间
        private int blocked = 0;    // 被拦截的外链数
        private int resErr = 0;     // 子资源失败计数（只记前 12 条，避免刷屏）
        private int sent = -1;      // 已经发过 XHR 的条目下标（去重：多个探针只发一次）
        private final android.os.Handler h = new android.os.Handler(
                android.os.Looper.getMainLooper());

        Runner(Context app, String appName, String indexUrl, String[] paths, Bodies bodies,
               String[] out, Progress report, CountDownLatch latch) {
            this.app = app;
            this.appName = appName;
            this.indexUrl = indexUrl;
            this.paths = paths;
            this.bodies = bodies;
            this.out = out;
            this.report = report;
            this.latch = latch;
        }

        @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
        private boolean loadTimedOut;

        /**
         * 页面加载看门狗：LOAD_TIMEOUT_MS 内没收到 onPageStarted 就认为这次加载废了。
         *
         * <p>真机实测（用户 m00595）表现是『秒弹连不上校园服务』，比模拟器快得多 ——
         * 只有一种解释：桥根本没跑起来就提前收工了。宁可多重试一次也别干等。
         */
        private void watchLoad() {
            h.postDelayed(() -> {
                if (finished || done || loadTimedOut) return;
                loadTimedOut = true;
                if (answered) return;
                if (missCount < MAX_ATTEMPTS * 3) {
                    missCount++;
                    Logx.w(Logx.CAT_NET, "学工桥：页面加载超时（" + LOAD_TIMEOUT_MS
                            + "ms 无就绪回调），第 " + missCount + " 次降级重载");
                    try {
                        wv.stopLoading();
                        wv.loadUrl(indexUrl);
                    } catch (Throwable t) {
                        Logx.w(Logx.CAT_NET, "学工桥：降级重载失败：" + t);
                        finish();
                        return;
                    }
                    loadTimedOut = false;
                    watchLoad();
                    return;
                }
                Logx.w(Logx.CAT_NET, "学工桥：多次加载均无就绪回调，放弃本轮");
                finish();
            }, LOAD_TIMEOUT_MS);
        }

        void start() {
            try {
                wv = new WebView(app);
                WebSettings st = wv.getSettings();
                st.setJavaScriptEnabled(true);
                st.setDomStorageEnabled(true);
                st.setDatabaseEnabled(true);
                st.setUserAgentString(Net.userAgent() != null && Net.userAgent().contains("Windows")
                        ? Net.userAgent()
                        : "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36");
                st.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
                CookieManager.getInstance().setAcceptCookie(true);
                CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
                wv.addJavascriptInterface(new Sink(this), "KbXg");
                wv.setWebViewClient(this);
                // ★ 2026-11-11 第二十一轮诊断：真机上模块首页只渲染 8872 字节、
                //   innerText 全空（模拟器 63187 且正常），怀疑 WIS 的 appcore.js 等
                //   静态资源没加载成功。把 console 与子资源错误都打出来定位。
                wv.setWebChromeClient(new android.webkit.WebChromeClient() {
                    @Override
                    public boolean onConsoleMessage(android.webkit.ConsoleMessage m) {
                        if (m != null) Logx.i(Logx.CAT_NET, "学工桥JS控制台: "
                                + m.message() + " @" + m.lineNumber());
                        return true;
                    }
                });
                WebViewHolder.set(wv);
                // ★ 必须 attach 到一个真实窗口上。
                // 未 attach 的 WebView 虽然能加载页面、能跑页面自己的 JS
                // （日志里它一路跑到 SPA 路由 #/hdll），但
                // evaluateJavascript 的回调与 addJavascriptInterface 的桥都不保证送达 ——
                // Chromium 的 RenderProcessHost 在无宿主时会被降级调度。
                // 真机/模拟器实测：不 attach 时三次探针全部无回包，25 秒干等超时。
                WebViewHolder.attach(app, wv);
                // ★ 加载看门狗：真机上偶发 DLL/网络栈差异导致 loadUrl 后
                // onPageStarted 都不回调（模拟器不会），此时任何『就绪』回调
                // 都不会来，只能靠它降级。
                watchLoad();
                syncCookies(app);
                Logx.i(Logx.CAT_NET, "学工桥：加载同源空页 " + appName
                        + (paths.length == 0 ? "（预热）" : " 目标 " + paths.length + " 个接口"));
                // ★ 2026-11-11 第二十一轮（真机终局方案）：**不再加载 WIS 首页**。
                //   真机 WebView 156 上那个页面解析到一半就断了（探针实测：outerHTML
                //   尾部停在 `setTimeout(function(){...` 中间、innerText 全空、
                //   BH_UTILS/appcore 全 undefined），后面的模块初始化根本没跑，
                //   发出去的 XHR 拿不到任何模块上下文 → 网关一律 403。
                //   而我们真正需要的只有三件事：同源、正确 Referer、带上 cookie。
                //   loadDataWithBaseURL 三样都给：文档 URL 就是 indexUrl（Referer 天然正确），
                //   源是 xg.sdpt.edu.cn（XHR 同源放行），cookie 由 CookieManager 按请求 URL 发。
                // ★ 2026-11-11 第二十二轮复核：**同源空页方案证伪**。
                //   模拟器实测（04:06:13）加载空页后同样返回 2271 字节 403 页，
                //   而 02:35:14 加载真实 WIS 首页时是 200 / 7351 字节。
                //   说明 loadDataWithBaseURL 的文档虽同源，但不具备 WIS 的模块
                //   运行时上下文（WIS_CONFIG / appcore / 角色态都在页面脚本里建立的），
                //   网关按模块会话校验一律 403。这条路必须回退，改回加载真实首页。
                wv.loadUrl(indexUrl);
            } catch (Throwable t) {
                Logx.w(Logx.CAT_NET, "学工桥初始化失败：" + t);
                finish();
            }
        }

        // -------------------------------------------------- 生命周期

        /**
         * ★ 每完成一次主框架导航就重新武装注入，谁先拿到活页面就用谁。
         *
         * <p>2026-11-11 真机/模拟器日志坐实的坑：WIS 模块首页的内联脚本一定会
         * {@code getAppConfig → changeAppRole → location.href 重载}，
         * 之后还会走 SPA 路由跳到 {@code #/hdll}。一次加载会派发 3~4 次导航回调：
         * <pre>
         * 01:42:24.373 主框架跳转 → index.do?THEME=purple
         * 01:42:24.847 首屏就绪
         * 01:42:24.865 加载完成就绪
         * 01:42:25.713 加载完成就绪
         * 01:42:26.083 加载完成就绪 → index.do?THEME=purple#/hdll
         * 01:42:48.282 超时            ← 四次注入全被互相挤掉
         * </pre>
         *
         * <p>教训有两条：
         * <ol>
         *   <li>不能用「轮次号淘汰旧回调」—— 四次导航各排一次探针，
         *       每次都 {@code ++injectRound}，结果只有最后一次的 round 与字段相等，
         *       前三次的回包全被当作过期丢掉；最后一次若时机不对（SPA 路由切换中），
         *       就一条都活不下来。</li>
         *   <li>不能用一个布尔闸门"排期即占用"—— 导航会把闸门复位，
         *       复位后的新排期又和旧排期抢同一个标志，容易双双落空。</li>
         * </ol>
         *
         * <p>现在改成纯粹的「先到先得」：每次导航都排一次探针，探针不设过期，
         * 任何一次拿到有效页面就立刻发业务请求并置 {@code answered}；
         * 已经 answered 之后剩下的探针自然空转。
         */
        @Override
        public void onPageCommitVisible(WebView view, String url) {
            armInject(view, url, "首屏");
        }

        private void armInject(WebView view, String url, String why) {
            if (done || answered) return;
            loaded = true;
            loadTimedOut = false;
            loadedAt = SystemClock.uptimeMillis();
            Logx.i(Logx.CAT_NET, "学工桥：" + why + "就绪 " + url
                    + "，等 " + SETTLE_MS + "ms 让角色落地后探测");
            view.postDelayed(() -> {
                if (done || answered) return;
                probe(view);
            }, SETTLE_MS);
        }

        /**
         * 先探一次页面状态再决定要不要发业务请求。
         *
         * <p>探针同时是**活性证据**：只要 evaluateJavascript 有回调，
         * 就说明这个页面的 JS 上下文活着，后面注入的 XHR 也会被正常调度。
         * 探针拿不到回调（null/空）说明页面正在被重载 —— 但**不放弃**，
         * 因为其它排期中的探针还活着；只有当所有探针都用尽才主动重载。
         */
        private void probe(WebView view) {
            view.evaluateJavascript(
                    "(function(){try{return JSON.stringify({"
                            + "u:String(location.href||''),"
                            + "r:(document.body?document.body.innerHTML.length:0),"
                            + "x:(typeof XMLHttpRequest!=='undefined'),"
                            + "p:(document.body?(document.body.innerText||'').replace(/\s+/g,' ').substring(0,160):''),"
                            + "g:['jQuery','$','BH_UTILS','WIS_CONFIG','appcore','Vue','layui'].filter(function(k){return typeof window[k]!=='undefined'}).join(','),"
                            + "c:(document.cookie||'').length,"
                            + "h:(document.documentElement?document.documentElement.outerHTML.length:0),"
                            + "t:(document.documentElement?(document.documentElement.outerHTML||'').slice(-380):''),"
                            + "w:(function(){try{return String(window.roleId)+'|'+String(typeof window.WIS_EMAP_CONFIG)}catch(e){return '?'}})()"
                            + "});}catch(e){return '';}})()",
                    val -> {
                        if (done || answered) return;
                        String s = unquote(val);
                        if (s == null || s.isEmpty()) {
                            probeMissed(view);
                            return;
                        }
                        Logx.i(Logx.CAT_NET, "学工桥：探针 " + s);
                        if (s.contains("authserver") || s.contains("/login")) {
                            Logx.w(Logx.CAT_NET, "学工桥：页面落在登录页，会话已失效，放弃本模块");
                            finish();
                            return;
                        }
                        if (s.contains("\"x\":false")) {
                            // JS 环境还没建好，再等一轮
                            probeMissed(view);
                            return;
                        }
                        if (paths.length == 0) {
                            out[0] = s;
                            finish();
                        } else {
                            next();
                        }
                    });
        }

        /** 探针落空：计数；连着落空到上限就主动重载一次模块首页 */
        private void probeMissed(WebView view) {
            if (done || answered) return;
            final int n = ++missCount;
            Logx.w(Logx.CAT_NET, "学工桥：探针落空第 " + n + " 次（页面可能正在切换上下文）");
            if (n >= MAX_ATTEMPTS * 3) {
                Logx.w(Logx.CAT_NET, "学工桥：探针连续落空 " + n + " 次，放弃");
                finish();
                return;
            }
            if (n % 3 == 0 && wv != null) {
                view.postDelayed(() -> {
                    if (!done && !answered && wv != null) {
                        Logx.i(Logx.CAT_NET, "学工桥：主动重新加载模块首页（第 " + n + " 次落空后）");
                        wv.loadUrl(indexUrl);
                    }
                }, RELOAD_WAIT_MS);
            }
        }

        /**
         * 主框架跳转：页面在换上下文。
         *
         * <p>**不要**在这里重载整页 —— 页面自己在重载，再叠一次会把
         * WIS 的角色流程打断成死循环。导航后新的
         * {@code onPageCommitVisible/onPageFinished} 会各自排一次探针，
         * 谁先拿到活页面谁发请求。
         */
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            if (req != null && req.isForMainFrame() && !done && !answered) {
                String to = req.getUrl() == null ? "" : req.getUrl().toString();
                // ★ 2026-11-11 第二十一轮：WIS 首页的内联脚本会自己改
                //   location.href 再重载一遍自己（真机日志：同一 URL 连续 6 次
                //   「主框架跳转」，间隔 100~800ms）。XHR 已经发出去了，页面一销毁
                //   window.__kbx 跟着消失，轮询永远读到空 —— 表现就是
                //   `注入返回 ___KB_SENT___` 之后 20 秒死等，回退直连拿 403。
                //   注入成功后拦掉同址重载即可，其它跳转（登录页等）仍然放行。
                boolean samePage = to.equals(indexUrl) || to.equals(view.getUrl());
                if (sent >= 0 && samePage) {
                    Logx.i(Logx.CAT_NET, "学工桥：已注入，拦截同址重载 → " + to);
                    return true;
                }
                Logx.i(Logx.CAT_NET, "学工桥：主框架跳转 → " + to
                        + "，等新上下文就绪后重新探测");
            }
            return false;
        }

        /**
         * ★ 2026-11-11 第二十一轮（真机决定性差异）：
         * WIS 模块首页用 {@code document.write} **同步**写入百度地图 SDK：
         * {@code https://api.map.baidu.com/getscript?v=2.0&ak=...}。
         * 这个 eTLD+1 不同的外链是 parser-blocking 的 —— 请求不通时整个 HTML 解析
         * 停在那一行，后面的 {@code appcore.js} / 业务初始化全都不执行。
         *
         * <p>实测：模拟器上百度可达 → 页面 63187 字节、innerText 有内容、XHR 成功；
         * 真机上百度不可达 → 页面只有 8872 字节、innerText 全空、XHR 一律 403。
         * Chromium 的控制台原文就写着「parser-blocking ... MAY be blocked」。
         *
         * <p>处理：本地直接回一个空的 200，让 document.write 立刻走完，
         * 解析继续进行。地图 SDK 对活动列表/综测毫无用处。
         */
        @Override
        public android.webkit.WebResourceResponse shouldInterceptRequest(
                WebView view, WebResourceRequest req) {
            try {
                if (req != null && req.getUrl() != null) {
                    String host = req.getUrl().getHost();
                    String path = req.getUrl().getPath() == null ? "" : req.getUrl().getPath();
                    if (host != null && host.endsWith("sdpt.edu.cn") && resErr < 40) {
                        boolean key = path.contains("index.do") || path.endsWith("appcore.js")
                                || path.endsWith("commonlib.js") || path.contains("indexmenu")
                                || path.contains("studentActionApply");
                        if (key) {
                            resErr++;
                            StringBuilder ck = new StringBuilder();
                            java.util.Map<String, String> rh = req.getRequestHeaders();
                            for (String k : new String[]{"Cookie", "Referer", "User-Agent"}) {
                                String v = rh == null ? null : rh.get(k);
                                if (v != null) ck.append(k).append('=').append(head(v, 130)).append(' ');
                            }
                            Logx.i(Logx.CAT_NET, "学工桥：WIS请求 " + path + " | " + ck);
                        }
                    }
                    // ★ 2026-11-11 第二十三轮：**百度外链拦截方案证伪**。
                    //   拦截后 WebView 里页面解析永远停在 document.write 那一行
                    //   （探针实测 r=8872 / h=10569，两机完全一致；未拦截时是 63187），
                    //   因为 parser-blocking 的跨站脚本被换成空 200 后，Chromium
                    //   既不继续解析也不报错，DOM 就永久截断在脚本中间。
                    //   改回放行，但仍打日志以便观察。
                    if (host != null && (host.endsWith("api.map.baidu.com")
                            || host.endsWith("map.baidu.com")
                            || host.endsWith("hm.baidu.com")
                            || host.endsWith("bdimg.com"))) {
                        if (blocked < 20) {
                            blocked++;
                            Logx.i(Logx.CAT_NET, "学工桥：放行外链 " + host
                                    + req.getUrl().getPath());
                        }
                    }
                }
            } catch (Throwable ignored) { }
            return null;
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest req, android.webkit.WebResourceError err) {
            if (req != null && !req.isForMainFrame() && !done) {
                if (resErr < 12) {
                    resErr++;
                    Logx.w(Logx.CAT_NET, "学工桥：子资源失败 " + req.getUrl()
                            + " / " + (err == null ? "-" : err.getDescription()));
                }
            }
            if (req != null && req.isForMainFrame() && !done) {
                Logx.w(Logx.CAT_NET, "学工桥：主框架加载失败 " + req.getUrl()
                        + " / " + (err == null ? "-" : err.getDescription()));
                finish();
            }
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            finished = true;
            if (!done && !answered) {
                armInject(view, url, "加载完成");
            }
        }

        // -------------------------------------------------- 逐条请求

        private void next() {
            if (done) return;
            if (idx >= paths.length) {
                finish();
                return;
            }
            final int i = idx;
            final String path = paths[i];
            if (report != null) {
                try { report.onItem(i, paths.length, path); } catch (Throwable ignored) { }
            }
            // 三个排期中的探针会同时走到这里（首屏 + 两次 onPageFinished），
            // 用发出标记去重：同一条接口只真正发一次 XHR。
            if (sent == i) return;
            sent = i;
            final String script = buildScript(path, bodies.get(i));
            Logx.i(Logx.CAT_NET, "学工桥：注入 " + path + "（脚本 " + script.length() + " 字符）");
            wv.evaluateJavascript(script, val -> {
                Logx.i(Logx.CAT_NET, "学工桥：注入返回 " + head(val, 120));
                if (val != null && val.contains("___KB_ERR___")) {
                    Logx.w(Logx.CAT_NET, "学工桥：脚本在页面内抛错 " + head(val, 200));
                    onText("");
                    return;
                }
                pollResult(0);
            });
        }

        /**
         * 轮询页面里的 {@code window.__kbx} 取回包。
         *
         * <p>为什么用轮询而不是 {@code @JavascriptInterface} 回调：
         * 实测在"隐藏 WebView + 注入脚本"这个组合下，
         * {@code addJavascriptInterface} 注册的 {@code KbXg} 在页面里
         * {@code typeof} 是 {@code undefined} —— 桥根本没注进去，
         * 于是脚本第一句就抛 ReferenceError，整段返回 null。
         * 而 {@code evaluateJavascript} 的 ResultCallback 是可靠的
         * （探针三次全部回包可证），所以把"发请求"和"取结果"都压在它上面。
         */
        private void pollResult(int n) {
            if (done || answered) return;
            if (n > POLL_MAX) {
                Logx.w(Logx.CAT_NET, "学工桥：轮询 " + n + " 次仍无结果");
                onText("");
                return;
            }
            h.postDelayed(() -> {
                if (done || answered) return;
                if (wv == null) { onText(""); return; }
                wv.evaluateJavascript(
                        "(function(){try{if(!window.__kbx)return '';"
                                + "return JSON.stringify(window.__kbx);}catch(e){return '';}})()",
                        val -> {
                            if (done || answered) return;
                            String s = unquote(val);
                            if (s == null || s.isEmpty()) { pollResult(n + 1); return; }
                            Logx.i(Logx.CAT_NET, "学工桥：结果 " + head(s, 120));
                            String text = field(s, "t");
                            onText(text);
                        });
            }, POLL_MS);
        }

        /** 从 {"s":200,"t":"..."} 里取 t 字段的原始文本（已做 JSON 反转义） */
        private static String field(String json, String key) {
            try {
                org.json.JSONObject o = new org.json.JSONObject(json);
                return o.optString(key, "");
            } catch (Throwable t) {
                return "";
            }
        }

        /**
         * 一条接口拿到回包。
         *
         * <p>{@code answered} 只在本条**真的拿到非空页面响应**后才置 true ——
         * 它是"页面上下文确实活着并且业务请求确实发出去了"的证据，
         * 一旦成立，其余排期中的探针全部空转，避免重复打接口。
         */
        void onText(String text) {
            if (done) return;
            if (text != null && !text.isEmpty()) answered = true;
            final int i = idx;
            out[i] = text;
            Logx.i(Logx.CAT_NET, "学工桥返回[" + (text == null ? -1 : text.length()) + "] "
                    + head(text, 160));
            idx++;
            if (idx >= paths.length) finish();
            else {
                answered = false;   // 下一条接口重新允许探针裁决
                next();
            }
        }

        private void finish() {
            if (done) return;
            done = true;
            try {
                if (wv != null) {
                    wv.setWebViewClient(null);
                    wv.loadUrl("about:blank");
                }
            } catch (Throwable ignored) { }
            latch.countDown();
        }
    }

    /**
     * 把 OkHttp 侧已经建立的学工 cookie 灌进系统 WebView，省掉重复登录。
     *
     * <p>★ 2026-11-11 第二十一轮修复（真机实证）：
     * 旧实现用 {@code cm.setCookie(url, "k=v")} 裸写法，三处 url 各灌一遍 → WebView 按
     * 传入 url 的路径存成三条不同 path 的 {@code _WEU}。请求时一起发出
     * {@code Cookie: _WEU=a; _WEU=b}，金智网关判会话冲突，把主框架 302 打回
     * authserver 登录页（日志：`页面落在登录页，会话已失效` → 直连 403）。
     * 现在改为 {@link Net#exportCookiesFor}：导出带 {@code Path=/Domain/Secure} 的完整
     * Set-Cookie 形态，只往 {@code XG_BASE + "/"} 这一处灌，让 WebView 自己按属性归档。
     */
    private static void syncCookies(Context ctx) {
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            // ★ 导出 url 必须是 /xsfw/ 而不是 /：Cookie.matches 要求「请求路径以 cookie path
            //   开头」，用 / 作 url 时 Path=/xsfw/ 的那条 _WEU **匹配不上**，导不出来；
            //   而 /xsfw/ 能同时匹配 Path=/ 和 Path=/xsfw/ 两组（loadForRequest 内部按
            //   名字去重、path 长者优先），拿到的正是模块需要的完整会话。
            String scope = XG_BASE + "/xsfw/";
            // ★ 必须先清空：CookieManager 的 cookie 落盘在
            //   /data/data/<pkg>/app_webview/Cookies，是**跨进程持久化**的。
            //   每次 syncCookies 只往上追加，上一版 App 灌进去的 Path=/ 老 _WEU
            //   会一直留着，与新灌的 Path=/xsfw/ 那条并存 → 请求头变成
            //   `Cookie: _WEU=a; _WEU=b`，金智网关判会话冲突，把主框架 302 打回
            //   authserver 登录页（真机实证：回读就是两条 _WEU，值还不一样）。
            //   本 App 只有学工用 WebView，整表清空是安全的。
            cm.removeAllCookies(null);
            cm.flush();
            java.util.List<String> all = Net.exportCookiesFor(scope);
            for (String c : all) {
                cm.setCookie(scope, c);
            }
            cm.flush();
            StringBuilder names = new StringBuilder();
            for (String c : all) {
                int eq = c.indexOf('=');
                names.append(eq > 0 ? c.substring(0, eq) : c).append(' ');
            }
            Logx.i(Logx.CAT_NET, "学工桥：已向 WebView 灌入 " + all.size() + " 条 cookie " + names);
            String back = cm.getCookie(scope);
            Logx.i(Logx.CAT_NET, "学工桥：WebView 侧回读 → " + (back == null ? "空" : back));
        } catch (Throwable t) {
            Logx.w(Logx.CAT_NET, "学工桥同步 cookie 失败：" + t);
        }
    }

    /**
     * 在页面里发一次 XHR。
     *
     * <p>注意：**不能带自定义的 Origin 头** —— 浏览器禁止页面自己设 Origin，
     * 强行设置会被当作非法请求。这里的 XHR 由页面自己发出，Origin 天然就是
     * `https://xg.sdpt.edu.cn`，正是网关要的那个值。
     */
    /**
     * 注入脚本：只负责在页面里发一次 XHR 并把结果存到 {@code window.__kbx}。
     *
     * <p><b>刻意不用 @JavascriptInterface 桥回调</b>。实测该桥在这个场景下
     * 完全不可用（{@code typeof KbXg === 'undefined'}，且失败时还会把整段脚本
     * 抛成 null 返回值）—— 原因见 {@link #pollResult(int)} 的注释。
     *
     * <p>注意：**不能带自定义的 Origin 头** —— 浏览器禁止页面自己设 Origin，
     * 强行设置会被当作非法请求。这里的 XHR 由页面自己发出，Origin 天然就是
     * `https://xg.sdpt.edu.cn`，正是网关要的那个值。
     */
    private static String buildScript(String path, String body) {
        String p = js(path);
        String b = js(body == null ? "" : body);
        return "(function(){try{"
                + "window.__kbx=null;"
                + "var x=new XMLHttpRequest();"
                + "x.open('POST','" + p + "',true);"
                + "x.setRequestHeader('Content-Type','application/x-www-form-urlencoded; charset=utf-8');"
                + "x.setRequestHeader('X-Requested-With','XMLHttpRequest');"
                + "x.onreadystatechange=function(){try{if(x.readyState===4){"
                + "  window.__kbx={s:x.status,t:(x.responseText||'')};"
                + "}}catch(e0){window.__kbx={s:-1,t:'js-error: '+e0};}};"
                + "x.onerror=function(){try{window.__kbx={s:-2,t:''};}catch(e1){}};"
                + "x.ontimeout=function(){try{window.__kbx={s:-3,t:''};}catch(e2){}};"
                + "x.timeout=12000;"
                + "x.send('" + b + "');"
                + "return '___KB_SENT___';"
                + "}catch(e){return '___KB_ERR___'+e;}})();";
    }

    private static String js(String s) {
        return s.replace("\\", "\\\\").replace("'", "\\'")
                .replace("\n", "\\n").replace("\r", "");
    }

    /** evaluateJavascript 回的是 JSON 字符串字面量（带引号 + 转义），这里还原 */
    private static String unquote(String v) {
        if (v == null) return "";
        String s = v;
        if (s.length() >= 2 && s.charAt(0) == '"' && s.charAt(s.length() - 1) == '"') {
            s = s.substring(1, s.length() - 1);
            StringBuilder sb = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c != '\\' || i == s.length() - 1) { sb.append(c); continue; }
                char n = s.charAt(++i);
                switch (n) {
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (i + 4 < s.length()) {
                            try {
                                sb.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                                i += 4;
                            } catch (Exception e) { sb.append("\\u"); }
                        }
                        break;
                    default: sb.append(n);
                }
            }
            return sb.toString();
        }
        return s;
    }

    private static String head(String s, int n) {
        if (s == null) return "null";
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= n ? t : t.substring(0, n) + "…";
    }

    /** JS 回调入口 */
    static final class Sink {
        private final Runner r;

        Sink(Runner r) {
            this.r = r;
        }

        @JavascriptInterface
        public void done(String text) {
            r.onText(text);
        }

        /** 诊断通道：页面侧每一步都回一行，日志里能看到卡在哪 */
        @JavascriptInterface
        public void trace(String msg) {
            Logx.i(Logx.CAT_NET, "学工桥JS: " + msg);
        }
    }

    /**
     * 持有当前 WebView，并把它挂到一个 1×1 的不可见窗口上。
     *
     * <p>为什么必须挂窗口：Chromium 的 renderer 在没有宿主视图时会走降级调度，
     * {@code evaluateJavascript} 的回调与 {@code @JavascriptInterface} 的调用
     * **都可能永远不送达**。实测表现极具迷惑性 —— 页面自己的 JS 照跑
     * （日志里一路跑到 SPA 路由 {@code #/hdll}），但我们注入的探针一条回包都没有，
     * 只能干等 25 秒超时，看起来像"网关拒绝"。
     *
     * <p>挂载方式用 {@code WindowManager} 加一个 1px 透明窗口，
     * 不进入 Activity 栈、不抢焦点、不影响用户可见界面。
     */
    static final class WebViewHolder {
        private static WebView ref;
        private static android.view.View host;
        private static android.view.WindowManager wm;

        static void set(WebView wv) {
            ref = wv;
        }

        /**
         * 主线程调用：把 WebView 挂到某个真实窗口上。三级降级，每级都留日志。
         *
         * <p>为什么必须挂窗口：Chromium 的 renderer 在没有宿主视图时会走降级调度，
         * {@code evaluateJavascript} 的回调与 {@code @JavascriptInterface} 的调用
         * **都可能永远不送达**。实测（模拟器）三次探针零回包 —— 页面自己的 JS
         * 却在正常跑（一路到 SPA 路由 {@code #/hdll}），极具迷惑性。
         */
        static void attach(Context app, WebView wv) {
            // 一级：悬浮窗。可以直接画到屏幕外，最干净。
            if (attachOverlay(app, wv)) return;
            // 二级：塞进前台 Activity 的 content。不需要任何权限，但要求有 Activity。
            if (attachToActivity(wv)) return;
            // 三级：塞进一个刚创建的透明 Activity。连前台 Activity 都没有时的最后手段。
            attachToOwnActivity(app, wv);
        }

        /** 一级：1×1 透明悬浮窗，坐标画在屏幕外 */
        private static boolean attachOverlay(Context app, WebView wv) {
            try {
                if (android.os.Build.VERSION.SDK_INT >= 23
                        && !android.provider.Settings.canDrawOverlays(app)) {
                    Logx.w(Logx.CAT_NET, "学工桥：没有悬浮窗权限（SYSTEM_ALERT_WINDOW），"
                            + "跳过一级挂载 —— 这不影响功能，会走 Activity 宿主");
                    return false;
                }
                wm = (android.view.WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
                if (wm == null) return false;
                android.view.ViewGroup wrap = new android.widget.FrameLayout(app);
                wrap.addView(wv, new android.widget.FrameLayout.LayoutParams(1, 1));
                android.view.WindowManager.LayoutParams lp =
                        new android.view.WindowManager.LayoutParams(
                                1, 1,
                                android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                        | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                        | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                                android.graphics.PixelFormat.TRANSLUCENT);
                lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
                lp.x = -2;
                lp.y = -2;
                wm.addView(wrap, lp);
                host = wrap;
                Logx.i(Logx.CAT_NET, "学工桥：WebView 已挂载到不可见窗口（一级）");
                return true;
            } catch (Throwable t) {
                Logx.w(Logx.CAT_NET, "学工桥：一级挂载失败（" + t + "），降级到 Activity 宿主");
                return false;
            }
        }

        /** 二级：塞进前台 Activity 的 android.R.id.content，1×1、alpha 0 */
        private static boolean attachToActivity(WebView wv) {
            try {
                android.app.Activity a = CurrentActivity.get();
                if (a == null || a.isFinishing()) {
                    Logx.w(Logx.CAT_NET, "学工桥：二级挂载没有可用前台 Activity，继续降级");
                    return false;
                }
                android.view.ViewGroup root = (android.view.ViewGroup) a.getWindow()
                        .getDecorView().findViewById(android.R.id.content);
                if (root == null) return false;
                android.widget.FrameLayout fl = new android.widget.FrameLayout(a);
                fl.setAlpha(0f);
                fl.addView(wv, new android.widget.FrameLayout.LayoutParams(1, 1));
                root.addView(fl, 1, 1);
                host = fl;
                Logx.i(Logx.CAT_NET, "学工桥：WebView 已挂到 Activity 宿主（二级）");
                return true;
            } catch (Throwable t) {
                Logx.w(Logx.CAT_NET, "学工桥：二级挂载失败（" + t + "），继续降级");
                return false;
            }
        }

        /** 三级：自己起一个全透明、1×1、不可交互的 Activity 当宿主 */
        private static void attachToOwnActivity(Context app, WebView wv) {
            try {
                android.content.Intent i = new android.content.Intent(app, HostActivity.class);
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                        | android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION
                        | android.content.Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
                app.startActivity(i);
                HostActivity.pending = wv;
                host = null;
                Logx.i(Logx.CAT_NET, "学工桥：已拉起 HostActivity 作宿主（三级），"
                        + "WebView 将在其 onCreate 里被挂上");
            } catch (Throwable t) {
                Logx.w(Logx.CAT_NET, "学工桥：三级挂载也失败（" + t + "），"
                        + "WebView 将裸跑 —— 注入回调可能完全收不到");
            }
        }

        static void destroyIfAny() {
            if (ref != null) {
                try {
                    ref.loadUrl("about:blank");
                    ref.destroy();
                } catch (Throwable ignored) { }
                ref = null;
            }
            if (host != null && wm != null) {
                try {
                    wm.removeView(host);
                } catch (Throwable ignored) { }
            }
            host = null;
            HostActivity.finishIfAny();
        }
    }

    /**
     * 三级挂载用的宿主 Activity：全透明、1×1、不可交互，只为了让 WebView 有个窗口。
     *
     * <p>这个 Activity 不进最近任务、没有动画、`excludeFromRecents`，
     * 用户唯一可能察觉的是极短一次闪动。
     */
    public static final class HostActivity extends android.app.Activity {
        static WebView pending;
        private static HostActivity current;

        @Override
        protected void onCreate(@androidx.annotation.Nullable android.os.Bundle s) {
            super.onCreate(s);
            current = this;
            try {
                android.view.Window w = getWindow();
                w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(
                        android.graphics.Color.TRANSPARENT));
                w.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
                setFinishOnTouchOutside(true);
                android.widget.FrameLayout fl = new android.widget.FrameLayout(this);
                fl.setAlpha(0f);
                if (pending != null) {
                    WebView v = pending;
                    pending = null;
                    if (v.getParent() != null) {
                        ((android.view.ViewGroup) v.getParent()).removeView(v);
                    }
                    fl.addView(v, new android.widget.FrameLayout.LayoutParams(1, 1));
                    Logx.i(Logx.CAT_NET, "学工桥：WebView 已挂到 HostActivity（三级）");
                }
                setContentView(fl, new android.view.ViewGroup.LayoutParams(1, 1));
            } catch (Throwable t) {
                Logx.w(Logx.CAT_NET, "学工桥：HostActivity 挂载失败：" + t);
                finish();
            }
        }

        static void finishIfAny() {
            HostActivity a = current;
            current = null;
            if (a != null) {
                try {
                    a.finish();
                } catch (Throwable ignored) { }
            }
        }
    }

    /** 记录当前在前台的 Activity，供 WebView 无窗口时兜底挂载 */
    public static final class CurrentActivity {
        private static final java.util.concurrent.atomic.AtomicReference<android.app.Activity> REF
                = new java.util.concurrent.atomic.AtomicReference<>();

        public static void set(android.app.Activity a) { REF.set(a); }

        public static android.app.Activity get() { return REF.get(); }
    }
}
