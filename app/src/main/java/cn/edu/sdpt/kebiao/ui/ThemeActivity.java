package cn.edu.sdpt.kebiao.ui;

import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.HeaderTint;
import cn.edu.sdpt.kebiao.core.Palette;
import cn.edu.sdpt.kebiao.core.Skin;
import cn.edu.sdpt.kebiao.core.SkinTable;

/**
 * 配色方案选择页。
 *
 * <h3>两部分</h3>
 * <ul>
 *   <li><b>自己调一个</b> —— 36 档色相（步进 10°）× 3 档深浅 = 108 套，配一块实时预览。
 *       拖色相条时预览立刻跟着变，挑到满意的点「用这个」。</li>
 *   <li><b>精选 18 套</b> —— 每张一个缩小的首页，点开即预览。</li>
 * </ul>
 *
 * <h3>为什么自定义不是「随便填 hex」</h3>
 * Android 的 ThemeOverlay 必须编译期存在，运行时没法往主题里塞颜色值。要真正支持
 * 任意 hex 只剩「遍历 View 改色」一条路 —— 本项目已论证不可行（30 个 layout、
 * 280 处引用、Drawable 共享实例、recreate 后回旧色）。所以做成 36×3 的网格：
 * 色相步进 10° 时相邻两套并排都难分辨，手感上是连续的，而代价只是 108 个 style。
 *
 * <h3>交互：预览 / 用这个</h3>
 * 「预览」立刻把整套配色套到 App 上（{@link Skin#beginPreview} + {@code recreate()}），
 * 不写磁盘 —— 退出 App 就恢复。「用这个」落盘（{@link Skin#commitPreview}）。
 * 预览态可以带出本页（见 {@link #finish()}），主界面底部有提示条随时可保存或退出。
 *
 * <h3>为什么卡片不用 RecyclerView</h3>
 * 只有 18 项，且每项里要挂两行文字 + 一枚按钮 + 一块自绘预览。RecyclerView 的复用
 * 反而要写一堆 {@code onBindViewHolder} 里的重置逻辑（预览色块、按钮文案、选中勾
 * 三处都得按 position 重置，漏一个就会出现「滚过去的卡显示上一张的颜色」）。
 * 直接往 LinearLayout 里 addView，一次性构建，没有复用就没有复用 bug。
 */
public class ThemeActivity extends AppCompatActivity {

    /** 色相网格列数（36 档 = 4 行 x 9 列）。 */
    private static final int COLS = 9;

    private LinearLayout list;
    private android.widget.GridLayout hueRow;
    private LinearLayout depthRow;

    /** 自定义区当前选中的色相档（0..{@link SkinTable#HUES}-1）。 */
    private int hueIdx = 0;
    /** 自定义区当前选中的深浅档（0..{@link SkinTable#DEPTHS}-1）。 */
    private int depthIdx = 0;

    /** 色相条上的 36 个色块，改选中态时要用。 */
    private final View[] hueViews = new View[SkinTable.HUES];
    /** 深浅三个胶囊。 */
    private final TextView[] depthViews = new TextView[SkinTable.DEPTHS];

    // ---- 渐变调色板 ----
    /** 当前在调哪一段（双色时只有 0 和 1）。 */
    /**
     * 正在调哪个色标（0/1/2）。
     *
     * ★ 必须是 static：点「预览效果」会 recreate()，实例字段全部重置。原来它是实例字段，
     * 结果用户在调色标 2 时点预览，重建后自动跳回色标 1，滑块跟着跳到色标 1 的值 ——
     * 看起来就像「刚才调的东西丢了」。它是纯 UI 选择态，不落盘，进程活着就够用。
     */
    private static int pvStop = 0;
    /**
     * 当前色标的三段 HSL；双色时第 3 段不参与，但留着可以切换回去不丢。
     *
     * <p>★ 一进页面就从 {@link Palette} 里读回来（见 {@link #loadPaletteFrom}），
     * 不能只留字段默认值：点「预览效果」会 recreate()，这个 Activity 实例会被整个
     * 换掉，实例字段全丢。之前就是这里没恢复，导致点完预览滑块跳回默认青色，
     * 而顶栏还是刚拖出来的紫色 —— 用户会以为「我调的被吃了」。
     */
    private final float[][] pvColors = new float[][]{
            new float[]{202f, 0.62f, 0.32f},
            new float[]{190f, 0.55f, 0.42f},
            new float[]{176f, 0.50f, 0.30f},
    };
    /** 双色 / 三色。 */
    private int pvMode = Palette.MODE_THREE;
    private final TextView[] pvStopViews = new TextView[3];
    /** 拖动滑块时不要回灌进度，否则手柄会跳（见 onProgressChanged 的 fromUser）。 */
    private boolean pvBinding;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // ★ 本页自己也要换肤：否则进来看预览时，页面本身还是旧配色，
        //   只有退出后才「突然变了」，用户会以为没生效。
        Skin.apply(this);
        setContentView(R.layout.activity_theme);

