package cn.edu.sdpt.kebiao.ui;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import java.util.Calendar;

import cn.edu.sdpt.kebiao.R;
import cn.edu.sdpt.kebiao.core.Repo;
import cn.edu.sdpt.kebiao.notify.ReminderScheduler;
import cn.edu.sdpt.kebiao.core.Skin;

/**
 * 账号页：登录状态、令牌有效期、手动续期、退出登录。
 *
 * "这辈子不用重新登录"的底气在这里说明白：
 *   · 课表 JWT 只有约 4 小时，但 App 存了统一认证的会话凭据（加密）
 *   · 临期时 ApiClient 会自动重跑 SSO 链换新令牌，用户无感
 *   · WorkManager 每 6 小时兜底一次
 *   · 只有学校侧真正作废会话（改密码、在别处强制下线）才需要重新登录
 */
public class AccountActivity extends AppCompatActivity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Repo repo;
    private TextView user, state, token;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 换肤：必须在 setContentView 之前 —— View 在 inflate 时就把
        // ?attr/kb_xxx 解析成具体颜色了，之后再叠主题不会重画。
        Skin.apply(this);
        setContentView(R.layout.activity_account);
        Skin.mark(this);
        repo = Repo.get(this);
        user = findViewById(R.id.accUser);
        state = findViewById(R.id.accState);
        token = findViewById(R.id.accToken);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnRelogin).setOnClickListener(v ->
                startActivity(new Intent(this, LoginActivity.class)));
        findViewById(R.id.btnRenew).setOnClickListener(v -> renew());
        findViewById(R.id.btnLogout).setOnClickListener(v -> confirmLogout());
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 预览退出后本页可能还是预览色，比对一次，不一致就重建
        Skin.maybeRefresh(this);
        render();
    }

    private void render() {
        String u = repo.store().username();
        user.setText(u == null || u.isEmpty() ? "未登录" : "学号 " + u);
        state.setText(repo.store().describeState());
        long exp = repo.store().ydjwExpiry();
        if (exp <= 0) {
            token.setText("还没有有效的课表令牌");
        } else {
            Calendar c = Calendar.getInstance();
            c.setTimeInMillis(exp * 1000L);
            long left = exp - System.currentTimeMillis() / 1000;
            String remain = left > 3600 ? (left / 3600) + " 小时" + ((left % 3600) / 60) + " 分钟"
                    : Math.max(0, left / 60) + " 分钟";
            token.setText(String.format("课表令牌到期：%tR，剩 %s；到期前会自动续期", c, remain));
        }
    }

    private void renew() {
        Toast.makeText(this, "正在续期…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            boolean ok = repo.api().silentRenew();
            String why = null;
            if (!ok) {
                try {
                    repo.api().fetchMobileToken(null);
                    ok = true;
                } catch (Exception e) {
                    why = e.getMessage();
                }
            }
            final boolean f = ok;
            final String fw = why;
            ui.post(() -> {
                if (f) {
                    render();
                    ReminderScheduler.rescheduleAll(this);
                    Toast.makeText(this, "已续期", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "续期失败：" + fw, Toast.LENGTH_LONG).show();
                    startActivity(new Intent(this, LoginActivity.class));
                }
            });
        }, "kb-renew").start();
    }

    private void confirmLogout() {
        // ★ 退出登录是不可逆动作（本地令牌与缓存会被清掉），所以确认键走 danger
        //   而不是 primary —— 红字描边让人先停一秒，看清"这是删除类操作"。
        // ★ 图标用 ic_warning + 红色 tint，和 danger 按钮的属性对齐。
        // ★ 取消键传 null：KbDialog 的按钮点击是"先 dismiss 再跑回调"，
        //   所以 null 就等于旧 setNegativeButton(text, null) 的"只关窗"语义。
        KbDialog.create(this)
                .icon(R.drawable.ic_warning)
                .iconTint(0xFFDC2626)
                .title(getString(R.string.acc_logout))
                .body("会清除本机保存的令牌与课表缓存，并停止上课提醒。下次要看课表需要重新登录。")
                .danger(getString(R.string.acc_logout), v -> {
                    // 顺序很重要：先停闹钟/通知（还要读旧排程记录），再清数据
                    ReminderScheduler.shutdownAll(this);
                    repo.clearAll();
                    Toast.makeText(this, "已退出", Toast.LENGTH_SHORT).show();
                    startActivity(new Intent(this, LoginActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
                    finish();
                })
                .ghost(getString(R.string.cancel), null)
                .show();
    }
}
