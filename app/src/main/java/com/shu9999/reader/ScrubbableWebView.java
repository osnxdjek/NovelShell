package com.shu9999.reader;

import android.content.Context;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.WebView;

/** WebView with public scroll metrics and explicit ownership during scrollbar drags. */
public final class ScrubbableWebView extends WebView implements ScrollbarScrubberView.ScrollMetrics {
    private boolean scrubbing;
    private boolean pinned;
    private int pinnedY;
    private boolean correctionPosted;

    public ScrubbableWebView(Context context) {
        super(context);
    }

    @Override public int contentRange() { return computeVerticalScrollRange(); }
    @Override public int viewportExtent() { return computeVerticalScrollExtent(); }
    @Override public int scrollOffset() { return computeVerticalScrollOffset(); }
    @Override
    public void scrollTo(int y) {
        if (scrubbing || pinned) pinnedY = y;
        super.scrollTo(getScrollX(), y);
    }
    @Override public void revealScrollbar() { awakenScrollBars(); }

    @Override
    public void beginScrub() {
        scrubbing = true;
        pinned = true;
        pinnedY = getScrollY();
        cancelFling();
        pinnedY = getScrollY();
        awakenScrollBars();
    }

    @Override
    public void endScrub() {
        cancelFling();
        scrubbing = false;
        pinned = true;
        awakenScrollBars();
    }

    @Override
    public void computeScroll() {
        super.computeScroll();
        correctPinnedOffset();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            // A new real gesture is the only touch event allowed to release a scrub pin.
            pinned = false;
            scrubbing = false;
            correctionPosted = false;
        }
        return super.dispatchTouchEvent(event);
    }

    @Override
    protected void onScrollChanged(int x, int y, int oldX, int oldY) {
        super.onScrollChanged(x, y, oldX, oldY);
        if (pinned && y != pinnedY) postCorrection();
    }

    public void clearScrollPin() {
        pinned = false;
        scrubbing = false;
        correctionPosted = false;
    }

    @Override
    public void loadUrl(String url) {
        clearScrollPin();
        super.loadUrl(url);
    }

    @Override
    public void reload() {
        clearScrollPin();
        super.reload();
    }

    @Override
    public void goBack() {
        clearScrollPin();
        super.goBack();
    }

    @Override
    public void goForward() {
        clearScrollPin();
        super.goForward();
    }

    private void postCorrection() {
        if (correctionPosted) return;
        correctionPosted = true;
        postOnAnimation(() -> {
            correctionPosted = false;
            correctPinnedOffset();
        });
    }

    private void correctPinnedOffset() {
        if (pinned && getScrollY() != pinnedY) {
            super.scrollTo(getScrollX(), pinnedY);
        }
    }

    private void cancelFling() {
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN,
                getWidth() / 2f, getHeight() / 2f, 0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        super.onTouchEvent(down);
        down.recycle();
        MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL,
                getWidth() / 2f, getHeight() / 2f, 0);
        cancel.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        super.onTouchEvent(cancel);
        cancel.recycle();
    }
}
