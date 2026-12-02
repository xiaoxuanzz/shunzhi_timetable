package cn.edu.sdpt.kebiao.core;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 令牌保险库 —— 全 App 唯一允许读写 token 的地方。
 *
 * 实际加解密交给 {@link Crypto}（Android Keystore 硬件级密钥 + AES-256-GCM）。
 * 这里只负责：字段命名、进程内缓存、业务便捷方法。
 *
 * 安全约定：
 *   · 不打印任何令牌内容，日志只记状态
 *   · toString / describeState 不输出凭据
 *   · 解密失败一律视为"未登录"，绝不回退到明文
 */
public final class TokenStore {

    private static final String PREF_NAME = "kb_vault";

    // 逻辑字段名（同时作为 GCM 的 AAD 标签）
    public static final String F_YDJW_TOKEN = "ydjw_token";
    public static final String F_AUTH_TOKEN = "auth_token";
    public static final String F_USERNAME = "username";
    public static final String F_TERM_ID = "term_id";
    public static final String F_COOKIE = "auth_cookie";
    /**
     * 记住的学号密码（本机 Keystore 加密保存，绝不上传）。
     * 学校 23:00-06:00 断网停机，早上 access_token 必然过期，
     * 只有"需要时凭密码重新登录一次"才能让用户永远不用再登录。
     */
    public static final String F_PASSWORD = "saved_password";
    public static final String F_REMEMBER = "remember_password";
    /** 上次"凭保存密码登录成功"的时间戳（毫秒）—— 回前台自动重登的节流依据 */
    public static final String F_LAST_LOGIN = "last_login_ms";
    /**
     * 自动重登暂停标记。
     *
     * 保存的密码一旦登录失败（改过密码 / 被风控要求验证码 / 账号被锁），立刻置位并停止自动重登：
     * 否则每次切回前台都去撞一次登录接口，会一路把失败次数刷到锁号
     * （学校回的就是 login_failed_will_lock_N）。用户手动登录成功时自动清除。
     */
    public static final String F_AUTOLOGIN_OFF = "autologin_paused";

    private final SharedPreferences prefs;
    private final Context app;
    private final Object lock = new Object();

    /** 进程内明文缓存：避免频繁走 Keystore；进程结束即消失 */
    private volatile String memYdjw;
    private volatile String memAuth;

