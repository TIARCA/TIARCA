package io.mrarm.irc.lua;

import android.app.Activity;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import io.mrarm.chatlib.irc.IrcIdentityCache;
import io.mrarm.irc.R;
import io.mrarm.irc.util.WarningHelper;
import io.mrarm.irc.view.DialogImeInsets;

/** Main-thread-only, foreground manual moderation confirmation. */
public final class LuaEjectConfirmation {
    private static AlertDialog active;
    private static Activity owner;

    private LuaEjectConfirmation() {}

    public static void dismiss(Activity activity) {
        if (active != null && owner == activity) active.dismiss();
    }

    private static int dp(Activity activity, int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private static String observed(Activity activity, String value) {
        return value == null || value.isEmpty() ? activity.getString(R.string.lua_eject_unknown) : value;
    }

    static boolean show(Activity activity, boolean realMask, String server, String channel,
                        String nick, IrcIdentityCache.Identity identity, List<String> original,
                        Consumer<List<String>> confirm, Runnable cancel) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() ||
                active != null || identity == null ||
                LuaEjectPlan.validate(original, channel, nick) == null) return false;

        ScrollView scroll = new ScrollView(activity);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(activity, 20);
        content.setPadding(padding, dp(activity, 8), padding, dp(activity, 8));
        content.setFocusableInTouchMode(true);
        scroll.addView(content);
        TextView header = new TextView(activity);
        header.setText(activity.getString(R.string.lua_eject_identity, server, channel, nick,
                observed(activity, identity.ident), observed(activity, identity.host),
                identity.accountKnown ? (identity.account == null ? "*" : identity.account) :
                        activity.getString(R.string.lua_eject_unknown),
                observed(activity, identity.realname)));
        header.setTextIsSelectable(true);
        content.addView(header);
        TextView hint = new TextView(activity);
        hint.setText(R.string.lua_eject_hint);
        hint.setPadding(0, dp(activity, 12), 0, dp(activity, 8));
        content.addView(hint);
        List<CheckBox> boxes = new ArrayList<>();
        List<EditText> fields = new ArrayList<>();
        for (int i=0;i<original.size();i++) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);
            CheckBox box = new CheckBox(activity);
            box.setContentDescription(activity.getString(R.string.lua_eject_select, i+1));
            box.setChecked(true);
            row.addView(box);
            EditText field = new EditText(activity);
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE |
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            field.setTypeface(Typeface.MONOSPACE);
            field.setTextSize(13);
            field.setMinLines(1);
            field.setMaxLines(5);
            field.setHorizontallyScrolling(false);
            field.setContentDescription(activity.getString(R.string.lua_eject_edit, i+1));
            field.setText(original.get(i));
            row.addView(field, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            box.setOnCheckedChangeListener((button, checked) -> field.setEnabled(checked));
            boxes.add(box);
            fields.add(field);
            content.addView(row);
        }
        TextView error = new TextView(activity);
        error.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(error);
        boolean[] approved = {false};
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(realMask ? R.string.lua_eject_title_kill : R.string.lua_eject_title_espelli)
                .setView(scroll)
                .setNegativeButton(R.string.action_cancel, null)
                .setNeutralButton(R.string.action_reset, null)
                .setPositiveButton(R.string.lua_eject_execute, null)
                .create();
        dialog.setOnDismissListener(ignored -> {
            if (active == dialog) {
                active = null;
                owner = null;
            }
            if (!approved[0]) cancel.run();
        });
        dialog.setOnShowListener(ignored -> {
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v -> {
                for (int i=0;i<fields.size();i++) {
                    boxes.get(i).setChecked(true);
                    fields.get(i).setText(original.get(i));
                    fields.get(i).setError(null);
                }
                error.setText("");
            });
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
                if (WarningHelper.getActivity() != activity || activity.isFinishing() ||
                        activity.isDestroyed()) {
                    dialog.dismiss();
                    return;
                }
                List<String> selected = new ArrayList<>();
                for (int i=0;i<fields.size();i++) {
                    fields.get(i).setError(null);
                    if (!boxes.get(i).isChecked()) continue;
                    String line = fields.get(i).getText().toString();
                    if (LuaEjectPlan.validate(java.util.Collections.singletonList(line), channel, nick) == null) {
                        fields.get(i).setError(activity.getString(R.string.lua_eject_invalid));
                        fields.get(i).requestFocus();
                        return;
                    }
                    selected.add(line);
                }
                List<String> checked = LuaEjectPlan.validate(selected, channel, nick);
                if (checked == null) {
                    error.setText(R.string.lua_eject_empty);
                    return;
                }
                approved[0] = true;
                dialog.dismiss();
                confirm.accept(checked);
            });
        });
        Window window = dialog.getWindow();
        DialogImeInsets.prepare(window);
        try {
            active = dialog;
            owner = activity;
            dialog.show();
            DialogImeInsets.attach(window, scroll, dp(activity, 16));
            content.requestFocus();
            return true;
        } catch (WindowManager.BadTokenException unavailable) {
            active = null;
            owner = null;
            return false;
        }
    }
}
