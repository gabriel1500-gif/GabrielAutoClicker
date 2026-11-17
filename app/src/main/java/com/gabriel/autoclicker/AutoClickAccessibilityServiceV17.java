package com.gabriel.autoclicker;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

public class AutoClickAccessibilityServiceV17 extends AccessibilityService {
    private static final String PREFS = "gabriel_autoclicker";
    private static final String KEY_INTERVAL = "interval_ms";
    private static final String KEY_DURATION = "duration_seconds";
    private static final String KEY_SMART_MODE = "smart_mode";
    private static final String KEY_TARGET_X = "target_x";
    private static final String KEY_TARGET_Y = "target_y";
    private static final String KEY_HAS_TARGET = "has_target";
    private static final String KEY_TARGET_ENABLED = "target_enabled";

    private static final int BATCH_WINDOW_MS = 1000;
    private static final long SMART_RUSH_WINDOW_MS = 10000L;
    private static volatile AutoClickAccessibilityServiceV17 instance;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private SharedPreferences prefs;

    private TextView miniBar;
    private LinearLayout panel;
    private TextView target;
    private TextView intervalText;
    private TextView durationText;
    private TextView rateText;
    private Button startStopButton;
    private Button targetButton;
    private Button smartModeButton;
    private SeekBar intervalSeek;
    private SeekBar durationSeek;

    private WindowManager.LayoutParams miniParams;
    private WindowManager.LayoutParams panelParams;
    private WindowManager.LayoutParams targetParams;

    private int intervalMs = 20;
    private int durationSeconds = 0;
    private boolean smartMode = true;
    private boolean running;
    private boolean controlsVisible;
    private boolean batchInFlight;

    private long stopAtUptime;
    private long rateWindowStart;
    private int attemptedThisWindow;
    private int injectedThisWindow;
    private long totalInjected;
    private long currentBatchStart;
    private int currentBatchCount;
    private int currentEffectiveInterval;
    private long currentBatchPeriodMs;
    private long startAtUptime;
    private long nextBatchDueUptime;
    private int cadenceIndex;

    public static AutoClickAccessibilityServiceV17 getInstance() {
        return instance;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        intervalMs = clampInterval(prefs.getInt(KEY_INTERVAL, 20));
        durationSeconds = clampDuration(prefs.getInt(KEY_DURATION, 0));
        smartMode = prefs.getBoolean(KEY_SMART_MODE, true);
        handler.post(this::showControls);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() { stopClicking("Interrumpido"); }

    @Override
    public void onDestroy() {
        stopClicking("Detenido");
        removeAllOverlays();
        instance = null;
        super.onDestroy();
    }

    public void setIntervalMs(int value) {
        intervalMs = clampInterval(value);
        if (prefs != null) prefs.edit().putInt(KEY_INTERVAL, intervalMs).apply();
        if (intervalSeek != null) intervalSeek.setProgress(intervalMs - 1);
        refreshIntervalText();
        refreshMiniBar();
    }

    public void showControls() {
        if (wm == null || controlsVisible) return;
        createMiniBar();
        createPanel();
        boolean enabled = prefs == null || prefs.getBoolean(KEY_TARGET_ENABLED, true);
        if (enabled) createTarget();
        refreshTargetButton();
        controlsVisible = true;
    }

    public void hideControls() {
        stopClicking("Detenido");
        removeAllOverlays();
    }

    private void createMiniBar() {
        miniBar = new TextView(this);
        miniBar.setTextColor(Color.WHITE);
        miniBar.setTextSize(12);
        miniBar.setGravity(Gravity.CENTER);
        miniBar.setTypeface(null, 1);
        miniBar.setPadding(dp(8), 0, dp(8), 0);
        miniBar.setBackground(roundRect(Color.argb(220, 17, 17, 24), 15, Color.argb(235, 120, 78, 205), 1));

        miniParams = overlayParams(dp(118), dp(38), true);
        miniParams.gravity = Gravity.TOP | Gravity.START;
        miniParams.x = dp(8);
        miniParams.y = dp(210);
        wm.addView(miniBar, miniParams);
        refreshMiniBar();
        makeMiniBarDraggable();
    }

    private void createPanel() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(8), dp(10), dp(8));
        panel.setBackground(roundRect(Color.argb(218, 17, 17, 24), 18, Color.argb(225, 110, 72, 190), 1));
        panel.setVisibility(View.GONE);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = label("GA v1.7", 14, Color.WHITE);
        title.setTypeface(null, 1);
        header.addView(title);
        TextView drag = label("   ⇕ ARRASTRAR", 9, Color.rgb(178, 168, 205));
        header.addView(drag);
        panel.addView(header);
        makePanelDraggable(header);

