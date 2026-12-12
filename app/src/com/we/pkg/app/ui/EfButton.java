package com.we.pkg.app.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Rect;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.animation.PathInterpolator;
import android.widget.TextView;

/**
 * Endfield button: bottom-right cut corner, square, no ripple, no shadow.
 * PRIMARY rests as a signal block (touch: the primary action is yellow at rest);
 * SECONDARY rests as a chip and the signal wipes in from the left on press.
 * Disabled = hatch + ink2, never a dimmed signal block.
 */
public class EfButton extends TextView {
    public static final int PRIMARY = 0;
    public static final int SECONDARY = 1;

    private final int style;
    private final EfShape shape = new EfShape();
    private final int density;
    private ValueAnimator anim;

    public EfButton(Context c, String label, int style, float textSp, int minHeightDp) {
        super(c);
        this.style = style;
        density = Math.max(1, Math.round(c.getResources().getDisplayMetrics().density));
        float cut = 8f * density;
        shape.cut(EfShape.CUT_BR, cut);
        setBackground(shape);
        setText(label);
        setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        setTypeface(ThemeX.uiBold());
        setGravity(Gravity.CENTER);
        setSingleLine(true);
        setEllipsize(android.text.TextUtils.TruncateAt.END);
        setIncludeFontPadding(false);
        setMinHeight(ThemeX.px(c, Math.max(48, minHeightDp)));
        setPadding(ThemeX.px(c, 12), 0, ThemeX.px(c, 12) + Math.round(cut), 0);
        setClickable(true);
        setFocusable(true);
        setContentDescription(label);
        applyState();
    }

    /** 长文案允许折成两行（仍居中）；默认单行省略。 */
    public void allowTwoLines() {
        setSingleLine(false);
        setMaxLines(2);
        setEllipsize(null);
    }

    private void applyState() {
        Context c = getContext();
        boolean on = isEnabled();
        boolean focus = isFocused();
        if (style == PRIMARY) {
            shape.fill(on ? ThemeX.SIGNAL : ThemeX.CHIP);
            setTextColor(on ? ThemeX.ON_SIGNAL : ThemeX.INK2);
            shape.stroke(focus ? ThemeX.ON_SIGNAL : 0, focus ? ThemeX.px(c, 1.5f) : 0f);
        } else {
            shape.fill(ThemeX.CHIP);
            setTextColor(on ? ThemeX.INK : ThemeX.INK2);
            shape.stroke(focus ? ThemeX.SIGNAL : ThemeX.RULE, ThemeX.px(c, focus ? 1.5f : 1f));
        }
        shape.hatch(!on, ThemeX.HATCH_INK, ThemeX.px(c, 9.2f));
        invalidate();
    }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        applyState();
    }

    /** The disabled look is the hatch + ink2 label; dimming the whole block would read as a different state. */
    @Override public void setAlpha(float alpha) {
        super.setAlpha(1f);
    }

    @Override protected void onFocusChanged(boolean focused, int direction, Rect previouslyFocusedRect) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect);
        applyState();
    }

    @Override public boolean performClick() {
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        return super.performClick();
    }

    private void press(boolean down) {
        if (!isEnabled()) return;
        if (anim != null) anim.cancel();
        shape.setWipeColor(style == PRIMARY ? 0x1F161616 : ThemeX.SIGNAL);
        if (!ThemeX.motionOn(getContext())) {
            shape.setWipe(down ? 1f : 0f);
            applyState();
            return;
        }
        if (down) setTextColor(ThemeX.ON_SIGNAL);
        anim = ValueAnimator.ofFloat(shape.getWipe(), down ? 1f : 0f);
        anim.setDuration(down ? 100 : 280);
        anim.setInterpolator(new PathInterpolator(0.7f, 0f, 0.2f, 1f));
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                shape.setWipe(((Float) a.getAnimatedValue()).floatValue());
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) {
                shape.setWipe(0f);
                applyState();
            }
        });
        anim.start();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        boolean handled = super.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                press(true);
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                press(false);
                break;
            default:
                break;
        }
        return handled;
    }
}
