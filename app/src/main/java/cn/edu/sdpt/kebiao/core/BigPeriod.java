package cn.edu.sdpt.kebiao.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 一大节（贵校一节大课 = 2 小节 = 90 分钟）。
 *
 * 课表网格的行单位用它，而不是小节 —— 这样每行足够高，
 * 能同时放下"课程名 / 课室 / 老师"，和主流课表 App 的排法一致。
 *
 * 数据来源优先级：
 *   1. 接口 jcdatalist 的 DJMC（"第一大节"）+ XJMC（"01,02"）—— 学校权威定义
 *   2. 拿不到时按默认作息两小节一大节推导
 */
public final class BigPeriod {

    public int index;            // 1,2,3…
    public String name = "";     // "第一大节"
    /** 包含的小节号，如 [1,2] */
    public final List<Integer> sections = new ArrayList<>();
    public String start = "";
    public String end = "";

    public BigPeriod(int index, String name) {
        this.index = index;
        this.name = name == null ? "" : name;
    }

    /** "01,02" 这种小节串，画在左侧栏 */
    public String sectionText() {
        if (sections.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < sections.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(String.format("%02d", sections.get(i)));
        }
        return sb.toString();
    }

    /** 该小节属于本大节吗 */
    public boolean contains(int section) {
        return sections.contains(section);
    }

    /** 中文序号，如 index=1 → "一" */
    public static String cn(int index) {
        String[] cn = {"一", "二", "三", "四", "五", "六", "七", "八", "九", "十",
                       "十一", "十二"};
        return index >= 1 && index <= cn.length ? cn[index - 1] : String.valueOf(index);
    }

    /** 左侧栏显示的短标题 */
    public String shortTitle() {
        return index + " 大节";
    }
}