        Skin.mark(this);
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        list = findViewById(R.id.skinList);
        hueRow = findViewById(R.id.hueRow);
        depthRow = findViewById(R.id.depthRow);
        ((TextView) findViewById(R.id.tvCurated)).setText(
                getString(R.string.skin_curated, SkinTable.CURATED));

        // 进来时如果已经保存的是自定义方案，把选择器停在那一档上 ——
        // 否则用户点进来看到的自定义区永远停在 0°，会以为「我上次选的没了」
        int saved = Skin.current(this);
        if (saved >= SkinTable.CUSTOM_BASE && saved < SkinTable.MAX_ID) {
            int off = saved - SkinTable.CUSTOM_BASE;
            hueIdx = off / SkinTable.DEPTHS;
            depthIdx = off % SkinTable.DEPTHS;
        }

        buildHues();
        buildDepths();
        findViewById(R.id.btnCustomPreview).setOnClickListener(v -> preview(customId()));
        findViewById(R.id.btnCustomApply).setOnClickListener(v -> applyAndFinish(customId()));

        buildCards();
        refreshCustom();

        buildPalette();
        loadPaletteFrom();
        refreshPalette();
    }

    /**
     * 把调色板初值从 {@link Palette} 读回来。
     *
     * <p>活着的实例只调一次（onCreate），但 onCreate 会因 recreate 重跑：点「预览效果」
     * 就是一次 recreate。所以这里读的是 Palette 的「当前有效渐变」（预览优先、其次
     * 已保存、都没有则回落到当前配色方案的三段顶栏色），而不是写死的默认值。
     */
    private void loadPaletteFrom() {
        pvMode = Palette.mode(this);
        float[][] c = Palette.colorsHsl(this);
        for (int i = 0; i < 3; i++) {
            float[] src = c[Math.min(i, c.length - 1)];
            pvColors[i][0] = src[0];
            pvColors[i][1] = src[1];
            pvColors[i][2] = src[2];
        }
        // 双色时第 3 段没有来源，拿第 2 段顶上，免得切回三色时冒出一个陌生颜色
        if (c.length < 3) {
            pvColors[2][0] = pvColors[1][0];
            pvColors[2][1] = pvColors[1][1];
            pvColors[2][2] = pvColors[1][2];
        }
        if (pvStop >= (pvMode == Palette.MODE_TWO ? 2 : 3)) pvStop = 0;
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 预览退出后本页可能还是预览色，比对一次，不一致就重建
        Skin.maybeRefresh(this);
        // 预览态下从别的页面回来，卡片上的「使用中/预览中」标记要刷新
        refreshBadges();
    }

    // ==================================================================
    // 自定义区
    // ==================================================================

    /** 当前自定义档对应的方案 id。 */
    private int customId() {
        return SkinTable.customId(hueIdx, depthIdx);
    }

    /**
     * 铺 36 个色相块。
     *
     * <p>每块直接用那个色相的代表色（标准深浅）填色 —— 色块本身就是「点它会变成
     * 什么样」的答案，比画一排文字标签直观得多。
     *
     * <p>★ 用 GridLayout 4x9 一次铺满，不用横向滚动条：横滚只露出 9 个色块，
     * 用户不会知道右边还有 27 个，会以为「颜色就这么几种」—— 那正好把
     * 「可以多做一些」这个需求做废了。
     */
    private void buildHues() {
        hueRow.removeAllViews();
        hueRow.setColumnCount(COLS);
        for (int i = 0; i < SkinTable.HUES; i++) {
            Skin.Scheme s = Skin.byId(SkinTable.customId(i, 0));

            View v = new View(this);
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = 0;
            lp.height = dp(30);
            lp.columnSpec = GridLayout.spec(i % COLS, 1f);
            lp.rowSpec = GridLayout.spec(i / COLS);
            lp.setMargins(dp(3), dp(3), dp(3), dp(3));
            v.setLayoutParams(lp);
            v.setBackground(oval(s.brand));
            final int idx = i;
            v.setOnClickListener(x -> {
                hueIdx = idx;
                refreshCustom();
            });
            hueRow.addView(v);
            hueViews[i] = v;
        }
    }

    /** 铺三个深浅胶囊。 */
    private void buildDepths() {
        depthRow.removeAllViews();
        for (int i = 0; i < SkinTable.DEPTHS; i++) {
            TextView t = new TextView(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.setMarginStart(dp(8));
            t.setLayoutParams(lp);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(8), 0, dp(8));
            t.setTextSize(13);
            t.setText(SkinTable.DEPTH_NAMES[i]);
            final int id = i;
            t.setOnClickListener(v -> {
                depthIdx = id;
                refreshCustom();
            });
            depthRow.addView(t);
            depthViews[i] = t;
        }
    }

    /**
     * 刷新自定义区：预览块、标题、色相/深浅的选中态。
     *
     * <p>★ 这里刷的是「等着被使用的那套」而不是当前生效的那套 —— 用户拖色相条时
     * 看到的是即将变成什么，不是现状。想立刻套到全 App 就点「预览」。
     */
    private void refreshCustom() {
        Skin.Scheme s = Skin.byId(customId());

        View header = findViewById(R.id.cvHeader);
        header.setBackground(gradient(s.h0, s.h1, s.h2));

        View box = findViewById(R.id.cvBox);
        box.setBackground(roundRect(s.pageBg, dp(12), getColor(R.color.line)));

        View card1 = findViewById(R.id.cvCard1);
        card1.setBackground(roundRect(0xFFFFFFFF, dp(7), getColor(R.color.line)));

        View today = findViewById(R.id.cvToday);
        today.setBackground(roundRect(blend(s.today, 0xFFFFFFFF, 0.80f), dp(5), 0));

        View dot = findViewById(R.id.cvDot);
        dot.setBackground(oval(s.brand));

        TextView name = findViewById(R.id.tvCustomName);
        name.setText(getString(R.string.skin_custom_desc,
                SkinTable.HUE_DEG[hueIdx], SkinTable.DEPTH_NAMES[depthIdx]));

        // 色相选中态。
        // ★ 只描白边不够：卡片底色本来就是白的，浅色色块（黄、粉、浅青）上
        //   白边等于没边，截图里根本看不出选的是哪个。改成双层描边 ——
        //   内圈 2.5dp 白、外圈 1.5dp 深灰，浅色块靠深圈认、深色块靠白圈认。
        // ★ 仍然不改宽高：网格里改尺寸会触发整行重测，选中块会跳。
        for (int i = 0; i < hueViews.length; i++) {
            View v = hueViews[i];
            if (v == null) continue;
            boolean sel = i == hueIdx;
            int color = Skin.byId(SkinTable.customId(i, 0)).brand;
            if (!sel) {
                GradientDrawable gd = new GradientDrawable();
                gd.setShape(GradientDrawable.OVAL);
                gd.setColor(color);
                v.setBackground(gd);
            } else {
                // 外圈：深灰细环（浅色块靠它认），整块范围内不动，往外只留 2dp
                GradientDrawable outer = new GradientDrawable();
                outer.setShape(GradientDrawable.OVAL);
                outer.setColor(0x00000000);
                outer.setStroke(dp(2), 0xFF5A6B75);
                // 内圈：色块本体 + 白边，向内缩 3dp，让外圈露出来
                GradientDrawable inner = new GradientDrawable();
                inner.setShape(GradientDrawable.OVAL);
                inner.setColor(color);
                inner.setStroke(dp(3), 0xFFFFFFFF);
                android.graphics.drawable.LayerDrawable ld =
                        new android.graphics.drawable.LayerDrawable(
                                new android.graphics.drawable.Drawable[]{outer, inner});
                ld.setLayerInset(1, dp(3), dp(3), dp(3), dp(3));
                v.setBackground(ld);
            }
        }

        // ★「用这个」是这一页唯一的主操作，必须是品牌色实底 + 白字。
        //   之前它套的是 bg_skin_pill（白底），在白色卡片上等于没背景 ——
        //   截图里两个按钮一个浅灰一个纯白，「用这个」反而比「预览」更不显眼，
        //   主次颠倒。底色跟着用户当前挑的色相走，本身也是一次预览。
        TextView apply = findViewById(R.id.btnCustomApply);
        apply.setBackground(roundRect(s.brand, dp(14), 0));

        // 深浅选中态
        for (int i = 0; i < depthViews.length; i++) {
            TextView t = depthViews[i];
            if (t == null) continue;
            boolean sel = i == depthIdx;
            t.setTextColor(sel ? 0xFFFFFFFF : getColor(R.color.text_main));
            t.setBackground(roundRect(sel ? s.brand : 0xFFF0F4F6, dp(14), 0));
            t.setTypeface(null, sel ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);
        }
    }

    // ==================================================================
    // 渐变调色板
    // ==================================================================

    /**
     * 铺渐变调色板：双色/三色切换 + 三个色标 + 三个滑块 + 三个动作。
     *
     * <p>为什么色标要能单独选：一条渐变有三个端点，用户想改「左边那个深色」
     * 而不是「整条变亮」。所以滑块调的是「当前选中的那一段」，点另一个色标
     * 就切过去调它 —— 这和 PS 里的渐变编辑器是同一个心智模型。
     */
    private void buildPalette() {
        pvStopViews[0] = findViewById(R.id.pvStop0);
        pvStopViews[1] = findViewById(R.id.pvStop1);
        pvStopViews[2] = findViewById(R.id.pvStop2);
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            pvStopViews[i].setOnClickListener(v -> {
                pvStop = idx;
                refreshPalette();
            });
        }

        findViewById(R.id.btnModeTwo).setOnClickListener(v -> {
            if (pvMode == Palette.MODE_TWO) return;
            pvMode = Palette.MODE_TWO;
            // 从三色切双色时把选中的第 3 段并到第 2 段上，
            // 免得切回来时那一段还停在很久以前调的颜色
            if (pvStop > 1) pvStop = 1;
            refreshPalette();
        });
        findViewById(R.id.btnModeThree).setOnClickListener(v -> {
            if (pvMode == Palette.MODE_THREE) return;
            pvMode = Palette.MODE_THREE;
            refreshPalette();
        });

        SeekBar hue = findViewById(R.id.sbHue);
        SeekBar sat = findViewById(R.id.sbSat);
        SeekBar light = findViewById(R.id.sbLight);
        hue.setMax(360);
        sat.setMax(100);
        light.setMax(100);

        SeekBar.OnSeekBarChangeListener l = new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                // ★ 只认 fromUser：refreshPalette 里会把滑块进度回灌成当前色标的值，
                //   那会再触发一次 onProgressChanged，如果不判就会把颜色写成自己。
                if (!fromUser || pvBinding) return;
                float[] c = pvColors[Math.min(pvStop, pvColors.length - 1)];
                if (bar.getId() == R.id.sbHue) c[0] = progress;
                else if (bar.getId() == R.id.sbSat) c[1] = progress / 100f;
                else c[2] = progress / 100f;
                refreshPalette();
            }

            @Override public void onStartTrackingTouch(SeekBar bar) { }

            @Override public void onStopTrackingTouch(SeekBar bar) { }
        };
        hue.setOnSeekBarChangeListener(l);
        sat.setOnSeekBarChangeListener(l);
        light.setOnSeekBarChangeListener(l);

        findViewById(R.id.btnPalettePreview).setOnClickListener(v -> {
            Palette.preview(pvMode, active());
            // 本页自己也要跟着变（Skin.apply 在 onCreate 里读 Palette.effective），
            // 同时 HeaderTint 会把本页顶栏也刷成这条渐变
            recreate();
        });

        findViewById(R.id.btnPaletteApply).setOnClickListener(v -> {
            Palette.preview(pvMode, active());
            boolean changed = Palette.commit(this);
            toast(getString(R.string.palette_applied));
            if (changed) {
                recreate();
            } else {
                finish();
            }
        });

        findViewById(R.id.btnPaletteReset).setOnClickListener(v -> {
            boolean had = Palette.saved(this) || Palette.previewing();
            Palette.endPreview();
            Palette.clear(this);
            if (!had) {
                toast(getString(R.string.palette_reset_done));
                return;
            }
            toast(getString(R.string.palette_reset_done));
            recreate();
        });
    }

    /** 当前参与的三段（双色时只取前两段）。 */
    private float[][] active() {
        if (pvMode == Palette.MODE_TWO) {
            return new float[][]{ Palette.copy(pvColors[0]), Palette.copy(pvColors[1]) };
        }
        return Palette.copy(pvColors);
    }

    /** 重画预览条、色标块、滑块位置与数值。 */
    private void refreshPalette() {
        int n = pvMode == Palette.MODE_TWO ? 2 : 3;

        // ---- 渐变大条：方向与真实顶栏一致（BL_TR，见 HeaderTint.build 的注释）----
        int[] stops;
        if (n == 2) {
            stops = new int[]{ Palette.hsl(pvColors[0]), Palette.hsl(pvColors[1]) };
        } else {
            stops = new int[]{ Palette.hsl(pvColors[0]), Palette.hsl(pvColors[1]),
                    Palette.hsl(pvColors[2]) };
        }
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.BL_TR, stops);
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(12));
        findViewById(R.id.pvGrad).setBackground(g);

        // ---- 三个色标块 ----
        for (int i = 0; i < 3; i++) {
            TextView t = pvStopViews[i];
            if (t == null) continue;
            boolean used = i < n;
            boolean sel = used && i == pvStop;
            t.setVisibility(used ? View.VISIBLE : View.INVISIBLE);
            if (!used) continue;
            t.setText(getString(R.string.palette_stop, i + 1));
            // 浅色块上白字看不见、深色块上黑字看不见 → 按明度自动挑字色
            float l = pvColors[i][2];
            t.setTextColor(l > 0.62f ? 0xFF1B2A32 : 0xFFFFFFFF);
            GradientDrawable gd = new GradientDrawable();
            gd.setShape(GradientDrawable.RECTANGLE);
            gd.setColor(Palette.hsl(pvColors[i]));
            gd.setCornerRadius(dp(9));
            if (sel) gd.setStroke(dpF(2.5f), 0xFF5A6B75);
            t.setBackground(gd);
            t.setTypeface(null, sel ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);
        }

        // ---- 滑块回到当前色标的值 ----
        // ★ pvBinding 挡住回灌触发的 onProgressChanged，否则拖动时颜色会被自己覆盖
        float[] c = pvColors[Math.min(pvStop, n - 1)];
        pvBinding = true;
        ((SeekBar) findViewById(R.id.sbHue)).setProgress(Math.round(c[0]) % 361);
        ((SeekBar) findViewById(R.id.sbSat)).setProgress(Math.round(c[1] * 100));
        ((SeekBar) findViewById(R.id.sbLight)).setProgress(Math.round(c[2] * 100));
        pvBinding = false;

        ((TextView) findViewById(R.id.tvHueVal)).setText(
                getString(R.string.palette_hue_val, Math.round(c[0]) % 360));
        ((TextView) findViewById(R.id.tvSatVal)).setText(
                getString(R.string.palette_pct_val, Math.round(c[1] * 100)));
        ((TextView) findViewById(R.id.tvLightVal)).setText(
                getString(R.string.palette_pct_val, Math.round(c[2] * 100)));

        // ---- 标题行：告诉用户现在调的是哪一段 ----
        ((TextView) findViewById(R.id.tvPaletteNow)).setText(
                getString(R.string.palette_mode_now,
                        getString(n == 2 ? R.string.palette_mode_two
                                : R.string.palette_mode_three),
                        Math.min(pvStop, n - 1) + 1));

        // ---- 双色/三色胶囊选中态 ----
        styleMode(findViewById(R.id.btnModeTwo), pvMode == Palette.MODE_TWO);
        styleMode(findViewById(R.id.btnModeThree), pvMode == Palette.MODE_THREE);

        // ---- 「用这个渐变」跟着当前选中的色标上色（主操作必须最显眼）----
        TextView apply = findViewById(R.id.btnPaletteApply);
        apply.setBackground(roundRect(Palette.average(active()), dp(14), 0));
    }

    private void styleMode(View v, boolean sel) {
        Skin.Scheme s = Skin.scheme(this);
        v.setBackground(roundRect(sel ? s.brand : 0xFFF0F4F6, dp(14), 0));
        ((TextView) v).setTextColor(sel ? 0xFFFFFFFF : getColor(R.color.text_main));
        ((TextView) v).setTypeface(null, sel ? android.graphics.Typeface.BOLD
                : android.graphics.Typeface.NORMAL);
    }

    // ==================================================================
    // 精选区
    // ==================================================================

    private void buildCards() {
        list.removeAllViews();
        LayoutInflater inf = LayoutInflater.from(this);
        // ★ 只列精选（id 0..CURATED-1）。自定义那 108 套不铺卡 ——
        //   它们在上面的选择器里，一屏铺 108 张只会让人放弃挑选。
        for (int i = 0; i < SkinTable.CURATED; i++) {
            final int id = i;
            final Skin.Scheme s = Skin.SCHEMES[i];

            View card = inf.inflate(R.layout.item_skin, list, false);

            // ---- 预览色块 ----
            View header = card.findViewById(R.id.pvHeader);
            header.setBackground(gradient(s.h0, s.h1, s.h2));

            View box = card.findViewById(R.id.pvBox);
            box.setBackground(roundRect(s.pageBg, dp(12), getColor(R.color.line)));

            View card1 = card.findViewById(R.id.pvCard1);
            card1.setBackground(roundRect(0xFFFFFFFF, dp(7), getColor(R.color.line)));

            View today = card.findViewById(R.id.pvToday);
            today.setBackground(roundRect(blend(s.today, 0xFFFFFFFF, 0.80f), dp(5), 0));

            View dot = card.findViewById(R.id.pvDot);
            dot.setBackground(oval(s.brand));

            // ---- 文案 ----
            ((TextView) card.findViewById(R.id.tvName)).setText(s.name);
            ((TextView) card.findViewById(R.id.tvDesc)).setText(s.desc);

            // ---- 按钮 ----
            TextView pick = card.findViewById(R.id.tvPick);
            pick.setOnClickListener(v -> applyAndFinish(id));

            // 整张卡点一下也是预览（大目标比小按钮好点，手粗的人不用瞄准）
            card.setOnClickListener(v -> preview(id));

            list.addView(card);
        }
        refreshBadges();
        updateHeader();
    }

    /**
     * 刷新每张卡的按钮文案与配色。
     *
     * <p>三态：使用中（实心主色 + 「使用中」）/ 预览中（实心 + 「用这个」）/
     * 其它（浅底 + 「预览」）。预览中那张的按钮变成「用这个」，等于把
     * 「看好了就确认」这一步放在用户视线正落的地方。
     *
     * <p>★ 用 {@code Scheme#id} 比对而不是下标：精选 id 与下标一致，但自定义
     * 方案 id 从 100 起，混在一起用下标比会错位。
     */
    private void refreshBadges() {
        if (list == null) return;
        int saved = Skin.current(this);
        int preview = Skin.previewId();

        for (int i = 0; i < list.getChildCount(); i++) {
            View card = list.getChildAt(i);
            TextView pick = card.findViewById(R.id.tvPick);
            Skin.Scheme s = Skin.SCHEMES[i];

            boolean isSaved = s.id == saved;
            boolean isPreview = s.id == preview;

            if (isSaved && !isPreview) {
                pick.setText(R.string.skin_in_use);
                pick.setBackground(roundRect(s.brand, dp(16), 0));
                pick.setTextColor(0xFFFFFFFF);
                pick.setOnClickListener(null);
                pick.setClickable(false);
                // 预览态下，没在预览的那几张不显示「使用中」，
                // 免得用户以为两套都在生效
            } else if (isPreview) {
                pick.setText(R.string.skin_apply);
                pick.setBackground(roundRect(s.brand, dp(16), 0));
                pick.setTextColor(0xFFFFFFFF);
                pick.setClickable(true);
                final int id = s.id;
                pick.setOnClickListener(v -> applyAndFinish(id));
            } else {
                pick.setText(R.string.skin_preview);
                pick.setBackground(roundRect(0xFFF0F4F6, dp(16), 0));
                pick.setTextColor(getColor(R.color.text_muted));
                pick.setClickable(true);
                final int id = s.id;
                pick.setOnClickListener(v -> preview(id));
            }
        }
    }

    /** 顶栏右侧提示：现在到底是「已保存的那套」还是「预览中的那套」。 */
    private void updateHeader() {
        TextView tv = findViewById(R.id.tvCurrent);
        int preview = Skin.previewId();
        if (preview >= 0) {
            tv.setText(getString(R.string.skin_previewing, Skin.byId(preview).name));
        } else {
            tv.setText(Skin.scheme(this).name);
        }
    }

    // ==================================================================
    // 两个动作
    // ==================================================================

    /** 预览：只进内存，然后重建本页看效果。 */
    private void preview(int id) {
        Skin.beginPreview(this, id);
        // recreate 会让 onCreate 重新跑一遍，Skin.apply 读到新的预览 id。
        // 不用手动遍历 View 改色 —— 那才是难维护的做法，见 Skin 类注释。
        recreate();
    }

    /** 确认：落盘并结束预览。 */
    private void applyAndFinish(int id) {
        Skin.beginPreview(this, id);        // 先让预览指向它，commit 才知道要存哪个
        boolean changed = Skin.commitPreview(this);
        toast(getString(R.string.skin_applied, Skin.byId(id).name));
        // 保存后整页重建一次，让本页也立刻变成新配色；
        // 主界面在 onResume 时会自己重建（见 MainActivity），不用这里操心。
        if (changed) {
            recreate();
        } else {
            finish();
        }
    }

    @Override
    public void finish() {
        // ★ 退出本页时**不**丢掉预览态。
        //
        // 用户的原话是「可以做个预览效果再决定更换」—— 他想确认的是
        // 「我的课表配这个颜色好不好看」，而不是「这个配色页配这个颜色好不好看」。
        // 所以预览必须能跟着他走出这一页：返回设置、回首页、翻更多功能页，
        // 整条路径都应该是新配色。
        //
        // 那怎么保证不会「偷偷保存」：预览态只在 static 里，进程一结束就没了；
        // 而且主界面底部会立刻出现一条提示条（MainActivity.refreshPreviewBar），
        // 上面写着正在预览哪套、带「保存」和「退出」两个按钮 —— 用户随时知道
        // 自己在预览态，也随时能一拍两散。
        super.finish();
    }

    // ==================================================================
    // 绘制辅助
    // ==================================================================

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    /** 小数 dp 的版本（描边宽度常见 1.5 / 2.5）。 */
    private int dpF(float v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private GradientDrawable roundRect(int color, int radius, int stroke) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(color);
        gd.setCornerRadius(radius);
        if (stroke != 0) gd.setStroke(dp(1), stroke);
        return gd;
    }

    private GradientDrawable oval(int color) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(color);
        return gd;
    }

    private GradientDrawable gradient(int c0, int c1, int c2) {
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{c0, c1, c2});
        gd.setShape(GradientDrawable.RECTANGLE);
        // 只圆上面两角：预览顶栏贴着卡片顶部，下面两角是直的
        gd.setCornerRadii(new float[]{dp(12), dp(12), dp(12), dp(12), 0, 0, 0, 0});
        return gd;
    }

    /** 把 c 按比例混向 white，用来做「今日高亮底色」这种极浅的填充。 */
    private static int blend(int c, int white, float ratio) {
        int r = Math.round(((c >> 16) & 0xFF) * (1 - ratio) + ((white >> 16) & 0xFF) * ratio);
        int g = Math.round(((c >> 8) & 0xFF) * (1 - ratio) + ((white >> 8) & 0xFF) * ratio);
        int b = Math.round((c & 0xFF) * (1 - ratio) + (white & 0xFF) * ratio);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private void toast(String m) {
        android.widget.Toast.makeText(this, m, android.widget.Toast.LENGTH_SHORT).show();
    }
}
