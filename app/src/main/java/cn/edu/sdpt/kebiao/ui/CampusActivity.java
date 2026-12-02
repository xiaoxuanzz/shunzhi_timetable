package cn.edu.sdpt.kebiao.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.content.Intent;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.Campus;
import cn.edu.sdpt.kebiao.core.Skin;

/** 校区功能区指引：把学校给的编号规则讲清楚，并支持从课表教室直接对照。 */
public class CampusActivity extends AppCompatActivity {

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 换肤：必须在 setContentView 之前 —— View 在 inflate 时就把
        // ?attr/kb_xxx 解析成具体颜色了，之后再叠主题不会重画。
        Skin.apply(this);
        setContentView(R.layout.activity_campus);
        Skin.mark(this);
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());

        LinearLayout box = findViewById(R.id.areaBox);
        for (Campus.Area a : Campus.AREAS) {
            View v = LayoutInflater.from(this).inflate(R.layout.item_area, box, false);
            ((TextView) v.findViewById(R.id.areaCode)).setText(a.code);
            ((TextView) v.findViewById(R.id.areaName)).setText(a.name);
            ((TextView) v.findViewById(R.id.areaNote)).setText(a.note);
            box.addView(v);
        }

        // 校园地图入口：地点分布可视化
        findViewById(R.id.btnOpenMap).setOnClickListener(v ->
                startActivity(new Intent(this, CampusMapActivity.class)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 预览退出后本页可能还是预览色，比对一次，不一致就重建
        Skin.maybeRefresh(this);
    }

}
