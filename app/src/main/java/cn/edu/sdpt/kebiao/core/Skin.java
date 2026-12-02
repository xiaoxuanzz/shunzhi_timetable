package cn.edu.sdpt.kebiao.core;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.os.Build;
import android.view.View;

import cn.edu.sdpt.kebiao.R;

/**
 * 配色方案（Skin）。
 *
 * <h3>为什么是 ThemeOverlay 而不是「遍历所有 View 改颜色」</h3>
 * 这个 App 有 30 个 layout、36 个 drawable、46 处 Java 取色。逐个 View 设色意味着
 * 每加一个新界面就要记得再改一处，漏掉的症状是「换了配色，但某个页面还是旧色」。
 * 走主题的话，layout/drawable 里的 {@code ?attr/kb_brand} 会在 inflate 时自动解析成
 * 当前主题的值 —— 只要 Activity 在 {@code setContentView} 之前叠一层 overlay 就够了。
 *
 * <h3>为什么必须在 setContentView 之前</h3>
 * View 在 inflate 的那一刻就把 attr 解析成具体颜色存进自己的字段了（背景 drawable
 * 同理）。之后再换主题，已经画出来的东西不会跟着变，只有重建 View 才会。
 * 所以 {@link #apply(Activity)} 的正确调用位置是 {@code onCreate} 的第一行。
 *
 * <h3>静态色与主题色的分工</h3>
 * 参与换肤的只有「品牌色系」14 个（见 res/values/attrs.xml）。bg / card / line /
 * text_main / text_muted 这些中性色**故意不换** —— 它们的职责是保证正文可读性，
 * 跟着品牌色漂移只会让对比度失控（试过把 text_muted 也做成品牌色衍生，浅色方案下
 * 灰字直接掉到 2.8:1）。
 */
public final class Skin {

    /** 配色存在这里。用独立文件而不是塞进 kb_vault，避免和加密凭据混在一起。 */
    private static final String PREF = "kb_skin";
    private static final String KEY = "skin_id";

    private Skin() { }

    // ==================================================================
    // 方案表
    // ==================================================================

    /**
     * 一套配色的元信息。
     *
     * <p>★ {@code overlay} 里的颜色是给选择页画预览卡用的，必须和
     * res/values/themes_skin.xml 里 ThemeOverlay.Kebiao.SkinN 的值**逐字一致**。
     * 两边对不上时的症状是「预览卡是这个颜色，点应用后变另一个」，肉眼很难发现
     * 是哪里错位 —— 所以改色要改两处。
     */
    public static final class Scheme {
        public final int id;
        public final String name;
        public final String desc;
        /** 顶栏渐变左 / 中 / 右 */
        public final int h0, h1, h2;
        /** 主色（按钮、选中态） */
        public final int brand;
        /** 卡片底色（预览卡里画成一小块「页面底色」） */
        public final int pageBg;
        /** 今天高亮色 */
        public final int today;

        Scheme(int id, String name, String desc,
               int h0, int h1, int h2, int brand, int pageBg, int today) {
            this.id = id;
            this.name = name;
            this.desc = desc;
            this.h0 = h0;
            this.h1 = h1;
            this.h2 = h2;
            this.brand = brand;
            this.pageBg = pageBg;
            this.today = today;
        }
    }

    /**
     * 全部方案（先 18 套精选，再 108 套自定义网格），由 {@link SkinTable} 生成。
     *
     * <p>★ 注意：<b>数组下标不等于 id</b>。精选 id 是 0..17 与下标一致，自定义 id 从
     * 100 起跳（中间留空洞，将来加精选不用挤掉自定义）。要按 id 拿方案请用
     * {@link #byId(int)}，不要写 {@code SCHEMES[id]}。
     */
    public static final Scheme[] SCHEMES = SkinTable.ALL;

