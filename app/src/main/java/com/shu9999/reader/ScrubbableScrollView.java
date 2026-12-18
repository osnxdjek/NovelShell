package com.shu9999.reader;

import android.content.Context;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.widget.ScrollView;

/** Cancels the ScrollView scroller before accepting an external scrollbar drag. */
public final class ScrubbableScrollView extends ScrollView implements ScrollbarScrubberView.ScrollMetrics {
    private boolean scrubbing;

    public ScrubbableScrollView(Context context) {
        super(context);
    }

    @Override public int contentRange() { return computeVerticalScrollRange(); }
    @Override public int viewportExtent() { return computeVerticalScrollExtent(); }
    @Override public int scrollOffset() { return computeVerticalScrollOffset(); }
    @Override public void scrollTo(int y) { super.scrollTo(getScrollX(), y); }
    @Override public void revealScrollbar() { awakenScrollBars(); }

    @Override
    public void beginScrub() {
        scrubbing = true;
        int currentY = getScrollY();
        cancelFling();
        scrollTo(currentY);
        awakenScrollBars();
    }

    @Override
    public void endScrub() {
        scrubbing = false;
        awakenScrollBars();
    }

    @Override
    public void computeScroll() {
        super.computeScroll();
    }

    private void cancelFling() {
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN,
                getWidth() / 2f, getHeight() / 2f, 0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        // Call the scroll container itself so a selectable TextView cannot consume DOWN.
        super.onTouchEvent(down);
        down.recycle();
        MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL,
                getWidth() / 2f, getHeight() / 2f, 0);
        cancel.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        super.onTouchEvent(cancel);
        cancel.recycle();
    }
}
