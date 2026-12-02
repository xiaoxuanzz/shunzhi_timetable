package cn.edu.sdpt.kebiao.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.text.TextPaint;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.BigPeriod;
import cn.edu.sdpt.kebiao.core.Course;
import cn.edu.sdpt.kebiao.core.Schedule;
import cn.edu.sdpt.kebiao.core.Skin;

/**
 * 课表网格：Canvas 直接绘制，不建几百个子 View。
 *
 * 排布方式（按你给的参考图）：
 *   · **行单位是"大节"**，不是小节 —— 贵校一大节含 2 小节共 90 分钟，
 *     一行才放得下"课程名 + 课室 + 老师"三行信息，不会像 12 行小节那样挤。
 *   · 左侧栏显示：大节序号、"大节"、小节号（01,02）、起止时间。
 *   · 表头显示"周一 / 12"两行；今天那一列用实心蓝胶囊高亮，整列淡色底。
 *   · 课块：顶部课程名（最多 2 行），底部 📍课室 + 👤老师，左侧一条本课颜色。
 *   · 同一天时间重叠的课自动横向分栏。
 *
 * 性能（对应"不能卡顿、切换丝滑"）：
 *   · setData 只整理轻量数据；几何与文字折行在 onDraw 按真实宽度算，
 *     切周次 = 换数据 + invalidate()，一帧完成。
 *   · 画笔/颜色全在构造里建好，onDraw 内基本零分配（RectF 复用）。
 *   · 折行结果按宽度缓存，宽度没变不重复测量。
 */
public class ScheduleGridView extends View {

    public interface OnCourseClick {
        void onClick(Course course, int day, int week);
    }

    private static final float HEAD_H = 46f;      // dp
    private static final float ROW_H = 100f;      // dp  大节行高
    private static final float SIDE_W = 44f;      // dp  左侧栏宽
    /**
     * 星期列最小宽。取小值让 6 列在普通手机（~393dp）上刚好铺满、
     * 不需要横向滚动 —— 参考图就是这种"整周全见"的排法。
     * 393dp 屏实测：可用宽 393-44-3*7=328，328/6≈54.7dp > 40dp，稳过；
     * 320dp 窄屏：minW = 44 + 6*40 + 7*3 = 305 < 320，仍不触发横向滚动。
     * 更窄的屏才会退化为横向滚动，不至于把内容压没。
     */
    private static final float COL_MIN = 40f;     // dp
    private static final float GAP = 3f;          // dp

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint headDay = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint headDate = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint sideIdx = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint sideLabel = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint sideSub = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint courseName = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint courseMeta = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path pinPath = new Path();
    private final RectF r = new RectF();
    private final RectF r2 = new RectF();

    private final float density;
    private final int colorText, colorMuted, colorLine, colorBrand,
            colorTodayBg, colorTodayText, colorCard, colorWhite;

    private Schedule data;
    private int week = 1;
    private int todayDow = -1;
    private OnCourseClick listener;

    /**
     * 实际画几列。默认 6 列（周一~周六）—— 7 列挤在手机上每列只剩 40dp，
     * 课名被压成「应用数…」；而周六是贵校最常见的调课/补课日，必须看得见，
     * 所以固定画到周六。周日继续不画：绝大多数周次没课，真排了课时会在
     * weekMeta 里提示「周日另有 N 门（已收起）」，数据完整、只是不占这一列。
     *
     * ★ 课程数据一条都不删：收起只影响"画几列"，不影响 data.courses。
     * ★ 这个初值必须与 computeShownDays 的返回值一致 —— setData 之前
     *   （首帧 onMeasure / 恢复态）就按它算列宽与最小宽度，两边不一致会让
     *   第一帧的宽度和之后的真实布局差一整列，视觉上就是"进来先挤一下再弹开"。
     */
    private int shownDays = 6;

    /** 按下点，用来判定"这是点击还是滑动" */
    private float downX, downY;
    private final int touchSlop;
    /** 当前被按住的课块（画一层淡蓝作为点击反馈） */
    private Block pressed;

    private final List<Block> blocks = new ArrayList<>();

    private static final class Block {
        Course course;
        int day;
        int rowStart, rowEnd;          // 大节行区间（0 基，闭区间）
        int lane, lanes;
        int bgColor, borderColor, textColor;
        boolean offWeek;
        final List<String> nameLines = new ArrayList<>();
        /** 上次折行用的可用宽度与允许行数，任一变了才重折 */
        float wrappedAt = -1f;
        int wrappedLines = -1;
        String room = "", teacher = "";
        final RectF rect = new RectF();
    }

    public ScheduleGridView(Context ctx) {
        this(ctx, null);
    }

