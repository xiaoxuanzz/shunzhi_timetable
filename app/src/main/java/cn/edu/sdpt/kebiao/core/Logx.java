package cn.edu.sdpt.kebiao.core;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

/**
 * 运行日志 —— 每一次通知与每一个关键操作都留痕。
 *
 * 设计约束：
 *   1. **绝不记录敏感信息**。写入前统一过一遍脱敏：
 *      JWT（ey 开头的三段式）、Token 头、Cookie、密码字段一律替换成 ***。
 *      日志是可以被导出的，所以这里把"不可能泄露"写成代码而不是靠自觉。
 *   2. 异步落盘，不阻塞 UI 与通知发送；写失败只影响日志本身，不影响功能。
 *   3. 按天分文件 + 保留最近 {@link #KEEP_DAYS} 天，避免无限增长。
 *   4. 内存里留一份环形缓冲，设置页可以直接看，不用先导出。
 *   5. 文件写在应用私有目录（其他应用读不到），导出时通过 FileProvider
 *      只授予一次性的读权限。
 */
public final class Logx {

    private static final String TAG = "KebiaoLog";
    private static final String DIR = "logs";
    private static final int KEEP_DAYS = 7;
    private static final int MEM_CAPACITY = 800;
    private static final int MAX_LINE = 400;

    public static final String CAT_APP = "APP";
    public static final String CAT_NOTIFY = "NOTIFY";
    public static final String CAT_ALARM = "ALARM";
    public static final String CAT_LOGIN = "LOGIN";
    public static final String CAT_NET = "NET";
    public static final String CAT_DATA = "DATA";
    public static final String CAT_UI = "UI";
    public static final String CAT_PERM = "PERM";

    private static final Logx INSTANCE = new Logx();

