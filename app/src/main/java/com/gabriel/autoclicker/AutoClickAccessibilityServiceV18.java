package com.gabriel.autoclicker;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.view.Display;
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

import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * v1.24 — ▶ toca 10 segundos donde está el ⊕, cada 32 ms.
 * El dedo sigue arriba 26 ms (si sube antes, Last Z pega los toques).
 * El contacto baja de 12 ms a 6 ms, y por eso el siguiente toque entra antes.
 */
public class AutoClickAccessibilityServiceV18 extends AccessibilityService {
    private static final String PREFS = "gabriel_autoclicker";
    private static final String KEY_INTERVAL = "interval_ms";
    private static final String KEY_DURATION = "duration_seconds";
    private static final String KEY_SMART_MODE = "smart_mode";
    private static final String KEY_TARGET_X = "target_x";
    private static final String KEY_TARGET_Y = "target_y";
    private static final String KEY_HAS_TARGET = "has_target";
    private static final String KEY_TARGET_ENABLED = "target_enabled";

    private static final long SMART_RUSH_WINDOW_MS = 10000L;
    /** Por debajo de ~26 ms de dedo arriba Last Z pega los toques y no los cuenta. */
    private static final int LASTZ_STABLE_MS = 39;
    /** ▶: 6 ms abajo + 26 ms arriba. Más junto que 39, misma suelta que el juego separa. */
    private static final int CROSSHAIR_GAP_MS = 32;
    private static final int CROSSHAIR_TAP_MS = 6;
    private static final int TREASURE_BURST_MS = 800;
    /** 0–7 y 9 del reloj grande. El 8 no está: un 8 dudoso no se dispara. */
    private static final int[][] DIGIT = {
            {13, 78, 100, 84, 19, 70, 95, 24, 79, 74, 95, 73, 0, 49, 97, 100, 72, 0, 44, 100, 96, 73, 0, 52, 99, 78, 90, 12, 74, 84, 21, 87, 98, 94, 30},
            {0, 0, 28, 70, 65, 42, 72, 100, 100, 82, 79, 40, 39, 100, 96, 0, 0, 39, 100, 99, 0, 0, 40, 100, 100, 0, 0, 48, 100, 100, 29, 0, 46, 96, 94},
            {20, 78, 100, 90, 35, 81, 85, 26, 64, 96, 16, 13, 0, 47, 99, 0, 0, 30, 96, 52, 0, 46, 99, 55, 0, 42, 100, 63, 12, 12, 95, 100, 100, 100, 100},
            {30, 81, 82, 58, 13, 82, 60, 25, 91, 62, 0, 2, 31, 88, 47, 0, 13, 81, 95, 29, 4, 2, 0, 56, 95, 91, 49, 9, 67, 96, 46, 92, 94, 92, 33},
            {0, 0, 60, 100, 10, 0, 28, 100, 100, 12, 1, 87, 62, 100, 8, 53, 71, 25, 100, 10, 100, 76, 75, 100, 69, 62, 60, 67, 100, 62, 0, 0, 23, 100, 4},
            {40, 100, 100, 100, 75, 62, 87, 28, 25, 17, 78, 89, 64, 58, 10, 80, 67, 41, 89, 79, 0, 0, 0, 44, 100, 83, 48, 1, 62, 90, 46, 98, 96, 94, 28},
            {14, 91, 100, 100, 42, 66, 81, 1, 34, 43, 91, 71, 55, 57, 7, 100, 96, 53, 84, 68, 95, 66, 0, 37, 94, 73, 82, 1, 46, 92, 19, 93, 92, 100, 48},
            {96, 100, 100, 100, 98, 25, 25, 26, 91, 68, 0, 0, 42, 91, 4, 0, 1, 89, 42, 0, 0, 33, 95, 1, 0, 0, 67, 73, 0, 0, 0, 76, 62, 0, 0},
            {46, 100, 91, 100, 30, 92, 60, 1, 78, 79, 100, 51, 0, 63, 98, 66, 94, 51, 94, 100, 4, 46, 55, 65, 98, 44, 48, 6, 78, 75, 33, 96, 95, 89, 17}
    };
    private static final int[] DIGIT_VALUE = {0, 1, 2, 3, 4, 5, 6, 7, 9};
    private static volatile AutoClickAccessibilityServiceV18 instance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private HandlerThread clickThread;
    private Handler clickHandler;
    private WindowManager wm;
    private SharedPreferences prefs;

    private LinearLayout miniRow;
    private TextView miniBar;
    private Button miniStart;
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
    private volatile boolean running;
    private volatile int epoch;
    private boolean controlsVisible;

    private long stopAtUptime;
    private long startAtUptime;
    private int frameFloorMs = 16;
    private float clickX;
    private float clickY;

    private int nextOrdinal;
    private long nextDownIdeal;
    private int batchToken;
    private boolean batchInFlight;
    private int rejectStreak;
    private int activeGap = 39;
    /** Cuánto tarda Android en soltar el dedo después de lo que pedimos. */
    private long injectionLagMs = 28L;

    private ExecutorService shotExec;
    private boolean aiming;
    private int aimGen;
    private int aimProbes;
    private boolean aimSawClock;
    private boolean aimSeenTerminal;
    private boolean aimSawPopup;
    private boolean aimLocked;
    private float aimX;
    private float aimY;
    private int aimDigit = -1;
    private int aimPrevDigit = -2;
    private long aimDigitAt;
    private long aimTickMs;
    private boolean aimBackSent;
    private int aimBackTries;
    /** No disparar el adelanto justo después de cerrar el cartel. El 0 sí dispara. */
    private long aimCalmUntil;
    private String aimLabel = "";
    private final Runnable aimScan = this::captureAim;
    private final Runnable aimFire = this::onAimDue;
    private final Runnable aimWatch = this::onAimStall;
    private float aimOriginX = -1f;
    private float aimOriginY = -1f;
    private long aimLagMs;
    private long shotRequestedAt;
    private long aimLastFrameAt;
    private long aimFlipSpan;
    /** Dígito aceptado. -1 hasta ver uno de verdad. */
    private int aimKnown = -1;
    private int[] aimStable;
    private int aimChangeStreak;
    private long aimChangeAt;
    private long aimAcceptedAt;
    /** Cero estimado. El dedo cae entre +80 y +150 ms. */
    private long aimEstZero;
    private boolean aimClaim;
    /** 100, 110, 120, 130, 140 o 150. Una vez por ▶. */
    private int aimBiasMs = 120;
    private int aimMisses;

    private long totalInjected;
    private int bacheCount;
    private long worstLateMs;
    private int cancelledCount;
    private int rejectedCount;

