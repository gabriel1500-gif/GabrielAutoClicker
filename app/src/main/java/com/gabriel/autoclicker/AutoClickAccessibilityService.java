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
    private static final String KEY_TARGET_X = "target_x";
    private static final String KEY_TARGET_Y = "target_y";
    private static final String KEY_HAS_TARGET = "has_target";

    private static volatile AutoClickAccessibilityService instance;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private SharedPreferences prefs;

    private TextView bubble;
    private LinearLayout panel;
    private TextView target;
    private TextView intervalText;
    private TextView rateText;
    private Button startStopButton;
    private Button moveTargetButton;
    private SeekBar intervalSeek;

    private WindowManager.LayoutParams bubbleParams;
    private WindowManager.LayoutParams panelParams;
    private WindowManager.LayoutParams targetParams;

    private int intervalMs = 20;
    private boolean running;
    private boolean editTarget;
    private boolean controlsVisible;
    private long nextTickUptime;
    private long rateWindowStart;
    private int attemptsThisSecond;
    private int acceptedThisSecond;

    public static AutoClickAccessibilityService getInstance() { return instance; }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        intervalMs = clampInterval(prefs.getInt(KEY_INTERVAL, 20));
        handler.post(this::showControls);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() { stopClicking(); }

    @Override
    public void onDestroy() {
        stopClicking();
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

    public void showControls() {
        if (wm == null || controlsVisible) return;
        createBubble();
        createPanel();
        createTarget();
        controlsVisible = true;
    }

    public void hideControls() {
        stopClicking();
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
        intervalText.setPadding(0, dp(8), 0, dp(4));
        panel.addView(intervalText);

        intervalSeek = new SeekBar(this);
        intervalSeek.setMax(49);
        intervalSeek.setProgress(intervalMs - 1);
        panel.addView(intervalSeek, new LinearLayout.LayoutParams(dp(250), ViewGroup.LayoutParams.WRAP_CONTENT));
        intervalSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) setIntervalMs(progress + 1);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        quickRow.setGravity(Gravity.CENTER_VERTICAL);

        Button minus = smallButton("−");
        minus.setOnClickListener(v -> setIntervalMs(intervalMs - 1));
        quickRow.addView(minus, new LinearLayout.LayoutParams(dp(52), dp(44)));
        TextView spacer = new TextView(this);
        quickRow.addView(spacer, new LinearLayout.LayoutParams(dp(8), 1));
        Button plus = smallButton("+");
        plus.setOnClickListener(v -> setIntervalMs(intervalMs + 1));
        quickRow.addView(plus, new LinearLayout.LayoutParams(dp(52), dp(44)));
        TextView range = new TextView(this);
        range.setText("  1–50 ms");
        range.setTextColor(Color.LTGRAY);
        range.setTextSize(13);
        quickRow.addView(range);
        panel.addView(quickRow);

        moveTargetButton = wideButton("MOVER OBJETIVO ⊕");
        moveTargetButton.setOnClickListener(v -> toggleTargetEdit());
        LinearLayout.LayoutParams moveLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        moveLp.topMargin = dp(10);
        panel.addView(moveTargetButton, moveLp);

        startStopButton = wideButton("INICIAR");
        startStopButton.setOnClickListener(v -> { if (running) stopClicking(); else startClicking(); });
        LinearLayout.LayoutParams startLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        startLp.topMargin = dp(8);
        panel.addView(startStopButton, startLp);

        rateText = new TextView(this);
        rateText.setText("Listo");
        rateText.setTextColor(Color.rgb(175,175,185));
        rateText.setTextSize(12);
        rateText.setPadding(0, dp(8), 0, 0);
        panel.addView(rateText);

        panelParams = overlayParams(dp(286), ViewGroup.LayoutParams.WRAP_CONTENT, true);
        panelParams.gravity = Gravity.TOP | Gravity.START;
        panelParams.x = dp(64);
        panelParams.y = dp(205);
        wm.addView(panel, panelParams);
        makePanelDraggableByTitle(title);
        refreshIntervalText();
    }

    private void createTarget() {
        target = new TextView(this);
        target.setText("⊕");
        target.setTextSize(34);
        target.setTextColor(Color.rgb(255,95,95));
        target.setGravity(Gravity.CENTER);
        target.setBackground(circle(Color.argb(70,255,80,80), Color.argb(240,255,110,110), 2));

        int size = dp(52);
        targetParams = overlayParams(size, size, true);
        targetParams.gravity = Gravity.TOP | Gravity.START;

        if (prefs.getBoolean(KEY_HAS_TARGET, false)) {
            targetParams.x = prefs.getInt(KEY_TARGET_X, dp(250)) - size / 2;
            targetParams.y = prefs.getInt(KEY_TARGET_Y, dp(500)) - size / 2;
        } else {
            targetParams.x = getResources().getDisplayMetrics().widthPixels / 2 - size / 2;
            targetParams.y = getResources().getDisplayMetrics().heightPixels / 2 - size / 2;
        }
        clampToScreen(targetParams);
        wm.addView(target, targetParams);
        makeTargetDraggable();
        setTargetTouchable(false);
        target.setAlpha(0.65f);
    }

    private void toggleTargetEdit() {
        if (running) return;
        editTarget = !editTarget;
        setTargetTouchable(editTarget);
        target.setAlpha(editTarget ? 1f : 0.65f);
        moveTargetButton.setText(editTarget ? "GUARDAR POSICIÓN" : "MOVER OBJETIVO ⊕");
        rateText.setText(editTarget ? "Arrastrá ⊕ al punto exacto." : "Objetivo guardado.");
        if (!editTarget) saveTargetCenter();
    }

    private void startClicking() {
        if (target == null) return;
        if (editTarget) {
            editTarget = false;
            saveTargetCenter();
            setTargetTouchable(false);
            target.setAlpha(0.65f);
            moveTargetButton.setText("MOVER OBJETIVO ⊕");
        }
        running = true;
        startStopButton.setText("DETENER");
        moveTargetButton.setEnabled(false);
        attemptsThisSecond = 0;
        acceptedThisSecond = 0;
        rateWindowStart = SystemClock.uptimeMillis();
        nextTickUptime = SystemClock.uptimeMillis();
        handler.removeCallbacks(clickLoop);
        handler.post(clickLoop);
    }

    private void stopClicking() {
        running = false;
        handler.removeCallbacks(clickLoop);
        if (startStopButton != null) startStopButton.setText("INICIAR");
        if (moveTargetButton != null) moveTargetButton.setEnabled(true);
        if (rateText != null) rateText.setText("Detenido");
    }

    private final Runnable clickLoop = new Runnable() {
        @Override public void run() {
            if (!running) return;
            attemptsThisSecond++;
            if (dispatchTapAtTarget()) acceptedThisSecond++;

            long now = SystemClock.uptimeMillis();
            if (now - rateWindowStart >= 1000) {
                if (rateText != null) rateText.setText("Enviados: " + acceptedThisSecond + "/s · intentos: " + attemptsThisSecond + "/s");
                attemptsThisSecond = 0;
                acceptedThisSecond = 0;
                rateWindowStart = now;
            }

            nextTickUptime += intervalMs;
            if (nextTickUptime < now) nextTickUptime = now;
            handler.postAtTime(this, nextTickUptime);
        }
    };

    private boolean dispatchTapAtTarget() {
        if (targetParams == null) return false;
        float x = targetParams.x + targetParams.width / 2f;
        float y = targetParams.y + targetParams.height / 2f;
        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(path, 0, 1);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
        return dispatchGesture(gesture, null, null);
    }

    private void makeTargetDraggable() {
        target.setOnTouchListener(new View.OnTouchListener() {
            int startX, startY; float downX, downY;
            @Override public boolean onTouch(View v, MotionEvent event) {
                if (!editTarget || running) return false;
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = targetParams.x; startY = targetParams.y;
                        downX = event.getRawX(); downY = event.getRawY(); return true;
                    case MotionEvent.ACTION_MOVE:
                        targetParams.x = startX + Math.round(event.getRawX() - downX);
                        targetParams.y = startY + Math.round(event.getRawY() - downY);
                        clampToScreen(targetParams);
                        wm.updateViewLayout(target, targetParams); return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        saveTargetCenter(); return true;
                    default: return false;
                }
            }
        });
    }

    private void makeDraggable(View view, WindowManager.LayoutParams params, boolean clickTogglesPanel) {
        view.setOnTouchListener(new View.OnTouchListener() {
            int startX, startY; float downX, downY; boolean moved;
            @Override public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = params.x; startY = params.y;
                        downX = event.getRawX(); downY = event.getRawY(); moved = false; return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - downX, dy = event.getRawY() - downY;
                        if (Math.abs(dx) > dp(5) || Math.abs(dy) > dp(5)) moved = true;
                        params.x = startX + Math.round(dx); params.y = startY + Math.round(dy);
                        clampToScreen(params); wm.updateViewLayout(view, params); return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved && clickTogglesPanel && panel != null)
                            panel.setVisibility(panel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                        return true;
                    default: return false;
                }
            }
        });
    }

    private void makePanelDraggableByTitle(View title) {
        title.setOnTouchListener(new View.OnTouchListener() {
            int startX, startY; float downX, downY;
            @Override public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = panelParams.x; startY = panelParams.y;
                        downX = event.getRawX(); downY = event.getRawY(); return true;
                    case MotionEvent.ACTION_MOVE:
                        panelParams.x = startX + Math.round(event.getRawX() - downX);
                        panelParams.y = startY + Math.round(event.getRawY() - downY);
                        clampToScreen(panelParams); wm.updateViewLayout(panel, panelParams); return true;
                    default: return false;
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
        prefs.edit().putBoolean(KEY_HAS_TARGET, true)
                .putInt(KEY_TARGET_X, targetParams.x + targetParams.width / 2)
                .putInt(KEY_TARGET_Y, targetParams.y + targetParams.height / 2).apply();
    }

    private void refreshIntervalText() {
        if (intervalText != null) intervalText.setText("Intervalo: " + intervalMs + " ms · teórico: " + Math.round(1000f / intervalMs) + "/s");
    }

    private WindowManager.LayoutParams overlayParams(int width, int height, boolean touchable) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE |
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN |
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        if (!touchable) flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        return new WindowManager.LayoutParams(width, height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT);
    }

    private Button smallButton(String label) {
        Button b = new Button(this);
        b.setText(label); b.setTextSize(22); b.setTextColor(Color.WHITE); b.setAllCaps(false); b.setPadding(0,0,0,0);
        b.setBackground(roundRect(Color.rgb(60,61,72), 13, Color.TRANSPARENT, 0));
        return b;
    }

    private Button wideButton(String label) {
        Button b = new Button(this);
        b.setText(label); b.setTextSize(14); b.setTextColor(Color.WHITE); b.setAllCaps(false);
        b.setBackground(roundRect(Color.rgb(75,48,135), 16, Color.TRANSPARENT, 0));
        return b;
    }

    private GradientDrawable circle(int fill, int stroke, int strokeDp) {
        GradientDrawable g = new GradientDrawable(); g.setShape(GradientDrawable.OVAL); g.setColor(fill); g.setStroke(dp(strokeDp), stroke); return g;
    }

    private GradientDrawable roundRect(int fill, int radiusDp, int stroke, int strokeDp) {
        GradientDrawable g = new GradientDrawable(); g.setShape(GradientDrawable.RECTANGLE); g.setColor(fill); g.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) g.setStroke(dp(strokeDp), stroke); return g;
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
        removeView(bubble); removeView(panel); removeView(target);
        bubble = null; panel = null; target = null; controlsVisible = false;
    }

    private void removeView(View view) {
        if (view == null || wm == null) return;
        try { wm.removeView(view); } catch (Exception ignored) {}
    }

    private int clampInterval(int value) { return Math.max(1, Math.min(50, value)); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
