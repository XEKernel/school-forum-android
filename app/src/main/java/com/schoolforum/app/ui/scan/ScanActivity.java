package com.schoolforum.app.ui.scan;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.journeyapps.barcodescanner.ScanContract;
import com.journeyapps.barcodescanner.ScanOptions;
import com.schoolforum.app.BuildConfig;
import com.schoolforum.app.R;
import com.schoolforum.app.network.ApiClient;
import com.schoolforum.app.ui.login.LoginActivity;
import com.schoolforum.app.ui.post.CategoryPostsActivity;
import com.schoolforum.app.ui.post.PostDetailActivity;
import com.schoolforum.app.ui.profile.ProfileActivity;
import com.schoolforum.app.utils.UserManager;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Response;

/**
 * 扫一扫
 *
 * 支持两类二维码：
 *  1. 扫码登录：二维码内容为 <站点>/qr-login.html?id=xxx（或 schoolforum://qr-login?id=xxx）
 *     → 已登录用户确认后，网页端自动登录
 *  2. 站内链接 / 外链：
 *     · 站内：/post-detail.html?id=、/category.html?id=、/profile.html?id=
 *     · 自定义协议：schoolforum://post/<id>、schoolforum://category/<id>、
 *                   schoolforum://user/<id>、schoolforum://url?url=<encoded>
 *     · 其他 http(s) 链接交给浏览器打开
 */
public class ScanActivity extends AppCompatActivity {
    private static final String TAG = "ScanActivity";

    private final ActivityResultLauncher<ScanOptions> scanLauncher =
            registerForActivityResult(new ScanContract(), result -> {
                if (result.getContents() == null) {
                    finish();
                } else {
                    handleScanResult(result.getContents());
                }
            });

