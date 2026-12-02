package cn.edu.sdpt.kebiao.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 归一化后的某一周课表，对应桌面版 normalize_curriculum 的返回结构。 */
public final class Schedule {

    public int week = 1;
    public int totalWeeks = 20;
    /** key = 1..7（周一..周日） */
    public final Map<Integer, List<Course>> days = new HashMap<>();
    public final List<Course> courses = new ArrayList<>();
    /** 小节作息（节次 → 起止时间），用于补全课程时间 */
    public List<Period> periods = new ArrayList<>();
    /**
     * 大节课表（网格的行单位）。
     * 贵校一大节 = 2 小节 = 90 分钟，按大节排行才放得下"课程+课室+老师"。
     */
    public List<BigPeriod> bigPeriods = new ArrayList<>();
    /** 星期 → "MM/dd" */
    public final Map<Integer, String> weekDates = new HashMap<>();
    /**
     * 本次查询那一周的**周一真实日期**。
     * 有了它，任意"周次 + 星期"都能精确换算成日期，
     * 不用再去猜月份/年份 —— 提醒排程全靠这个。
     */
    public java.time.LocalDate weekMonday;
    /**
     * true = {@link #weekMonday} 是"今天所在周一"的兜底猜测，不是接口给的真实日期。
     * 这种情况下 {@link #weekOf} 必须返回 null —— 猜出来的基准周一配上
     * 任意 week 都会算出"week 等于它自己"，等于把错误固化。
     */
    public boolean weekMondayGuessed;
    public Integer currentWeek;
    public String termId;
    public long fetchedAt;
    /**
     * true = 这份数据来自网络失败后的本地缓存兜底。
     * 提醒排程照样能用（课表结构没变），但 UI 会提示"数据可能不是最新"。
     */
    public boolean stale;

    public Schedule() {
        for (int i = 1; i <= 7; i++) days.put(i, new ArrayList<>());
    }

    public List<Course> day(int d) {
        List<Course> l = days.get(d);
        return l == null ? new ArrayList<>() : l;
    }

    // ------------------------------------------------------------ 大节换算

    /** 大节总行数；没有大节信息时按"每 2 小节一大节"兜底 */
    public int bigRowCount() {
        if (!bigPeriods.isEmpty()) return bigPeriods.size();
        int secs = Math.max(1, periods.size());
        return (secs + 1) / 2;
    }

    public BigPeriod bigPeriodAt(int rowIndex) {
        if (rowIndex < 0 || rowIndex >= bigPeriods.size()) return null;
        return bigPeriods.get(rowIndex);
    }

    /** 某小节落在第几个大节行（0 基）；找不到返回 -1 */
    public int bigRowOfSection(int section) {
        if (!bigPeriods.isEmpty()) {
            for (int i = 0; i < bigPeriods.size(); i++) {
                if (bigPeriods.get(i).contains(section)) return i;
            }
            // 越界的节次：贴到最后一行，别让课画飞出去
            return bigPeriods.size() - 1;
        }
        int row = (section - 1) / 2;
        return Math.min(row, Math.max(0, bigRowCount() - 1));
    }

    /** 课程占据的大节行区间 [fromRow, toRow]（0 基，闭区间） */
    public int[] bigRowsOf(Course c) {
        int a = bigRowOfSection(Math.max(1, c.startSection));
        int b = bigRowOfSection(Math.max(1, c.endSection));
        if (b < a) b = a;
        return new int[]{a, b};
    }

    public int count() { return courses.size(); }

    /** 指定周次某天有没有课 */
    public boolean hasCoursesInWeek(int week) {
        for (List<Course> l : days.values()) {
            for (Course c : l) if (c.inWeek(week)) return true;
        }
        return false;
    }

    /**
     * 指定周次某天的课程，按开始节次排序，附带"本周是否上课"标记。
     * 返回的是原始对象引用，调用方只读。
     */
    public List<Course> coursesFor(int day, int week) {
        List<Course> out = new ArrayList<>();
        for (Course c : day(day)) if (c.inWeek(week)) out.add(c);
        java.util.Collections.sort(out, (a, b) -> {
            if (a.startSection != b.startSection) return a.startSection - b.startSection;
            return a.name.compareTo(b.name);
        });
        return out;
    }

    /** 该周实际上课的门数（去重按课程名），用于首页概览 */
    public int distinctCoursesInWeek(int week) {
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (Course c : courses) if (c.inWeek(week)) seen.add(c.name);
        return seen.size();
    }

    /** 本次查询那一周里，星期 d 是哪一天；优先用接口给的基准周一推算 */
    public java.time.LocalDate dateOf(int d) {
        if (weekMonday != null && d >= 1 && d <= 7) {
            return weekMonday.plusDays(d - 1);
        }
        String s = weekDates.get(d);
        if (s == null || s.length() < 5) return null;
        try {
            int mm = Integer.parseInt(s.substring(0, 2));
            int dd = Integer.parseInt(s.substring(3));
            java.time.LocalDate today = java.time.LocalDate.now();
            java.time.LocalDate monday = today.with(java.time.DayOfWeek.MONDAY);
            java.time.LocalDate guess = monday.withMonth(mm).withDayOfMonth(Math.min(dd,
                    monday.withMonth(mm).lengthOfMonth()));
            if (guess.isAfter(today.plusDays(200))) guess = guess.minusYears(1);
            if (guess.isBefore(today.minusDays(300))) guess = guess.plusYears(1);
            return guess;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 指定日期落在第几周 —— **只由 (week, weekMonday) 这一对物理量反推**。
     *
     * <p>为什么不直接用 {@link #currentWeek}：那个值由接口日期表反算，
     * 一旦某次把请求周次算错（或接口把参数原样回显），它就会被"固定"成一个
     * 假的周次，而且下一次请求又会拿着这个假周次去拉数据、拿回来的日期表
     * 与今天差得更多、反算继续失败、只能继续回显 —— 从此锁死。
     * 用户遇到「现在第 8 周，进去显示第 12 周」就是这个自锁。
     *
     * <p>{@code week} 是"这份数据按哪一周拉的"，{@code weekMonday} 是那一周的真实周一，
     * 两者由同一次请求同时得到，永远不会错配。拿它们和"本周一"做差，
     * 无论缓存里是哪一周的数据，算出来都收敛到同一个真值 —— 包括那份
     * 标签已被写坏成 12 周的缓存（11/16 那周 vs 今天 10/19，差 -4 周，12-4=8）。
     *
     * @return 1..40；{@code weekMonday} 缺失或结果越界时返回 null
     */
    public Integer weekOf(java.time.LocalDate today) {
        if (weekMonday == null || week < 1 || today == null) return null;
        // 兜底猜出来的周一没有任何信息量：它和 week 不是同一次请求得来的，
        // 用它做差只会把 week 原样还回去（甚至放大误差）。
        if (weekMondayGuessed) return null;
        try {
            java.time.LocalDate thisMonday = today.with(java.time.DayOfWeek.MONDAY);
            long diff = java.time.temporal.ChronoUnit.DAYS.between(weekMonday, thisMonday) / 7;
            long w = week + diff;
            return (w >= 1 && w <= 40) ? (int) w : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** {@link #weekOf} 的今天版本 */
    public Integer weekOfToday() {
        return weekOf(java.time.LocalDate.now());
    }

    /** 今天（或指定周次某天）的第一节课 */
    public Course firstCourseOf(int day, int week) {
        List<Course> l = coursesFor(day, week);
        return l.isEmpty() ? null : l.get(0);
    }
}