    /**
     * id -> 数组下标。找不到返回 -1。
     *
     * <p>两段式：{@code [0, CURATED)} 直接是下标；{@code [CUSTOM_BASE, MAX_ID)} 减掉
     * 偏移再加精选套数。中间那段空洞是故意留的，落在空洞里的 id 一律当脏数据。
     */
    public static int indexOf(int id) {
        if (id >= 0 && id < SkinTable.CURATED) return id;
        if (id >= SkinTable.CUSTOM_BASE && id < SkinTable.MAX_ID) {
            return SkinTable.CURATED + (id - SkinTable.CUSTOM_BASE);
        }
        return -1;
    }

    /** 按 id 取方案。id 非法时回出厂配色（读 prefs 拿到脏值时兜底）。 */
    public static Scheme byId(int id) {
        int i = indexOf(id);
        return SCHEMES[i < 0 ? 0 : i];
    }

    // ==================================================================
    // 读写
    // ==================================================================

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /** 当前选中的方案 id。越界或没存过（新装、从 1.11.11 之前升上来）一律回 0。 */
    public static int current(Context ctx) {
        int id = prefs(ctx).getInt(KEY, 0);
        if (indexOf(id) < 0) return 0;
        return id;
    }

    public static Scheme scheme(Context ctx) {
        return byId(current(ctx));
    }

    /** 保存。调用方负责重建界面（recreate）才会看到效果。 */
    public static void set(Context ctx, int id) {
        if (indexOf(id) < 0) return;
        prefs(ctx).edit().putInt(KEY, id).apply();
    }

    // ==================================================================
    // 预览态（只在内存里，不落盘）
    // ==================================================================

    /**
     * 正在预览的方案下标，-1 表示没有在预览。
     *
     * <p>★ 为什么放在 static 而不是 prefs：预览是「试穿」，用户没点确认就不该
     * 留下任何痕迹 —— 放 prefs 的话，用户在预览态下杀掉 App，下次启动就变成
     * 那套预览色了，等于偷偷保存。
     *
     * <p>为什么是 static 而不是只传一个参数：换肤发生在每个 Activity 的
     * onCreate 里（{@link #apply}），要让它「整个 App 都在预览」，只能挂在一个
     * 全局可读的地方。静态字段活到进程结束，正好是预览该有的生命周期。
     */
    private static int previewId = -1;

    /** 开始预览。调用方随后 recreate() 就能看到本页换色。 */
    public static void beginPreview(Context ctx, int id) {
        if (indexOf(id) < 0) return;
        previewId = id;
    }

    /** 结束预览，恢复成已保存的配色。 */
    public static void endPreview() {
        previewId = -1;
    }

    public static boolean previewing() {
        return previewId >= 0;
    }

    /** 正在预览的方案下标；没有预览时返回 -1。 */
    public static int previewId() {
        return previewId;
    }

    /**
     * 真正生效的方案 id（预览优先）。{@link #apply} 用的就是这个。
     *
     * <p>★ 第三层：自定义渐变（{@link Palette}）在生效时，会覆盖前两层 ——
     * 在 126 档预生成里挑「和那条渐变最接近」的一套。理由见 {@code Palette} 的
     * 类注释：渐变本身只有顶栏能任意画，其余控件只能靠这套近似。
     */
    public static int effective(Context ctx) {
        if (indexOf(previewId) >= 0) return previewId;
        int near = Palette.nearestSkinId(ctx);
        if (near >= 0) return near;
        return current(ctx);
    }

    /**
     * 确认预览：把预览中的方案落盘并结束预览。
     *
     * @return 是否真的换了（原来就是这套则返回 false，调用方可以不 recreate）
     */
    public static boolean commitPreview(Context ctx) {
        if (previewId < 0) return false;
        boolean changed = previewId != current(ctx);
        set(ctx, previewId);
        previewId = -1;
        return changed;
    }

    // ==================================================================
    // 应用
    // ==================================================================