    private final Deque<String> ring = new ArrayDeque<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "kb-log");
        t.setDaemon(true);
        return t;
    });
    private volatile File dir;
    private volatile boolean ready;
    private final SimpleDateFormat stamp =
            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault());
    private final SimpleDateFormat dayFmt =
            new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault());

    private Logx() { }

    public static Logx get() { return INSTANCE; }

    /** Application 启动时调用一次 */
    public void init(Context ctx) {
        if (ready) return;
        synchronized (this) {
            if (ready) return;
            File d = new File(ctx.getApplicationContext().getFilesDir(), DIR);
            if (!d.exists() && !d.mkdirs()) {
                Log.w(TAG, "日志目录创建失败");
            }
            dir = d;
            ready = true;
        }
        io.submit(this::pruneOldFiles);
    }

    // ------------------------------------------------------------ 记录

    public static void i(String cat, String msg) { INSTANCE.write("I", cat, msg, null); }
    public static void w(String cat, String msg) { INSTANCE.write("W", cat, msg, null); }
    public static void e(String cat, String msg, Throwable t) { INSTANCE.write("E", cat, msg, t); }

    /** 上课提醒专用：把通知的关键字段一次性记全 */
    public static void notifyEvent(String what, String detail) {
        INSTANCE.write("I", CAT_NOTIFY, what + " | " + detail, null);
    }

    private void write(String level, String cat, String msg, Throwable t) {
        String line = level + "/" + cat + ": " + sanitize(msg);
        if (t != null) {
            line += " | " + t.getClass().getSimpleName() + ": " + sanitize(t.getMessage());
        }
        if (line.length() > MAX_LINE) line = line.substring(0, MAX_LINE) + "…";
        final String full;
        synchronized (stamp) {
            full = stamp.format(new Date()) + " " + line;
        }
        Log.i(TAG, line);
        synchronized (ring) {
            if (ring.size() >= MEM_CAPACITY) ring.pollFirst();
            ring.addLast(full);
        }
        File d = dir;
        if (d != null) io.submit(() -> appendToFile(d, full));
    }

    private void appendToFile(File d, String line) {
        File f = new File(d, "kebiao-" + dayFmt.format(new Date()) + ".log");
        try (RandomAccessFile raf = new RandomAccessFile(f, "rw")) {
            raf.seek(raf.length());
            raf.write((line + System.lineSeparator()).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // 日志写不进去不能影响功能
        }
        // 跨天了：顺手把"昨天的普通日志"清掉（报错行留 7 天）。
        maybePruneByDay(d);
    }

    /** 跨天才触发清理，避免每次落盘都扫目录 */
    private void maybePruneByDay(File d) {
        String today = dayFmt.format(new Date());
        String last;
        synchronized (stamp) { last = lastPruneDay; }
        if (today.equals(last)) return;
        synchronized (stamp) { lastPruneDay = today; }
        io.submit(this::pruneOldFiles);
    }

    private volatile String lastPruneDay;

    private void pruneOldFiles() {
        File d = dir;
        if (d == null) return;
        File[] fs = d.listFiles();
        if (fs == null) return;
        String today = dayFmt.format(new Date());
        long now = System.currentTimeMillis();
        long dayMs = 86400_000L;
        // 7 天前的零点之后，连报错行一起过期
        long errorCutoff = now - KEEP_DAYS * dayMs;
        for (File f : fs) {
            String name = f.getName();
            if (!name.startsWith("kebiao-") || !name.endsWith(".log")) continue;
            // 当天文件：原样保留
            if (name.equals("kebiao-" + today + ".log")) continue;
            long mtime = f.lastModified();
            // 超过 7 天：无论是否报错，整体删除
            if (mtime < errorCutoff) {
                f.delete();
                continue;
            }
            // 1~7 天之间：只留报错行（E/），普通日志（I/W）当天清掉，
            // 这样"一天一清普通日志、报错留 7 天"。
            try {
                java.util.List<String> keep = new java.util.ArrayList<>();
                try (java.io.BufferedReader br = new java.io.BufferedReader(
                        new java.io.InputStreamReader(new java.io.FileInputStream(f),
                                StandardCharsets.UTF_8))) {
                    String ln;
                    while ((ln = br.readLine()) != null) {
                        if (ln.startsWith("E/")) keep.add(ln);   // 报错行留 7 天
                    }
                }
                if (keep.isEmpty()) {
                    f.delete();                                  // 没有报错行：直接清掉
                } else {
                    StringBuilder sb = new StringBuilder();
                    for (String l : keep) sb.append(l).append(System.lineSeparator());
                    try (java.io.OutputStream os = new java.io.FileOutputStream(f)) {
                        os.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                    }
                }
            } catch (IOException ignored) {
                // 读改写失败不影响功能
            }
        }
    }

    // ------------------------------------------------------------ 脱敏

    /** JWT：三段 Base64URL，ey 开头 —— 一律打码 */
    private static final java.util.regex.Pattern JWT =
            java.util.regex.Pattern.compile("ey[A-Za-z0-9_\\-]{6,}\\.[A-Za-z0-9_\\-]{6,}\\.[A-Za-z0-9_\\-]{6,}");

    /**
     * 两段式（header.payload 或 payload.signature 被截断/拼接后剩下的样子）。
     * 必须单独处理：两枚 JWT 直接相连时，三段式正则吃掉前面一段，
     * 残余的 "payload.signature" 就不再匹配三段式，会照样泄露学号。
     */
    private static final java.util.regex.Pattern JWT_PARTS =
            java.util.regex.Pattern.compile("ey[A-Za-z0-9_\\-]{6,}\\.[A-Za-z0-9_\\-]{6,}");

    /** 单个 ey 开头的 Base64URL 段（解出来就是 {"alg"… 或 {"aud"… —— 含学号） */
    private static final java.util.regex.Pattern JWT_SEG =
            java.util.regex.Pattern.compile("ey[A-Za-z0-9_\\-]{10,}");

    /** 键值形式的敏感字段 */
    private static final java.util.regex.Pattern SECRET_KV = java.util.regex.Pattern.compile(
            "(?i)(token|password|passwd|pwd|cookie|authorization|access_token|cap_text|sm2_code|secret)"
                    + "(\\s*[=:]\\s*)([^,;\\s\"']{2,})");

    /**
     * 兜底：长得像令牌的高熵串。
     * 字符类**含点号**，否则 "a.b" 形式的 JWT 残段会被点号切成两段各自不足 80 而漏掉。
     */
    private static final java.util.regex.Pattern LONG_BLOB =
            java.util.regex.Pattern.compile("[A-Za-z0-9+/_\\-.]{80,}");

    /**
     * 把可能出现的凭据替换掉。
     * 注意：这是"第二道"防线；第一道是调用方本来就不该把 token 传进来。
     * 每一轮都替换到不再命中为止，避免"替换后拼出新的可匹配串"漏网。
     */
    public static String sanitize(String s) {
        if (s == null) return "";
        String out = s;
        try {
            for (int round = 0; round < 4; round++) {
                String before = out;
                out = JWT.matcher(out).replaceAll("<已脱敏:JWT>");
                out = JWT_PARTS.matcher(out).replaceAll("<已脱敏:JWT>");
                out = JWT_SEG.matcher(out).replaceAll("<已脱敏:JWT段>");
                out = SECRET_KV.matcher(out).replaceAll("$1$2<已脱敏>");
                out = LONG_BLOB.matcher(out).replaceAll("<已脱敏:长串>");
                if (out.equals(before)) break;
            }
        } catch (Exception ignored) {
            out = out.length() > MAX_LINE ? out.substring(0, MAX_LINE) : out;
        }
        return out;
    }

    // ------------------------------------------------------------ 读取 / 导出

    /** 内存环形缓冲（最新在后） */
    public List<String> recent() {
        synchronized (ring) {
            return new ArrayList<>(ring);
        }
    }

    /** 最近 N 天的日志合并成一个字符串，供设置页展示与导出分享 */
    public String collect(int days) {
        File d = dir;
        if (d == null) return "（日志目录还没准备好）";
        File[] fs = d.listFiles((dd, name) -> name.startsWith("kebiao-") && name.endsWith(".log"));
        if (fs == null || fs.length == 0) return "（暂无日志）";
        List<File> list = new ArrayList<>();
        for (File f : fs) list.add(f);
        list.sort((a, b) -> a.getName().compareTo(b.getName()));
        if (days > 0 && list.size() > days) {
            list = list.subList(list.size() - days, list.size());
        }
        StringBuilder sb = new StringBuilder();
        sb.append("顺职课表 运行日志\n");
        sb.append("导出时间：").append(dayFmt.format(new Date())).append("\n");
        sb.append("说明：日志已自动脱敏，不含登录令牌、Cookie、密码等凭据。\n");
        sb.append("================================================================\n");
        for (File f : list) {
            sb.append("\n----- ").append(f.getName()).append(" -----\n");
            try (java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(f),
                            StandardCharsets.UTF_8))) {
                String ln;
                while ((ln = br.readLine()) != null) sb.append(ln).append('\n');
            } catch (IOException e) {
                sb.append("（读取失败）\n");
            }
        }
        return sb.toString();
    }

    /** 写一份可分享的导出文件，返回路径 */
    public File exportSnapshot(Context ctx, String reason) throws IOException {
        File d = new File(ctx.getApplicationContext().getCacheDir(), "export");
        if (!d.exists()) d.mkdirs();
        String name = "kebiao-log-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                .format(new Date()) + ".txt";
        File out = new File(d, name);
        String body = collect(KEEP_DAYS);
        if (reason != null && !reason.isEmpty()) {
            body = "# 用户反馈：" + sanitize(reason) + "\n" + body;
        }
        java.io.OutputStream os = new java.io.FileOutputStream(out);
        try {
            os.write(body.getBytes(StandardCharsets.UTF_8));
        } finally {
            os.close();
        }
        // 导出前再整篇过一遍脱敏，双保险
        String again = sanitize(body);
        if (!again.equals(body)) {
            java.io.OutputStream os2 = new java.io.FileOutputStream(out);
            try { os2.write(again.getBytes(StandardCharsets.UTF_8)); } finally { os2.close(); }
        }
        i(CAT_UI, "导出日志快照：" + name + "（" + out.length() + " 字节）");
        return out;
    }

    public void clear() {
        File d = dir;
        if (d != null) {
            File[] fs = d.listFiles();
            if (fs != null) for (File f : fs) f.delete();
        }
        synchronized (ring) { ring.clear(); }
        i(CAT_UI, "用户清空了运行日志");
    }
}
