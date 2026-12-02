package cn.edu.sdpt.kebiao.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 校园地图数据 —— 地点分类与标记。
 *
 * 数据来自校园助手同源的本地数据集（75 个标记 / 9 个分类），
 * 存在 assets/campus_markers.json，字段：
 *   categories[]: id, name, icon
 *   markers[]:    id, lid(所属分类), title, latitude, longitude
 *
 * 若以后想改为服务端下发：原 App 用的接口是
 *   GET https://api.sdpt.one/api/v1/content/campus-map
 * 返回体 data 部分同此结构（响应可能整体加密，参考 ApiEncryption::decryptData）。
 * 目前优先本地资产：无需登录、离线可用、不依赖第三方服务存活。
 */
public final class CampusMap {

    /** 地图初始参数（与校园助手一致的校园中心） */
    public static final double CENTER_LAT = 22.8095;
    public static final double CENTER_LNG = 113.3245;
    public static final double INIT_ZOOM = 15.5;
    public static final double MIN_ZOOM = 14.0;
    /** 高德公开瓦片实际只到 z=18；上限放 20，超 18 由 18 级瓦片拉伸（overzoom） */
    public static final double MAX_ZOOM = 20.0;
    public static final double TILE_ZOOM_CAP = 18.0;

    /** 智能定位时的展示缩放 */
    public static final double FOCUS_ZOOM = 18.5;

    private CampusMap() {}

    /** 分类：教学楼 / 实训楼 / 食堂 …… */
    public static final class Category {
        public final int id;
        public final String name;
        public final String icon;

        Category(int id, String name, String icon) {
            this.id = id;
            this.name = name;
            this.icon = icon;
        }
    }

    /** 地点标记 */
    public static final class Marker {
        public final int id;
        /** 所属分类 id（数据集里叫 lid） */
        public final int categoryId;
        public final String title;
        public final double latitude;
        public final double longitude;

        Marker(int id, int categoryId, String title, double latitude, double longitude) {
            this.id = id;
            this.categoryId = categoryId;
            this.title = title;
            this.latitude = latitude;
            this.longitude = longitude;
        }
    }

    /** 解析后的数据集 */
    public static final class Data {
        public final List<Category> categories;
        public final List<Marker> markers;

        Data(List<Category> categories, List<Marker> markers) {
            this.categories = Collections.unmodifiableList(categories);
            this.markers = Collections.unmodifiableList(markers);
        }

        /** 空数据集（加载失败兜底） */
        public static Data empty() {
            return new Data(new ArrayList<>(), new ArrayList<>());
        }

        /** 按分类 id 过滤；categoryId 为 0 表示全部 */
        public List<Marker> markersOf(int categoryId) {
            if (categoryId == 0) return markers;
            List<Marker> out = new ArrayList<>();
            for (Marker m : markers) if (m.categoryId == categoryId) out.add(m);
            return out;
        }

        public String categoryName(int categoryId) {
            for (Category c : categories) if (c.id == categoryId) return c.name;
            return "其他";
        }

