package cn.edu.sdpt.kebiao.data;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import cn.edu.sdpt.kebiao.core.CampusException;
import cn.edu.sdpt.kebiao.core.Config;
import cn.edu.sdpt.kebiao.core.Logx;
import cn.edu.sdpt.kebiao.core.TokenStore;
import cn.edu.sdpt.kebiao.net.Net;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 校园数据客户端 —— 成绩 / 教学计划 / 智慧学工 / 综测 / 门户公告。
 *
 * <p>与课表完全解耦：课表用 Token 头（移动教务 JWT），这里全部走统一认证的
 * Cookie 会话（IDP_SEC_TOKEN → 各业务系统的 SSO 落地）。
 *
 * <p>所有方法都是阻塞调用，必须在后台线程执行。
 */
public final class CampusApi {

    private static final String TAG = "CampusApi";
    private static final MediaType FORM =
            MediaType.parse("application/x-www-form-urlencoded; charset=utf-8");
    private static final MediaType JSON_TYPE =
            MediaType.parse("application/json; charset=utf-8");

    /** 学工/门户都要求一个像浏览器的 UA（移动教务 App 的 UA 会被判非法） */
    private static final String WEB_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36";

    public static final String XG_BASE = "https://xg.sdpt.edu.cn";
    public static final String EIP_BASE = "https://eip.sdpt.edu.cn";
    public static final String JW_WEB = "https://jw.sdpt.edu.cn";

    /** 学工各业务的 SSO 落地入口 */
    private static final String GO_XG_BASE =
            "/api/bff/v1.2/enduser/portal/sso/go_32eb7c9771ad07baff3cbde52caf7b5axZv5Zwl8VAg";

    /** 融合门户 SSO 落地入口 */
    private static final String GO_EIP =
            "/api/bff/v1.2/enduser/portal/sso/go_e70d03cb3552434a4a1f3ae16aeff539e7IPdq5mDgc";

    /** 教务 Web（教学计划）SSO 落地入口 */
    private static final String GO_JW =
            "/api/bff/v1.2/enduser/portal/sso/go_a016aadf8254df286e831b5bd529dcacSFLtserftCW";

    /** 学生身份 id（学工接口固定值） */
    public static final String STUDENT_ROLE = "ee7033e0db0642dbb55dc9c2e3869861";

    private final Context ctx;
    private final TokenStore store;

    public CampusApi(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.store = new TokenStore(this.ctx);
    }

    // ============================================================ 底层

    /**
     * 手动跟 3xx 执行。
     *
     * <p>为什么不用 OkHttp 自带的 followRedirects：全局 client 关掉了自动重定向
     * （SSO 链要自己读 Location，否则 IDP_SEC_TOKEN 那几跳会被自动吞掉）。
     * 但学工这三个模块接口恰恰靠 302 把 role/module cookie 种下去 ——
     * 不跟的话 {@code selectRole.do} 只会返回一个 0 字节的空壳，
     * 后续模块接口统一返回 40x 的 HTML 错误页，表现就是「活动列表一直是"—"」。
     */
    private String execFollow(Request req, int maxHops) throws IOException {
        Request cur = req;
        for (int i = 0; i < maxHops; i++) {
            try (Response resp = Net.client(ctx).newCall(cur).execute()) {
                int code = resp.code();
                if (code >= 300 && code < 400 && code != 304) {
                    String loc = resp.header("Location");
                    if (loc == null || loc.isEmpty()) return "";
                    String next = resolve(cur.url().toString(), loc);
                    // ★ 不要在这里 putCookies：全局 jar 已经由 Set-Cookie 更新过了，
                    //   再灌一遍上一跳的快照会把这一跳刚下发的模块 JSESSIONID 顶掉。
                    Logx.i(Logx.CAT_NET, "学工跳转[" + i + "]: " + code + " → " + routeOf(next));
                    cur = new Request.Builder().url(next).get()
                            .header("User-Agent", WEB_UA)
                            .header("Referer", cur.url().toString())
                            .build();
                    continue;
                }
                ResponseBody rb = resp.body();
                String out = rb == null ? "" : rb.string();
                Logx.i(Logx.CAT_NET, "学工响应结束：code=" + code + " 长度=" + out.length()
                        + " 类型=" + resp.header("Content-Type")
                        + " Set-Cookie=" + head(String.valueOf(resp.headers("Set-Cookie")), 160));
                return out;
            }
        }
        return "";
    }

    private String exec(Request req) throws IOException {
        try (Response resp = Net.client(ctx).newCall(req).execute()) {
            ResponseBody rb = resp.body();
            return rb == null ? "" : rb.string();
        }
    }

