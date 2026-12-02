package cn.edu.sdpt.kebiao.ui;

import android.content.Context;

import cn.edu.sdpt.kebiao.R;

/**
 * "关于与帮助"弹窗：数据来源、常见问题、隐私与安全说明。
 *
 * <p>★ 开源版（2026-12）裁剪说明：本文件原来还包含一个"连点标题 5 次进入
 * 开发者模式、输口令解锁调试面板"的彩蛋。开源版把开发者模式整个移除了，
 * 连带这里的连点判定、口令校验弹窗、取消激活确认一起删掉 ——
 * 口令材料（PBKDF2 盐 + 派生值）留在公开仓库里等于把口令公开，
 * 而它后面挂着的是热水器控制这类不应随仓库分发的功能。
 *
 * <p>现在这个弹窗只做一件事：把"数据从哪来、提醒怎么发、令牌怎么存"讲清楚。
 * 外观走 {@link KbDialog} 自绘卡片，与全 App 其它弹窗一致。
 */
public final class AboutDialog {

    private AboutDialog() {}

    public static void show(Context ctx) {
        String body =
                "数据来源\n"
                + "课程、教师、教室信息全部来自学校移动教务（ydjw.sdpt.edu.cn），"
                + "登录走学校统一认证（authserver.sdpt.edu.cn），本应用不存储、不上传任何课程数据到第三方。\n\n"
                + "为什么不用天天登录\n"
                + "课表令牌本身约 4 小时就过期，但应用保存了统一认证的会话凭据（加密存在本机），"
                + "过期前会自动换新的令牌，你不需要做任何操作。只有改密码、或在别处强制下线时才需要重新登录。\n\n"
                + "提醒是怎么发出的\n"
                + "上课前 1 小时由系统闹钟触发通知，不依赖应用是否打开、进程是否存活；"
                + "重启手机、修改系统时间后会自动重排。课表提前加密缓存在本机，断网也能正常提醒。\n\n"
                + "令牌安全\n"
                + "· 令牌用 Android Keystore 里的硬件级密钥（AES-256-GCM）加密，密钥不可导出，"
                + "拆包、拷贝数据文件都拿不到明文\n"
                + "· 访问学校接口时锁定证书指纹，Charles / mitmproxy 等抓包工具无法中间人截取\n"
                + "· 不写日志、不做备份与云迁移、不申请任何与功能无关的权限\n\n"
                + "关于开源\n"
                + "本项目以 MIT 协议开源，源码见「关于」页里的开源代码卡片。"
                + "开源版不含开发者调试模式、宿舍热水器控制与活动签到签退。\n\n"
                + "常见问题\n"
                + "· 收不到提醒：先看「上课提醒」页里的权限提示，通知权限和精确闹钟权限都要开\n"
                + "· 课表不对：下拉刷新或点右上角重新拉取；相邻两周课程相同是正常现象"
                + "（学校接口按区间返回周次）\n"
                + "· 提示需要重新登录：会话已被学校作废，重新登录一次即可恢复";

        KbDialog.create(ctx)
                .icon(R.drawable.ic_help)
                .title(ctx.getString(R.string.about_dlg_title))
                .sub(ctx.getString(R.string.about_dlg_sub))
                .body(body)
                .primary(ctx.getString(R.string.ok), null)
                .show();
    }
}
