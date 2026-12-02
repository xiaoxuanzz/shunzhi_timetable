package cn.edu.sdpt.kebiao.ui;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;

import cn.edu.sdpt.kebiao.R;

/**
 * 全 App 统一的弹窗构造器 —— 替代 {@code new AlertDialog.Builder(ctx).setTitle(...).setMessage(...)}。
 *
 * <h3>为什么值得单独写一层</h3>
 * 系统 AlertDialog 的问题不是"丑"，而是**结构上就不适合中文界面**：
 * <ul>
 *   <li>标题栏由系统画，各版本高度/字体不一，同一份代码在三台手机上观感差一截；</li>
 *   <li>按钮平铺右对齐，「取消 确定 稍后」分不清主次 —— 中文两字按钮挤在一起尤其糊；</li>
 *   <li>正文是一坨左对齐文字，没有图标与留白层级，用户读不出"现在在等我做决定"。</li>
 * </ul>
 *
 * <h3>这一层的规矩</h3>
 * <ul>
 *   <li><b>竖排按钮</b>，主按钮在上（拇指最省力），次按钮在下；</li>
 *   <li>三种按钮样式固定：{@link #primary}（渐变实心）、{@link #ghost}（白底描边）、
 *       {@link #danger}（红字描边，只给不可逆动作）；</li>
 *   <li>图标、标签、副标题、正文都是可选的，不传就不占位（View 直接 GONE，
 *       不留空档）；</li>
 *   <li>所有颜色走 {@code ?attr/kb_*} 或 res 里的中性色，换肤自动生效。</li>
 * </ul>
 *
 * <h3>典型用法</h3>
 * <pre>
 * // 一个按钮
 * KbDialog.create(ctx)
 *         .tag("开发者")
 *         .icon(R.drawable.ic_settings)
 *         .title("开发者模式已激活")
 *         .sub("本机已解锁，无需再输入密码")
 *         .primary("进入调试面板", v -&gt; startActivity(...))
 *         .show();
 *
 * // 两个按钮（取消在下，确认在上）
 * KbDialog.create(ctx)
 *         .title("取消激活开发者模式？")
 *         .body("取消后，热水控制、签到签退等开发者入口会全部收起。")
 *         .primary("确认取消", v -&gt; disable())
 *         .ghost("先留着", null)
 *         .show();
 * </pre>
 */
public final class KbDialog {

    // ------------------------------------------------------------ 入口

    /** 新建一个弹窗构造器。必须调用 {@link Builder#show()} 才会显示。 */
    public static Builder create(Context ctx) {
        return new Builder(ctx);
    }

    /** 最常用的一种：只有标题 + 一句正文 + 一个「知道了」。 */
    public static void info(Context ctx, @StringRes int title, CharSequence body) {
        Builder b = create(ctx).title(ctx.getString(title));
        if (body != null && body.length() > 0) b.body(body.toString());
        b.primary(ctx.getString(R.string.ok), null).show();
    }

    /** 二次确认，回调只在点了确认时触发。 */
    public static void confirm(Context ctx, CharSequence title, CharSequence body,
                               @StringRes int okText, Runnable onOk) {
        create(ctx)
                .title(title)
                .body(body)
                .primary(ctx.getString(okText), v -> onOk.run())
                .ghost(ctx.getString(R.string.cancel), null)
                .show();
    }

    private KbDialog() { }

    // ------------------------------------------------------------ 构造器

    public static final class Builder {

        private final Context ctx;
        private final View root;

        private final TextView tvTag;
        private final FrameLayout iconBox;
        private final ImageView icon;
        private final TextView tvTitle;
        private final TextView tvSub;
        private final View scroll;
        private final TextView tvBody;
        private final FrameLayout customBox;
        private final LinearLayout buttonBox;

        private boolean cancelable = true;
        private boolean canceledOnTouchOutside = true;

        /**
         * {@link #show()} 之后真正显示的窗口。
         *
         * <p>★ 为什么要存这个引用：按钮是在 show() 之前构造的，而按钮的点击
         * 需要"点了先关窗"。没有它就只能让调用方各自记住返回值再手动 dismiss，
         * 十几处调用点会各自漏一遍 —— 现在统一在这里关。
         */
        private AlertDialog shown;

