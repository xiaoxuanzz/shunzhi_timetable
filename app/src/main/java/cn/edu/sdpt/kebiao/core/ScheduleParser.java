package cn.edu.sdpt.kebiao.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 课表 JSON 归一化 —— 桌面版 schedule_parse.py 的完整移植。
 *
 * 学校接口的字段名在不同学期/版本之间会漂移，所以每个字段都做
 * 多候选匹配（键名小写并去掉下划线后比对），并且能从上下课时间反推节次。
 *
 * 几个踩过的坑，这里全部保留了原处理逻辑：
 *   · classTime 是"1 位星期 + 若干组 2 位节次"，不是固定 5 位；
 *     旧实现只认 5 位，导致"第 1~4 节的实习课"整周丢失。
 *   · endTIme 这个字段名学校拼错了（大写 I），靠小写归一化命中。
 *   · nowWeek 只是把请求参数原样回显，不能当"本周"；
 *     本周要用接口返回的 data[].date（周一到周日真实日期）反推。
 *   · weekNoteDetail 是 "#3" 这种备注序号，不是周次，绝不能当周次解析。
 *   · 响应里除 data[].item 外还有 nkbList（未排课）、jcdatalist（节次表），
 *     光看条数会选错列表，选错整周变空白 —— 所以打分看"能不能定位到星期"。
 */
public final class ScheduleParser {

    private ScheduleParser() {}

    /**
     * 默认作息。本校是"大节"制：一个大节含 2 小节、每小节 45 分钟。
     * 实测：第一大节 08:00-09:30、第二大节 09:50-11:20、
     *       第三大节 14:00-15:30、第四大节 15:50-17:20（jcdatalist 里还有第五大节 09,10）。
     */
    public static final List<Period> DEFAULT_PERIODS = Arrays.asList(
            new Period(1, "08:00", "08:45"), new Period(2, "08:45", "09:30"),
            new Period(3, "09:50", "10:35"), new Period(4, "10:35", "11:20"),
            new Period(5, "14:00", "14:45"), new Period(6, "14:45", "15:30"),
            new Period(7, "15:50", "16:35"), new Period(8, "16:35", "17:20"),
            new Period(9, "19:00", "19:45"), new Period(10, "19:45", "20:30"),
            new Period(11, "20:40", "21:25"), new Period(12, "21:25", "22:10"));

    private static final String[] NAME_KEYS = {"coursename", "course", "kcmc", "name", "title", "kcmcstr"};
    private static final String[] TEACHER_KEYS = {"teachername", "teacher", "jsxm", "xm", "skjs", "jsmc", "teachers"};
    private static final String[] ROOM_KEYS = {"location", "room", "cdmc", "place", "classroom", "jsmc", "jsdd", "roomname"};
    private static final String[] DAY_KEYS = {"weekday", "weekday1", "week", "xqj", "xingqi", "day", "dayofweek"};
    private static final String[] START_SEC_KEYS = {"startsection", "startnode", "sectionstart", "jcs", "start", "begin", "jcsid"};
    private static final String[] END_SEC_KEYS = {"endsection", "endnode", "sectionend", "jce", "end", "jceid"};
    private static final String[] START_TIME_KEYS = {"starttime", "stime", "kssj", "begintime"};
    private static final String[] END_TIME_KEYS = {"endtime", "etime", "jssj", "finishtime"};
    private static final String[] CLASSTIME_KEYS = {"classtime", "classtime1"};
    private static final String[] MAXCLASSTIME_KEYS = {"maxclasstime", "maxclasstime1"};
    /** classWeekDetails 优先级高于 classWeek；weekNoteDetail 绝不能进来 */
    private static final String[] WEEKS_KEYS = {
            "classweekdetails", "classweek", "weeks", "weekdetails", "zcd", "weekstr", "zcmc"};
    private static final String[] DATE_KEYS = {"mxrq", "date", "rq", "skrq", "weekdate"};
    private static final String[] BIG_PERIOD_KEYS = {"bigperiodindex"};
    private static final String[] BIG_SPAN_KEYS = {"bigperiodspan"};
    private static final String[] COLOR_KEYS = {"color", "colour"};
    private static final String[] ID_KEYS = {"id", "kch", "coursecode", "courseid"};