    /**
     * XML inflate 走 (Context, AttributeSet) 这个构造 ——
     * 只写单参构造会在 setContentView 时抛 NoSuchMethodException 直接崩掉整页。
     */
    public ScheduleGridView(Context ctx, AttributeSet attrs) {
        this(ctx, attrs, 0);
    }

    public ScheduleGridView(Context ctx, AttributeSet attrs, int defStyleAttr) {
        super(ctx, attrs, defStyleAttr);
        density = ctx.getResources().getDisplayMetrics().density;

        colorText = ctx.getColor(R.color.text_main);
        colorMuted = ctx.getColor(R.color.text_muted);
        colorLine = ctx.getColor(R.color.line);
        colorBrand = Skin.brand(ctx);
        colorTodayBg = Skin.todayBg(ctx);
        colorTodayText = Skin.todayText(ctx);
        colorCard = ctx.getColor(R.color.card);
        colorWhite = 0xFFFFFFFF;

        headDay.setTextSize(sp(12.5f));
        headDay.setFakeBoldText(true);
        headDay.setTextAlign(Paint.Align.CENTER);

        headDate.setTextSize(sp(11));
        headDate.setTextAlign(Paint.Align.CENTER);

        sideIdx.setTextSize(sp(14));
        sideIdx.setColor(colorText);
        sideIdx.setFakeBoldText(true);
        sideIdx.setTextAlign(Paint.Align.CENTER);

        sideLabel.setTextSize(sp(8.5f));
        sideLabel.setColor(colorMuted);
        sideLabel.setTextAlign(Paint.Align.CENTER);

        sideSub.setTextSize(sp(8.5f));
        sideSub.setColor(colorMuted);
        sideSub.setTextAlign(Paint.Align.CENTER);

        courseName.setTextSize(sp(11.5f));
        courseName.setFakeBoldText(true);

        courseMeta.setTextSize(sp(9.5f));

        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(0.8f));
        stroke.setColor(colorLine);

        touchSlop = android.view.ViewConfiguration.get(ctx).getScaledTouchSlop();