    /** 带 Cookie 的 GET；cookies 为 "a=1; b=2"，可为 null */
    private String get(String url, String cookies, Map<String, String> headers)
            throws IOException {
        if (cookies != null && !cookies.isEmpty()) Net.putCookies(url, cookies);
        Request.Builder b = new Request.Builder().url(url).get()
                .header("User-Agent", WEB_UA)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) b.header(e.getKey(), e.getValue());
        return exec(b.build());
    }

    private String postForm(String url, String body, String cookies, Map<String, String> headers)
            throws IOException {
        if (cookies != null && !cookies.isEmpty()) Net.putCookies(url, cookies);
        Request.Builder b = new Request.Builder().url(url)
                .post(RequestBody.create(body == null ? "" : body, FORM))
                .header("User-Agent", WEB_UA)
                .header("Accept", "*/*")
                .header("X-Requested-With", "XMLHttpRequest");
        if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) b.header(e.getKey(), e.getValue());
        return exec(b.build());
    }

    /**
     * 表单 POST，且手动跟 3xx（学工模块接口用）。
     *
     * <p>★ 这里**故意不调 Net.putCookies**：学工模块的 JSESSIONID 是 warmUp 之后由
     * 服务端 Set-Cookie 种进全局 jar 的；如果再把「ensureXgSession 返回的那串快照」
     * 写回去，会按同名覆盖成一跳之前的旧值，模块接口随即返回 403 错误页
     * （真机日志：`活动列表[2271] ... <title>403</title>`）。
     * 全局 jar 里已经有全部 cookie，OkHttp 会自动带，不需要我们再灌一遍。
     */
    private String postFollow(String url, String body, String cookies, Map<String, String> headers)
            throws IOException {
        // 见方法注释：不覆盖全局 jar 里的模块 cookie
        // ★ 必须像浏览器一样带上 Origin / Sec-Fetch-*。
        //   金智学工的网关对 POST 做同源校验：只带 Referer 不带 Origin 时，
        //   请求会被判成跨站伪造，直接返回那张只有 403.png 的异常页
        //   （正文全空、标题只有「403」），看起来像"没权限"，其实是没过 CSRF。
        Request.Builder b = new Request.Builder().url(url)
                .post(RequestBody.create(body == null ? "" : body, FORM))
                .header("User-Agent", WEB_UA)
                .header("Accept", "*/*")
                .header("Origin", XG_BASE)
                .header("Sec-Fetch-Site", "same-origin")
                .header("Sec-Fetch-Mode", "cors")
                .header("Sec-Fetch-Dest", "empty")
                .header("X-Requested-With", "XMLHttpRequest");
        if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) b.header(e.getKey(), e.getValue());
        Logx.i(Logx.CAT_NET, "学工POST " + routeOf(url) + " body=" + head(body, 200));
        return execFollow(b.build(), 5);
    }

    private String postJson(String url, String body, String cookies, Map<String, String> headers)
            throws IOException {
        if (cookies != null && !cookies.isEmpty()) Net.putCookies(url, cookies);
        Request.Builder b = new Request.Builder().url(url)
                .post(RequestBody.create(body == null ? "{}" : body, JSON_TYPE))
                .header("User-Agent", WEB_UA)
                .header("Accept", "*/*");
        if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) b.header(e.getKey(), e.getValue());
        return exec(b.build());
    }

    /**
     * 跟随统一认证的 SSO 跳转链，返回最终落地的 URL 与该域下的 Cookie 串。
     * 只跟 30x 与 meta/js 刷新；跑满 MAX_HOPS 就停。
     */
    private String[] followSso(String goPath, String username) throws CampusException {
        String at = store.authToken();
        if (at == null || at.isEmpty()) throw new CampusException("尚未登录，请先完成统一认证");
        String cookie = "IDP_SEC_TOKEN=" + at;

        String url = Config.AUTH_BASE + goPath;
        java.util.Set<String> seen = new java.util.HashSet<>();
        int status = 0;
        for (int hop = 0; hop <= Config.MAX_HOPS; hop++) {
            if (!seen.add(url)) break;
            Request.Builder b = new Request.Builder().url(url).get()
                    .header("User-Agent", WEB_UA)
                    .header("Referer", Config.AUTH_BASE + "/frontend/enduser/")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
            if (url.contains("authserver.sdpt.edu.cn")) {
                Net.putCookies(url, cookie);
                b.header("Cookie", cookie);
            }
            String loc = null;
            String body = "";
            try (Response resp = Net.client(ctx).newCall(b.build()).execute()) {
                status = resp.code();
                loc = resp.header("Location");
                ResponseBody rb = resp.body();
                body = rb == null ? "" : rb.string();
            } catch (IOException e) {
                throw new CampusException("网络错误：" + e.getMessage());
            }
            if (status >= 300 && status < 400 && loc != null) {
                url = resolve(url, loc);
                continue;
            }
            // 有些落地页用 JS 跳转
            String js = findJsRedirect(body);
            if (js != null) {
                String next = resolve(url, js);
                if (!next.equals(url)) {
                    url = next;
                    continue;
                }
            }
            break;
        }
        Logx.i(Logx.CAT_NET, "SSO落地(" + goPath.substring(goPath.length() - 8) + "): " + routeOf(url));
        return new String[]{url, url.contains("authserver") ? "" : cookieFor(url)};
    }

    /** 从全局 Jar 里读该 URL 能匹配到的全部 cookie，拼成请求头 */
    private String cookieFor(String url) {
        okhttp3.HttpUrl u = okhttp3.HttpUrl.parse(url);
        if (u == null) return "";
        List<okhttp3.Cookie> list = Net.client(ctx).cookieJar().loadForRequest(u);
        StringBuilder sb = new StringBuilder();
        for (okhttp3.Cookie c : list) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(c.name()).append('=').append(c.value());
        }
        return sb.toString();
    }

    static String resolve(String base, String rel) {
        try {
            okhttp3.HttpUrl b = okhttp3.HttpUrl.parse(base);
            if (b == null) return rel;
            okhttp3.HttpUrl r = b.resolve(rel);
            return r == null ? rel : r.toString();
        } catch (Exception e) {
            return rel;
        }
    }

    private static String routeOf(String url) {
        try {
            java.net.URL u = new java.net.URL(url);
            String p = u.getPath() == null ? "" : u.getPath();
            String s = u.getHost() + p;
            return s.length() > 70 ? s.substring(0, 70) + "…" : s;
        } catch (Exception e) {
            return "-";
        }
    }

    private static java.util.regex.Pattern[] JS_REDIRECT = {
            java.util.regex.Pattern.compile("window\\.location\\.href\\s*=\\s*['\"]([^'\"]+)['\"]"),
            java.util.regex.Pattern.compile("location\\.href\\s*=\\s*['\"]([^'\"]+)['\"]"),
            java.util.regex.Pattern.compile("window\\.location\\s*=\\s*['\"]([^'\"]+)['\"]"),
            java.util.regex.Pattern.compile("location\\s*=\\s*['\"]([^'\"]+)['\"]"),
    };

    private static String findJsRedirect(String html) {
        if (html == null || html.isEmpty()) return null;
        for (java.util.regex.Pattern p : JS_REDIRECT) {
            java.util.regex.Matcher m = p.matcher(html);
            if (m.find()) {
                String v = m.group(1).trim();
                if (!v.isEmpty() && !v.startsWith("javascript:")) return v;
            }
        }
        return null;
    }

    // ============================================================ 成绩

    /**
     * 全部学期的成绩。接口一次性返回，按 xnxqid 分组。
     *
     * <p>返回 Map：key = 学期 id（如 2026-2027-1），value = 该学期成绩列表。
     */
    public java.util.LinkedHashMap<String, List<Models.Grade>> fetchGrades()
            throws CampusException {
        String token = ensureYdjwToken();
        Map<String, String> hd = new java.util.HashMap<>();
        hd.put("Token", token);
        hd.put("Content-Type", "application/x-www-form-urlencoded");
        String url = Config.YDJW_BASE + "/njwhd/student/termGPA?semester=&type=1";
        String text;
        try {
            text = postForm(url, "", null, hd);
        } catch (IOException e) {
            throw new CampusException("网络错误：" + e.getMessage());
        }
        Logx.i(Logx.CAT_NET, "termGPA raw[" + (text == null ? -1 : text.length()) + "] "
                + (text == null ? "null" : text.substring(0, Math.min(400, text.length()))));
        JSONObject obj = parseObj(text);
        Object data = unwrap(obj, "成绩");
        // 真实结构：{"data":[{"achievement":[ {courseName, fraction, credit, jd, kkxq ...} ]}]}
        // data 是数组，成绩条目埋在 data[0].achievement 里。
        JSONArray arr = null;
        if (data instanceof JSONArray) {
            JSONArray outer = (JSONArray) data;
            for (int i = 0; i < outer.length() && arr == null; i++) {
                JSONObject one = outer.optJSONObject(i);
                if (one == null) continue;
                JSONArray inner = one.optJSONArray("achievement");
                if (inner == null) inner = one.optJSONArray("achievements");
                if (inner != null) arr = inner;
            }
            if (arr == null) arr = outer;   // 兜底：万一直接就是条目数组
        } else if (data instanceof JSONObject) {
            JSONObject d = (JSONObject) data;
            for (String k : new String[]{"achievement", "achievements", "rows", "list"}) {
                if (d.optJSONArray(k) != null) { arr = d.optJSONArray(k); break; }
            }
        }
        if (arr == null) throw new CampusException("成绩数据格式异常（未返回列表）");

        java.util.LinkedHashMap<String, List<Models.Grade>> out = new java.util.LinkedHashMap<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it == null) continue;
            Models.Grade g = new Models.Grade();
            g.name = s(it, "courseName", "kcmc", "course_name");
            if (g.name.isEmpty()) continue;
            g.code = s(it, "courseId", "courseCode", "kch");
            g.type = s(it, "curriculumAttributes", "kcsx", "attribute");
            g.nature = s(it, "courseNature", "kcxz", "nature");
            g.examType = s(it, "examName", "ksfs", "examType");
            g.credit = s(it, "credit", "xf", "creditValue");
            g.score = s(it, "fraction", "cj", "score", "grade");
            g.gpa = s(it, "jd", "gpa", "gradePoint");
            g.status = s(it, "sfjg", "status", "result");
            g.term = s(it, "kkxq", "xnxqid", "semesterId", "term", "xnxq01id");
            g.teacher = s(it, "teacherName", "jsxm", "teacher");
            String key = g.term.isEmpty() ? "未知学期" : g.term;
            List<Models.Grade> bucket = out.get(key);
            if (bucket == null) {
                bucket = new ArrayList<>();
                out.put(key, bucket);
            }
            bucket.add(g);
        }
        // ★ 空成绩不是错误。新生第一节学期、成绩还没录入时，接口照样返回
        //   {"code":"1","Msg":"success","data":[{"achievement":[],"zxfjd":"0"}]}。
        //   以前这里 throw「本学期暂无成绩」，上层就把它当失败渲染，还挂了个
        //   「重试」按钮 —— 点一百次也还是空，用户只会以为功能坏了。
        //   现在原样返回空表，由页面按「还没出成绩」的正常空态展示。
        return out;
    }

    // ============================================================ 教学计划

    /**
     * 教学计划：先拿教务 Web 会话，再分页拉 pyfa_query。
     */
    public List<Models.PlanCourse> fetchPlan() throws CampusException {
        String[] land = followSso(GO_JW, store.username());
        String ck = cookieFor(JW_WEB + "/jsxsd/");
        if (ck.isEmpty()) ck = land[1];

        List<Models.PlanCourse> out = new ArrayList<>();
        int page = 1;
        int total = Integer.MAX_VALUE;
        while (page <= 20 && out.size() < total) {
            String url = JW_WEB + "/jsxsd/pyfa/pyfa_query?islist=1&pageNum=" + page + "&pageSize=200";
            Map<String, String> hd = new java.util.HashMap<>();
            hd.put("Referer", JW_WEB + "/jsxsd/pyfa/pyfa_query");
            hd.put("Accept", "application/json, text/javascript, */*; q=0.01");
            hd.put("X-Requested-With", "XMLHttpRequest");
            String text;
            try {
                text = get(url, ck, hd);
            } catch (IOException e) {
                throw new CampusException("网络错误：" + e.getMessage());
            }
            JSONObject obj = parseObj(text);
            if (obj == null) throw new CampusException("教学计划接口未返回 JSON（会话可能已失效）");
            String msg = obj.optString("msg", "");
            if (!msg.isEmpty()) throw new CampusException(msg);

            JSONArray rows = obj.optJSONArray("rows");
            if (rows == null) rows = obj.optJSONArray("data");
            if (rows == null) break;
            try {
                total = obj.optInt("total", rows.length());
            } catch (Exception ignored) { }

            for (int i = 0; i < rows.length(); i++) {
                JSONObject it = rows.optJSONObject(i);
                if (it == null) continue;
                Models.PlanCourse p = new Models.PlanCourse();
                // 真实字段（21-11-10 抓包确认）：
                //   kc_mc 课程名 / kch 课程号 / xf 学分 / zxs 总学时
                //   kclb_mc 课程类别（必修·选修）/ kctxmc 课程体系（公共课）
                //   khlb_mc 考核类别（考查·考试）/ kkxq 开课学期
                // 注意课程名是 kc_mc（带下划线），不是 kcmc —— 少了它整张计划会被全跳过。
                p.name = s(it, "kc_mc", "kcmc", "courseName", "name");
                p.code = s(it, "kch", "courseCode", "code");
                p.credit = s(it, "xf", "credit");
                p.type = s(it, "kclb_mc", "kcxzmc", "courseType", "type");
                p.term = s(it, "kkxq", "term", "suggestTerm");
                p.exam = s(it, "khlb_mc", "khfsmc", "examType", "exam");
                p.hours = s(it, "zxs", "hours");
                if (p.name.isEmpty()) continue;
                out.add(p);
            }
            if (rows.length() < 200) break;
            page++;
        }
        // 空计划同样不是错误（新生、或者教务没开放教学计划），交给页面按空态展示。
        return out;
    }

    // ============================================================ 智慧学工

    /**
     * 智慧学工会话。
     *
     * 光走一次 SSO 是不够的 —— 学工是「一平台多应用」，登录后只有首页基础会话，
     * 各业务模块（xshdapp 活动 / zhcptybbapp 综测）还要单独开一次：
     *
     *   1) getAppConfig.do?appId=&appName=   取模块配置（这一步会把 appName 绑进会话）
     *   2) funauthapp/selectRole.do         选身份 ROLEID=学生
     *   3) /xsfw/sys/{appName}/*default/index.do?THEME=purple   唤醒模块
     *
     * 少这三步，模块接口返回的不是 JSON，而是一整页登录 / 无权限 HTML，
     * 表现就是「活动列表 / 综测 一直加载不出来」。
     */
    /**
     * ★ 学工会话建立的全局互斥锁（2026-11-25 修 BUG「第一次进去有概率打不开，第二次正常」）。
     *
     * <p>为什么必须是**全局一把锁**而不是按 appName 分锁：学工这两个模块（xshdapp /
     * zhcptybbapp）共用同一个 OkHttp CookieJar，`_WEU` 在 `Path=/xsfw/` 上只有一条。
     * 两个 app 各自 changeAppRole 都会下发新的 `_WEU` 覆盖那一条 —— 分锁的话它们仍然会
     * 互相顶掉对方刚种好的角色会话。
     *
     * <p>为什么需要这把锁：一个页面会**同时**发起多个学工接口（综合测评页就打
     * getAvailableXnXq / getPcInfoByXnXq / cpjgcxbgdz 三个，活动报名页还有列表 + 详情），
     * 每个后台线程进来都会先 `cookieFor()` 判断"有没有 _WEU"。没有并发保护时，几个线程
     * 同时判定"没有"，就各自跑一遍 {@link #followSso}。每跑一次 SSO 都下发新的
     * JSESSIONID，把前一个刚建立的基础会话冲掉，最后谁也不是完整的 —— 表现就是首次进入
     * 有概率报「无法访问」，退出去再进一次（此时 jar 里已经有一条能用的 _WEU）就正常。
     *
     * <p>加锁后语义变成：第一个线程建会话，其余线程排队；排到时通过方法里的双检
     * （再次读 cookie）发现已经有 _WEU，直接复用返回，不会重复 SSO。
     */
    private static final Object XG_SESSION_LOCK = new Object();

    /**
     * ★ 学工会话「已就绪」记录（2026-11-25）：appName → 握手成功的那一刻（毫秒）。
     *
     * <p>没有它的时候，<b>每一个</b>学工接口调用都会完整重跑一遍
     * 「模块配置 → changeAppRole → setXgCommonAppRole → 唤醒模块」四次网络往返，
     * 单次 1~2 秒。活动报名页首屏 + 翻页、综合测评页三个接口，全都各跑一遍，
     * 既慢又互相打断（并发线程各自 changeAppRole 会互相覆盖 _WEU）。
     *
     * <p>★ 为什么记**时间**而不是记 _WEU 的值：实测（2026-11-25 02:49，雷电模拟器）
     * 业务接口<b>每响应一次都会下发新的 _WEU</b>（`Set-Cookie: _WEU=...`）。
     * 所以「_WEU 值变了」根本不能说明会话失效 —— 拿它当指纹会一直失配，
     * 快路径永远进不去（这正是第一版写法没生效的原因）。
     *
     * <p>现在的判据：距上次握手在 {@link #XG_READY_TTL} 内，且 jar 里 _WEU 与
     * 基础会话都还在 → 认为会话可用，直接返回。超过 TTL 才重走一遍，
     * 既不会拿过期会话去打接口，也不会每页都握一次手。
     *
     * <p>用 static：CampusApi 每个页面 new 一个，状态必须跨实例共享，否则等于没缓存。
     */
    private static final java.util.Map<String, Long> XG_READY =
            java.util.Collections.synchronizedMap(new java.util.HashMap<String, Long>());

    /** 学工会话就绪的有效期。学工服务端的模块会话本身按小时级过期，10 分钟足够保守。 */
    private static final long XG_READY_TTL = 10 * 60 * 1000L;

    private String ensureXgSession() throws CampusException {
        return ensureXgSession("xshdapp");
    }

    private String ensureXgSession(String appName) throws CampusException {
        synchronized (XG_SESSION_LOCK) {
            return ensureXgSessionLocked(appName);
        }
    }

    /** 从 cookie 串里捞出 _WEU 的值；没有则返回空串。 */
    private static String weuOf(String ck) {
        if (ck == null || ck.isEmpty()) return "";
        for (String part : ck.split(";")) {
            String p = part.trim();
            if (p.startsWith("_WEU=")) return p.substring(5);
        }
        return "";
    }

    private String ensureXgSessionLocked(String appName) throws CampusException {
        String at = store.authToken();
        if (at == null || at.isEmpty()) throw new CampusException("尚未登录，请先完成统一认证");

        String referer0 = XG_BASE + "/xsfw/sys/" + appName + "/*default/index.do?THEME=purple";

        // ★ 快路径：这个 app 的会话最近刚建好，且 jar 里 _WEU 还在
        //   → 直接用，一次网络都不发。这是「首次进入慢、再次进入快」的真正修法。
        Long readyAt = XG_READY.get(appName);
        if (readyAt != null) {
            long age = System.currentTimeMillis() - readyAt;
            String now = cookieFor(referer0);
            if (age >= 0 && age < XG_READY_TTL && now.contains("_WEU")) {
                Logx.i(Logx.CAT_NET, "学工会话就绪(" + appName + ")，跳过整个握手（"
                        + (age / 1000) + "s 前建立的）");
                return now;
            }
            Logx.i(Logx.CAT_NET, "学工会话需要重建(" + appName + ")："
                    + (age >= XG_READY_TTL ? "超过 " + (XG_READY_TTL / 60000) + " 分钟" : "cookie 里没有 _WEU"));
            XG_READY.remove(appName);
        }

        // ★ 幂等：已经有 _WEU 就**不要**再走一次 SSO 落地。
        //   每走一次都会下发新的 JSESSIONID，把上一轮给模块种下的会话冲掉，
        //   表现就是「活动列表一直是 403 错误页」，而且怎么看都是"会话建了"。
        String baseUrl = XG_BASE + "/xsfw/sys/xggzptapp/index.do";
        String ck = cookieFor(baseUrl);
        if (ck.isEmpty() || !ck.contains("_WEU")) {
            String[] land = followSso(GO_XG_BASE, store.username());
            ck = cookieFor(baseUrl);
            if (ck.isEmpty() || !ck.contains("_WEU")) ck = land[1];
        } else {
            Logx.i(Logx.CAT_NET, "学工基础会话已存在，复用（不再重复 SSO 落地）");
        }
        if (ck == null || ck.isEmpty()) {
            throw new CampusException("智慧学工会话建立失败（校园网不可用时无法访问）");
        }

        String appId = "xshdapp".equals(appName) ? "4805589443814173" : "5275772372599202";
        String referer = XG_BASE + "/xsfw/sys/" + appName + "/*default/index.do?THEME=purple";
        Map<String, String> hd = h("Referer", referer, "Accept", "*/*");

        // 1) 模块配置：顺带从 HEADER.dropMenu 里读出本账号在这个应用下的角色 id
        String cfgUrl = XG_BASE + "/xsfw/sys/swpubapp/indexmenu/getAppConfig.do"
                + "?appId=" + appId + "&appName=" + appName;
        String roleId = "";
        try {
            String cfg = get(cfgUrl, ck, hd);
            roleId = pickRoleId(cfg);
            Logx.i(Logx.CAT_NET, "学工模块配置(" + appName + ")[" + len(cfg) + "] roleId="
                    + roleId + " " + head(cfg, 120));
        } catch (IOException e) {
            Logx.w(Logx.CAT_NET, "学工模块配置失败(" + appName + ")：" + e.getMessage());
        }
        if (roleId.isEmpty()) roleId = STUDENT_ROLE;

        // 2) 切角色 —— ★ 这是 403 的真根因。
        //    学工前端真正调的是 changeAppRole/{appName}/{roleId}.do，然后再
        //    setXgCommonAppRole.do 把角色记到公共档案上；只调 selectRole.do 是无效的
        //    （它稳定返回 200 + 空体，看起来"成功"，其实角色根本没切）。
        try {
            String cUrl = XG_BASE + "/xsfw/sys/funauthapp/api/changeAppRole/"
                    + appName + "/" + roleId + ".do";
            Request cReq = new Request.Builder().url(cUrl)
                    .post(RequestBody.create("", FORM))
                    .header("User-Agent", WEB_UA)
                    .header("Referer", referer)
                    .header("Accept", "*/*")
                    .header("X-Requested-With", "XMLHttpRequest")
                    .build();
            String cResp = execFollow(cReq, 5);
            Logx.i(Logx.CAT_NET, "学工切角色(" + appName + "/" + roleId + ")[" + len(cResp) + "] "
                    + head(cResp, 160));

            java.util.LinkedHashMap<String, String> common = new java.util.LinkedHashMap<>();
            common.put("requestParamStr", "{\"ROLEID\":\"" + roleId + "\"}");
            Request sReq = new Request.Builder()
                    .url(XG_BASE + "/xsfw/sys/swpubapp/userinfo/setXgCommonAppRole.do")
                    .post(RequestBody.create(formEncode(common), FORM))
                    .header("User-Agent", WEB_UA)
                    .header("Referer", referer)
                    .header("Accept", "*/*")
                    .header("X-Requested-With", "XMLHttpRequest")
                    .build();
            String sResp = execFollow(sReq, 5);
            Logx.i(Logx.CAT_NET, "学工记角色(" + appName + ")[" + len(sResp) + "] " + head(sResp, 120));
        } catch (IOException e) {
            Logx.w(Logx.CAT_NET, "学工切角色失败(" + appName + ")：" + e.getMessage());
        }

        // ★★ 切角色之后必须重新读一次 Jar，绝不能把切之前的 ck 再灌回去。
        //    changeAppRole 的响应里带 `Set-Cookie: _WEU=...; Path=/xsfw/; Secure`，
        //    这个新 _WEU 才是"带着角色"的会话令牌，旧 _WEU 只代表"登录了但没角色"。
        //    OkHttp 的 BridgeInterceptor 已经把它 saveFromResponse 进 Jar 了，
        //    这里再 putCookies(referer, ck) 会用旧快照按名字覆盖回去（MemoryCookieJar.put
        //    是 removeIf(name) + add），新 _WEU 当场被顶掉，后面所有 modules/*.do 一律
        //    403「当前角色权限不足」——之前一直误判成"会话失效/网络不通"就是这个。
        ck = cookieFor(referer);
        Logx.i(Logx.CAT_NET, "学工切角色后重读 cookie(" + appName + ")："
                + (ck.contains("_WEU") ? "_WEU=已更新" : "★ 没有 _WEU"));

        // 3) 唤醒模块：这一步之后 cookie 里才会带上模块自己的 JSESSIONID
        try {
            Request warmReq = new Request.Builder().url(referer).get()
                    .header("User-Agent", WEB_UA)
                    .header("Referer", referer)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .build();
            String warm = execFollow(warmReq, 8);
            String t = warm == null ? "" : warm.replaceAll("\s+", " ");
            int ti = t.indexOf("<title>");
            Logx.i(Logx.CAT_NET, "学工模块唤醒(" + appName + ")[" + len(warm) + "] title="
                    + (ti >= 0 && t.length() > ti + 20 ? t.substring(ti + 7, Math.min(ti + 27, t.length())) : "-")
                    + " cookies=" + Net.jarNames());
            // 唤醒页里若带 appName，说明真的进模块首页了；否则大概率还是"账号选择/无权限"页
            Logx.i(Logx.CAT_NET, "唤醒页含 appName=" + t.contains(appName)
                    + " 含 linkedUuid=" + t.contains("linkedUuid")
                    + " 含 无权=" + t.contains("无权") + " 含 登录=" + t.contains("登录"));
            // 把唤醒页也存一份，否则「403 到底是没登录还是没权限」只能靠猜
            try {
                java.io.File wf = new java.io.File(ctx.getCacheDir(), "xgwarm_" + appName + ".html");
                java.io.FileOutputStream fo2 = new java.io.FileOutputStream(wf);
                fo2.write((warm == null ? "" : warm).getBytes("UTF-8"));
                fo2.close();
            } catch (Throwable ignored) { }
        } catch (IOException e) {
            Logx.w(Logx.CAT_NET, "学工模块唤醒失败(" + appName + ")：" + e.getMessage());
        }

        String ck2 = cookieFor(referer);
        String out = ck2 == null || ck2.isEmpty() ? ck : ck2;
        // ★ 握手完整跑完，记下时间。下一次同一 appName 进来，只要还在 TTL 内
        //   且 _WEU 仍在，就直接走快路径返回（见方法开头的快路径）。
        //   ★ 不要记 _WEU 的值 —— 业务接口每响应一次都会换一个新的 _WEU。
        if (!weuOf(out).isEmpty()) XG_READY.put(appName, System.currentTimeMillis());
        return out;
    }

    /** 排查用：把网关 403 页面存到 cache/xg403.html（只在识别到 403 时调用）。 */
    private void dump403(String text) {
        try {
            java.io.File f = new java.io.File(ctx.getCacheDir(), "xg403.html");
            java.io.FileOutputStream fo = new java.io.FileOutputStream(f);
            fo.write(text.getBytes("UTF-8"));
            fo.close();
            Logx.w(Logx.CAT_NET, "403 页面已存 " + f.getAbsolutePath());
        } catch (Throwable ignored) { }
    }

    /**
     * 从 getAppConfig 的响应里挑角色 id。
     *
     * <p>结构：`{"HEADER":{"dropMenu":[{"id":"...","name":"学生","type":"1"},...]}}`。
     * 优先找 name 含「学生」的那条，其次 name 含「学」的，最后退回 dropMenu[0]。
     * 全都没有时返回空串，由调用方回落常量。
     */
    private static String pickRoleId(String cfg) {
        if (cfg == null || cfg.isEmpty()) return "";
        try {
            JSONObject root = new JSONObject(cfg);
            JSONObject header = root.optJSONObject("HEADER");
            if (header == null) return "";
            JSONArray menu = header.optJSONArray("dropMenu");
            if (menu == null || menu.length() == 0) return "";
            String first = "";
            for (int i = 0; i < menu.length(); i++) {
                JSONObject it = menu.optJSONObject(i);
                if (it == null) continue;
                String id = it.optString("id", "");
                if (id.isEmpty()) continue;
                if (first.isEmpty()) first = id;
                String name = it.optString("name", "");
                if (name.contains("学生")) return id;
            }
            return first;
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 学工业务接口统一入口：先走 WebView 桥（页面上下文里发 XHR），
     * 拿不到 JSON 再退回 OkHttp 直连。桥能过 WIS 的角色态校验，
     * OkHttp 那条路留着当兜底（桥初始化失败 / WebView 被系统限制时）。
     */
    private String xgPost(String appName, String path, String body, String ck)
            throws CampusException {
        String[] got = xgPostMany(appName, new String[]{path}, new String[]{body}, ck);
        String text = got[0];
        if (text == null) {
            throw new CampusException("智慧学工没有响应（校园网不可用时无法访问）");
        }
        return text;
    }

    /**
     * 批量版：**一次**进 WebView 上下文，按序打多个接口。
     *
     * <p>为什么要有批量入口：每次 XgBridge.post 都要建 WebView、加载模块首页、
     * 等内联角色流程跑完，真机上一次约 1.5~3 秒。一个页面上要打 2~3 个接口时
     * 逐条调用就是把这段时间重复付 3 遍，用户看到的就是"转圈转很久然后什么都没有"。
     * 批量入口复用同一个页面上下文，代价只付一次。
     *
     * <p>★ 2026-11-11 修掉的判据 bug：原来这里是
     * {@code if (viaBridge != null && !viaBridge.isEmpty() && parseObj(viaBridge) != null)} 才算命中，
     * 而 WIS 网关在「模块会话/角色态没落地」时回的是 158 字节的
     * {@code {"success":false,"code":"ResourceNotFound","message":"null - null","data":{"referer":"null"}}}，
     * 它**是合法 JSON**，于是被判成"桥命中"，永远不回退、也永远不报错，
     * 上层只看到 data 里没有 actionData，页面就一直空转。
     * 现在改成：桥只要回了 JSON 就采用（它就是服务端的真实答案），
     * 但若这份 JSON 是 Gateway 级的失败（success=false 或 code=ResourceNotFound），
     * 说明是**请求上下文/会话态**问题而不是业务问题，此时才回退 OkHttp 直连再试一次。
     */
    /**
     * 是否启用 WebView 桥。
     *
     * <p>★★ 2026-11-11 第二十三轮：**关闭**。原因不是"桥不够好"，而是它从根上多余。
     *
     * <p>把 403 的真根因（{@code ensureXgSession} 切角色后把旧 ck 灌回 Jar，覆盖掉
     * changeAppRole 下发的新 {@code _WEU}）修掉之后，用主机 curl + 同一份 cookie
     * 实测四个接口全部 200：
     * <ul>
     *   <li>活动报名 {@code modules/studentActionApply/queryStudentApplyAction.do}
     *       → 200 / 8247B / totalCount 37</li>
     *   <li>我的活动 {@code modules/hdll/hdsqjlbg.do} → 200 / 7888B / totalSize 23</li>
     *   <li>综测学期 {@code modules/evaluationResultController/getAvailableXnXq.do}
     *       → 200 / 783B</li>
     *   <li>综测报告单 {@code modules/cpjgcx/cpjgcxbgdz.do}（**平铺** form 参数，不是
     *       data= 也不是 requestParamStr=）→ 200 / 873B / ZCJ 15.00</li>
     * </ul>
     *
     * <p>所以网关要的从来不是"页面 JS 上下文"，而是**带角色的 _WEU**。桥一轮要
     * 建 WebView、加载 WIS 首页、等 DOM 解析完（真机上 WIS 首页还会被
     * parser-blocking 的百度脚本卡在 8872 字节处），代价 1.5~3 秒且极易被系统限制，
     * 收益为零。留着它只会：① 每个页面先白等一轮再回退；② 需要悬浮窗/Activity 嵌套
     * 那一堆挂载代码；③ 在 WebView 版本差异上反复翻车。
     *
     * <p>关掉后链路变成：{@code ensureXgSession} 建会话 → OkHttp 直连打接口，
     * 一次往返，无 WebView、无挂载、无外链拦截。
     */
    private static final boolean USE_XG_BRIDGE = false;

    /**
     * ★ 打一次学工业务接口，遇到网关拒绝就**丢掉会话重建再打一次**（2026-11-25）。
     *
     * <p>这解决的正是用户说的「第一次进去有概率提示无法访问，第二次进去正常」：
     * 以前那次失败要用户自己退出去再进一次才能好，因为旧代码拿到的会话不可用时
     * 只会把错误抛给界面，不会自己重来。现在把"退出去再进一次"自动化在这里。
     *
     * <p>只重试一次：真断网 / 学校真没开放权限时，重试第二次也一样失败，
     * 无限重试只会让用户等更久还看不出问题。
     */
    private String xgPostRetry(String appName, String path, String body)
            throws CampusException {
        // ★ 第一次必须走正常快路径（10 分钟内的会话直接复用）。这里**不能**提前
        //   XG_READY.remove —— 那样每次进页面都会白跑一遍四步握手，把 BUG1 修好
        //   的同时又把「进页面慢 2 秒」还回来（2026-11-25 实测踩过）。
        String ck = ensureXgSession(appName);
        String text = xgPost(appName, path, body, ck);
        if (!isGatewayReject(text)) return text;

        // 走到这里说明会话在服务端已不认（过期 / 被别的设备顶掉 / 角色态丢了）
        Logx.w(Logx.CAT_NET, "学工接口被网关拒绝，重建会话后重试一次："
                + routeOf(XG_BASE + path) + " [" + len(text) + "] " + head(text, 150));
        XG_READY.remove(appName);
        ck = ensureXgSession(appName);
        String again = xgPost(appName, path, body, ck);
        Logx.i(Logx.CAT_NET, "重建会话后重试结果：" + routeOf(XG_BASE + path)
                + " [" + len(again) + "] 仍被拒=" + isGatewayReject(again));
        return again;
    }

    private String[] xgPostMany(String appName, String[] paths, String[] bodies, String ck)
            throws CampusException {
        String[] got = null;
        if (USE_XG_BRIDGE) {
            try {
                got = XgBridge.postMany(ctx, appName, paths, bodies, null);
            } catch (Throwable t) {
                Logx.w(Logx.CAT_NET, "学工桥异常（忽略，回退直连）：" + t);
            }
        }
        String[] result = new String[paths.length];
        for (int i = 0; i < paths.length; i++) {
            String text = got == null || i >= got.length ? null : got[i];
            if (text != null && !text.isEmpty() && !isGatewayReject(text)) {
                Logx.i(Logx.CAT_NET, "学工桥命中：" + routeOf(XG_BASE + paths[i])
                        + " [" + text.length() + "]");
                result[i] = text;
                continue;
            }
            // 桥被网关拒绝 → 退回 OkHttp 直连再试一次（USE_XG_BRIDGE=false 时 got 恒为 null，
            // 只有 got 非空才说明桥真的跑过，避免在关桥状态下打无意义的"未拿到响应"日志）
            if (got != null && text != null && !text.isEmpty()) {
                Logx.w(Logx.CAT_NET, "学工桥被网关拒绝，回退直连：" + routeOf(XG_BASE + paths[i])
                        + " [" + text.length() + "] " + head(text, 160));
            } else if (got != null) {
                Logx.w(Logx.CAT_NET, "学工桥未拿到响应，回退直连：" + routeOf(XG_BASE + paths[i]));
            }
            String url = XG_BASE + paths[i];
            // ★ 2026-11-11 第二十一轮：Referer 必须是**页面地址**，不能是接口自己。
            //   真机实测（10:38:24）：Referer 用接口 URL 时网关回 2271 字节的
            //   <title>403</title> 空壳页；浏览器里同一个 XHR 的 Referer 是 SPA 页面
            //   （.../*default/index.do?THEME=purple#/hdll），网关按同源校验放行。
            String referer = XG_BASE + "/xsfw/sys/" + appName + "/*default/index.do?THEME=purple";
            try {
                result[i] = postFollow(url, bodies[i], ck, h("Referer", referer));
            } catch (IOException e) {
                Logx.w(Logx.CAT_NET, "学工直连失败：" + e.getClass().getSimpleName()
                        + " / " + e.getMessage());
                // 直连也挂了：把桥那份网关拒绝原样交回去，让上层能拿到 message 说明原因
                if (text != null && !text.isEmpty()) result[i] = text;
                else throw new CampusException("网络错误：" + e.getClass().getSimpleName()
                        + " " + e.getMessage());
            }
        }
        return result;
    }

    /**
     * 网关级拒绝：请求本身没进业务层（模块会话 / 角色态没坐实）。
     *
     * <p>真机实证形态（158 字节）：
     * {@code {"success":false,"code":"ResourceNotFound","message":"null - null",
     * "requestId":"...","data":{"referer":"null"}}}
     *
     * <p>注意 {@code data.referer:"null"} —— 它是字符串 "null"，说明浏览器侧
     * 根本没把 Referer 带上。所以这里除了识别这两个码，还要**主动补 Referer**，
     * 光识别不补是治不好的。
     */
    private static boolean isGatewayReject(String text) {
        if (text == null || text.isEmpty()) return true;
        // ★ 2026-11-11 第二十二轮（真机 403 真凶）：金智网关拒绝时回的是一张
        //   **HTML 错误页**，不是 JSON：2271 字节、`<title>403</title>`、正文只有版权信息。
        //   旧实现「不是 JSON 就 return false」把它当成有效业务数据收下了 →
        //   xgPostMany 里 `!isGatewayReject(text)` 为真 → 直接采信 403 页，
        //   **OkHttp 直连回退根本没执行过**（真机日志里一条 `学工POST` 都没有）。
        //   现在必须把 HTML 错误页也判成网关拒绝，才能走到直连那条补了 Referer 的路。
        String low = text.length() > 4096 ? text.substring(0, 4096) : text;
        if (!low.startsWith("{") && !low.startsWith("[")) {
            boolean err = low.contains("<title>403") || low.contains("<title>401")
                    || low.contains("403 Forbidden") || low.contains("Access Denied")
                    || low.contains("authserver.sdpt.edu.cn/frontend/login")
                    || low.contains("统一身份认证");
            if (err) return true;
        }
        JSONObject o = parseObj(text);
        if (o == null) return false;      // 不是 JSON 也不是错误页：交给上层按原样处理
        boolean fail = "false".equalsIgnoreCase(o.optString("success", "true"));
        String code = o.optString("code", "");
        return fail || "ResourceNotFound".equals(code);
    }

    /**
     * 网关拒绝时给用户看的那句话。
     *
     * <p>158 字节原文里 {@code message} 是 "null - null"、{@code data.referer} 是 "null"，
     * 这两串对用户毫无意义，所以统一翻成"模块会话没建起来"。只有 message
     * 真的是人话（含中文）时才原样透出 —— 那是学校自己的业务提示。
     */
    private static String gatewayMessage(String text) {
        JSONObject o = parseObj(text);
        String msg = o == null ? "" : o.optString("message", "");
        if (msg.contains("null")) msg = "";
        boolean chinese = false;
        for (int i = 0; i < msg.length(); i++) {
            char c = msg.charAt(i);
            if (c >= 0x4e00 && c <= 0x9fff) { chinese = true; break; }
        }
        if (chinese) return msg;
        return "智慧学工模块会话未建立（网关拒绝，通常需要连校园网并重试）";
    }

    /** 从 403 / 登录 / 无权限页面里抠出可读原因；抠不到返回 null */
    private static String gatewayWhy(String html) {
        if (html == null || html.isEmpty()) return null;
        String t = html.toLowerCase(java.util.Locale.ROOT);
        if (t.contains("authserver") || t.contains("统一身份认证")) {
            return "智慧学工登录态已失效，请重新登录";
        }
        if (html.contains("<title>403")) {
            return "学工网关拒绝了这次请求（403）：通常是学工会话过期或校园网未连，请连校园网后重试";
        }
        return null;
    }

    private static int len(String s) { return s == null ? -1 : s.length(); }

    /**
     * 从 HTML 提示页里抠出那句中文结论。
     *
     * <p>学工有几个接口（签到/签退）回的不是 JSON，而是一个 1.7KB 的提示页，
     * 正文只有一句「签到成功」之类。这里把标签剥掉、压掉空白、截一段够判断的。
     */
    private static String zhHint(String html) {
        if (html == null) return "";
        String t = html.replaceAll("(?is)<script.*?</script>", " ")
                .replaceAll("(?is)<style.*?</style>", " ")
                .replaceAll("<[^>]+>", " ")
                .replace("&nbsp;", " ")
                .replaceAll("\s+", " ")
                .trim();
        // 只留含中文的片段，去掉 DOCTYPE 之类的残渣
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c >= 0x4e00 && c <= 0x9fff) {
                int j = i;
                while (j < t.length() && t.charAt(j) >= 0x4e00 && t.charAt(j) <= 0x9fff) j++;
                sb.append(t, i, j).append(' ');
                i = j;
            }
        }
        String r = sb.toString().trim();
        // 提示页正文形如「您正在进行 签到操作 签到失败 当前不在签到时间范围内 不可签到」，
        // 前面那截是页面自身的标题栏。只留「失败/成功」之后那句，用户才看得懂。
        int k = r.lastIndexOf("签到失败");
        if (k >= 0) r = r.substring(k + 4).trim();
        else if ((k = r.lastIndexOf("签退失败")) >= 0) r = r.substring(k + 4).trim();
        else if ((k = r.lastIndexOf("失败")) >= 0) r = r.substring(k + 2).trim();
        if (r.isEmpty()) return "";
        return r.length() > 40 ? r.substring(0, 40) : r;
    }

    /** 可报名活动列表；page 从 1 开始 */
    public List<Models.Activity> fetchActivities(int page, int pageSize, String keyword)
            throws CampusException {
        return fetchActivities(page, pageSize, keyword, null, null);
    }

    /**
     * 带日期区间的活动列表。
     *
     * @param beginDate 起始日期 yyyy-MM-dd，null 表示不限
     * @param endDate   结束日期 yyyy-MM-dd，null 表示不限
     */
    public List<Models.Activity> fetchActivities(int page, int pageSize, String keyword,
                                                 String beginDate, String endDate)
            throws CampusException {
        String path = "/xsfw/sys/xshdapp/modules/studentActionApply/queryStudentApplyAction.do";
        // ★ 参数名必须是全大写（对齐小顺助手 _buildRequestParams）：
        //   {"PAGESIZE":20,"PAGENUM":1,"HDMC":"关键字"}。写成小写 pageNumber/pageSize
        //   接口不报错，但会当成「没传分页」返回空列表，表现就是活动页一直"暂无活动"。
        JSONObject param = new JSONObject();
        try {
            param.put("PAGESIZE", pageSize);
            param.put("PAGENUM", page);
            if (keyword != null && !keyword.isEmpty()) param.put("HDMC", keyword);
            // 日期区间：用户选了就按用户选的传；只搜索关键字时按官方做法补「今天 ~ 半年后」，
            // 否则学工的模糊搜索会把几年前的活动也翻出来。
            if (beginDate != null && !beginDate.isEmpty()) {
                param.put("BEGINDATE", beginDate);
                param.put("ENDDATE", endDate == null || endDate.isEmpty() ? beginDate : endDate);
            } else if (keyword != null && !keyword.isEmpty()) {
                param.put("BEGINDATE", new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
                        .format(new java.util.Date()));
                param.put("ENDDATE", new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
                        .format(new java.util.Date(System.currentTimeMillis() + 180L * 24 * 3600 * 1000)));
            }
        } catch (Exception ignored) { }
        java.util.LinkedHashMap<String, String> body = new java.util.LinkedHashMap<>();
        body.put("requestParamStr", param.toString());
        // ★ 2026-11-25：走 xgPostRetry（首次被网关拒绝自动重建会话重打一次）
        String text = xgPostRetry("xshdapp", path, formEncode(body));
        Logx.i(Logx.CAT_NET, "活动列表[" + len(text) + "] " + head(text, 700));
        if (text != null && text.contains("<title>403")) dump403(text);
        JSONObject obj = parseObj(text);
        if (obj == null) {
            String why = gatewayWhy(text);
            throw new CampusException(why != null ? why : "活动列表返回非 JSON（校园网或会话异常）");
        }
        if (isGatewayReject(text)) throw new CampusException(gatewayMessage(text));
        // ★ 信封里有错误码/错误信息就老实抛出来，别把"无权限/会话失效"当空列表。
        Object env = unwrap(obj, "活动列表");
        JSONObject data = obj.optJSONObject("data");
        JSONArray arr = data == null ? null : data.optJSONArray("actionData");
        if (arr == null && env instanceof JSONArray) arr = (JSONArray) env;
        if (arr == null && data != null) arr = data.optJSONArray("rows");
        List<Models.Activity> out = new ArrayList<>();
        if (arr == null) {
            // ★ 只有列表真为空才是"暂无活动"。以前 arr==null（字段名没对上）也返空，
            //   界面照样显示"暂无活动"，把接口改版误导成"没活动"。
            Logx.w(Logx.CAT_NET, "活动列表响应缺少 actionData：" + head(text));
            throw new CampusException("活动列表返回结构变化（缺少 actionData）");
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it == null) continue;
            out.add(activityOf(it));
        }
        return out;
    }

    private Models.Activity activityOf(JSONObject it) {
        // ★ 真实字段名（对齐小顺 lib/models/xg_activity.dart 的 fromJson）：
        //   HDDM=活动ID  HDMC=名称  HDDD_DISPLAY=地点  HDKSSJ=时间描述
        //   HDJBDM_DISPLAY=级别  BMRS=已报名  HDRSXZ=人数限制  CANAPPLY=是否可报名
        //   HDBMKSSJ=报名开始  HDBMJSSJ=报名结束  SHZT / SHZT_DISPLAY=审核状态
        //   HDBH=编号 HDFZR=负责人 HDCJSJ=创建时间
        //   以前按 actionId/actionName 取，全是空串 —— 列表于是整片显示「--」。
        Models.Activity a = new Models.Activity();
        a.id = s(it, "HDDM", "actionId", "id");
        a.name = s(it, "HDMC", "actionName", "name");
        a.level = s(it, "HDJBDM_DISPLAY", "actionLevel", "level");
        a.type = s(it, "HDLXDM_DISPLAY", "actionType", "type");
        a.org = s(it, "HDFZR", "organizer", "orgName");
        a.location = s(it, "HDDD_DISPLAY", "actionPlace", "place");
        a.startTime = s(it, "HDBMKSSJ", "startTime");
        a.endTime = s(it, "HDBMJSSJ", "endTime");
        a.deadline = s(it, "HDBMJSSJ", "applyEndTime", "deadline");
        a.timeText = s(it, "HDKSSJ");
        a.capacity = s(it, "HDRSXZ", "capacity", "limit");
        a.joined = s(it, "BMRS", "joinedCount", "applyCount");
        a.description = s(it, "HDJS", "HDNR", "actionContent", "description");
        a.applyStatus = s(it, "SHZT_DISPLAY", "applyStatus", "status");
        a.roleId = s(it, "CYCDID", "roleId");
        String open = s(it, "CANAPPLY", "canApply", "open");
        a.open = open.isEmpty() || "1".equals(open) || "true".equalsIgnoreCase(open);
        return a;
    }

    /** 活动详情 */
    public Models.Activity fetchActivityDetail(String id) throws CampusException {
        String ck = ensureXgSession();
        String path = "/xsfw/sys/xshdapp/modules/studentActionApply/queryStudentActionInfo.do";
        // ★ 对齐小顺：requestParamStr={"HDDM":"活动ID"}，不是 actionId=xxx
        JSONObject param = new JSONObject();
        try {
            param.put("HDDM", id);
        } catch (Exception ignored) { }
        java.util.LinkedHashMap<String, String> body = new java.util.LinkedHashMap<>();
        body.put("requestParamStr", param.toString());
        String text = xgPost("xshdapp", path, formEncode(body), ck);
        Logx.i(Logx.CAT_NET, "活动详情[" + len(text) + "] " + head(text, 2000));
        JSONObject obj = parseObj(text);
        JSONObject data = obj == null ? null : obj.optJSONObject("data");
        Models.Activity a = activityOf(data != null ? data : new JSONObject());
        if (a.id.isEmpty()) a.id = id;
        if (data != null) {
            // ★ 详情页的时间和人数与列表不是同一套键（对齐小顺 xg_activity_detail_cards.dart）：
            //   HDKSSJ=开始时间描述（「本周四 15:50」） HDJSSJ=结束时间
            //   CJRS=已报名人数  HDJS=活动介绍正文
            String ks = s(data, "HDKSSJ");
            String js = s(data, "HDJSSJ");
            String cj = s(data, "CJRS");
            if (!ks.isEmpty()) a.startTime = ks;
            if (!js.isEmpty()) a.endTime = js;
            if (!cj.isEmpty()) a.joined = cj;
        }
        return a;
    }

    /** 报名 */
    public String applyActivity(String actionId, String roleId) throws CampusException {
        String ck = ensureXgSession();
        String path = "/xsfw/sys/xshdapp/modules/studentActionApply/studentApplyJoinAction.do";
        // ★ 对齐小顺：requestParamStr={"CYCD":参与程度,"HDDM":活动ID}；成功判据是
        //   returnCode == "#E000000000000"（不是 code=0），失败时 description 是原因。
        JSONObject param = new JSONObject();
        try {
            param.put("CYCD", roleId == null || roleId.isEmpty() ? "1" : roleId);
            param.put("HDDM", actionId);
        } catch (Exception ignored) { }
        java.util.LinkedHashMap<String, String> body = new java.util.LinkedHashMap<>();
        body.put("requestParamStr", param.toString());
        String text = xgPost("xshdapp", path, formEncode(body), ck);
        Logx.i(Logx.CAT_NET, "报名结果[" + len(text) + "] " + head(text, 240));
        JSONObject obj = parseObj(text);
        if (obj == null) throw new CampusException("报名结果无法解析");
        String rc = s(obj, "returnCode", "code");
        String msg = s(obj, "description", "msg", "message", "Msg");
        boolean ok = "#E000000000000".equals(rc) || "0".equals(rc) || "200".equals(rc);
        if (!ok) throw new CampusException(msg.isEmpty() ? "报名失败" : msg);
        return msg.isEmpty() ? "报名成功" : msg;
    }

    /** 我的报名记录 */
    public List<Models.ApplyRecord> fetchMyActivities(int page, int pageSize)
            throws CampusException {
        String path = "/xsfw/sys/xshdapp/modules/hdll/hdsqjlbg.do";
        // ★ 我的活动是小写 pageSize/pageNumber，且是**平铺表单**（不套 requestParamStr），
        //   这一点和活动列表正好相反，写错就一直是"暂无报名记录"。
        java.util.LinkedHashMap<String, String> body = new java.util.LinkedHashMap<>();
        body.put("pageSize", String.valueOf(pageSize));
        body.put("pageNumber", String.valueOf(page));
        // ★ 2026-11-25：走 xgPostRetry —— 首次被网关拒绝就重建会话再打一次，
        //   不再把"第一次进去打不开"甩给用户手动重进。
        String text = xgPostRetry("xshdapp", path, formEncode(body));
        Logx.i(Logx.CAT_NET, "我的活动[" + len(text) + "] " + head(text, 200));
        if (text != null && text.contains("<title>403")) dump403(text);
        JSONObject obj = parseObj(text);
        // ★ 返回不是 JSON（多半是 SSO 登录页 HTML、网关错误页，或校园网没通），
        //   这里必须抛出去。原来直接 `if (arr == null) return out;` 把这种情况
        //   当成"空列表"，页面就显示"暂无报名记录"—— 真机上网络不通时，
        //   用户看到的是"我没有报名记录"，而不是"连不上校园网"，完全误导。
        if (obj == null) {
            Logx.w(Logx.CAT_NET, "我的活动返回非 JSON：" + head(text));
            String why = gatewayWhy(text);
            throw new CampusException(why != null ? why : "我的活动返回非 JSON（校园网或会话异常）");
        }
        // 网关级拒绝（158 字节 ResourceNotFound）同样是失败，必须抛，不能当空列表
        if (isGatewayReject(text)) {
            throw new CampusException(gatewayMessage(text));
        }
        // 真实结构：{"code":"0","datas":{"hdsqjlbg":{"rows":[...],"totalSize":N}}}
        JSONArray arr = null;
        JSONObject datas = obj.optJSONObject("datas");
        if (datas != null) {
            JSONObject box = datas.optJSONObject("hdsqjlbg");
            if (box != null) arr = box.optJSONArray("rows");
            if (arr == null) arr = datas.optJSONArray("hdsqjlbg");
        }
        if (arr == null) {
            JSONObject data = obj.optJSONObject("data");
            if (data != null) {
                arr = data.optJSONArray("actionData");
                if (arr == null) arr = data.optJSONArray("rows");
            }
        }
        List<Models.ApplyRecord> out = new ArrayList<>();
        if (arr == null) {
            Logx.w(Logx.CAT_NET, "我的活动响应缺少 datas.hdsqjlbg.rows：" + head(text));
            throw new CampusException("我的活动返回结构变化（缺少 datas.hdsqjlbg.rows）");
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it == null) continue;
            Models.ApplyRecord r = new Models.ApplyRecord();
            r.id = s(it, "ID", "id", "SQID", "applyId");
            r.activityId = s(it, "HDDM", "actionId", "hdid");
            r.name = s(it, "HDMC", "actionName", "hdmc", "name");
            r.status = s(it, "SQZT", "shzt", "status", "applyStatus");
            r.applyTime = s(it, "SQSJ", "applyTime", "sqsj");
            r.type = s(it, "HDLX", "actionType", "hdlx");
            // ★ QDZT 是「签到状态」：1=已签到，空/0=未签到。以前没接这个字段，
            //   已签到的记录照样画「签到」按钮，点下去必被服务端回「您已签到」。
            //   另外 hdsqjlbg.do 本身不返回签到时间，这里只取状态，时间由本地存。
            String qdzt = s(it, "QDZT", "qdzt");
            r.signed = "1".equals(qdzt) || "true".equalsIgnoreCase(qdzt);
            if (!r.signed) r.signTime = "";
            if (!r.name.isEmpty()) out.add(r);
        }
        return out;
    }

    /**
     * 活动签到 / 签退。
     *
     * <p>真实接口：{@code /xsfw/sys/xshdapp/modules/mobileAction/studentSignIn.do
     * ?SIGNTIME=<毫秒>&HDDM=<活动ID>}，签退是 {@code studentSignOut.do}。
     * <b>参数必须走 query</b> —— 用 requestParamStr 包成 body 会回「签到失败 / 参数异常」，
     * 这一点 2026-11-11 用真机会话 curl 逐格式试过（毫秒/秒/空/ISO 全试，只有 query 带
     * SIGNTIME 才回「签到成功」）。
     *
     * <p>★ 返回值不是 JSON 而是一张结果页（1745 字节 HTML），正文形如：
     * <pre>
     *   您正在进行 签到操作！
     *   签到成功
     *   签到时间: 12:53
     * </pre>
     * 服务端**只在这一页给出签到时间**（hdsqjlbg.do / queryStudentActionInfo.do 都只有
     * QDZT 状态位没有时间），所以这个时间是全 App 唯一的时间来源，必须解析出来。
     *
     * @param signIn true=签到 false=签退
     * @return 签到/签退时间（"12:53" 或 "07:56"），拿不到时返回空串
     */
    public String signActivity(String actionId, boolean signIn) throws CampusException {
        String ck = ensureXgSession();
        String path = "/xsfw/sys/xshdapp/modules/mobileAction/"
                + (signIn ? "studentSignIn.do" : "studentSignOut.do")
                + "?SIGNTIME=" + System.currentTimeMillis()
                + "&HDDM=" + actionId;
        String text = xgPost("xshdapp", path, "", ck);
        Logx.i(Logx.CAT_NET, (signIn ? "签到" : "签退") + "[" + len(text) + "] " + head(text, 2000));
        JSONObject obj = parseObj(text);
        if (obj == null) {
            // 结果页是 HTML。先抠时间，再用中文提示判成败。
            String when = signTime(text);
            String hint = zhHint(text);
            Logx.i(Logx.CAT_NET, (signIn ? "签到" : "签退") + "页面提示：" + hint
                    + " 时间=" + (when.isEmpty() ? "无" : when));
            if (hint.contains("成功")) return when;
            if (!hint.isEmpty()) throw new CampusException(hint);
            throw new CampusException((signIn ? "签到" : "签退")
                    + "结果无法解析（校园网或会话异常）");
        }
        String rc = s(obj, "returnCode", "code");
        String msg = s(obj, "description", "msg", "message", "Msg");
        boolean ok = "#E000000000000".equals(rc) || "0".equals(rc) || "200".equals(rc);
        if (!ok) throw new CampusException(msg.isEmpty() ? "操作失败" : msg);
        return signTime(text);
    }

    /**
     * 从签到结果页里抠「签到时间: 12:53」的 12:53。
     *
     * <p>★ 不能复用 {@link #zhHint}：那个方法只保留连续中文，数字和冒号会被整段丢掉，
     * 结果只剩「签到时间」四个字 —— 这正是「时间不显示」的根因。
     */
    private static String signTime(String html) {
        if (html == null || html.isEmpty()) return "";
        // 先把标签换成空格，让「签到时间:</div><div>12:53」这种跨标签写法也能连起来
        String t = html.replaceAll("(?is)<script.*?</script>", " ")
                .replaceAll("(?is)<style.*?</style>", " ")
                .replaceAll("<[^>]+>", " ")
                .replace("&nbsp;", " ")
                .replaceAll("\\s+", " ");
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("签[到退]时间\\s*[:：]\\s*([0-9]{1,4}[-/年]?[0-9]{0,2}[-/月]?[0-9]{0,2}\\s*[0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?)")
                .matcher(t);
        if (m.find()) return m.group(1).trim();
        // 退一步：只抓 HH:mm
        m = java.util.regex.Pattern.compile("签[到退]时间\\s*[:：]\\s*([0-9]{1,2}:[0-9]{2})").matcher(t);
        if (m.find()) return m.group(1).trim();
        return "";
    }

    /**
     * 取消报名。
     *
     * <p>⚠ 官方 App（v1.9.8）**没有暴露退选接口** —— 反编译产物里 xshdapp 只有
     * queryStudentActionInfo / queryStudentApplyAction / studentApplyJoinAction 三个，
     * 界面上那个「取消报名」只是按钮态，点了弹 toast「暂时关闭该功能」。
     *
     * <p>所以这里按「已知命名规律」逐个试探候选端点，命中的那个才算成功；
     * 全失败就抛提示，让用户去学工网站操作。不猜参数、只认 {@code #E000000000000}。
     */
    public String cancelActivity(String actionId) throws CampusException {
        String ck = ensureXgSession();
        // 实测（2026-11-10 真机）：三个候选端点全部返回 {"code":"404"}，
        // 说明学工对未知模块路径回 JSON 404 而不是 HTML —— 这就是「接口不存在」的确定信号。
        // 不要把 studentApplyJoinAction.do（报名接口）当退选候选：它对已结束活动会回
        // 「学生活动已经结束，不能参加!」，把这条文案甩给点"取消报名"的用户完全是误导。
        String[] paths = {
                "/xsfw/sys/xshdapp/modules/studentActionApply/studentApplyCancelAction.do",
                "/xsfw/sys/xshdapp/modules/studentActionApply/cancelStudentApplyAction.do",
                "/xsfw/sys/xshdapp/modules/studentActionApply/studentCancelApplyAction.do",
                "/xsfw/sys/xshdapp/modules/hdll/hdcancelApply.do",
        };
        for (String path : paths) {
            JSONObject param = new JSONObject();
            try {
                param.put("HDDM", actionId);
            } catch (Exception ignored) { }
            java.util.LinkedHashMap<String, String> body = new java.util.LinkedHashMap<>();
            body.put("requestParamStr", param.toString());
            String text;
            try {
                text = xgPost("xshdapp", path, formEncode(body), ck);
            } catch (CampusException e) {
                Logx.w(Logx.CAT_NET, "退选候选失败 " + path + "：" + e.getMessage());
                continue;
            }
            Logx.i(Logx.CAT_NET, "退选候选[" + len(text) + "] " + path + " → " + head(text, 160));
            JSONObject obj = parseObj(text);
            if (obj == null) continue;
            String rc = s(obj, "returnCode", "code");
            if ("404".equals(rc)) continue;          // 接口不存在，换下一个
            String msg = s(obj, "description", "msg", "message", "Msg");
            if ("#E000000000000".equals(rc) || "0".equals(rc) || "200".equals(rc)) {
                return msg.isEmpty() ? "已取消报名" : msg;
            }
            if (!msg.isEmpty()) throw new CampusException(msg);   // 接口在，但业务不允许
        }
        throw new CampusException("学校没有开放取消报名接口，请到学工网站操作");
    }

    /** 综测可查学期：返回 [CPXN, CPXQ, 显示名] */
    public List<String[]> fetchEvaluationTerms() throws CampusException {
        String path = "/xsfw/sys/zhcptybbapp/modules/evaluationResultController/getAvailableXnXq.do";
        // ★ 2026-11-25：走 xgPostRetry（首次被网关拒绝自动重建会话重打一次）
        String text = xgPostRetry("zhcptybbapp", path, "");
        JSONObject obj = parseObj(text);
        if (obj == null) {
            if (text != null && text.contains("<title>403")) dump403(text);
            String why = gatewayWhy(text);
            throw new CampusException(why != null ? why : "综测学期列表返回非 JSON（校园网或会话异常）");
        }
        if (isGatewayReject(text)) throw new CampusException(gatewayMessage(text));
        JSONArray arr = obj.optJSONArray("data");
        List<String[]> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it == null) continue;
            // ★ 真实字段（对齐小顺 xg_evaluation_semester.dart）：CPXN / CPXQ 是代码，
            //   CPXN_DISPLAY / CPXQ_DISPLAY 才是「2026-2027学年」「第1学期」这种给人看的。
            //   以前拿 XNXQMC 拼，取不到就退化成「2026-3」。
            String xn = s(it, "CPXN", "xn", "year");
            String xq = s(it, "CPXQ", "xq", "term");
            String xnName = s(it, "CPXN_DISPLAY");
            String xqName = s(it, "CPXQ_DISPLAY");
            String name = s(it, "XNXQMC", "displayName", "name");
            if (name.isEmpty()) {
                name = xnName.isEmpty() ? xn : xnName;
                if (!xqName.isEmpty()) name = name + " " + xqName;
                else if (!xnName.isEmpty()) name = name + "-" + xq;
            }
            if (xn.isEmpty()) continue;
            out.add(new String[]{xn, xq, name});
        }
        return out;
    }

    /** 综测结果 */
    public Models.Evaluation fetchEvaluation(String xn, String xq) throws CampusException {
        Models.Evaluation ev = new Models.Evaluation();
        ev.xnXq = xn + "-" + xq;

        // 1. 取批次代码 PCDM
        String pcPath = "/xsfw/sys/zhcptybbapp/zhcpstatistics/getPcInfoByXnXq.do";
        JSONObject dataMap = new JSONObject();
        try {
            dataMap.put("CPXN", intOf(xn));
            dataMap.put("CPXQ", intOf(xq));
        } catch (Exception ignored) { }
        java.util.LinkedHashMap<String, String> body = new java.util.LinkedHashMap<>();
        body.put("data", dataMap.toString());
        String text = xgPostRetry("zhcptybbapp", pcPath, formEncode(body));
        JSONObject obj = parseObj(text);
        JSONArray pcArr = null;
        if (obj != null && obj.optJSONObject("data") != null) {
            pcArr = obj.optJSONObject("data").optJSONArray("PC_ARRAY");
        }
        if (pcArr == null || pcArr.length() == 0) throw new CampusException("未查询到该学期综测成绩");
        String pcdm = pcArr.optJSONObject(0) == null ? "" : pcArr.optJSONObject(0).optString("PCDM", "");

        // 2. 取报告单
        String rpPath = "/xsfw/sys/zhcptybbapp/modules/cpjgcx/cpjgcxbgdz.do";
        // ★ 对齐小顺：除了 CPXN/CPXQ/PCDM，还必须带 querySetting（三个 equal 条件）
        //   和 pageSize/pageNumber，否则接口返回空 rows。
        String querySetting = "[{\"name\":\"CPXN\",\"value\":" + intOf(xn)
                + ",\"linkOpt\":\"AND\",\"builder\":\"equal\"},"
                + "{\"name\":\"CPXQ\",\"value\":" + intOf(xq)
                + ",\"linkOpt\":\"AND\",\"builder\":\"equal\"},"
                + "{\"name\":\"PCDM\",\"value\":\"" + pcdm
                + "\",\"linkOpt\":\"AND\",\"builder\":\"equal\"}]";
        java.util.LinkedHashMap<String, String> b2 = new java.util.LinkedHashMap<>();
        b2.put("CPXN", xn);
        b2.put("CPXQ", xq);
        b2.put("PCDM", pcdm);
        b2.put("querySetting", querySetting);
        b2.put("pageSize", "10");
        b2.put("pageNumber", "1");
        String text2 = xgPostRetry("zhcptybbapp", rpPath, formEncode(b2));
        Logx.i(Logx.CAT_NET, "综测报告单[" + len(text2) + "] " + head(text2, 240));
        JSONObject o2 = parseObj(text2);
        // 真实结构：{"code":"0","datas":{"cpjgcxbgdz":{"rows":[{...}]}}}
        JSONObject d2 = null;
        if (o2 != null) {
            JSONObject datas = o2.optJSONObject("datas");
            if (datas != null) {
                Object box = datas.opt("cpjgcxbgdz");
                if (box instanceof JSONObject) {
                    JSONArray rows = ((JSONObject) box).optJSONArray("rows");
                    if (rows != null && rows.length() > 0) d2 = rows.optJSONObject(0);
                } else if (box instanceof JSONArray) {
                    JSONArray rows = (JSONArray) box;
                    if (rows.length() > 0) d2 = rows.optJSONObject(0);
                }
            }
            if (d2 == null) d2 = o2.optJSONObject("data");
        }
        if (d2 == null) throw new CampusException("未查询到该学期综测成绩");
        // ★ 真实字段名（对齐小顺 lib/models/xg_evaluation_score.dart）：
        //   ZCJ=总分 BJPM=班级排名 ZYNJPM=专业年级排名 BJDM_DISPLAY=班级
        //   ZYDM_DISPLAY=专业 CPXN_DISPLAY / CPXQ_DISPLAY=学年/学期
        //   以前按 ZCF/BJMC/ZYPM 取，只有 BJPM 恰好命中，其余全是「--」。
        ev.total = s(d2, "ZCJ", "ZCF", "zcj", "total");
        ev.className = s(d2, "BJDM_DISPLAY", "BJMC", "className");
        ev.classRank = s(d2, "BJPM", "classRank");
        ev.majorName = s(d2, "ZYDM_DISPLAY", "ZYMC", "majorName");
        ev.majorRank = s(d2, "ZYNJPM", "ZYPM", "majorRank");
        String xnName = s(d2, "CPXN_DISPLAY");
        String xqName = s(d2, "CPXQ_DISPLAY");
        if (!xnName.isEmpty()) {
            ev.xnXq = xnName + (xqName.isEmpty() ? "" : " " + xqName);
        }
        return ev;
    }

    // ============================================================ 门户公告

    private String ensureEipSession() throws CampusException {
        followSso(GO_EIP, store.username());
        String ck = cookieFor(EIP_BASE + "/EIP/");
        if (ck.isEmpty()) throw new CampusException("融合门户会话建立失败");
        return ck;
    }

    public List<Models.Notice> fetchNotices(int page, int pageSize) throws CampusException {
        String ck = ensureEipSession();
        String path = "/EIP/affiche/queryAfficheListForUser.htm";
        String body = "pageIndex=" + (page - 1) + "&pageSize=" + pageSize;
        String text;
        try {
            text = postForm(EIP_BASE + path, body, ck,
                    h("Referer", EIP_BASE + "/EIP/", "Accept", "*/*"));
        } catch (IOException e) {
            throw new CampusException("网络错误：" + e.getMessage());
        }
        JSONObject obj = parseObj(text);
        if (obj == null) throw new CampusException("公告列表返回非 JSON（会话可能已失效）");
        JSONArray arr = obj.optJSONArray("data");
        List<Models.Notice> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it == null) continue;
            Models.Notice n = new Models.Notice();
            // 门户 /EIP/affiche/queryAfficheListForUser.htm 的真实字段（21-11-10 真机抓包确认）：
            //   tag=学生公告  orgname=学生工作部（武装部、就业指导中心）
            //   publishdate=2026-11-09 ...  browsecount=1234
            n.id = s(it, "_id", "id", "afficheId", "guid");
            n.title = s(it, "title", "afficheTitle", "bt");
            n.category = s(it, "tag", "typeName", "category", "lxmc");
            n.department = s(it, "orgname", "publishDept", "department", "fbdw");
            n.date = fmtDate(s(it, "publishdate", "publishTime", "date", "fbsj"));
            n.views = s(it, "browsecount", "viewCount", "views", "llcs");
            n.content = s(it, "content", "afficheContent", "nr");
            n.url = s(it, "url", "link");
            if (!n.title.isEmpty()) out.add(n);
        }
        return out;
    }

    /**
     * 公告详情。
     *
     * ⚠ 不要用 /EIP/affiche/queryAfficheInfo.htm —— 实测它返回的是一整页 HTML
     * （门户自己的详情页），不是 JSON，解析必然失败，页面就只剩「公告详情为空」。
     * 正确做法（对齐小顺助手的实现）：分页拉 queryAfficheListForUser.htm，
     * 在返回的 data 里按 id 找到那一条，直接取它的 content / orgname / publishdate。
     * 每页 100 条，最多翻 10 页 —— 公告再多也够定位到。
     */
    public Models.Notice fetchNoticeDetail(String id) throws CampusException {
        if (id == null || id.isEmpty()) throw new CampusException("公告 id 为空");
        String ck = ensureEipSession();
        String path = "/EIP/affiche/queryAfficheListForUser.htm";
        final int pageSize = 100;
        for (int page = 0; page < 10; page++) {
            String body = "pageIndex=" + page + "&pageSize=" + pageSize;
            String text;
            try {
                text = postForm(EIP_BASE + path, body, ck,
                        h("Referer", EIP_BASE + "/EIP/", "Accept", "*/*"));
            } catch (IOException e) {
                throw new CampusException("网络错误：" + e.getMessage());
            }
            JSONObject obj = parseObj(text);
            if (obj == null) throw new CampusException("公告详情返回非 JSON（会话可能已失效）");
            JSONArray arr = obj.optJSONArray("data");
            if (arr == null || arr.length() == 0) break;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) continue;
                String hit = s(it, "_id", "id");
                if (!id.equals(hit)) continue;
                Models.Notice n = new Models.Notice();
                n.id = id;
                n.title = s(it, "title", "afficheTitle", "bt");
                n.category = s(it, "tag", "typeName", "category", "lxmc");
                n.department = s(it, "orgname", "publishDept", "department", "fbdw");
                n.date = fmtDate(s(it, "publishdate", "publishTime", "date", "fbsj"));
                n.views = s(it, "browsecount", "viewCount", "views", "llcs");
                n.content = stripHtml(s(it, "content", "afficheContent", "nr"));
                JSONArray atts = it.optJSONArray("attachments");
                if (atts != null) {
                    for (int a = 0; a < atts.length(); a++) {
                        JSONObject ao = atts.optJSONObject(a);
                        if (ao == null) continue;
                        Models.Attachment at = new Models.Attachment();
                        at.name = s(ao, "attname", "name");
                        at.type = s(ao, "atttype", "type");
                        at.url = s(ao, "atturl", "url");
                        at.size = parseLong(s(ao, "attsize", "size"));
                        if (!at.url.isEmpty()) n.attachments.add(at);
                    }
                }
                return n;
            }
            if (arr.length() < pageSize) break;
        }
        throw new CampusException("没有找到这条公告（可能已被撤回）");
    }

    // ============================================================ 工具

    /** 移动教务 JWT：没有就现场做一次 SSO */
    private String ensureYdjwToken() throws CampusException {
        String t = store.ydjwToken();
        if (t != null && cn.edu.sdpt.kebiao.core.Jwt.expirySeconds(t)
                > System.currentTimeMillis() / 1000 + 60) {
            return t;
        }
        return new cn.edu.sdpt.kebiao.net.ApiClient(ctx).fetchMobileToken(null);
    }

    private static Map<String, String> h(String... kv) {
        Map<String, String> m = new java.util.HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    private static String formEncode(java.util.LinkedHashMap<String, String> kv) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : kv.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            try {
                sb.append(java.net.URLEncoder.encode(e.getKey(), "UTF-8")).append('=')
                        .append(java.net.URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), "UTF-8"));
            } catch (java.io.UnsupportedEncodingException ignored) { }
        }
        return sb.toString();
    }

    private static JSONObject parseObj(String text) {
        if (text == null) return null;
        String t = text.trim();
        if (!t.startsWith("{") && !t.startsWith("[")) {
            int i = t.indexOf('{');
            if (i < 0) return null;
            t = t.substring(i);
        }
        try {
            return new JSONObject(t);
        } catch (Exception e) {
            return null;
        }
    }

    /** 移动教务信封 {code,Msg,data} → 取 data；401 抛异常 */
    private static Object unwrap(JSONObject obj, String what) throws CampusException {
        if (obj == null) throw new CampusException("获取" + what + "失败：返回不是 JSON");
        String code = obj.optString("code", "");
        String msg = obj.optString("Msg", obj.optString("msg", ""));
        if ("401".equals(code) || "403".equals(code)
                || msg.contains("未授权") || msg.contains("无权限")) {
            throw new CampusException("登录凭证已失效，请重新登录");
        }
        if (!obj.has("data")) {
            if (!msg.isEmpty()) throw new CampusException(msg);
            return obj;
        }
        Object data = obj.opt("data");
        if (data instanceof JSONObject) {
            JSONObject d = (JSONObject) data;
            for (String k : new String[]{"item", "list", "items", "rows", "records"}) {
                if (d.opt(k) instanceof JSONArray) return d.opt(k);
            }
        }
        return data;
    }


    /** 日志里只留响应开头一小段，够判断是 JSON 还是 HTML 就行 */
    /**
     * 门户公告的 publishdate 是毫秒时间戳（形如 1762628410000），
     * 直接显示会变成一串数字。这里统一成 "yyyy-MM-dd HH:mm"，
     * 首页再用 shortDate() 截成 "MM-dd"。传进来的若已经是可读日期，原样返回。
     */
    private static String fmtDate(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String t = raw.trim();
        boolean digits = true;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c < '0' || c > '9') { digits = false; break; }
        }
        if (digits && (t.length() == 13 || t.length() == 10)) {
            long v = 0L;
            try {
                v = Long.parseLong(t);
            } catch (NumberFormatException e) {
                return t;
            }
            if (t.length() == 10) v *= 1000L;
            return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA)
                    .format(new java.util.Date(v));
        }
        return t.replace('T', ' ');
    }

    private static String head(String text) {
        return head(text, 160);
    }

    private static String head(String text, int max) {
        if (text == null) return "null";
        String t = text.trim().replace('\n', ' ');
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    /** 多候选键取第一个非空串；同时把 JSON 的 null 归一成空串 */
    static String s(JSONObject o, String... keys) {
        if (o == null) return "";
        for (String k : keys) {
            if (!o.has(k) || o.isNull(k)) continue;
            String v = String.valueOf(o.opt(k)).trim();
            if (!v.isEmpty() && !"null".equals(v)) return v;
        }
        return "";
    }

    private static long parseLong(String v) {
        if (v == null || v.isEmpty()) return 0L;
        String t = v.trim();
        long mul = 1L;
        if (t.endsWith("KB") || t.endsWith("kb")) { mul = 1024L; t = t.substring(0, t.length() - 2).trim(); }
        else if (t.endsWith("MB") || t.endsWith("mb")) { mul = 1024L * 1024L; t = t.substring(0, t.length() - 2).trim(); }
        try {
            if (t.indexOf('.') >= 0) return (long) (Double.parseDouble(t) * mul);
            return Long.parseLong(t) * mul;
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** 附件直链：atturl 是相对路径，前面要补 /EIP/ */
    public static String attachmentUrl(String attUrl) {
        if (attUrl == null || attUrl.isEmpty()) return "";
        if (attUrl.startsWith("http")) return attUrl;
        String u = attUrl.startsWith("/") ? attUrl.substring(1) : attUrl;
        return EIP_BASE + "/EIP/" + u;
    }

    /**
     * 把附件下载到 cache/notice/ 下，返回本地 File。
     *
     * <p>学校门户的附件（公示类公告基本都是 PDF）没有 Cookie 也能下，但带上更稳；
     * 下载后由调用方交给系统 ViewIntent 打开 —— 不内置 PDF 阅读器，
     * 手机上 WPS / 系统文件预览都能直接看。
     */
    public java.io.File downloadAttachment(Models.Attachment at) throws CampusException {
        if (at == null || at.url.isEmpty()) throw new CampusException("附件地址为空");
        String url = attachmentUrl(at.url);
        String name = at.name == null || at.name.isEmpty() ? "attachment" : at.name;
        if (!name.contains(".") && !at.type.isEmpty()) name = name + "." + at.type;
        // 文件名里的路径分隔与非法字符全部换掉，避免写到 cache 之外
        name = name.replaceAll("[\\/:*?\"<>|]", "_");
        java.io.File dir = new java.io.File(ctx.getCacheDir(), "notice");
        if (!dir.exists() && !dir.mkdirs()) throw new CampusException("无法创建缓存目录");
        java.io.File out = new java.io.File(dir, name);
        String ck = ensureEipSession();
        okhttp3.Request req;
        try {
            req = new okhttp3.Request.Builder().url(url).get()
                    .header("Referer", EIP_BASE + "/EIP/")
                    .header("Accept", "*/*")
                    .header("Cookie", ck == null ? "" : ck)
                    .build();
        } catch (Exception e) {
            throw new CampusException("附件地址非法：" + e.getMessage());
        }
        try (okhttp3.Response resp = Net.client(ctx).newCall(req).execute()) {
            if (!resp.isSuccessful() || resp.body() == null) {
                throw new CampusException("附件下载失败：HTTP " + resp.code());
            }
            try (java.io.InputStream in = resp.body().byteStream();
                 java.io.FileOutputStream fos = new java.io.FileOutputStream(out)) {
                byte[] buf = new byte[8192];
                int len;
                while ((len = in.read(buf)) > 0) fos.write(buf, 0, len);
            }
        } catch (java.io.IOException e) {
            throw new CampusException("附件下载失败：" + e.getMessage());
        }
        return out;
    }

    private static int intOf(String v) {
        try {
            return Integer.parseInt(v.replaceAll("[^0-9]", ""));
        } catch (Exception e) {
            return 0;
        }
    }

    /** 公告正文是 HTML：去标签、解实体、压空行 */
    static String stripHtml(String html) {
        if (html == null || html.isEmpty()) return "";
        String s = html.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", "");
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)</p>", "\n");
        s = s.replaceAll("<[^>]+>", "");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'");
        s = s.replaceAll("[ \\t\\u00a0]+", " ");
        s = s.replaceAll("\\n{3,}", "\n\n");
        return s.trim();
    }
}
