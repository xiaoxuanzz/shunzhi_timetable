package cn.edu.sdpt.kebiao.core;

/**
 * 全局常量：学校接口地址、超时、缓存策略。
 *
 * 这些值与桌面版 campus_api.py / school_proxy.py 保持一致，
 * 迁移到 Android 时只改了传输层（urllib → OkHttp），逻辑一字未动。
 */
public final class Config {

    private Config() {}

    public static final String AUTH_BASE = "https://authserver.sdpt.edu.cn";
    public static final String YDJW_BASE = "https://ydjw.sdpt.edu.cn:9001";

    /** 统一认证客户端 ID / 企业 ID（从校园助手反编译结果还原） */
    public static final String CLIENT_ID = "a27231f36a6611250e4f5461a9d8802eRxmVpnmaYf4";
    public static final String ENTERPRISE_ID = "sdxy";

    /** 移动端 SSO 入口：跟随跳转链可拿到移动教务 JWT */
    public static final String MOBILE_SSO_URL =
            AUTH_BASE + "/api/bff/v1.2/enduser/portal/sso/go_df4e7e05bccae052bb7ec7f2257d0df4qr4MgoQoIj7";

    /** 官网登录页（App 内 WebView 打开，登录成功后自动截 token） */
    public static final String SCHOOL_LOGIN_URL = AUTH_BASE + "/frontend/login";

    public static final String UA =
            "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36 KebiaoApp/1.0";

    /** SSO 跳转链最多跟多少跳 */
    public static final int MAX_HOPS = 20;

    /** 课表结果内存/磁盘缓存时长：30 分钟。
     *  课表一天不会变几次，5 分钟过短导致每次进课表页都撞网等待； */
    public static final long SCHEDULE_CACHE_MS = 30 * 60 * 1000L;

    /** 后台静默刷新周期（WorkManager） */
    public static final long REFRESH_PERIOD_HOURS = 6L;

    /**
     * 后台检查更新的周期。
     *
     * <p>6 小时：比发布节奏（一周一版上下）密得多，用户当天就能收到；
     * 又比"每小时"稀疏，不会为了一个版本反复唤醒网络。
     * 真要更实时，把这里改小即可，{@code UpdateWorker} 内部还有 12 小时同版本冷却兜底。
     */
    public static final long UPDATE_CHECK_PERIOD_HOURS = 6L;

    /** 提前多久提醒上课 */
    public static final int REMIND_AHEAD_MINUTES = 60;

    /** token 剩余有效期低于此值时，提前静默续期 */
    public static final long TOKEN_RENEW_AHEAD_SEC = 30 * 60L;
}
