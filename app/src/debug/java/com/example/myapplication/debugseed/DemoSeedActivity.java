package com.example.myapplication.debugseed;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.example.myapplication.core.session.TenantSession;
import com.google.firebase.FirebaseApp;

/** Màn hình tạo dữ liệu demo. Chỉ tồn tại trong bản debug (app/src/debug). */
public class DemoSeedActivity extends Activity {

    private EditText etEmail;
    private EditText etPassword;
    private Button btnSeed;
    private TextView tvLog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(padding, padding, padding, padding);

        TextView tvProject = new TextView(this);
        tvProject.setText("Project Firebase: " + projectId() + "\n\nTài khoản chủ trọ (chưa có thì tự tạo):");
        root.addView(tvProject);

        etEmail = new EditText(this);
        etEmail.setHint("Email chủ trọ");
        etEmail.setText(DemoSeeder.OWNER_EMAIL);
        root.addView(etEmail);

        etPassword = new EditText(this);
        etPassword.setHint("Mật khẩu");
        etPassword.setText(DemoSeeder.PASSWORD);
        root.addView(etPassword);

        btnSeed = new Button(this);
        btnSeed.setText("Tạo dữ liệu demo");
        btnSeed.setOnClickListener(v -> confirm());
        root.addView(btnSeed);

        tvLog = new TextView(this);
        tvLog.setTextIsSelectable(true);
        root.addView(tvLog);

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(root);
        setContentView(scroll);
    }

    private String projectId() {
        return FirebaseApp.getInstance().getOptions().getProjectId();
    }

    private void confirm() {
        new AlertDialog.Builder(this)
                .setTitle("Ghi dữ liệu demo?")
                .setMessage("Dữ liệu sẽ được ghi vào project \"" + projectId()
                        + "\". Chỉ tiếp tục nếu đây là project demo của bạn.")
                .setPositiveButton("Ghi", (d, w) -> start())
                .setNegativeButton("Huỷ", null)
                .show();
    }

    private void start() {
        String email = etEmail.getText().toString().trim();
        String password = etPassword.getText().toString();
        if (email.isEmpty() || password.isEmpty()) {
            tvLog.setText("Hãy nhập email và mật khẩu.");
            return;
        }
        btnSeed.setEnabled(false);
        tvLog.setText("");

        // Tasks.await không được chạy trên main thread.
        new Thread(() -> {
            try {
                new DemoSeeder(this::log).run(email, password);
            } catch (Exception e) {
                log("LỖI: " + DemoSeeder.explain(e));
            } finally {
                runOnUiThread(() -> {
                    TenantSession.clear(this); // app bắt đầu lại từ màn hình đăng nhập
                    btnSeed.setEnabled(true);
                });
            }
        }).start();
    }

    private void log(String line) {
        android.util.Log.d("DEMO_SEED", line);
        runOnUiThread(() -> tvLog.append(line + "\n"));
    }
}
