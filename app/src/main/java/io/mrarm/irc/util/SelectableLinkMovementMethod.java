package io.mrarm.irc.util;

import android.text.Layout;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.Selection;
import android.text.Spannable;
import android.text.method.ArrowKeyMovementMethod;
import android.text.style.ClickableSpan;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.View;
import android.widget.TextView;

/** Keeps native text selection and nickname taps/long presses while supporting nickname swipes. */
public final class SelectableLinkMovementMethod extends ArrowKeyMovementMethod {

    private float downX;
    private float downY;
    private ClickableSpan pressedSpan;
    private LongClickableSpan pressedLongSpan;
    private Spannable pressedBuffer;
    private boolean longPressTriggered;
    private boolean longPressInvoked;
    private boolean horizontalSwipeActive;
    private NicknameSwipeFeedbackDrawable swipeFeedback;
    private TextView feedbackWidget;
    private int feedbackDirection;
    private final Runnable longPressRunnable = new Runnable() {
        @Override public void run() {
            if (pressedLongSpan != null && pressedWidget != null && !horizontalSwipeActive) {
                pressedWidget.cancelLongPress();
                if (pressedBuffer != null)
                    Selection.removeSelection(pressedBuffer);
                longPressInvoked = true;
                longPressTriggered = pressedLongSpan.onLongClick(pressedWidget);
            }
        }
    };
    private TextView pressedWidget;

    private SelectableLinkMovementMethod() {
    }

