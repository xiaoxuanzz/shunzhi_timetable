package cn.edu.sdpt.kebiao.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import org.osmdroid.config.Configuration;
import org.osmdroid.tileprovider.MapTileProviderBasic;
import org.osmdroid.tileprovider.modules.MapTileApproximater;
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase;
import org.osmdroid.util.GeoPoint;
import org.osmdroid.views.MapView;
import org.osmdroid.views.overlay.Marker;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.CampusMap;
import cn.edu.sdpt.kebiao.core.Skin;

/**
 * 校园地图：osmdroid + 高德公开瓦片。
 *
 * 与校园助手同源的数据（assets/campus_markers.json），
 * 支持分类筛选、名称搜索、点标记弹详情、geo: 跳外部导航。
 * 瓦片源可一键切换：矢量图（style=8）/ 卫星图（style=6）。
 */
public class CampusMapActivity extends AppCompatActivity {

    /** 高德矢量瓦片（路网图，校园助手默认样式）。参数是 osmdroid 打包的 tileIndex */
    private static final OnlineTileSourceBase AMAP_VECTOR = new OnlineTileSourceBase(
            "AMAP_VECTOR", 3, 18, 256, "",
            new String[]{"https://webrd01", "https://webrd02", "https://webrd03", "https://webrd04"}) {
        @Override
        public String getTileURLString(long pTileUrlIndex) {
            return getBaseUrl() + ".is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8"
                    + "&x=" + org.osmdroid.util.MapTileIndex.getX(pTileUrlIndex)
                    + "&y=" + org.osmdroid.util.MapTileIndex.getY(pTileUrlIndex)
                    + "&z=" + org.osmdroid.util.MapTileIndex.getZoom(pTileUrlIndex);
        }
    };

    /** 高德卫星瓦片（影像图） */
    private static final OnlineTileSourceBase AMAP_SATELLITE = new OnlineTileSourceBase(
            "AMAP_SATELLITE", 3, 18, 256, "",
            new String[]{"https://webst01", "https://webst02", "https://webst03", "https://webst04"}) {
        @Override
        public String getTileURLString(long pTileUrlIndex) {
            return getBaseUrl() + ".is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=6"
                    + "&x=" + org.osmdroid.util.MapTileIndex.getX(pTileUrlIndex)
                    + "&y=" + org.osmdroid.util.MapTileIndex.getY(pTileUrlIndex)
                    + "&z=" + org.osmdroid.util.MapTileIndex.getZoom(pTileUrlIndex);
        }
    };

    private MapView map;
    private CampusMap.Data data;
    /** 当前分类（0=全部） */
    private int currentCategory = 0;
    private String query = "";
    private boolean satellite = false;
    /** 深链要聚焦的教室串（课程详情"不知道在哪？"传来） */
    private String focusRoom;

    public static final String EXTRA_FOCUS_ROOM = "focus_room";