        Builder(Context ctx) {
            this.ctx = ctx;
            root = LayoutInflater.from(ctx).inflate(R.layout.dialog_kb_common, null, false);
            tvTag = root.findViewById(R.id.kbDialogTag);
            iconBox = root.findViewById(R.id.kbDialogIconBox);
            icon = root.findViewById(R.id.kbDialogIcon);
            tvTitle = root.findViewById(R.id.kbDialogTitle);
            tvSub = root.findViewById(R.id.kbDialogSub);
            scroll = root.findViewById(R.id.kbDialogScroll);
            tvBody = root.findViewById(R.id.kbDialogBody);
            customBox = root.findViewById(R.id.kbDialogCustom);
            buttonBox = root.findViewById(R.id.kbDialogButtonBox);

            // 默认全隐：没设置的部分不占高度，避免"上边空一大块"。
            // 标题始终保留（每个弹窗都有标题），其余按需打开。
            iconBox.setVisibility(View.GONE);
            tvSub.setVisibility(View.GONE);
            scroll.setVisibility(View.GONE);
            customBox.setVisibility(View.GONE);
            tvTitle.setVisibility(View.GONE);
        }

        // ---- 内容 ----

        /** 顶部小徽章文字，例如「强制更新」「开发者」。传 null 或空串则隐藏。 */
        public Builder tag(CharSequence text) {
            if (text == null || text.toString().trim().isEmpty()) {
                tvTag.setVisibility(View.GONE);
            } else {
                tvTag.setText(text);
                tvTag.setVisibility(View.VISIBLE);
            }
            return this;
        }

        /** 圆形图标。传 0 则不显示（标题自动上移，不留空档）。 */
        public Builder icon(@DrawableRes int res) {
            if (res == 0) {
                iconBox.setVisibility(View.GONE);
            } else {
                icon.setImageResource(res);
                iconBox.setVisibility(View.VISIBLE);
            }
            return this;
        }

        /** 图标着色覆盖。默认用 ?attr/kb_brand；危险提示可传 R.color.err。 */
        public Builder iconTint(int color) {
            icon.setImageTintList(android.content.res.ColorStateList.valueOf(color));
            return this;
        }

        public Builder title(CharSequence text) {
            if (text == null || text.length() == 0) {
                tvTitle.setVisibility(View.GONE);
            } else {
                tvTitle.setText(text);
                tvTitle.setVisibility(View.VISIBLE);
            }
            return this;
        }

        /** 标题下面那行小字。 */
        public Builder sub(CharSequence text) {
            if (text == null || text.toString().trim().isEmpty()) {
                tvSub.setVisibility(View.GONE);
            } else {
                tvSub.setText(text);
                tvSub.setVisibility(View.VISIBLE);
            }
            return this;
        }

        /** 正文（可滚动，最高 330dp）。 */
        public Builder body(CharSequence text) {
            if (text == null || text.toString().trim().isEmpty()) {
                scroll.setVisibility(View.GONE);
            } else {
                tvBody.setText(text);
                scroll.setVisibility(View.VISIBLE);
            }
            return this;
        }

