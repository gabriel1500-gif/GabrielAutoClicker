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

public class AutoClickAccessibilityService extends AccessibilityService {
    private static final String PREFS = "gabriel_autoclicker";
    private static final String KEY_INTERVAL = "interval_ms";
    private static final String KEY_DURATION = "duration_seconds";
    private static final String KEY_TARGET_X = "target_x";
    private static final String KEY_TARGET_Y = "target_y";
    private static final String KEY_HAS_TARGET = "has_target";
    private static final String KEY_TARGET_ENABLED = "target_enabled";

    private static volatile AutoClickAccessibilityService instance;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private SharedPreferences prefs;

    private TextView bubble;
    private LinearLayout panel;
    private TextView target;
    private TextView intervalText;
    private TextView durationText;
    private TextView rateText;
    private Button startStopButton;
    private Button targetButton;
    private SeekBar intervalSeek;
    private SeekBar durationSeek;

    private WindowManager.LayoutParams bubbleParams;
    private WindowManager.LayoutParams panelParams;
    private WindowManager.LayoutParams targetParams;

    private int intervalMs = 20;
    private int durationSeconds = 0;
    private boolean running;
    private boolean controlsVisible;
    private boolean gestureInFlight;
    private long stopAtUptime;
    private long rateWindowStart;
    private int attemptsThisWindow;
    private int completedThisWindow;
    private long totalCompleted;

