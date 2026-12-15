package io.mrarm.irc.util;

import android.content.Context;
import android.graphics.Typeface;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class IRCColorUtilsTest {
    private final Context context=ApplicationProvider.getApplicationContext();

    @Test public void plainTextDoesNotAllocateFormattingObjects(){
        String text="ordinary Unicode text é 🙂";
        assertSame(text,IRCColorUtils.getFormattedString(context,text));
        assertEquals("",IRCColorUtils.getFormattedString(context,null).toString());
    }

    @Test public void terminalColorCodeAndLiteralCommaAreSafe(){
        assertEquals("hello",IRCColorUtils.getFormattedString(context,"hello\u000304").toString());
        CharSequence result=IRCColorUtils.getFormattedString(context,"\u000304,hello");
        assertEquals(",hello",result.toString());
        assertTrue(((Spanned)result).getSpans(0,result.length(),ForegroundColorSpan.class).length>0);
        assertEquals("hello",IRCColorUtils.getFormattedString(context,"\u000304,01hello").toString());
    }

    @Test public void newlineResetsTogglesBeforeNextLine(){
        Spanned result=(Spanned)IRCColorUtils.getFormattedString(context,"\u0002one\n\u0002two");
        assertEquals("one\ntwo",result.toString());
        for(int i:new int[]{0,4}){
            StyleSpan[] spans=result.getSpans(i,i+1,StyleSpan.class);
            assertEquals(1,spans.length);
            assertEquals(Typeface.BOLD,spans[0].getStyle());
        }
    }
}
