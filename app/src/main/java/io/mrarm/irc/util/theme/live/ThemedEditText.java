package io.mrarm.irc.util.theme.live;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.os.Build;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.annotation.RequiresApi;
import android.util.AttributeSet;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import java.lang.reflect.Field;

import io.mrarm.irc.R;
import io.mrarm.irc.util.ColorFilterWorkaroundDrawable;
import io.mrarm.irc.util.StyledAttributesHelper;

final class ThemedEditText {

    private static final int[] THEME_ATTRS = { R.attr.colorControlActivated,
            R.attr.colorControlNormal };

    private static Field sFieldTextViewCursorDrawableRes;
    private static Field sFieldTextViewEditor;
    private static Field sFieldEditorCursorDrawable;

    public static void setupTheming(EditText editText, LiveThemeComponent component, AttributeSet attrs, int defStyleAttr) {
        Resources.Theme t = component.getTheme();
        StyledAttributesHelper r = StyledAttributesHelper.obtainStyledAttributes(editText.getContext(), t, attrs, THEME_ATTRS, defStyleAttr);
        component.addColorAttr(r, R.attr.colorControlActivated, (c) -> setCursorDrawableColor(editText, c));
        component.addColorAttr(r, R.attr.colorControlActivated, (c) -> setBackgroundActiveColor(editText, component));
        component.addColorAttr(r, R.attr.colorControlNormal, (c) -> setBackgroundActiveColor(editText, component));
        r.recycle();
    }

    public static void setBackgroundActiveColor(View editText, LiveThemeComponent component) {
        LiveThemeManager lmgr = component.getLiveThemeManager();
        if (editText.getBackground() == null || lmgr == null)
            return;
        int accentColor = lmgr.getColor(/* R.attr.colorControlActivated */ R.attr.colorAccent);
        int normalColor = lmgr.getColor(/* R.attr.colorControlNormal */ android.R.attr.textColorSecondary);
        int disabledColor = ColorUtils.setAlphaComponent(normalColor, (int) (255.f *
                StyledAttributesHelper.getFloat(editText.getContext(), android.R.attr.disabledAlpha, 1.f)));
        int[][] states = new int[][]{
                new int[]{-android.R.attr.state_enabled},
                new int[]{-android.R.attr.state_pressed, -android.R.attr.state_focused},
                new int[]{}
        };
        int[] colors = new int[]{
                disabledColor,
                normalColor,
                accentColor
        };
        ColorStateList list = new ColorStateList(states, colors);
        // A single workaround wrapper is enough; nesting on every color
        // change grows the drawable chain for the lifetime of the editor.
        if(!(editText.getBackground() instanceof ColorFilterWorkaroundDrawable)
                && editText.getBackground().getConstantState()!=null)
            editText.setBackground(new ColorFilterWorkaroundDrawable(editText.getBackground()));
        ViewCompat.setBackgroundTintList(editText, list);
    }

    // https://stackoverflow.com/questions/11554078/set-textcursordrawable-programmatically/#26544231
    // https://stackoverflow.com/questions/40889455/how-to-change-color-of-the-bubbleunder-cursor-on-editview-programatically/#44333069
    public static void setCursorDrawableColor(EditText editText, int color) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            setCursorDrawableColorApi29(editText, color);
            return;
        }
        setCursorDrawableColorLegacy(editText, color);
    }

    private static Drawable tintDrawable(Drawable drawable, int color) {
        if (drawable == null) {
            return null;
        }
        Drawable tinted = DrawableCompat.wrap(drawable.mutate());
        DrawableCompat.setTint(tinted, color);
        return tinted;
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private static void setCursorDrawableColorApi29(EditText editText, int color) {
        editText.setTextCursorDrawable(tintDrawable(editText.getTextCursorDrawable(), color));
        editText.setTextSelectHandle(tintDrawable(editText.getTextSelectHandle(), color));
        editText.setTextSelectHandleLeft(tintDrawable(editText.getTextSelectHandleLeft(), color));
        editText.setTextSelectHandleRight(tintDrawable(editText.getTextSelectHandleRight(), color));
    }

    @SuppressLint({"SoonBlockedPrivateApi", "DiscouragedPrivateApi"})
    private static void setCursorDrawableColorLegacy(EditText editText, int color) {
        Object editor;
        try {
            if (sFieldTextViewEditor == null) {
                sFieldTextViewEditor = TextView.class.getDeclaredField("mEditor");
                sFieldTextViewEditor.setAccessible(true);
            }
            editor = sFieldTextViewEditor.get(editText);
        } catch (Throwable ignored) {
            return;
        }
        try {
            if (sFieldTextViewCursorDrawableRes == null) {
                sFieldTextViewCursorDrawableRes = TextView.class.getDeclaredField("mCursorDrawableRes");
                sFieldTextViewCursorDrawableRes.setAccessible(true);
            }
            int res = sFieldTextViewCursorDrawableRes.getInt(editText);
            if (sFieldEditorCursorDrawable == null) {
                sFieldEditorCursorDrawable = editor.getClass().getDeclaredField("mCursorDrawable");
                sFieldEditorCursorDrawable.setAccessible(true);
            }
            Drawable[] drawables = new Drawable[2];
            drawables[0] = tintDrawable(ContextCompat.getDrawable(editText.getContext(), res), color);
            drawables[1] = drawables[0];
            sFieldEditorCursorDrawable.set(editor, drawables);
        } catch (Throwable ignored) {
        }
        // API 28 has no public selection-handle setters. Keep its native handles;
        // the former reflection loop only loaded drawables and never installed them.

    }

}
