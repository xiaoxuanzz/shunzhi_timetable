package cn.edu.sdpt.kebiao.net;

import android.content.Context;
import android.util.Log;

import cn.edu.sdpt.kebiao.core.Logx;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import cn.edu.sdpt.kebiao.core.CampusException;
import cn.edu.sdpt.kebiao.core.Config;
import cn.edu.sdpt.kebiao.core.Jwt;
import cn.edu.sdpt.kebiao.core.Sm2;
import cn.edu.sdpt.kebiao.core.TokenStore;

import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 学校接口客户端 —— 桌面版 campus_api.py 的 Android 移植。
 *
 * 流程与 Python 版逐条对应：
 *   1. POST /sm2_key                     → publicKey, code
 *   2. GET  /captcha                     → 验证码（学校按风险要求时才需要）
 *   3. POST /rest_token                  → access_token（密码 SM2 加密）
 *   4. GET  /sso/go_df4e...              → 跟随跳转链 → 移动教务 JWT
 *   5. POST /njwhd/getXnxqList           → 学期列表
 *   6. POST /njwhd/Get_sjkbms            → 节次模式 kbjcmsid
 *   7. POST /njwhd/student/curriculum    → 课表
 *
 * 所有方法都是阻塞调用，必须在后台线程执行。
 */
public final class ApiClient {

    private static final String TAG = "ApiClient";
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final MediaType FORM = MediaType.parse("application/x-www-form-urlencoded");

    /** JS 跳转的 4 条正则，顺序不能变（与 App / Python 版一致） */
    private static final Pattern[] JS_REDIRECT = {
            Pattern.compile("window\\.location\\.href\\s*=\\s*['\"]([^'\"]+)['\"]", Pattern.CASE_INSENSITIVE),
            Pattern.compile("location\\.href\\s*=\\s*['\"]([^'\"]+)['\"]", Pattern.CASE_INSENSITIVE),
            Pattern.compile("window\\.location\\s*=\\s*['\"]([^'\"]+)['\"]", Pattern.CASE_INSENSITIVE),
            Pattern.compile("location\\s*=\\s*['\"]([^'\"]+)['\"]", Pattern.CASE_INSENSITIVE),
    };

    /** 正文里 ?token= / &token= 的兜底扫描 */
    private static final Pattern TOKEN_PARAM =
            Pattern.compile("[?&](?:token|Token)=(ey[A-Za-z0-9._\\-]{10,})");

    /** 账号选择页链接 */
    private static final Pattern ANCHOR = Pattern.compile(
            "<a\\b[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private final Context ctx;
    private final TokenStore store;
    private final okhttp3.OkHttpClient http;

    private volatile List<JSONObject> termCache;
    private volatile String periodMode;

    public ApiClient(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.store = new TokenStore(this.ctx);
        this.http = Net.client(this.ctx);
    }

    public TokenStore store() { return store; }

    /** 供 LoginActivity 的 proxyRestToken 使用 */
    public okhttp3.OkHttpClient httpClient() { return http; }

    // ------------------------------------------------------------ 底层

    private String call(Request req) throws IOException {
        try (Response resp = http.newCall(req).execute()) {
            ResponseBody rb = resp.body();
            String text = rb == null ? "" : rb.string();
            // 401/403 也要拿到正文给上层判读，所以不在此抛异常
            lastStatus = resp.code();
            if (lastStatus != 200) {
                Logx.w(Logx.CAT_NET, "HTTP " + lastStatus + ": " + req.url() + " 响应=" + brief(text));
            }
            return text;
        }
    }

    private int lastStatus = 0;

    private String get(String url, Map<String, String> headers) throws IOException {
        Request.Builder b = new Request.Builder().url(url).get()
                .header("User-Agent", Config.UA);
        applyHeaders(b, headers);
        return call(b.build());
    }

    private String postJson(String url, String body, Map<String, String> headers) throws IOException {
        Request.Builder b = new Request.Builder().url(url)
                .post(RequestBody.create(body, JSON))
                .header("User-Agent", Config.UA)
                .header("Content-Type", "application/json; charset=utf-8");
        applyHeaders(b, headers);
        return call(b.build());
    }

    private String postForm(String url, Map<String, String> headers) throws IOException {
        Request.Builder b = new Request.Builder().url(url)
                .post(RequestBody.create("", FORM))
                .header("User-Agent", Config.UA);
        applyHeaders(b, headers);
        return call(b.build());
    }

    private void applyHeaders(Request.Builder b, Map<String, String> headers) {
        if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) {
            b.header(e.getKey(), e.getValue());
        }
    }

    /** 把响应文本转成 JSONObject。如果返回的是数组，包一层 {"data":[...]} */
    private JSONObject jsonOf(String text) {
        try {
            return new JSONObject(text);
        } catch (Exception e) {
            try {
                // 移动教务有些接口直接返回 JSON 数组（如学期列表）
                JSONArray arr = new JSONArray(text);
                JSONObject wrapper = new JSONObject();
                wrapper.put("data", arr);
                wrapper.put("code", "1");
                return wrapper;
            } catch (Exception e2) {
                return null;
            }
        }
    }

