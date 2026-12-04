package io.mrarm.irc.chat;

import android.text.Spannable;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import java.util.function.BooleanSupplier;
import io.mrarm.irc.util.SelectableLinkMovementMethod;

/** A right drag on ordinary message text; nickname/link gestures keep their existing handling. */
final class ReplySwipeTouchListener implements View.OnTouchListener {
    private final TextView text;
    private final BooleanSupplier eligible;
    private final BooleanSupplier reply;
    private boolean tracking, dragging, feedback;
    private float downX, downY;
    private ViewParent pagerParent;

    ReplySwipeTouchListener(TextView text, BooleanSupplier eligible, BooleanSupplier reply) {
        this.text = text;
        this.eligible = eligible;
        this.reply = reply;
    }

    static boolean rightIntent(float dx, float dy, float distance) {
        return dx >= distance && dx > Math.abs(dy) * 1.5f;
    }

    @Override public boolean onTouch(View view, MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            reset();
            if (!eligible.getAsBoolean())
                return false;
            if (text.getText() instanceof Spannable &&
                    SelectableLinkMovementMethod.getClickableSpan(text, (Spannable) text.getText(), event) != null)
                return false;
            downX = event.getRawX();
            downY = event.getRawY();
            tracking = true;
            // Hold the outer pager, not the RecyclerView: vertical scroll and long press
            // still reach its existing selection listener.
            ViewParent parent = text.getParent();
            while (parent != null && !(parent instanceof RecyclerView))
                parent = parent.getParent();
            if (parent != null) {
                pagerParent = parent.getParent();
                if (pagerParent != null)
                    pagerParent.requestDisallowInterceptTouchEvent(true);
            }
            return false;
        }
        if (!tracking)
            return false;
        float dx = event.getRawX() - downX;
        float dy = event.getRawY() - downY;
        float density = text.getResources().getDisplayMetrics().density;
        float threshold = 40f * density;
        if (action == MotionEvent.ACTION_MOVE) {
            if (!dragging) {
                if (!eligible.getAsBoolean()
                        || event.getEventTime() - event.getDownTime() >= ViewConfiguration.getLongPressTimeout()) {
                    reset();
                    return false;
                }
                int slop = ViewConfiguration.get(text.getContext()).getScaledTouchSlop();
                if (rightIntent(dx, dy, slop)) {
                    dragging = true;
                    text.cancelLongPress();
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    text.onTouchEvent(cancel);
                    cancel.recycle();
                    if (text.getParent() != null)
                        text.getParent().requestDisallowInterceptTouchEvent(true);
                } else if (dx < -slop || Math.abs(dy) > slop && Math.abs(dy) >= Math.abs(dx)) {
                    reset();
                    return false;
                }
            }
            if (dragging) {
                text.setTranslationX(Math.max(0, Math.min(dx, 48f * density)));
                boolean complete = rightIntent(dx, dy, threshold);
                if (complete && !feedback)
                    text.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                feedback = complete;
                return true;
            }
        } else if (action == MotionEvent.ACTION_UP) {
            boolean handled = dragging;
            boolean complete = dragging && rightIntent(dx, dy, threshold);
            reset();
            if (complete && eligible.getAsBoolean())
                reply.getAsBoolean();
            return handled;
        } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
            boolean handled = dragging;
            reset();
            return handled;
        }
        return dragging;
    }

    void reset() {
        if (!tracking)
            return;
        if (dragging && text.getParent() != null)
            text.getParent().requestDisallowInterceptTouchEvent(false);
        if (pagerParent != null)
            pagerParent.requestDisallowInterceptTouchEvent(false);
        text.setTranslationX(0);
        pagerParent = null;
        tracking = dragging = feedback = false;
    }
}
