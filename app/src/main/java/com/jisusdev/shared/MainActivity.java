package com.jisusdev.shared;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;

public class MainActivity extends Activity {
    private static final int REQUEST_CAPTURE = 1;

    private EditText ip;
    private EditText pin;
    private Spinner quality;
    private LinearLayout screens;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad * 2, pad, pad);

        text(root, "ShareD", 32);
        text(root, "Los dos celulares deben estar en la misma red Wi-Fi o hotspot.", 14);

        text(root, "\nVer la pantalla de otro", 20);
        button(root, "Recibir", v -> startActivity(new Intent(this, ReceiverActivity.class)));

        text(root, "\nCompartir mi pantalla", 20);
        button(root, "Buscar pantallas cercanas", this::search);
        screens = new LinearLayout(this);
        screens.setOrientation(LinearLayout.VERTICAL);
        root.addView(screens);
        SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        ip = field(root, "IP del receptor (ej. 192.168.1.20)", InputType.TYPE_CLASS_PHONE);
        ip.setText(prefs.getString("ip", ""));
        pin = field(root, "PIN del receptor", InputType.TYPE_CLASS_NUMBER);

        quality = new Spinner(this);
        quality.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[] { "Fluida (854 px)", "Nítida (1280 px)", "Ligera (640 px)" }));
        root.addView(quality);

        button(root, "Transmitir", v -> requestCapture());
        button(root, "Detener", v -> stopService(new Intent(this, CaptureService.class)));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, 0);
        }
    }

    private void search(View button) {
        button.setEnabled(false);
        screens.removeAllViews();
        text(screens, "Buscando…", 14);
        new Thread(() -> {
            Map<String, String> found;
            try {
                found = Discovery.search(Discovery.broadcastAddresses(), 3000);
            } catch (IOException e) {
                found = Collections.emptyMap();
            }
            Map<String, String> result = found;
            runOnUiThread(() -> {
                button.setEnabled(true);
                screens.removeAllViews();
                if (result.isEmpty()) {
                    text(screens, "No se encontró ninguna. Abre Recibir en el otro celular, "
                            + "en la misma Wi-Fi, o escribe su IP.", 14);
                }
                for (Map.Entry<String, String> screen : result.entrySet()) {
                    button(screens, screen.getValue() + "  (" + screen.getKey() + ")", v -> {
                        ip.setText(screen.getKey());
                        pin.setText("");
                        pin.requestFocus();
                    });
                }
            });
        }, "shared-search").start();
    }

    private void requestCapture() {
        if (ip.getText().toString().trim().isEmpty() || pin.getText().toString().trim().isEmpty()) {
            Toast.makeText(this, "Escribe la IP y el PIN que muestra el receptor", Toast.LENGTH_LONG).show();
            return;
        }
        MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
        startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_CAPTURE);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != REQUEST_CAPTURE || result != RESULT_OK || data == null) return;
        String host = ip.getText().toString().trim();
        int code;
        try {
            code = Integer.parseInt(pin.getText().toString().trim());
        } catch (NumberFormatException e) {
            Toast.makeText(this, "PIN no válido", Toast.LENGTH_LONG).show();
            return;
        }
        getPreferences(MODE_PRIVATE).edit().putString("ip", host).apply();
        startForegroundService(new Intent(this, CaptureService.class)
                .putExtra("result", result)
                .putExtra("data", data)
                .putExtra("host", host)
                .putExtra("pin", code)
                .putExtra("quality", quality.getSelectedItemPosition()));
    }

    private void text(LinearLayout root, String value, int size) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        root.addView(view);
    }

    private EditText field(LinearLayout root, String hint, int type) {
        EditText view = new EditText(this);
        view.setHint(hint);
        view.setInputType(type);
        root.addView(view);
        return view;
    }

    private void button(LinearLayout root, String label, View.OnClickListener listener) {
        Button view = new Button(this);
        view.setText(label);
        view.setOnClickListener(listener);
        root.addView(view);
    }
}