    public static AutoClickAccessibilityServiceV18 getInstance() {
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
        ensureClickThread();
        if (shotExec == null) shotExec = Executors.newSingleThreadExecutor();
        mainHandler.post(this::showControls);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() { stopClicking("Interrumpido"); }

    @Override
    public void onDestroy() {
        aiming = false;
        aimGen++;
        mainHandler.removeCallbacks(aimScan);
        stopClicking("Detenido");
        removeAllOverlays();
        if (clickThread != null) {
            clickThread.quitSafely();
            clickThread = null;
            clickHandler = null;
        }
        if (shotExec != null) {
            shotExec.shutdownNow();
            shotExec = null;
        }
        instance = null;
        super.onDestroy();
    }

    private void ensureClickThread() {
        if (clickThread != null) return;
        clickThread = new HandlerThread("gabriel-click", Process.THREAD_PRIORITY_URGENT_AUDIO);
        clickThread.start();
        clickHandler = new Handler(clickThread.getLooper());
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
        miniRow = new LinearLayout(this);
        miniRow.setOrientation(LinearLayout.HORIZONTAL);
        miniRow.setGravity(Gravity.CENTER_VERTICAL);
        miniRow.setPadding(dp(8), 0, dp(4), 0);
        miniRow.setBackground(roundRect(Color.argb(220, 17, 17, 24), 15, Color.argb(235, 120, 78, 205), 1));

        miniBar = new TextView(this);
        miniBar.setTextColor(Color.WHITE);
        miniBar.setTextSize(12);
        miniBar.setGravity(Gravity.CENTER);
        miniBar.setTypeface(null, 1);
        miniBar.setSingleLine(true);
        miniRow.addView(miniBar, new LinearLayout.LayoutParams(0, dp(36), 1f));

        miniStart = miniButton("▶");
        miniStart.setTextSize(14);
        miniStart.setMinWidth(0);
        miniStart.setMinHeight(0);
        miniStart.setMinimumWidth(0);
        miniStart.setMinimumHeight(0);
        miniStart.setOnClickListener(v -> toggleRun());
        LinearLayout.LayoutParams startLp = new LinearLayout.LayoutParams(dp(36), dp(32));
        startLp.leftMargin = dp(4);
        miniRow.addView(miniStart, startLp);

        miniParams = overlayParams(dp(150), dp(40), true);
        miniParams.gravity = Gravity.TOP | Gravity.START;
        miniParams.x = dp(8);
        miniParams.y = dp(210);
        wm.addView(miniRow, miniParams);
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

        TextView title = label("GA v1.24", 14, Color.WHITE);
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
                rateText.setText(smartMode
                        ? "Inteligente: toques parejos cada 39 ms, sin pausas."
                        : "Turbo RAW fuerza el intervalo pedido, sin piso.");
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
        startStopButton.setOnClickListener(v -> toggleRun());

        actions.addView(targetButton, new LinearLayout.LayoutParams(0, dp(38), 1f));
        addSpacer(actions, 7);
        actions.addView(startStopButton, new LinearLayout.LayoutParams(0, dp(38), 1f));
        panel.addView(actions);

        Button collapse = miniButton("MINIMIZAR");
        collapse.setOnClickListener(v -> panel.setVisibility(View.GONE));
        LinearLayout.LayoutParams collapseLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(31));
        collapseLp.topMargin = dp(5);
        panel.addView(collapse, collapseLp);

        rateText = label("▶ toca 10 s donde está el ⊕, cada 32 ms.", 9, Color.rgb(170, 170, 180));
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

    private void toggleRun() {
        if (running) stopClicking("Detenido");
        else if (aiming) cancelAim("Cancelado");
        else startAtCrosshair();
    }

    /** Diez segundos en el ⊕. Sin búsqueda, sin espera, sin mover la diana. */
    private void startAtCrosshair() {
        if (target == null || targetParams == null) {
            if (rateText != null) rateText.setText("Primero poné el ⊕.");
            return;
        }
        saveTargetCenter();
        float x = targetParams.x + targetParams.width / 2f;
        float y = targetParams.y + targetParams.height / 2f;
        gamePace = true;
        startClickingAt(x, y, 10_000);
    }

    private void startClicking() {
        if (target == null || targetParams == null) {
            if (rateText != null) rateText.setText("Primero agregá el objetivo.");
            return;
        }
        saveTargetCenter();
        float x = targetParams.x + targetParams.width / 2f;
        float y = targetParams.y + targetParams.height / 2f;
        int burst = durationSeconds > 0 ? durationSeconds * 1000 : 0;
        startClickingAt(x, y, burst);
    }

    private void startClickingAt(float x, float y, int burstMs) {
        if (running) return;
        ensureClickThread();
        running = true;
        epoch++;
        final int epochSnap = epoch;
        totalInjected = 0;
        bacheCount = 0;
        worstLateMs = 0;
        cancelledCount = 0;
        rejectedCount = 0;
        startAtUptime = SystemClock.uptimeMillis();
        stopAtUptime = burstMs > 0 ? startAtUptime + burstMs : 0L;
        frameFloorMs = displayFrameFloorMs();
        clickX = x;
        clickY = y;

        setTargetTouchable(false);
        if (target != null) target.setAlpha(0.55f);
        if (startStopButton != null) startStopButton.setText("DETENER");
        if (targetButton != null) targetButton.setEnabled(false);
        if (smartModeButton != null) smartModeButton.setEnabled(false);
        if (intervalSeek != null) intervalSeek.setEnabled(false);
        if (durationSeek != null) durationSeek.setEnabled(false);
        refreshMiniBar();
        if (rateText != null) {
            rateText.setText("Ejecutando · " + cadenceLabel() + ". El ⊕ es el clic.");
        }
        if (panel != null) panel.setVisibility(View.GONE);
        clickHandler.post(() -> beginEngine(epochSnap));
    }

    private void stopClicking(final String message) {
        running = false;
        gamePace = false;
        aiming = false;
        aimGen++;
        aimClaim = false;
        mainHandler.removeCallbacks(aimScan);
        mainHandler.removeCallbacks(aimFire);
        mainHandler.removeCallbacks(aimWatch);
        epoch++;
        if (clickHandler != null) clickHandler.removeCallbacksAndMessages(null);
        if (Looper.myLooper() == Looper.getMainLooper()) showStopped(message);
        else mainHandler.post(() -> showStopped(message));
    }

    private void showStopped(String message) {
        if (startStopButton != null) startStopButton.setText("INICIAR");
        if (targetButton != null) targetButton.setEnabled(true);
        if (smartModeButton != null) smartModeButton.setEnabled(true);
        if (intervalSeek != null) intervalSeek.setEnabled(true);
        if (durationSeek != null) durationSeek.setEnabled(true);
        if (target != null) {
            setTargetTouchable(true);
            target.setVisibility(View.VISIBLE);
            target.setAlpha(1f);
        }
        if (rateText != null) {
            rateText.setText(message + " · " + totalInjected + " inyectados · baches " + bacheCount
                    + " · peor " + worstLateMs + "ms · cancel " + cancelledCount);
        }
        refreshTargetButton();
        refreshMiniBar();
    }

    private void beginEngine(int epochSnap) {
        if (!running || epochSnap != epoch) return;
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        nextOrdinal = 0;
        nextDownIdeal = SystemClock.uptimeMillis();
        batchToken++;
        batchInFlight = false;
        rejectStreak = 0;
        dispatchPending();
    }

    private void dispatchPending() {
        if (!running || batchInFlight) return;
        long now = SystemClock.uptimeMillis();
        if (stopAtUptime > 0 && now >= stopAtUptime) {
            stopClicking("Finalizado");
            return;
        }

        long skew = nextDownIdeal - now;
        if (skew > 40) {
            // Despertamos antes. Esperar: adelantar el toque lo fusiona con el anterior.
            clickHandler.postAtTime(this::dispatchPending, nextDownIdeal - 30);
            return;
        }
        if (skew < 0) {
            long late = -skew;
            if (late > worstLateMs) worstLateMs = late;
            if (late > 8) bacheCount++;
            nextDownIdeal = now;
            skew = 0;
        }

        final BuiltBatch batch = buildFrom(nextOrdinal, skew, nextDownIdeal);
        if (batch == null || batch.count <= 0 || batch.gesture == null) {
            stopClicking("Finalizado");
            return;
        }

        final int token = batchToken + 1;
        final int epochSnap = epoch;
        final long dispatchedAt = now;
        batchInFlight = true;
        boolean accepted;
        try {
            accepted = dispatchGesture(batch.gesture, new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription gestureDescription) {
                    learnLag(dispatchedAt, batch.fingerUpRel);
                    // Soltar el hilo del aviso antes de pedir la tanda siguiente.
                    // Si no, Android a veces todavía tiene el dedo y rechaza el toque.
                    clickHandler.post(() -> handoff(token, epochSnap));
                }

                @Override public void onCancelled(GestureDescription gestureDescription) {
                    clickHandler.post(() -> onBatchFinished(token, epochSnap));
                }
            }, clickHandler);
        } catch (RuntimeException ex) {
            accepted = false;
        }

