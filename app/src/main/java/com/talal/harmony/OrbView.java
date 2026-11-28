package com.talal.harmony;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;

/**
 * The big orb on the main screen. Violet and calm when off, gold and glowing when on.
 * Two thin rings slowly orbit around it.
 */
public class OrbView extends View {
    private static final int GOLD = 0xFFF2D16B;
    private static final int VIOLET = 0xFF8E6BD8;

    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint core = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();

    private boolean active;
    private float mix;      // 0 = violet/off, 1 = gold/on
    private float spin;     // 0..1, ring rotation
    private float breath;   // 0..1, glow pulse
    private float press = 1f;

    private final ValueAnimator loop;
    private ValueAnimator mixAnim;

    public OrbView(Context c, AttributeSet a) {
        super(c, a);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeCap(Paint.Cap.ROUND);
        setClickable(true);
        setFocusable(true);
        setContentDescription("Turn Harmony on or off");

        loop = ValueAnimator.ofFloat(0f, 1f);
        loop.setDuration(12_000);
        loop.setRepeatCount(ValueAnimator.INFINITE);
        loop.setInterpolator(new LinearInterpolator());
        loop.addUpdateListener(an -> {
            spin = (float) an.getAnimatedValue();
            breath = (float) (0.5 + 0.5 * Math.sin(spin * Math.PI * 2 * 4)); // 4 breaths per loop
            invalidate();
        });
    }

    public void setActive(boolean on, boolean animate) {
        if (on == active) return;
        active = on;
        if (mixAnim != null) mixAnim.cancel();
        if (!animate) {
            mix = on ? 1f : 0f;
            invalidate();
            return;
        }
        mixAnim = ValueAnimator.ofFloat(mix, on ? 1f : 0f);
        mixAnim.setDuration(700);
        mixAnim.setInterpolator(new DecelerateInterpolator());
        mixAnim.addUpdateListener(an -> { mix = (float) an.getAnimatedValue(); invalidate(); });
        mixAnim.start();
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); loop.start(); }

    @Override protected void onDetachedFromWindow() { loop.cancel(); super.onDetachedFromWindow(); }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_DOWN) animatePress(0.94f);
        else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) animatePress(1f);
        return super.onTouchEvent(e);
    }

    private void animatePress(float to) {
        ValueAnimator a = ValueAnimator.ofFloat(press, to);
        a.setDuration(160);
        a.addUpdateListener(an -> { press = (float) an.getAnimatedValue(); invalidate(); });
        a.start();
    }

    private static int blend(int a, int b, float t) {
        int r = (int) (Color.red(a) + (Color.red(b) - Color.red(a)) * t);
        int g = (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * t);
        int bl = (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t);
        return Color.rgb(r, g, bl);
    }

    private static int alpha(int c, float a) {
        return (Math.max(0, Math.min(255, (int) (a * 255))) << 24) | (c & 0xFFFFFF);
    }

    @Override
    protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float r = Math.min(getWidth(), getHeight()) / 2f * 0.48f * press;
        int col = blend(VIOLET, GOLD, mix);

        // soft glow, stronger and pulsing when on
        float glowStrength = 0.18f + mix * (0.30f + 0.20f * breath);
        float glowR = r * (1.9f + 0.15f * breath * mix);
        glow.setShader(new RadialGradient(cx, cy, glowR,
                new int[]{alpha(col, glowStrength), alpha(col, glowStrength * 0.35f), 0},
                new float[]{0.35f, 0.65f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, glowR, glow);

        // orbiting rings
        float density = getResources().getDisplayMetrics().density;
        drawRing(c, cx, cy, r * 1.32f, spin * 360f, col, 0.55f + 0.3f * mix, 1.6f * density);
        drawRing(c, cx, cy, r * 1.52f, -spin * 540f + 40f, col, 0.30f + 0.25f * mix, 1.2f * density);

        // the button: a dark disc, lit slightly from the top, tinted by the current colour
        int top = blend(0xFF2A2C3B, col, 0.10f + 0.10f * mix);
        int bottom = blend(0xFF12131A, col, 0.04f * mix);
        core.setShader(new RadialGradient(cx, cy - r * 0.6f, r * 1.8f,
                new int[]{top, bottom}, null, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r, core);

        // thin coloured edge
        ring.setStrokeWidth(2f * density);
        ring.setColor(alpha(col, 0.45f + 0.35f * mix));
        c.drawCircle(cx, cy, r - density, ring);

        // power symbol: an open circle with a line through the gap at the top
        float pr = r * 0.36f;
        float sw = r * 0.085f;
        ring.setStrokeWidth(sw);
        ring.setColor(alpha(col, 0.75f + 0.25f * mix));
        oval.set(cx - pr, cy - pr, cx + pr, cy + pr);
        c.drawArc(oval, -60f, 300f, false, ring);   // gap centred on the top (-90°)
        c.drawLine(cx, cy - pr * 1.35f, cx, cy - pr * 0.25f, ring);
    }

    private void drawRing(Canvas c, float cx, float cy, float rr, float start, int col, float a, float width) {
        ring.setStrokeWidth(width);
        ring.setColor(alpha(col, a));
        oval.set(cx - rr, cy - rr, cx + rr, cy + rr);
        for (int i = 0; i < 3; i++) c.drawArc(oval, start + i * 120f, 78f, false, ring);
    }
}