    private static Map<String, String> h(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    // ------------------------------------------------------------ 1. SM2 公钥

    /** @return [publicKey, sm2Code] */
    public String[] fetchSm2Key() throws CampusException {
        try {
            String text = postJson(Config.AUTH_BASE + "/api/public/bff/v1.2/sm2_key", "",
                    h("Referer", Config.AUTH_BASE + "/frontend/login",
                      "Accept", "application/json"));
            JSONObject obj = jsonOf(text);
            JSONObject data = obj == null ? null : obj.optJSONObject("data");
            String pk = data == null ? null : data.optString("publicKey", null);
            if (pk == null) throw new CampusException("获取 SM2 公钥失败",
                    lastStatus, brief(text), false);
            return new String[]{pk, data.optString("code", null)};
        } catch (IOException e) {
            throw new CampusException("网络错误：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------ 2. 验证码

    /** @return [capCode, pngBytes] */
    public Object[] fetchCaptcha() throws CampusException {
        try {
            String url = Config.AUTH_BASE + "/api/public/bff/v1.2/one_time_login/captcha"
                    + "?_enterprise_id=" + Config.ENTERPRISE_ID
                    + "&timestamp=" + System.currentTimeMillis();
            String text = get(url, h("Referer", Config.AUTH_BASE + "/frontend/login",
                                      "Accept", "application/json"));
            JSONObject obj = jsonOf(text);
            JSONObject data = obj == null ? null : obj.optJSONObject("data");
            String img = data == null ? null : data.optString("captcha", null);
            if (img == null) throw new CampusException("获取验证码失败", lastStatus, brief(text), false);
            return new Object[]{data.optString("code", null),
                    android.util.Base64.decode(img, android.util.Base64.DEFAULT)};
        } catch (IOException e) {
            throw new CampusException("网络错误：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------ 3. 学号密码登录

    /**
     * 备用登录方式：SM2 加密密码提交 /rest_token。
     * 成功后把 access_token 存进 TokenStore，供 SSO 静默续期使用。
     */
    public String login(String username, String password,
                        String capCode, String capText) throws CampusException {
        String[] kp = fetchSm2Key();
        String enc;
        try {
            enc = Sm2.encryptB64(kp[0], password);
        } catch (Exception e) {
            throw new CampusException("密码加密失败：" + e.getMessage());
        }

        JSONObject payload = new JSONObject();
        try {
            payload.put("client_id", Config.CLIENT_ID);
            payload.put("grant_type", "password");
            payload.put("scope", "read");
            payload.put("username", username);
            payload.put("password", enc);
            payload.put("_enterprise_id", Config.ENTERPRISE_ID);
            payload.put("sm2_code", kp[1] == null ? "" : kp[1]);
            payload.put("auto_login", false);
            if (capCode != null && capText != null && !capText.isEmpty()) {
                payload.put("cap_code", capCode);
                payload.put("cap_text", capText);
            }
        } catch (Exception ignored) { }

        try {
            String text = postJson(Config.AUTH_BASE + "/api/public/bff/v1.2/rest_token",
                    payload.toString(),
                    h("Referer", Config.AUTH_BASE + "/frontend/login", "Accept", "application/json"));
            JSONObject obj = jsonOf(text);
            JSONObject data = obj == null ? null : obj.optJSONObject("data");
            String token = data == null ? null : data.optString("access_token", null);
            if (token == null) {
                String[] mc = loginErrorMessage(obj, lastStatus, text);
                throw new CampusException(mc[0], lastStatus, brief(text), "1".equals(mc[1]));
            }
            store.setAuthToken(token);
            store.setUsername(username);
            termCache = null;
            periodMode = null;
            return token;
        } catch (IOException e) {
            throw new CampusException("网络错误：" + e.getMessage());
        }
    }

    /**
     * 返回 [中文说明, "1"=需要验证码]。判定完全照搬 App：
     * invalid_captcha / Bad credentials / login_failed_will_lock_N 三种都要验证码。
     * 注意 will_lock_N 是"再错 N 次才锁"，不是已锁。
     */
    static String[] loginErrorMessage(JSONObject obj, int status, String raw) {
        if (obj == null) return new String[]{"登录失败 (HTTP " + status + ")", "0"};
        JSONObject data = obj.optJSONObject("data");
        if (data == null) data = new JSONObject();
        String desc = data.optString("error_description", "");
        String err = data.optString("error", "");
        String msg = obj.optString("message", "");
        String low = (desc + " " + err + " " + msg).toLowerCase();

        if ("invalid_captcha".equals(desc) || low.contains("invalid_captcha"))
            return new String[]{"验证码错误或已过期，请重新输入", "1"};
        if (desc.startsWith("login_failed_will_lock_") || low.contains("will_lock")) {
            Matcher m = Pattern.compile("will_lock_(\\d+)").matcher(desc);
            if (m.find())
                return new String[]{"学号或密码错误，还可以再试 " + m.group(1)
                        + " 次（再失败账号会被锁定）", "1"};
            return new String[]{"学号或密码错误，多次失败会锁定账号", "1"};
        }
        if (low.contains("bad credentials") || low.contains("invalid_password"))
            return new String[]{"学号或密码错误", "1"};
        if (low.contains("locked"))
            return new String[]{"账号已被锁定，请联系学校信息中心解锁", "0"};
        if (low.contains("unauthorized"))
            return new String[]{"认证失败，请检查学号密码", "0"};
        String shown = !msg.isEmpty() ? msg : (!desc.isEmpty() ? desc : err);
        if (shown.isEmpty()) shown = "登录失败 (HTTP " + status + ")";
        return new String[]{shown, "0"};
    }

    // ------------------------------------------------------------ 4. SSO 换课表 token

    /**
     * 跟随 SSO 跳转链，把移动教务 JWT 截回来。
     *
     * @param cookieHeader 访问 authserver 时带的 Cookie。
     *                     传 null 时用已存的 access_token 造 IDP_SEC_TOKEN。
     */
    public String fetchMobileToken(String cookieHeader) throws CampusException {
        String ck = cookieHeader;
        if (ck == null) {
            String at = store.authToken();
            if (at == null) throw new CampusException("尚未登录，无法获取课表 Token");
            ck = "IDP_SEC_TOKEN=" + at;
        }

        String url = Config.MOBILE_SSO_URL;
        String finalUrl = url;
        int status = 0;
        String body = "";
        List<String> seen = new ArrayList<>();

        try {
            for (int hop = 0; hop <= Config.MAX_HOPS; hop++) {
                if (seen.contains(url)) break;
                seen.add(url);

                Request.Builder rb0 = new Request.Builder().url(url).get()
                        .header("User-Agent", Config.UA)
                        .header("Referer", Config.AUTH_BASE + "/frontend/enduser/")
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,"
                                + "image/avif,image/webp,image/apng,*/*;q=0.8")
                        .header("Upgrade-Insecure-Requests", "1");

                // 会话 Cookie 只发给统一认证自己。
                // 跳转链后面会走到 ydjw / xg 等主机，把长期凭据顺手发过去既没必要也危险
                // （桌面版的 CookieJar 是按域名存的，天然不会漏；这里必须显式限定）。
                if (hostOf(url).endsWith("authserver.sdpt.edu.cn")) {
                    // ⚠ 关键：必须塞进 CookieJar。
                    // OkHttp 只要 Jar 里能取到该主机 cookie，就会用 Jar 覆盖手写的 Cookie 头
                    // （/sm2_key 下发的 JSESSIONID 让 Jar 永远非空），光 header() 等于没发，
                    // 服务端看不到 IDP_SEC_TOKEN → SSO 直接 401/跳登录页。
                    // 桌面版是 cookieJar.set_cookie()，校园助手是 cookieJar.saveFromResponse()，同理。
                    Net.putCookies(url, ck);
                    rb0.header("Cookie", ck);   // 保底：万一 Jar 还是空的也能带出去
                }

                String loc = null;
                try (Response resp = http.newCall(rb0.build()).execute()) {
                    status = resp.code();
                    loc = resp.header("Location");
                    // 只取 cookie 名，不取值 —— 名字不是凭据，但能看出会话到底有没有被换掉
                    List<String> scNames = new ArrayList<>();
                    for (String sc : resp.headers("Set-Cookie")) {
                        int eq = sc.indexOf('=');
                        if (eq > 0) scNames.add(sc.substring(0, eq).trim());
                    }
                    ResponseBody rb = resp.body();
                    body = rb == null ? "" : rb.string();
                    Logx.i(Logx.CAT_NET, "SSO跳转[" + hop + "]: " + status + " → " + loc);
                    // 上面那行的 URL 会被 Logx 的"长串脱敏"整条打码（host/path 也没了），
                    // 所以单独再记一行"短到不会被脱敏"的路由信息：主机 + 路径前 60 字符。
                    Logx.i(Logx.CAT_NET, "SSO路由[" + hop + "]: 请求=" + routeOf(url)
                            + " 下一跳=" + routeOf(loc == null ? null : resolve(url, loc))
                            // 写成 "Cookie名" 而不是 "Set-Cookie"：后者会被 Logx 的
                            // token|password|cookie= 脱敏规则连名字一起吃掉
                            + " Cookie名=[" + String.join(",", scNames) + "]");
                    // 401/403 的正文才是真正的原因（通常是 {"code":"401","error_description":"…"}），
                    // 不记下来就只能看到"会话已失效"这种猜谜提示
                    if (status != 200 && (status < 300 || status >= 400)) {
                        Logx.w(Logx.CAT_NET, "SSO跳转[" + hop + "] 非成功响应体: " + brief(body));
                    }
                }

                finalUrl = url;

                if (status >= 300 && status < 400) {
                    if (loc == null) break;
                    url = resolve(url, loc);
                    if (isXgLanding(url)) url = xgDefault(url);
                    String t = tokenFromUrl(url);
                    if (t != null && Jwt.looksValid(t)) { store.setYdjwToken(t); return t; }
                    continue;
                }
                if (status != 200) break;

                // 账号选择页：挑学号那条
                if (body.contains("linkedUuid") && body.contains("list-group-item")) {
                    String picked = pickAccountLink(body, store.username());
                    if (picked == null) break;
                    url = resolve(url, picked);
                    continue;
                }

                String js = extractJsRedirect(body);
                if (js == null) {
                    String t = scanTextForToken(body);
                    if (t != null) { store.setYdjwToken(t); return t; }
                    break;
                }
                String target = resolve(url, js);
                String t = tokenFromUrl(target);
                if (t != null && Jwt.looksValid(t)) { store.setYdjwToken(t); return t; }
                if (shouldStopAtClientUrl(target)) { finalUrl = target; break; }
                url = target;
            }
        } catch (IOException e) {
            throw new CampusException("网络错误：" + e.getMessage());
        }

        String token = tokenFromUrl(finalUrl);
        if (token == null) token = scanTextForToken(body);
        if (token == null) {
            if (isLoginHtml(body)) {
                Logx.w(Logx.CAT_NET, "SSO链走到登录页，会话已失效，跳转轨迹: " + seen);
                throw new CampusException("统一认证会话已失效，请重新登录");
            }
            String detail = brief(body);
            Logx.w(Logx.CAT_NET, "SSO链走完未拿到token，最后状态码=" + status
                    + "，跳转轨迹: " + seen + "，响应=" + detail);
            if (detail.length() > 120) detail = detail.substring(0, 120) + "…";
            // 把服务端的原话带上，别再让人猜"到底是没登录还是没权限"
            throw new CampusException("SSO 未返回课表 Token（HTTP " + status + "）"
                    + (detail.isEmpty() ? "" : "：" + detail));
        }
        store.setYdjwToken(token);
        return token;
    }

    /** 给 WebView 用：从 URL 抽 token（query 或 fragment 里都认） */
    public static String tokenFromUrlPublic(String url) {
        return tokenFromUrl(url);
    }

    /** 官网登录时从 WebView 里截到的 token 直接入库 */
    public String adoptToken(String token) throws CampusException {
        String t = parseTokenInput(token);
        if (t == null) throw new CampusException("没能识别出有效的课表 Token");
        store.setYdjwToken(t);
        termCache = null;
        periodMode = null;
        return t;
    }

    /**
     * 官网登录成功后，把 WebView 的 cookie 导出并存进保险库。
     * 这一步是"这辈子不用重新登录"的关键：
     *   · ydjw 的 JWT 只有约 4 小时有效期
     *   · 但 authserver 的 IDP_SEC_TOKEN / 会话 cookie 能撑很久
     *   · 拿着它随时可以重跑 SSO 链换一枚新的 JWT，用户完全无感
     */
    public void captureWebViewCookies() {
        try {
            android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
            String auth = cm.getCookie(Config.AUTH_BASE);
            if (auth != null && !auth.isEmpty()) store.setAuthCookie(auth);
            // WebView 里如果也拿到了 access_token，一并存起来备用
            String at = cookieValue(auth, "IDP_SEC_TOKEN");
            if (at != null) store.setAuthToken(at);
        } catch (Exception e) {
            Log.w(TAG, "导出 WebView cookie 失败", e);
        }
    }

    static String cookieValue(String cookieHeader, String name) {
        if (cookieHeader == null) return null;
        for (String part : cookieHeader.split(";")) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq > 0 && p.substring(0, eq).trim().equals(name)) {
                return p.substring(eq + 1).trim();
            }
        }
        return null;
    }

    /**
     * 用存下来的 cookie 静默换一枚新的课表 JWT（用户无感）。
     * @return true = 续期成功
     */
    public boolean silentRenew() {
        String ck = store.authCookie();
        if (ck == null) return false;
        try {
            fetchMobileToken(ck);
            Logx.i(Logx.CAT_LOGIN, "已用统一认证会话静默续期课表令牌");
            return true;
        } catch (Exception e) {
            Logx.w(Logx.CAT_LOGIN, "静默续期失败（会话 cookie 通道）：" + e.getMessage());
            return false;
        }
    }

    /**
     * 只要还有长期凭据，就把课表令牌换成新的。
     *
     * "首次登录之后一直自动登录"靠的就是它：
     * 课表 JWT 只有约 4 小时，过期属于常态 —— 谁发现令牌不可用（打开 App、
     * 拉课表、后台同步）都先调这里，两条长期凭据通道依次试：
     *   ① authserver 会话 cookie（官网登录时抓下来的）
     *   ② 统一认证 access_token（可以自己造出 IDP_SEC_TOKEN）
     * 只有学校真把会话作废了（改密码 / 别处强制下线）才会返回 false，
     * 那时才需要重新登录。
     *
     * 可能会发网络请求，必须在后台线程调用。
     */
    public boolean renewAnyWay() {
        if (store.hasSession()) return true;
        if (silentRenew()) return true;
        if (store.authToken() != null) {
            try {
                fetchMobileToken(null);
                Logx.i(Logx.CAT_LOGIN, "已用保存的 access_token 静默续期课表令牌");
                return true;
            } catch (Exception e) {
                Logx.w(Logx.CAT_LOGIN, "静默续期失败（access_token 通道）：" + e.getMessage());
            }
        }
        // 第三条路：用本机保存的学号密码重新登录一次。
        // 学校 23:00-06:00 断网停机，早上 cookie 和 access_token 都会失效，
        // 这一步才是"永远不用再登录"的关键。
        return loginWithSavedPassword();
    }

    /**
     * 无条件地"凭本机保存的学号密码重新登录一次"，并立刻把课表令牌也换新。
     *
     * 与 {@link #renewAnyWay()} 的区别：**不看令牌还剩多久，每次调用都真登录一次。**
     * 课表 JWT 只有约 4 小时、access_token 自己也会过期，与其算着时间续期，
     * 不如每次回到 App 就来一遍 —— 用户就永远看不到"过期/失效"这件事。
     * 这是"每次回到 App 都自动登录"的落地实现（由 core/AutoLogin 触发）。
     *
     * 会发网络请求，必须在后台线程调用。
     *
     * @return true = 现在手里有可用的课表令牌
     * @throws CampusException 学号密码这一关就没过（密码错 / 要验证码 / 账号被锁）。
     *         调用方据此**停止**自动重登，避免把失败次数刷到锁号；
     *         SSO 那一步失败不抛，只是退化成"没换到新令牌"。
     */
    public boolean freshLogin() throws CampusException {
        if (!store.hasSavedCredential()) return false;
        String u = store.username();
        String p = store.savedPassword();

        login(u, p, null, null);                  // 账密：失败就是"密码问题"，抛给调用方
        store.setUsername(u);
        store.setLastLoginMs(System.currentTimeMillis());

        try {
            fetchMobileToken(null);               // 用刚拿到的 access_token 换课表令牌
        } catch (Exception e) {
            Logx.w(Logx.CAT_LOGIN, "重登成功，但这次没换到课表令牌：" + e.getMessage());
            return store.hasSession();
        }
        return store.hasSession();
    }

    /**
     * 用本机保存的学号密码静默重登，换回一整套新凭据。
     *
     * 用户登录时勾了"记住密码"，凭据就存在 Keystore 加密区里；
     * 之后任何时候令牌失效（包括每天早上）都能从这里恢复，用户无感。
     * 只有改了密码 / 被学校强制下线才会失败，那时才需要重新登录。
     *
     * 会发网络请求，必须在后台线程调用。
     */
    public boolean loginWithSavedPassword() {
        if (!store.hasSavedCredential()) return false;
        String u = store.username();
        String p = store.savedPassword();
        try {
            Logx.i(Logx.CAT_LOGIN, "凭本机保存的凭据静默重登（学号已脱敏）");
            login(u, p, null, null);
            store.setUsername(u);
            Logx.i(Logx.CAT_LOGIN, "静默重登成功，已换回新凭据");
            return store.hasSession();
        } catch (Exception e) {
            Logx.w(Logx.CAT_LOGIN, "静默重登失败（多半是改了密码）：" + e.getMessage());
            return false;
        }
    }

    // --- SSO 判定，逐条对应 Python 版 ---

    static boolean shouldStopAtClientUrl(String url) {
        if (url == null) return false;
        int hash = url.indexOf('#');
        return hash >= 0 || url.contains("#/");
    }

    static boolean isXgLanding(String url) {
        return url != null && url.contains("xg.sdpt.edu.cn/xsfw/sys/xggzptapp/index.do")
                && url.contains("ticket");
    }

    static String xgDefault(String url) {
        return "https://xg.sdpt.edu.cn/xsfw/sys/xggzptapp/*default/index.do?min=1";
    }

    static boolean isLoginHtml(String body) {
        if (body == null || body.isEmpty()) return false;
        String low = body.toLowerCase();
        boolean html = low.contains("<!doctype html") || low.contains("<html")
                || low.contains("<head") || low.contains("<body");
        boolean login = body.contains("统一身份认证") || body.contains("统一认证")
                || low.contains("authserver") || low.contains("cas/login")
                || low.contains("login") || low.contains("pwd") || low.contains("password");
        return html && login;
    }

    static String extractJsRedirect(String html) {
        if (html == null) return null;
        for (Pattern p : JS_REDIRECT) {
            Matcher m = p.matcher(html);
            if (m.find()) {
                String v = m.group(1).trim();
                if (!v.isEmpty()) return v;
            }
        }
        return null;
    }

    /**
     * 从 rest_token / 登录接口响应体中提取 access_token。
     * 供 LoginActivity.shouldInterceptRequest 通路 B 使用。
     */
    public static String extractAccessToken(String body) {
        if (body == null || body.isEmpty()) return null;
        try {
            org.json.JSONObject obj = new org.json.JSONObject(body);
            // 优先取 data.access_token（学校标准格式）
            org.json.JSONObject data = obj.optJSONObject("data");
            if (data != null) {
                String at = data.optString("access_token", null);
                if (at != null && !at.isEmpty()) return at;
            }
            // 退而求其次：顶层 access_token
            String at = obj.optString("access_token", null);
            if (at != null && !at.isEmpty()) return at;
        } catch (Exception ignored) { }
        // JSON 解析失败，尝试正则兜底
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "\"access_token\"\\s*:\\s*\"([^\"]+)\"").matcher(body);
        if (m.find()) {
            String t = m.group(1);
            if (t.length() > 20) return t;
        }
        return null;
    }

    static String scanTextForToken(String text) {
        if (text == null || !text.contains("token")) return null;
        Matcher m = TOKEN_PARAM.matcher(text);
        while (m.find()) {
            String t = m.group(1);
            if (Jwt.looksValid(t)) return t;
        }
        return null;
    }

    static String pickAccountLink(String html, String username) {
        if (html == null) return null;
        // 用户名未知时（官网登录路径拿不到学号），单账号场景直接取第一条
        if (username == null || username.isEmpty()) {
            Matcher any = Pattern.compile("href\\s*=\\s*[\"']([^\"']*linkedUuid=[^\"']*)[\"']",
                    Pattern.CASE_INSENSITIVE).matcher(html);
            if (any.find()) return unescape(any.group(1));
            return null;
        }
        Matcher m = ANCHOR.matcher(html);
        while (m.find()) {
            String href = unescape(m.group(1));
            if (!href.contains("linkedUuid=")) continue;
            String text = stripTags(m.group(2)).replaceAll("\\s+", " ").trim();
            if (username.equals(text)) return href;
        }
        m = Pattern.compile("href\\s*=\\s*[\"']([^\"']*linkedUuid=[^\"']*)[\"']",
                Pattern.CASE_INSENSITIVE).matcher(html);
        while (m.find()) {
            String href = unescape(m.group(1));
            if (href.contains(username)) return href;
        }
        return null;
    }

    private static String stripTags(String s) {
        return s == null ? "" : s.replaceAll("<[^>]+>", "");
    }

    private static String unescape(String s) {
        if (s == null) return "";
        return s.replace("&amp;", "&").replace("&#38;", "&")
                .replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&lt;", "<").replace("&gt;", ">");
    }

    /** 从 URL 的 query 或 fragment 里取 token（与 App 的 extractMobileTokenFromUrl 一致） */
    static String tokenFromUrl(String url) {
        if (url == null) return null;
        String q = url.contains("?") ? url : null;
        if (q != null) {
            int hash = q.indexOf('#');
            String queryPart = hash >= 0 ? q.substring(0, hash) : q;
            String t = tokenFromQuery(queryPart);
            if (t != null) return t;
            if (hash >= 0) {
                String frag = q.substring(hash + 1);
                int fi = frag.indexOf('?');
                if (fi >= 0 && fi < frag.length() - 1) {
                    t = tokenFromQuery(frag.substring(fi + 1));
                    if (t != null) return t;
                }
            }
        }
        return null;
    }

    private static String tokenFromQuery(String urlOrQuery) {
        int qi = urlOrQuery.indexOf('?');
        String qs = qi >= 0 ? urlOrQuery.substring(qi + 1) : urlOrQuery;
        for (String pair : qs.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String k = pair.substring(0, eq);
            // 只认 token / Token：access_token 是统一认证自己的令牌，不是移动教务的，不能混用
            if (k.equals("token") || k.equals("Token")) {
                String v = pair.substring(eq + 1);
                try { v = URLDecoder.decode(v, "UTF-8"); } catch (Exception ignored) { }
                if (!v.isEmpty() && Jwt.looksValid(v)) return v;
            }
        }
        return null;
    }

    /**
     * 用户粘贴的可能是整条地址、纯 token、带引号换行的脏数据。
     * 统一抽成纯 token；JWT 字符集校验不过就返回 null
     * （否则中文塞进 HTTP 头会炸）。
     */
    public static String parseTokenInput(String text) {
        if (text == null) return null;
        String s = text.trim().replaceAll("^[\"']|[\"']$", "").trim();
        if (s.isEmpty()) return null;
        String cand;
        if (s.contains("://") || s.toLowerCase().startsWith("http")) {
            cand = tokenFromUrl(s);
            if (cand == null) {
                Matcher m = Pattern.compile("[?&#/]token=([^&\\s#]+)").matcher(s);
                if (m.find()) {
                    try { cand = URLDecoder.decode(m.group(1), "UTF-8"); }
                    catch (Exception e) { cand = m.group(1); }
                }
            }
        } else {
            cand = s.replaceAll("\\s+", "");
        }
        if (cand == null) return null;
        cand = cand.trim();
        if (!cand.matches("[A-Za-z0-9._\\-]+")) return null;
        return cand;
    }

    static String resolve(String base, String rel) {
        try {
            return new java.net.URL(new java.net.URL(base), rel).toString();
        } catch (Exception e) {
            return rel;
        }
    }

    /** 取 URL 的主机名（小写）；解析失败返回空串 */
    static String hostOf(String url) {
        try {
            String h = new java.net.URL(url).getHost();
            return h == null ? "" : h.toLowerCase(java.util.Locale.US);
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 日志用的"路由"摘要：主机 + 路径，去掉所有查询串。
     *
     * 两个原因必须这么做：
     *   1. 查询串里才有 ticket / token / hasToken，路径和主机不是凭据，日志里可以留；
     *   2. Logx 的长串脱敏会把整条 URL（含主机和路径）打码成 &lt;已脱敏:长串&gt;，
     *      结果就是"跳转轨迹"这行看着有内容、其实什么也判断不出来。截到 60 字符
     *      就低于脱敏阈值，恰好能把主机和路径首段留在日志里。
     */
    static String routeOf(String url) {
        if (url == null) return "-";
        try {
            java.net.URL u = new java.net.URL(url);
            String p = u.getPath() == null ? "" : u.getPath();
            String s = hostOf(url) + p;
            return s.length() > 60 ? s.substring(0, 60) + "…" : s;
        } catch (Exception e) {
            return "-";
        }
    }

    // ------------------------------------------------------------ 5~7. 课表

    private Map<String, String> ydjwHeaders() throws CampusException {
        String t = store.ydjwToken();
        if (t == null || Jwt.expirySeconds(t) <= System.currentTimeMillis() / 1000 + 60) {
            // 尝试静默续期；失败则报"请重新登录"
            if (store.authToken() != null) {
                t = fetchMobileToken(null);
            } else {
                throw new CampusException("课表 Token 无效或已过期，请重新登录", 401, null, false);
            }
        }
        return h("Token", t, "Content-Type", "application/x-www-form-urlencoded");
    }

    /**
     * 移动教务信封是 {code, Msg/msg, data}。
     * 实测：成功 = HTTP200 + code=1 + msg=success；失败 = HTTP500 + code="401" + Msg=未授权访问。
     * 所以**不能**把 code!=200 当失败（Python 版当年就栽在这）。
     */
    static Object unwrapYdjw(JSONObject obj, int status, String what) throws CampusException {
        if (obj == null) throw new CampusException("获取" + what + "失败：返回不是 JSON",
                status, null, false);
        String code = obj.optString("code", "");
        String msg = firstNonEmpty(obj.optString("Msg", null), obj.optString("msg", null),
                obj.optString("message", null), "");
        boolean hasData = obj.has("data");

        if ("401".equals(code) || "403".equals(code)
                || msg.contains("未授权") || msg.contains("无权限")) {
            throw new CampusException("课表 Token 无效或已过期，请重新登录", 401, msg, false);
        }
        if (obj.optBoolean("success", true) == false) {
            throw new CampusException(msg.isEmpty() ? "获取" + what + "失败" : msg,
                    status, msg, false);
        }
        boolean knownOk = code.isEmpty() || code.equals("0") || code.equals("1")
                || code.equals("200") || code.equals("2000")
                || code.equals("true") || code.equals("True");
        if (!knownOk && !hasData) {
            throw new CampusException(msg.isEmpty() ? "获取" + what + "失败 (code " + code + ")" : msg,
                    status, msg, false);
        }
        if (status != 200 && !hasData) {
            throw new CampusException("获取" + what + "失败 (HTTP " + status + ")",
                    status, msg, false);
        }
        if (!hasData) return obj;
        Object data = obj.opt("data");
        if (data instanceof JSONObject) {
            JSONObject d = (JSONObject) data;
            for (String k : new String[]{"item", "list", "items", "rows", "records", "data"}) {
                if (d.opt(k) instanceof JSONArray) return d.opt(k);
            }
        }
        return data;
    }

    private static String firstNonEmpty(String... vs) {
        for (String v : vs) if (v != null && !v.isEmpty()) return v;
        return "";
    }

    /** 学期列表：[{id,name,current}] */
    public List<JSONObject> fetchTerms(boolean force) throws CampusException {
        List<JSONObject> cached = termCache;
        if (cached != null && !force) return cached;
        try {
            String text = postForm(Config.YDJW_BASE + "/njwhd/getXnxqList", ydjwHeaders());
            JSONObject obj = jsonOf(text);
            if (obj == null) {
                Logx.w(Logx.CAT_NET, "学期列表返回不是JSON，状态码=" + lastStatus + "，响应前200字符=" + brief(text));
                throw new CampusException("获取学期列表错误，返回不是JSON（状态码" + lastStatus + "），Token可能已失效，请重新登录");
            }
            Object data = unwrapYdjw(obj, lastStatus, "学期列表");
            JSONArray arr = data instanceof JSONArray ? (JSONArray) data : new JSONArray();
            List<JSONObject> terms = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                Object o = arr.opt(i);
                if (!(o instanceof JSONObject)) continue;
                JSONObject it = (JSONObject) o;
                String tid = it.optString("xnxq01id", null);
                if (tid == null || tid.isEmpty()) continue;
                JSONObject t = new JSONObject();
                t.put("id", tid);
                t.put("name", firstNonEmpty(it.optString("xqmc", null), tid));
                t.put("current", asBool(it.opt("isdqxq")));
                terms.add(t);
            }
            if (terms.isEmpty()) throw new CampusException("没有拿到学期列表，课表 Token 可能已失效");
            termCache = terms;
            return terms;
        } catch (IOException | JSONException e) {
            throw new CampusException("网络错误：" + e.getMessage());
        }
    }

    /** 节次模式 id，取不到时用 "1" */
    
    /** 获取学生个人信息（姓名、班级、学院） */
    public org.json.JSONObject fetchStudentInfo() throws CampusException {
        try {
            String text = postForm(Config.YDJW_BASE + "/njwhd/student/info", ydjwHeaders());
            org.json.JSONObject obj = jsonOf(text);
            Object data = unwrapYdjw(obj, lastStatus, "学生信息");
            if (data instanceof org.json.JSONObject) return (org.json.JSONObject) data;
            // 有些学校返回的是数组里包一个对象
            if (data instanceof org.json.JSONArray && ((org.json.JSONArray) data).length() > 0) {
                Object first = ((org.json.JSONArray) data).opt(0);
                if (first instanceof org.json.JSONObject) return (org.json.JSONObject) first;
            }
            throw new CampusException("学生信息格式异常");
        } catch (java.io.IOException e) {
            throw new CampusException("网络错误：" + e.getMessage());
        }
    }
    public String fetchPeriodMode(boolean force) throws CampusException {
        String cached = periodMode;
        if (cached != null && !force) return cached;
        try {
            String text = postForm(Config.YDJW_BASE + "/njwhd/Get_sjkbms", ydjwHeaders());
            JSONObject obj = jsonOf(text);
            if (obj == null) {
                Logx.w(Logx.CAT_NET, "节次模式返回不是JSON，状态码=" + lastStatus + "，响应前200字符=" + brief(text));
            }
            Object data = unwrapYdjw(obj, lastStatus, "课表节次模式");
            String mode = null;
            if (data instanceof String) mode = ((String) data).trim();
            else if (data instanceof JSONObject) {
                JSONObject d = (JSONObject) data;
                mode = firstNonEmpty(d.optString("kbjcmsid", null),
                        d.optString("id", null), d.optString("code", null));
            } else if (data instanceof JSONArray && ((JSONArray) data).length() > 0) {
                Object first = ((JSONArray) data).opt(0);
                if (first instanceof JSONObject) {
                    JSONObject d = (JSONObject) first;
                    mode = firstNonEmpty(d.optString("kbjcmsid", null), d.optString("id", null));
                } else if (first != null) mode = String.valueOf(first);
            }
            if (mode == null || mode.isEmpty()) {
                mode = findKey(obj, "kbjcmsid");
            }
            if (mode == null || mode.isEmpty()) mode = "1";
            periodMode = mode;
            return mode;
        } catch (IOException e) {
            throw new CampusException("网络错误：" + e.getMessage());
        }
    }

    /** 原始课表 JSON（字符串形式，交给 ScheduleParser 归一化） */
    public String fetchRawCurriculum(String termId, String modeId, int week) throws CampusException {
        String url = Config.YDJW_BASE + "/njwhd/student/curriculum"
                + "?xnxq01id=" + enc(termId)
                + "&kbjcmsid=" + enc(modeId)
                + "&week=" + enc(String.valueOf(week));
        try {
            String text = postForm(url, ydjwHeaders());
            JSONObject obj = jsonOf(text);
            if (obj == null) {
                Logx.w(Logx.CAT_NET, "课表返回不是JSON，状态码=" + lastStatus + "，响应前200字符=" + brief(text));
            }
            unwrapYdjw(obj, lastStatus, "课表");
            return text;
        } catch (IOException e) {
            throw new CampusException("网络错误：" + e.getMessage());
        }
    }

    private static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return s;
        }
    }

    static boolean asBool(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean) return (Boolean) v;
        String s = String.valueOf(v);
        return !s.isEmpty() && !s.equals("0") && !s.equalsIgnoreCase("false");
    }

    /** 递归找某个标量键 */
    static String findKey(Object obj, String key) {
        if (obj instanceof JSONObject) {
            JSONObject o = (JSONObject) obj;
            Object direct = o.opt(key);
            if (direct != null && !(direct instanceof JSONObject) && !(direct instanceof JSONArray))
                return String.valueOf(direct);
            for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                String r = findKey(o.opt(it.next()), key);
                if (r != null) return r;
            }
        } else if (obj instanceof JSONArray) {
            JSONArray a = (JSONArray) obj;
            for (int i = 0; i < a.length(); i++) {
                String r = findKey(a.opt(i), key);
                if (r != null) return r;
            }
        }
        return null;
    }

    /** 清掉失效 token，回到未登录状态 */
    public void dropDeadToken() {
        store.setYdjwToken(null);
        termCache = null;
        periodMode = null;
        Log.i(TAG, "已丢弃失效的课表 Token");
    }

    private static String brief(String raw) {
        if (raw == null) return "";
        String s = raw.length() > 300 ? raw.substring(0, 300) : raw;
        return s.replaceAll("\\s+", " ").trim();
    }
}