        /**
         * 智能定位：把课表教室串（如 "5-302"、"3-B-101"、"教学楼5-302"）
         * 翻译成最可能的地图标记。规则按优先级：
         *   1. 标题完整出现在教室串里（"教学楼5-302" 直接命中教学楼5）
         *   2. 教学楼/实训楼 + 编号：抽教室串里的数字段，
         *      如 "5-302" → 教学楼5；"2-201" → 教学楼2（教学区默认教学楼）
         *   3. 功能区号匹配 Campus.AREAS：如 "3-B-101" → 信息中心-副楼
         *   4. 都没命中 → null（调用方提示"地图里没找到这间教室"）
         */
        @androidx.annotation.Nullable
        public Marker matchRoom(String room) {
            if (room == null) return null;
            String r = room.trim();
            if (r.isEmpty()) return null;
            String lower = r.toLowerCase(java.util.Locale.ROOT);

            // 1) 完整标题匹配（最强信号）
            for (Marker m : markers) {
                if (r.contains(m.title)) return m;
            }

            // 1.5) 特殊前缀（与 Campus.describe 的约定保持一致）：
            //      AC-*** → 亚琛中心；3-B-*** → 信息中心-副楼
            String upper = r.toUpperCase(java.util.Locale.ROOT);
            if (upper.startsWith("AC")) {
                for (Marker m : markers) if (m.title.contains("亚琛")) return m;
            }
            if (upper.startsWith("3-B") || upper.startsWith("3B")) {
                for (Marker m : markers) if (m.title.contains("副楼")) return m;
            }

            // 1.6) 体育课地点：教室串里只写"操场"（没写几号）→ 默认蓝色跑道操场，
            //      具体集合点以体育老师要求为准（UI 会跟着提示这句）。
            if (r.contains("操场") || r.contains("运动场")) {
                for (Marker m : markers) if (m.title.contains("蓝色跑道")) return m;
            }

            // 2) 教学楼/实训楼编号："5-302" / "6-2-501" → 首段数字即楼号
            java.util.regex.Matcher num = java.util.regex.Pattern
                    .compile("^(\\d+)").matcher(r);
            if (num.find()) {
                int n;
                try { n = Integer.parseInt(num.group(1)); } catch (Exception e) { n = -1; }
                if (n > 0) {
                    // 教学区编号 1-11 → 教学楼N；实训区 → 实训楼N
                    for (Marker m : markers) {
                        if (m.title.equals("教学楼" + n) || m.title.equals("实训楼" + n)) return m;
                    }
                    // 编号 ≤11 且落在教学区（Campus.AREAS "5"）默认教学楼
                    if (n <= 11) {
                        for (Marker m : markers) if (m.title.equals("教学楼" + n)) return m;
                    }
                }
            }

            // 3) 功能区号 → 区名 → 标题含区名的标记
            String areaName = Campus.areaNameOf(areaCodePart(r));
            if (areaName != null) {
                Marker best = null;
                for (Marker m : markers) {
                    if (m.title.contains(areaName)) {
                        if (best == null || m.title.length() < best.title.length()) best = m;
                    }
                }
                if (best != null) return best;
            }

            // 4) 文本相似兜底：标题与教室串有 2 字以上公共子串
            for (Marker m : markers) {
                if (m.title.length() >= 3 && lower.contains(
                        m.title.toLowerCase(java.util.Locale.ROOT))) return m;
            }
            return null;
        }

        /** 取教室串首段（功能区号），同 Campus.areaCodeOf */
        private static String areaCodePart(String room) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < room.length(); i++) {
                char c = room.charAt(i);
                if (Character.isLetterOrDigit(c) || c == '-') sb.append(c);
                else break;
            }
            return sb.toString();
        }
    }

    /** 从 assets 读取并解析；任何异常抛 CampusException 由调用方兜底 */
    public static Data load(android.content.Context ctx) throws CampusException {
        try (InputStream in = ctx.getAssets().open("campus_markers.json")) {
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
            }
            JSONObject root = new JSONObject(sb.toString());

            List<Category> cats = new ArrayList<>();
            JSONArray ca = root.optJSONArray("categories");
            if (ca != null) {
                for (int i = 0; i < ca.length(); i++) {
                    JSONObject o = ca.getJSONObject(i);
                    cats.add(new Category(o.getInt("id"), o.getString("name"),
                            o.optString("icon", "place")));
                }
            }

            List<Marker> ms = new ArrayList<>();
            JSONArray ma = root.optJSONArray("markers");
            if (ma != null) {
                for (int i = 0; i < ma.length(); i++) {
                    JSONObject o = ma.getJSONObject(i);
                    ms.add(new Marker(o.getInt("id"), o.getInt("lid"),
                            o.getString("title"),
                            o.getDouble("latitude"), o.getDouble("longitude")));
                }
            }
            return new Data(cats, ms);
        } catch (Exception e) {
            throw new CampusException("校园地图数据加载失败：" + e.getMessage());
        }
    }
}