        if (!accepted) {
            // El dedo anterior sigue abajo. Reintentar enseguida, sin tirar el reloj.
            batchInFlight = false;
            rejectedCount++;
            rejectStreak++;
            injectionLagMs = Math.min(80L, injectionLagMs + 8L);
            clickHandler.postDelayed(this::dispatchPending, rejectStreak >= 6 ? 12L : 3L);
            if (rejectStreak >= 6) rejectStreak = 0;
            return;
        }

        batchToken = token;
        rejectStreak = 0;
        nextOrdinal = batch.startOrdinal + batch.count;
        totalInjected += batch.count;
        activeGap = batch.lastGapMs;
        // El próximo toque sigue la misma grilla. El atraso de Android se
        // repite igual en cada tanda, así que no abre un hueco.
        nextDownIdeal = dispatchedAt + batch.nextDownRel;

        // Respaldo por si el aviso de "dedo arriba" no llega. Va holgado a
        // propósito: si sale mientras el dedo sigue abajo, Android borra
        // los toques que faltan y eso es el hueco.
        long backupAt = dispatchedAt + batch.fingerUpRel + injectionLagMs + 30L;
        clickHandler.postAtTime(() -> handoff(token, epochSnap), backupAt);
        clickHandler.postAtTime(() -> onWatchdog(token, epochSnap), dispatchedAt + batch.fingerUpRel + 180L);
        publishStats();
    }

    private void learnLag(long dispatchedAt, long fingerUpRel) {
        long observed = SystemClock.uptimeMillis() - dispatchedAt - fingerUpRel;
        if (observed < 0 || observed > 140) return;
        if (observed > injectionLagMs) injectionLagMs = observed;
        else injectionLagMs = (injectionLagMs * 3 + observed) / 4;
        if (injectionLagMs < 8L) injectionLagMs = 8L;
        if (injectionLagMs > 80L) injectionLagMs = 80L;
    }

    private void handoff(int token, int epochSnap) {
        if (epochSnap != epoch || token != batchToken || !running || !batchInFlight) return;
        batchInFlight = false;
        dispatchPending();
    }

    private void onBatchFinished(int token, int epochSnap) {
        if (epochSnap != epoch || token != batchToken) return;
        // Esta tanda se cortó (un dedo en la pantalla, o el respaldo salió pronto).
        // Seguir ya, parejo, sin la pausa de 27 ms que agrandaba el hueco.
        batchInFlight = false;
        batchToken++;
        cancelledCount++;
        bacheCount++;
        injectionLagMs = Math.min(80L, injectionLagMs + 12L);
        nextDownIdeal = SystemClock.uptimeMillis();
        clickHandler.post(this::dispatchPending);
    }

    private void onWatchdog(int token, int epochSnap) {
        if (epochSnap != epoch || token != batchToken || !batchInFlight || !running) return;
        batchInFlight = false;
        batchToken++;
        bacheCount++;
        cancelledCount++;
        nextDownIdeal = SystemClock.uptimeMillis();
        dispatchPending();
    }

    private void publishStats() {
        long now = SystemClock.uptimeMillis();
        long elapsed = Math.max(1L, now - startAtUptime);
        final int perSec = (int) Math.round(totalInjected * 1000.0 / elapsed);
        final long total = totalInjected;
        final int baches = bacheCount;
        final long worst = worstLateMs;
        final int cancels = cancelledCount;
        final int rejected = rejectedCount;
        mainHandler.post(() -> applyRunningStats(perSec, total, baches, worst, cancels, rejected));
    }

    private void applyRunningStats(int perSec, long total, int baches, long worst, int cancels, int rejected) {
        if (!running || rateText == null) return;
        String extra = rejected > 0 ? " · rechaz " + rejected : "";
        rateText.setText(cadenceLabel() + " · " + perSec + "/s prom · " + total
                + " inyectados · baches " + baches + " · peor " + worst + "ms · cancel " + cancels + extra);
        refreshMiniBar();
    }

    private BuiltBatch buildFrom(int startOrdinal, long skew, long firstIdeal) {
        int maxStrokes = Math.max(1, GestureDescription.getMaxStrokeCount());
        GestureDescription.Builder builder = new GestureDescription.Builder();
        long rel = skew;
        long ideal = firstIdeal;
        int count = 0;
        int lastGap = activeGap;
        int lastTap = 12;
        for (int i = 0; i < maxStrokes; i++) {
            if (stopAtUptime > 0 && ideal >= stopAtUptime) break;
            int gap = gapFor(ideal, startOrdinal + i);
            int tap = tapDurationMs(gap);
            if (gap < tap + releaseFloorMs(gap)) gap = tap + releaseFloorMs(gap);
            if (rel > 0 && rel + tap >= 55_000L) break;
            Path path = new Path();
            // Ida y vuelta al mismo pixel. Un path quieto Samsung a veces lo tira.
            // Terminar 1 px a la derecha hace que el UP caiga fuera de un ícono
            // chico (el círculo del tesoro) y el juego no lo cuenta como click.
            path.moveTo(clickX, clickY);
            path.lineTo(clickX + 1f, clickY);
            path.lineTo(clickX, clickY);
            try {
                builder.addStroke(new GestureDescription.StrokeDescription(path, rel, tap));
            } catch (RuntimeException ex) {
                break;
            }
            count++;
            lastGap = gap;
            lastTap = tap;
            rel += gap;
            ideal += gap;
        }
        if (count <= 0) return new BuiltBatch(null, startOrdinal, 0, 0L, 0L, lastGap);
        GestureDescription gesture;
        try {
            gesture = builder.build();
        } catch (RuntimeException ex) {
            return new BuiltBatch(null, startOrdinal, 0, 0L, 0L, lastGap);
        }
        long fingerUpRel = rel - lastGap + lastTap;
        return new BuiltBatch(gesture, startOrdinal, count, rel, fingerUpRel, lastGap);
    }

    private boolean gamePace;

    private int gapFor(long absTime, int ordinal) {
        if (gamePace) return CROSSHAIR_GAP_MS;
        if (!smartMode) return intervalMs;
        if (intervalMs == 40 && rushAt(absTime)) return LASTZ_STABLE_MS;
        return Math.max(intervalMs, Math.max(frameFloorMs, LASTZ_STABLE_MS));
    }

    private boolean rushAt(long absTime) {
        if (!smartMode || intervalMs != 40 || startAtUptime <= 0L) return false;
        if (absTime - startAtUptime <= SMART_RUSH_WINDOW_MS) return true;
        return stopAtUptime > 0L && absTime <= stopAtUptime
                && (stopAtUptime - absTime) <= SMART_RUSH_WINDOW_MS;
    }

    private boolean smartRushActive() {
        return rushAt(SystemClock.uptimeMillis());
    }

    private int displayFrameFloorMs() {
        float refresh = 60f;
        try {
            if (wm != null && wm.getDefaultDisplay() != null) refresh = wm.getDefaultDisplay().getRefreshRate();
        } catch (Exception ignored) {}
        if (refresh < 30f || refresh > 240f) refresh = 60f;
        return Math.max(8, Math.round(1000f / refresh));
    }

    private int tapDurationMs(int gap) {
        // En ▶ el contacto es 6 ms y la suelta queda en 26 ms.
        // Bajar la suelta (como a 20 ms) hace que Last Z pegue los toques.
        if (gamePace) return CROSSHAIR_TAP_MS;
        // 12 ms de contacto deja ~26 ms de suelta en 38–39.
        if (gap >= 38 && gap <= 50) return 12;
        if (gap >= 30) return Math.max(8, gap - 26);
        if (gap >= 20) return 10;
        if (gap >= 12) return 8;
        if (gap >= 6) return Math.max(3, gap / 2);
        if (gap <= 1) return 1;
        return Math.max(1, gap - 1);
    }

    private int releaseFloorMs(int gap) {
        return (gap >= 30 && gap <= 50) ? 8 : 3;
    }

    private String cadenceLabel() {
        if (gamePace) return CROSSHAIR_GAP_MS + " ms";
        if (smartMode && intervalMs == 40 && smartRushActive()) return "39 ms";
        if (smartMode && intervalMs == 40) return "40 ms";
        int gap = smartMode ? Math.max(intervalMs, Math.max(frameFloorMs, LASTZ_STABLE_MS)) : intervalMs;
        if (gap != intervalMs) return intervalMs + "→" + gap + " ms";
        return intervalMs + " ms";
    }

    private void refreshSmartModeButton() {
        if (smartModeButton != null) smartModeButton.setText(smartMode ? "MODO INTELIGENTE" : "TURBO RAW");
    }

    private void refreshMiniBar() {
        if (miniBar == null) return;
        if (aiming && !running) {
            miniBar.setText(aimLabel == null || aimLabel.length() == 0 ? "..." : aimLabel);
            miniBar.setTextColor(Color.rgb(255, 220, 120));
            if (miniStart != null) {
                miniStart.setText("■");
                miniStart.setTextColor(Color.rgb(255, 220, 120));
            }
            return;
        }
        String mode = smartMode ? "I" : "R";
        int shown = CROSSHAIR_GAP_MS;
        miniBar.setText(running ? ("VA " + shown) : ("G " + shown + "ms " + mode));
        miniBar.setTextColor(running ? Color.rgb(170, 255, 190) : Color.WHITE);
        if (miniStart != null) {
            miniStart.setText(running ? "■" : "▶");
            miniStart.setTextColor(running ? Color.rgb(170, 255, 190) : Color.WHITE);
        }
    }

    private void refreshIntervalText() {
        if (intervalText == null) return;
        if (smartMode && intervalMs == 40) {
            intervalText.setText("39 ms parejos · sin pausas entre toques");
            return;
        }
        int gap = smartMode ? Math.max(intervalMs, Math.max(frameFloorMs, LASTZ_STABLE_MS)) : intervalMs;
        int perSecond = Math.max(1, Math.round(1000f / gap));
        if (gap != intervalMs) {
            intervalText.setText(intervalMs + " ms → " + gap + " ms · ~" + perSecond + "/s");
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
                if (running || aiming || targetParams == null) return false;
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
                        wm.updateViewLayout(miniRow, miniParams);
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
        removeView(miniRow);
        removeView(panel);
        removeView(target);
        miniRow = null;
        miniBar = null;
        miniStart = null;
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

    private void beginAim() {
        if (target == null || targetParams == null) {
            if (rateText != null) rateText.setText("Primero agregá el objetivo.");
            return;
        }
        if (Build.VERSION.SDK_INT < 30 || shotExec == null) {
            startClicking();
            return;
        }
        if (panel != null) panel.setVisibility(View.GONE);
        aiming = true;
        aimGen++;
        aimProbes = 0;
        aimSawClock = false;
        aimSeenTerminal = false;
        aimSawPopup = false;
        aimLocked = false;
        aimDigit = -1;
        aimPrevDigit = -2;
        aimDigitAt = 0L;
        aimTickMs = 0L;
        aimBackSent = false;
        aimBackTries = 0;
        aimCalmUntil = 0L;
        aimLagMs = 0L;
        aimLastFrameAt = 0L;
        aimFlipSpan = 0L;
        aimKnown = -1;
        aimStable = null;
        aimChangeStreak = 0;
        aimChangeAt = 0L;
        aimAcceptedAt = 0L;
        aimEstZero = 0L;
        aimClaim = false;
        aimMisses = 0;
        aimBiasMs = 100 + (int) ((SystemClock.uptimeMillis() / 7L) % 6L) * 10;
        aimOriginX = targetParams.x + targetParams.width / 2f;
        aimOriginY = targetParams.y + targetParams.height / 2f;
        aimLabel = "...";
        if (startStopButton != null) startStopButton.setText("DETENER");
        refreshMiniBar();
        mainHandler.removeCallbacks(aimScan);
        mainHandler.removeCallbacks(aimFire);
        mainHandler.removeCallbacks(aimWatch);
        mainHandler.post(aimScan);
    }

    private void cancelAim(String message) {
        if (!aiming) return;
        aiming = false;
        aimGen++;
        aimLabel = "";
        aimClaim = false;
        mainHandler.removeCallbacks(aimScan);
        mainHandler.removeCallbacks(aimFire);
        mainHandler.removeCallbacks(aimWatch);
        restoreAimOverlays();
        if (startStopButton != null) startStopButton.setText("INICIAR");
        setStatus(message);
        refreshMiniBar();
    }

    private void abandonAim() {
        boolean monster = !aimSawPopup && !aimSawClock;
        aiming = false;
        aimGen++;
        aimLabel = "";
        aimClaim = false;
        mainHandler.removeCallbacks(aimScan);
        mainHandler.removeCallbacks(aimFire);
        mainHandler.removeCallbacks(aimWatch);
        restoreAimOverlays();
        if (!monster) {
            if (startStopButton != null) startStopButton.setText("INICIAR");
            setStatus("No toco el helicóptero.");
            refreshMiniBar();
            return;
        }
        if (aimOriginX >= 0f) moveTargetTo(aimOriginX, aimOriginY);
        refreshMiniBar();
        startClicking();
    }

    private void captureAim() {
        if (!aiming || running) return;
        if (Build.VERSION.SDK_INT < 30 || shotExec == null) {
            abandonAim();
            return;
        }
        if (target != null) target.setVisibility(View.INVISIBLE);
        if (miniRow != null) miniRow.setVisibility(View.INVISIBLE);
        final int gen = aimGen;
        mainHandler.removeCallbacks(aimWatch);
        mainHandler.postDelayed(aimWatch, 1500);
        // La barra tapa el 00: si la captura sale en el mismo frame.
        mainHandler.postDelayed(() -> shootAim(gen), 90);
    }

    private void shootAim(int gen) {
        if (gen != aimGen || !aiming || running) return;
        shotRequestedAt = SystemClock.uptimeMillis();
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, shotExec, new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult result) {
                    long nowElapsed = SystemClock.elapsedRealtimeNanos();
                    long nowUptime = SystemClock.uptimeMillis();
                    long frameElapsed = nowElapsed;
                    if (Build.VERSION.SDK_INT >= 34) {
                        try {
                            long ts = result.getTimestamp();
                            if (ts > 0L && ts <= nowElapsed) frameElapsed = ts;
                        } catch (Throwable ignored) {}
                    }
                    long frameUptime = nowUptime - (nowElapsed - frameElapsed) / 1_000_000L;
                    Bitmap soft = null;
                    HardwareBuffer buffer = result.getHardwareBuffer();
                    try {
                        if (buffer != null) {
                            Bitmap hw = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
                            if (hw != null) {
                                soft = hw.copy(Bitmap.Config.ARGB_8888, false);
                                hw.recycle();
                            }
                        }
                    } catch (RuntimeException ignored) {
                        soft = null;
                    } finally {
                        try { if (buffer != null) buffer.close(); } catch (Exception ignored) {}
                    }
                    final Bitmap shot = soft;
                    final long fUp = frameUptime;
                    final long fEl = frameElapsed;
                    mainHandler.post(() -> deliverAim(gen, shot, 0, fUp, fEl));
                }

                @Override
                public void onFailure(int errorCode) {
                    mainHandler.post(() -> deliverAim(gen, null, errorCode, 0L, 0L));
                }
            });
        } catch (RuntimeException ex) {
            mainHandler.removeCallbacks(aimWatch);
            restoreAimOverlays();
            if (aiming) scheduleAim(400);
        }
    }

    private void onAimStall() {
        if (!aiming || running) return;
        restoreAimOverlays();
        aimLabel = "...";
        refreshMiniBar();
        scheduleAim(200);
    }

    private void deliverAim(int gen, Bitmap shot, int error, long frameUptime, long frameElapsed) {
        mainHandler.removeCallbacks(aimWatch);
        if (gen != aimGen || !aiming || running) {
            if (shot != null) shot.recycle();
            return;
        }
        restoreAimOverlays();
        if (shot == null) {
            if (error == 2) {
                aimLabel = "REACTIVÁ";
                refreshMiniBar();
                setStatus("Reactivá Gabriel AutoClicker en Accesibilidad.");
                scheduleAim(800);
                return;
            }
            aimMisses++;
            if (aimMisses >= 8 && !aimSawPopup && !aimSawClock) {
                abandonAim();
                return;
            }
            aimLabel = "...";
            refreshMiniBar();
            scheduleAim(220);
            return;
        }
        long lag = SystemClock.uptimeMillis() - shotRequestedAt;
        if (lag >= 25 && lag <= 320) {
            aimLagMs = aimLagMs == 0 ? lag : (aimLagMs * 3 + lag) / 4;
        }
        try {
            onAimBitmap(shot, frameUptime, frameElapsed);
        } catch (RuntimeException ex) {
            if (aiming && !running) scheduleAim(300);
        } finally {
            shot.recycle();
        }
    }

    private void restoreAimOverlays() {
        if (running) return;
        if (target != null) target.setVisibility(View.VISIBLE);
        if (miniRow != null) miniRow.setVisibility(View.VISIBLE);
    }

    private void scheduleAim(int delayMs) {
        if (!aiming || running) return;
        mainHandler.removeCallbacks(aimScan);
        mainHandler.postDelayed(aimScan, delayMs);
    }

    private void onAimBitmap(Bitmap bmp, long frameUptime, long frameElapsed) {
        if (popupOpen(bmp)) {
            cancelClaim();
            aimSawPopup = true;
            aimLabel = "...";
            refreshMiniBar();
            long now = SystemClock.uptimeMillis();
            if (!aimBackSent) {
                aimBackSent = true;
                aimBackTries = 1;
                aimCalmUntil = now + 700L;
                performGlobalAction(GLOBAL_ACTION_BACK);
                scheduleAim(440);
            } else if (aimBackTries < 3 && now >= aimCalmUntil) {
                aimBackTries++;
                aimCalmUntil = now + 800L;
                performGlobalAction(GLOBAL_ACTION_BACK);
                scheduleAim(440);
            } else {
                scheduleAim(250);
            }
            return;
        }
        aimBackTries = 0;
        aimBackSent = false;

        ClockHit clock = readClock(bmp);
        if (clock == null) {
            long now = SystemClock.uptimeMillis();
            if (aimClaim && aimLocked && now >= aimCalmUntil) {
                long earliest = aimEstZero > 0 ? aimEstZero + 80L - injectionLagMs : Long.MAX_VALUE;
                if (now >= earliest) {
                    fireAim();
                    return;
                }
                aimLabel = "1";
                refreshMiniBar();
                scheduleAim(40);
                return;
            }
            if (!aimSawClock && !aimSawPopup) {
                aimProbes++;
                if (aimProbes >= 12) {
                    abandonAim();
                    return;
                }
            }
            aimLabel = aimSawClock ? "ESPERO" : "...";
            refreshMiniBar();
            scheduleAim(aimSawClock ? 70 : 140);
            return;
        }

        aimSawClock = true;
        aimMisses = 0;
        if (clock.terminal) aimSeenTerminal = true;
        aimProbes = 0;
        float sx = 1f;
        float sy = 1f;
        if (getResources() != null) {
            float dw = getResources().getDisplayMetrics().widthPixels;
            float dh = getResources().getDisplayMetrics().heightPixels;
            if (bmp.getWidth() > 0 && bmp.getHeight() > 0) {
                sx = dw / bmp.getWidth();
                sy = dh / bmp.getHeight();
            }
        }
        float drop = Math.max(bmp.getHeight() * 0.028f, clock.med * 3.3f);
        float geoX = clock.cx * sx;
        float geoY = (clock.bottom + drop) * sy;
        if (clock.terminal) {
            int[] lupa = findLupa(bmp, clock.cx, clock.bottom);
            if (lupa != null && lupa[2] >= 8) {
                float lx = lupa[0] * sx;
                float ly = lupa[1] * sy;
                if (Math.hypot(lx - geoX, ly - geoY) <= 40f * Math.max(sx, sy)) {
                    geoX = lx;
                    geoY = ly;
                }
            }
        }
        boolean firstLock = !aimLocked;
        aimLocked = true;
        float dx = geoX - aimX;
        float dy = geoY - aimY;
        if (firstLock || dx * dx + dy * dy > 18f * 18f) {
            aimX = geoX;
            aimY = geoY;
            moveTargetTo(aimX, aimY);
        }

        long prevFrame = aimLastFrameAt;
        long now = SystemClock.uptimeMillis();
        aimLastFrameAt = now;
        if (!clock.terminal) {
            aimLabel = "LUPA";
            refreshMiniBar();
            scheduleAim(380);
            return;
        }
        trackOnes(clock.digit, clock.onesFeat, now, prevFrame);
    }

    /** El 0 dispara ya. El 1, solo si antes hubo un 2 o el trazo bajó solo. Nunca antes de +80 ms. */
    private void trackOnes(int digit, int[] feat, long now, long prevFrame) {
        if (digit == 0) {
            fireAim();
            return;
        }
        if (digit == 1) {
            if (aimKnown == 2) {
                long span = prevFrame > 0 ? now - prevFrame : 0L;
                freezeDigit(1, feat, now);
                armClaim(now, span);
            } else {
                aimLabel = aimClaim ? "1" : "ESPERO";
                refreshMiniBar();
                scheduleAim(70);
            }
            return;
        }
        if (digit >= 2) {
            if (digit != aimKnown) cancelClaim();
            freezeDigit(digit, feat, now);
            aimLabel = Integer.toString(digit);
            refreshMiniBar();
            scheduleAim(70);
            return;
        }
        if (aimKnown >= 1 && aimStable != null && feat != null) {
            int delta = featDelta(feat, aimStable);
            if (delta <= 10) {
                aimStable = feat.clone();
                aimChangeStreak = 0;
            } else if (delta >= 16) {
                if (aimChangeStreak == 0) {
                    aimChangeStreak = 1;
                    aimChangeAt = now;
                    aimFlipSpan = prevFrame > 0 ? now - prevFrame : 0L;
                } else if (now - aimChangeAt >= 70L && now - aimAcceptedAt >= 700L) {
                    int next = aimKnown - 1;
                    long changedAt = aimChangeAt;
                    long span = aimFlipSpan;
                    aimChangeStreak = 0;
                    if (next == 1) {
                        freezeDigit(1, feat, now);
                        armClaim(changedAt, span);
                    } else if (next == 0) {
                        long earliest = aimEstZero > 0 ? aimEstZero + 80L - injectionLagMs : now;
                        if (now >= earliest && now >= aimCalmUntil) fireAim();
                    } else if (next >= 2) {
                        cancelClaim();
                        freezeDigit(next, feat, now);
                    }
                }
            }
        }
        if (!aimClaim) aimLabel = "ESPERO";
        refreshMiniBar();
        scheduleAim(70);
    }

    private void freezeDigit(int digit, int[] feat, long now) {
        aimKnown = digit;
        aimDigit = digit;
        aimStable = feat == null ? null : feat.clone();
        aimChangeStreak = 0;
        aimAcceptedAt = now;
        aimDigitAt = now;
    }

    private void cancelClaim() {
        aimClaim = false;
        aimEstZero = 0L;
        mainHandler.removeCallbacks(aimFire);
    }

    /** Dedo entre 0,10 s y 0,15 s después del cero. Nunca antes de ~0,08 s. */
    private void armClaim(long observedAt, long span) {
        if (nowBlocked()) {
            aimLabel = "1";
            refreshMiniBar();
            scheduleAim(70);
            return;
        }
        long lag = (aimLagMs >= 25L && aimLagMs <= 320L) ? aimLagMs : 0L;
        long half = (span >= 40L && span <= 350L) ? span / 2L : 0L;
        long estZero = observedAt - lag - half + 1000L;
        aimEstZero = estZero;
        long finger = estZero + aimBiasMs;
        if (finger < estZero + 80L) finger = estZero + 80L;
        if (finger > estZero + 150L) finger = estZero + 150L;
        long callAt = finger - injectionLagMs;
        long earliest = estZero + 80L - injectionLagMs;
        if (callAt < earliest) callAt = earliest;
        long now = SystemClock.uptimeMillis();
        aimLabel = "1";
        aimClaim = true;
        refreshMiniBar();
        mainHandler.removeCallbacks(aimFire);
        if (now >= callAt) {
            fireAim();
            return;
        }
        mainHandler.postDelayed(aimFire, callAt - now);
        scheduleAim(70);
    }

    private boolean nowBlocked() {
        return SystemClock.uptimeMillis() < aimCalmUntil;
    }

    private static int featDelta(int[] a, int[] b) {
        int s = 0;
        for (int i = 0; i < 35; i++) s += Math.abs(a[i] - b[i]);
        return s / 35;
    }

    private void onAimDue() {
        if (!aiming || running || !aimLocked || !aimClaim) return;
        long now = SystemClock.uptimeMillis();
        if (now < aimCalmUntil) {
            mainHandler.postDelayed(aimFire, Math.max(30L, aimCalmUntil - now));
            return;
        }
        long earliest = aimEstZero > 0 ? aimEstZero + 80L - injectionLagMs : now;
        if (now < earliest) {
            mainHandler.postDelayed(aimFire, earliest - now);
            return;
        }
        fireAim();
    }

    private void fireAim() {
        if (!aiming || running || !aimLocked) return;
        restoreAimOverlays();
        aimLabel = "YA";
        refreshMiniBar();
        aiming = false;
        aimGen++;
        aimClaim = false;
        mainHandler.removeCallbacks(aimScan);
        mainHandler.removeCallbacks(aimFire);
        mainHandler.removeCallbacks(aimWatch);
        startClickingAt(aimX, aimY, TREASURE_BURST_MS);
    }

    private void moveTargetTo(float x, float y) {
        if (target == null || targetParams == null || wm == null) return;
        targetParams.x = Math.round(x - targetParams.width / 2f);
        targetParams.y = Math.round(y - targetParams.height / 2f);
        clampToScreen(targetParams);
        try { wm.updateViewLayout(target, targetParams); } catch (Exception ignored) {}
    }

    private void setStatus(String message) {
        if (rateText != null) rateText.setText(message);
    }

    /** Cartel crema del tesoro. La franja 0.46–0.54 no agarra el helicóptero. */
    private boolean popupOpen(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int cream = 0;
        int n = 0;
        int y0 = (int) (h * 0.46f);
        int y1 = (int) (h * 0.54f);
        int x0 = (int) (w * 0.18f);
        int x1 = (int) (w * 0.70f);
        for (int y = y0; y < y1; y += 6) {
            for (int x = x0; x < x1; x += 6) {
                int p = bmp.getPixel(x, y);
                int r = (p >> 16) & 255;
                int g = (p >> 8) & 255;
                int b = p & 255;
                if (r > 210 && g > 205 && b > 190 && Math.abs(r - g) < 20 && (r - b) < 40) cream++;
                n++;
            }
        }
        return n > 0 && cream * 100 > n * 12;
    }

    private static boolean timerWhite(int p, int min, int minB) {
        int r = (p >> 16) & 255;
        int g = (p >> 8) & 255;
        int b = p & 255;
        return r >= min && g >= min && b >= minB;
    }

    private static boolean greenAt(int p) {
        int r = (p >> 16) & 255;
        int g = (p >> 8) & 255;
        int b = p & 255;
        return g >= 175 && (g - r) >= 55 && (g - b) >= 15 && r < 190;
    }

    /**
     * Reloj grande blanco. Solo 00:00:0X es terminal: 00:07:21 también termina en 1
     * y disparar ahí abre el cartel minutos antes. El reloj chico de abajo no entra.
     */
    private ClockHit readClock(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int y0 = (int) (h * 0.12f);
        int y1 = (int) (h * 0.42f);
        int x0 = (int) (w * 0.10f);
        int x1 = (int) (w * 0.88f);
        if (y1 <= y0 + 20 || x1 <= x0 + 40) return null;
        int bw = x1 - x0;
        int bh = y1 - y0;
        int[] pix = new int[bw * bh];
        bmp.getPixels(pix, 0, bw, x0, y0, bw, bh);
        float scale = w / 1080f;
        int minH = Math.max(12, Math.round(14 * scale));
        int maxH = Math.round(84 * scale);
        int rowOn = Math.max(3, Math.round(4 * scale));
        int[] rows = new int[bh];
        for (int y = 0; y < bh; y++) {
            int c = 0;
            int row = y * bw;
            for (int x = 0; x < bw; x += 2) {
                if (timerWhite(pix[row + x], 198, 180)) c++;
            }
            rows[y] = c;
        }
        ClockHit best = null;
        int s = -1;
        int peak = 0;
        int lowRun = 0;
        for (int i = 0; i < bh; i++) {
            int c = rows[i];
            if (s < 0) {
                if (c > rowOn) {
                    s = i;
                    peak = c;
                    lowRun = 0;
                }
                continue;
            }
            if (c > peak) peak = c;
            int floor = Math.max(rowOn, (int) (peak * 0.42f));
            if (c < floor && (i - s) >= minH) {
                lowRun++;
                if (lowRun >= 3) {
                    best = considerBand(best, pix, bw, rows, s, i - lowRun + 1, minH, maxH, scale);
                    s = -1;
                    lowRun = 0;
                }
                continue;
            }
            lowRun = 0;
            if (c <= rowOn) {
                best = considerBand(best, pix, bw, rows, s, i, minH, maxH, scale);
                s = -1;
            }
        }
        if (s >= 0) best = considerBand(best, pix, bw, rows, s, bh, minH, maxH, scale);
        if (best != null) {
            best.cx += x0;
            best.bottom += y0;
        }
        return best;
    }

    private ClockHit considerBand(ClockHit best, int[] pix, int bw, int[] rows, int a, int b,
                                   int minH, int maxH, float scale) {
        if (b - a < minH) return best;
        int jumpAt = -1;
        int jump = 0;
        int lo = a + Math.max(8, Math.round(10 * scale));
        int hi = b - minH;
        int need = Math.round(14 * scale);
        for (int i = Math.max(lo, 1); i < Math.max(lo, hi); i++) {
            int prev = rows[i - 1];
            int cur = rows[i];
            if (prev > 0 && cur - prev >= need && cur >= prev * 1.6f && (cur - prev) > jump) {
                jump = cur - prev;
                jumpAt = i;
            }
        }
        if (jumpAt < 0) return preferClock(best, bandHit(pix, bw, rows, a, b, minH, maxH, scale));
        if (jumpAt - a >= minH) best = preferClock(best, bandHit(pix, bw, rows, a, jumpAt, minH, maxH, scale));
        return preferClock(best, bandHit(pix, bw, rows, jumpAt, b, minH, maxH, scale));
    }

    private ClockHit bandHit(int[] pix, int bw, int[] rows, int a, int b, int minH, int maxH, float scale) {
        int rowOn = Math.max(3, Math.round(4 * scale));
        int mx = 0;
        for (int i = a; i < b; i++) if (rows[i] > mx) mx = rows[i];
        int thr = Math.max(rowOn, (int) (mx * 0.50f));
        int lo = a;
        while (lo < b && rows[lo] < thr) lo++;
        int hi = b;
        while (hi > lo && rows[hi - 1] < thr) hi--;
        if (hi - lo < minH) {
            lo = a;
            hi = b;
        }
        if (hi - lo < minH || hi - lo > maxH) return null;
        return clockInBand(pix, bw, lo, hi, scale);
    }

    /** El reloj grande gana aunque un reloj chico parezca terminal. */
    private static ClockHit preferClock(ClockHit best, ClockHit hit) {
        if (hit == null) return best;
        if (best == null) return hit;
        if (hit.med != best.med) return hit.med > best.med ? hit : best;
        if (hit.terminal != best.terminal) return hit.terminal ? hit : best;
        return hit.score < best.score ? hit : best;
    }

    private ClockHit clockInBand(int[] pix, int bw, int by0, int by1, float scale) {
        int bh = by1 - by0;
        int ink = Math.max(2, bh / 12);
        int minW = Math.max(2, Math.round(3 * scale));
        int[] raw0 = new int[64];
        int[] raw1 = new int[64];
        int rn = 0;
        int run = -1;
        for (int x = 0; x < bw; x++) {
            int c = 0;
            for (int y = by0; y < by1; y++) {
                if (timerWhite(pix[y * bw + x], 198, 180)) c++;
            }
            boolean on = c >= ink;
            if (on && run < 0) run = x;
            if (!on && run >= 0) {
                if (rn < 64 && x - run >= minW) {
                    raw0[rn] = run;
                    raw1[rn] = x;
                    rn++;
                }
                run = -1;
            }
        }
        if (run >= 0 && rn < 64 && bw - run >= minW) {
            raw0[rn] = run;
            raw1[rn] = bw;
            rn++;
        }
        int speck = Math.round(14 * scale);
        int combinedMax = Math.round(42 * scale);
        int[] g0 = new int[64];
        int[] g1 = new int[64];
        int gc = 0;
        for (int i = 0; i < rn && gc < 64; i++) {
            int a = raw0[i];
            int b = raw1[i];
            if (gc > 0) {
                int gap = a - g1[gc - 1];
                int w1 = g1[gc - 1] - g0[gc - 1];
                int w2 = b - a;
                if (gap >= 0 && gap <= 1 && w1 < speck && w2 < speck) {
                    g1[gc - 1] = b;
                    continue;
                }
                if (gap >= 0 && gap <= 1 && Math.min(w1, w2) < speck && (w1 + w2) <= combinedMax) {
                    g1[gc - 1] = b;
                    continue;
                }
            }
            g0[gc] = a;
            g1[gc] = b;
            gc++;
        }
        // El 2 del rayo se parte. Primero dos cabos angostos; después un cabo a la izquierda.
        int stubGap = Math.max(2, Math.round(8 * scale));
        int stubW = Math.round(12 * scale);
        int stubSpan = Math.round(64 * scale);
        int bothGap = Math.round(10 * scale);
        int bothW = Math.round(22 * scale);
        int[] s0 = new int[64];
        int[] s1 = new int[64];
        int sc = 0;
        for (int i = 0; i < gc && sc < 64; i++) {
            int a = g0[i];
            int b = g1[i];
            if (sc > 0) {
                int gap = a - s1[sc - 1];
                int leftW = s1[sc - 1] - s0[sc - 1];
                int rightW = b - a;
                int span = b - s0[sc - 1];
                if (gap >= 0 && gap <= bothGap && leftW < bothW && rightW < bothW) {
                    s1[sc - 1] = b;
                    continue;
                }
                if (gap >= 2 && gap <= stubGap && leftW <= stubW && span <= stubSpan) {
                    s1[sc - 1] = b;
                    continue;
                }
            }
            s0[sc] = a;
            s1[sc] = b;
            sc++;
        }
        int gapMax = Math.round(24 * scale);
        int medMin = Math.round(26 * scale);
        ClockHit best = null;
        for (int i = 0; i + 7 < sc; i++) {
            boolean ok = true;
            for (int k = 0; k < 7; k++) {
                int gap = s0[i + k + 1] - s1[i + k];
                if (gap < 1 || gap > gapMax) { ok = false; break; }
            }
            if (!ok) continue;
            int[] widths = new int[8];
            for (int k = 0; k < 8; k++) widths[k] = s1[i + k] - s0[i + k];
            int[] sorted = widths.clone();
            Arrays.sort(sorted);
            int med = sorted[4];
            if (med < medMin) continue;
            float colonLimit = med * 0.72f;
            if (widths[2] >= colonLimit || widths[5] >= colonLimit) continue;
            int[] f0 = glyphFeat(pix, bw, s0[i], s1[i], by0, by1);
            if (digitDistance(f0, 0) > 22) continue;
            boolean terminal = true;
            int[] idx = {1, 3, 4, 6};
            for (int k : idx) {
                int[] fk = glyphFeat(pix, bw, s0[i + k], s1[i + k], by0, by1);
                if (digitDistance(fk, 0) > 22) { terminal = false; break; }
            }
            int[] last = glyphFeat(pix, bw, s0[i + 7], s1[i + 7], by0, by1);
            int bestD = -1;
            int bestS = 999;
            int second = 999;
            for (int t = 0; t < DIGIT.length; t++) {
                int dist = digitDistance(last, t);
                if (dist < bestS) {
                    second = bestS;
                    bestS = dist;
                    bestD = DIGIT_VALUE[t];
                } else if (dist < second) {
                    second = dist;
                }
            }
            int digit = -1;
            int onesW = widths[7];
            if (bestD >= 0 && bestS <= 18 && second - bestS >= 10) {
                if (!(bestD == 0 && onesW * 100 < med * 80)) digit = bestD;
            }
            ClockHit hit = new ClockHit();
            hit.cx = (s0[i] + s1[i + 7]) / 2;
            hit.bottom = by1;
            hit.digit = digit;
            hit.terminal = terminal;
            hit.med = med;
            hit.score = digit >= 0 ? bestS : 100;
            hit.onesFeat = last;
            hit.onesW = onesW;
            best = preferClock(best, hit);
        }
        return best;
    }

    private int[] glyphFeat(int[] pix, int bw, int x0, int x1, int y0, int y1) {
        int gw = Math.max(1, x1 - x0);
        int gh = Math.max(1, y1 - y0);
        int bh = pix.length / bw;
        int[] feat = new int[35];
        int i = 0;
        for (int gy = 0; gy < 7; gy++) {
            for (int gx = 0; gx < 5; gx++) {
                int sx0 = x0 + gx * gw / 5;
                int sx1 = Math.max(x0 + (gx + 1) * gw / 5, sx0 + 1);
                int sy0 = y0 + gy * gh / 7;
                int sy1 = Math.max(y0 + (gy + 1) * gh / 7, sy0 + 1);
                int c = 0;
                int n = 0;
                for (int y = sy0; y < sy1 && y < bh; y++) {
                    int row = y * bw;
                    for (int x = sx0; x < sx1 && x < bw; x++) {
                        n++;
                        if (timerWhite(pix[row + x], 186, 171)) c++;
                    }
                }
                feat[i++] = n == 0 ? 0 : c * 100 / n;
            }
        }
        return feat;
    }

    private int digitDistance(int[] feat, int digit) {
        int s = 0;
        int[] t = DIGIT[digit];
        for (int i = 0; i < 35; i++) s += Math.abs(feat[i] - t[i]);
        return s / 35;
    }

    /** Anillo verde bajo el reloj. Solo se acepta si cae junto al punto del reloj. */
    private int[] findLupa(Bitmap bmp, int cx, int bottom) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        float scale = w / 1080f;
        int[] radii = {Math.round(60 * scale), Math.round(68 * scale), Math.round(76 * scale)};
        int y0 = bottom + Math.round(24 * scale);
        int y1 = Math.min(h - 2, bottom + Math.round(190 * scale));
        int x0 = Math.max(2, cx - Math.round(120 * scale));
        int x1 = Math.min(w - 2, cx + Math.round(120 * scale));
        int step = Math.max(2, Math.round(4 * scale));
        int bestHits = 7;
        int bestX = -1;
        int bestY = -1;
        for (int rad : radii) {
            if (rad < 10) continue;
            for (int cy = Math.max(y0, rad); cy < y1; cy += step) {
                for (int cx2 = Math.max(x0, rad); cx2 < x1; cx2 += step) {
                    int hits = 0;
                    for (int k = 0; k < 16; k++) {
                        double a = k * (Math.PI / 8.0);
                        int sx = cx2 + (int) Math.round(rad * Math.cos(a));
                        int sy = cy + (int) Math.round(rad * Math.sin(a));
                        if (sx >= 0 && sy >= 0 && sx < w && sy < h && greenAt(bmp.getPixel(sx, sy))) hits++;
                    }
                    if (hits > bestHits) {
                        bestHits = hits;
                        bestX = cx2;
                        bestY = cy;
                    }
                }
            }
        }
        if (bestX < 0) return null;
        return new int[]{bestX, bestY, bestHits};
    }

    private static final class ClockHit {
        int cx;
        int bottom;
        int digit;
        int med;
        int score;
        int onesW;
        int[] onesFeat;
        boolean terminal;
    }

    private static final class BuiltBatch {
        final GestureDescription gesture;
        final int startOrdinal;
        final int count;
        final long nextDownRel;
        final long fingerUpRel;
        final int lastGapMs;

        BuiltBatch(GestureDescription gesture, int startOrdinal, int count, long nextDownRel, long fingerUpRel, int lastGapMs) {
            this.gesture = gesture;
            this.startOrdinal = startOrdinal;
            this.count = count;
            this.nextDownRel = nextDownRel;
            this.fingerUpRel = fingerUpRel;
            this.lastGapMs = lastGapMs;
        }
    }
}
