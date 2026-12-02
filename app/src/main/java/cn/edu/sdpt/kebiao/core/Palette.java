package cn.edu.sdpt.kebiao.core;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 自定义渐变调色板（双色 / 三色，三个滑块调 HSL）。
 *
 * <h3>它和 {@link Skin} 是什么关系</h3>
 * {@code Skin} 管的是一整套「预生成」的配色：18 套精选 + 108 档色相网格。之所以
 * 必须预生成，是因为 Android 的主题在运行时不接受「塞一个颜色值进去」——
 * 想在任意 hex 上换肤，只剩「遍历所有 View 改色」一条路，本项目已论证不可行
 * （30 个 layout、280 处引用、Drawable 共享实例、recreate 后回旧色）。
 *
 * <p>而用户真正想要的是「我自己拖一条渐变出来」。所以这里做分层：
 * <ul>
 *   <li><b>顶栏渐变</b> —— 真正的自定义。顶栏是一块纯 {@code View}，背景可以在
 *       运行时用 {@link android.graphics.drawable.GradientDrawable} 现做现设，
 *       完全不受主题限制。见 {@link HeaderTint}。</li>
 *   <li><b>其余控件（按钮、选中态、今日高亮）</b> —— 不追求任意色，而是在 126 档
 *       预生成里挑「和这条渐变最接近」的那一套叠上去。色相精度 10°、明度三档，
 *       肉眼上已经跟得住。见 {@link #nearestSkinId}。</li>
 * </ul>
 *
 * <p>这个妥协是刻意的：与其承诺「任意色都能全套换」然后到处漏色，不如把「能任意
 * 换的那一层（顶栏）」做到彻底，其余层保证协调且不漏。
 *
 * <h3>为什么存 HSL 而不是直接存 RGB</h3>
 * 调色板是用三个滑块调的（色相 / 饱和 / 明度）。存 HSL 的话，用户下次进来拖动
 * 滑块时手柄正好停在原处；存 RGB 就要反解一次，遇到灰色（饱和 0）时色相是
 * 未定义的，反解出来会跳到 0°，用户会看到「我上次选的绿，进来变成红了」。
 *
 * <h3>预览态</h3>
 * 和 {@link Skin} 一样，预览只在内存里（静态字段），不落盘 —— 用户没点确认就
 * 不该留下痕迹，否则预览后杀进程等于偷偷保存。{@link #commit} 才写 prefs。
 */
public final class Palette {

    private static final String PREF = "kb_palette";

    /** 是否有自定义渐变生效。 */
    private static final String KEY_ON = "on";
    /** 双色还是三色：2 / 3。 */
    private static final String KEY_MODE = "mode";
    /** 三个色标，每色三个 float 打包成一个 int（见 {@link #packHsl}）。 */
    private static final String KEY_C0 = "c0";
    private static final String KEY_C1 = "c1";
    private static final String KEY_C2 = "c2";

    /** 双色 / 三色。 */
    public static final int MODE_TWO = 2;
    public static final int MODE_THREE = 3;

    private Palette() { }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    // ==================================================================
    // 预览态（只在内存里）
    // ==================================================================

    private static boolean pvOn = false;
    private static int pvMode = MODE_THREE;
    private static float[][] pvColors;

    public static boolean previewing() {
        return pvOn;
    }

    /** 开始预览一条渐变。 */
    public static void preview(int mode, float[][] colors) {
        if (colors == null || colors.length < 2) return;
        pvOn = true;
        pvMode = mode == MODE_TWO ? MODE_TWO : MODE_THREE;
        pvColors = copy(colors);
    }

    public static void endPreview() {
        pvOn = false;
        pvColors = null;
    }

    /**
     * 确认预览：落盘并结束预览。
     *
     * @return 是否真的换了（与已存的一致则 false，调用方可以不 recreate）
     */
    public static boolean commit(Context ctx) {
        if (!pvOn || pvColors == null) return false;
        String before = savedSig(ctx);
        set(ctx, pvMode, pvColors);
        String after = savedSig(ctx);
        endPreview();
        return !before.equals(after);
    }

    private static String savedSig(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (!p.getBoolean(KEY_ON, false)) return "";
        return p.getInt(KEY_MODE, 0) + ":" + p.getInt(KEY_C0, 0) + ","
                + p.getInt(KEY_C1, 0) + "," + p.getInt(KEY_C2, 0);
    }

    // ==================================================================
    // 读
    // ==================================================================

    /** 有没有自定义渐变在生效（预览优先）。 */
    public static boolean active(Context ctx) {
        if (pvOn && pvColors != null) return true;
        return prefs(ctx).getBoolean(KEY_ON, false);
    }

    /** 用户在 set() 里存过一条吗（不含预览）。用来决定要不要显示「恢复默认主题色」。 */
    public static boolean saved(Context ctx) {
        return prefs(ctx).getBoolean(KEY_ON, false);
    }

    public static int mode(Context ctx) {
        if (pvOn && pvColors != null) return pvMode;
        int m = prefs(ctx).getInt(KEY_MODE, MODE_THREE);
        return m == MODE_TWO ? MODE_TWO : MODE_THREE;
    }

    /** 用户真正拖出来的那几个色标（双色 2 个 / 三色 3 个）。没启用时给当前 Skin 的三段。 */
    public static float[][] colorsHsl(Context ctx) {
        if (pvOn && pvColors != null) return copy(pvColors);
        SharedPreferences p = prefs(ctx);
        if (!p.getBoolean(KEY_ON, false)) {
            Skin.Scheme s = Skin.scheme(ctx);
            return new float[][]{ toHsl(s.h0), toHsl(s.h1), toHsl(s.h2) };
        }
        float[] c0 = unpackHsl(p.getInt(KEY_C0, 0));
        float[] c1 = unpackHsl(p.getInt(KEY_C1, 0));
        if (p.getInt(KEY_MODE, MODE_THREE) == MODE_TWO) return new float[][]{ c0, c1 };
        return new float[][]{ c0, c1, unpackHsl(p.getInt(KEY_C2, 0)) };
    }

    /**
     * 顶栏真正要画的三段色。
     *
     * <p>双色时中间那个色标由两端插值 —— 顶栏在 GradienDrawable 里两个色标也能画，
     * 但插一刀中间色可以更接近默认那套「三色柔和渐变」的观感，而且切换双色/三色时
     * {@link HeaderTint} 不用改代码。
     */
    public static float[][] stopsHsl(Context ctx) {
        float[][] c = colorsHsl(ctx);
        if (c.length >= 3) return new float[][]{ c[0], c[1], c[2] };
        return new float[][]{ c[0], lerpHsl(c[0], c[1], 0.5f), c[1] };
    }

    /** 顶栏三段色（已解析成 ARGB）。 */
    public static int[] stops(Context ctx) {
        float[][] h = stopsHsl(ctx);
        return new int[]{ hsl(h[0]), hsl(h[1]), hsl(h[2]) };
    }

    /**
     * 渐变指纹，用来判断「这一页画的时候用的渐变」和「现在该用的」是不是同一条。
     *
     * <p>★ 只看 {@link Skin#effective} 的 id 是不够的：用户可能只把明度从 40% 拖到
     * 42%，最近的那套预生成配色没变（id 一样），但顶栏必须重画。
     */
    public static String sig(Context ctx) {
        if (!active(ctx)) return "";
        StringBuilder sb = new StringBuilder();
        for (float[] x : stopsHsl(ctx)) {
            sb.append(Math.round(x[0])).append(',')
              .append(Math.round(x[1] * 100)).append(',')
              .append(Math.round(x[2] * 100)).append(';');
        }
        return sb.toString();
    }

    // ==================================================================
    // 写
    // ==================================================================

    /**
     * 保存一条自定义渐变。
     *
     * @param mode   2 或 3
     * @param colors 长度与 mode 一致的 HSL 数组（色调 0..360、饱和 0..1、明度 0..1）
     */
    public static void set(Context ctx, int mode, float[][] colors) {
        if (colors == null || colors.length < 2) return;
        int m = mode == MODE_TWO ? MODE_TWO : MODE_THREE;
        SharedPreferences.Editor e = prefs(ctx).edit();
        e.putBoolean(KEY_ON, true);
        e.putInt(KEY_MODE, m);
        e.putInt(KEY_C0, packHsl(colors[0]));
        e.putInt(KEY_C1, packHsl(colors[1]));
        e.putInt(KEY_C2, packHsl(colors.length > 2 ? colors[2] : colors[1]));
        e.apply();
    }

    /** 清掉自定义渐变，回到 Skin 方案自带的顶栏色。 */
    public static void clear(Context ctx) {
        prefs(ctx).edit().clear().apply();
    }

    // ==================================================================
    // 和 Skin 的桥
    // ==================================================================

    /**
     * 在 126 档预生成配色里找和当前渐变最接近的一套。
     *
     * <p>取「所有色标的平均色」当目标 —— 单个端点色容易偏：一条从深蓝到浅青的
     * 渐变，按起点找会得到深蓝（按钮全变深蓝，和浅青的顶栏右半边打架），
     * 按平均色找才是这条渐变给人的整体印象。
     *
     * <p>距离用 RGB 加权（人眼对绿最敏感、蓝最不敏感），比转 Lab 简单一个数量级，
     * 而这里只需要「从 126 个里挑最像的」，精度要求没那么高。
     *
     * @return Skin id；没有自定义渐变时返回 -1（调用方走原来的逻辑）
     */
    public static int nearestSkinId(Context ctx) {
        if (!active(ctx)) return -1;
        float[][] c = stopsHsl(ctx);
        int rgb = hsl(c[0]);
        for (int i = 1; i < c.length; i++) rgb = blendRgb(rgb, hsl(c[i]), 1f / (i + 1));
        return nearestSkinId(rgb);
    }

    /** 同上，直接给一个目标色。 */
    public static int nearestSkinId(int rgb) {
        int best = 0;
        long bestD = Long.MAX_VALUE;
        for (Skin.Scheme s : Skin.SCHEMES) {
            long d = distRgb(s.brand, rgb);
            if (d < bestD) {
                bestD = d;
                best = s.id;
            }
        }
        return best;
    }

    private static long distRgb(int a, int b) {
        long dr = ((a >> 16) & 0xFF) - ((b >> 16) & 0xFF);
        long dg = ((a >> 8) & 0xFF) - ((b >> 8) & 0xFF);
        long db = (a & 0xFF) - (b & 0xFF);
        return 3 * dr * dr + 6 * dg * dg + 2 * db * db;
    }

    // ==================================================================
    // 颜色工具
    // ==================================================================

    /** HSL -> ARGB。h 允许任意值（内部取模），s/l 传 0..1。 */
    public static int hsl(float[] c) {
        return hsl(c[0], c[1], c[2]);
    }

    public static int hsl(float hDeg, float s, float l) {
        float h = ((hDeg % 360f) + 360f) % 360f;
        float sat = clamp(s, 0f, 1f);
        float lig = clamp(l, 0f, 1f);

        float c = (1f - Math.abs(2f * lig - 1f)) * sat;
        float x = c * (1f - Math.abs((h / 60f) % 2f - 1f));
        float m = lig - c / 2f;

        float r, g, b;
        if (h < 60)       { r = c; g = x; b = 0; }
        else if (h < 120) { r = x; g = c; b = 0; }
        else if (h < 180) { r = 0; g = c; b = x; }
        else if (h < 240) { r = 0; g = x; b = c; }
        else if (h < 300) { r = x; g = 0; b = c; }
        else              { r = c; g = 0; b = x; }

        int ri = Math.round(clamp(r + m, 0f, 1f) * 255f);
        int gi = Math.round(clamp(g + m, 0f, 1f) * 255f);
        int bi = Math.round(clamp(b + m, 0f, 1f) * 255f);
        return 0xFF000000 | (ri << 16) | (gi << 8) | bi;
    }

    /** ARGB -> HSL。灰色（r=g=b）时色调返回 0 —— 这是 HSL 的固有退化，不是 bug。 */
    public static float[] toHsl(int color) {
        float r = ((color >> 16) & 0xFF) / 255f;
        float g = ((color >> 8) & 0xFF) / 255f;
        float b = (color & 0xFF) / 255f;

        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float l = (max + min) / 2f;
        float h, s;

        if (max - min < 1e-4f) {
            h = 0f;
            s = 0f;
        } else {
            float d = max - min;
            s = l > 0.5f ? d / (2f - max - min) : d / (max + min);
            if (max == r)      h = (g - b) / d + (g < b ? 6f : 0f);
            else if (max == g) h = (b - r) / d + 2f;
            else               h = (r - g) / d + 4f;
            h *= 60f;
        }
        return new float[]{ h, clamp(s, 0f, 1f), clamp(l, 0f, 1f) };
    }

    /** 两个 HSL 之间按比例插值。色调走最短弧（350° 到 10° 是 +20° 而不是 -340°）。 */
    public static float[] lerpHsl(float[] a, float[] b, float t) {
        float dh = ((b[0] - a[0]) % 360f + 540f) % 360f - 180f;
        return new float[]{
                ((a[0] + dh * t) % 360f + 360f) % 360f,
                a[1] + (b[1] - a[1]) * t,
                a[2] + (b[2] - a[2]) * t,
        };
    }

    public static int blendRgb(int a, int b, float t) {
        t = clamp(t, 0f, 1f);
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        int r = Math.round(ar + (br - ar) * t);
        int g = Math.round(ag + (bg - ag) * t);
        int bl = Math.round(ab + (bb - ab) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    /**
     * 把一条渐变摊平成一个颜色（两端点按位置平均）。
     *
     * <p>用途：当某个色标被拿去当「主色」用时（比如色标选择器的小圆点），
     * 单看一个端点会被误当成整条渐变的代表。
     */
    public static int average(float[][] colors) {
        if (colors == null || colors.length == 0) return 0xFF28789C;
        int rgb = hsl(colors[0]);
        for (int i = 1; i < colors.length; i++) rgb = blendRgb(rgb, hsl(colors[i]), 1f / (i + 1));
        return rgb;
    }

    public static float[] copy(float[] c) {
        return new float[]{ c[0], c[1], c[2] };
    }

    public static float[][] copy(float[][] c) {
        float[][] o = new float[c.length][];
        for (int i = 0; i < c.length; i++) o[i] = copy(c[i]);
        return o;
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    // ---- HSL 打包：三个 0..1（色调除以 360）压进一个 int，省三次读写 ----

    private static int packHsl(float[] c) {
        int h = Math.round(clamp(c[0] / 360f, 0f, 1f) * 1023f);
        int s = Math.round(clamp(c[1], 0f, 1f) * 1023f);
        int l = Math.round(clamp(c[2], 0f, 1f) * 1023f);
        return (h << 20) | (s << 10) | l;
    }

    private static float[] unpackHsl(int v) {
        int h = (v >> 20) & 0x3FF;
        int s = (v >> 10) & 0x3FF;
        int l = v & 0x3FF;
        return new float[]{ h / 1023f * 360f, s / 1023f, l / 1023f };
    }
}