    private static final Pattern TIME_RE = Pattern.compile("^\\s*(\\d{1,2})\\s*[:：]\\s*(\\d{1,2})");
    private static final Pattern CLASS_TIME_RE = Pattern.compile("\\s*(\\d)((?:\\d{2})+)\\s*");
    private static final Pattern DATE_RE = Pattern.compile("(\\d{4})\\D{0,2}(\\d{1,2})\\D{0,2}(\\d{1,2})");
    private static final Pattern DATE_COMPACT = Pattern.compile("\\s*(\\d{4})(\\d{2})(\\d{2})\\s*");
    private static final Pattern WEEKDAY_CN = Pattern.compile("[周星期礼]{1,3}\\s*([一二三四五六日天])");
    private static final Pattern RANGE_RE = Pattern.compile("(\\d{1,2})\\s*[-~至]\\s*(\\d{1,2})");
    private static final Pattern NUM_RE = Pattern.compile("\\d{1,2}");
    private static final Pattern INT_RE = Pattern.compile("-?\\d+");
    private static final Pattern BIG_CN = Pattern.compile("第\\s*([一二三四五六])\\s*大节");

    private static final Map<String, int[]> BIG_PERIOD_SECTIONS = new HashMap<>();
    static {
        BIG_PERIOD_SECTIONS.put("一", new int[]{1, 2});
        BIG_PERIOD_SECTIONS.put("二", new int[]{3, 4});
        BIG_PERIOD_SECTIONS.put("三", new int[]{5, 6});
        BIG_PERIOD_SECTIONS.put("四", new int[]{7, 8});
        BIG_PERIOD_SECTIONS.put("五", new int[]{9, 10});
        BIG_PERIOD_SECTIONS.put("六", new int[]{11, 12});
    }

    private static final Map<String, Integer> CN_DAY = new HashMap<>();
    static {
        CN_DAY.put("一", 1); CN_DAY.put("二", 2); CN_DAY.put("三", 3);
        CN_DAY.put("四", 4); CN_DAY.put("五", 5); CN_DAY.put("六", 6);
        CN_DAY.put("日", 7); CN_DAY.put("天", 7);
    }

    // ------------------------------------------------------------ 字段读取

    /** 键名归一化：小写 + 去下划线，这样 "endTIme" 也能被 "endtime" 命中 */
    private static String normKey(String k) {
        return k.toLowerCase().replace("_", "");
    }

    private static Object ciGet(JSONObject d, String[] keys) {
        if (d == null) return null;
        Map<String, Object> lowered = null;
        for (Iterator<String> it = d.keys(); it.hasNext(); ) {
            String k = it.next();
            if (lowered == null) lowered = new HashMap<>();
            lowered.put(normKey(k), d.opt(k));
        }
        if (lowered == null) return null;
        for (String k : keys) {
            Object v = lowered.get(normKey(k));
            if (v != null && !v.equals(JSONObject.NULL) && !"".equals(v)) return v;
        }
        return null;
    }