    /**
     * 给 Activity 叠上当前配色。
     *
     * <p>★ 必须在 {@code setContentView} <b>之前</b>调用，理由见类注释。
     * 所有 Activity 的 onCreate 第一句（super 之后）都应该是这个。
     *
     * <p>用 {@code getTheme().applyStyle(...)} 而不是 {@code setTheme(...)}：
     * setTheme 会整份替换主题，把 AndroidManifest 里给这个 Activity 配的
     * 主题（比如 HostActivity 的透明主题）一起干掉。
     */
    public static void apply(Activity a) {
        int id = effective(a);
        if (id == 0) return;              // 出厂配色就是 Theme.Kebiao 的默认值，不用叠
        int overlay = SkinTable.overlayOf(id);
        if (overlay == 0) return;         // 表里没有这套（理论上不会发生）
        try {
            a.getTheme().applyStyle(overlay, true);
        } catch (Throwable ignored) {
            // 叠主题失败不该让整个页面起不来 —— 顶多显示成出厂配色
        }
    }

    /**
     * 本页这次是用哪套配色画出来的 —— 记在 decorView 的 tag 上。
     *
     * <p>用 tag 而不是给每个 Activity 加字段：13 个 Activity 各加一个 int 字段
     * 意味着 13 处样板代码，以后新加页面又会忘。tag 是 View 自带的口袋，
     * 不需要任何声明。
     */
    private static final int TAG_APPLIED = 0x7f0f0001;

    /**
     * 本页画的时候用的「配色指纹」= {@code skinId + "|" + 渐变指纹}。
     *
     * <p>★ 光比 skinId 不够：用户可能只把自定义渐变的明度从 40% 拖到 42%，
     * 落在同一套预生成配色里（id 没变），但顶栏必须重画。所以指纹要带上
     * {@link Palette#sig}。
     */
    private static String fingerprint(Context ctx) {
        return effective(ctx) + "|" + Palette.sig(ctx);
    }

    /**
     * 每帧判断「本页画的时候用的配色」和「当前该用的配色」是否还一致，
     * 不一致就 recreate 一次。
     *
     * <p>★ 这是「预览退出后自动恢复」的关键。用户在配色页预览了 B 套，
     * 然后按返回键回到主界面 —— 主界面还是拿 A 套画的，不会自己变红变绿。
     * 在 onResume 里比对一次，才发现「该用 A 了，但我是按 B 画的」，于是重建。
     *
     * <p>为什么不靠在配色页里显式通知前一个页面：Activity 之间没有可靠的
     * 「上一个页面是谁」的概念（可能来自通知、可能来自多任务切换），
     * 而且配色页可能被系统回收后又重建。让每个页面自己比对是最稳的。
     */
    public static void maybeRefresh(Activity a) {
        if (a == null || a.isFinishing()) return;
        String want = fingerprint(a);
        Object was = a.getWindow().getDecorView().getTag(TAG_APPLIED);
        if (was instanceof String && !want.equals(was)) {
            // 先记上新值再 recreate，否则重建后 onResume 又比出不一致 → 无限重建
            a.getWindow().getDecorView().setTag(TAG_APPLIED, want);
            try {
                a.recreate();
            } catch (Throwable ignored) { }
        }
    }

    /** 在 {@link #apply} 之后调用，登记「本页是按哪套画的」。 */
    public static void mark(Activity a) {
        if (a == null) return;
        try {
            a.getWindow().getDecorView().setTag(TAG_APPLIED, fingerprint(a));
        } catch (Throwable ignored) { }
        // ★ 顺带把自定义渐变刷到顶栏。
        //
        // 放在 mark 里而不是每个 Activity 各写一行，是因为 mark 已经在全部 14 个
        // Activity 的 setContentView 之后被调用 —— 也就是「这一页已经画完了」的
        // 那个时刻，正好是唯一能安全拿到 decorView 并把 kbHeader 找出来的时机。
        // 两件事本来就要一起做：记指纹（决定下次要不要 recreate）与把渐变套上去。
        HeaderTint.apply(a);
    }

    // ==================================================================
    // 取色
    // ==================================================================