        /** 塞一个自定义 View（输入框、开关…）到按钮上方。 */
        public Builder custom(View v) {
            if (v == null) {
                customBox.setVisibility(View.GONE);
                return this;
            }
            customBox.removeAllViews();
            // 已经挂在别的父 View 上就先摘下来，否则 addView 抛 IllegalStateException
            if (v.getParent() instanceof ViewGroup) {
                ((ViewGroup) v.getParent()).removeView(v);
            }
            customBox.addView(v, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            customBox.setVisibility(View.VISIBLE);
            return this;
        }

        // ---- 按钮 ----

        /** 主按钮：品牌渐变实心。同一个弹窗最多给一个，多了会平掉层级。 */
        public Builder primary(CharSequence text, View.OnClickListener click) {
            return button(text, R.drawable.bg_kbdialog_btn_primary,
                    Color.WHITE, true, click, true);
        }

        /**
         * 主按钮，<b>点完不关窗</b>。
         *
         * <p>给"要先校验、校验失败得留在原地提示"的场景用 —— 典型就是
         * 开发者密码：输错了要清空输入框、亮红字、光标回位，窗口必须还在。
         * 如果这里也自动 dismiss，用户每输错一次窗口就没了，得重新连点五下标题。
         *
         * <p>调用方在这种按钮里**必须自己决定何时关窗**（校验通过时调
         * {@code .dismiss()}）。语义上的代价是"这个按钮不帮你收拾现场"，
         * 所以只在这一种场景用，别扩散。
         */
        public Builder primaryKeepOpen(CharSequence text, View.OnClickListener click) {
            return button(text, R.drawable.bg_kbdialog_btn_primary,
                    Color.WHITE, true, click, false);
        }

        /** 次按钮：白底描边、品牌字。 */
        public Builder ghost(CharSequence text, View.OnClickListener click) {
            return button(text, R.drawable.bg_kbdialog_btn_ghost,
                    brandColor(), false, click, true);
        }

        /** 危险按钮：红字浅红底。只给不可逆动作。 */
        public Builder danger(CharSequence text, View.OnClickListener click) {
            return button(text, R.drawable.bg_kbdialog_btn_danger,
                    0xFFDC2626, false, click, true);
        }

        /**
         * @param autoDismiss true = 点完自动关窗（默认语义，对齐系统 AlertDialog 的按钮行为）；
         *                    false = 完全交给回调处理（见 {@link #primaryKeepOpen}）
         */
        private Builder button(CharSequence text, int bgRes, int textColor,
                               boolean bold, View.OnClickListener click, boolean autoDismiss) {
            TextView btn = new TextView(ctx);
            btn.setText(text);
            btn.setTextSize(15f);
            btn.setTextColor(textColor);
            btn.setGravity(android.view.Gravity.CENTER);
            btn.setBackgroundResource(bgRes);
            btn.setClickable(true);
            btn.setFocusable(true);
            if (bold) btn.setTypeface(null, android.graphics.Typeface.BOLD);
            btn.setPadding(0, dp(14), 0, dp(14));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            // 第一个按钮不要上边距，后面的都留 10dp —— 竖排按钮之间的呼吸
            if (buttonBox.getChildCount() > 0) lp.topMargin = dp(10);
            btn.setLayoutParams(lp);

            // ★★ 默认语义：点任何按钮都先 dismiss 再执行回调。
            //
            // 为什么不能"回调为 null 就什么都不做"：旧系统 AlertDialog 的
            // setPositiveButton / setNegativeButton 是**点了自动关窗**的，
            // 所以老代码里 setNegativeButton(text, null) 语义是"取消 —— 只关窗"。
            // 如果这里在 click == null 时静默不关窗，全 App 所有"取消""知道了"
            // 按钮会一起变成死键（用户点了窗口不动，以为卡死）。
            //
            // 反过来，"点了要跳页面"的回调也不该自己再 dismiss —— 统一在这里关，
            // 调用方只关心业务动作。
            //
            // 唯一的例外是 autoDismiss = false（{@link #primaryKeepOpen}），
            // 那种按钮的回调自己负责关窗。
            btn.setOnClickListener(v -> {
                if (autoDismiss) {
                    try {
                        AlertDialog d = shown;
                        if (d != null && d.isShowing()) d.dismiss();
                    } catch (Exception ignored) { }
                }
                if (click != null) click.onClick(v);
            });

            buttonBox.addView(btn);
            return this;
        }

        /** 不响应任何按钮、只用来展示（例如"请先处理完再关"）。 */
        public Builder notCancelable() {
            cancelable = false;
            canceledOnTouchOutside = false;
            return this;
        }

        /** 允许点外部关闭（默认允许）。强制更新那种场景要显式关掉。 */
        public Builder cancelable(boolean on) {
            cancelable = on;
            canceledOnTouchOutside = on;
            return this;
        }

        // ---- 出栈 ----

        public AlertDialog show() {
            // ★ 用 AlertDialog 当壳、把自绘布局塞进 setView：
            //   直接 new Dialog() 要自己处理主题、返回键、dismiss 生命周期；
            //   AlertDialog 已经把那些做对了，我们只换里面的皮。
            //
            //   注意 setCanceledOnTouchOutside 必须在 show() 之后调 ——
            //   它在 show() 内部才把 mWindow 建出来，之前调是空操作（踩过）。
            final AlertDialog dlg = new AlertDialog.Builder(ctx).setView(root).create();
            dlg.setCancelable(cancelable);
            // ★ 先落引用再 show()：按钮点击时要用它 dismiss，而按钮可能在
            //   show() 返回之前就被系统无障碍服务触发（极少见但会发生）。
            shown = dlg;
            dlg.show();

            dlg.setCanceledOnTouchOutside(canceledOnTouchOutside);
            styleWindow(dlg.getWindow());
            // ★ 必须在 show() + styleWindow() 之后：限高依赖实测出来的卡片高度，
            //   而且要在窗口宽度定下来之后才有意义（宽度变了折行行数就变）。
            capBodyHeight();
            return dlg;
        }

        /**
         * 把弹窗背景换成透明、左右留边、高度自适应。
         *
         * <p>★ 不这么做的话，卡片会顶满屏宽、四角圆角被窗口切掉，
         *   看起来像"页面里又长出来一个方块"，而不是浮在上面的卡片。
         *
         * <p>★ 高度：窗口给 WRAP_CONTENT，超长正文的限高在 {@link #capBodyHeight} 里
         *   按实测结果动态压。为什么不用固定高度——两种固定值都在真机上踩过：
         *   <ol>
         *   <li>纯 WRAP_CONTENT：几百字正文（「关于与帮助」）把卡片顶到比屏幕还高，
         *       底部按钮被裁到屏幕外。用户看得到内容、看不到「好」，观感是"弹窗关不掉"。</li>
         *   <li>固定 82% 屏高：一句"已是最新版本"的短弹窗也被撑成整块，
         *       正文下面空一大片，按钮沉底，像页面里挖了个洞。</li>
         *   </ol>
         *   两种都错在"一刀切"。正确做法是让内容自己决定高度，只在真的超出时
         *   才把正文区压到剩余空间 —— 见 {@link #capBodyHeight}。
         */
        private void styleWindow(Window w) {
            if (w == null) return;
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            // 宽度：屏宽减 40dp（两边各 20dp），最宽 400dp
            int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
            int side = dp(20);
            int width = Math.max(dp(240), Math.min(screenW - side * 2, dp(400)));
            w.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
            w.setGravity(android.view.Gravity.CENTER);
        }

        /**
         * 正文区限高：只在"卡片总高超过屏幕可用高度"时，把 ScrollView 压成
         * {@code 剩余高度}，让它内部滚动。短内容完全不动。
         *
         * <p>★ 为什么必须放到 post 里量：这里需要的"其他部分高度"（图标 + 标题 +
         *   副标题 + 按钮区 + 内外边距）只有布局跑完才知道。任何用常量估算的做法
         *   （比如"减掉 320dp"）都会在改字号、加标签、多一个按钮时失准 ——
         *   而失准的方向刚好是"按钮又被挤出屏幕"，等于回到老 bug。
         *
         * <p>★ 只压 ScrollView，不压根布局：根布局仍 wrap_content，
         *   短弹窗不会因为限高而出现空白。
         */
        private void capBodyHeight() {
            if (scroll.getVisibility() != View.VISIBLE) return;

            final int screenH = ctx.getResources().getDisplayMetrics().heightPixels;
            // 上下各留 9% 的呼吸（状态栏 / 导航栏 / 视觉留白）
            final int maxCardH = (int) (screenH * 0.82f);

            root.post(() -> {
                try {
                    int cardH = root.getHeight();
                    if (cardH <= 0 || cardH <= maxCardH) return;   // 没超，什么都不做

                    // 超出多少，就从正文区里扣多少
                    int overflow = cardH - maxCardH;
                    int bodyH = scroll.getHeight();
                    if (bodyH <= 0) return;
                    int newH = Math.max(dp(72), bodyH - overflow);  // 至少留 72dp 能看几行

                    ViewGroup.LayoutParams lp = scroll.getLayoutParams();
                    lp.height = newH;
                    scroll.setLayoutParams(lp);
                } catch (Exception ignored) {
                    // 量不出来就维持原样：顶多按钮被挤，绝不崩
                }
            });
        }

        private int brandColor() {
            return cn.edu.sdpt.kebiao.core.Skin.brand(ctx);
        }

        private int dp(int v) {
            return Math.round(v * ctx.getResources().getDisplayMetrics().density);
        }
    }
}
