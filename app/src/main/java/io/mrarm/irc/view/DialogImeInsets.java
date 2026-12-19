package io.mrarm.irc.view;

import android.graphics.Rect;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ScrollView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

/** Shared keyboard handling for scrollable moderation dialogs. */
public final class DialogImeInsets {
    private DialogImeInsets() {}

    public static void prepare(Window window) {
        if (window == null) return;
        if (Build.VERSION.SDK_INT < 30) {
            prepareLegacy(window);
        } else {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            WindowCompat.setDecorFitsSystemWindows(window, false);
        }
    }

    // Only Android 9/10: native resize is needed before reliable IME insets.
    @SuppressWarnings("deprecation")
    private static void prepareLegacy(Window window) {
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN |
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    public static void attach(Window window, ScrollView scroll, int margin) {
        if (window == null) return;
        if (Build.VERSION.SDK_INT >= 30) {
            View root = window.findViewById(android.R.id.content);
            if (root != null) {
                int l = root.getPaddingLeft(), t = root.getPaddingTop();
                int r = root.getPaddingRight(), b = root.getPaddingBottom();
                ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
                    Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() |
                            WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
                    view.setPadding(l + safe.left, t + safe.top, r + safe.right, b + safe.bottom);
                    return insets;
                });
                ViewCompat.requestApplyInsets(root);
            }
        }
        scroll.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (b - t >= oldB - oldT) return;
            View focused = scroll.findFocus();
            if (!(focused instanceof EditText)) return;
            focused.post(() -> {
                if (!focused.isFocused() || !focused.isAttachedToWindow()) return;
                Rect rect = new Rect();
                focused.getDrawingRect(rect);
                scroll.offsetDescendantRectToMyCoords(focused, rect);
                int desired = Math.max(0, rect.bottom - scroll.getHeight() + margin);
                if (desired > scroll.getScrollY()) scroll.smoothScrollTo(0, desired);
            });
        });
    }
}
