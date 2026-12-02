package cn.edu.sdpt.kebiao.net;

import android.content.Context;
import android.util.Log;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.X509TrustManager;

import cn.edu.sdpt.kebiao.core.Config;

import okhttp3.CertificatePinner;
import okhttp3.ConnectionSpec;
import okhttp3.Cookie;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;

/**
 * 唯一的 HTTP 客户端工厂 —— 全站防抓包。
 *
 * 三层防护：
 *
 *  1. **证书锁定（CertificatePinner）**
 *     只认学校证书链里的 WoTrus 中间证书 + Sectigo 根证书的公钥指纹。
 *     Charles / mitmproxy / Fiddler 即使把 CA 装进手机，
 *     也签不出匹配这两个指纹的证书 → TLS 握手直接失败。
 *
 *     为什么不锁叶子证书：学校证书 2027-04-25 到期，约半年一换；
 *     锁叶子会导致换证当天全 App 断网。锁"中间+根"仍然排除了其它所有 CA。
 *     两张 pin 互为备份：中间证书先换时根还在，反之亦然。
 *
 *  2. **只信系统信任锚**（配合 res/xml/network_security_config.xml）
 *     用户/应用安装的 CA 一律不参与校验，从根上掐掉"装证书抓包"这条路。
 *
 *  3. **禁明文 + 只允许现代 TLS**（config 里全局关明文，这里再限定 ConnectionSpec）
 *
 * 主机名校验沿用 OkHttp 默认的严格实现（不做任何放宽）。
 *
 * Cookie 由内存 Jar 管理（SSO 跳转链需要跨请求带 IDP_SEC_TOKEN），
 * 进程结束即消失；需要持久化的那份在 TokenStore 里是加密存放的。
 *
 * ⚠ 会话 cookie 必须通过 putCookies() 写进 Jar，**不能**只 .header("Cookie", ...)：
 * OkHttp 的 BridgeInterceptor 只要 Jar 里能取到该主机的 cookie，就会用 Jar 的内容
 * 直接**覆盖**手写的 Cookie 头（okhttp 4.12.0 实测：手写的 IDP_SEC_TOKEN 会被整条丢掉）。
 * 而登录第一步 /sm2_key 就已经让服务端下发 JSESSIONID，Jar 永远非空 ——
 * 手写头 100% 失效，SSO 于是永远被当成未登录。
 * （Python 版没这个坑：urllib 的 CookieJar.add_cookie_header 看到已有 Cookie 头就不覆盖。）
 */
public final class Net {

    private static final String TAG = "Net";

    /** 全局唯一的 Cookie Jar（与 OkHttpClient 单例配套） */
    private static final MemoryCookieJar JAR = new MemoryCookieJar();

    /**
     * WoTrus RSA OV SSL CA 2（中间证书）SPKI SHA-256，有效期到 2035-08。
     * 算法与 OkHttp 一致：base64(SHA-256(证书公钥的 SubjectPublicKeyInfo DER))，
     * 由 JDK 的 X.509 解析器实算得出（_test/PinGen.java），不是手搓 DER。
     */
    private static final String PIN_WOTRUS_INTERMEDIATE =
            "sha256/mbZG9Ht4I+RkwHBqmTeS3Th7sKWBBjuLcCkq0zHgpmY=";
    /**
     * Sectigo Public Server Authentication Root R46（根）SPKI SHA-256，到 2038-01。
     * 交叉证书与自建根携带同一把公钥，所以两条验证路径都能命中这一枚。
     */
    private static final String PIN_SECTIGO_ROOT =
            "sha256/Douxi77vs4G+Ib/BogbTFymEYq0QSFXwSgVCaZcI09Q=";

    private static volatile OkHttpClient main;

    private Net() {}

    public static OkHttpClient client(Context ctx) {
        OkHttpClient c = main;
        if (c == null) {
            synchronized (Net.class) {
                c = main;
                if (c == null) main = c = build();
            }
        }
        return c;
    }