        /*
         * ★ 必须把自己标成"可点击"。
         *
         * View.onTouchEvent() 对 ACTION_DOWN 的返回值是：
         *   可点击/长按/上下文点击 → true，否则 **false**。
         * 这里是个纯 Canvas 自绘 View，没有 setOnClickListener，
         * 于是 DOWN 返回 false → 父容器不再把后续事件派发进来 →
         * onTouchEvent 永远等不到 ACTION_UP → 点课程块毫无反应
         * （列表视图的卡片自带 clickable，所以那边是好的）。
         */
        setClickable(true);
        setFocusable(true);

        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    private float dp(float v) { return v * density; }
    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v,
                getResources().getDisplayMetrics());
    }

    public void setListener(OnCourseClick l) { listener = l; }

    /** 换数据：只整理轻量结构，几何与折行留给 onDraw */
    public void setData(Schedule sc, int w, int todayDow) {
        data = sc;
        week = w;
        this.todayDow = todayDow;
        shownDays = computeShownDays(sc, w);
        rebuildBlocks();
        requestLayout();
        invalidate();
    }

    /**
     * 这一周要画几列：固定 6 列（周一到周六）。
     *
     * ★ 2026-12 改：原来是 5 列（周一~周五），周六被整列藏掉。
     *   贵校周六经常排调课/补课（「周六补周一的课」那种周次），藏起来的那一列
     *   会让用户以为课表漏课 —— 用户明确要求把周六加回来。
     *   周日仍然不画：周末两天里它几乎没有课，留着只是白占一列宽度把工作日压窄。
     *
     * ★ 周日真排了课也**不**会丢：只影响列数，data.courses 里一条都没删，
     *   周日那一门会在 weekMeta 里以「周日另有 N 门（已收起）」提示出来。
     */
    static int computeShownDays(Schedule sc, int w) {
        // ★ 这里刻意不看 sc / w：列数是**布局决策**（由屏宽与产品要求定），
        //   不该跟着某一周有没有课抖动 —— 否则翻到"周六有课"的周次时整张表
        //   突然从 5 列变 6 列，列宽跳一档，看起来就是"翻页时表格抽了一下"。
        //   参数保留是为了将来真要按数据自适应时不必改调用方。
        return 6;
    }

    /** 当前显示到星期几（6 = 周一到周六），外面切星期 tab 时对齐用 */
    public int shownDays() { return shownDays; }

    private int rowCount() {
        return data == null ? 1 : Math.max(1, data.bigRowCount());
    }

    /** 列宽：屏宽够就平铺满，不够按最小宽让外层横向滚 */
    private float colWidth() {
        int n = Math.max(1, shownDays);
        int w = getWidth() > 0 ? getWidth() : (int) (dp(SIDE_W) + n * dp(COL_MIN) + (n + 1) * dp(GAP));
        return Math.max(dp(COL_MIN), (w - dp(SIDE_W) - dp(GAP) * (n + 1)) / (float) n);
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int rows = rowCount();
        int n = Math.max(1, shownDays);
        int minW = (int) (dp(SIDE_W) + n * dp(COL_MIN) + dp(GAP) * (n + 1));
        int wantW = Math.max(minW, MeasureSpec.getSize(wSpec));
        int wantH = (int) (dp(HEAD_H) + rows * (dp(ROW_H) + dp(GAP)) + dp(GAP) + dp(8));
        setMeasuredDimension(resolveSize(wantW, wSpec), wantH);
    }

    private void rebuildBlocks() {
        blocks.clear();
        if (data == null) return;
        int rows = rowCount();
        // ★ 防御：列数只应落在 1..7（周一~周日），周次只应落在 1..40。
        //   这两个值都来自外部（Activity 的 week / setData 的 w），一旦因为恢复态
        //   或翻页越界传进来 0 / 负数 / 超大值，下面 coursesFor(d, week) 会一路把
        //   越界参数带进 Schedule 的周次比较，算出的行区间再被 clamp 成同一行，
        //   多门课挤进同一 lane，rectOf 里 (colW-(lanes-1)*gap)/lanes 可能算出
        //   0 或负宽度（除以 0 得 NaN/Infinity），最终在 onDraw 的 canvas 里崩。
        //   这里先把两个值夹到合法区间再往下算。
        final int cols = Math.max(1, Math.min(7, shownDays));
        final int wk = Math.max(1, Math.min(40, week));

        for (int d = 1; d <= cols; d++) {
            List<Course> list = data.coursesFor(d, wk);
            if (list == null || list.isEmpty()) continue;

            // 先算每门课占的大节行区间
            int n = list.size();
            int[] rs = new int[n], re = new int[n];
            for (int i = 0; i < n; i++) {
                Course c0 = list.get(i);
                if (c0 == null) { rs[i] = 0; re[i] = 0; continue; }
                // ★ 原来这里是 `int[] rg = data.bigRowsOf(list.get(i));` 之后直接 rg[0]/rg[1]。
                //   Schedule.bigRowsOf 目前恒返回长度 2 的数组，但这是"当前实现"的约定，
                //   不是接口契约：只要哪天它为了省对象返回 null、或返回长度不足，
                //   这两个下标就是 ArrayIndexOutOfBounds / NPE —— 而且只在"这门课的大节
                //   映射不到"的特定课程上触发，正好是用户说的"概率性"。
                int[] rg = data.bigRowsOf(c0);
                int r0 = (rg != null && rg.length > 0) ? rg[0] : 0;
                int r1 = (rg != null && rg.length > 1) ? rg[1] : r0;
                rs[i] = Math.max(0, Math.min(rows - 1, r0));
                re[i] = Math.max(rs[i], Math.min(rows - 1, r1));
            }

            // 贪心分栏：给每门课找第一个时间不冲突的栏
            List<int[]> laneRanges = new ArrayList<>();
            int[] laneOf = new int[n];
            for (int i = 0; i < n; i++) {
                int lane = 0;
                while (lane < laneRanges.size()) {
                    int[] rg = laneRanges.get(lane);
                    if (re[i] < rg[0] || rs[i] > rg[1]) break;
                    lane++;
                }
                if (lane == laneRanges.size()) laneRanges.add(new int[]{rs[i], re[i]});
                else {
                    laneRanges.get(lane)[0] = Math.min(laneRanges.get(lane)[0], rs[i]);
                    laneRanges.get(lane)[1] = Math.max(laneRanges.get(lane)[1], re[i]);
                }
                laneOf[i] = lane;
            }

            for (int i = 0; i < n; i++) {
                Course c = list.get(i);
                if (c == null) continue;      // 脏条目跳过：宁少画一块，也不让整页崩
                Block b = new Block();
                b.course = c;
                b.day = d;
                b.rowStart = rs[i];
                b.rowEnd = re[i];
                b.lane = laneOf[i];
                // 分母只算"和这节课时间上真重叠"的栏数，
                // 否则独占全天的课会被别人之间的重叠压成半宽。
                int overlap = 1;
                for (int li = 0; li < laneRanges.size(); li++) {
                    if (li == laneOf[i]) continue;
                    int[] rg = laneRanges.get(li);
                    if (!(b.rowEnd < rg[0] || b.rowStart > rg[1])) overlap++;
                }
                b.lanes = Math.max(1, overlap);
                b.offWeek = !c.inWeek(wk);

                // ★ 网格也统一去掉按课程名散列的彩色块：用品牌色作左侧强调边框，
                //   卡片底用极淡的 brand_soft，翻周不再"彩虹乱跳"。
                int base = colorBrand;
                b.borderColor = base;
                b.bgColor = b.offWeek ? withAlpha(colorLine, 0.5f) : mix(base, 0xFFFFFFFF, 0.9f);
                b.textColor = b.offWeek ? colorMuted : colorText;
                b.room = c.room == null ? "" : c.room;
                b.teacher = c.teacher == null ? "" : c.teacher;
                blocks.add(b);
            }
        }
    }

    private void rectOf(Block b, float colW, float headH, float rowH, float gap, float sideW) {
        float left = sideW + gap + (b.day - 1) * (colW + gap);
        // ★ 原来这里是 `float laneW = (colW - (b.lanes - 1) * dp(2)) / b.lanes;`。
        //   两个会崩的输入：
        //   ① b.lanes == 0 —— 分栏数来自 rebuildBlocks 里数出来的 overlap，
        //      一旦被算成 0（数据结构异常、或将来改了分栏算法）这里就是整数/浮点
        //      除零，laneW = Infinity 或 NaN，接着 rect.set(...) 拿到 NaN，
        //      在 canvas.drawRoundRect 里抛 IllegalArgumentException（矩形不合法）；
        //   ② (b.lanes - 1) * dp(2) 大于 colW —— laneW 变负数，矩形左右颠倒，
        //      同样在 drawRoundRect 里被判非法。
        //   现在把 lanes 夹到 >= 1，并保证 laneW 至少 1dp，几何永远合法。
        final int lanes = Math.max(1, b.lanes);
        float laneW = (colW - (lanes - 1) * dp(2)) / lanes;
        if (!(laneW > 0f)) laneW = Math.max(1f, colW / lanes);   // 同时挡住 NaN
        b.rect.set(left + b.lane * (laneW + dp(2)),
                headH + gap + b.rowStart * (rowH + gap),
                left + b.lane * (laneW + dp(2)) + laneW,
                headH + gap + (b.rowEnd + 1) * (rowH + gap) - gap);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (data == null) return;
        int rows = rowCount();
        float colW = colWidth();
        float headH = dp(HEAD_H);
        float rowH = dp(ROW_H);
        float gap = dp(GAP);
        float sideW = dp(SIDE_W);
        float radius = dp(9);

        fill.setColor(colorCard);
        canvas.drawRect(0, 0, getWidth(), getHeight(), fill);

        // ---- 表头：星期 + 日期，今天用实心胶囊 ----
        String[] names = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};
        // ★ 原来直接 `for (int d = 1; d <= shownDays; d++)` 并用 names[d - 1]。
        //   shownDays 现在恒为 6（computeShownDays 写死），但它是可变的字段：
        //   一旦哪天改成"按屏幕宽度显示 6/7 列"，names 只有 7 项还安全；若再多，
        //   或者被别处写成 0/负数，`names[d - 1]` 就是负下标 / 越界。
        //   这里就地夹到 1..names.length，绘制层不再相信字段的合法性。
        //   ★ 6 落在 1..7 内，所以加回周六这一列不会碰到任何越界分支。
        final int cols = Math.max(1, Math.min(names.length, shownDays));
        for (int d = 1; d <= cols; d++) {
            float left = sideW + gap + (d - 1) * (colW + gap);
            boolean today = d == todayDow;
            r.set(left, dp(2), left + colW, headH - gap);
            if (today) {
                fill.setColor(colorBrand);
                canvas.drawRoundRect(r, dp(13), dp(13), fill);
            }
            float cx = r.centerX();
            String date = data.weekDates.get(d);
            String dayLabel = names[d - 1];
            String dateLabel = date == null ? "" : date.replaceFirst("^0+", "")
                    .replace("/0", "/").replace("/", " ");
            if (dateLabel.isEmpty()) {
                headDay.setColor(today ? colorWhite : colorMuted);
                canvas.drawText(dayLabel, cx, r.centerY()
                        - (headDay.ascent() + headDay.descent()) / 2f, headDay);
            } else {
                headDay.setColor(today ? colorWhite : colorMuted);
                headDate.setColor(today ? colorWhite : colorMuted);
                headDate.setFakeBoldText(today);
                canvas.drawText(dayLabel, cx, r.top + dp(17), headDay);
                canvas.drawText(dateLabel, cx, r.bottom - dp(7), headDate);
                headDate.setFakeBoldText(false);
            }
        }
        // 左上角月份（参考图有这个）
        String mon = monthLabel();
        if (!mon.isEmpty()) {
            headDay.setColor(colorMuted);
            headDay.setTextAlign(Paint.Align.LEFT);
            canvas.drawText(mon, dp(4), headH * 0.55f, headDay);
            headDay.setTextAlign(Paint.Align.CENTER);
        }

        // ---- 底格 + 左侧大节栏 ----
        for (int row = 0; row < rows; row++) {
            float top = headH + gap + row * (rowH + gap);
            // ★ 这里用上面夹过的 cols（= min(names.length, shownDays)），不用裸的 shownDays。
            //   两者在 6 列时完全一致；但一旦字段被写成 0/负数或大于 7，表头与底格
            //   就会画出不同的列数 —— 表头 7 格、底格 8 格，右侧多一条空表格。
            //   统一走 cols，绘制层只有一个列数真值。
            for (int d = 1; d <= cols; d++) {
                float left = sideW + gap + (d - 1) * (colW + gap);
                r.set(left, top, left + colW, top + rowH);
                if (d == todayDow) {
                    fill.setColor(colorTodayBg);
                    canvas.drawRoundRect(r, radius, radius, fill);
                }
                stroke.setColor(colorLine);
                canvas.drawRoundRect(r, radius, radius, stroke);
            }
            // 左侧：序号 / "大节" / 小节号 / 时间
            BigPeriod bp = data.bigPeriodAt(row);
            float cx = sideW / 2f;
            String idx = bp == null ? String.valueOf(row + 1) : String.valueOf(bp.index);
            canvas.drawText(idx, cx, top + dp(22), sideIdx);
            canvas.drawText("大节", cx, top + dp(34), sideLabel);
            String secs = bp == null ? "" : bp.sectionText();
            if (!secs.isEmpty()) canvas.drawText(secs, cx, top + dp(50), sideSub);
            if (bp != null && !bp.start.isEmpty()) {
                canvas.drawText(bp.start, cx, top + dp(66), sideSub);
                if (!bp.end.isEmpty()) canvas.drawText(bp.end, cx, top + dp(79), sideSub);
            }
        }

        // ---- 课块 ----
        for (Block b : blocks) {
            rectOf(b, colW, headH, rowH, gap, sideW);
            fill.setColor(b.bgColor);
            canvas.drawRoundRect(b.rect, radius, radius, fill);

            if (!b.offWeek) {
                stroke.setColor(b.borderColor);
                stroke.setStrokeWidth(dp(3.2f));
                canvas.save();
                r2.set(b.rect.left, b.rect.top, b.rect.left + dp(3.4f), b.rect.bottom);
                canvas.clipRect(r2);
                canvas.drawRoundRect(b.rect, radius, radius, stroke);
                canvas.restore();
                stroke.setStrokeWidth(dp(0.8f));
            }

            float padL = b.rect.left + dp(7);
            float maxW = b.rect.width() - dp(11);
            float bottomLimit = b.rect.bottom - dp(5);

            /*
             * ★ 宽度下限保护（2026-12 加回周六列后新增）。
             *
             * 列从 5 列变 6 列，单列从 ~66dp 收到 ~54dp；同一天再遇上时间重叠
             * （大节互斥的课会横向分 2~3 栏），单栏宽度会掉到：
             *   6 列 @393dp： (54.7-2)/2 ≈ 26dp，maxW ≈ 15dp
             *   6 列 @320dp 且 3 栏： (40-4)/3 = 12dp，maxW = 1dp
             * 这时 maxW 甚至可能 <= 0。两个折行工具虽然都有早退
             * （wrap 在 width<=0 时直接返回、ellipsize 的 while 受 length>1 收敛，
             * 都不会死循环），但「宽度只够半个字」时画出来是压在边框上的一坨，
             * 还会溢出到右边相邻列 —— 视觉噪音比留白更糟。
             * 所以这里定一条硬下限：连 12dp 都不到的课块只画底色和左侧色条，
             * 不画任何文字。宁可空着，也不叠字。
             */
            final boolean textOk = maxW >= dp(12);
            /*
             * 课室/老师那一行是「图标 11dp + 文字」，栏宽连图标加一个省略号都排不下时
             * 整行省掉，把高度还给课程名 —— 比画两个压在边框上的图标有用。
             * 23dp 的来历：图标 11dp + 一个全角汉字 ~11dp + 1dp 余量。
             */
            final boolean metaOk = maxW >= dp(23);

            // 行数按**实际可用高度**算，不写死 2 行：
            // 单大节行能放 3~4 行课程名，跨两大节的课能放更多，
            // 这样"应用数学与数学文化"这种长课名不必被压成"应用…"。
            final float nameLh = dp(14);
            final float metaRoomH = dp(13.5f);
            final float metaTeaH = dp(12.5f);
            float avail = b.rect.height() - dp(6) - dp(5);

            boolean showRoom = metaOk && !b.room.isEmpty();
            boolean showTeacher = metaOk && !b.teacher.isEmpty();
            float metaH = (showRoom ? metaRoomH : 0f) + (showTeacher ? metaTeaH : 0f);

            int lines = (int) Math.floor((avail - metaH) / nameLh);
            if (lines < 1) {                     // meta 挤掉了名字：先让老师让位
                showTeacher = false;
                metaH = showRoom ? metaRoomH : 0f;
                lines = (int) Math.floor((avail - metaH) / nameLh);
            }
            if (lines < 1) {                     // 还不够就退掉课室，名字优先
                showRoom = false;
                metaH = 0f;
                lines = 1;
            }
            lines = Math.min(lines, 4);

            courseName.setColor(b.textColor);
            if (textOk && (b.wrappedAt != maxW || b.wrappedLines != lines)) {
                wrap(b.nameLines, b.course.name, courseName, maxW, lines);
                b.wrappedAt = maxW;
                b.wrappedLines = lines;
            }

            if (textOk) {
                float ty = b.rect.top + dp(15);
                for (String line : b.nameLines) {
                    if (ty > bottomLimit - (showRoom || showTeacher ? dp(12) : 0)) break;
                    canvas.drawText(line, padL, ty, courseName);
                    ty += nameLh;
                }

                // meta 贴底排，视觉上更接近参考图
                float my = bottomLimit;
                if (showTeacher) my -= metaTeaH;
                float roomY = my;
                // ★ ellipsize / 图标的可用宽度也不能是负的：maxW - dp(11) 在窄栏里
                //   会是负数，虽然 ellipsize 靠 length>1 能收敛、不会死循环，
                //   但图标和文字会一左一右挤出课块。统一夹到 >= 0。
                final float metaW = Math.max(0f, maxW - dp(11));
                if (showRoom) {
                    drawPin(canvas, padL, roomY - dp(8.5f), b.offWeek ? colorMuted : b.borderColor);
                    courseMeta.setColor(colorMuted);
                    canvas.drawText(ellipsize(b.room, courseMeta, metaW),
                            padL + dp(11), roomY, courseMeta);
                }
                if (showTeacher) {
                    drawPerson(canvas, padL, roomY + metaTeaH - dp(8.5f),
                            b.offWeek ? colorMuted : b.borderColor);
                    courseMeta.setColor(colorMuted);
                    canvas.drawText(ellipsize(b.teacher, courseMeta, metaW),
                            padL + dp(11), roomY + metaTeaH, courseMeta);
                }
            }

            // 手指按住时的反馈：整块叠一层淡蓝
            if (b == pressed) {
                fill.setColor(0x1A2E86AB);
                canvas.drawRoundRect(b.rect, radius, radius, fill);
            }
        }
    }

    private String monthLabel() {
        String d1 = data == null ? null : data.weekDates.get(1);
        if (d1 == null || d1.length() < 2) return "";
        try {
            int mm = Integer.parseInt(d1.substring(0, d1.indexOf('/')));
            return mm + "月";
        } catch (Exception e) {
            return "";
        }
    }

    /** 小图钉：圆 + 下方尖 */
    private void drawPin(Canvas c, float x, float y, int color) {
        fill.setColor(color);
        float rr = dp(2.6f);
        c.drawCircle(x + rr, y + rr, rr, fill);
        pinPath.reset();
        pinPath.moveTo(x + rr * 0.45f, y + rr * 1.4f);
        pinPath.lineTo(x + rr * 1.55f, y + rr * 1.4f);
        pinPath.lineTo(x + rr, y + rr * 2.6f);
        pinPath.close();
        c.drawPath(pinPath, fill);
    }

    /** 小人：头 + 肩 */
    private void drawPerson(Canvas c, float x, float y, int color) {
        fill.setColor(color);
        float rr = dp(2.2f);
        c.drawCircle(x + rr, y + rr * 0.9f, rr * 0.85f, fill);
        r2.set(x, y + rr * 1.7f, x + rr * 2f, y + rr * 3.1f);
        c.drawArc(r2, 180, 180, true, fill);
    }

    // ------------------------------------------------------------ 命中测试

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                setPressedBlock(findBlock(downX, downY));
                return true;

            case MotionEvent.ACTION_MOVE:
                // 手指划出这一块就取消按下态（父容器要滚动时会给我们 CANCEL）
                if (pressed != null && findBlock(ev.getX(), ev.getY()) != pressed) {
                    setPressedBlock(null);
                }
                return true;

            case MotionEvent.ACTION_UP: {
                Block b = pressed;
                setPressedBlock(null);
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                // 超过触摸阈值的算滑动（滚动由外层父容器接管），不当作点击
                if (dx * dx + dy * dy <= (float) touchSlop * touchSlop
                        && b != null && b.rect.contains(ev.getX(), ev.getY())) {
                    performClick();
                    if (listener != null) listener.onClick(b.course, b.day, week);
                }
                return true;
            }

            case MotionEvent.ACTION_CANCEL:
                setPressedBlock(null);
                return true;

            default:
                // POINTER_DOWN 等：继续持有手势。
                // 父容器（NestedScrollView / HorizontalScrollView）要滚动时会自己
                // 通过 onInterceptTouchEvent 抢走并给我们发 CANCEL，滚动不受影响。
                return true;
        }
    }

    /** 按下态：整块叠一层淡蓝，给手指一个明确反馈 */
    private void setPressedBlock(Block b) {
        if (pressed == b) return;
        pressed = b;
        invalidate();
    }

    /** 命中测试：点到哪个课块 */
    private Block findBlock(float x, float y) {
        float colW = colWidth(), headH = dp(HEAD_H), rowH = dp(ROW_H),
                gap = dp(GAP), sideW = dp(SIDE_W);
        for (int i = blocks.size() - 1; i >= 0; i--) {
            Block b = blocks.get(i);
            rectOf(b, colW, headH, rowH, gap, sideW);
            if (b.rect.contains(x, y)) return b;
        }
        return null;
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    // ------------------------------------------------------------ 工具

    /**
     * 课程颜色。
     * 学校接口一般不给颜色，于是以前所有课块都是同一个蓝色。
     * 这里按**课程名**派生一个稳定颜色（同一门课永远同色），
     * 网格和按天列表共用，一眼就能区分不同课程。
     */
    // 相邻下标尽量是"冷暖交替"的颜色，这样挨着的课一眼就能分开
    static final int[] PALETTE = {
            0xFF2E86AB, 0xFFC97B4A, 0xFF1F6A88, 0xFF2E86AB, 0xFF4AABC6,
            0xFFF0B67F, 0xFF6E9AAB, 0xFF88C4B4, 0xFF6FA8B8, 0xFFB07A54,
    };

    /**
     * 课程 → 颜色。
     *
     * ⚠ 这里以前用 `sc.courses.indexOf(c)`：indexOf 走的是 equals，而 Course 没重写
     * equals，只能靠对象同一性，本身是 O(n)；更糟的是**翻周次时颜色会整片换掉**——
     * 因为每次拉新一周都会 new 一批 Course，位置索引变了，同一门课就换了颜色，
     * 看起来就是"翻页时色块乱闪/变换不及时"。
     *
     * 现在改成按课程名稳定散列：同一门课在任何周、任何刷新下都是同一个颜色，
     * 且 O(1)，不再依赖列表位置。
     */
    static int colorFor(Course c, Schedule sc) {
        if (c == null) return PALETTE[0];
        String hex = c.color == null ? "" : c.color.trim();
        if (!hex.isEmpty()) {
            int v = parseColor(hex, 0);
            if (v != 0) return v;
        }
        return PALETTE[stableIndex(c.name)];
    }

    /** 课程名 → 调色板下标：FNV-1a 散列，跨进程/跨周稳定 */
    private static int stableIndex(String name) {
        if (name == null || name.isEmpty()) return 0;
        int h = 0x811C9DC5;
        for (int i = 0; i < name.length(); i++) {
            h ^= name.charAt(i);
            h *= 0x01000193;
        }
        // ★ 原来这里是 `return Math.abs(h) % PALETTE.length;`
        //   Math.abs(Integer.MIN_VALUE) 的结果仍是 Integer.MIN_VALUE（负数，因为
        //   32 位补码里 -MIN_VALUE 溢出回自身），于是 % 出来的下标是负数，
        //   PALETTE[负数] → ArrayIndexOutOfBoundsException。
        //   只要某门课的名字恰好散列出 MIN_VALUE 就必崩 —— 换句话说，同一份课表
        //   平时没事，遇到特定课名才崩，而且只在网格视图里画到那块时才触发，
        //   这就是"概率性闪退"里最典型的一种。改用无符号取模彻底避开符号问题。
        return (h & Integer.MAX_VALUE) % PALETTE.length;
    }

    static int parseColor(String hex, int fallback) {
        if (hex == null) return fallback;
        String s = hex.trim();
        if (s.isEmpty()) return fallback;
        if (!s.startsWith("#")) s = "#" + s;
        if (s.length() == 4) {
            s = "#" + s.charAt(1) + s.charAt(1) + s.charAt(2) + s.charAt(2) + s.charAt(3) + s.charAt(3);
        }
        try {
            int c = (int) Long.parseLong(s.substring(1), 16);
            return 0xFF000000 | (c & 0x00FFFFFF);
        } catch (Exception e) {
            return fallback;
        }
    }

    static int mix(int a, int b, float ratioOfB) {
        float t = Math.max(0f, Math.min(1f, ratioOfB));
        int rr = (int) ((((a >> 16) & 255) * (1 - t)) + (((b >> 16) & 255) * t));
        int gg = (int) ((((a >> 8) & 255) * (1 - t)) + (((b >> 8) & 255) * t));
        int bb = (int) (((a & 255) * (1 - t)) + ((b & 255) * t));
        return 0xFF000000 | (rr << 16) | (gg << 8) | bb;
    }

    static int withAlpha(int color, float alpha) {
        int a = (int) (255 * Math.max(0f, Math.min(1f, alpha)));
        return (a << 24) | (color & 0x00FFFFFF);
    }

    /** 不能出现在行首的标点（避头尾） */
    private static final String NO_LINE_START = "）】》」』”’，。、；：！？…—）)】";
    /** 不能出现在行尾的标点 */
    private static final String NO_LINE_END = "（【《「『“’([";

    /** 按字符宽度折行，最多 maxLines 行，超出末尾加省略号 */
    static void wrap(List<String> out, String s, TextPaint paint, float width, int maxLines) {
        if (out == null || paint == null) return;
        out.clear();
        if (s == null || s.isEmpty()) return;
        // ★ 原来只判了 s，没有判 maxLines / width：
        //   ① maxLines <= 0 时，下面 `out.size() == maxLines` 在第一次折行时就成立，
        //      会调 truncateLast —— 而那时 out 还是空的，truncateLast 里
        //      out.get(out.size()-1) 直接 IndexOutOfBoundsException；
        //   ② width <= 0（列宽被压成 0、或父容器测量出 0 宽）时每个字符都"放不下"，
        //      也会立刻走同一条早退路径。
        //   折行是纯展示逻辑，参数非法时最差是不画字，绝不该把整页带走。
        if (maxLines <= 0 || !(width > 0f)) return;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (paint.measureText(cur.toString() + ch) > width && cur.length() > 0) {
                // 行首不能是收尾标点：允许它"溢出"一个字宽，挂在上一行末尾
                if (NO_LINE_START.indexOf(ch) >= 0
                        && paint.measureText(cur.toString() + ch)
                            <= width + paint.measureText("文")) {
                    cur.append(ch);
                    i++;
                    out.add(cur.toString());
                    cur.setLength(0);
                    if (out.size() == maxLines) { truncateLast(out, paint, width); return; }
                    continue;
                }
                // 上一行末尾不能是开首标点：把它带下来
                if (out.size() > 0) {
                    String prev = out.get(out.size() - 1);
                    char last = prev.charAt(prev.length() - 1);
                    if (NO_LINE_END.indexOf(last) >= 0) {
                        out.remove(out.size() - 1);
                        cur.insert(0, last);
                        prev = prev.substring(0, prev.length() - 1);
                        out.add(prev);
                    }
                }
                out.add(cur.toString());
                cur.setLength(0);
                if (out.size() == maxLines) { truncateLast(out, paint, width); return; }
            }
            cur.append(ch);
        }
        if (cur.length() > 0) out.add(cur.toString());
    }

    /** 最后一行放不下时截断加省略号 */
    private static void truncateLast(List<String> out, TextPaint paint, float width) {
        // ★ 原来这里第一行就是 `String last = out.get(out.size() - 1);`，没有任何空表判断。
        //   wrap() 的两个早退点（避头尾分支、普通折行分支）在 maxLines<=0 时都会
        //   在 out 还是空的时候调进来 → 下标 -1 越界。上面已在 wrap 入口挡掉 maxLines<=0，
        //   这里再兜一层：万一将来有别的调用方直接调它，也只是少加一个省略号，不会崩。
        if (out == null || out.isEmpty()) return;
        String last = out.get(out.size() - 1);
        out.remove(out.size() - 1);
        if (paint == null) { out.add(last); return; }
        StringBuilder keep = new StringBuilder(last);
        while (keep.length() > 1 && paint.measureText(keep + "…") > width) {
            keep.setLength(keep.length() - 1);
        }
        out.add(keep + "…");
    }

    private static String ellipsize(String s, TextPaint paint, float width) {
        // ★ 原来这里直接 `paint.measureText(s)`：s 为 null 时 TextPaint.measureText
        //   抛 NullPointerException。Block.room / Block.teacher 在 rebuildBlocks 里
        //   已经兜成 ""，但 ellipsize 是 static 工具方法，任何一处忘了兜就是运行期崩溃，
        //   而且只在"那门课没填教室/老师"时才触发 → 又是概率性。这里从入口统一兜住。
        if (s == null) return "";
        if (paint == null) return s;
        if (paint.measureText(s) <= width) return s;
        StringBuilder keep = new StringBuilder(s);
        while (keep.length() > 1 && paint.measureText(keep + "…") > width) {
            keep.setLength(keep.length() - 1);
        }
        return keep + "…";
    }
}
