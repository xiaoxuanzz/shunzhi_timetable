package cn.edu.sdpt.kebiao.core;

/**
 * 上课地点功能区编号 —— 学校给的编号规则说明。
 *
 *   "1"  行政楼            "5"  教学区
 *   "2"  学术交流中心      "6"  实训区
 *   "3"  信息中心          "7"  医学楼
 *   "4"  图书馆            "8"  艺术楼
 *   "9"  梁銶琚堂
 *
 *   3-B-***  → 信息中心副楼
 *   AC-***   → 亚琛中心
 */
public final class Campus {

    private Campus() {}

    public static final class Area {
        public final String code, name, note;
        Area(String code, String name, String note) { this.code = code; this.name = name; this.note = note; }
    }

    public static final Area[] AREAS = {
            new Area("1", "行政楼", "学校行政办公区，办事、盖章、找老师行政事务来这里"),
            new Area("2", "学术交流中心", "会议、报告、对外交流场所"),
            new Area("3", "信息中心", "校园网、一卡通、机房与网络报修"),
            new Area("4", "图书馆", "借阅、自习、电子阅览室"),
            new Area("5", "教学区", "日常上课的主要区域，多数理论课在这里"),
            new Area("6", "实训区", "实操、实训课程与技能训练"),
            new Area("7", "医学楼", "医学相关专业教学楼"),
            new Area("8", "艺术楼", "艺术类专业教学楼"),
            new Area("9", "梁銶琚堂", "大型集会、讲座、典礼用的礼堂"),
    };

    /** 从教室串里抽功能区编号：取开头连续的字母/数字段 */
    public static String areaCodeOf(String room) {
        if (room == null) return null;
        String s = room.trim();
        if (s.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '-') sb.append(c);
            else break;
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** 功能区号 → 区名（"5" → "教学区"）；不认识返回 null。地图智能定位用 */
    public static String areaNameOf(String code) {
        if (code == null) return null;
        for (Area a : AREAS) {
            if (code.equals(a.code) || code.startsWith(a.code + "-")) return a.name;
        }
        return null;
    }

    /** 把教室串翻译成人话，例如 "3-B-101" → "信息中心副楼 101" */
    public static String describe(String room) {
        if (room == null || room.trim().isEmpty()) return "";
        String r = room.trim();
        String upper = r.toUpperCase();

        if (upper.startsWith("3-B") || upper.startsWith("3B")) return "信息中心副楼 · " + r;
        if (upper.startsWith("AC")) return "亚琛中心 · " + r;

        // 取第一段编号
        String head = areaCodeOf(r);
        if (head != null) {
            for (Area a : AREAS) {
                if (head.equals(a.code) || head.startsWith(a.code + "-") || head.startsWith(a.code)) {
                    // 只有纯数字或"数字-…"才算命中，避免把 "A201" 之类误判
                    if (head.matches("\\d+(-.*)?")) return a.name + " · " + r;
                }
            }
        }
        return r;
    }

    /** 通知里用的短版本：只保留"在哪栋楼" */
    public static String shortPlace(String room) {
        String d = describe(room);
        int i = d.indexOf(" · ");
        return i > 0 ? d : d;
    }
}
