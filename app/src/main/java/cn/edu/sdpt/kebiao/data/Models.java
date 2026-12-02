package cn.edu.sdpt.kebiao.data;

import java.io.Serializable;

/**
 * 跨模块共用的数据模型 —— 只放字段，不放逻辑。
 *
 * 约定：所有字符串字段永不为 null（默认空串），UI 层可以直接拼。
 * 字段名与学校接口返回的键名不对应，转换在各自的 *Api 里做，
 * 这样接口改版只动一处。
 */
public final class Models {

    private Models() {}

    /** 一条成绩 */
    public static final class Grade implements Serializable {
        public String name = "";      // 课程名
        public String code = "";      // 课程号
        public String type = "";      // 课程属性：必修 / 选修 / 限选…
        public String nature = "";    // 课程性质
        public String examType = "";  // 考核方式：考试 / 考查
        public String credit = "";    // 学分
        public String score = "";     // 分数（可能是「优秀」这类等第）
        public String gpa = "";       // 绩点
        public String status = "";    // 合格 / 挂科
        public String term = "";      // 学期，如 2026-2027-1
        public String teacher = "";   // 任课教师

        /** 数字分；非数字（优秀/合格）返回 -1 */
        public float scoreValue() {
            try {
                return Float.parseFloat(score.trim());
            } catch (Exception e) {
                return -1f;
            }
        }

        public float gpaValue() {
            try {
                return Float.parseFloat(gpa.trim());
            } catch (Exception e) {
                return -1f;
            }
        }

        public float creditValue() {
            try {
                return Float.parseFloat(credit.trim());
            } catch (Exception e) {
                return 0f;
            }
        }

        public boolean passed() {
            float s = scoreValue();
            if (s >= 0) return s >= 60f;
            String t = (status + score).toLowerCase();
            return !(t.contains("挂") || t.contains("不及格") || t.contains("fail"));
        }
    }

    /** 教学计划里的一门课 */
    public static final class PlanCourse implements Serializable {
        public String name = "";
        public String code = "";
        public String credit = "";
        public String type = "";   // 必修 / 选修
        public String term = "";   // 建议修读学期
        public String exam = "";   // 考试 / 考查
        public String hours = "";  // 学时
    }

    /** 一条活动 */
    public static final class Activity implements Serializable {
        public String id = "";
        public String name = "";
        public String level = "";         // 校级 / 院级 / 其他
        public String type = "";          // 活动类型
        public String org = "";           // 主办单位
        public String location = "";
        /** 活动时间描述，学工原样给的「本周四 15:50」这种 */
        public String timeText = "";
        public String startTime = "";
        public String endTime = "";
        public String deadline = "";      // 报名截止
        public String capacity = "";      // 限额，空或 0 = 不限
        public String joined = "";        // 已报名人数
        public String description = "";
        public String applyStatus = "";   // 已报名 / 审核中 / 已通过 / 已驳回 / 空
        public String applyTime = "";
        public String roleId = "";        // 报名身份 id（详情接口给）
        public boolean open = true;       // 是否还能报名

        public int joinedCount() {
            try {
                return Integer.parseInt(joined.trim());
            } catch (Exception e) {
                return 0;
            }
        }

        public int capacityCount() {
            try {
                return Integer.parseInt(capacity.trim());
            } catch (Exception e) {
                return 0;
            }
        }

        public boolean applied() {
            return !applyStatus.isEmpty();
        }
    }

    /** 我的报名记录 */
    public static final class ApplyRecord implements Serializable {
        public String id = "";
        public String activityId = "";
        public String name = "";
        public String status = "";     // 已通过 / 审核中 / 已驳回
        public String applyTime = "";
        public String type = "";
        /**
         * 是否已签到。来自 {@code hdsqjlbg.do} 的 {@code QDZT}（"1"=已签到）。
         *
         * <p>★ 这个字段以前没接，导致「已签到」的记录在卡片上照样画一个「签到」按钮，
         * 用户点下去必然被服务端回「您已签到」。
         */
        public boolean signed = false;
        /**
         * 签到时间（形如 "12:53"）。
         *
         * <p>★ 服务端的 {@code hdsqjlbg.do} / {@code queryStudentActionInfo.do}
         * <b>都不返回签到时间</b>（只有 {@code QDZT} 一个状态位）。唯一能拿到时间的地方是
         * {@code studentSignIn.do} 返回的那张结果页，页面上写着「签到时间: 12:53」。
         * 所以这个时间是签到当时从结果页解析出来、存在本地 {@code kb_sign} 里的；
         * 换设备或清数据后，历史记录会显示「已签到」但没有具体时间。
         */
        public String signTime = "";
        /**
         * 是否已经签退。
         *
         * <p>★ 服务端<b>不记录</b>签退状态：{@code hdsqjlbg.do} 在签退成功后
         * {@code QDZT} 仍然是 {@code "1"}（2026-11-16 真机会话实测：签退成功回
         * 「签退时间: 07:56」，再拉列表 QDZT 依旧 1）。所以签退与否只能靠本地
         * {@code kb_signout} 记，换设备或清数据后会退回「已签到」的样子。
         */
        public boolean signedOut = false;
        /** 签退时间（形如 "07:56"），同样只存在于 {@code studentSignOut.do} 的结果页 */
        public String signOutTime = "";
    }

    /** 综合测评结果 */
    public static final class Evaluation implements Serializable {
        public String xnXq = "";        // 学年学期
        public String total = "";       // 总分
        public String className = "";
        public String classRank = "";
        public String majorName = "";
        public String majorRank = "";

        public boolean empty() {
            return total.isEmpty() && classRank.isEmpty() && majorRank.isEmpty();
        }
    }

    /** 一条门户公告 */
    /** 门户公告的附件（附件才是正文的情况很常见：公示类公告基本都是 PDF）。 */
    public static final class Attachment implements Serializable {
        public String name = "";
        public String type = "";
        public long size = 0L;
        /** 相对路径，形如 articles/bulletin/202611/2026110515135939190.pdf */
        public String url = "";

        public String sizeText() {
            if (size <= 0) return "";
            if (size < 1024) return size + " B";
            if (size < 1024 * 1024) return String.format(java.util.Locale.CHINA, "%.0f KB", size / 1024f);
            return String.format(java.util.Locale.CHINA, "%.1f MB", size / 1024f / 1024f);
        }

        public String typeText() {
            return type == null || type.isEmpty() ? "文件" : type.toUpperCase(java.util.Locale.ROOT);
        }
    }

    public static final class Notice implements Serializable {
        public String id = "";
        public String title = "";
        public String category = "";
        public String department = "";
        public String date = "";
        public String views = "";
        public String content = "";
        public String url = "";
        public final java.util.List<Attachment> attachments = new java.util.ArrayList<>();
    }
}
