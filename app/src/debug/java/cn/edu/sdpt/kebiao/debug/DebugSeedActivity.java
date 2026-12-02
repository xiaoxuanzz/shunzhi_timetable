package cn.edu.sdpt.kebiao.debug;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Base64;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

import cn.edu.sdpt.kebiao.core.Repo;
import cn.edu.sdpt.kebiao.core.TokenStore;
import cn.edu.sdpt.kebiao.notify.Notify;
import cn.edu.sdpt.kebiao.notify.ReminderScheduler;

/**
 * 开发期自测入口（只在 debug 构建里编进包，release 不含此类）。
 *
 * <p>★ 这份数据同时用于**对外宣传片截图**，所以有两条硬约束：
 * <ol>
 *   <li><b>不得出现任何真实人名。</b> 教师一律用「教师 A / 教师 B」这类占位代号，
 *       课程名用「课程 A / 课程 B」。真实姓名即使只是演示数据也不该上镜——
 *       观众无法分辨那是编的还是抓的。</li>
 *   <li><b>地点只用无人名楼栋。</b>「梁銶琚堂」(9 号) 是以真实人物命名的楼，
 *       一律不用；只用教学区(5) / 实训区(6) / 图书馆(4) / 信息中心(3) 等。</li>
 * </ol>
 */