    private static String str(Object v) {
        if (v == null || v.equals(JSONObject.NULL)) return "";
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.length(); i++) {
                if (i > 0) sb.append("、");
                sb.append(str(a.opt(i)));
            }
            return sb.toString();
        }
        if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            for (String k : new String[]{"name", "text", "value", "label", "jsxm", "xm"}) {
                String s = str(o.opt(k));
                if (!s.isEmpty()) return s;
            }
            return "";
        }
        return String.valueOf(v).trim();
    }

    private static Integer toInt(Object v) {
        if (v == null) return null;
        if (v instanceof Boolean) return ((Boolean) v) ? 1 : 0;
        if (v instanceof Number) return ((Number) v).intValue();
        Matcher m = INT_RE.matcher(String.valueOf(v));
        return m.find() ? Integer.parseInt(m.group()) : null;
    }

    private static int toInt(Object v, int def) {
        Integer r = toInt(v);
        return r == null ? def : r;
    }

    // ------------------------------------------------------------ 周次

    /** 支持 数字 / "1-16周" / "1,3,5" / "1-16周(单)" / [1,2,3] / "第1-16周" */
    public static List<Integer> parseWeeks(Object v) {
        Set<Integer> nums = new LinkedHashSet<>();
        if (v == null) return new ArrayList<>();
        boolean oddOnly = false, evenOnly = false;

        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            for (int i = 0; i < a.length(); i++) {
                Object o = a.opt(i);
                if (o instanceof Number) nums.add(((Number) o).intValue());
                else nums.addAll(parseWeeks(o));
            }
            return sorted(nums);
        }
        if (v instanceof Number) return Collections.singletonList(((Number) v).intValue());

        String s = String.valueOf(v);
        if (s.trim().isEmpty()) return new ArrayList<>();
        if (s.contains("单")) oddOnly = true;
        if (s.contains("双")) evenOnly = true;

        String stripped = RANGE_RE.matcher(s).replaceAll(" ");
        Matcher rm = RANGE_RE.matcher(s);
        while (rm.find()) {
            int a = Integer.parseInt(rm.group(1)), b = Integer.parseInt(rm.group(2));
            if (a > b) { int t = a; a = b; b = t; }
            if (a >= 1 && b <= 40) for (int i = a; i <= b; i++) nums.add(i);
        }
        Matcher nm = NUM_RE.matcher(stripped);
        while (nm.find()) {
            int n = Integer.parseInt(nm.group());
            if (n >= 1 && n <= 40) nums.add(n);
        }
        if (oddOnly) nums.removeIf(n -> n % 2 == 0);
        if (evenOnly) nums.removeIf(n -> n % 2 == 1);
        return sorted(nums);
    }

    private static List<Integer> sorted(Set<Integer> s) {
        List<Integer> l = new ArrayList<>(s);
        Collections.sort(l);
        return l;
    }

    // ------------------------------------------------------------ 时间

    private static Integer minutes(Object t) {
        Matcher m = TIME_RE.matcher(str(t));
        if (!m.find()) return null;
        return Integer.parseInt(m.group(1)) * 60 + Integer.parseInt(m.group(2));
    }

    private static Integer sectionFromTime(String t, List<Period> periods) {
        Integer mins = minutes(t);
        if (mins == null) return null;
        for (Period p : periods) {
            Integer s = minutes(p.start);
            if (s != null && Math.abs(s - mins) <= 3) return p.section;
        }
        for (Period p : periods) {
            Integer s = minutes(p.start), e = minutes(p.end);
            if (s != null && e != null && s <= mins && mins <= e) return p.section;
        }
        return null;
    }

    /** classTime：第 1 位星期 + 若干组两位节次。返回 [day, start, end] 或 null */
    public static int[] parseClassTime(Object v) {
        String s = str(v);
        if (s.isEmpty()) return null;
        Matcher m = CLASS_TIME_RE.matcher(s);
        if (!m.matches()) return null;
        int day = Integer.parseInt(m.group(1));
        if (day < 1 || day > 7) return null;
        String digits = m.group(2);
        List<Integer> secs = new ArrayList<>();
        for (int i = 0; i + 2 <= digits.length(); i += 2) {
            secs.add(Integer.parseInt(digits.substring(i, i + 2)));
        }
        if (secs.isEmpty()) return null;
        int a = Collections.min(secs), b = Collections.max(secs);
        if (a < 1 || b > 40 || a > b) return null;
        return new int[]{day, a, b};
    }

    /** "第一大节,第二大节" → (1, 4)；解不出返回 null */
    static int[] sectionsFromMaxClassTime(Object v) {
        String s = str(v);
        if (s.isEmpty()) return null;
        List<int[]> spans = new ArrayList<>();
        Matcher m = BIG_CN.matcher(s);
        while (m.find()) {
            int[] sp = BIG_PERIOD_SECTIONS.get(m.group(1));
            if (sp != null) spans.add(sp);
        }
        if (spans.isEmpty()) return null;
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        for (int[] sp : spans) { lo = Math.min(lo, sp[0]); hi = Math.max(hi, sp[1]); }
        return new int[]{lo, hi};
    }

    /** 从日期字符串反推星期（1=周一…7=周日） */
    static Integer dayFromDate(Object v) {
        String s = str(v);
        if (s.isEmpty()) return null;
        Matcher m = DATE_RE.matcher(s);
        if (m.find()) {
            LocalDate d = safeDate(m.group(1), m.group(2), m.group(3));
            if (d != null) return d.getDayOfWeek().getValue();
        }
        m = DATE_COMPACT.matcher(s);
        if (m.matches()) {
            LocalDate d = safeDate(m.group(1), m.group(2), m.group(3));
            if (d != null) return d.getDayOfWeek().getValue();
        }
        if (s.matches("\\s*[1-7]\\s*")) return Integer.parseInt(s.trim());
        m = WEEKDAY_CN.matcher(s);
        if (m.find()) return CN_DAY.get(m.group(1));
        return null;
    }

    private static LocalDate safeDate(String y, String mo, String d) {
        try {
            int yy = Integer.parseInt(y), mm = Integer.parseInt(mo), dd = Integer.parseInt(d);
            if (mm < 1 || mm > 12 || dd < 1 || dd > 31) return null;
            return LocalDate.of(yy, mm, dd);
        } catch (Exception e) {
            return null;
        }
    }

    private static Integer deriveDay(JSONObject item, Set<Integer> daysSeen) {
        Integer day = toInt(ciGet(item, DAY_KEYS));
        if (day != null) {
            if (day == 0) day = daysSeen.contains(7) ? 7 : 1;
            if (day >= 1 && day <= 7) return day;
        }
        int[] ct = parseClassTime(ciGet(item, CLASSTIME_KEYS));
        if (ct != null) return ct[0];
        for (String k : DATE_KEYS) {
            Object v = ciGet(item, new String[]{k});
            if (v != null) {
                Integer d = dayFromDate(v);
                if (d != null) return d;
            }
        }
        return null;
    }

    // ------------------------------------------------------------ 结构探测

    /** 在响应里找出"课程对象列表"（容忍各种外层包装） */
    private static void collectGroups(Object obj, int depth, List<JSONArray> out) {
        if (depth > 6) return;
        if (obj instanceof JSONArray) {
            JSONArray a = (JSONArray) obj;
            if (a.length() > 0) {
                boolean allDict = true;
                for (int i = 0; i < a.length(); i++) {
                    if (!(a.opt(i) instanceof JSONObject)) { allDict = false; break; }
                }
                if (allDict) {
                    int score = 0, lim = Math.min(5, a.length());
                    for (int i = 0; i < lim; i++) if (looksLikeCourse(a.optJSONObject(i))) score++;
                    int need = Math.max(1, Math.min(3, a.length()));
                    if (score >= need) { out.add(a); return; }
                }
            }
            for (int i = 0; i < a.length(); i++) collectGroups(a.opt(i), depth + 1, out);
        } else if (obj instanceof JSONObject) {
            JSONObject o = (JSONObject) obj;
            for (String key : new String[]{"data", "item", "list", "items", "rows",
                                           "records", "courses", "kbList"}) {
                if (o.has(key)) collectGroups(o.opt(key), depth + 1, out);
            }
            for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                Object v = o.opt(it.next());
                if (v instanceof JSONArray || v instanceof JSONObject) {
                    collectGroups(v, depth + 1, out);
                }
            }
        }
    }

    private static boolean looksLikeCourse(JSONObject d) {
        if (d == null) return false;
        Set<String> keys = new HashSet<>();
        for (Iterator<String> it = d.keys(); it.hasNext(); ) keys.add(normKey(it.next()));
        int hit = 0;
        if (intersects(keys, NAME_KEYS)) hit++;
        if (intersects(keys, DAY_KEYS)) hit++;
        if (intersects(keys, START_SEC_KEYS)) hit++;
        if (intersects(keys, WEEKS_KEYS)) hit++;
        if (intersects(keys, ROOM_KEYS)) hit++;
        return hit >= 2;
    }

    private static boolean intersects(Set<String> keys, String[] candidates) {
        for (String c : candidates) if (keys.contains(normKey(c))) return true;
        return false;
    }

    /** 给候选列表打分：里面有多少条真能定位到星期（防选错 nkbList / jcdatalist） */
    private static int groupScore(JSONArray group) {
        if (group == null) return 0;
        int score = 0;
        for (int i = 0; i < group.length(); i++) {
            JSONObject x = group.optJSONObject(i);
            if (x == null) continue;
            if (str(ciGet(x, NAME_KEYS)).isEmpty()) continue;
            int[] ct = parseClassTime(ciGet(x, CLASSTIME_KEYS));
            boolean hasDay = ct != null || ciGet(x, DAY_KEYS) != null || ciGet(x, DATE_KEYS) != null;
            if (hasDay) score++;
        }
        return score;
    }

    /**
     * 从 jcdatalist 提取**大节**表：DJMC（"第一大节"）+ XJMC（"01,02"）。
     * 这是网格排布的行单位依据，也是"第一大节 08:00-09:30"这类时间的来源。
     * 接口没给时返回 null，由调用方按"每 2 小节一大节"兜底。
     */
    static List<BigPeriod> extractBigPeriods(Object obj) {
        JSONArray[] found = new JSONArray[1];
        walkJc(obj, 0, found);
        if (found[0] == null) return null;

        List<BigPeriod> out = new ArrayList<>();
        JSONArray list = found[0];
        String[] keys = {"sections", "jcs", "list", "items", "children"};
        for (int i = 0; i < list.length(); i++) {
            JSONObject entry = list.optJSONObject(i);
            if (entry == null) continue;

            String djmc = str(ciGet(entry, new String[]{"djmc", "bigname", "periodname", "name"}));
            String xjmc = str(ciGet(entry, new String[]{"xjmc", "sections", "jc", "jcs"}));

            BigPeriod bp = new BigPeriod(out.size() + 1, djmc);
            // 小节号：优先从 XJMC 解析（"01,02" / "1,2" / "01-02"）
            if (!xjmc.isEmpty()) {
                Matcher m = Pattern.compile("\\d{1,2}").matcher(xjmc);
                while (m.find()) {
                    int s = Integer.parseInt(m.group());
                    if (s >= 1 && s <= 40 && !bp.sections.contains(s)) bp.sections.add(s);
                }
            }
            // 起止时间：可能直接挂在大节上，也可能藏在子节列表里
            String st = str(ciGet(entry, START_TIME_KEYS));
            String en = str(ciGet(entry, END_TIME_KEYS));
            Object child = ciGet(entry, keys);
            if (child instanceof JSONArray && ((JSONArray) child).length() > 0) {
                JSONArray arr = (JSONArray) child;
                for (int j = 0; j < arr.length(); j++) {
                    JSONObject so = arr.optJSONObject(j);
                    if (so == null) continue;
                    int s = toInt(ciGet(so, new String[]{"section", "index", "no", "jc"}), 0);
                    if (s >= 1 && !bp.sections.contains(s)) bp.sections.add(s);
                    if (st.isEmpty()) st = str(ciGet(so, START_TIME_KEYS));
                    String e2 = str(ciGet(so, END_TIME_KEYS));
                    if (!e2.isEmpty()) en = e2;
                }
            }
            bp.start = st == null ? "" : st;
            bp.end = en == null ? "" : en;
            java.util.Collections.sort(bp.sections);
            // 既没有小节也没有时间的条目没有意义，跳过
            if (!bp.sections.isEmpty() || !bp.start.isEmpty()) out.add(bp);
        }
        if (out.isEmpty()) return null;

        // 序号按"第N大节"的中文数字校正，接口顺序不保证
        for (int i = 0; i < out.size(); i++) {
            BigPeriod bp = out.get(i);
            Matcher m = Pattern.compile("第\\s*([一二三四五六七八九十]+)\\s*大节").matcher(bp.name);
            if (m.find()) {
                int n = cnToInt(m.group(1));
                if (n > 0) bp.index = n;
            } else {
                bp.index = i + 1;
            }
            if (bp.name.isEmpty()) bp.name = "第" + BigPeriod.cn(bp.index) + "大节";
        }
        out.sort(java.util.Comparator.comparingInt(p -> p.index));
        return out;
    }

    private static final Map<String, Integer> CN_NUM = new HashMap<>();
    static {
        String[] s = {"一","二","三","四","五","六","七","八","九","十"};
        for (int i = 0; i < s.length; i++) CN_NUM.put(s[i], i + 1);
        CN_NUM.put("十一", 11); CN_NUM.put("十二", 12);
    }

    private static int cnToInt(String cn) {
        Integer v = CN_NUM.get(cn);
        return v == null ? 0 : v;
    }

    /**
     * 接口没给大节表时，按小节作息两两合并。
     * 贵校实测就是一大节含两小节（第一大节 08:00-09:30）。
     */
    static List<BigPeriod> deriveBigPeriods(List<Period> periods) {
        List<BigPeriod> out = new ArrayList<>();
        int maxSec = 0;
        for (Period p : periods) maxSec = Math.max(maxSec, p.section);
        for (int start = 1; start <= maxSec; start += 2) {
            BigPeriod bp = new BigPeriod(out.size() + 1, "第" + BigPeriod.cn(out.size() + 1) + "大节");
            bp.sections.add(start);
            Period a = findPeriod(periods, start);
            if (a != null) {
                bp.start = a.start;
                bp.end = a.end;
            }
            if (start + 1 <= maxSec) {
                bp.sections.add(start + 1);
                Period b = findPeriod(periods, start + 1);
                if (b != null && !b.end.isEmpty()) bp.end = b.end;
            }
            out.add(bp);
        }
        return out;
    }

    private static Period findPeriod(List<Period> periods, int section) {
        for (Period p : periods) if (p.section == section) return p;
        return null;
    }

    /** 从 jcdatalist 提取作息表；没有返回 null */
    static List<Period> extractPeriods(Object obj) {
        JSONArray[] found = new JSONArray[1];
        walkJc(obj, 0, found);
        if (found[0] == null) return null;
        List<Period> periods = new ArrayList<>();
        int idx = 0;
        JSONArray list = found[0];
        for (int i = 0; i < list.length(); i++) {
            JSONObject entry = list.optJSONObject(i);
            if (entry == null) continue;
            Object sections = ciGet(entry, new String[]{"sections", "jcs", "list", "items"});
            if (sections instanceof JSONArray && ((JSONArray) sections).length() > 0) {
                JSONArray arr = (JSONArray) sections;
                for (int j = 0; j < arr.length(); j++) {
                    idx++;
                    Object s = arr.opt(j);
                    if (s instanceof JSONObject) {
                        JSONObject so = (JSONObject) s;
                        periods.add(new Period(
                                toInt(ciGet(so, new String[]{"section", "index", "no", "jc"}), idx),
                                str(ciGet(so, START_TIME_KEYS)),
                                str(ciGet(so, END_TIME_KEYS))));
                    } else {
                        periods.add(new Period(idx, "", ""));
                    }
                }
            }
        }
        return periods.isEmpty() ? null : periods;
    }

    private static void walkJc(Object obj, int depth, JSONArray[] found) {
        if (depth > 6 || found[0] != null) return;
        if (obj instanceof JSONArray) {
            JSONArray a = (JSONArray) obj;
            for (int i = 0; i < a.length(); i++) walkJc(a.opt(i), depth + 1, found);
        } else if (obj instanceof JSONObject) {
            JSONObject o = (JSONObject) obj;
            for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                String k = it.next();
                if (k.equalsIgnoreCase("jcdatalist") && o.opt(k) instanceof JSONArray) {
                    found[0] = o.optJSONArray(k);
                    return;
                }
            }
            for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                Object v = o.opt(it.next());
                if (v instanceof JSONArray || v instanceof JSONObject) walkJc(v, depth + 1, found);
            }
        }
    }

    // ------------------------------------------------------------ 日期表 / 本周

    private static final class DayDate { int weekday; LocalDate date; DayDate(int w, LocalDate d){weekday=w;date=d;} }

    /** 把接口里"这一周 7 天"的日期取出来 */
    private static List<DayDate> iterWeekDates(Object raw) {
        List<DayDate> out = new ArrayList<>();
        walkDates(raw, 0, out);
        return out;
    }

    private static void walkDates(Object obj, int depth, List<DayDate> out) {
        if (depth > 6 || !out.isEmpty()) return;
        if (obj instanceof JSONArray) {
            JSONArray a = (JSONArray) obj;
            for (int i = 0; i < a.length(); i++) walkDates(a.opt(i), depth + 1, out);
        } else if (obj instanceof JSONObject) {
            JSONObject o = (JSONObject) obj;
            Object dateVal = null;
            for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                String k = it.next();
                if (k.equalsIgnoreCase("date")) { dateVal = o.opt(k); break; }
            }
            if (dateVal instanceof JSONArray) {
                JSONArray arr = (JSONArray) dateVal;
                for (int i = 0; i < arr.length(); i++) {
                    Object d = arr.opt(i);
                    Object v = (d instanceof JSONObject)
                            ? ciGet((JSONObject) d, new String[]{"mxrq", "rq", "date", "skrq"}) : d;
                    LocalDate day = parseDateOnly(v);
                    if (day == null) continue;
                    Integer wd = (d instanceof JSONObject)
                            ? toInt(ciGet((JSONObject) d, new String[]{"xqid", "weekday"})) : null;
                    if (wd == null || wd < 1 || wd > 7) wd = i + 1;
                    out.add(new DayDate(wd, day));
                }
                if (!out.isEmpty()) return;
            }
            for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                Object v = o.opt(it.next());
                if (v instanceof JSONArray || v instanceof JSONObject) walkDates(v, depth + 1, out);
            }
        }
    }

    private static LocalDate parseDateOnly(Object v) {
        String s = str(v);
        if (s.isEmpty()) return null;
        Matcher m = DATE_RE.matcher(s);
        if (m.find()) return safeDate(m.group(1), m.group(2), m.group(3));
        return null;
    }

    /** 星期 → "MM/dd"，同时把本周周一记下来 */
    static Map<Integer, String> weekDates(Object raw, Schedule sc) {
        Map<Integer, String> out = new HashMap<>();
        List<DayDate> pairs = iterWeekDates(raw);
        LocalDate monday = null;
        for (DayDate dd : pairs) {
            out.put(dd.weekday, String.format("%02d/%02d",
                    dd.date.getMonthValue(), dd.date.getDayOfMonth()));
            if (monday == null || dd.date.isBefore(monday)) monday = dd.date;
        }
        if (monday != null && sc != null) {
            // 接口给的日期表里最早那天就是这一周的周一
            sc.weekMonday = monday.with(DayOfWeek.MONDAY);
        }
        return out;
    }

    /**
     * 用接口返回的真实日期反推"现在是第几周"。
     * 不能信 nowWeek：实测它只是把请求参数原样回显。
     *
     * ⚠ 日期表只覆盖"请求的那一周"：请求 week=1 拿到的是 8/31 那一周。
     * 推出来的周次与请求周不符时，上层（Repo.schedule）会自动补拉真实周。
     *
     * <p>公式对"今天在该周之前"同样成立：请求第 12 周（11/16 那周）而今天是 10/19，
     * delta = -28 天，-28/7 = -4，12 - 4 = 8 —— 正是真周次。
     * 以前这里遇到 delta&lt;0 就 return null，落到 nowWeek 回显把 12 当成真值，
     * 之后每次自动定位都拿 12 去拉，拉回来的日期表又是 11/16，
     * delta 继续为负、继续回显 —— **第 8 周从此永久显示成第 12 周**。
     */
    static Integer currentWeekFromDates(Object raw, int requestedWeek) {
        List<DayDate> pairs = iterWeekDates(raw);
        if (pairs.isEmpty()) return null;
        LocalDate monday = pairs.get(0).date;
        for (DayDate p : pairs) if (p.date.isBefore(monday)) monday = p.date;
        long delta = java.time.temporal.ChronoUnit.DAYS.between(monday, LocalDate.now());
        // 用 floorDiv 而不是 (int) 强转：负数时 (int) 会向 0 截断，-4.0 天级误差会算成 -3 周
        int week = requestedWeek + (int) Math.floorDiv(delta, 7L);
        if (week < 1) return requestedWeek <= 1 ? 1 : null;   // 只有还没开学才是第 1 周
        return week <= 40 ? week : null;
    }

    static Integer currentWeek(Object raw, Integer requestedWeek) {
        if (requestedWeek != null) {
            Integer w = currentWeekFromDates(raw, requestedWeek);
            if (w != null) return w;
        }
        if (raw instanceof JSONObject) {
            JSONObject o = (JSONObject) raw;
            for (String k : new String[]{"nowWeek", "nowweek"}) {
                if (o.has(k)) {
                    Integer n = toInt(o.opt(k));
                    if (n != null && n >= 1 && n <= 40) return n;
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------ 主入口

    /** 中间结构，对应 Python 版第一遍抽出来的 rows */
    private static final class Row {
        String name, teacher, room, startTime, endTime, color, id;
        int day;
        Integer s, e, big;
        int span = 1;
        List<Integer> weeks;
    }

    /**
     * raw = 接口原始 JSON 字符串；week = 当前查询周次。
     * @return 前端渲染用的 Schedule
     */
    public static Schedule normalize(String rawJson, int week, String termId) {
        Schedule sc = new Schedule();
        sc.week = week;
        sc.termId = termId;
        sc.fetchedAt = System.currentTimeMillis();

        JSONObject raw;
        try {
            raw = new JSONObject(rawJson);
        } catch (Exception e) {
            sc.periods = new ArrayList<>(DEFAULT_PERIODS);
            return sc;
        }

        List<Period> periods = extractPeriods(raw);
        if (periods == null) periods = new ArrayList<>(DEFAULT_PERIODS);
        sc.periods = periods;
        // 大节表：优先用接口 jcdatalist 的 DJMC/XJMC，没有就按两小节一大节推导
        List<BigPeriod> bigs = extractBigPeriods(raw);
        sc.bigPeriods = bigs != null ? bigs : deriveBigPeriods(periods);
        sc.weekDates.putAll(weekDates(raw, sc));
        sc.currentWeek = currentWeek(raw, week);
        if (sc.weekMonday == null) {
            // 接口没给日期表时，用"本周周一 = 今天 - (今天星期几-1)"兜底。
            // ⚠ 必须打上 guessed 标记：这个周一和 week 不是同一次请求得来的，
            //   不能拿去反推"今天是第几周"，否则 week 会被原样镜像回来。
            sc.weekMonday = LocalDate.now().with(DayOfWeek.MONDAY);
            sc.weekMondayGuessed = true;
        }

        // 选"最能定位星期"的那组
        List<JSONArray> groups = new ArrayList<>();
        collectGroups(raw, 0, groups);
        JSONArray best = null;
        int bestScore = -1, bestLen = -1;
        for (JSONArray g : groups) {
            int s = groupScore(g), l = g.length();
            if (s > bestScore || (s == bestScore && l > bestLen)) {
                bestScore = s; bestLen = l; best = g;
            }
        }

        if (best == null || best.length() == 0) {
            sc.totalWeeks = Math.max(20, maxWeekOf(sc));
            return sc;
        }

        Set<Integer> daysSeen = new HashSet<>();
        for (int i = 0; i < best.length(); i++) {
            JSONObject x = best.optJSONObject(i);
            if (x == null) continue;
            Integer d = toInt(ciGet(x, DAY_KEYS));
            daysSeen.add(d == null ? -1 : d);
        }

        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < best.length(); i++) {
            JSONObject item = best.optJSONObject(i);
            if (item == null) continue;

            Row r = new Row();
            r.name = str(ciGet(item, NAME_KEYS));
            if (r.name.isEmpty()) continue;
            Integer day = deriveDay(item, daysSeen);
            if (day == null) continue;
            r.day = day;
            r.teacher = str(ciGet(item, TEACHER_KEYS));
            r.room = str(ciGet(item, ROOM_KEYS));
            r.startTime = str(ciGet(item, START_TIME_KEYS));
            r.endTime = str(ciGet(item, END_TIME_KEYS));

            Integer s = toInt(ciGet(item, START_SEC_KEYS));
            Integer e = toInt(ciGet(item, END_SEC_KEYS));
            // jcs 可能是 "0102" 这种把起止小节拼起来的编号
            if (s != null && e == null && s >= 100) {
                String digits = String.valueOf(s);
                if (digits.length() == 4) { s = Integer.parseInt(digits.substring(0, 2)); e = Integer.parseInt(digits.substring(2)); }
            }
            int[] ct = parseClassTime(ciGet(item, CLASSTIME_KEYS));
            if (ct != null) { s = ct[1]; e = ct[2]; }
            else if (s == null) {
                int[] mc = sectionsFromMaxClassTime(ciGet(item, MAXCLASSTIME_KEYS));
                if (mc != null) { s = mc[0]; e = mc[1]; }
            }
            r.s = s; r.e = e;
            r.big = toInt(ciGet(item, BIG_PERIOD_KEYS));
            r.span = toInt(ciGet(item, BIG_SPAN_KEYS), 1);
            if (r.span == 0) r.span = 1;
            r.weeks = parseWeeks(ciGet(item, WEEKS_KEYS));
            String color = str(ciGet(item, COLOR_KEYS));
            r.color = color.isEmpty() ? null : color;
            r.id = str(ciGet(item, ID_KEYS));
            rows.add(r);
        }

        if (rows.isEmpty()) {
            sc.totalWeeks = Math.max(20, maxWeekOf(sc));
            return sc;
        }

        // 默认作息和学校实际时间对不上时，用课程里出现的时间自建一张表
        List<Row> needTimeMap = new ArrayList<>();
        for (Row r : rows) if (r.s == null && !r.startTime.isEmpty()) needTimeMap.add(r);
        int matched = 0;
        for (Row r : needTimeMap) if (sectionFromTime(r.startTime, periods) != null) matched++;
        if (!needTimeMap.isEmpty() && matched < Math.max(1, needTimeMap.size() * 0.6)) {
            List<String> starts = new ArrayList<>();
            for (Row r : needTimeMap) if (!r.startTime.isEmpty() && !starts.contains(r.startTime)) starts.add(r.startTime);
            starts.sort(Comparator.comparingInt(t -> minutes(t) == null ? 0 : minutes(t)));
            if (!starts.isEmpty()) {
                List<Period> rebuilt = new ArrayList<>();
                int idx = 1;
                for (String st : starts) {
                    String maxEnd = "";
                    Integer maxMin = null;
                    for (Row r : needTimeMap) {
                        if (!st.equals(r.startTime) || r.endTime.isEmpty()) continue;
                        Integer mm = minutes(r.endTime);
                        if (mm != null && (maxMin == null || mm > maxMin)) { maxMin = mm; maxEnd = r.endTime; }
                    }
                    rebuilt.add(new Period(idx++, st, maxEnd));
                }
                periods = rebuilt;
                sc.periods = rebuilt;
            }
        }

        int maxWeek = 0;
        for (Row r : rows) {
            Integer s = r.s, e = r.e;
            if (s == null) s = sectionFromTime(r.startTime, periods);
            if (e == null) e = sectionFromTime(r.endTime, periods);
            if (s == null && r.big != null) { s = r.big * 2 + 1; e = s + r.span * 2 - 1; }
            if (s == null) s = 1;
            if (e == null || e < s) e = s;

            if (!r.weeks.isEmpty()) maxWeek = Math.max(maxWeek, Collections.max(r.weeks));

            Course c = new Course();
            c.name = r.name; c.teacher = r.teacher; c.room = r.room;
            c.day = r.day; c.startSection = s; c.endSection = e;
            c.startTime = r.startTime; c.endTime = r.endTime;
            c.weeks = r.weeks; c.color = r.color; c.id = r.id;

            sc.days.get(r.day).add(c);
            sc.courses.add(c);
        }

        // 没有起止时间的，用节次表补上
        for (Course c : sc.courses) {
            if (!c.startTime.isEmpty()) continue;
            for (Period p : periods) {
                if (p.section == c.startSection) {
                    c.startTime = p.start;
                    if (c.endTime.isEmpty()) c.endTime = p.end;
                    break;
                }
            }
        }
        for (int d = 1; d <= 7; d++) {
            sc.days.get(d).sort(Comparator
                    .comparingInt((Course c) -> c.startSection)
                    .thenComparing(c -> c.name));
        }

        // 大节表的时间兜底：接口只给了 DJMC/XJMC 没给时间时，用（可能已重建的）小节表补
        for (BigPeriod bp : sc.bigPeriods) {
            if (bp.start.isEmpty() && !bp.sections.isEmpty()) {
                Period first = findPeriod(periods, bp.sections.get(0));
                if (first != null) bp.start = first.start;
            }
            if (bp.end.isEmpty() && !bp.sections.isEmpty()) {
                Period last = findPeriod(periods, bp.sections.get(bp.sections.size() - 1));
                if (last != null) bp.end = last.end;
            }
        }

        sc.totalWeeks = Math.max(20, maxWeek);
        return sc;
    }

    private static int maxWeekOf(Schedule sc) {
        int m = 0;
        for (Course c : sc.courses) if (!c.weeks.isEmpty()) m = Math.max(m, Collections.max(c.weeks));
        return m;
    }
}
