package cn.edu.sdpt.kebiao.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 一节课在某一天的一次"发生"。
 * 提醒调度全部围绕这个结构，避免在通知时刻再去算周次。
 */
public final class Occurrence {

    /** 本地时间 yyyy-MM-dd */
    public String date;
    /** 1=周一…7=周日 */
    public int day;
    /** 周次 */
    public int week;
    public String courseName;
    public String room;
    public String teacher;
    public int startSection;
    public int endSection;
    /** 上课开始的分钟数（0 点起） */
    public int startMinutes;
    public int endMinutes;
    /** 稳定标识，用于通知 id 与"已提醒"去重 */
    public String key;
    /** 校区/功能区编号，如 "3-B-101" → 信息中心副楼 */
    public String areaCode;

    /** 该次发生的开始时刻（epoch millis） */
    public long startEpochMs() {
        try {
            java.time.LocalDate d = java.time.LocalDate.parse(date);
            return d.atStartOfDay(java.time.ZoneId.systemDefault())
                    .plusMinutes(startMinutes).toInstant().toEpochMilli();
        } catch (Exception e) {
            return 0L;
        }
    }

    public long endEpochMs() {
        try {
            java.time.LocalDate d = java.time.LocalDate.parse(date);
            return d.atStartOfDay(java.time.ZoneId.systemDefault())
                    .plusMinutes(endMinutes).toInstant().toEpochMilli();
        } catch (Exception e) {
            return 0L;
        }
    }

    public static List<Occurrence> empty() { return new ArrayList<>(); }
}