    private static OkHttpClient build() {
        CertificatePinner pinner = new CertificatePinner.Builder()
                .add("authserver.sdpt.edu.cn", PIN_WOTRUS_INTERMEDIATE, PIN_SECTIGO_ROOT)
                .add("ydjw.sdpt.edu.cn", PIN_WOTRUS_INTERMEDIATE, PIN_SECTIGO_ROOT)
                .add("xg.sdpt.edu.cn", PIN_WOTRUS_INTERMEDIATE, PIN_SECTIGO_ROOT)
                // 融合门户（学生公告）走的是同一套统一认证网关证书链，
                // 但不加进 pinner 的话 https 请求会直接 SSLPeerUnverifiedException。
                .add("eip.sdpt.edu.cn", PIN_WOTRUS_INTERMEDIATE, PIN_SECTIGO_ROOT)
                .build();

        OkHttpClient.Builder b = new OkHttpClient.Builder()
                .certificatePinner(pinner)
                .connectionSpecs(Arrays.asList(
                        ConnectionSpec.MODERN_TLS, ConnectionSpec.RESTRICTED_TLS))
                .protocols(Arrays.asList(Protocol.HTTP_2, Protocol.HTTP_1_1))
                .cookieJar(JAR)
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                // 关掉自动重定向：SSO 链要自己一跳一跳读 Location 才能截到 token
                .followRedirects(false)
                .followSslRedirects(false);

        X509TrustManager tm = defaultTrustManager();
        if (tm != null) {
            try {
                javax.net.ssl.SSLContext sc = javax.net.ssl.SSLContext.getInstance("TLSv1.2");
                sc.init(null, new javax.net.ssl.TrustManager[]{tm},
                        new java.security.SecureRandom());
                b.sslSocketFactory(sc.getSocketFactory(), tm);
            } catch (Exception e) {
                Log.w(TAG, "SSLContext 初始化失败，回退默认", e);
            }
        }
        return b.build();
    }

    private static X509TrustManager defaultTrustManager() {
        try {
            javax.net.ssl.TrustManagerFactory f =
                    javax.net.ssl.TrustManagerFactory.getInstance(
                            javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
            f.init((java.security.KeyStore) null);
            for (javax.net.ssl.TrustManager tm : f.getTrustManagers()) {
                if (tm instanceof X509TrustManager) return (X509TrustManager) tm;
            }
        } catch (Exception e) {
            Log.w(TAG, "取默认 TrustManager 失败", e);
        }
        return null;
    }

    /** 内存 Cookie Jar：按 host 存，跨子域由 Cookie.matches 判定 */
    /** 调试用：把当前 jar 里所有 cookie 的名字打出来（不带 value，避免泄露） */
    public static String jarNames() {
        try {
            return JAR.names();
        } catch (Throwable t) {
            return "-";
        }
    }

    static final class MemoryCookieJar implements CookieJar {
        private final Map<String, List<Cookie>> store = new ConcurrentHashMap<>();

        /**
         * ⚠ 必须**合并**，不能整表替换。
         * OkHttp 只把"本次响应新下发的 cookie"传进来（BridgeInterceptor:
         * `Cookie.parseAll(url, response.headers)`），而学校服务端几乎每个响应
         * 都会回一个新的 JSESSIONID —— 一替换，第一跳之后 IDP_SEC_TOKEN / TGT
         * 就全被冲掉了，SSO 链第二跳立刻被判未登录（实测：303 → 302 → 302 /login）。
         * 同名同路径的按服务端新值覆盖，其余原样保留。
         */
        @Override
        public void saveFromResponse(HttpUrl url, List<Cookie> cookies) {
            List<Cookie> list = new ArrayList<>(
                    store.getOrDefault(url.host(), new ArrayList<>()));
            for (Cookie c : cookies) {
                list.removeIf(x -> x.name().equals(c.name()) && x.path().equals(c.path()));
                list.add(c);
            }
            store.put(url.host(), list);
        }

        /** name@host(path) —— 带 path 才能看出模块级 JSESSIONID 到底有没有种下来 */
        String names() {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, List<Cookie>> e : store.entrySet()) {
                for (Cookie c : e.getValue()) {
                    sb.append(c.name()).append('@').append(e.getKey())
                            .append('(').append(c.path()).append(") ");
                }
            }
            return sb.toString().trim();
        }

        /**
         * ★ 同一个名字只能发一个值。
         *
         * <p>踩过的坑：服务端会给不同 path 各发一份 JSESSIONID（一份 path=/，
         * 一份 path=/xsfw/sys/xshdapp/），而 HttpResponse 打包时会把两份都塞进
         * 同一个 Cookie 头 —— `JSESSIONID=aaa; JSESSIONID=bbb`。金智学工的网关
         * 遇到重复 JSESSIONID 会直接判会话无效，返回那张只有一张 403.png 的
         * 异常页（`<title>403</title>`，正文全空），看起来像"没权限"，
         * 实际是 cookie 重复把会话顶掉了。
         *
         * <p>这里按名字去重，path 最长（最具体）的那份优先，与浏览器行为一致。
         */
        @Override
        public List<Cookie> loadForRequest(HttpUrl url) {
            long now = System.currentTimeMillis();
            java.util.LinkedHashMap<String, Cookie> best = new java.util.LinkedHashMap<>();
            for (List<Cookie> list : store.values()) {
                for (Cookie c : list) {
                    if (c.expiresAt() < now || !c.matches(url)) continue;
                    Cookie had = best.get(c.name());
                    if (had == null || c.path().length() > had.path().length()) {
                        best.put(c.name(), c);
                    }
                }
            }
            return new ArrayList<>(best.values());
        }

        /**
         * 把 "k=v; k2=v2" 形式的 cookie 串按名字并进该主机的 store（同名替换）。
         * 同名替换很重要：换一次登录就换一次 IDP_SEC_TOKEN，不能越攒越多。
         */
        void put(String url, String cookieHeader) {
            HttpUrl u = HttpUrl.parse(url);
            if (u == null || cookieHeader == null || cookieHeader.trim().isEmpty()) return;
            List<Cookie> list = new ArrayList<>(
                    store.getOrDefault(u.host(), new ArrayList<>()));
            for (String part : cookieHeader.split(";")) {
                String p = part.trim();
                int eq = p.indexOf('=');
                if (eq <= 0) continue;
                String name = p.substring(0, eq).trim();
                String value = p.substring(eq + 1).trim();
                if (name.isEmpty() || value.isEmpty()) continue;
                list.removeIf(c -> c.name().equals(name));
                try {
                    // 必须用 hostOnlyDomain：OkHttp 的 domain() 要求以 "." 开头（子域通配），
                    // 传裸主机名会直接抛异常。hostOnly 语义也正好是我们想要的：
                    // 这份凭据只发给 authserver 本身，不外溢到其它子域。
                    list.add(new Cookie.Builder()
                            .name(name).value(value)
                            .hostOnlyDomain(u.host()).path("/")
                            .build());
                } catch (Exception e) {
                    // IP 主机名 / 非法字符等，跳过这一条，不影响其它 cookie
                    Log.w(TAG, "会话 cookie 入 Jar 失败：" + name, e);
                }
            }
            store.put(u.host(), list);
        }

        void clear() { store.clear(); }
    }

