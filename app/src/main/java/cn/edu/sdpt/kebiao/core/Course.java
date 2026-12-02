package cn.edu.sdpt.kebiao.core;

import java.util.ArrayList;
import java.util.List;

/** 一节课（归一化后的课程实例）。字段与桌面版 normalize_curriculum 输出一致。 */
public final class Course {

    public String name = "";
    public String teacher = "";
    public String room = "";
    /** 1=周一 … 7=周日 */
    public int day;
    public int startSection;
    public int endSection;
    public String startTime = "";
    public String endTime = "";
    /** 有效周次；空列表表示每周都有 */
    public List<Integer> weeks = new ArrayList<>();
    public String color;
    public String id = "";

    public boolean inWeek(int week) {
        return weeks.isEmpty() || weeks.contains(week);
    }

    /** 提醒去重用的稳定标识：同一门课在不同周次要能对上 */
    public String key() {
        return name + "|" + day + "|" + startSection + "|" + room + "|" + teacher;
    }

    /** "第3-4节" */
    public String sectionText() {
        return startSection == endSection
                ? "第" + startSection + "节" : "第" + startSection + "-" + endSection + "节";
    }

    /** "08:00-09:30" */
    public String timeText() {
        if (startTime.isEmpty()) return "";
        return startTime + (endTime.isEmpty() ? "" : "-" + endTime);
    }
}
