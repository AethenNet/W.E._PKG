package com.we.pkg.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;

/**
 * 单行左滑删除容器（自定义 ViewGroup）。
 *
 * - 只包一条历史记录行；横向拖动时内容跟随手指左移，背后露出斜线纹 + 「删除」；
 * - 删除背景层默认完全不可见，拖动时 alpha 随位移在约 40dp 内从 0 渐变到 1，回弹结束后立即隐藏；
 * - dx > dy*1.5 才拦截横向手势，纵向滚动留给外层 ScrollView；
 * - 判定为横向后禁用父级拦截（requestDisallowInterceptTouchEvent），整个拖动/回弹/滑出期间保持，
 *   回弹结束或滑出回调后恢复；纵向手势不禁用，正常滚动；
 * - 松手位移 < 行宽*30% 回弹，否则滑出并回调 onSwiped(row, index)；
 * - 裁剪子视图到自身边界，避免拖动时溢出到相邻行；未横向拖动时不拦截点击。
 */
public class SwipeDeleteRow extends ViewGroup {
    public interface OnSwiped {
        void onSwiped(SwipeDeleteRow row, int index);
    }

    /** 删除背景在这么多 dp 的位移内淡入到完全不透明。 */
    private static final float BACKDROP_FADE_DP = 40f;

    private final float density;
    private final int touchSlop;
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hatchPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rulePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final PathInterpolator mech = new PathInterpolator(0.7f, 0f, 0.2f, 1f);

    private int index;
    private OnSwiped listener;
    private View content;
    private float downX, downY;
    private boolean dragging;
    private boolean locked;
    private boolean animating;
    private boolean disallowParent;
    private float translation;
    /** 背景层只在拖动/回弹/滑出期间显示，静止时完全不画。 */
    private boolean showBackdrop;
    private float backdropAlpha;

    public SwipeDeleteRow(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        textPaint.setTextAlign(Paint.Align.RIGHT);
        textPaint.setTextSize(14f * density);
        textPaint.setTypeface(ThemeX.uiBold());
        rulePaint.setStyle(Paint.Style.STROKE);
        rulePaint.setStrokeWidth(Math.max(1f, density));
        hatchPaint.setStrokeWidth(1.5f * density);
        setWillNotDraw(false);
        setClipChildren(true);
    }

    public void setIndex(int i) { index = i; }

    public int getIndex() { return index; }

    public void setOnSwiped(OnSwiped l) { listener = l; }

    public boolean isLocked() { return locked; }

    /** 标记为已滑出/已删除，后续手势直接忽略；背景在整个滑出过程中保持可见。 */
    public void lock() {
        locked = true;
        setBackdrop(true, 1f);
        if (content != null) content.setTranslationX(-getWidth());
    }

    @Override public void addView(View child, int index, ViewGroup.LayoutParams params) {
        super.addView(child, index, params);
        content = child;
    }

    /** 横向手势期间禁止父级 ScrollView 拦截，保证快速滑动不被中断。 */
    private void setParentDisallow(boolean disallow) {
        if (disallowParent == disallow) return;
        disallowParent = disallow;
        android.view.ViewParent parent = getParent();
        if (parent != null) parent.requestDisallowInterceptTouchEvent(disallow);
    }

    @Override protected void onDetachedFromWindow() {
        setParentDisallow(false);
        super.onDetachedFromWindow();
    }

    private void setBackdrop(boolean show, float alpha) {
        boolean changed = showBackdrop != show || Math.abs(backdropAlpha - alpha) > 0.01f;
        showBackdrop = show;
        backdropAlpha = Math.max(0f, Math.min(1f, alpha));
        if (changed) invalidate();
    }