    /**
     * 把会话 cookie 写进 CookieJar —— 发 SSO 请求前必须走这里。
     *
     * @param url          这些 cookie 归属的地址（决定 host/secure 匹配）
     * @param cookieHeader "IDP_SEC_TOKEN=xxx" 或 "a=1; b=2"
     */
    public static void putCookies(String url, String cookieHeader) {
        JAR.put(url, cookieHeader);
    }

    /**
     * 清空全局 Cookie Jar（authserver / ydjw 的 JSESSIONID、会话票据全在这里）。
     * 旧会话残留会让学校登录页的验证码状态与服务端对不上（"验证码失效"），
     * 登录页的「清除登录记录」按钮调用它。
     */
    /** 取某个 URL 会带上的 cookie 串（"a=1; b=2"），用于灌给 WebView */
    public static String cookieHeaderFor(String url) {
        HttpUrl u = HttpUrl.parse(url);
        if (u == null) return "";
        StringBuilder sb = new StringBuilder();
        for (Cookie c : JAR.loadForRequest(u)) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(c.name()).append('=').append(c.value());
        }
        return sb.toString();
    }

    /**
     * 把 jar 里匹配该 url 的 cookie 导出成完整的 Set-Cookie 形态（带 Path/Domain/Secure）。
     *
     * <p>★ 为什么必须带属性：{@code CookieManager.setCookie(url, "k=v")} 这种裸写法，
     * WebView 会用**传入 url 的路径**当 cookie 的 path。学工同一个 {@code _WEU} 同时
     * 存在 {@code Path=/} 和 {@code Path=/xsfw/} 两份，若分别按 url 灌一遍，就会变成
     * 两条 path 不同的同名 cookie，请求时一起发出 {@code Cookie: _WEU=a; _WEU=b}，
     * 金智网关判会话冲突 → 直接 302 回登录页（真机实测：页面落在登录页，会话已失效）。
     *
     * <p>带上原始 Path 属性灌进去，WebView 才会把同名不同 path 的 cookie 折叠成一条，
     * 行为与浏览器一致。
     */
    public static java.util.List<String> exportCookiesFor(String url) {
        java.util.List<String> out = new java.util.ArrayList<>();
        HttpUrl u = HttpUrl.parse(url);
        if (u == null) return out;
        for (Cookie c : JAR.loadForRequest(u)) {
            StringBuilder sb = new StringBuilder();
            sb.append(c.name()).append('=').append(c.value());
            sb.append("; Path=").append(c.path());
            if (c.hostOnly()) sb.append("; Domain=").append(u.host());
            else sb.append("; Domain=").append(c.domain());
            if (c.secure()) sb.append("; Secure");
            if (c.httpOnly()) sb.append("; HttpOnly");
            out.add(sb.toString());
        }
        return out;
    }

    public static void clearCookies() {
        JAR.clear();
    }

    public static String userAgent() {
        return Config.UA;
    }
}
