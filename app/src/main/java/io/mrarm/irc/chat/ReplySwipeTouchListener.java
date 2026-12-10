package io.mrarm.irc.chat;

import android.text.Spannable;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import java.util.function.Predicate;
import io.mrarm.irc.util.SelectableLinkMovementMethod;

/** Independent left/right body gestures; clickable nickname and link spans retain their handling. */
final class ReplySwipeTouchListener implements View.OnTouchListener {
    private final TextView text;
    private final Predicate<Boolean> eligible;
    private final Predicate<Boolean> perform;
    private boolean tracking, dragging, feedback, right;
    private float downX, downY;
    private ViewParent pagerParent;

    ReplySwipeTouchListener(TextView text, Predicate<Boolean> eligible, Predicate<Boolean> perform) {
        this.text = text;
        this.eligible = eligible;
        this.perform = perform;
    }

    static boolean rightIntent(float dx, float dy, float distance) {
        return dx >= distance && dx > Math.abs(dy) * 1.5f;
    }

    static boolean directionalIntent(float dx, float dy, float distance, boolean right) {
        return rightIntent(right ? dx : -dx, dy, distance);
    }

    @Override public boolean onTouch(View view, MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            reset();
            if (!eligible.test(true) && !eligible.test(false))
                return false;
            if (text.getText() instanceof Spannable &&
                    SelectableLinkMovementMethod.getClickableSpan(text, (Spannable) text.getText(), event) != null)
                return false;
            downX = event.getRawX();
            downY = event.getRawY();
            tracking = true;
            // Keep vertical scrolling and long press available to the RecyclerView.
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
                if ((!eligible.test(true) && !eligible.test(false))
                        || event.getEventTime() - event.getDownTime() >= ViewConfiguration.getLongPressTimeout()) {
                    reset();
                    return false;
                }
                int slop = ViewConfiguration.get(text.getContext()).getScaledTouchSlop();
                boolean candidateRight = dx > 0;
                if (directionalIntent(dx, dy, slop, candidateRight)) {
                    if (!eligible.test(candidateRight)) {
                        reset();
                        return false;
                    }
                    right = candidateRight;
                    dragging = true;
                    text.cancelLongPress();
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    text.onTouchEvent(cancel);
                    cancel.recycle();
                    if (text.getParent() != null)
                        text.getParent().requestDisallowInterceptTouchEvent(true);
                } else if (Math.abs(dy) > slop && Math.abs(dy) >= Math.abs(dx)) {
                    reset();
                    return false;
                }
            }
            if (dragging) {
                float distance = Math.max(0, Math.min(right ? dx : -dx, 48f * density));
                text.setTranslationX(right ? distance : -distance);
                boolean complete = directionalIntent(dx, dy, threshold, right);
                if (complete && !feedback)
                    text.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                feedback = complete;
                return true;
            }
        } else if (action == MotionEvent.ACTION_UP) {
            boolean handled = dragging;
            boolean direction = right;
            boolean complete = dragging && directionalIntent(dx, dy, threshold, direction);
            reset();
            if (complete && eligible.test(direction))
                perform.test(direction);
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