    /**
     * 从当前主题里取 attr 颜色，替代 {@code getColor(R.color.brand)}。
     *
     * <p>Java 侧不能直接写 {@code ?attr/kb_brand}（那是 XML 语法），只能这样取。
     * 取不到时退回 {@code fallback} —— 传 {@code R.color.brand} 之类的静态资源即可。
     */
    public static int c(Context ctx, int attr, int fallback) {
        if (ctx == null) return fallback;
        try {
            android.util.TypedValue tv = new android.util.TypedValue();
            if (ctx.getTheme().resolveAttribute(attr, tv, true)) {
                if (tv.type >= android.util.TypedValue.TYPE_FIRST_COLOR_INT
                        && tv.type <= android.util.TypedValue.TYPE_LAST_COLOR_INT) {
                    return tv.data;
                }
                if (tv.resourceId != 0) {
                    return ctx.getResources().getColor(tv.resourceId, ctx.getTheme());
                }
            }
        } catch (Throwable ignored) { }
        return fallback;
    }

    /** 简写：品牌主色。 */
    public static int brand(Context ctx) {
        return c(ctx, R.attr.kb_brand, ctx.getResources().getColor(R.color.brand, ctx.getTheme()));
    }

    public static int brandDark(Context ctx) {
        return c(ctx, R.attr.kb_brand_dark, ctx.getResources().getColor(R.color.brand_dark, ctx.getTheme()));
    }

    public static int brandSoft(Context ctx) {
        return c(ctx, R.attr.kb_brand_soft, ctx.getResources().getColor(R.color.brand_soft, ctx.getTheme()));
    }

    public static int todayBg(Context ctx) {
        return c(ctx, R.attr.kb_today_bg, ctx.getResources().getColor(R.color.today_bg, ctx.getTheme()));
    }

    public static int todayText(Context ctx) {
        return c(ctx, R.attr.kb_today_text, ctx.getResources().getColor(R.color.today_text, ctx.getTheme()));
    }

    public static int headerEnd(Context ctx) {
        return c(ctx, R.attr.kb_header_end, ctx.getResources().getColor(R.color.header_end, ctx.getTheme()));
    }

    // ==================================================================
    // 小工具
    // ==================================================================

    /**
     * 给 SwipeRefreshLayout 上色。
     *
     * <p>★ 不能用 {@code setColorSchemeResources(R.color.brand)} —— 那个方法的参数是
     * <b>资源 id</b>，它内部会按「当前主题」解析一次；我们换的是 <b>attr</b>，
     * 解析 R.color.brand 得到的是静态值（永远是晴空书影），所以下拉圈不会跟着变色。
     * 必须走 {@code setColorSchemeColors(int)} 直接给颜色值。
     */
    public static void tintRefresh(androidx.swiperefreshlayout.widget.SwipeRefreshLayout v, Context ctx) {
        if (v == null) return;
        try {
            v.setColorSchemeColors(brand(ctx));
        } catch (Throwable ignored) { }
    }

    /** 给需要 ColorStateList 的控件（CheckBox / Switch 之类）生成单色态表。 */
    public static ColorStateList stateList(Context ctx) {
        int c = brand(ctx);
        return new ColorStateList(
                new int[][]{
                        new int[]{android.R.attr.state_checked},
                        new int[]{android.R.attr.state_enabled},
                        new int[]{},
                },
                new int[]{c, c, 0xFFB0BEC5});
    }

    /** 状态栏跟着顶栏走。个别页面顶栏是纯白时不要调这个。 */
    public static void statusBar(Activity a) {
        if (Build.VERSION.SDK_INT < 21) return;
        try {
            a.getWindow().setStatusBarColor(c(a, R.attr.kb_header_start,
                    a.getResources().getColor(R.color.header_start, a.getTheme())));
        } catch (Throwable ignored) { }
    }

    /**
     * 备份用：把当前配色画成一个 1px 的 View，避免 ProGuard 把 SCHEMES 裁掉。
     * （R8 会删掉「只被反射/只被常量引用」的字段，SCHEMES 是 public static 且被
     *  Java 直接引用，理论上安全；这个方法留着是为了万一。）
     */
    static View touch(Context ctx) {
        View v = new View(ctx);
        v.setBackgroundColor(scheme(ctx).brand);
        return v;
    }
}
