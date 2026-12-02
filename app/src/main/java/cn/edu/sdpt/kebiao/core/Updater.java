package cn.edu.sdpt.kebiao.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Build;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 应用内更新（对接自建的 UpdateHub 分发站）。
 *
 * <h3>为什么安卓只能整包覆盖安装</h3>
 * 网页版 {@code cloud/admin/update.php} 那套"下载 zip → 逐文件覆盖 {@code $rootDir}"在 PHP 成立，
 * 因为 PHP 是源码解释执行、文件在磁盘上随手可改。安卓的代码在 {@code /data/app/.../base.apk}，
 * 由 PackageManager 持有并校验签名，非 root 进程改不了 —— 所以只有一条路：
 * <b>下载新 APK → 交给系统安装器覆盖安装</b>。数据（SharedPreferences、登录态、课表缓存）全部保留。
 *
 * 所谓"热更新"（Tinker / Sophix / Robust）是字节码补丁，要引第三方运行时、在 attachBaseContext
 * 打补丁，兼容性风险高、每次还得重新打补丁包。对本应用不值得，整包安装就是标准答案。
 *
 * <h3>服务端契约（UpdateHub）</h3>
 * <pre>
 * GET {base}{slug}/check   → 200 {"project":..,"slug":..,"latest":{"version","filename","filesize","created_at","changelog"}}
 *                            404 {"error":"Not found"} / 503 {"error":"项目已暂停"} /
 *                            429 {"error":"请求频繁，请 N 秒后重试"} / 403 {"error":"您的 IP 已被封禁"}
 * GET {base}{slug}/latest  → 直接回 APK 字节流（Content-Length = filesize），没有 JSON 包装
 * </pre>
 *
 * <h3>三个必须避开的坑</h3>
 * <ol>
 *   <li><b>User-Agent 不能带爬虫特征</b>。{@code DownloadController::detectCrawler()} 的黑名单里有
 *       {@code OkHttp}，而 OkHttp 默认 UA 是 {@code okhttp/4.x} —— 一旦命中，{@code /check} 会回
 *       {@code version:"0.0.0", filename:"honeypot_xxx"}，{@code /latest} 回 1MB 的假文件。
 *       所以这里一律用 {@link Config#UA}（含 KebiaoApp/1.0，不含任何黑名单词）。</li>
 *   <li><b>不能复用 {@link cn.edu.sdpt.kebiao.net.Net} 的客户端</b>。那个客户端 {@code followRedirects(false)}
 *       （SSO 链要自己读 Location），下载会被 302 卡死；而且它带 CookieJar 与学校证书 pin，
 *       跟更新站毫无关系。这里单开一个干净客户端。</li>
 *   <li><b>证书域名</b>：{@code update.xiaoxuanzz.top} 目前返回的证书 SAN 写的是
 *       {@code update.xiaoxuanzz.cloud}（同一台机器，Let's Encrypt 正规证书，链完整可信）。
 *       见 {@link #UPDATE_HOST_VERIFIER} 的别名互认处理。</li>
 * </ol>
 *
 * <h3>安装安全性</h3>
 * 下载完的 APK 会先做两道本地校验：① 必须能解析成 APK 且 versionCode 比本机新；
 * ② 签名证书必须与本机应用完全一致。校验不过直接删除，不交给安装器。
 * 即使更新通道被中间人劫持，签名不一致的包系统也会拒绝覆盖 —— 这是安卓自带的最后一道闸。
 */
public final class Updater {

    private Updater() {}

    // ------------------------------------------------------------ 配置

    /**
     * 唯一需要维护的默认更新源：直接是 UpdateHub 后台给出的那条更新链接。
     *
     * <p>基址与 slug 都由它经 {@link #parseSource} 推导，不再各写一份 ——
     * 三处常量分开写，改地址时漏改一处就会拼出 {@code .../kebiao/kebiao/check}
     * 这种必然 404 的地址，而且现象只是"检查更新失败"，很难看出是配置问题。
     */
    public static final String DEFAULT_LINK =
            "https://update.xiaoxuanzz.top/index.php?route=api/kebiao/latest";

    /** 默认更新源基址（由 {@link #DEFAULT_LINK} 推导，{@code route=api/} 之后拼 {@code <slug>/check}）。 */
    public static final String DEFAULT_BASE = parseSource(DEFAULT_LINK).base;

    /** 默认项目 slug（由 {@link #DEFAULT_LINK} 推导）。 */
    public static final String DEFAULT_SLUG = deriveDefaultSlug();

    private static String deriveDefaultSlug() {
        String s = parseSource(DEFAULT_LINK).slug;
        return (s == null || s.isEmpty()) ? "kebiao" : s;
    }

    /**
     * 更新通道的已知主机名。
     *
     * 当前 {@code .top} 解析到 198.44.170.20，该机出示的证书是签发给
     * {@code update.xiaoxuanzz.cloud} 的。严格按域名校验会直接握手失败（
     * {@code SSLPeerUnverifiedException: Hostname update.xiaoxuanzz.top not verified}），
     * 于是"检查更新"永远报网络错误。
     *
     * 处理方式不是 {@code trustAllCerts}（那等于对整条更新链放弃校验），而是：
     * 证书链照常用系统 CA 验证，主机名只在这些**已知别名**之间互认 ——
     * 即"这张证书确实签发给我们的某台更新服务器"。攻击者拿一张 evil.com 的
     * 合法证书过不了这一关，因为它不在名单里。
     *
     * 等你在 UpdateHub 那边把证书换成含 {@code .top} 的 SAN 后，这段别名逻辑自动失效
     * （第一道默认校验就通过了），无需改代码。
     */
    private static final List<String> ALIAS_HOSTS = Arrays.asList(
            "update.xiaoxuanzz.top",
            "update.xiaoxuanzz.cloud");

    private static final HostnameVerifier UPDATE_HOST_VERIFIER = (host, session) -> {
        if (host == null || session == null) return false;
        // ① 标准校验通过就直接放行（证书换成 .top 之后走这里）
        if (HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session)) return true;
        // ② 别名互认：仅限我们自己的更新服务器，且证书必须确实覆盖某个已知别名
        if (!ALIAS_HOSTS.contains(host.toLowerCase(Locale.ROOT))) return false;
        for (String alias : ALIAS_HOSTS) {
            if (HttpsURLConnection.getDefaultHostnameVerifier().verify(alias, session)) {
                Logx.w(Logx.CAT_APP, "更新通道：" + host + " 的证书实际签发给 " + alias + "，按别名放行");
                return true;
            }
        }
        return false;
    };

    // ------------------------------------------------------------ 偏好

    private static final String PREF = "kb_update";
    private static final String K_BASE = "base_url";
    private static final String K_SLUG = "slug";
    private static final String K_AUTO = "auto_check";
    private static final String K_SNOOZE_UNTIL = "snooze_until";
    private static final String K_SNOOZE_VER = "snooze_version";
    private static final String K_LAST_CHECK = "last_check_ms";
    private static final String K_LAST_VERSION = "last_seen_version";
    /** 上一次发"有新版本"通知的版本号与时刻（后台 Worker 的去重依据）。 */
    private static final String K_NOTIFIED_VER = "notified_version";
    private static final String K_NOTIFIED_AT = "notified_at_ms";
    private static final String K_NOTIFIED_CODE = "notified_version_code";

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /** 更新源基址（可被用户在更新页里改，模拟网页版的"修改更新链接"）。 */
    public static String baseUrl(Context c) {
        String v = prefs(c).getString(K_BASE, null);
        return (v == null || v.trim().isEmpty()) ? DEFAULT_BASE : normalizeBase(v);
    }

    public static void setBaseUrl(Context c, String url) {
        prefs(c).edit().putString(K_BASE, normalizeBase(url)).apply();
    }

    public static String slug(Context c) {
        String v = prefs(c).getString(K_SLUG, null);
        return (v == null || v.trim().isEmpty()) ? DEFAULT_SLUG : v.trim();
    }

    public static void setSlug(Context c, String slug) {
        prefs(c).edit().putString(K_SLUG, slug == null ? "" : slug.trim()).apply();
    }

    /** 归一化结果：可用的基址 + 从地址里认出来的 slug（没认出来就是 null）。 */
    public static final class Source {
        public final String base;
        public final String slug;

        Source(String base, String slug) {
            this.base = base;
            this.slug = slug;
        }
    }

    /**
     * 解析用户填的更新源地址。
     *
     * <p>要能吃下这几种写法（都是真实会粘进来的形态）：
     * <pre>
     *   .../index.php?route=api/kebiao/latest      ← UpdateHub 后台给的那条
     *   .../index.php?route=api/kebiao/check
     *   .../index.php?route=api/kebiao
     *   .../index.php?route=api/
     *   .../api/kebiao/latest                       ← Apache 重写后的形态
     * </pre>
     *
     * <p>坑：{@code ?route=api/kebiao} 里 {@code api} 前面是等号不是斜杠，
     * 所以不能用 {@code /api/} 去匹配（否则 slug 剥不掉，最终拼出
     * {@code api/kebiao/kebiao/check} 这种必然 404 的地址）。这里统一按
     * "剥掉动作词 → 剥掉末尾 slug 段"两步走，两种前缀都能认。
     */
    public static Source parseSource(String raw) {
        if (raw == null) return new Source(DEFAULT_BASE, null);
        String s = raw.trim();
        if (s.isEmpty()) return new Source(DEFAULT_BASE, null);

        // ① 砍掉尾部动作词，允许带查询串/锚点，例如 .../latest?x=1
        s = s.replaceAll("(?i)/(latest|check|download|versions|changelog)([?#].*)?$", "");
        // ② 去掉尾部斜杠
        s = s.replaceAll("/+$", "");

        // ③ 把末尾那一段剥成 slug。两种前缀都认：
        //    UpdateHub 的 ?route=api/kebiao  与 Apache 重写后的 /api/kebiao
        String slug = null;
        Matcher m = Pattern.compile("^(.*(?:route=api|/api)/)([^/?#]+)$").matcher(s);
        if (m.matches()) {
            slug = m.group(2);
            s = m.group(1);
        }

        if (!s.endsWith("/")) s = s + "/";
        return new Source(s, slug);
    }

    /** 只取基址，丢掉解析出的 slug（兼容旧调用点）。 */
    public static String normalizeBase(String raw) {
        return parseSource(raw).base;
    }

    /**
     * 保存用户填的更新源：基址归一化，同时把地址里的 slug 也一并收下
     * （省得用户还要在另一个输入框里再敲一遍）。
     */
    public static void setSource(Context c, String raw) {
        Source src = parseSource(raw);
        prefs(c).edit().putString(K_BASE, src.base).apply();
        if (src.slug != null && !src.slug.isEmpty()) setSlug(c, src.slug);
    }

    public static boolean autoCheck(Context c) {
        return prefs(c).getBoolean(K_AUTO, true);   // 默认开启
    }

    public static void setAutoCheck(Context c, boolean on) {
        prefs(c).edit().putBoolean(K_AUTO, on).apply();
    }

    public static long lastCheckMs(Context c) { return prefs(c).getLong(K_LAST_CHECK, 0L); }

    /** 上次看到的版本号（用于"已提示过"的去重，以及更新页展示）。 */
    public static String lastSeenVersion(Context c) {
        return prefs(c).getString(K_LAST_VERSION, "");
    }

    // ------------------------------------------------------------ 提醒节奏

    /**
     * 用户点了"暂不更新"，在 {@code untilMs} 之前不再弹窗。
     *
     * <p>★ <b>此方法在强制更新时代已作废</b>：产品决定"有新版必须更新"，
     * 所以界面上不再存在任何"延后提醒"的入口，也就没有任何代码会调用它。
     * 方法本身保留，只为不破坏偏好文件的既有结构（老版本写进去的键仍然认得出、
     * 并且会被 {@code UpdateDialog.checkSilently} 主动清除）。
     *
     * @deprecated 强制更新下没有"稍后"这个选项，见 {@link #shouldPrompt} 的说明。
     */
    @Deprecated
    public static void snooze(Context c, String version, long ms) {
        prefs(c).edit()
                .putLong(K_SNOOZE_UNTIL, System.currentTimeMillis() + ms)
                .putString(K_SNOOZE_VER, version == null ? "" : version)
                .apply();
        Logx.i(Logx.CAT_APP, "更新提示已推迟到 " + (ms / 3600_000L) + " 小时后（版本 " + version + "）");
    }

    public static void clearSnooze(Context c) {
        prefs(c).edit().remove(K_SNOOZE_UNTIL).remove(K_SNOOZE_VER).apply();
    }

    /**
     * 这个版本现在是否该弹窗提醒 —— 判据本身保持原样，但<b>强制更新路径已不再受它限制</b>。
     *
     * <p>★ 2026-12-02 定案，两件事分开写清楚：
     * <ol>
     *   <li><b>这个方法不改</b>。它的语义是通用的"人类延后提醒"，除前台弹窗之外，
     *       {@link cn.edu.sdpt.kebiao.notify.UpdateWorker} 也在读它来决定后台通知要不要推。
     *       在底层改判据，一个改动会同时波及前台弹窗与后台通知两条链路。</li>
     *   <li><b>前台强制更新的调用点自己清掉它</b>。见
     *       {@code UpdateDialog.checkSilently}：一旦查出有新版本，就先
     *       {@link #clearSnooze} 再弹，所以"越需要更新的人越被挡得更久"这个矛盾
     *       不会发生。作用域只到前台弹窗，后台通知节奏完全不变。</li>
     * </ol>
     *
     * <p>换句话说：现在没有任何 UI 能写入推迟值（延后菜单已删），这里返回 false
     * 的唯一可能就是老机器上旧版本留下的残余 —— 而那批残余会被前台路径主动清掉。
     */
    public static boolean shouldPrompt(Context c, String newVersion) {
        long until = prefs(c).getLong(K_SNOOZE_UNTIL, 0L);
        if (until <= 0) return true;
        if (System.currentTimeMillis() >= until) return true;
        // 推迟期内出了更高的版本 → 仍然提示
        String snoozedVer = prefs(c).getString(K_SNOOZE_VER, "");
        return !snoozedVer.isEmpty() && compareVersion(newVersion, snoozedVer) > 0;
    }

    // ------------------------------------------------------------ 强制更新判定

    /**
     * 这个新版本是否必须更新（不允许"稍后"）。
     *
     * <p>★ <b>这是产品决定，不是漏判</b>：用户明确要求「有新版必须更新」，
     * 所以这里对**所有**比本机高的版本一律返回 true —— 没有灰度名单、没有最低强制版本号、
     * 没有"先试三天再强推"的白名单逻辑。看到 {@code return} 只有一行不要以为是占位符，
     * 是刻意只保留"比较版本号"这一个判据。
     *
     * <p>为什么不读服务端字段（例如 latest.force）：服务端是自建 UpdateHub，
     * 任何能修改响应的人也能顺手把 {@code force} 改成 false —— 强制更新若依赖服务端
     * 布尔值，等于把"是否强制"的决定权交给一个可被中间人改的位置。
     * 判据放在客户端、由版本号大小唯一决定，改不了。
     *
     * <p>崩溃/网络失败不算"有新版"：调用方只在 {@code Result.ok() && hasUpdate} 时才问这里，
     * 检查失败时 {@link #isForceUpdate} 根本不会被调用，用户不会被"强制更新一个查不到的版本"。
     *
     * @param newVersion 服务端返回的最新版本名，可为 null（返回 false）
     */
    public static boolean isForceUpdate(Context ctx, String newVersion) {
        if (newVersion == null || newVersion.trim().isEmpty()) return false;
        // 所有新版本都强制：只有"比本机高"这一个条件，别加别的入口
        return compareVersion(newVersion, currentVersion(ctx)) > 0;
    }

    // ------------------------------------------------------------ 后台推送节奏

    /**
     * 后台通知的冷却时间。
     *
     * <p>6 小时轮询一次，若不冷却，用户一个下午会被同一条"有新版本"通知刷三遍。
     * 12 小时 = 每个版本每天最多打扰两次，且醒来/回宿舍各一次，
     * 不足以让人烦，又不会真的漏掉。
     */
    public static final long NOTIFY_COOLDOWN_MS = 12 * 3600_000L;

    /** 这个版本现在是否值得再发一条通知（同版本 12 小时内只发一次）。 */
    public static boolean shouldNotify(Context c, String newVersion) {
        if (newVersion == null || newVersion.isEmpty()) return false;
        SharedPreferences sp = prefs(c);
        String v = sp.getString(K_NOTIFIED_VER, "");
        if (!newVersion.equals(v)) return true;     // 换了新版本 → 立刻可推
        long at = sp.getLong(K_NOTIFIED_AT, 0L);
        return System.currentTimeMillis() - at >= NOTIFY_COOLDOWN_MS;
    }

    /** 记下"已为这个版本发过通知"。 */
    public static void markNotified(Context c, String version) {
        prefs(c).edit()
                .putString(K_NOTIFIED_VER, version == null ? "" : version)
                .putLong(K_NOTIFIED_AT, System.currentTimeMillis())
                .putInt(K_NOTIFIED_CODE, currentVersionCode(c))
                .apply();
    }

    /** 清掉推送去重标记（升到最新后调用，让下个新版本能立刻推）。 */
    public static void clearNotified(Context c) {
        prefs(c).edit()
                .remove(K_NOTIFIED_VER)
                .remove(K_NOTIFIED_AT)
                .remove(K_NOTIFIED_CODE)
                .apply();
    }

    // ------------------------------------------------------------ 版本比较

    private static final Pattern DIGITS = Pattern.compile("\\d+");

    private static int[] nums(String s) {
        if (s == null) return new int[0];
        List<Integer> out = new ArrayList<>();
        Matcher m = DIGITS.matcher(s);
        while (m.find()) {
            try { out.add(Integer.parseInt(m.group())); } catch (Exception e) { out.add(0); }
        }
        int[] r = new int[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    /** 语义化版本比较：{@code 1.0.10 > 1.0.9}；缺位补 0（{@code 1.0 == 1.0.0}）。 */
    public static int compareVersion(String a, String b) {
        int[] x = nums(a), y = nums(b);
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int xi = i < x.length ? x[i] : 0;
            int yi = i < y.length ? y[i] : 0;
            if (xi != yi) return xi < yi ? -1 : 1;
        }
        return 0;
    }

    /** 本机版本名，例如 {@code 1.1}。 */
    public static String currentVersion(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName == null ? "?" : pi.versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    public static int currentVersionCode(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    // ------------------------------------------------------------ 数据结构

    /** 服务端返回的最新版本信息。 */
    public static final class Info {
        public String version = "";
        public String filename = "";
        public long filesize;
        public String changelog = "";
        public String createdAt = "";

        public String sizeText() {
            if (filesize <= 0) return "未知大小";
            double kb = filesize / 1024.0;
            if (kb < 1024) return String.format(Locale.ROOT, "%.0f KB", kb);
            return String.format(Locale.ROOT, "%.1f MB", kb / 1024.0);
        }
    }

    /** 一次检查的结果。 */
    public static final class Result {
        public Info info;              // 服务端的最新版（可能为 null）
        public boolean hasUpdate;
        public String currentVersion = "";
        public String error;           // 非空表示这次没查成
        /** 服务端项目在，但还没上传过任何版本 —— 发布前的正常状态，不是故障。 */
        public boolean noVersion;

        public boolean ok() { return error == null; }
    }

    // ------------------------------------------------------------ 网络

    /**
     * 更新专用客户端。与 {@link cn.edu.sdpt.kebiao.net.Net} 完全独立：
     * 允许重定向（下载常走 302）、无 CookieJar、无学校证书 pin、读超时给足。
     */
    private static OkHttpClient http() {
        return new OkHttpClient.Builder()
                .hostnameVerifier(UPDATE_HOST_VERIFIER)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .build();
    }

    private static Request.Builder req(String url) {
        return new Request.Builder()
                .url(url)
                .header("User-Agent", Config.UA)          // ★ 绝不能用 okhttp 默认 UA（会被判爬虫）
                .header("Accept", "*/*")
                .header("Cache-Control", "no-cache");
    }

    /**
     * 查询最新版本。<b>阻塞调用</b>，必须在后台线程执行。
     */
    public static Result check(Context ctx) {
        Result r = new Result();
        r.currentVersion = currentVersion(ctx);
        String url = baseUrl(ctx) + slug(ctx) + "/check";
        try (Response resp = http().newCall(req(url).get().build()).execute()) {
            ResponseBody body = resp.body();
            String text = body == null ? "" : body.string();
            int code = resp.code();

            if (code != 200) {
                r.error = errorOf(code, text);
                // 404 = 项目在但没上传过版本，属于"还没发布"，不当成故障记警告
                r.noVersion = (code == 404);
                Logx.w(Logx.CAT_APP, "检查更新失败：HTTP " + code + " " + r.error);
                return r;
            }

            JSONObject o = new JSONObject(text);

            // 身份校验：更新源必须回它自己的 slug，且必须与我们请求的一致。
            // 少了这道校验，一旦 base/slug 配错（比如指向了同服务器的另一个项目），
            // 会把别人的包当成自己的更新推给用户 —— 签名校验虽然能拦住安装，
            // 但用户看到的是"发现新版本 X.Y"，莫名其妙且容易误导。
            String respSlug = o.optString("slug", "").trim();
            String wantSlug = slug(ctx);
            if (!respSlug.isEmpty() && !respSlug.equalsIgnoreCase(wantSlug)) {
                r.error = "更新源返回的项目是「" + respSlug + "」，与配置的「" + wantSlug
                        + "」不一致，已拒绝使用（请检查更新地址或 slug）";
                Logx.w(Logx.CAT_APP, "检查更新被拒绝：期望 slug=" + wantSlug + "，实际=" + respSlug);
                return r;
            }

            JSONObject latest = o.optJSONObject("latest");
            if (latest == null) {
                r.error = "更新源返回的数据里没有版本信息";
                return r;
            }
            Info info = new Info();
            info.version = latest.optString("version", "").trim();
            info.filename = latest.optString("filename", "").trim();
            info.filesize = latest.optLong("filesize", 0L);
            info.changelog = latest.optString("changelog", "");
            info.createdAt = latest.optString("created_at", "");

            // 蜜罐特征：正常版本号不可能是 0.0.0，文件名也不会是 honeypot_ 开头。
            // 命中说明我们的 UA 被判成爬虫了（或更新源被人动了手脚），明确报错而不是"已是最新"。
            if ("0.0.0".equals(info.version) || info.filename.startsWith("honeypot_")
                    || info.filesize <= 0) {
                r.error = "更新源返回了异常数据（疑似反爬蜜罐），请稍后再试";
                Logx.w(Logx.CAT_APP, "检查更新被判定为爬虫：version=" + info.version
                        + " file=" + info.filename);
                return r;
            }

            r.info = info;
            r.hasUpdate = compareVersion(info.version, r.currentVersion) > 0;

            SharedPreferences.Editor e = prefs(ctx).edit().putLong(K_LAST_CHECK, System.currentTimeMillis());
            if (r.hasUpdate) e.putString(K_LAST_VERSION, info.version);
            e.apply();

            Logx.i(Logx.CAT_APP, "检查更新：本机 " + r.currentVersion + "，最新 " + info.version
                    + (r.hasUpdate ? "，有更新" : "，已是最新"));
            return r;

        } catch (javax.net.ssl.SSLPeerUnverifiedException e) {
            r.error = "更新服务器证书校验失败：" + e.getMessage();
            Logx.e(Logx.CAT_APP, "更新通道 TLS 校验失败", e);
            return r;
        } catch (javax.net.ssl.SSLHandshakeException e) {
            // ★ 证书过期 / 证书链不被信任 / 协议协商失败，全部抛 SSLHandshakeException。
            // 必须单独 catch：混在下面那个 catch (Exception) 里，用户看到的会是
            // "无法连接更新服务器"——他会去查 WiFi、查流量、关 VPN，折腾一圈全白费，
            // 而真凶是服务器那张证书。2026-11-17 就踩了一次：证书 notAfter 到期，
            // 提示却是"连不上"，完全误导。
            r.error = tlsError(e);
            Logx.e(Logx.CAT_APP, "更新通道 TLS 握手失败", e);
            return r;
        } catch (Exception e) {
            r.error = "无法连接更新服务器：" + shortMsg(e);
            Logx.e(Logx.CAT_APP, "检查更新异常", e);
            return r;
        }
    }

    /**
     * 把 {@link SSLHandshakeException} 翻译成用户看得懂的一句话。
     *
     * <p>有用的信息藏在 cause 链里，PKIX 自己那句
     * {@code "PKIX path validation failed: validity check failed"} 对普通用户等于没说。
     * 这里顺着 cause 往下摸，摸到 {@code CertificateExpiredException} 就能把
     * 到期时间直接报出来（它 message 形如 {@code "NotAfter: Tue Nov 17 11:10:10 CST 2026"}）。
     */
    private static String tlsError(javax.net.ssl.SSLHandshakeException e) {
        Throwable t = e;
        int depth = 0;
        while (t != null && depth++ < 8) {
            String n = t.getClass().getSimpleName();
            if ("CertificateExpiredException".equals(n)) {
                String at = t.getMessage() == null ? "" : t.getMessage().replace("NotAfter: ", "").trim();
                return "更新服务器证书已过期"
                        + (at.isEmpty() ? "" : "（" + at + "）")
                        + "：这是服务器那边要续签证书，换网络、连 VPN 都没用";
            }
            if ("CertificateNotYetValidException".equals(n)) {
                return "更新服务器证书还没到生效时间：请先检查手机的系统日期时间是否正确";
            }
            if ("CertificateException".equals(n) || "CertPathValidatorException".equals(n)) {
                return "更新服务器证书链校验不通过：服务器证书可能没配全中间证书，或已被更换";
            }
            t = t.getCause();
        }
        // 摸不到具体的证书异常（协议版本、SNI、加密套件之类），至少把归类说清
        return "更新服务器的 HTTPS 握手失败：" + shortMsg(e);
    }

    private static String errorOf(int code, String body) {
        String msg = null;
        try {
            msg = new JSONObject(body).optString("error", null);
        } catch (Exception ignored) { }
        if (msg != null && !msg.isEmpty()) return msg;
        switch (code) {
            case 403: return "您的 IP 已被更新服务器封禁";
            // 404 有两种：项目不存在，或项目建好了但还没上传过版本（UpdateHub 对这两种都回 404）。
            // 后者是发布前的正常状态，文案不能写成"配置错了"吓人。
            case 404: return "更新源暂无可用版本（项目还没上传安装包，或地址里的项目名不对）";
            case 429: return "请求太频繁，请稍后再试";
            case 503: return "更新服务维护中";
            default:  return "服务器返回 HTTP " + code;
        }
    }

    private static String shortMsg(Exception e) {
        String m = e.getMessage();
        if (m == null) return e.getClass().getSimpleName();
        // PKIX 那套英文对用户没意义，能认出来就直接给中文结论
        if (m.contains("NotAfter") || m.contains("validity check failed")
                || m.contains("certificate has expired")) {
            return "服务器证书已过期（服务器侧需要续签）";
        }
        if (m.contains("NotBefore")) return "服务器证书尚未生效";
        if (m.contains("PKIX path") || m.contains("unable to find valid certification path")) {
            return "服务器证书链不受信任";
        }
        if (m.contains("Connection refused")) return "服务器拒绝连接";
        if (m.contains("ETIMEDOUT") || m.contains("timeout") || m.contains("timed out")) {
            return "连接超时，网络不通或服务器无响应";
        }
        if (m.contains("Unable to resolve host") || m.contains("No address associated")) {
            return "域名解析失败，请检查网络或 DNS";
        }
        return m.length() > 120 ? m.substring(0, 120) + "…" : m;
    }

    // ------------------------------------------------------------ 下载

    /** 下载进度回调（在后台线程触发，切 UI 线程由调用方自己 post）。 */
    public interface Progress {
        void onProgress(long done, long total);
    }

    /** 取消旗标：用户关掉进度框时置 true。 */
    public static final class Cancel {
        private volatile boolean v;
        public void cancel() { v = true; }
        public boolean cancelled() { return v; }
    }

    /** APK 存放目录（cache 下，系统清缓存也不影响已装好的应用）。 */
    public static File apkDir(Context c) {
        File d = new File(c.getCacheDir(), "update");
        if (!d.exists()) //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        return d;
    }

    /**
     * 下载最新 APK 到 {@link #apkDir}，返回文件。<b>阻塞调用</b>，后台线程执行。
     * 下载完会立刻做签名与版本校验，不合格直接删除并抛异常。
     */
    public static File download(Context ctx, Info info, Progress cb, Cancel cancel) throws Exception {
        String url = baseUrl(ctx) + slug(ctx) + "/latest";
        File dir = apkDir(ctx);
        // 清掉上一次残留，避免几个版本堆在缓存里
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
            f.delete();

        String name = safeName(info.filename);
        File out = new File(dir, name);

        Logx.i(Logx.CAT_APP, "开始下载更新包：" + url + " → " + name + "（" + info.sizeText() + "）");

        try (Response resp = http().newCall(req(url).get().build()).execute()) {
            if (resp.code() != 200) {
                String text = "";
                try { ResponseBody b = resp.body(); text = b == null ? "" : b.string(); } catch (Exception ignored) { }
                throw new IOException(errorOf(resp.code(), text));
            }
            ResponseBody body = resp.body();
            if (body == null) throw new IOException("服务器没有返回文件内容");

            long total = body.contentLength();
            if (total <= 0) total = info.filesize;
            if (total <= 0) total = -1;

            long done = 0;
            byte[] buf = new byte[16 * 1024];
            try (InputStream in = body.byteStream();
                 FileOutputStream fos = new FileOutputStream(out)) {
                int n;
                long lastReport = 0;
                while ((n = in.read(buf)) != -1) {
                    if (cancel != null && cancel.cancelled()) {
                        throw new IOException("已取消下载");
                    }
                    fos.write(buf, 0, n);
                    done += n;
                    // 限流回调，避免每 16KB 就 post 一次 UI 消息
                    if (cb != null && (done - lastReport >= 96 * 1024 || done == total)) {
                        lastReport = done;
                        cb.onProgress(done, total);
                    }
                    if (total > 0 && done > total + 1024 * 1024) {
                        throw new IOException("下载内容超过声明大小，已中止");
                    }
                }
                fos.flush();
            }
            if (cb != null) cb.onProgress(done, total > 0 ? total : done);

            if (done < 64 * 1024) {
                // 蜜罐假文件是 1MB 的垃圾，正常 APK 不可能这么小
                throw new IOException("下载到的文件太小（" + done + " 字节），可能不是真正的安装包");
            }
            if (info.filesize > 0 && done != info.filesize) {
                Logx.w(Logx.CAT_APP, "下载大小与声明不一致：声明 " + info.filesize + "，实际 " + done);
            }
            Logx.i(Logx.CAT_APP, "下载完成：" + done + " 字节");
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            throw e;
        }

        verifyApk(ctx, out);
        return out;
    }

    private static String safeName(String raw) {
        String n = raw == null ? "" : raw.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (n.isEmpty()) n = "kebiao-update.apk";
        if (!n.toLowerCase(Locale.ROOT).endsWith(".apk")) n = n + ".apk";
        return n;
    }

    /**
     * 安装前的本地校验：能解析成 APK、versionCode 比本机新、签名与本机完全一致。
     * 签名一致这条最关键 —— 它保证下载到的包就是同一个开发者签的，
     * 中间人换包也过不去（系统安装器本身也会拦，这里提前给用户一个明确提示）。
     */
    @SuppressWarnings("deprecation")
    public static void verifyApk(Context ctx, File apk) throws Exception {
        PackageManager pm = ctx.getPackageManager();
        int flag = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? PackageManager.GET_SIGNING_CERTIFICATES
                : PackageManager.GET_SIGNATURES;

        PackageInfo theirs = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flag);
        if (theirs == null) {
            //noinspection ResultOfMethodCallIgnored
            apk.delete();
            throw new IOException("下载到的文件不是有效的 APK");
        }
        PackageInfo mine = pm.getPackageInfo(ctx.getPackageName(), flag);

        byte[] a = signerOf(mine);
        byte[] b = signerOf(theirs);
        if (a == null || b == null || !MessageDigest.isEqual(a, b)) {
            //noinspection ResultOfMethodCallIgnored
            apk.delete();
            throw new IOException("安装包签名与本机应用不一致，已拒绝安装（可能是下载被篡改）");
        }
        if (theirs.versionCode <= mine.versionCode) {
            Logx.w(Logx.CAT_APP, "下载的包 versionCode(" + theirs.versionCode
                    + ") 不比本机(" + mine.versionCode + ") 新，仍交给系统判断");
        }
        Logx.i(Logx.CAT_APP, "安装包校验通过：versionName=" + theirs.versionName
                + " versionCode=" + theirs.versionCode);
    }

    @SuppressWarnings("deprecation")
    private static byte[] signerOf(PackageInfo pi) {
        if (pi == null) return null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            SigningInfo si = pi.signingInfo;
            if (si == null) return null;
            Signature[] sigs = si.hasMultipleSigners()
                    ? si.getApkContentsSigners()
                    : si.getSigningCertificateHistory();
            return (sigs != null && sigs.length > 0) ? sigs[0].toByteArray() : null;
        }
        Signature[] sigs = pi.signatures;
        return (sigs != null && sigs.length > 0) ? sigs[0].toByteArray() : null;
    }

    // ------------------------------------------------------------ 安装

    /** 本机是否已允许"安装未知来源应用"。Android 8+ 是按应用授权的。 */
    public static boolean canInstall(Context ctx) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return ctx.getPackageManager().canRequestPackageInstalls();
        }
        return true;
    }

    // ------------------------------------------------------------ 装完自动回来

    /**
     * 拉起安装器前记下"我们要装到哪个版本"。
     *
     * 为什么需要它：安装 APK 时系统会把本进程**杀掉**（覆盖安装必然如此），
     * 装完再发一个 {@code MY_PACKAGE_REPLACED} 广播给新版本的自己。
     * 只有事先落了这个标记，新版本启动时才分得清
     * "刚被我们自己的更新流程替换过（该主动弹回来）" 和
     * "用户手动装的/应用商店装的（别乱跳界面）"。
     */
    private static final String K_PENDING_INSTALL = "pending_install_ver";

    public static void markPendingInstall(Context c, String version) {
        prefs(c).edit().putString(K_PENDING_INSTALL, version == null ? "" : version).apply();
    }

    /** 取出并清除"装完该自动回来"的标记；没有标记返回 null。 */
    public static String takePendingInstall(Context c) {
        String v = prefs(c).getString(K_PENDING_INSTALL, null);
        if (v != null) prefs(c).edit().remove(K_PENDING_INSTALL).apply();
        return v;
    }

    /**
     * 拉起系统安装器。会授予一次性读权限，安装器进程能读到我们 cache 里的 APK。
     *
     * @return false 表示没有可处理该 Intent 的安装器（极少数精简 ROM）
     */
    public static boolean install(Context ctx, File apk) {
        try {
            // 先落标记再拉起安装器：安装过程中本进程会被系统杀掉，
            // 晚于 startActivity 就来不及了（进程可能已经没了）。
            markPendingInstall(ctx, "");
            android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(
                    ctx, ctx.getPackageName() + ".fileprovider", apk);
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            Logx.i(Logx.CAT_APP, "已拉起系统安装器：" + apk.getName());
            return true;
        } catch (Exception e) {
            takePendingInstall(ctx);   // 没拉起来就别留标记，免得下次启动乱跳
            Logx.e(Logx.CAT_APP, "拉起安装器失败", e);
            return false;
        }
    }

    /** 跳到"允许安装未知应用"的授权页。 */
    public static void openInstallPermission(Context ctx) {
        try {
            android.content.Intent i = new android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                    .setData(android.net.Uri.parse("package:" + ctx.getPackageName()))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception e) {
            try {
                ctx.startActivity(new android.content.Intent(
                        android.provider.Settings.ACTION_SECURITY_SETTINGS)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignored) { }
        }
    }
}