public class DebugSeedActivity extends Activity {

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Intent in = getIntent();
        String what = in == null ? "seed" : in.getStringExtra("what");
        if (what == null) what = "seed";
        if ("notify".equals(what)) {
            demoNotifications(this);
        } else if ("clear".equals(what)) {
            Repo.get(this).clearAll();
        } else if ("full".equals(what)) {
            seedFullDay(this);
        } else {
            seed(this);
        }
        Toast.makeText(this, "debug: " + what, Toast.LENGTH_SHORT).show();
        finish();
    }

    /** 供 adb 广播/命令行直接调用 */
    public static void seed(Context ctx) {
        Context app = ctx.getApplicationContext();
        Repo repo = Repo.get(app);
        TokenStore store = repo.store();

        store.setTermId("202620271");
        store.setUsername("0000000000");
        // 一枚结构合法的假 JWT（4 小时有效期），只为让 hasSession() 为真
        store.setYdjwToken(fakeJwt(4 * 3600));
        store.setAuthToken("debug-access-token");

        try {
            writeCache(app, repo, fakeCurriculum());
            ReminderScheduler.rescheduleAll(app);
        } catch (Exception e) {
            Toast.makeText(app, "seed 失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** 直接发一条课前提醒 + 一条常驻，检验通知排版 */
    public static void demoNotifications(Context ctx) {
        Context app = ctx.getApplicationContext();
        seed(app);
        try {
            java.lang.reflect.Method m = Repo.class.getMethod("upcomingOccurrences", int.class);
            @SuppressWarnings("unchecked")
            java.util.List<cn.edu.sdpt.kebiao.core.Occurrence> list =
                    (java.util.List<cn.edu.sdpt.kebiao.core.Occurrence>) m.invoke(Repo.get(app), 2);
            if (!list.isEmpty()) {
                Notify.postClassAlert(app, list.get(0));
            }
            ReminderScheduler.rescheduleAll(app);
        } catch (Exception e) {
            Toast.makeText(app, "demo 失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    static String fakeJwt(int ttlSeconds) {
        long now = System.currentTimeMillis() / 1000L;
        String header = "{\"alg\":\"HS512\"}";
        String payload = "{\"aud\":\"0000000000\",\"exp\":" + (now + ttlSeconds) * 1000L
                + ",\"iat\":" + now * 1000L + "}";
        return b64u(header) + "." + b64u(payload) + ".ZGVidWctc2lnbmF0dXJlLW5vdC12ZXJpZmllZA";
    }

    private static String b64u(String s) {
        return Base64.encodeToString(s.getBytes(StandardCharsets.UTF_8),
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    /**
     * 自测：把"今天"排成 6 大节全满 —— 学校一天的作息上限。
     * 用来压测今日卡（固定 6 行）与网格在满课时的排版。
     */
    public static void seedFullDay(Context ctx) {
        Context app = ctx.getApplicationContext();
        Repo repo = Repo.get(app);
        TokenStore store = repo.store();
        store.setTermId("202620271");
        store.setUsername("0000000000");
        store.setYdjwToken(fakeJwt(4 * 3600));
        store.setAuthToken("debug-access-token");
        try {
            writeCache(app, repo, fullDayCurriculum());
            ReminderScheduler.rescheduleAll(app);
        } catch (Exception e) {
            Toast.makeText(app, "满课 seed 失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** 今天 6 大节全排满：01-02 / 03-04 / 05-06 / 07-08 / 09-10 / 11-12 */
    static String fullDayCurriculum() throws Exception {
        LocalDate monday = LocalDate.now().with(java.time.DayOfWeek.MONDAY);
        String dow = String.valueOf(LocalDate.now().getDayOfWeek().getValue());
        String weeks = ",1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,";

        JSONArray items = new JSONArray();
        String[][] rows = {
                {"0102", "课程 A", "教师 A", "5-101", "08:00", "09:30"},
                {"0304", "课程 B", "教师 B", "5-202", "09:50", "11:20"},
                {"0506", "课程 C", "教师 C", "6-301", "14:00", "15:30"},
                {"0708", "课程 D", "教师 D", "6-405", "15:50", "17:20"},
                {"0910", "课程 E", "教师 E", "7-101", "19:00", "20:30"},
                {"1112", "课程 F", "教师 F", "8-105", "20:40", "22:10"},
        };
        for (String[] r : rows) {
            items.put(course(dow + r[0], r[1], r[2], r[3], r[4], r[5], weeks));
        }

        JSONObject inner = new JSONObject();
        inner.put("date", weekDates(monday));
        inner.put("item", items);
        inner.put("week", "1");
        inner.put("weekday", dayName(1));

        JSONObject root = new JSONObject();
        root.put("Msg", "success~");
        root.put("code", "1");
        root.put("data", new JSONArray().put(inner));
        root.put("nowWeek", "1");
        root.put("jcdatalist", jcdData(6));
        return root.toString();
    }

    /**
     * ★ 宣传片用的主课表：一个普通大二学生的真实作息。
     *
     * <p>编排原则：
     * <ul>
     *   <li>不留「每节都满」的假感——上午两节连排最常见，下午留空，晚上偶尔一门</li>
     *   <li>周五下午空着（学生普遍如此），周六周日不排课</li>
     *   <li>同一门课一周上两次（连排），符合多数学校排课习惯</li>
     *   <li>地点只用教学区 / 实训区 / 图书馆 / 信息中心，避开以人名命名的 9 号楼</li>
     * </ul>
     */
    static String fakeCurriculum() throws Exception {
        LocalDate monday = LocalDate.now().with(java.time.DayOfWeek.MONDAY);

        String all = ",1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,";
        String half = ",1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,";

        JSONArray items = new JSONArray();
        // 周一
        items.put(course("10102", "课程 A", "教师 A", "5-9-403", "08:00", "09:30", all));
        items.put(course("10304", "课程 B", "教师 B", "5-8-407", "09:50", "11:20", all));
        items.put(course("10506", "课程 C", "教师 C", "6-201", "14:00", "15:30", half));
        // 周二
        items.put(course("20102", "课程 D", "教师 D", "5-3-201", "08:00", "09:30", all));
        items.put(course("205060708", "课程 E", "教师 E", "6-305", "14:00", "17:20", half));
        // 周三
        items.put(course("30102", "课程 A", "教师 A", "5-9-403", "08:00", "09:30", all));
        items.put(course("30304", "课程 F", "教师 F", "4-102", "09:50", "11:20", all));
        items.put(course("30910", "课程 G", "教师 G", "3-301", "19:00", "20:30", half));
        // 周四
        items.put(course("401020304", "课程 H", "教师 H", "6-401", "08:00", "11:20", half));
        items.put(course("40708", "体育与健康", "教师 I", "实训区-篮球场", "15:50", "17:20", half));
        // 周五
        items.put(course("50102", "课程 B", "教师 B", "5-8-407", "08:00", "09:30", all));
        items.put(course("50304", "课程 C", "教师 C", "6-201", "09:50", "11:20", half));

        JSONObject inner = new JSONObject();
        inner.put("date", weekDates(monday));
        inner.put("item", items);
        inner.put("week", "1");
        inner.put("weekday", dayName(1));

        JSONObject root = new JSONObject();
        root.put("Msg", "success~");
        root.put("code", "1");
        root.put("data", new JSONArray().put(inner));
        root.put("nowWeek", "1");
        root.put("jcdatalist", jcdData(5));
        return root.toString();
    }

    private static JSONArray weekDates(LocalDate monday) throws Exception {
        JSONArray dates = new JSONArray();
        for (int i = 0; i < 7; i++) {
            JSONObject d = new JSONObject();
            d.put("xqmc", dayName(i + 1));
            d.put("mxrq", monday.plusDays(i).toString());
            d.put("zc", "all");
            d.put("xqid", i + 1);
            dates.put(d);
        }
        return dates;
    }

    private static String dayName(int i) {
        String[] nm = {"一", "二", "三", "四", "五", "六", "日"};
        return nm[Math.max(0, Math.min(6, i - 1))];
    }

    private static JSONArray jcdData(int n) throws Exception {
        String[][] bigs = {{"01,02", "第一大节"}, {"03,04", "第二大节"}, {"05,06", "第三大节"},
                           {"07,08", "第四大节"}, {"09,10", "第五大节"}, {"11,12", "第六大节"}};
        JSONArray jcd = new JSONArray();
        for (int i = 0; i < Math.min(n, bigs.length); i++) {
            JSONObject j = new JSONObject();
            j.put("XJMC", bigs[i][0]);
            j.put("DJMC", bigs[i][1]);
            jcd.put(j);
        }
        return jcd;
    }

    private static JSONObject course(String classTime, String name, String teacher,
                                     String location, String start, String end,
                                     String weeks) throws Exception {
        JSONObject o = new JSONObject();
        o.put("buttonCode", "0");
        o.put("classTime", classTime);
        o.put("classWeek", weeks.replace(",", "-").replaceAll("^-|-$", ""));
        o.put("classWeekDetails", weeks);
        o.put("courseName", name);
        o.put("coursesNote", 1);
        o.put("endTIme", end);              // 学校拼错的大写 I，解析靠小写归一化命中
        o.put("isRepeatCode", "0");
        o.put("jx0408id", "DEMO" + Math.abs(name.hashCode()));
        o.put("kch", "0076" + Math.abs(name.hashCode() % 100));
        o.put("khfs", "考试");
        o.put("location", location);
        o.put("maxClassTime", "第一大节");
        o.put("peopleNumber", 48);
        o.put("startTime", start);
        o.put("teacherName", teacher);
        o.put("weekNoteDetail", "101,102");  // 备注序号，绝不能被当周次
        o.put("xqName", "本部");
        o.put("xqNumber", "1");
        o.put("zxs", 32);
        return o;
    }

    /** 走 Repo 的正常读取路径：把假数据当"已缓存的一周"塞进内存 */
    private static void writeCache(Context app, Repo repo, String raw) throws Exception {
        java.lang.reflect.Method save = Repo.class.getDeclaredMethod(
                "saveDisk", String.class, int.class, String.class);
        save.setAccessible(true);
        for (int w = 1; w <= 20; w++) {
            save.invoke(repo, "202620271", w, shiftWeekDates(raw, w));
        }
    }

    /** 把日期表整体平移 (w-1) 周，模拟不同周次的响应 */
    private static String shiftWeekDates(String raw, int w) throws Exception {
        JSONObject root = new JSONObject(raw);
        JSONObject inner = root.getJSONArray("data").getJSONObject(0);
        inner.put("week", String.valueOf(w));
        JSONArray dates = inner.getJSONArray("date");
        LocalDate monday = LocalDate.now().with(java.time.DayOfWeek.MONDAY).plusWeeks(w - 1L);
        for (int i = 0; i < dates.length(); i++) {
            dates.getJSONObject(i).put("mxrq", monday.plusDays(i).toString());
        }
        root.put("nowWeek", String.valueOf(w));
        return root.toString();
    }
}
