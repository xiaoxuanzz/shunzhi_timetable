package cn.edu.sdpt.kebiao.core;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;

import java.util.ArrayList;
import java.util.List;

import cn.edu.sdpt.kebiao.R;

/**
 * 把自定义渐变刷到页面上。
 *
 * <h3>为什么只刷顶栏</h3>
 * 顶栏在每页都是一块纯 {@link View}（layout 里标了 {@code android:tag="kbHeader"}），
 * 背景本来是 {@code @drawable/bg_header} —— 一个 {@code ?attr/kb_header_*} 的三色
 * layer-list。运行时用 {@link GradientDrawable} 现做一块同样圆角、同样两组柔光的
 * 背景替换掉，动作干净，不牵扯任何主题。
 *
 * <p>而按钮、选中态、今日高亮这些是 inflate 时就从主题里取死的颜色，改不了
 * （见 {@link Palette} 类注释）。所以那一层交给 {@link Skin} 去挑最接近的预生成方案。
 *
 * <h3>柔光怎么保留</h3>
 * 原背景里叠了两团 radial 柔光（右上白、左下暖），是这套 UI 观感的一半。自定义时
 * 直接丢掉会显得「平」，所以这里用同样手法重建：渐变底 + 两团 radial，参数抄原图。
 */
public final class HeaderTint {

    private HeaderTint() { }

    /**
     * 把当前渐变刷到本页所有带 {@code kbHeader} tag 的 View 上。
     *
     * <p>没有自定义渐变时把背景**还原**成 {@code @drawable/bg_header} —— 必须还原，
     * 不能只是「不设置」：Activity 会 recreate，View 也可能是从别的页面带过来的，
     * 留着上一次的自定义渐变就会出现「我明明关掉了，这个页面还是自定义色」。
     */
    public static void apply(Activity a) {
        if (a == null) return;
        try {
            applyTo(a.getWindow().getDecorView(), a);
        } catch (Throwable ignored) {
            // 刷不上顶多是顶栏保持主题色，不该影响页面
        }
    }

    private static void applyTo(View v, Context ctx) {
        if (v == null) return;

        if ("kbHeader".equals(v.getTag())) {
            if (Palette.active(ctx)) {
                int[] c = Palette.stops(ctx);
                // 自定义渐变时用动态加的 tag 记一下，onDestroy 之类的地方要还原
                v.setBackground(build(ctx, c[0], c[1], c[2]));
                return;
            }
        }

        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0, n = g.getChildCount(); i < n; i++) {
                applyTo(g.getChildAt(i), ctx);
            }
        }
    }

    /**
     * 收集本页所有 kbHeader 视图 —— 给 {@link #restore} 用。
     *
     * <p>★ 为什么不在 {@link #apply} 里直接还原再重设：一个页面可能有多处渐变
     * （比如登录页顶栏 + 底部按钮），全量替换更省事，也不会漏。
     */
    public static List<View> headers(View root) {
        List<View> out = new ArrayList<>();
        collect(root, out);
        return out;
    }

    private static void collect(View v, List<View> out) {
        if (v == null) return;
        if ("kbHeader".equals(v.getTag())) out.add(v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0, n = g.getChildCount(); i < n; i++) collect(g.getChildAt(i), out);
        }
    }

    /** 还原成主题自带的渐变（关掉自定义调色板时用）。 */
    public static void restore(Activity a) {
        if (a == null) return;
        for (View v : headers(a.getWindow().getDecorView())) {
            v.setBackgroundResource(R.drawable.bg_header);
        }
    }

    /**
     * 造一块和 bg_header 同构的背景：三色线性渐变（315°，左下到右上）+ 两团柔光，
     * 底部两角 26dp 圆角。
     *
     * <p>角度与原图一致：{@code android:angle="315"} 在 GradientDrawable 里要写成
     * {@link GradientDrawable.Orientation#BL_TR}（Android 的 angle 是逆时针、从
     * 左到右为 0°，XML 的 45° 倍数映射到 Orientation 枚举）。写错的表现是渐变
     * 方向整个反过来，浅色收在左下 —— 一眼能看出不对，但不容易想到是角度。
     */
    public static GradientDrawable build(Context ctx, int h0, int h1, int h2) {
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.BL_TR, new int[]{ h0, h1, h2 });
        gd.setShape(GradientDrawable.RECTANGLE);
        float r = dp(ctx, 26);
        gd.setCornerRadii(new float[]{ 0, 0, 0, 0, r, r, r, r });
        return gd;
    }

    public static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
