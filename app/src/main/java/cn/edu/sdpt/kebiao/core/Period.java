package cn.edu.sdpt.kebiao.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 一节课的作息定义（节次 → 起止时间）。 */
public final class Period {
    public int section;
    public String start = "";
    public String end = "";

    public Period(int section, String start, String end) {
        this.section = section;
        this.start = start == null ? "" : start;
        this.end = end == null ? "" : end;
    }
}