    private static int scaleAlpha(int color, float factor) {
        int a = Math.round(((color >>> 24) & 0xFF) * Math.max(0f, Math.min(1f, factor)));
        return (color & 0x00FFFFFF) | (a << 24);
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int h = 0;
        if (getChildCount() > 0) {
            View c = getChildAt(0);
            // 历史列表在 ScrollView 里，父高度是 UNSPECIFIED：子行必须按 UNSPECIFIED 量，
            // 否则 wrap_content 会被量成 0 高。
            int childH = hSpec;
            if (MeasureSpec.getMode(hSpec) == MeasureSpec.UNSPECIFIED) {
                childH = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            }
            measureChild(c, MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), childH);
            h = c.getMeasuredHeight();
        }
        setMeasuredDimension(w, Math.max(0, h));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        if (getChildCount() > 0) {
            getChildAt(0).layout(0, 0, r - l, b - t);
        }
    }

    @Override protected void dispatchDraw(Canvas c) {
        int save = c.save();
        c.clipRect(0, 0, getWidth(), getHeight());
        super.dispatchDraw(c);
        c.restoreToCount(save);
    }

    @Override protected void onDraw(Canvas c) {
        if (!showBackdrop || backdropAlpha <= 0.01f) return;
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        int save = c.save();
        c.clipRect(0, 0, w, h);

        bgPaint.setColor(scaleAlpha(ThemeX.PANEL, backdropAlpha));
        c.drawRect(0f, 0f, w, h, bgPaint);

        float step = 9.2f * density;
        hatchPaint.setColor(scaleAlpha(ThemeX.HATCH_INK, backdropAlpha));
        for (float x = -h; x < w + h; x += step) {
            c.drawLine(x, h, x + h, 0f, hatchPaint);
        }
        rulePaint.setColor(scaleAlpha(ThemeX.RULE, backdropAlpha));
        c.drawRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, rulePaint);

        textPaint.setColor(scaleAlpha(ThemeX.DANGER, backdropAlpha));
        float baseline = h / 2f - (textPaint.ascent() + textPaint.descent()) / 2f;
        c.drawText("删除", w - 18f * density, baseline, textPaint);
        c.restoreToCount(save);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        if (locked || animating) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                setParentDisallow(false);
                downX = e.getX();
                downY = e.getY();
                dragging = false;
                translation = 0f;
                if (content != null) content.setTranslationX(0f);
                setBackdrop(false, 0f);
                return false;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - downX;
                float dy = e.getY() - downY;
                if (dx < -touchSlop && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    dragging = true;
                    // 判定为横向的这一刻就锁住父级，快速滑动不会被 ScrollView 抢走
                    setParentDisallow(true);
                    return true;
                }
                return false;
            }
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                setParentDisallow(false);
                setBackdrop(false, 0f);
                return false;
            default:
                return false;
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (locked || animating) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE: {
                if (!dragging) return false;
                // 已锁定横向：纵向位移忽略、不滚动（父级已被 disallow）
                setParentDisallow(true);
                float dx = downX - e.getX();
                translation = Math.max(0f, Math.min(getWidth(), dx));
                if (content != null) content.setTranslationX(-translation);
                setBackdrop(true, translation / (BACKDROP_FADE_DP * density));
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (!dragging) {
                    setParentDisallow(false);
                    return false;
                }
                dragging = false;
                float w = Math.max(1f, getWidth());
                if (translation < w * 0.30f) {
                    // 回弹：动画结束后再隐藏背景并恢复父级拦截
                    animateTo(0f, () -> {
                        setBackdrop(false, 0f);
                        setParentDisallow(false);
                    });
                } else {
                    locked = true;
                    setBackdrop(true, 1f);
                    // 滑出期间保持 disallow，回调（行移除）前恢复
                    animateTo(w, () -> {
                        setParentDisallow(false);
                        if (listener != null) listener.onSwiped(this, index);
                    });
                }
                return true;
            }
            default:
                return true;
        }
    }

    private void animateTo(float target, final Runnable done) {
        animating = true;
        if (content == null) {
            animating = false;
            if (done != null) done.run();
            return;
        }
        content.animate().translationX(-target).setDuration(200)
                .setInterpolator(mech)
                .withEndAction(() -> {
                    animating = false;
                    translation = target;
                    if (done != null) done.run();
                }).start();
    }
}