    public TokenStore(Context ctx) {
        app = ctx.getApplicationContext();
        prefs = app.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------ 读写

    public void put(String field, String value) {
        synchronized (lock) {
            SharedPreferences.Editor ed = prefs.edit();
            if (value == null) {
                ed.remove(field);
            } else {
                try {
                    ed.putString(field, Crypto.enc64(app, field, value));
                } catch (Crypto.GeneralSecurity e) {
                    Logx.e(Logx.CAT_LOGIN, "令牌加密失败: " + field, e);
                    throw new IllegalStateException("令牌加密失败", e);
                }
            }
            ed.apply();
            memYdjw = null;
            memAuth = null;
        }
    }

    public String get(String field) {
        synchronized (lock) {
            String packed = prefs.getString(field, null);
            if (packed == null) return null;
            try {
                return Crypto.dec64(app, field, packed);
            } catch (Crypto.GeneralSecurity e) {
                // 密文被改过 / 换了设备 / 换了签名 —— 当作没登录，绝不回退明文
                Logx.w(Logx.CAT_LOGIN, "解密失败，视为未登录：" + field);
                prefs.edit().remove(field).apply();
                return null;
            }
        }
    }

    public void clear() {
        synchronized (lock) {
            memYdjw = null;
            memAuth = null;
            prefs.edit()
                    .remove(F_YDJW_TOKEN)
                    .remove(F_AUTH_TOKEN)
                    .remove(F_USERNAME)
                    .remove(F_TERM_ID)
                    .remove(F_COOKIE)
                    .apply();
            Logx.i(Logx.CAT_LOGIN, "已清除本机保存的全部令牌与会话");
        }
    }

    // ------------------------------------------------------------ 业务便捷方法

    public String ydjwToken() {
        String v = memYdjw;
        if (v == null) {
            v = get(F_YDJW_TOKEN);
            memYdjw = v;
        }
        return v;
    }

    public String authToken() {
        String v = memAuth;
        if (v == null) {
            v = get(F_AUTH_TOKEN);
            memAuth = v;
        }
        return v;
    }

    public void setYdjwToken(String token) { put(F_YDJW_TOKEN, token); }
    public void setAuthToken(String token) { put(F_AUTH_TOKEN, token); }

    public String username() { return get(F_USERNAME); }
    public void setUsername(String u) { put(F_USERNAME, u); }

    public String termId() { return get(F_TERM_ID); }
    public void setTermId(String t) { put(F_TERM_ID, t); }

    /** authserver 会话 cookie（SSO 静默续期要用） */
    public String authCookie() { return get(F_COOKIE); }
    public void setAuthCookie(String c) { put(F_COOKIE, c); }

    /** 记住密码开关（默认开：用户要的是"登录一次就再也不登录"） */
    public boolean rememberPassword() { return !"0".equals(get(F_REMEMBER)); }

    public void setRememberPassword(boolean on) { put(F_REMEMBER, on ? "1" : "0"); }

    public String savedPassword() { return get(F_PASSWORD); }

    public void setSavedPassword(String p) { put(F_PASSWORD, p); }

    /** 丢掉保存的密码（退出登录 / 用户主动清除时调用） */
    public void clearSavedPassword() {
        put(F_PASSWORD, null);
        put(F_REMEMBER, null);
        // 凭据没了，节流与"暂停"标记也一并归零，下次手登是干净状态
        put(F_LAST_LOGIN, null);
        put(F_AUTOLOGIN_OFF, null);
    }

    /** 上次凭保存密码登录成功的时间（毫秒）；没有则 0 */
    public long lastLoginMs() {
        String s = get(F_LAST_LOGIN);
        if (s == null) return 0L;
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    public void setLastLoginMs(long ms) { put(F_LAST_LOGIN, String.valueOf(ms)); }

    /** 自动重登是否已被暂停（保存的密码登不上过） */
    public boolean autoLoginPaused() { return "1".equals(get(F_AUTOLOGIN_OFF)); }

    public void setAutoLoginPaused(boolean on) {
        if (on) put(F_AUTOLOGIN_OFF, "1");
        else put(F_AUTOLOGIN_OFF, null);
    }

    /** 有没有可以用来静默重登的凭据 */
    public boolean hasSavedCredential() {
        String u = username(), p = savedPassword();
        return rememberPassword() && u != null && !u.isEmpty() && p != null && !p.isEmpty();
    }

    /** ydjw JWT 的 exp（秒）；无 token 返回 0 */
    public long ydjwExpiry() {
        String t = ydjwToken();
        return t == null ? 0 : Jwt.expirySeconds(t);
    }

    public boolean hasSession() {
        String t = ydjwToken();
        return t != null && Jwt.expirySeconds(t) > nowSec() + 60;
    }

    /** 有 authserver 会话但课表令牌已过期 → 可以静默续期 */
    public boolean canSilentRenew() {
        return authToken() != null && !hasSession();
    }

    private static long nowSec() { return System.currentTimeMillis() / 1000L; }

    /** 供 UI 显示的登录态说明，不含任何敏感值 */
    public String describeState() {
        String t = ydjwToken();
        if (t == null) return "未登录";
        long exp = Jwt.expirySeconds(t);
        long left = exp - nowSec();
        if (left <= 0) {
            return authToken() != null ? "课表令牌已过期（可自动续期）" : "课表令牌已过期";
        }
        if (left > 86400) return "已登录，约 " + (left / 86400) + " 天后需续期";
        if (left > 3600) return "已登录，约 " + (left / 3600) + " 小时后需续期";
        return "已登录，约 " + (left / 60) + " 分钟后需续期";
    }
}
