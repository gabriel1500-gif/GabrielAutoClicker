package com.gabriel.autoclicker;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.List;

public class MainActivity extends Activity {
    private static final String PREFS = "gabriel_autoclicker";
    private static final String KEY_INTERVAL = "interval_ms";

    private SharedPreferences prefs;
    private TextView status;
    private TextView intervalLabel;
    private EditText intervalInput;
    private SeekBar intervalSeek;
    private boolean internalChange;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        setContentView(buildUi());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(20), dp(20), dp(20));
        root.setBackgroundColor(Color.rgb(16, 17, 20));

        TextView title = text("Gabriel AutoClicker v1.8", 28, Color.WHITE);
        title.setTypeface(null, 1);
        root.addView(title);

        TextView subtitle = text("Control flotante para juegos · 1–50 ms", 16, Color.rgb(185,185,195));
        subtitle.setPadding(0, dp(6), 0, dp(18));
        root.addView(subtitle);

        status = text("", 16, Color.WHITE);
        status.setPadding(dp(14), dp(12), dp(14), dp(12));
        status.setBackground(roundRect(Color.rgb(38,40,48), 18));
        root.addView(status, fullWidth());

        TextView intervalTitle = text("Intervalo entre toques", 18, Color.WHITE);
        intervalTitle.setTypeface(null, 1);
        intervalTitle.setPadding(0, dp(22), 0, dp(8));
        root.addView(intervalTitle);

        intervalLabel = text("", 16, Color.rgb(203,190,255));
        root.addView(intervalLabel);

        int initial = clampInterval(prefs.getInt(KEY_INTERVAL, 20));
        intervalSeek = new SeekBar(this);
        intervalSeek.setMax(49);
        intervalSeek.setProgress(initial - 1);
        root.addView(intervalSeek, fullWidth());

        LinearLayout numberRow = new LinearLayout(this);
        numberRow.setOrientation(LinearLayout.HORIZONTAL);
        numberRow.setGravity(Gravity.CENTER_VERTICAL);

        intervalInput = new EditText(this);
        intervalInput.setText(String.valueOf(initial));
        intervalInput.setTextColor(Color.WHITE);
        intervalInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        intervalInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2)});
        intervalInput.setGravity(Gravity.CENTER);
        intervalInput.setBackground(roundRect(Color.rgb(38,40,48), 14));
        numberRow.addView(intervalInput, new LinearLayout.LayoutParams(dp(84), dp(52)));
        numberRow.addView(text(" ms", 17, Color.WHITE));
        root.addView(numberRow);

        updateIntervalUi(initial, false);

        intervalSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) updateIntervalUi(progress + 1, true);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        intervalInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (internalChange || s.length() == 0) return;
                try {
                    int value = Integer.parseInt(s.toString());
                    if (value >= 1 && value <= 50) updateIntervalUi(value, true);
                } catch (NumberFormatException ignored) {}
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        Button accessibility = button("1. Activar servicio de accesibilidad");
        accessibility.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        addWithTopMargin(root, accessibility, 22);

        Button show = button("2. Mostrar panel flotante");
        show.setOnClickListener(v -> {
            AutoClickAccessibilityServiceV18 service = AutoClickAccessibilityServiceV18.getInstance();
            if (service != null) {
                service.showControls();
                refreshStatus();
            } else {
                status.setText("Servicio desactivado. Activá Gabriel AutoClicker en Accesibilidad.");
            }
        });
        addWithTopMargin(root, show, 10);

        Button hide = button("Ocultar panel flotante");
        hide.setOnClickListener(v -> {
            AutoClickAccessibilityServiceV18 service = AutoClickAccessibilityServiceV18.getInstance();
            if (service != null) service.hideControls();
        });
        addWithTopMargin(root, hide, 10);

        TextView notes = text("v1.8 mantiene el panel, el objetivo arrastrable y el intervalo 1–50 ms. El motor nuevo prepara el lote siguiente mientras el actual se inyecta, y no acorta el intervalo para recuperar un atraso: un atraso es un bache, no una ráfaga.\n\nEl número del panel son toques que Android terminó de inyectar. No son los clicks que Last Z reconoció. \"Baches\" son cambios de lote con más de 8 ms de atraso. \"Cancel\" son gestos que Android canceló.\n\nInteligente + 40 ms: los primeros 10 s, y los últimos 10 s si hay duración, van a 38/39 ms (~26/s). Después queda en 40 ms exactos. 39, 38, 37, 36 y 35 se respetan tal cual.\n\nProbá en ese orden, mismo punto del helicóptero, y quedate con el menor que deje baches en 0 y que el juego siga registrando.", 14, Color.rgb(175,175,185));
        notes.setPadding(0, dp(22), 0, 0);
        root.addView(notes);

        return root;
    }

    private void updateIntervalUi(int value, boolean persist) {
        value = clampInterval(value);
        internalChange = true;
        intervalSeek.setProgress(value - 1);
        intervalInput.setText(String.valueOf(value));
        intervalInput.setSelection(intervalInput.getText().length());
        intervalLabel.setText(value + " ms · máximo teórico: " + Math.round(1000f / value) + " toques/s");
        internalChange = false;

        if (persist) {
            prefs.edit().putInt(KEY_INTERVAL, value).apply();
            AutoClickAccessibilityServiceV18 service = AutoClickAccessibilityServiceV18.getInstance();
            if (service != null) service.setIntervalMs(value);
        }
    }

    private void refreshStatus() {
        if (isServiceEnabled()) {
            status.setText("✓ Servicio activo. El panel puede mostrarse sobre el juego.");
            status.setTextColor(Color.rgb(150,240,180));
        } else {
            status.setText("Servicio desactivado. Primero habilitalo en Accesibilidad.");
            status.setTextColor(Color.rgb(255,205,120));
        }
    }

    private boolean isServiceEnabled() {
        AccessibilityManager manager = (AccessibilityManager) getSystemService(Context.ACCESSIBILITY_SERVICE);
        List<AccessibilityServiceInfo> enabled = manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
        for (AccessibilityServiceInfo info : enabled) {
            if (info.getResolveInfo() != null && getPackageName().equals(info.getResolveInfo().serviceInfo.packageName)) return true;
        }
        return false;
    }

    private Button button(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(16);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setBackground(roundRect(Color.rgb(72,50,125), 18));
        return b;
    }

    private TextView text(String value, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private ViewGroup.LayoutParams fullWidth() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private void addWithTopMargin(LinearLayout root, View v, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        lp.topMargin = dp(topDp);
        root.addView(v, lp);
    }

    private GradientDrawable roundRect(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private int clampInterval(int value) { return Math.max(1, Math.min(50, value)); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