        intervalText = label("", 12, Color.rgb(210, 195, 255));
        intervalText.setPadding(0, dp(5), 0, 0);
        panel.addView(intervalText);

        intervalSeek = new SeekBar(this);
        intervalSeek.setMax(49);
        intervalSeek.setProgress(intervalMs - 1);
        panel.addView(intervalSeek, new LinearLayout.LayoutParams(dp(208), ViewGroup.LayoutParams.WRAP_CONTENT));
        intervalSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) setIntervalMs(progress + 1);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        LinearLayout intervalButtons = new LinearLayout(this);
        intervalButtons.setOrientation(LinearLayout.HORIZONTAL);
        intervalButtons.setGravity(Gravity.CENTER_VERTICAL);
        Button minus = miniButton("−1");
        minus.setOnClickListener(v -> setIntervalMs(intervalMs - 1));
        Button plus = miniButton("+1");
        plus.setOnClickListener(v -> setIntervalMs(intervalMs + 1));
        intervalButtons.addView(minus, new LinearLayout.LayoutParams(dp(50), dp(32)));
        addSpacer(intervalButtons, 6);
        intervalButtons.addView(plus, new LinearLayout.LayoutParams(dp(50), dp(32)));
        intervalButtons.addView(label("   1–50 ms", 10, Color.LTGRAY));
        panel.addView(intervalButtons);

        smartModeButton = miniButton("");
        smartModeButton.setOnClickListener(v -> {
            if (running) return;
            smartMode = !smartMode;
            if (prefs != null) prefs.edit().putBoolean(KEY_SMART_MODE, smartMode).apply();
            refreshSmartModeButton();
            refreshIntervalText();
            refreshMiniBar();
            if (rateText != null) {
                rateText.setText(smartMode ? "Inteligente evita saturación." : "Turbo RAW fuerza el intervalo pedido.");
            }
        });
        LinearLayout.LayoutParams smartLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        smartLp.topMargin = dp(6);
        panel.addView(smartModeButton, smartLp);

        durationText = label("", 12, Color.rgb(210, 195, 255));
        durationText.setPadding(0, dp(6), 0, 0);
        panel.addView(durationText);

        durationSeek = new SeekBar(this);
        durationSeek.setMax(600);
        durationSeek.setProgress(Math.min(durationSeconds, 600));
        panel.addView(durationSeek, new LinearLayout.LayoutParams(dp(208), ViewGroup.LayoutParams.WRAP_CONTENT));
        durationSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) setDurationSeconds(progress);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        LinearLayout durationButtons = new LinearLayout(this);
        durationButtons.setOrientation(LinearLayout.HORIZONTAL);
        durationButtons.setGravity(Gravity.CENTER_VERTICAL);
        Button dMinus = miniButton("−1s");
        dMinus.setOnClickListener(v -> setDurationSeconds(durationSeconds - 1));
        Button dPlus = miniButton("+1s");
        dPlus.setOnClickListener(v -> setDurationSeconds(durationSeconds + 1));
        Button unlimited = miniButton("∞");
        unlimited.setOnClickListener(v -> setDurationSeconds(0));
        durationButtons.addView(dMinus, new LinearLayout.LayoutParams(dp(54), dp(32)));
        addSpacer(durationButtons, 5);
        durationButtons.addView(dPlus, new LinearLayout.LayoutParams(dp(54), dp(32)));
        addSpacer(durationButtons, 5);
        durationButtons.addView(unlimited, new LinearLayout.LayoutParams(dp(44), dp(32)));
        panel.addView(durationButtons);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(0, dp(7), 0, 0);

        targetButton = miniButton("QUITAR");
        targetButton.setOnClickListener(v -> toggleTarget());
        startStopButton = miniButton("INICIAR");
        startStopButton.setBackground(roundRect(Color.rgb(88, 53, 166), 13, Color.TRANSPARENT, 0));
        startStopButton.setOnClickListener(v -> {
            if (running) stopClicking("Detenido");
            else startClicking();
        });

        actions.addView(targetButton, new LinearLayout.LayoutParams(0, dp(38), 1f));
        addSpacer(actions, 7);
        actions.addView(startStopButton, new LinearLayout.LayoutParams(0, dp(38), 1f));
        panel.addView(actions);

        Button collapse = miniButton("MINIMIZAR");
        collapse.setOnClickListener(v -> panel.setVisibility(View.GONE));
        LinearLayout.LayoutParams collapseLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(31));
        collapseLp.topMargin = dp(5);
        panel.addView(collapse, collapseLp);

        rateText = label("Arrastrá ⊕ directo. Tocá la barra mini para abrir/cerrar.", 9, Color.rgb(170, 170, 180));
        rateText.setPadding(0, dp(5), 0, 0);
        panel.addView(rateText);

        panelParams = overlayParams(dp(228), ViewGroup.LayoutParams.WRAP_CONTENT, true);
        panelParams.gravity = Gravity.TOP | Gravity.START;
        panelParams.x = dp(8);
        panelParams.y = dp(254);
        wm.addView(panel, panelParams);

        refreshSmartModeButton();
        refreshIntervalText();
        refreshDurationText();
    }

    private void togglePanel() {
        if (panel == null) return;
        if (panel.getVisibility() == View.VISIBLE) {
            panel.setVisibility(View.GONE);
        } else {
            positionPanelNearMini();
            panel.setVisibility(View.VISIBLE);
        }
    }

    private void positionPanelNearMini() {
        if (panelParams == null || miniParams == null || wm == null) return;
        panelParams.x = miniParams.x;
        panelParams.y = miniParams.y + miniParams.height + dp(6);
        clampToScreen(panelParams);
        try { wm.updateViewLayout(panel, panelParams); } catch (Exception ignored) {}
    }

    private void createTarget() {
        if (target != null || wm == null) return;
        target = new TextView(this);
        target.setText("⊕");
        target.setTextSize(36);
        target.setTextColor(Color.WHITE);
        target.setGravity(Gravity.CENTER);
        target.setClickable(true);
        target.setBackground(circle(Color.argb(145, 220, 45, 65), Color.argb(255, 255, 180, 190), 2));

        int size = dp(60);
        targetParams = overlayParams(size, size, true);
        targetParams.gravity = Gravity.TOP | Gravity.START;
        if (prefs != null && prefs.getBoolean(KEY_HAS_TARGET, false)) {
            targetParams.x = prefs.getInt(KEY_TARGET_X, dp(250)) - size / 2;
            targetParams.y = prefs.getInt(KEY_TARGET_Y, dp(500)) - size / 2;
        } else {
            targetParams.x = getResources().getDisplayMetrics().widthPixels / 2 - size / 2;
            targetParams.y = getResources().getDisplayMetrics().heightPixels / 2 - size / 2;
        }
        clampToScreen(targetParams);
        wm.addView(target, targetParams);
        makeTargetDraggable();
        target.setAlpha(1f);
        if (prefs != null) prefs.edit().putBoolean(KEY_TARGET_ENABLED, true).apply();
        refreshTargetButton();
    }

    private void toggleTarget() {
        if (running) return;
        if (target != null) {
            saveTargetCenter();
            removeView(target);
            target = null;
            targetParams = null;
            if (prefs != null) prefs.edit().putBoolean(KEY_TARGET_ENABLED, false).apply();
            if (rateText != null) rateText.setText("Objetivo quitado.");
        } else {
            if (prefs != null) prefs.edit().putBoolean(KEY_TARGET_ENABLED, true).apply();
            createTarget();
            if (rateText != null) rateText.setText("Objetivo agregado. Arrastralo directo.");
        }
        refreshTargetButton();
    }

    private void refreshTargetButton() {
        if (targetButton != null) targetButton.setText(target == null ? "AGREGAR" : "QUITAR");
        if (startStopButton != null && !running) startStopButton.setEnabled(target != null);
        refreshMiniBar();
    }

    private void setDurationSeconds(int value) {
        durationSeconds = clampDuration(value);
        if (prefs != null) prefs.edit().putInt(KEY_DURATION, durationSeconds).apply();
        if (durationSeek != null) durationSeek.setProgress(Math.min(durationSeconds, 600));
        refreshDurationText();
    }

    private void startClicking() {
        if (target == null || targetParams == null || running) return;
        saveTargetCenter();
        running = true;
        batchInFlight = false;
        totalInjected = 0;
        attemptedThisWindow = 0;
        injectedThisWindow = 0;
        startAtUptime = SystemClock.uptimeMillis();
        rateWindowStart = startAtUptime;
        stopAtUptime = durationSeconds > 0 ? startAtUptime + durationSeconds * 1000L : 0L;
        nextBatchDueUptime = startAtUptime;
        cadenceIndex = 0;

        setTargetTouchable(false);
        target.setAlpha(0.45f);
        startStopButton.setText("DETENER");
        targetButton.setEnabled(false);
        smartModeButton.setEnabled(false);
        intervalSeek.setEnabled(false);
        durationSeek.setEnabled(false);
        refreshMiniBar();

        if (rateText != null) {
            String stable = smartRushActive() ? " · RUSH 10s ~26/s" :
                    ((smartMode && intervalMs >= 33 && intervalMs <= 39) ? " · modo suave" : "");
            rateText.setText("Ejecutando · efectivo " + effectiveIntervalMs() + " ms" + stable + "…");
        }
        // Al iniciar dejamos únicamente la barra mini para no tapar el juego.
        if (panel != null) panel.setVisibility(View.GONE);
        handler.removeCallbacks(dispatchBatchRunnable);
        handler.post(dispatchBatchRunnable);
    }

    private void stopClicking(String message) {
        running = false;
        handler.removeCallbacks(dispatchBatchRunnable);
        batchInFlight = false;
        stopAtUptime = 0L;
        startAtUptime = 0L;
        nextBatchDueUptime = 0L;

        if (startStopButton != null) startStopButton.setText("INICIAR");
        if (targetButton != null) targetButton.setEnabled(true);
        if (smartModeButton != null) smartModeButton.setEnabled(true);
        if (intervalSeek != null) intervalSeek.setEnabled(true);
        if (durationSeek != null) durationSeek.setEnabled(true);
        if (target != null) {
            setTargetTouchable(true);
            target.setAlpha(1f);
        }
        if (rateText != null) rateText.setText(message + " · inyectados: " + totalInjected);
        refreshTargetButton();
        refreshMiniBar();
    }

    private final Runnable dispatchBatchRunnable = new Runnable() {
        @Override public void run() { dispatchBatch(); }
    };

    private void dispatchBatch() {
        if (!running || batchInFlight || targetParams == null) return;
        long now = SystemClock.uptimeMillis();
        if (stopAtUptime > 0 && now >= stopAtUptime) {
            stopClicking("Finalizado");
            return;
        }

        int effective = effectiveIntervalMs();
        int maxStrokes = Math.max(1, GestureDescription.getMaxStrokeCount());
        // Usamos el máximo de trazos que Android permite por gesto.
        // A 35 ms esto reduce mucho la frecuencia de cambio entre lotes,
        // que era donde aparecían los micro-baches.
        int batchCount = Math.min(maxStrokes, Math.max(1, BATCH_WINDOW_MS / effective));
        if (stopAtUptime > 0) {
            long remaining = stopAtUptime - now;
            int fits = (int) Math.max(1, (remaining + effective - 1) / effective);
            batchCount = Math.min(batchCount, fits);
        }

        float baseX = targetParams.x + targetParams.width / 2f;
        float baseY = targetParams.y + targetParams.height / 2f;
        int tapDuration = tapDurationMs(effective);

        GestureDescription.Builder builder = new GestureDescription.Builder();
        long startOffset = 0L;
        for (int i = 0; i < batchCount; i++) {
            int[] jitter = jitterFor(i);
            Path path = new Path();
            path.moveTo(baseX + jitter[0], baseY + jitter[1]);
            builder.addStroke(new GestureDescription.StrokeDescription(path, startOffset, tapDuration));

            int gap = effective;
            if (smartMode) {
                if (smartRushActive() && intervalMs == 40) {
                    // 38/39 ms alternados = 38.5 ms promedio ≈ 25.97 taps/s.
                    // La secuencia no se reinicia al cambiar de lote.
                    gap = ((cadenceIndex & 1) == 0) ? 38 : 39;
                } else if (effective >= 33 && effective <= 39) {
                    // Cadencia suave sin introducir pulsos más rápidos que el ajuste.
                    int[] cadence = new int[]{0, 0, 0, 1};
                    gap = effective + cadence[cadenceIndex & 3];
                }
            }
            cadenceIndex++;
            gap = Math.max(tapDuration + 3, gap);
            startOffset += gap;
        }

        currentBatchStart = now;
        currentBatchCount = batchCount;
        currentEffectiveInterval = effective;
        currentBatchPeriodMs = startOffset;
        attemptedThisWindow += batchCount;
        batchInFlight = true;

        boolean accepted = dispatchGesture(builder.build(), new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription gestureDescription) {
                super.onCompleted(gestureDescription);
                batchInFlight = false;
                if (!running) return;
                totalInjected += currentBatchCount;
                injectedThisWindow += currentBatchCount;
                updateRateText();
                scheduleNextBatch();
            }

            @Override public void onCancelled(GestureDescription gestureDescription) {
                super.onCancelled(gestureDescription);
                batchInFlight = false;
                if (!running) return;
                updateRateText();
                scheduleNextBatch();
            }
        }, handler);

        if (!accepted) {
            batchInFlight = false;
            updateRateText();
            scheduleNextBatch();
        }
    }

    private void scheduleNextBatch() {
        if (!running) return;
        long now = SystemClock.uptimeMillis();

        // Reloj absoluto: no reiniciamos la fase con cada callback.
        // Esto evita que pequeños retrasos se acumulen y produzcan "baches".
        if (nextBatchDueUptime <= 0L) nextBatchDueUptime = currentBatchStart;
        nextBatchDueUptime += currentBatchPeriodMs;

        // Si Android se retrasó poco, recuperamos la fase arrancando enseguida.
        // Si el atraso fue enorme, reanclamos para no lanzar ráfagas de recuperación.
        long lateness = now - nextBatchDueUptime;
        if (lateness > Math.max(80L, currentEffectiveInterval * 2L)) {
            nextBatchDueUptime = now;
        }
        long delay = Math.max(0L, nextBatchDueUptime - now);
        if (stopAtUptime > 0) {
            long remaining = stopAtUptime - now;
            if (remaining <= 0) {
                stopClicking("Finalizado");
                return;
            }
            delay = Math.min(delay, remaining);
        }
        handler.postDelayed(dispatchBatchRunnable, delay);
    }

    private void updateRateText() {
        long now = SystemClock.uptimeMillis();
        if (now - rateWindowStart < 1000) return;
        long remaining = stopAtUptime > 0 ? Math.max(0, stopAtUptime - now) : -1;
        String remainingText = remaining >= 0 ? " · " + ((remaining + 999) / 1000) + "s" : "";
        if (rateText != null) {
            rateText.setText(injectedThisWindow + "/s inyectados · " + attemptedThisWindow + "/s pedidos · " + currentEffectiveInterval + "ms" + remainingText);
        }
        attemptedThisWindow = 0;
        injectedThisWindow = 0;
        rateWindowStart = now;
        refreshMiniBar();
    }

    private int effectiveIntervalMs() {
        if (!smartMode) return intervalMs;
        if (smartRushActive() && intervalMs == 40) return 38;
        return Math.max(intervalMs, displayFrameFloorMs());
    }

    private boolean smartRushActive() {
        if (!smartMode || !running || startAtUptime <= 0L) return false;
        long now = SystemClock.uptimeMillis();
        long elapsed = now - startAtUptime;

        // Ventana crítica inmediata: cubre el countdown del helicóptero del video.
        if (elapsed <= SMART_RUSH_WINDOW_MS) return true;

        // Si hay duración programada, repetimos RUSH en los últimos 10 s.
        return stopAtUptime > 0L && (stopAtUptime - now) <= SMART_RUSH_WINDOW_MS;
    }

    private int displayFrameFloorMs() {
        float refresh = 60f;
        try {
            if (wm != null && wm.getDefaultDisplay() != null) refresh = wm.getDefaultDisplay().getRefreshRate();
        } catch (Exception ignored) {}
        if (refresh < 30f || refresh > 240f) refresh = 60f;
        return Math.max(8, Math.round(1000f / refresh));
    }

    private int tapDurationMs(int effectiveInterval) {
        // Last Z reconoce mejor un contacto algo más largo en la zona útil
        // 33–40 ms. Dejamos una liberación amplia antes del siguiente toque.
        if (effectiveInterval >= 30 && effectiveInterval <= 45) return 12;
        if (effectiveInterval >= 20) return 10;
        if (effectiveInterval >= 12) return 8;
        if (effectiveInterval >= 6) return Math.max(3, effectiveInterval / 2);
        if (effectiveInterval <= 1) return 1;
        return Math.max(1, effectiveInterval - 1);
    }

    private int[] jitterFor(int index) {
        switch (index % 5) {
            case 1: return new int[]{1, 0};
            case 2: return new int[]{0, 1};
            case 3: return new int[]{-1, 0};
            case 4: return new int[]{0, -1};
            default: return new int[]{0, 0};
        }
    }

    private void refreshSmartModeButton() {
        if (smartModeButton != null) smartModeButton.setText(smartMode ? "MODO INTELIGENTE" : "TURBO RAW");
    }

    private void refreshMiniBar() {
        if (miniBar == null) return;
        String mode = smartMode ? (smartRushActive() ? "I⚡" : "I") : "R";
        String state = running ? "●" : "▸";
        miniBar.setText("G  " + intervalMs + "ms  " + mode + "  " + state);
        miniBar.setTextColor(running ? Color.rgb(170, 255, 190) : Color.WHITE);
    }

    private void refreshIntervalText() {
        if (intervalText == null) return;
        int effective = effectiveIntervalMs();
        if (smartMode && intervalMs == 40) {
            intervalText.setText("40 ms · RUSH inteligente: 38/39 ms · ~26/s");
            return;
        }
        int perSecond = Math.max(1, Math.round(1000f / effective));
        if (smartMode && effective != intervalMs) {
            intervalText.setText(intervalMs + " ms → efectivo " + effective + " ms · ~" + perSecond + "/s");
        } else {
            intervalText.setText(intervalMs + " ms · ~" + perSecond + "/s");
        }
    }

    private void refreshDurationText() {
        if (durationText == null) return;
        durationText.setText(durationSeconds == 0 ? "Duración: ∞" : "Duración: " + durationSeconds + " s");
    }

    private void makeTargetDraggable() {
        target.setOnTouchListener(new View.OnTouchListener() {
            int startX, startY;
            float downX, downY;
            @Override public boolean onTouch(View v, MotionEvent event) {
                if (running || targetParams == null) return false;
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = targetParams.x;
                        startY = targetParams.y;
                        downX = event.getRawX();
                        downY = event.getRawY();
                        v.setAlpha(0.8f);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        targetParams.x = startX + Math.round(event.getRawX() - downX);
                        targetParams.y = startY + Math.round(event.getRawY() - downY);
                        clampToScreen(targetParams);
                        wm.updateViewLayout(target, targetParams);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.setAlpha(1f);
                        saveTargetCenter();
                        if (rateText != null) rateText.setText("Objetivo guardado.");
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    private void makeMiniBarDraggable() {
        miniBar.setOnTouchListener(new View.OnTouchListener() {
            int startX, startY;
            float downX, downY;
            boolean moved;
            @Override public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = miniParams.x;
                        startY = miniParams.y;
                        downX = event.getRawX();
                        downY = event.getRawY();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - downX;
                        float dy = event.getRawY() - downY;
                        if (Math.abs(dx) > dp(4) || Math.abs(dy) > dp(4)) moved = true;
                        miniParams.x = startX + Math.round(dx);
                        miniParams.y = startY + Math.round(dy);
                        clampToScreen(miniParams);
                        wm.updateViewLayout(miniBar, miniParams);
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) togglePanel();
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    private void makePanelDraggable(View handle) {
        handle.setOnTouchListener(new View.OnTouchListener() {
            int startX, startY;
            float downX, downY;
            @Override public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = panelParams.x;
                        startY = panelParams.y;
                        downX = event.getRawX();
                        downY = event.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        panelParams.x = startX + Math.round(event.getRawX() - downX);
                        panelParams.y = startY + Math.round(event.getRawY() - downY);
                        clampToScreen(panelParams);
                        wm.updateViewLayout(panel, panelParams);
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    private void setTargetTouchable(boolean touchable) {
        if (target == null || targetParams == null || wm == null) return;
        if (touchable) targetParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        else targetParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        try { wm.updateViewLayout(target, targetParams); } catch (Exception ignored) {}
    }

    private void saveTargetCenter() {
        if (targetParams == null || prefs == null) return;
        prefs.edit()
                .putBoolean(KEY_HAS_TARGET, true)
                .putBoolean(KEY_TARGET_ENABLED, true)
                .putInt(KEY_TARGET_X, targetParams.x + targetParams.width / 2)
                .putInt(KEY_TARGET_Y, targetParams.y + targetParams.height / 2)
                .apply();
    }

    private WindowManager.LayoutParams overlayParams(int width, int height, boolean touchable) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        if (!touchable) flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        return new WindowManager.LayoutParams(width, height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT);
    }

    private Button miniButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(10);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setPadding(0, 0, 0, 0);
        b.setBackground(roundRect(Color.rgb(57, 58, 70), 12, Color.TRANSPARENT, 0));
        return b;
    }

    private TextView label(String value, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private void addSpacer(LinearLayout row, int widthDp) {
        View spacer = new View(this);
        row.addView(spacer, new LinearLayout.LayoutParams(dp(widthDp), 1));
    }

    private GradientDrawable circle(int fill, int stroke, int strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(fill);
        g.setStroke(dp(strokeDp), stroke);
        return g;
    }

    private GradientDrawable roundRect(int fill, int radiusDp, int stroke, int strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) g.setStroke(dp(strokeDp), stroke);
        return g;
    }

    private void clampToScreen(WindowManager.LayoutParams params) {
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int width = params.width > 0 ? params.width : dp(60);
        int height = params.height > 0 ? params.height : dp(60);
        params.x = Math.max(0, Math.min(params.x, screenW - Math.min(width, screenW)));
        params.y = Math.max(0, Math.min(params.y, screenH - Math.min(height, screenH)));
    }

    private void removeAllOverlays() {
        removeView(miniBar);
        removeView(panel);
        removeView(target);
        miniBar = null;
        panel = null;
        target = null;
        miniParams = null;
        panelParams = null;
        targetParams = null;
        controlsVisible = false;
    }

    private void removeView(View view) {
        if (view == null || wm == null) return;
        try { wm.removeView(view); } catch (Exception ignored) {}
    }

    private int clampInterval(int value) { return Math.max(1, Math.min(50, value)); }
    private int clampDuration(int value) { return Math.max(0, Math.min(3600, value)); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