    public static AutoClickAccessibilityService getInstance() { return instance; }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        intervalMs = clampInterval(prefs.getInt(KEY_INTERVAL, 20));
        durationSeconds = clampDuration(prefs.getInt(KEY_DURATION, 0));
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
    }

    public void setDurationSeconds(int value) {
        durationSeconds = clampDuration(value);
        if (prefs != null) prefs.edit().putInt(KEY_DURATION, durationSeconds).apply();
        if (durationSeek != null) durationSeek.setProgress(durationSeconds);
        refreshDurationText();
    }

    public void showControls() {
        if (wm == null || controlsVisible) return;
        createBubble();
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

    private void createBubble() {
        bubble = new TextView(this);
        bubble.setText("G");
        bubble.setTextColor(Color.WHITE);
        bubble.setTextSize(18);
        bubble.setGravity(Gravity.CENTER);
        bubble.setTypeface(null, 1);
        bubble.setBackground(circle(Color.argb(235,103,58,183), Color.argb(255,180,140,255), 2));

        bubbleParams = overlayParams(dp(48), dp(48), true);
        bubbleParams.gravity = Gravity.TOP | Gravity.START;
        bubbleParams.x = dp(8);
        bubbleParams.y = dp(230);
        wm.addView(bubble, bubbleParams);
        makeDraggable(bubble, bubbleParams, true);
    }

    private void createPanel() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(14), dp(12), dp(14), dp(12));
        panel.setBackground(roundRect(Color.argb(242,20,20,27), 22, Color.argb(255,110,65,190), 1));
        panel.setVisibility(View.GONE);

        TextView title = new TextView(this);
        title.setText("Gabriel AutoClicker");
        title.setTextColor(Color.WHITE);
        title.setTextSize(17);
        title.setTypeface(null, 1);
        panel.addView(title);

        intervalText = new TextView(this);
        intervalText.setTextColor(Color.rgb(205,190,255));
        intervalText.setTextSize(15);
        intervalText.setPadding(0, dp(8), 0, dp(2));
        panel.addView(intervalText);

        intervalSeek = new SeekBar(this);
        intervalSeek.setMax(49);
        intervalSeek.setProgress(intervalMs - 1);
        panel.addView(intervalSeek, new LinearLayout.LayoutParams(dp(270), ViewGroup.LayoutParams.WRAP_CONTENT));
        intervalSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) setIntervalMs(progress + 1);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        LinearLayout intervalRow = new LinearLayout(this);
        intervalRow.setOrientation(LinearLayout.HORIZONTAL);
        intervalRow.setGravity(Gravity.CENTER_VERTICAL);
        Button minus = smallButton("−");
        minus.setOnClickListener(v -> setIntervalMs(intervalMs - 1));
        intervalRow.addView(minus, new LinearLayout.LayoutParams(dp(52), dp(42)));
        addSpacer(intervalRow, 8);
        Button plus = smallButton("+");
        plus.setOnClickListener(v -> setIntervalMs(intervalMs + 1));
        intervalRow.addView(plus, new LinearLayout.LayoutParams(dp(52), dp(42)));
        TextView range = label("  1–50 ms", 13, Color.LTGRAY);
        intervalRow.addView(range);
        panel.addView(intervalRow);

        durationText = new TextView(this);
        durationText.setTextColor(Color.rgb(205,190,255));
        durationText.setTextSize(15);
        durationText.setPadding(0, dp(12), 0, dp(2));
        panel.addView(durationText);

        durationSeek = new SeekBar(this);
        durationSeek.setMax(3600);
        durationSeek.setProgress(durationSeconds);
        panel.addView(durationSeek, new LinearLayout.LayoutParams(dp(270), ViewGroup.LayoutParams.WRAP_CONTENT));
        durationSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) setDurationSeconds(progress);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        LinearLayout durationRow = new LinearLayout(this);
        durationRow.setOrientation(LinearLayout.HORIZONTAL);
        durationRow.setGravity(Gravity.CENTER_VERTICAL);
        Button durationMinus = smallButton("−1s");
        durationMinus.setTextSize(12);
        durationMinus.setOnClickListener(v -> setDurationSeconds(durationSeconds - 1));
        durationRow.addView(durationMinus, new LinearLayout.LayoutParams(dp(62), dp(42)));
        addSpacer(durationRow, 6);
        Button durationPlus = smallButton("+1s");
        durationPlus.setTextSize(12);
        durationPlus.setOnClickListener(v -> setDurationSeconds(durationSeconds + 1));
        durationRow.addView(durationPlus, new LinearLayout.LayoutParams(dp(62), dp(42)));
        addSpacer(durationRow, 6);
        Button unlimited = smallButton("∞");
        unlimited.setOnClickListener(v -> setDurationSeconds(0));
        durationRow.addView(unlimited, new LinearLayout.LayoutParams(dp(50), dp(42)));
        panel.addView(durationRow);

        targetButton = wideButton("QUITAR");
        targetButton.setOnClickListener(v -> toggleTarget());
        LinearLayout.LayoutParams targetLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        targetLp.topMargin = dp(10);
        panel.addView(targetButton, targetLp);

        startStopButton = wideButton("INICIAR");
        startStopButton.setOnClickListener(v -> {
            if (running) stopClicking("Detenido");
            else startClicking();
        });
        LinearLayout.LayoutParams startLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        startLp.topMargin = dp(8);
        panel.addView(startStopButton, startLp);

        rateText = new TextView(this);
        rateText.setText("Arrastrá ⊕ directamente para moverlo.");
        rateText.setTextColor(Color.rgb(175,175,185));
        rateText.setTextSize(12);
        rateText.setPadding(0, dp(8), 0, 0);
        panel.addView(rateText);

        panelParams = overlayParams(dp(304), ViewGroup.LayoutParams.WRAP_CONTENT, true);
        panelParams.gravity = Gravity.TOP | Gravity.START;
        panelParams.x = dp(58);
        panelParams.y = dp(145);
        wm.addView(panel, panelParams);
        makePanelDraggableByTitle(title);
        refreshIntervalText();
        refreshDurationText();
    }

    private void createTarget() {
        if (target != null || wm == null) return;
        target = new TextView(this);
        target.setText("⊕");
        target.setTextSize(34);
        target.setTextColor(Color.rgb(255,95,95));
        target.setGravity(Gravity.CENTER);
        target.setBackground(circle(Color.argb(70,255,80,80), Color.argb(240,255,110,110), 2));

        int size = dp(52);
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
            removeView(target);
            target = null;
            targetParams = null;
            if (prefs != null) prefs.edit().putBoolean(KEY_TARGET_ENABLED, false).apply();
            if (rateText != null) rateText.setText("Objetivo quitado.");
        } else {
            if (prefs != null) prefs.edit().putBoolean(KEY_TARGET_ENABLED, true).apply();
            createTarget();
            if (rateText != null) rateText.setText("Arrastrá ⊕ directamente para moverlo.");
        }
        refreshTargetButton();
    }

    private void refreshTargetButton() {
        if (targetButton == null) return;
        targetButton.setText(target == null ? "AGREGAR OBJETIVO" : "QUITAR");
        if (startStopButton != null && !running) startStopButton.setEnabled(target != null);
    }

    private void startClicking() {
        if (target == null || targetParams == null || running) return;
        saveTargetCenter();
        running = true;
        gestureInFlight = false;
        totalCompleted = 0;
        attemptsThisWindow = 0;
        completedThisWindow = 0;
        rateWindowStart = SystemClock.uptimeMillis();
        stopAtUptime = durationSeconds > 0
                ? SystemClock.uptimeMillis() + durationSeconds * 1000L
                : 0L;

        setTargetTouchable(false);
        target.setAlpha(0.55f);
        startStopButton.setText("DETENER");
        targetButton.setEnabled(false);
        intervalSeek.setEnabled(false);
        durationSeek.setEnabled(false);
        rateText.setText(durationSeconds == 0 ? "Ejecutando…" : "Ejecutando durante " + durationSeconds + " s…");

        handler.removeCallbacks(nextTapRunnable);
        handler.post(nextTapRunnable);
    }

    private void stopClicking(String message) {
        running = false;
        handler.removeCallbacks(nextTapRunnable);
        gestureInFlight = false;
        stopAtUptime = 0L;
        if (startStopButton != null) startStopButton.setText("INICIAR");
        if (targetButton != null) targetButton.setEnabled(true);
        if (intervalSeek != null) intervalSeek.setEnabled(true);
        if (durationSeek != null) durationSeek.setEnabled(true);
        if (target != null) {
            setTargetTouchable(true);
            target.setAlpha(1f);
        }
        if (rateText != null) rateText.setText(message + " · total: " + totalCompleted + " toques");
        refreshTargetButton();
    }

    private final Runnable nextTapRunnable = new Runnable() {
        @Override public void run() {
            dispatchNextTap();
        }
    };

    private void dispatchNextTap() {
        if (!running || gestureInFlight || targetParams == null) return;

        long now = SystemClock.uptimeMillis();
        if (stopAtUptime > 0 && now >= stopAtUptime) {
            stopClicking("Finalizado");
            return;
        }

        float x = targetParams.x + targetParams.width / 2f;
        float y = targetParams.y + targetParams.height / 2f;
        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(path, 0, 1);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();

        attemptsThisWindow++;
        gestureInFlight = true;
        boolean accepted = dispatchGesture(gesture, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gestureDescription) {
                super.onCompleted(gestureDescription);
                gestureInFlight = false;
                if (!running) return;
                totalCompleted++;
                completedThisWindow++;
                updateRateText();
                scheduleNextTap();
            }

            @Override
            public void onCancelled(GestureDescription gestureDescription) {
                super.onCancelled(gestureDescription);
                gestureInFlight = false;
                if (!running) return;
                updateRateText();
                scheduleNextTap();
            }
        }, handler);

        if (!accepted) {
            gestureInFlight = false;
            updateRateText();
            scheduleNextTap();
        }
    }

    private void scheduleNextTap() {
        if (!running) return;
        long delay = intervalMs;
        if (stopAtUptime > 0) {
            long remaining = stopAtUptime - SystemClock.uptimeMillis();
            if (remaining <= 0) {
                stopClicking("Finalizado");
                return;
            }
            delay = Math.min(delay, remaining);
        }
        handler.postDelayed(nextTapRunnable, Math.max(1, delay));
    }

    private void updateRateText() {
        long now = SystemClock.uptimeMillis();
        if (now - rateWindowStart < 1000) return;
        long remaining = stopAtUptime > 0 ? Math.max(0, stopAtUptime - now) : -1;
        String remainingText = remaining >= 0 ? " · quedan " + ((remaining + 999) / 1000) + " s" : "";
        if (rateText != null) {
            rateText.setText("Completados: " + completedThisWindow + "/s · intentos: " + attemptsThisWindow + "/s" + remainingText);
        }
        attemptsThisWindow = 0;
        completedThisWindow = 0;
        rateWindowStart = now;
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
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        targetParams.x = startX + Math.round(event.getRawX() - downX);
                        targetParams.y = startY + Math.round(event.getRawY() - downY);
                        clampToScreen(targetParams);
                        wm.updateViewLayout(target, targetParams);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        saveTargetCenter();
                        if (rateText != null) rateText.setText("Objetivo guardado. Listo para iniciar.");
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    private void makeDraggable(View view, WindowManager.LayoutParams params, boolean clickTogglesPanel) {
        view.setOnTouchListener(new View.OnTouchListener() {
            int startX, startY;
            float downX, downY;
            boolean moved;

            @Override public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = params.x;
                        startY = params.y;
                        downX = event.getRawX();
                        downY = event.getRawY();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - downX;
                        float dy = event.getRawY() - downY;
                        if (Math.abs(dx) > dp(5) || Math.abs(dy) > dp(5)) moved = true;
                        params.x = startX + Math.round(dx);
                        params.y = startY + Math.round(dy);
                        clampToScreen(params);
                        wm.updateViewLayout(view, params);
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved && clickTogglesPanel && panel != null) {
                            panel.setVisibility(panel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    private void makePanelDraggableByTitle(View title) {
        title.setOnTouchListener(new View.OnTouchListener() {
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

    private void refreshIntervalText() {
        if (intervalText != null) {
            intervalText.setText("Intervalo: " + intervalMs + " ms · teórico: " + Math.round(1000f / intervalMs) + "/s");
        }
    }

    private void refreshDurationText() {
        if (durationText == null) return;
        if (durationSeconds == 0) durationText.setText("Duración: sin límite (hasta DETENER)");
        else durationText.setText("Duración: " + durationSeconds + " s");
    }

    private WindowManager.LayoutParams overlayParams(int width, int height, boolean touchable) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        if (!touchable) flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        return new WindowManager.LayoutParams(
                width,
                height,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                flags,
                PixelFormat.TRANSLUCENT
        );
    }

    private Button smallButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(22);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setPadding(0, 0, 0, 0);
        b.setBackground(roundRect(Color.rgb(60,61,72), 13, Color.TRANSPARENT, 0));
        return b;
    }

    private Button wideButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(14);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setBackground(roundRect(Color.rgb(75,48,135), 16, Color.TRANSPARENT, 0));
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
        TextView spacer = new TextView(this);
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
        removeView(bubble);
        removeView(panel);
        removeView(target);
        bubble = null;
        panel = null;
        target = null;
        bubbleParams = null;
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
