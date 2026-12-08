package io.mrarm.irc.view;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.appcompat.widget.AppCompatTextView;

import io.mrarm.irc.R;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.MessageInfo.DeliveryState;
import io.mrarm.irc.config.RightClockSettings;
import io.mrarm.irc.util.AlignToPointSpan;
import io.mrarm.irc.util.DefaultPreferences;
import io.mrarm.irc.util.FixedWidthTimestampSpan;
import io.mrarm.irc.util.MessageBuilder;
import io.mrarm.irc.util.IRCColorUtils;

/**
 * Message TextView that moves the timestamp into a dedicated clock column.
 *
 * When the right-clock option is disabled the timestamp is placed at the far left, before any
 * avatar. When it is enabled the timestamp is placed at the far right. Keeping the timestamp out
 * of the message body makes avatar/no-avatar rows share the same left edge and avoids visual
 * jumps between user messages and events.
 */
public class RightClockMessageTextView extends AppCompatTextView
        implements SharedPreferences.OnSharedPreferenceChangeListener {

    private CharSequence mOriginalText;
    private BufferType mLastBufferType = BufferType.NORMAL;
    private boolean mInitialized;
    private boolean mApplying;
    private int mDefaultMessagePaddingStart = -1;
    private int mDefaultAvatarMarginStart = -1;
    private boolean mOutgoingStatusEnabled;
    private DeliveryState mDeliveryState = DeliveryState.NONE;
    private String mDeliveryError;

    public void setOutgoingStatus(MessageInfo message) {
        mOutgoingStatusEnabled = true;
        mDeliveryState = message.getDeliveryState();
        if (mDeliveryState == DeliveryState.PENDING &&
                System.currentTimeMillis() - message.getDate().getTime() > 60_000L)
            mDeliveryState = DeliveryState.UNCONFIRMED;
        mDeliveryError = message.getDeliveryError();
    }

    public RightClockMessageTextView(Context context) {
        super(context);
        init();
    }

    public RightClockMessageTextView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public RightClockMessageTextView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        mInitialized = true;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        DefaultPreferences.get(getContext()).registerOnSharedPreferenceChangeListener(this);
        if (mOriginalText != null)
            applyClockPlacement(mOriginalText, mLastBufferType);
    }

    @Override
    protected void onDetachedFromWindow() {
        DefaultPreferences.get(getContext()).unregisterOnSharedPreferenceChangeListener(this);
        super.onDetachedFromWindow();
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
        if (RightClockSettings.PREF_MESSAGE_TIME_RIGHT.equals(key) && mOriginalText != null)
            applyClockPlacement(mOriginalText, mLastBufferType);
    }

    @Override
    public void setText(CharSequence text, BufferType type) {
        if (!mInitialized || mApplying) {
            super.setText(text, type);
            return;
        }
        mLastBufferType = type != null ? type : BufferType.NORMAL;
        mOriginalText = text;
        applyClockPlacement(text, mLastBufferType);
    }

    private void applyClockPlacement(CharSequence source, BufferType type) {
        mApplying = true;
        try {
            TextView leftClock = findClockView(R.id.chat_message_time_left);
            TextView rightClock = findClockView(R.id.chat_message_time);
            hideClock(leftClock);
            hideClock(rightClock);

            if (source == null) {
                restoreDefaultSpacing();
                super.setText(null, type);
                return;
            }

            TimestampRange range = findTimestampRange(getContext(), source);
            if (range == null) {
                restoreDefaultSpacing();
                super.setText(source, type);
                return;
            }

            SpannableStringBuilder body = removeTimestampFromBody(source, range);
            CharSequence timestamp = new SpannableString(source.subSequence(range.start, range.end));

            boolean showAtRight = RightClockSettings.isEnabled(getContext());
            TextView clock = showAtRight ? rightClock : leftClock;
            if (clock == null) {
                restoreDefaultSpacing();
                super.setText(source, type);
                return;
            }

            CharSequence cleanTimestamp = trimTimestamp(timestamp);
            copyTextStyle(clock);
            setClockText(clock, cleanTimestamp, showAtRight);
            updateInterItemSpacing(showAtRight, clock);
            if (showAtRight) {
                clock.setMinWidth(0);
            } else {
                int fixedContentWidth = FixedWidthTimestampSpan.measureFixedTimestampWidth(
                        clock.getPaint(), cleanTimestamp);
                if (mOutgoingStatusEnabled) fixedContentWidth += DeliveryStatusSpan.width(getContext());
                clock.setMinWidth(fixedContentWidth + clock.getPaddingLeft() +
                        clock.getPaddingRight());
            }
            clock.setVisibility(View.VISIBLE);

            // Moving the timestamp changes the horizontal position of the wrap anchor. The
            // presentation span is NoCopySpan, so AlignToPointSpan.apply() also recreates it from
            // the surviving anchor before recalculating the continuation-line indentation.
            AlignToPointSpan.apply(this, body);
            super.setText(body, type);
        } finally {
            mApplying = false;
        }
    }

    private void setClockText(TextView clock, CharSequence timestamp, boolean right) {
        clock.setOnLongClickListener(null);
        clock.setLongClickable(false);
        clock.setContentDescription(null);
        if (!mOutgoingStatusEnabled) { clock.setText(timestamp); return; }
        boolean visible = mDeliveryState != DeliveryState.NONE;
        // Reserve the same tiny column on the left for all rows, preserving nickname alignment.
        if (visible || !right) {
            // The row is mirrored in RTL, but the clock and its mark are laid out left to right.
            boolean beforeTimestamp = right != (clock.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
            clock.setTextDirection(View.TEXT_DIRECTION_LTR);
            SpannableStringBuilder text = new SpannableStringBuilder(timestamp);
            int markStart = beforeTimestamp ? 0 : text.length();
            text.insert(markStart, "\uFFFC");
            text.setSpan(new DeliveryStatusSpan(getContext(), mDeliveryState, beforeTimestamp),
                    markStart, markStart + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            clock.setText(text);
        } else clock.setText(timestamp);
        if (!visible) return;
        int res;
        switch (mDeliveryState) {
            case CONFIRMED: res = R.string.outgoing_confirmed; break;
            case PENDING: res = R.string.outgoing_pending; break;
            case FAILED: res = "716".equals(mDeliveryError) ? R.string.outgoing_callerid :
                    "404".equals(mDeliveryError) ? R.string.outgoing_channel_rejected : R.string.outgoing_failed; break;
            default: res = R.string.outgoing_unconfirmed;
        }
        String status = getContext().getString(res);
        clock.setContentDescription(timestamp + ", " + status);
        clock.setOnLongClickListener(v -> {
            android.widget.Toast.makeText(getContext(), status, android.widget.Toast.LENGTH_SHORT).show();
            return true;
        });
    }

    private void updateInterItemSpacing(boolean showAtRight, TextView clock) {
        rememberDefaultSpacing();
        if (showAtRight) {
            restoreDefaultSpacing();
            return;
        }

        int singleSpace = Math.max(1, Math.round(clock.getPaint().measureText(" ")));
        setPaddingRelative(singleSpace, getPaddingTop(), getPaddingEnd(), getPaddingBottom());

        View avatar = findSiblingView(R.id.chat_message_avatar);
        if (avatar != null && avatar.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams params =
                    (ViewGroup.MarginLayoutParams) avatar.getLayoutParams();
            params.setMarginStart(singleSpace);
            avatar.setLayoutParams(params);
        }
    }

    private void rememberDefaultSpacing() {
        if (mDefaultMessagePaddingStart < 0)
            mDefaultMessagePaddingStart = getPaddingStart();
        View avatar = findSiblingView(R.id.chat_message_avatar);
        if (mDefaultAvatarMarginStart < 0 && avatar != null
                && avatar.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            mDefaultAvatarMarginStart =
                    ((ViewGroup.MarginLayoutParams) avatar.getLayoutParams()).getMarginStart();
        }
    }

    private void restoreDefaultSpacing() {
        rememberDefaultSpacing();
        if (mDefaultMessagePaddingStart >= 0)
            setPaddingRelative(mDefaultMessagePaddingStart, getPaddingTop(), getPaddingEnd(),
                    getPaddingBottom());
        View avatar = findSiblingView(R.id.chat_message_avatar);
        if (mDefaultAvatarMarginStart >= 0 && avatar != null
                && avatar.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams params =
                    (ViewGroup.MarginLayoutParams) avatar.getLayoutParams();
            params.setMarginStart(mDefaultAvatarMarginStart);
            avatar.setLayoutParams(params);
        }
    }

    private void copyTextStyle(TextView clock) {
        clock.setTypeface(getTypeface());
        clock.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, getTextSize());
    }

    private void hideClock(TextView clock) {
        if (clock != null)
            clock.setVisibility(View.GONE);
    }

    private TextView findClockView(int id) {
        View view = findSiblingView(id);
        return view instanceof TextView ? (TextView) view : null;
    }

    private View findSiblingView(int id) {
        if (getParent() instanceof View)
            return ((View) getParent()).findViewById(id);
        return null;
    }

    /**
     * Returns the same character sequence users see/select in the chat message body.
     *
     * The timestamp is rendered in a sibling clock view, so selection offsets are relative to the
     * message body after that timestamp (and its separator) have been removed.
     */
    public static CharSequence getDisplayedMessageText(Context context, CharSequence source) {
        if (source == null)
            return "";
        TimestampRange range = findTimestampRange(context, source);
        if (range == null)
            return source;
        return new SpannableString(removeTimestampFromBody(source, range));
    }

    private static SpannableStringBuilder removeTimestampFromBody(CharSequence source,
                                                                  TimestampRange range) {
        SpannableStringBuilder body = new SpannableStringBuilder(source);
        body.delete(range.start, range.end);

        // Remove one separator space left behind by common formats, but never alter message text.
        if (range.start < body.length() && body.charAt(range.start) == ' ')
            body.delete(range.start, range.start + 1);
        else if (range.start > 0 && body.charAt(range.start - 1) == ' ')
            body.delete(range.start - 1, range.start);
        return body;
    }

    private static TimestampRange findTimestampRange(Context context, CharSequence source) {
        if (!(source instanceof Spanned))
            return null;
        Spanned spanned = (Spanned) source;
        for (MessageBuilder.ServerTimestampSpan clock :
                spanned.getSpans(0, source.length(), MessageBuilder.ServerTimestampSpan.class)) {
            int start = spanned.getSpanStart(clock);
            int end = spanned.getSpanEnd(clock);
            if (start >= 0 && end > start)
                return new TimestampRange(start, end);
        }
        ForegroundColorSpan[] spans = spanned.getSpans(0, source.length(), ForegroundColorSpan.class);
        int timestampColor = IRCColorUtils.getTimestampTextColor(context);
        TimestampRange best = null;
        for (ForegroundColorSpan span : spans) {
            if (span.getForegroundColor() != timestampColor)
                continue;
            int start = spanned.getSpanStart(span);
            int end = spanned.getSpanEnd(span);
            if (start < 0 || end <= start)
                continue;
            if (best == null || end - start > best.end - best.start)
                best = new TimestampRange(start, end);
        }
        return best;
    }

    private CharSequence trimTimestamp(CharSequence timestamp) {
        int start = 0;
        int end = timestamp.length();
        while (start < end && Character.isWhitespace(timestamp.charAt(start)))
            start++;
        while (end > start && Character.isWhitespace(timestamp.charAt(end - 1)))
            end--;
        if (start == 0 && end == timestamp.length())
            return timestamp;
        if (timestamp instanceof Spannable)
            return new SpannableString(((Spannable) timestamp).subSequence(start, end));
        return timestamp.subSequence(start, end);
    }

    private static class TimestampRange {
        final int start;
        final int end;

        TimestampRange(int start, int end) {
            this.start = start;
            this.end = end;
        }
    }
}
