package com.zhensjoke.talker;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.LinearInterpolator;

final class BallView extends View {
    static final String IDLE = "idle";
    static final String HOLD = "hold";
    static final String SEND = "send";
    static final String DONE = "done";
    static final String FAIL = "fail";

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();

    private int style;
    private int color = Color.parseColor("#1E8E3E");
    private int textColor = Color.WHITE;
    private float textSizePx = 20f;
    private boolean iconMode;
    private String state = IDLE;
    private float phase;
    private ValueAnimator animator;

    BallView(Context context) {
        super(context);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setFakeBoldText(true);
    }

    void applyLook(SharedPreferences sp) {
        style = BallLook.style(sp);
        int colorIndex = BallLook.color(sp);
        color = Color.parseColor(BallLook.COLORS[colorIndex]);
        boolean lightFill = colorIndex == 5 && style != 2;
        textColor = style == 2 ? color : (lightFill ? Color.parseColor("#1B2430") : Color.WHITE);
        textSizePx = BallLook.textSize(sp) * getResources().getDisplayMetrics().scaledDensity;
        iconMode = BallLook.iconMode(sp);
        setAlpha(BallLook.alpha(sp) / 100f);
        syncAnimator();
        invalidate();
    }

    void setState(String next) {
        String value = next == null ? IDLE : next;
        if (!value.equals(state)) stopAnim();
        state = value;
        syncAnimator();
        invalidate();
    }

    void stopAnim() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopAnim();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        float inset = style == 2 ? dp(4) : 0;
        box.set(inset, inset, w - inset, h - inset);
        fill.setStyle(Paint.Style.FILL);
        if (style == 2) {
            fill.setColor(Color.TRANSPARENT);
            stroke.setColor(color);
            stroke.setStrokeWidth(dp(6));
            drawShape(canvas, stroke);
        } else {
            fill.setColor(color);
            drawShape(canvas, fill);
        }

        if (iconMode) drawIcon(canvas, w, h);
        else drawLabel(canvas, w, h);
    }

    private void drawShape(Canvas canvas, Paint paint) {
        if (style == 1) canvas.drawRoundRect(box, dp(22), dp(22), paint);
        else if (style == 3) canvas.drawRoundRect(box, box.height() / 2f, box.height() / 2f, paint);
        else canvas.drawOval(box, paint);
    }

    private void drawLabel(Canvas canvas, float w, float h) {
        textPaint.setColor(textColor);
        textPaint.setTextSize(textSizePx);
        String label = textFor(state);
        String[] lines = label.split("\n");
        float lineH = textPaint.getFontSpacing();
        float total = lineH * lines.length;
        float y = h / 2f - total / 2f - textPaint.ascent();
        for (String line : lines) {
            canvas.drawText(line, w / 2f, y, textPaint);
            y += lineH;
        }
    }

    private void drawIcon(Canvas canvas, float w, float h) {
        float size = Math.min(w, h) * 0.62f;
        float left = (w - size) / 2f;
        float top = (h - size) / 2f;
        canvas.save();
        canvas.translate(left, top);
        canvas.scale(size / 64f, size / 64f);
        stroke.setColor(textColor);
        fill.setColor(textColor);
        if (HOLD.equals(state)) drawMic(canvas, true);
        else if (SEND.equals(state)) drawSend(canvas);
        else if (DONE.equals(state)) drawSpeaker(canvas, true);
        else if (FAIL.equals(state)) drawSpeaker(canvas, false);
        else drawMic(canvas, false);
        canvas.restore();
    }

    private void drawMic(Canvas canvas, boolean animated) {
        float scale = animated ? 1f + 0.08f * (float) Math.sin(phase * Math.PI * 2) : 1f;
        if (animated) {
            drawPulseRing(canvas, 32, 30, 22, phase);
            drawPulseRing(canvas, 32, 30, 22, (phase + 0.35f) % 1f);
        }
        canvas.save();
        canvas.scale(scale, scale, 32, 32);
        fill.setStyle(Paint.Style.FILL);
        canvas.drawRoundRect(new RectF(24, 4, 40, 32), 8, 8, fill);
        stroke.setStrokeWidth(4.5f);
        canvas.drawArc(new RectF(15, 12, 49, 42), 12, 156, false, stroke);
        stroke.setStrokeCap(Paint.Cap.BUTT);
        canvas.drawLine(32, 44.2f, 32, 50.6f, stroke);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawLine(21, 52.6f, 43, 52.6f, stroke);
        canvas.restore();
    }

    private void drawPulseRing(Canvas canvas, float cx, float cy, float base, float t) {
        stroke.setStrokeWidth(2.5f);
        stroke.setAlpha(Math.round(180 * (1f - t)));
        float r = base * (0.72f + 0.56f * t);
        canvas.drawCircle(cx, cy, r, stroke);
        stroke.setAlpha(255);
    }

    private void drawSend(Canvas canvas) {
        stroke.setStrokeWidth(4);
        stroke.setAlpha(70);
        canvas.drawCircle(32, 32, 22, stroke);
        stroke.setAlpha(255);
        canvas.save();
        canvas.rotate(phase * 360f, 32, 32);
        canvas.drawArc(new RectF(10, 10, 54, 54), -80, 110, false, stroke);
        canvas.restore();
        float dy = (float) Math.sin(phase * Math.PI * 2) * 3.2f;
        canvas.save();
        canvas.translate(0, dy);
        stroke.setStrokeWidth(5);
        canvas.drawLine(32, 42, 32, 22, stroke);
        canvas.drawLine(23, 30, 32, 20, stroke);
        canvas.drawLine(41, 30, 32, 20, stroke);
        canvas.restore();
    }

    private void drawSpeaker(Canvas canvas, boolean animated) {
        fill.setStyle(Paint.Style.FILL);
        android.graphics.Path horn = new android.graphics.Path();
        horn.moveTo(10, 26);
        horn.lineTo(20, 26);
        horn.lineTo(34, 16);
        horn.lineTo(34, 48);
        horn.lineTo(20, 38);
        horn.lineTo(10, 38);
        horn.close();
        canvas.drawPath(horn, fill);
        stroke.setStrokeWidth(4);
        drawWave(canvas, 40, 24, 16, animated ? waveAlpha(0f) : 255);
        drawWave(canvas, 46, 18, 28, animated ? waveAlpha(0.18f) : 180);
        drawWave(canvas, 52, 12, 40, animated ? waveAlpha(0.36f) : 120);
    }

    private void drawWave(Canvas canvas, float x, float y, float height, int alpha) {
        stroke.setAlpha(alpha);
        canvas.drawArc(new RectF(x - 8, y, x + 10, y + height), -70, 140, false, stroke);
        stroke.setAlpha(255);
    }

    private int waveAlpha(float delay) {
        float t = (phase + delay) % 1f;
        float wave = (float) Math.sin(t * Math.PI);
        return Math.round(70 + 185 * wave);
    }

    private void syncAnimator() {
        boolean need = iconMode && (HOLD.equals(state) || SEND.equals(state) || DONE.equals(state));
        if (!need) {
            stopAnim();
            phase = 0f;
            return;
        }
        if (animator != null && animator.isRunning()) return;
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(SEND.equals(state) ? 900 : 1200);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            phase = (Float) a.getAnimatedValue();
            invalidate();
        });
        animator.start();
    }

    private String textFor(String s) {
        if (HOLD.equals(s)) return "录音中\n松手播";
        if (SEND.equals(s)) return "发送中";
        if (DONE.equals(s)) return "已播出";
        if (FAIL.equals(s)) return "失败";
        return style == 3 ? "按住说话" : "按住\n说话";
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
