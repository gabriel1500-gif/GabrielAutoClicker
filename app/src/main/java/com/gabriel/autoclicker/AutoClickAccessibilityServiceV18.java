package com.gabriel.autoclicker;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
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

/**
 * v1.11 — el 0.261 del video fue un toque de dedo: el clicker seguía en INICIAR
 * y el ⊕ quedó en el helicóptero, debajo del círculo verde. ▶ en la barra
 * mini arranca sin abrir el panel. El piso sigue en 39 ms.
 *
 * v1.8 ya entregaba los trazos a tiempo (baches 0, cancel 0 de 35 a 45 ms).
 * Midiendo el brillo del punto en Last Z: a 35 ms el juego estuvo apagado el 42%
 * del tiempo (huecos de hasta 617 ms) aunque el contador subiera. A 36 ms, 11%.
 * Desde 39 ms el highlight no se corta. El límite real es la suelta entre UP y el
 * siguiente DOWN (~26 ms). Con 12 ms de contacto, eso exige 38–39 ms de intervalo.
 * Inyectar más rápido no suma clicks: los fusiona y abre huecos.
 *
 * Inteligente no baja de 39 ms. 40 ms sigue en RUSH 38/39 los 10 s críticos,
 * que en el video quedó tan estable como 39 ms plano y un poco más rápido (~26/s).
 * El toque sale y vuelve al mismo pixel: Samsung no descarta el trazo, y el
 * UP cae donde apuntaste. Un premio chico (el círculo del tesoro) no cuenta
 * un arrastre que termina 1 px afuera.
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
    private static final long BACHE_LATE_MS = 8L;
    /** Por debajo de esto Last Z apaga el highlight aunque Android inyecte todo. */
    private static final int LASTZ_STABLE_MS = 39;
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
    private BuiltBatch pending;
    private int rejectStreak;
    private int activeGap = 40;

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
        mainHandler.post(this::showControls);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() { stopClicking("Interrumpido"); }

    @Override
    public void onDestroy() {
        stopClicking("Detenido");
        removeAllOverlays();
        if (clickThread != null) {
            clickThread.quitSafely();
            clickThread = null;
            clickHandler = null;
        }
        instance = null;
        super.onDestroy();
    }

    private void ensureClickThread() {
        if (clickThread != null) return;
        clickThread = new HandlerThread("gabriel-click", Process.THREAD_PRIORITY_URGENT_DISPLAY);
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
        miniStart.setOnClickListener(v -> {
            if (running) stopClicking("Detenido");
            else if (target == null) {
                if (rateText != null) rateText.setText("Primero agregá el objetivo.");
            } else {
                startClicking();
            }
        });
        LinearLayout.LayoutParams startLp = new LinearLayout.LayoutParams(dp(40), dp(32));
        startLp.leftMargin = dp(4);
        miniRow.addView(miniStart, startLp);

        miniParams = overlayParams(dp(168), dp(40), true);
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

        TextView title = label("GA v1.11", 14, Color.WHITE);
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
                        ? "Inteligente: no baja de 39 ms. 40 ms entra en RUSH 38/39."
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

        rateText = label("Tesoro: el centro del ⊕ va en el borde izquierdo del círculo verde, no en el helicóptero. ▶ de la barra inicia.", 9, Color.rgb(170, 170, 180));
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
        stopAtUptime = durationSeconds > 0 ? startAtUptime + durationSeconds * 1000L : 0L;
        frameFloorMs = displayFrameFloorMs();
        clickX = targetParams.x + targetParams.width / 2f;
        clickY = targetParams.y + targetParams.height / 2f;

        setTargetTouchable(false);
        target.setAlpha(0.22f);
        startStopButton.setText("DETENER");
        targetButton.setEnabled(false);
        smartModeButton.setEnabled(false);
        intervalSeek.setEnabled(false);
        durationSeek.setEnabled(false);
        refreshMiniBar();
        if (rateText != null) {
            int strokes = Math.max(1, GestureDescription.getMaxStrokeCount());
            rateText.setText("Ejecutando · " + cadenceLabel() + " · lote " + strokes
                    + ". Inyectados ≠ clicks de Last Z.");
        }
        if (panel != null) panel.setVisibility(View.GONE);
        clickHandler.post(() -> beginEngine(epochSnap));
    }

    private void stopClicking(final String message) {
        running = false;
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
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY);
        nextOrdinal = 0;
        nextDownIdeal = SystemClock.uptimeMillis();
        batchToken++;
        batchInFlight = false;
        pending = null;
        rejectStreak = 0;
        dispatchPending();
    }

    private void dispatchPending() {
        if (!running) return;
        long now = SystemClock.uptimeMillis();
        if (stopAtUptime > 0 && now >= stopAtUptime) {
            stopClicking("Finalizado");
            return;
        }
        if (batchInFlight) return;

        if (pending == null || pending.startOrdinal != nextOrdinal) {
            long anchor = nextDownIdeal > 0 ? Math.max(now, nextDownIdeal) : now;
            pending = buildFrom(nextOrdinal, anchor);
        }
        if (pending == null || pending.count <= 0) {
            stopClicking("Finalizado");
            return;
        }

        long late = nextDownIdeal > 0 ? now - nextDownIdeal : 0L;
        if (late > BACHE_LATE_MS) {
            bacheCount++;
            if (late > worstLateMs) worstLateMs = late;
        }

        final BuiltBatch batch = pending;
        pending = null;
        final int token = ++batchToken;
        final int epochSnap = epoch;
        batchInFlight = true;
        final long d0 = SystemClock.uptimeMillis();
        boolean accepted;
        try {
            accepted = dispatchGesture(batch.gesture, new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription gestureDescription) {
                    onBatchFinished(token, epochSnap, batch.count, true);
                }

                @Override public void onCancelled(GestureDescription gestureDescription) {
                    onBatchFinished(token, epochSnap, batch.count, false);
                }
            }, clickHandler);
        } catch (RuntimeException ex) {
            accepted = false;
        }

        if (!accepted) {
            batchInFlight = false;
            rejectedCount++;
            rejectStreak++;
            pending = batch;
            long backoff = rejectStreak >= 5 ? 20L : 8L;
            if (rejectStreak >= 5) {
                rejectStreak = 0;
                bacheCount++;
                nextDownIdeal = SystemClock.uptimeMillis() + backoff;
            }
            clickHandler.postDelayed(this::dispatchPending, backoff);
            publishStats();
            return;
        }

        rejectStreak = 0;
        nextOrdinal = batch.startOrdinal + batch.count;
        nextDownIdeal = d0 + batch.periodMs;
        activeGap = batch.lastGapMs;
        // El próximo gesto queda listo mientras este sigue inyectándose.
        pending = buildFrom(nextOrdinal, nextDownIdeal);
        final long watchMs = batch.periodMs + 120L;
        clickHandler.postDelayed(() -> onWatchdog(token, epochSnap), watchMs);
        publishStats();
    }

    private void onBatchFinished(int token, int epochSnap, int count, boolean completed) {
        if (epochSnap != epoch || token != batchToken || !batchInFlight) return;
        batchInFlight = false;
        batchToken++;
        if (!running) return;
        if (completed) {
            totalInjected += count;
        } else {
            cancelledCount++;
            bacheCount++;
            // No rebobinar ni reventar los mismos toques: seguir la fase, un hueco más.
            nextDownIdeal = SystemClock.uptimeMillis() + Math.max(16, activeGap);
            pending = null;
        }
        long now = SystemClock.uptimeMillis();
        long when = Math.max(now, nextDownIdeal);
        // Programar primero. Recién después tocar la UI, y en el otro hilo.
        clickHandler.postAtTime(this::dispatchPending, when);
        publishStats();
    }

    private void onWatchdog(int token, int epochSnap) {
        if (epochSnap != epoch || token != batchToken || !batchInFlight || !running) return;
        // El callback no llegó. El gesto ya debería haber terminado; soltar el tren
        // sin ráfaga. Un dispatch nuevo cancela al zombi si todavía existiera.
        batchInFlight = false;
        batchToken++;
        bacheCount++;
        cancelledCount++;
        nextDownIdeal = SystemClock.uptimeMillis();
        pending = null;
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

    private BuiltBatch buildFrom(int startOrdinal, long startAbs) {
        int maxStrokes = Math.max(1, GestureDescription.getMaxStrokeCount());
        GestureDescription.Builder builder = new GestureDescription.Builder();
        long rel = 0L;
        long abs = startAbs;
        int count = 0;
        int lastGap = activeGap;
        for (int i = 0; i < maxStrokes; i++) {
            if (stopAtUptime > 0 && abs >= stopAtUptime) break;
            int gap = gapFor(abs, startOrdinal + i);
            int tap = tapDurationMs(gap);
            if (gap < tap + releaseFloorMs(gap)) gap = tap + releaseFloorMs(gap);
            if (rel > 0 && rel + tap >= 60_000L) break;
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
            rel += gap;
            abs += gap;
        }
        if (count <= 0) return new BuiltBatch(null, startOrdinal, 0, 0L, lastGap);
        GestureDescription gesture;
        try {
            gesture = builder.build();
        } catch (RuntimeException ex) {
            return new BuiltBatch(null, startOrdinal, 0, 0L, lastGap);
        }
        return new BuiltBatch(gesture, startOrdinal, count, rel, lastGap);
    }

    private int gapFor(long absTime, int ordinal) {
        if (!smartMode) return intervalMs;
        if (intervalMs == 40 && rushAt(absTime)) {
            return ((ordinal & 1) == 0) ? 38 : 39;
        }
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
        // 12 ms de contacto deja ~26 ms de suelta en 38–39. Esa suelta es la que
        // en los videos separó un click del siguiente. Más contacto achica la
        // suelta y Last Z vuelve a fusionar. Por debajo de 38, se acorta el
        // contacto (nunca la suelta) para no pegar el UP al DOWN que sigue.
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
        if (smartMode && intervalMs == 40 && smartRushActive()) return "RUSH 38/39";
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
        String mode = smartMode ? (smartRushActive() ? "I⚡" : "I") : "R";
        int shown = intervalMs;
        if (smartMode && !(intervalMs == 40 && smartRushActive())) {
            shown = Math.max(intervalMs, Math.max(frameFloorMs, LASTZ_STABLE_MS));
        }
        miniBar.setText("G " + shown + "ms " + mode);
        miniBar.setTextColor(running ? Color.rgb(170, 255, 190) : Color.WHITE);
        if (miniStart != null) {
            miniStart.setText(running ? "■" : "▶");
            miniStart.setTextColor(running ? Color.rgb(170, 255, 190) : Color.WHITE);
        }
    }

    private void refreshIntervalText() {
        if (intervalText == null) return;
        if (smartMode && intervalMs == 40) {
            intervalText.setText("40 ms · RUSH 10s: 38/39 · ~26/s");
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

    private static final class BuiltBatch {
        final GestureDescription gesture;
        final int startOrdinal;
        final int count;
        final long periodMs;
        final int lastGapMs;

        BuiltBatch(GestureDescription gesture, int startOrdinal, int count, long periodMs, int lastGapMs) {
            this.gesture = gesture;
            this.startOrdinal = startOrdinal;
            this.count = count;
            this.periodMs = periodMs;
            this.lastGapMs = lastGapMs;
        }
    }
}
