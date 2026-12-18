package com.shu9999.reader;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;

/** Transparent touch target that makes the platform scrollbar draggable. */
public final class ScrollbarScrubberView extends View {
    public interface ScrollMetrics {
        int contentRange();
        int viewportExtent();
        int scrollOffset();
        void beginScrub();
        void scrollTo(int y);
        void endScrub();
        void revealScrollbar();
    }

    private ScrollMetrics metrics;
    private boolean seekable;
    private boolean seeking;
    private int pointerId = -1;
    private float grabOffset;

    public ScrollbarScrubberView(Context context) {
        super(context);
        setClickable(true);
        setContentDescription("拖动系统滚动条跳转进度");
        setBackgroundColor(0x00000000);
    }

    public void setTarget(ScrollMetrics metrics) {
        finishSeek();
        this.metrics = metrics;
    }

    public void setSeekable(boolean seekable) {
        this.seekable = seekable;
        setEnabled(seekable);
        if (!seekable) finishSeek();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (seeking) {
            int pointerIndex = event.findPointerIndex(pointerId);
            if (action == MotionEvent.ACTION_CANCEL || pointerIndex < 0
                    || (action == MotionEvent.ACTION_POINTER_UP
                    && event.getPointerId(event.getActionIndex()) == pointerId)) {
                finishSeek();
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                seek(event.getY(pointerIndex));
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                seek(event.getY(pointerIndex));
                finishSeek();
                performClick();
                return true;
            }
            if (action == MotionEvent.ACTION_POINTER_DOWN) {
                // Keep the original pointer as the drag owner to avoid a second-finger jump.
                return true;
            }
            return true;
        }
        if (!seekable || metrics == null) return false;
        if (action == MotionEvent.ACTION_DOWN) {
            int max = Math.max(0, metrics.contentRange() - metrics.viewportExtent());
            if (max <= 0) return false;
            float thumb = thumbHeight();
            float thumbTop = Math.max(0, getHeight() - thumb)
                    * clamp(metrics.scrollOffset() / (float) max);
            // Grabbing the current thumb preserves its position beneath the finger.
            float y = event.getY();
            float touchSlop = dp(12);
            if (y < thumbTop - touchSlop || y > thumbTop + thumb + touchSlop) return false;
            // Preserve the exact finger-to-thumb anchor, including the touch-slop fringe.
            grabOffset = y - thumbTop;
            seeking = true;
            pointerId = event.getPointerId(0);
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            metrics.beginScrub();
            metrics.revealScrollbar();
            return true;
        }
        return false;
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }

    @Override
    protected void onDetachedFromWindow() {
        finishSeek();
        super.onDetachedFromWindow();
    }

    private void finishSeek() {
        if (seeking && metrics != null) metrics.endScrub();
        seeking = false;
        pointerId = -1;
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
    }

    private void seek(float y) {
        if (!seekable || metrics == null) return;
        int maxOffset = Math.max(0, metrics.contentRange() - metrics.viewportExtent());
        if (maxOffset == 0) return;
        float travel = Math.max(1, getHeight() - thumbHeight());
        float fraction = clamp((y - grabOffset) / travel);
        metrics.scrollTo(Math.round(maxOffset * fraction));
        metrics.revealScrollbar();
    }

    private float thumbHeight() {
        if (metrics == null) return getHeight();
        float track = Math.max(1, getHeight());
        float extent = Math.max(1, metrics.viewportExtent());
        return Math.min(track, Math.max(dp(16), track * extent / Math.max(extent, metrics.contentRange())));
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private float clamp(float value) {
        return Math.max(0f, Math.min(1f, value));
    }
}
