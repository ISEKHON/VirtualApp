package io.virtualapp.camera;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import android.support.annotation.Nullable;
import android.support.v7.app.AppCompatActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

import io.virtualapp.R;

public class CameraSettingsActivity extends AppCompatActivity {

    private static final int REQ_PICK_VIDEO = 1001;

    private Switch switchEnable;
    private Switch switchMirror;
    private EditText etTargetPackage;
    private TextView tvVideoPath;
    private String selectedVideoPath = "";

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_camera_settings);

        switchEnable = findViewById(R.id.switch_enable_camera_replace);
        switchMirror = findViewById(R.id.switch_mirror_front);
        etTargetPackage = findViewById(R.id.et_target_package);
        tvVideoPath = findViewById(R.id.tv_video_path);
        Button btnPickVideo = findViewById(R.id.btn_pick_video);
        Button btnSave = findViewById(R.id.btn_save_camera_settings);

        loadCurrentConfig();

        btnPickVideo.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("video/*");
            startActivityForResult(intent, REQ_PICK_VIDEO);
        });

        btnSave.setOnClickListener(v -> saveConfig());
    }

    private void loadCurrentConfig() {
        switchEnable.setChecked(CameraReplaceConfig.isEnabled(this));
        switchMirror.setChecked(CameraReplaceConfig.isMirrorFront(this));
        etTargetPackage.setText(CameraReplaceConfig.getTargetPackage(this));
        selectedVideoPath = CameraReplaceConfig.getVideoPath(this);
        if (selectedVideoPath != null && !selectedVideoPath.isEmpty()) {
            tvVideoPath.setText(selectedVideoPath);
        }
    }

    private void saveConfig() {
        Bundle values = new Bundle();
        values.putBoolean(CameraConfigProvider.EXTRA_ENABLED, switchEnable.isChecked());
        values.putBoolean(CameraConfigProvider.EXTRA_MIRROR_FRONT, switchMirror.isChecked());
        values.putString(CameraConfigProvider.EXTRA_TARGET_PACKAGE,
                etTargetPackage.getText().toString().trim());
        values.putString(CameraConfigProvider.EXTRA_VIDEO_PATH, selectedVideoPath);

        CameraConfigProvider.pushConfig(this, values);
        Toast.makeText(this, "Camera Replace সেটিংস সেভ হয়েছে", Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_VIDEO && resultCode == Activity.RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri != null) {
                String copiedPath = copyVideoToAppStorage(uri);
                if (copiedPath != null) {
                    selectedVideoPath = copiedPath;
                    tvVideoPath.setText(selectedVideoPath);
                } else {
                    Toast.makeText(this, "ভিডিও কপি করতে সমস্যা হয়েছে", Toast.LENGTH_SHORT).show();
                }
            }
        }
    }

    private String copyVideoToAppStorage(Uri uri) {
        try {
            File dir = new File(getFilesDir(), "vcamera");
            if (!dir.exists() && !dir.mkdirs()) {
                return null;
            }
            String fileName = "replace_" + System.currentTimeMillis() + ".mp4";
            File outFile = new File(dir, fileName);

            try (InputStream in = getContentResolver().openInputStream(uri);
                 FileOutputStream out = new FileOutputStream(outFile)) {
                if (in == null) {
                    return null;
                }
                byte[] buffer = new byte[8192];
                int len;
                while ((len = in.read(buffer)) > 0) {
                    out.write(buffer, 0, len);
                }
            }
            return outFile.getAbsolutePath();
        } catch (Exception e) {
            return null;
        }
    }
}
