package io.mrarm.irc.dialog;

import android.app.Activity;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.TextWatcher;
import android.text.style.StyleSpan;
import android.text.style.BackgroundColorSpan;
import android.graphics.Color;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.List;

import io.mrarm.chatlib.dto.MessageFilterOptions;
import io.mrarm.chatlib.dto.MessageId;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.irc.R;
import io.mrarm.irc.chat.ChatFragment;

/** Searches retained history of the active channel or query, off the UI thread. */
public class ChatMessageSearchDialog {

    private final Activity activity;
    private final ChatFragment fragment;
    private final String channel;
    private final List<Result> matches = new ArrayList<>();
    private EditText query;
    private TextView status;
    private TextView preview;
    private Button previous;
    private Button next;
    private int current = -1;
    private volatile int loadGeneration;
    private final android.os.Handler searchHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable pendingSearch;
    private boolean loading;
    private boolean loadFailed;
    private CheckBox includeEvents;
    private CheckBox wholeWords;

    public ChatMessageSearchDialog(Activity activity, ChatFragment fragment) {
        this.activity = activity;
        this.fragment = fragment;
        this.channel = fragment.getCurrentChannel();
    }

    public void show() {
        show(null);
    }

    public void show(String initialQuery) {
        int padding = (int) (16 * activity.getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(padding, padding / 2, padding, 0);

        query = new EditText(activity);
        query.setSingleLine(true);
        query.setHint(R.string.search_messages_hint);
        if (initialQuery != null) {
            query.setText(initialQuery);
            query.setSelection(query.length());
        }
        root.addView(query, new LinearLayout.LayoutParams(-1, -2));

        includeEvents = new CheckBox(activity);
        includeEvents.setText(R.string.search_messages_include_events);
        root.addView(includeEvents, new LinearLayout.LayoutParams(-1, -2));

        wholeWords = new CheckBox(activity);
        wholeWords.setText(R.string.search_messages_whole_words);
        wholeWords.setChecked(false);
        root.addView(wholeWords, new LinearLayout.LayoutParams(-1, -2));

        status = new TextView(activity);
        status.setText(R.string.search_messages_loading);
        status.setPadding(0, padding / 2, 0, padding / 2);
        root.addView(status, new LinearLayout.LayoutParams(-1, -2));

        preview = new TextView(activity);
        preview.setTypeface(Typeface.MONOSPACE);
        preview.setTextIsSelectable(false);
        preview.setClickable(true);
        preview.setFocusable(true);
        preview.setPadding(padding / 2, padding / 2, padding / 2, padding / 2);
        root.addView(preview, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout controls = new LinearLayout(activity);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        previous = new Button(activity);
        previous.setText(R.string.search_previous);
        next = new Button(activity);
        next.setText(R.string.search_next);
        controls.addView(previous, new LinearLayout.LayoutParams(0, -2, 1));
        controls.addView(next, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(controls, new LinearLayout.LayoutParams(-1, -2));

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.search_messages_title)
                .setView(root)
                .setNegativeButton(R.string.action_close, null)
                .create();
        previous.setEnabled(false);
        next.setEnabled(false);
        previous.setOnClickListener(v -> move(-1));
        next.setOnClickListener(v -> move(1));
        preview.setOnClickListener(v -> openCurrentResult(dialog));
        query.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { loadMessages(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        includeEvents.setOnCheckedChangeListener((button, checked) -> loadMessages());
        wholeWords.setOnCheckedChangeListener((button, checked) -> loadMessages());
        dialog.setOnDismissListener(ignored -> {
            ++loadGeneration;
            if(pendingSearch!=null)searchHandler.removeCallbacks(pendingSearch);
        });
        dialog.show();
        query.requestFocus();
        loadMessages();
    }

    private void loadMessages() {
        final int generation=++loadGeneration;
        if(pendingSearch!=null)searchHandler.removeCallbacks(pendingSearch);
        final String needle=query.getText().toString().trim();
        final boolean withEvents=includeEvents.isChecked(),exact=wholeWords.isChecked();
        matches.clear();current=-1;loadFailed=false;
        loading=!needle.isEmpty();
        updateResult();
        if(needle.isEmpty())return;
        pendingSearch=()->{
            if(generation!=loadGeneration)return;
            io.mrarm.chatlib.message.MessageStorageApi storage=
                    fragment.getConnectionInfo().getApiInstance().getMessageStorageApi();
            if(!(storage instanceof io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi)) {
                loading=false;loadFailed=true;updateResult();return;
            }
            MessageFilterOptions options=new MessageFilterOptions();
            options.restrictToMessageTypes=ChatMessageSearchContent.types(withEvents);
            // Only matching rows survive a batch. All filtering is on the
            // storage worker; the UI gets one completed, ordered result.
            List<Result> found=new ArrayList<>();
            ((io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi)storage).scanHistory(
                    channel,options,false,()->generation!=loadGeneration,
                    (id,message)->{
                        if(ChatMessageSearchContent.isSearchable(message)&&
                                ChatMessageSearchContent.matches(ChatMessageSearchContent.nick(message),
                                        ChatMessageSearchContent.body(message),needle,exact))
                            found.add(new Result(id,message));
                        return true;
                    },()->activity.runOnUiThread(()->{
                        if(generation!=loadGeneration)return;
                        if(storage!=fragment.getConnectionInfo().getApiInstance().getMessageStorageApi()||
                                !channel.equals(fragment.getCurrentChannel())) {
                            loading=false;loadFailed=true;updateResult();return;
                        }
                        java.util.Collections.reverse(found);
                        matches.addAll(found);current=matches.isEmpty()?-1:matches.size()-1;
                        loading=false;updateResult();
                    }),error->activity.runOnUiThread(()->{
                        if(generation!=loadGeneration)return;
                        loading=false;loadFailed=true;updateResult();
                    }));
        };
        searchHandler.postDelayed(pendingSearch,250);
    }

    private void move(int delta) {
        if (matches.isEmpty())
            return;
        current = (current + delta + matches.size()) % matches.size();
        updateResult();
    }

    private void updateResult() {
        boolean enabled = current >= 0;
        previous.setEnabled(enabled);
        next.setEnabled(enabled);
        preview.setEnabled(enabled);
        if (!enabled) {
            if (loading)
                status.setText(R.string.search_messages_loading);
            else if (loadFailed)
                status.setText(R.string.search_messages_failed);
            else
                status.setText(query.getText().toString().trim().isEmpty()
                        ? activity.getString(R.string.search_messages_hint)
                        : activity.getString(R.string.search_messages_no_results));
            preview.setText("");
            return;
        }
        Result result = matches.get(current);
        status.setText(activity.getString(R.string.search_messages_count,
                current + 1, matches.size()));
        String date = result.message.getDate() == null ? "" :
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                        .format(result.message.getDate());
        String text = date + "  " + result.nick + "\n" + result.body;
        SpannableString highlighted = new SpannableString(text);
        String needle = query.getText().toString().trim();
        boolean exact = wholeWords.isChecked();
        int nickOffset = date.length() + 2;
        highlightMatches(highlighted, result.nick, needle, nickOffset, exact);
        highlightMatches(highlighted, result.body, needle, nickOffset + result.nick.length() + 1, exact);
        preview.setText(highlighted);
    }

    private static void highlightMatches(SpannableString highlighted, String field,
                                         String needle, int offset, boolean wholeWords) {
        int start = 0;
        while ((start = ChatMessageSearchContent.indexOfIgnoreCase(
                field, needle, start, wholeWords)) >= 0) {
            int end = start + needle.length();
            highlighted.setSpan(new StyleSpan(Typeface.BOLD), offset + start, offset + end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            highlighted.setSpan(new BackgroundColorSpan(Color.rgb(100, 60, 130)),
                    offset + start, offset + end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            start = end;
        }
    }

    private void openCurrentResult(AlertDialog dialog) {
        if (current < 0 || current >= matches.size())
            return;
        Result result = matches.get(current);
        dialog.dismiss();
        boolean revealPresence = ChatMessageSearchContent.isPresence(result.message.getType());
        fragment.setCurrentChannel(channel, result.id.toString(), revealPresence);
    }

    private static class Result {
        final MessageId id;
        final MessageInfo message;
        final String nick;
        final String body;
        Result(MessageId id, MessageInfo message) {
            this.id = id;
            this.message = message;
            nick = ChatMessageSearchContent.nick(message);
            body = ChatMessageSearchContent.body(message);
        }
    }
}