    /** Gesture state belongs to this particular rendered message, not the
     * entire application. A recycled or detached row must cancel pending work. */
    public static void install(TextView widget) {
        if (widget.getMovementMethod() instanceof SelectableLinkMovementMethod) return;
        SelectableLinkMovementMethod method = new SelectableLinkMovementMethod();
        widget.setMovementMethod(method);
        widget.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) { }
            @Override public void onViewDetachedFromWindow(View view) {
                method.clearPressedSpan();
            }
        });
        widget.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {
                method.clearPressedSpan();
            }
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable text) { }
        });
    }

    @Override
    public boolean onTouchEvent(TextView widget, Spannable buffer, MotionEvent event) {
        int masked = event.getActionMasked();
        if (masked == MotionEvent.ACTION_DOWN) {
            clearPressedSpan();
            downX = event.getX();
            downY = event.getY();
            pressedSpan = getClickableSpan(widget, buffer, event);
            pressedLongSpan = pressedSpan instanceof LongClickableSpan
                    ? (LongClickableSpan) pressedSpan : null;
            pressedWidget = pressedSpan == null ? null : widget;
            if (pressedLongSpan != null) {
                // Only nickname spans use custom gestures. Other text keeps native selection.
                pressedBuffer = buffer;
                widget.cancelLongPress();
                widget.postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout());
                return true;
            }
        } else if (masked == MotionEvent.ACTION_POINTER_DOWN && pressedSpan != null) {
            widget.removeCallbacks(longPressRunnable);
            clearPressedSpan();
            return false;
        } else if (masked == MotionEvent.ACTION_MOVE && pressedSpan != null) {
            if (longPressInvoked)
                return true;
            if (horizontalSwipeActive) {
                updateSwipeFeedback(widget, event);
                return true;
            }
            float dx = event.getX() - downX;
            float dy = event.getY() - downY;
            int slop = ViewConfiguration.get(widget.getContext()).getScaledTouchSlop();
            if (pressedSpan instanceof SwipeableLongClickableSpan
                    && isHorizontalSwipeIntent(dx, dy, slop)) {
                if ("none".equals(((SwipeableLongClickableSpan) pressedSpan).getSwipeAction(dx > 0))) {
                    widget.removeCallbacks(longPressRunnable);
                    clearPressedSpan();
                    return false;
                }
                horizontalSwipeActive = true;
                widget.removeCallbacks(longPressRunnable);
                if (widget.getParent() != null)
                    widget.getParent().requestDisallowInterceptTouchEvent(true);
                updateSwipeFeedback(widget, event);
                return true;
            }
            if (!isWithinTouchSlop(widget, event) && Math.abs(dy) >= Math.abs(dx)) {
                // Release predominantly vertical drags to the RecyclerView. A diagonal
                // gesture can still become horizontal without losing its nickname span.
                widget.removeCallbacks(longPressRunnable);
                clearPressedSpan();
            }
        } else if (masked == MotionEvent.ACTION_UP && pressedLongSpan != null) {
            widget.removeCallbacks(longPressRunnable);
            if (horizontalSwipeActive) {
                float minDistance = 40f * widget.getResources().getDisplayMetrics().density;
                int direction = getCompletedSwipeDirection(event.getX() - downX,
                        event.getY() - downY, minDistance);
                boolean handled = false;
                if (direction != 0 && pressedLongSpan instanceof SwipeableLongClickableSpan) {
                    handled = ((SwipeableLongClickableSpan) pressedLongSpan)
                            .onSwipe(widget, direction > 0);
                    if (handled && feedbackDirection != direction)
                        widget.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                }
                clearPressedSpan();
                // Even an incomplete swipe must not accidentally trigger the nickname tap.
                return true;
            }
            boolean handled = longPressTriggered;
            if (shouldInvokeSpanClick(longPressInvoked, isWithinTouchSlop(widget, event))) {
                pressedLongSpan.onClick(widget);
                handled = true;
            }
            clearPressedSpan();
            return handled;
        } else if (masked == MotionEvent.ACTION_UP && pressedSpan != null) {
            ClickableSpan span = pressedSpan;
            boolean handled = isWithinTouchSlop(widget, event);
            clearPressedSpan();
            if (handled) {
                span.onClick(widget);
                return true;
            }
        } else if (masked == MotionEvent.ACTION_CANCEL && pressedSpan != null) {
            widget.removeCallbacks(longPressRunnable);
            clearPressedSpan();
        }
        return super.onTouchEvent(widget, buffer, event);
    }

    static boolean shouldInvokeSpanClick(boolean longPressInvoked, boolean withinTouchSlop) {
        return !longPressInvoked && withinTouchSlop;
    }

    static boolean isHorizontalSwipeIntent(float dx, float dy, float touchSlop) {
        return Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.5f;
    }

    static int getCompletedSwipeDirection(float dx, float dy, float minDistance) {
        if (Math.abs(dx) < minDistance || Math.abs(dx) <= Math.abs(dy) * 1.5f)
            return 0;
        return dx > 0 ? 1 : -1;
    }

    static float getSwipeProgress(float dx, float minDistance) {
        return minDistance <= 0f ? 1f : Math.min(1f, Math.abs(dx) / minDistance);
    }

    private void updateSwipeFeedback(TextView widget, MotionEvent event) {
        if (!(pressedSpan instanceof SwipeableLongClickableSpan) || pressedBuffer == null)
            return;
        float dx = event.getX() - downX;
        float dy = event.getY() - downY;
        float distance = 40f * widget.getResources().getDisplayMetrics().density;
        int direction = getCompletedSwipeDirection(dx, dy, distance);
        boolean right = dx >= 0;
        String action = ((SwipeableLongClickableSpan) pressedSpan).getSwipeAction(right);

        if (swipeFeedback == null || feedbackWidget != widget) {
            removeSwipeFeedback();
            swipeFeedback = new NicknameSwipeFeedbackDrawable(widget);
            feedbackWidget = widget;
            widget.getOverlay().add(swipeFeedback);
        }
        swipeFeedback.update(pressedBuffer, pressedSpan, action, right, dx,
                getSwipeProgress(dx, distance));
        if (direction != 0 && feedbackDirection != direction && !"none".equals(action)) {
            widget.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            feedbackDirection = direction;
        }
    }

    private void removeSwipeFeedback() {
        if (feedbackWidget != null && swipeFeedback != null) {
            feedbackWidget.getOverlay().remove(swipeFeedback);
            feedbackWidget.invalidate();
        }
        feedbackWidget = null;
        swipeFeedback = null;
        feedbackDirection = 0;
    }

    private boolean isWithinTouchSlop(TextView widget, MotionEvent event) {
        int slop = ViewConfiguration.get(widget.getContext()).getScaledTouchSlop();
        float dx = event.getX() - downX;
        float dy = event.getY() - downY;
        return dx * dx + dy * dy <= slop * slop;
    }

    private void clearPressedSpan() {
        if (pressedWidget != null) {
            pressedWidget.removeCallbacks(longPressRunnable);
            if (horizontalSwipeActive && pressedWidget.getParent() != null)
                pressedWidget.getParent().requestDisallowInterceptTouchEvent(false);
        }
        removeSwipeFeedback();
        pressedSpan = null;
        pressedLongSpan = null;
        pressedBuffer = null;
        pressedWidget = null;
        longPressTriggered = false;
        longPressInvoked = false;
        horizontalSwipeActive = false;
    }

    /**
     * Hit-test the rendered span, not merely the closest text offset.
     *
     * Layout.getOffsetForHorizontal() clamps touches in empty space to the nearest
     * character, so using it directly makes the last nickname on a line swipeable
     * from the blank area to its right (and similarly to its left).
     */
    public static ClickableSpan getClickableSpan(TextView widget, Spannable buffer,
                                          MotionEvent event) {
        Layout layout = widget.getLayout();
        if (layout == null)
            return null;
        float x = event.getX() - widget.getTotalPaddingLeft() + widget.getScrollX();
        float y = event.getY() - widget.getTotalPaddingTop() + widget.getScrollY();
        // getLineForVertical() clamps values outside the laid-out text vertically.
        if (y < 0 || y >= layout.getHeight())
            return null;
        int line = layout.getLineForVertical((int) y);
        int lineStart = layout.getLineStart(line);
        int lineEnd = layout.getLineVisibleEnd(line);
        if (lineEnd <= lineStart)
            return null;
        // The nearest character can belong to a span even when the touch is in
        // trailing whitespace. Always combine the offset with actual line bounds.
        if (x < layout.getLineLeft(line) || x >= layout.getLineRight(line))
            return null;
        int closestOffset = layout.getOffsetForHorizontal(line, x);
        ClickableSpan[] spans = buffer.getSpans(lineStart, lineEnd, ClickableSpan.class);
        for (ClickableSpan span : spans) {
            int start = Math.max(lineStart, buffer.getSpanStart(span));
            int end = Math.min(lineEnd, buffer.getSpanEnd(span));
            if (end <= start)
                continue;
            // Preserve strict offset checking for nicknames and all other
            // clickable text. URLs spanning visual lines need their rendered
            // bounds instead: some layout engines return an offset on a
            // different line even for a valid tap on a wrapped URL.
            if (!(span instanceof android.text.style.URLSpan)
                    && (closestOffset < start || closestOffset > end))
                continue;
            // getPrimaryHorizontal(lineEnd) may point to the *start of the next
            // visual line*. This occurs with wrapped links and makes entire URL
            // segments impossible to tap. Use the rendered edge for that line.
            float firstX = start == lineStart ? layout.getLineLeft(line)
                    : layout.getPrimaryHorizontal(start);
            float lastX = end == lineEnd ? layout.getLineRight(line)
                    : layout.getPrimaryHorizontal(end);
            if (x >= Math.min(firstX, lastX) && x < Math.max(firstX, lastX))
                return span;
        }
        return null;
    }
}
