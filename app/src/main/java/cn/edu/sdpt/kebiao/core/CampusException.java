package cn.edu.sdpt.kebiao.core;

/** 带中文可读说明的错误，对应桌面版 CampusError。 */
public class CampusException extends Exception {

    public final Integer code;
    public final String raw;
    public final boolean needCaptcha;

    public CampusException(String message) {
        this(message, null, null, false);
    }

    public CampusException(String message, Integer code, String raw, boolean needCaptcha) {
        super(message);
        this.code = code;
        this.raw = raw;
        this.needCaptcha = needCaptcha;
    }

    /** 是否是"令牌失效"级别 —— 上层据此清 token 并回登录页 */
    public boolean isAuthFailure() {
        if (code != null && (code == 401 || code == 403)) return true;
        String m = getMessage();
        return m != null && (m.contains("Token 无效") || m.contains("会话已失效")
                || m.contains("未授权") || m.contains("重新登录"));
    }
}
