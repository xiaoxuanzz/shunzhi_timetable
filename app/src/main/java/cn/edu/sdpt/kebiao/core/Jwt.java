package cn.edu.sdpt.kebiao.core;

import android.util.Base64;

import org.json.JSONObject;

/**
 * 移动教务的 token 是 JWT。这里只做本地解析（读 exp / aud），
 * 不验签——签名由学校密钥持有，本地验签没有意义。
 */
public final class Jwt {

    private Jwt() {}

    /** 从 JWT 读 exp（unix 秒）。非 JWT 或解析失败返回 0。 */
    public static long expirySeconds(String token) {
        JSONObject p = payload(token);
        if (p == null) return 0;
        long e = p.optLong("exp", 0);
        // 实测这个学校的 JWT exp 是**毫秒**时间戳，统一折算成秒
        if (e > 100_000_000_000L) e /= 1000;
        return e;
    }

    /** aud 字段实测就是学号，用于登录态展示 */
    public static String audience(String token) {
        JSONObject p = payload(token);
        return p == null ? null : p.optString("aud", null);
    }

    /** 从JWT payload中提取姓名（sub字段或xm字段） */
    public static String studentName(String token) {
        JSONObject p = payload(token);
        if (p == null) return null;
        String name = p.optString("sub", null);
        if (name == null || name.isEmpty()) name = p.optString("xm", null);
        return (name != null && !name.isEmpty()) ? name : null;
    }

    public static JSONObject payload(String token) {
        try {
            if (token == null) return null;
            String[] parts = token.split("\\.");
            if (parts.length != 3) return null;
            byte[] raw = Base64.decode(pad(parts[1]), Base64.URL_SAFE | Base64.NO_WRAP);
            return new JSONObject(new String(raw, java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    private static String pad(String s) {
        int m = s.length() % 4;
        if (m == 0) return s;
        StringBuilder sb = new StringBuilder(s);
        for (int i = 0; i < 4 - m; i++) sb.append('=');
        return sb.toString();
    }

    /** 是否像一枚合法的移动教务 token（照搬 App 的 isValidMobileToken） */
    public static boolean looksValid(String token) {
        if (token == null || token.isEmpty()) return false;
        if (!token.equals(token.trim())) return false;
        String low = token.toLowerCase();
        String[] bad = {"<", ">", "\"", "'", "class=", "linkeduuid",
                        "list-group-item", "<html", "<body", "<!doctype"};
        for (String b : bad) if (low.contains(b)) return false;
        if (token.split("\\.").length != 3) return false;
        return expirySeconds(token) > System.currentTimeMillis() / 1000 + 60;
    }
}
