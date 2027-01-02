package io.mrarm.irc.view;

import android.content.Context;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.style.ForegroundColorSpan;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Date;

import io.mrarm.irc.R;
import io.mrarm.irc.config.RightClockSettings;
import io.mrarm.irc.util.IRCColorUtils;
import io.mrarm.irc.util.MessageBuilder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertSame;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class RightClockMessageTextViewTest {

    private Context mContext;

    @Before
    public void setUp() {
        Context app = ApplicationProvider.getApplicationContext();
        mContext = new ContextThemeWrapper(app, R.style.AppTheme);
        RightClockSettings.setEnabled(mContext, false);
    }

    @After
    public void tearDown() {
        RightClockSettings.setEnabled(mContext, false);
    }

    @Test
    public void leftTimestampIsBeforeAvatarAndRemovedFromMessageBody() {
        LinearLayout row = inflateRow();
        TextView left = row.findViewById(R.id.chat_message_time_left);
        ImageView avatar = row.findViewById(R.id.chat_message_avatar);
        RightClockMessageTextView message = row.findViewById(R.id.chat_message);
        TextView right = row.findViewById(R.id.chat_message_time);

        message.setText(message("[06:58.20]", "Nick: hello"));

        // The quote is a separate row; the clock and avatar must still be siblings
        // of the message body in their original horizontal order.
        LinearLayout body = (LinearLayout) message.getParent();
        assertSame(body, left.getParent());
        assertSame(body, avatar.getParent());
        assertSame(body, right.getParent());
        assertEquals(LinearLayout.HORIZONTAL, body.getOrientation());
        assertTrue(body.indexOfChild(left) < body.indexOfChild(avatar));
        assertTrue(body.indexOfChild(avatar) < body.indexOfChild(message));
        assertTrue(body.indexOfChild(message) < body.indexOfChild(right));
        View quote = row.findViewById(R.id.chat_reply_quote);
        assertSame(row, body.getParent());
        assertSame(row, quote.getParent());
        assertEquals(LinearLayout.VERTICAL, row.getOrientation());
        assertTrue(row.indexOfChild(quote) < row.indexOfChild(body));
        assertEquals(View.GONE, quote.getVisibility());
        assertEquals(View.VISIBLE, left.getVisibility());
        assertEquals(View.GONE, right.getVisibility());
        assertEquals("[06:58.20]", left.getText().toString());
        assertEquals("Nick: hello", message.getText().toString());
    }

    @Test
    public void bodyWithClockColorButNoSemanticClockIsNeverRemoved() {
        String body="Nick: [06:58.20] and colored text";
        SpannableStringBuilder rendered=new SpannableStringBuilder(body);
        rendered.setSpan(new ForegroundColorSpan(IRCColorUtils.getTimestampTextColor(mContext)),
                0,rendered.length(),Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        assertEquals("",RightClockMessageTextView.getTimestampText(rendered).toString());
        assertEquals(body,RightClockMessageTextView.getDisplayedMessageText(mContext,rendered).toString());
        LinearLayout row=inflateRow();
        RightClockMessageTextView text=row.findViewById(R.id.chat_message);
        text.setText(rendered);
        assertEquals(body,text.getText().toString());
        assertEquals(View.GONE,row.findViewById(R.id.chat_message_time_left).getVisibility());
        assertEquals(View.GONE,row.findViewById(R.id.chat_message_time).getVisibility());
    }

    @Test
    public void actualClockMarkerWinsEvenWithIdenticalBodyTextAndDifferentColor() {
        String timestamp="06:58";
        SpannableStringBuilder rendered=new SpannableStringBuilder(timestamp+" "+timestamp+" colored body");
        int begin=timestamp.length()+1;
        rendered.setSpan(new MessageBuilder.TimestampSpan(),0,timestamp.length(),Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        rendered.setSpan(new ForegroundColorSpan(0xff112233),0,timestamp.length(),Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        rendered.setSpan(new ForegroundColorSpan(IRCColorUtils.getTimestampTextColor(mContext)),
                begin,rendered.length(),Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        assertEquals(timestamp,RightClockMessageTextView.getTimestampText(rendered).toString());
        assertEquals(timestamp+" colored body",RightClockMessageTextView.getDisplayedMessageText(mContext,rendered).toString());
    }

    @Test
    public void serverClockUsesBothLayoutsAndLeavesColoredMessageTextInPlace() {
        CharSequence timestamp = MessageBuilder.getInstance(mContext).createServerTimestamp(new Date(0));
        String messageText = "Long server text with the same color as the clock";
        SpannableStringBuilder source = new SpannableStringBuilder(timestamp).append(" ").append(messageText);
        source.setSpan(new ForegroundColorSpan(IRCColorUtils.getTimestampTextColor(mContext)),
                timestamp.length() + 1, source.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);

        for (int layout : new int[]{R.layout.chat_message, R.layout.chat_expandable_message}) {
            View row = LayoutInflater.from(mContext).inflate(layout, null);
            RightClockMessageTextView body = row.findViewById(R.id.chat_message);
            TextView left = row.findViewById(R.id.chat_message_time_left);
            TextView right = row.findViewById(R.id.chat_message_time);
            RightClockSettings.setEnabled(mContext, false);
            body.setText(source);
            assertEquals(timestamp.toString(), left.getText().toString());
            assertEquals(View.GONE, right.getVisibility());
            assertEquals(messageText, body.getText().toString());

            RightClockSettings.setEnabled(mContext, true);
            body.setText(source);
            assertEquals(View.GONE, left.getVisibility());
            assertEquals(timestamp.toString(), right.getText().toString());
            assertEquals(messageText, body.getText().toString());
        }
    }

    @Test
    public void visibleReplyQuoteDoesNotAlterClockOrSelectableBody() {
        LinearLayout row = inflateRow();
        View quote = row.findViewById(R.id.chat_reply_quote);
        TextView quoteText = row.findViewById(R.id.chat_reply_text);
        RightClockMessageTextView body = row.findViewById(R.id.chat_message);
        TextView left = row.findViewById(R.id.chat_message_time_left);
        TextView right = row.findViewById(R.id.chat_message_time);
        quote.setVisibility(View.VISIBLE);
        quoteText.setText("Mario\nOriginal message");
        CharSequence source = message("[06:58.20]", "Nick: hello");
        body.setText(source);
        assertEquals("Nick: hello", body.getText().toString());
        assertEquals("Nick: hello", RightClockMessageTextView.getDisplayedMessageText(mContext, source).toString());
        assertEquals("[06:58.20]", left.getText().toString());
        assertEquals(View.VISIBLE, left.getVisibility());
        assertEquals(View.GONE, right.getVisibility());
        RightClockSettings.setEnabled(mContext, true);
        body.setText(source);
        assertEquals(View.GONE, left.getVisibility());
        assertEquals(View.VISIBLE, right.getVisibility());
        assertEquals("[06:58.20]", right.getText().toString());
        assertEquals("Nick: hello", body.getText().toString());
        assertEquals("Mario\nOriginal message", quoteText.getText().toString());
        assertEquals(View.VISIBLE, quote.getVisibility());
    }

    @Test
    public void leftClockUsesOneRenderedSpaceBetweenColumns() {
        LinearLayout row = inflateRow();
        TextView left = row.findViewById(R.id.chat_message_time_left);
        ImageView avatar = row.findViewById(R.id.chat_message_avatar);
        RightClockMessageTextView message = row.findViewById(R.id.chat_message);

        message.setText(message("13:25", "Nick: hello"));

        int expectedSpace = Math.max(1, Math.round(left.getPaint().measureText(" ")));
        assertEquals(expectedSpace, message.getPaddingStart());
        ViewGroup.MarginLayoutParams avatarParams =
                (ViewGroup.MarginLayoutParams) avatar.getLayoutParams();
        assertEquals(expectedSpace, avatarParams.getMarginStart());
    }

    @Test
    public void leftTimestampColumnKeepsEqualWidthAcrossDifferentDigits() {
        LinearLayout row = inflateRow();
        TextView left = row.findViewById(R.id.chat_message_time_left);
        RightClockMessageTextView message = row.findViewById(R.id.chat_message);

        message.setText(message("[11:11.11]", "First"));
        int firstWidth = left.getMinWidth();
        message.setText(message("[88:88.88]", "Second"));
        int secondWidth = left.getMinWidth();

        assertTrue(firstWidth > 0);
        assertEquals(firstWidth, secondWidth);
    }

    @Test
    public void selectableTextMatchesRenderedMessageBody() {
        LinearLayout row = inflateRow();
        RightClockMessageTextView message = row.findViewById(R.id.chat_message);
        CharSequence source = message("10:16", "Guest9243:\nhttps://media.example/image.png");

        message.setText(source);

        assertEquals(message.getText().toString(),
                RightClockMessageTextView.getDisplayedMessageText(mContext, source).toString());
        assertEquals("Guest9243:\nhttps://media.example/image.png",
                RightClockMessageTextView.getDisplayedMessageText(mContext, source).toString());
    }

    @Test
    public void rightClockStillUsesTrailingClockView() {
        LinearLayout row = inflateRow();
        TextView left = row.findViewById(R.id.chat_message_time_left);
        RightClockMessageTextView message = row.findViewById(R.id.chat_message);
        TextView right = row.findViewById(R.id.chat_message_time);
        int originalPaddingStart = message.getPaddingStart();

        RightClockSettings.setEnabled(mContext, true);
        message.setText(message("[06:58.20]", "Nick: hello"));

        assertEquals(View.GONE, left.getVisibility());
        assertEquals(View.VISIBLE, right.getVisibility());
        assertEquals("[06:58.20]", right.getText().toString());
        assertEquals("Nick: hello", message.getText().toString());
        assertEquals(originalPaddingStart, message.getPaddingStart());
    }

    private LinearLayout inflateRow() {
        return (LinearLayout) LayoutInflater.from(mContext)
                .inflate(R.layout.chat_message, null, false);
    }

    private CharSequence message(String timestamp, String body) {
        SpannableStringBuilder text = new SpannableStringBuilder(timestamp + " " + body);
        text.setSpan(new ForegroundColorSpan(IRCColorUtils.getTimestampTextColor(mContext)),
                0, timestamp.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new MessageBuilder.TimestampSpan(),0,timestamp.length(),Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        return text;
    }

    @Test
    public void outgoingMarkLeavesNoExtraGapAfterLeftClockAndPreservesSelectableText() {
        LinearLayout row = inflateRow();
        RightClockMessageTextView body = row.findViewById(R.id.chat_message);
        TextView left = row.findViewById(R.id.chat_message_time_left);
        TextView right = row.findViewById(R.id.chat_message_time);
        io.mrarm.chatlib.dto.MessageInfo local = new io.mrarm.chatlib.dto.MessageInfo(null,
                new java.util.Date(), "hello", io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL)
                .withDelivery(io.mrarm.chatlib.dto.MessageInfo.DeliveryState.FAILED, "id", "716");
        body.setOutgoingStatus(local);
        CharSequence source = message("10:16", "Nick: hello");
        body.setText(source);
        assertEquals("Nick: hello", body.getText().toString());
        assertEquals("10:16", left.getText().toString());
        assertEquals(View.VISIBLE, right.getVisibility());
        assertEquals("\uFFFC", right.getText().toString());
        assertEquals(1, ((android.text.Spanned) right.getText()).getSpans(0, right.getText().length(),
                DeliveryStatusSpan.class).length);
        assertTrue(right.isLongClickable());
        body.setOutgoingStatus(new io.mrarm.chatlib.dto.MessageInfo(null, new java.util.Date(), "hello",
                io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL));
        body.setText(source);
        assertEquals(View.GONE, right.getVisibility());
        body.setOutgoingStatus(local);
        RightClockSettings.setEnabled(mContext, true);
        body.setText(source);
        assertEquals(View.GONE, left.getVisibility());
        assertEquals("\uFFFC10:16", right.getText().toString());
        assertEquals("Nick: hello", body.getText().toString());
        assertEquals(1, ((android.text.Spanned) right.getText()).getSpans(0, right.getText().length(),
                DeliveryStatusSpan.class).length);
        assertTrue(right.isLongClickable());
        body.setOutgoingStatus(new io.mrarm.chatlib.dto.MessageInfo(null, new java.util.Date(), "hello",
                io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL));
        body.setText(source);
        assertEquals("10:16", right.getText().toString());
        assertTrue(!right.isLongClickable());
    }
}