    private final ActivityResultLauncher<String> cameraPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) {
                    launchScanner();
                } else {
                    Toast.makeText(this, "需要相机权限才能使用扫一扫", Toast.LENGTH_SHORT).show();
                    finish();
                }
            });

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_scan);

        // 调试构建：支持通过 Intent extras 直接传入扫码内容（模拟器/无摄像头环境测试用）
        // release 包 BuildConfig.DEBUG=false，不会进入该分支
        if (BuildConfig.DEBUG && getIntent() != null && getIntent().hasExtra("simulate_qr")) {
            String simulated = getIntent().getStringExtra("simulate_qr");
            if (simulated != null && !simulated.isEmpty()) {
                handleScanResult(simulated);
                return;
            }
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA);
        } else {
            launchScanner();
        }
    }

    private void launchScanner() {
        ScanOptions options = new ScanOptions();
        options.setDesiredBarcodeFormats(ScanOptions.ALL_CODE_TYPES);
        options.setPrompt("扫描二维码");
        options.setBeepEnabled(true);
        options.setOrientationLocked(false);
        options.setBarcodeImageEnabled(false);
        scanLauncher.launch(options);
    }

    private void handleScanResult(String raw) {
        if (raw == null) {
            finish();
            return;
        }
        final String text = raw.trim();
        if (text.isEmpty()) {
            finish();
            return;
        }

        Uri uri;
        try {
            uri = Uri.parse(text);
        } catch (Exception e) {
            showRawText(text);
            return;
        }

        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
        String path = uri.getPath() == null ? "" : uri.getPath();

        if ("schoolforum".equals(scheme)) {
            handleInternalScheme(host, path, uri);
            return;
        }

        if ("http".equals(scheme) || "https".equals(scheme)) {
            String baseHost = baseHost();
            boolean isOurHost = !baseHost.isEmpty() && baseHost.equalsIgnoreCase(host);
            if (isOurHost) {
                if (path.contains("qr-login")) {
                    String id = firstNonEmpty(uri.getQueryParameter("id"), extractLastSegment(path));
                    confirmQrLogin(id);
                    return;
                }
                String id = uri.getQueryParameter("id");
                if (path.contains("post-detail")) {
                    if (id != null && !id.isEmpty()) {
                        openPost(id);
                        return;
                    }
                } else if (path.contains("category.html") || path.contains("category-page")) {
                    if (id != null && !id.isEmpty()) {
                        openCategory(id, uri.getQueryParameter("name"));
                        return;
                    }
                } else if (path.contains("profile.html") || path.contains("user.html")) {
                    if (id != null && !id.isEmpty()) {
                        openProfile(id);
                        return;
                    }
                }
            }
            openExternal(text);
            return;
        }

        showRawText(text);
    }

    private void handleInternalScheme(String host, String path, Uri uri) {
        String id = firstNonEmpty(uri.getQueryParameter("id"), extractLastSegment(path));
        switch (host) {
            case "qr-login":
            case "login":
                confirmQrLogin(id);
                return;
            case "post":
                if (id != null) openPost(id); else finish();
                return;
            case "category":
                if (id != null) openCategory(id, uri.getQueryParameter("name")); else finish();
                return;
            case "user":
            case "profile":
                if (id != null) openProfile(id); else finish();
                return;
            case "url":
            case "open": {
                String target = firstNonEmpty(uri.getQueryParameter("url"), uri.getQueryParameter("u"));
                if (target != null) {
                    openExternal(target);
                } else {
                    finish();
                }
                return;
            }
            default:
                finish();
        }
    }

    private String baseHost() {
        try {
            Uri base = Uri.parse(BuildConfig.BASE_URL);
            String h = base.getHost();
            return h == null ? "" : h.toLowerCase();
        } catch (Exception e) {
            return "";
        }
    }

    private static String firstNonEmpty(String a, String b) {
        if (a != null && !a.isEmpty()) return a;
        return (b != null && !b.isEmpty()) ? b : null;
    }

    private static String extractLastSegment(String path) {
        if (path == null || path.isEmpty()) return null;
        String p = path;
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        int idx = p.lastIndexOf('/');
        String seg = idx >= 0 ? p.substring(idx + 1) : p;
        if (seg.isEmpty() || seg.contains(".")) return null;
        return seg;
    }

    private void openPost(String id) {
        Intent intent = new Intent(this, PostDetailActivity.class);
        intent.putExtra(PostDetailActivity.EXTRA_POST_ID, id);
        startActivity(intent);
        finish();
    }

    private void openCategory(String id, String name) {
        Intent intent = new Intent(this, CategoryPostsActivity.class);
        intent.putExtra(CategoryPostsActivity.EXTRA_CATEGORY_ID, id);
        intent.putExtra(CategoryPostsActivity.EXTRA_CATEGORY_NAME, name != null ? name : "栏目");
        startActivity(intent);
        finish();
    }

    private void openProfile(String id) {
        Intent intent = new Intent(this, ProfileActivity.class);
        intent.putExtra("userId", id);
        startActivity(intent);
        finish();
    }

    private void openExternal(String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(intent);
        } catch (Exception e) {
            Log.e(TAG, "打开外部链接失败", e);
            Toast.makeText(this, "无法打开链接", Toast.LENGTH_SHORT).show();
        }
        finish();
    }

    private void showRawText(String text) {
        new AlertDialog.Builder(this)
                .setTitle("扫描结果")
                .setMessage(text)
                .setPositiveButton("关闭", (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .show();
    }

    // ==================== 扫码登录 ====================

    private void confirmQrLogin(String id) {
        if (id == null || id.isEmpty()) {
            Toast.makeText(this, "二维码内容无效", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        ApiClient api = ApiClient.getInstance(this);
        if (!api.hasValidToken()) {
            new AlertDialog.Builder(this)
                    .setTitle("需要登录")
                    .setMessage("扫码登录网页端需要先在 App 中登录账号。")
                    .setPositiveButton("去登录", (d, w) -> {
                        startActivity(new Intent(this, LoginActivity.class));
                        finish();
                    })
                    .setNegativeButton("取消", (d, w) -> finish())
                    .setOnCancelListener(d -> finish())
                    .show();
            return;
        }

        String username = UserManager.getInstance(this).getCurrentUsername();
        String displayName = (username != null && !username.isEmpty()) ? username : "当前账号";

        new AlertDialog.Builder(this)
                .setTitle("扫码登录")
                .setMessage("确认使用「" + displayName + "」登录网页端？")
                .setPositiveButton("确认登录", (d, w) -> sendQrConfirm(id))
                .setNegativeButton("取消", (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .show();
    }

    private void sendQrConfirm(String id) {
        ApiClient api = ApiClient.getInstance(this);
        Map<String, Object> body = new HashMap<>();
        String path = "/auth/qr-login/" + Uri.encode(id) + "/confirm";

        api.post(path, body, new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                Log.e(TAG, "扫码登录确认失败", e);
                runOnUiThread(() -> {
                    Toast.makeText(ScanActivity.this, "确认失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    finish();
                });
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                String respBody = response.body() != null ? response.body().string() : "";
                boolean ok = false;
                String message = "确认失败";
                try {
                    JsonObject root = JsonParser.parseString(respBody).getAsJsonObject();
                    if (root.has("success")) ok = root.get("success").getAsBoolean();
                    if (root.has("message")) message = root.get("message").getAsString();
                } catch (Exception ignored) { /* ignore parse error */ }
                final boolean success = response.isSuccessful() && ok;
                final String msg = success ? "已确认登录，请回到网页端" : message;
                runOnUiThread(() -> {
                    Toast.makeText(ScanActivity.this, msg, Toast.LENGTH_SHORT).show();
                    finish();
                });
            }
        });
    }
}