    private final List<TextView> chipViews = new ArrayList<>();

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // osmdroid：UA 按包名；瓦片缓存放应用外部私有目录
        Configuration.getInstance().setUserAgentValue(getPackageName());
        // 换肤：必须在 setContentView 之前 —— View 在 inflate 时就把
        // ?attr/kb_xxx 解析成具体颜色了，之后再叠主题不会重画。
        Skin.apply(this);
        setContentView(R.layout.activity_campus_map);
        Skin.mark(this);
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnLocate).setOnClickListener(v -> resetCamera());
        findViewById(R.id.btnLayer).setOnClickListener(v -> toggleLayer());

        map = findViewById(R.id.map);
        map.setTileSource(AMAP_VECTOR);
        map.getController().setZoom(CampusMap.INIT_ZOOM);
        map.setMultiTouchControls(true);
        map.setMinZoomLevel(CampusMap.MIN_ZOOM);
        // 上限 20：超过瓦片源 18 级的部分由 osmdroid Approximater 拉伸显示
        map.setMaxZoomLevel(CampusMap.MAX_ZOOM);
        resetCamera();

        try {
            data = CampusMap.load(this);
        } catch (Exception e) {
            toast(e.getMessage());
            data = CampusMap.Data.empty();
        }

        buildChips();
        renderMarkers();

        ((android.widget.EditText) findViewById(R.id.searchBox)).addTextChangedListener(
                new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
                    @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
                    @Override public void afterTextChanged(Editable s) {
                        query = s.toString().trim().toLowerCase(Locale.ROOT);
                        renderMarkers();
                    }
                });

        // 深链：课程详情"不知道在哪？"→ 智能定位到教室
        String room = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_FOCUS_ROOM);
        if (room != null && !room.trim().isEmpty()) {
            focusRoom = room.trim();
            // 地图渲染完一帧后再飞过去，保证动画可见
            map.post(() -> focusRoom(focusRoom));
        }
    }

    /** 智能定位：教室串匹配标记 → 飞过去放大；匹配不到给提示 */
    private void focusRoom(String room) {
        CampusMap.Marker target = data.matchRoom(room);
        if (target == null) {
            toast("地图里没找到「" + room + "」，试试搜一下楼名");
            return;
        }
        currentCategory = 0;
        query = "";
        refreshChipStyles();
        renderMarkers();
        // 清掉其他标记的视觉干扰？保留全部，目标 pin 用放大动画 + 弹详情
        map.getController().animateTo(new GeoPoint(target.latitude, target.longitude));
        map.getController().setZoom(Math.max(map.getZoomLevelDouble(), CampusMap.FOCUS_ZOOM));
        // 操场类地点：体育课集合点以任课老师要求为准（蓝/红跑道都可能用到）
        boolean playground = target.title.contains("操场") || target.title.contains("运动场");
        if (playground) {
            // ★ 操场集合点是"提醒 + 可以顺手动导航"的提示型弹窗，
            //   没有不可逆动作，所以主按钮是导航、次按钮只是关窗
            KbDialog.create(this)
                    .icon(R.drawable.ic_place)
                    .title(target.title)
                    .body("已定位到「" + target.title + "」。\n\n"
                            + "体育课集合点请以任课老师要求为准 —— 蓝色跑道与红色跑道操场相邻，"
                            + "老师可能指定另一个，到场后留意集合通知。")
                    .primary(getString(R.string.map_nav), v -> openExternalNav(target))
                    .ghost(getString(R.string.close), null)
                    .show();
            toast("已定位：" + target.title + "（按老师要求集合）");
        } else {
            showDetail(target);
            toast("已定位：" + target.title);
        }
    }

    // ------------------------------------------------------------- 渲染

    /** 地图回到校园中心 */
    private void resetCamera() {
        map.getController().setCenter(
                new GeoPoint(CampusMap.CENTER_LAT, CampusMap.CENTER_LNG));
        map.getController().setZoom(CampusMap.INIT_ZOOM);
    }

    /** 切换矢量 / 卫星 */
    private void toggleLayer() {
        satellite = !satellite;
        map.setTileSource(satellite ? AMAP_SATELLITE : AMAP_VECTOR);
        toast(satellite ? "卫星图" : "矢量图");
    }

    /** 分类 chips：全部 + 各分类 */
    private void buildChips() {
        LinearLayout box = findViewById(R.id.chipBox);
        box.removeAllViews();
        chipViews.clear();
        addChip(box, 0, getString(R.string.map_cat_all));
        for (CampusMap.Category c : data.categories) {
            addChip(box, c.id, c.name);
        }
        refreshChipStyles();
    }

    private void addChip(LinearLayout box, int categoryId, String name) {
        TextView chip = new TextView(this);
        chip.setText(name);
        chip.setTextSize(13f);
        chip.setPadding(dp(14), dp(7), dp(14), dp(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        chip.setLayoutParams(lp);
        chip.setOnClickListener(v -> {
            currentCategory = categoryId;
            refreshChipStyles();
            renderMarkers();
            trackCategory(categoryId);
        });
        chipViews.add(chip);
        box.addView(chip);
    }

    /** 分类点击跟踪：镜头飞到该分类所有标记的包围盒（"点了哪就要跟踪到哪"） */
    private void trackCategory(int categoryId) {
        List<CampusMap.Marker> ms = data.markersOf(categoryId);
        if (ms.isEmpty()) return;
        if (categoryId == 0) { resetCamera(); return; }
        double minLat = 90, maxLat = -90, minLng = 180, maxLng = -180;
        for (CampusMap.Marker m : ms) {
            minLat = Math.min(minLat, m.latitude); maxLat = Math.max(maxLat, m.latitude);
            minLng = Math.min(minLng, m.longitude); maxLng = Math.max(maxLng, m.longitude);
        }
        org.osmdroid.util.BoundingBox box = new org.osmdroid.util.BoundingBox(
                maxLat, maxLng, minLat, minLng);
        map.getController().zoomToSpan(box.getLatitudeSpan(), box.getLongitudeSpan());
        // 包围盒中心，略放大一档看得更清楚
        map.getController().animateTo(new GeoPoint(
                (maxLat + minLat) / 2, (maxLng + minLng) / 2));
    }

    private void refreshChipStyles() {
        int i = 0;
        // chipViews 顺序与「全部 + categories」一致
        for (TextView chip : chipViews) {
            boolean active = (i == 0 && currentCategory == 0)
                    || (i > 0 && data.categories.get(i - 1).id == currentCategory);
            chip.setBackgroundResource(active ? R.drawable.bg_chip : R.drawable.bg_pill_idle);
            chip.setTextColor((active ? Skin.brandDark(this) : getColor(R.color.text_muted)));
            chip.setTypeface(chip.getTypeface(), active ? android.graphics.Typeface.BOLD : 0);
            i++;
        }
    }

    /** 按当前分类 + 搜索词刷新地图标记 */
    private void renderMarkers() {
        map.getOverlays().clear();
        List<CampusMap.Marker> shown = new ArrayList<>();
        for (CampusMap.Marker m : data.markersOf(currentCategory)) {
            if (query.isEmpty() || m.title.toLowerCase(Locale.ROOT).contains(query)) shown.add(m);
        }
        for (CampusMap.Marker m : shown) {
            map.getOverlays().add(makeMarker(m));
        }
        map.invalidate();
        if (!query.isEmpty() && shown.isEmpty() && !data.markers.isEmpty()) {
            toast(getString(R.string.map_empty_result));
        }
    }

    /** 单个标记：水滴 pin + 下方全名标签，点击弹详情 */
    private Marker makeMarker(CampusMap.Marker m) {
        Marker mk = new Marker(map);
        mk.setPosition(new GeoPoint(m.latitude, m.longitude));
        mk.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM);
        mk.setIcon(makePinIcon(m.title, data.categoryName(m.categoryId)));
        mk.setTitle(m.title);
        mk.setOnMarkerClickListener((marker, mapView) -> {
            showDetail(m);
            return true;
        });
        return mk;
    }

    /**
     * 水滴 pin + 全名标签（画进同一张位图，省外部资源）。
     * 布局：上半是水滴圆头（分类色 + 分类首字），针尖下面挂全名标签牌。
     */
    private android.graphics.drawable.Drawable makePinIcon(String title, String category) {
        int head = dp(40);                       // 圆头直径
        int pad = dp(4);                          // 圆头与标签间距
        int labelH = dp(24);                      // 标签高
        int labelW = (int) (title.length() * (12.5f * getResources().getDisplayMetrics().density)) + dp(14);
        int tail = dp(10);                        // 水滴针尖
        int w = Math.max(head, labelW);
        int h = head + tail + pad + labelH;

        android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(w, h,
                android.graphics.Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int brand = Skin.brand(this);

        float cx = w / 2f;
        float cy = head / 2f;
        float r = head / 2f;

        // 水滴：圆 + 尾巴
        p.setColor(brand);
        android.graphics.Path drop = new android.graphics.Path();
        drop.addCircle(cx, cy, r, android.graphics.Path.Direction.CW);
        drop.moveTo(cx, head + tail);
        drop.lineTo(cx - r * 0.55f, cy + r * 0.75f);
        drop.lineTo(cx + r * 0.55f, cy + r * 0.75f);
        drop.close();
        c.drawPath(drop, p);
        // 白芯 + 分类首字
        p.setColor(Color.WHITE);
        c.drawCircle(cx, cy, r * 0.72f, p);
        p.setColor(brand);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(head * 0.4f);
        p.setFakeBoldText(true);
        String headChar = category == null || category.isEmpty() ? "·" : category.substring(0, 1);
        android.graphics.Rect tb = new android.graphics.Rect();
        p.getTextBounds(headChar, 0, headChar.length(), tb);
        c.drawText(headChar, cx, cy + tb.height() / 2f, p);

        // 全名标签牌：白底圆角 + 描边 + 文字
        float top = head + tail + pad;
        android.graphics.RectF labelRect = new android.graphics.RectF(
                (w - labelW) / 2f, top, (w + labelW) / 2f, top + labelH);
        p.setColor(Color.WHITE);
        p.setShadowLayer(dp(3), 0, dp(1), 0x33000000);
        c.drawRoundRect(labelRect, labelH / 2f, labelH / 2f, p);
        p.clearShadowLayer();
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1));
        p.setColor(getColor(R.color.line));
        c.drawRoundRect(labelRect, labelH / 2f, labelH / 2f, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(getColor(R.color.text_main));
        p.setTextSize(labelH * 0.52f);
        p.setTextAlign(Paint.Align.CENTER);
        String visible = title.length() > 8 ? title.substring(0, 7) + "…" : title;
        p.getTextBounds(visible, 0, visible.length(), tb);
        c.drawText(visible, labelRect.centerX(), labelRect.centerY() + tb.height() / 2f, p);

        return new android.graphics.drawable.BitmapDrawable(getResources(), bmp);
    }

    /** 标记详情：分类 + 坐标 + 外部导航 / 复制坐标 */
    private void showDetail(CampusMap.Marker m) {
        String coords = String.format(Locale.CHINA, "%.6f, %.6f", m.latitude, m.longitude);
        String msg = "分类：" + data.categoryName(m.categoryId)
                + "\n坐标：" + coords;
        // ★ 原来是三个系统按钮（导航 / 复制坐标 / 关闭）。KbDialog 的按钮是竖排的，
        //   三个仍然放得下，但层级要重新排：导航是唯一"正向"动作 → primary；
        //   复制坐标是辅助 → ghost；关闭纯关窗 → ghost 收在最下面。
        //   回调逻辑与系统版一致（系统按钮点了同样会关窗，这里行为不变）。
        KbDialog.create(this)
                .icon(R.drawable.ic_place)
                .title(m.title)
                .body(msg)
                .primary(getString(R.string.map_nav), v -> openExternalNav(m))
                .ghost(getString(R.string.map_copy), v -> {
                    ClipboardManager cm = getSystemService(ClipboardManager.class);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("coords", coords));
                        toast(getString(R.string.map_copied));
                    }
                })
                .ghost(getString(R.string.close), null)
                .show();
    }

    /** geo: 协议跳系统选择的外部地图 App 导航 */
    private void openExternalNav(CampusMap.Marker m) {
        try {
            String url = "geo:" + m.latitude + "," + m.longitude + "?q="
                    + m.latitude + "," + m.longitude + "(" + Uri.encode(m.title) + ")";
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            toast("没有找到可打开的地图应用");
        }
    }

    // ------------------------------------------------------------- 生命周期

    @Override
    protected void onResume() {
        super.onResume();
        // 预览退出后本页可能还是预览色，比对一次，不一致就重建
        Skin.maybeRefresh(this);
        map.onResume();
    }

    @Override
    protected void onPause() {
        super.onPause();
        map.onPause();
    }

    // ------------------------------------------------------------- 工具

    private void toast(String s) {
        if (s == null || isFinishing()) return;
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
