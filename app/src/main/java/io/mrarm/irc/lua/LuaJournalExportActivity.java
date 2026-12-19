package io.mrarm.irc.lua;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import io.mrarm.irc.R;
import io.mrarm.irc.ThemedActivity;
import io.mrarm.irc.util.AppExecutors;
import java.io.File;
import java.io.IOException;

/** Explicit SAF save, read-back verification, then a separate native delete confirmation.
 * Non-exported; only immutable, scoped rotated files can be selected. */
public final class LuaJournalExportActivity extends ThemedActivity {
    private String script, server, archiveName, filename, verifiedDigest;
    private int phase; // 0 picker, 1 copying, 2 confirmed export, 3 deleting
    private TextView status;
    private final ActivityResultLauncher<String> picker = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("application/x-ndjson"), this::save);

    static void open(Context context, String script, String server, String archive, String filename) {
        Intent intent = new Intent(context, LuaJournalExportActivity.class)
                .putExtra("script", script).putExtra("server", server)
                .putExtra("archive", archive).putExtra("filename", filename)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        script = getIntent().getStringExtra("script");
        server = getIntent().getStringExtra("server");
        archiveName = getIntent().getStringExtra("archive");
        filename = getIntent().getStringExtra("filename");
        status = new TextView(this);
        status.setGravity(Gravity.CENTER);
        status.setText(R.string.lua_journal_save_wait);
        setContentView(status);
        try {
            new LuaScriptJournal(this).requireArchive(script, server, archiveName);
            if (filename == null || !filename.endsWith(".jsonl")) throw new IOException("Invalid filename");
        } catch (IOException | RuntimeException error) {
            retained(R.string.lua_journal_save_failed);
            return;
        }
        if (state == null) {
            try { picker.launch(filename); }
            catch (RuntimeException error) { retained(R.string.lua_journal_save_failed); }
        } else {
            phase = state.getInt("phase");
            verifiedDigest = state.getString("digest");
            if (phase == 2 && verifiedDigest != null) confirmDelete();
            // An interrupted save/delete cannot be assumed successful. Never
            // resume destructive work without a fresh verification/confirmation.
            else if (phase != 0) retained(R.string.lua_journal_save_interrupted);
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt("phase", phase);
        out.putString("digest", verifiedDigest);
        super.onSaveInstanceState(out);
    }

    private void save(Uri uri) {
        if (uri == null) { retained(R.string.lua_journal_save_cancelled); return; }
        if (!"content".equals(uri.getScheme())) { retained(R.string.lua_journal_save_failed); return; }
        phase = 1;
        status.setText(R.string.lua_journal_save_wait);
        AppExecutors.IO.execute(() -> {
            try {
                File archive = new LuaScriptJournal(this).requireArchive(script, server, archiveName);
                String digest = LuaScriptJournal.copyVerified(archive,
                        getContentResolver().openOutputStream(uri, "wt"),
                        () -> getContentResolver().openInputStream(uri));
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    verifiedDigest = digest;
                    phase = 2;
                    confirmDelete();
                });
            } catch (IOException | RuntimeException error) {
                runOnUiThread(() -> retained(R.string.lua_journal_save_failed));
            }
        });
    }

    private void confirmDelete() {
        status.setText(R.string.lua_journal_saved_verified);
        new AlertDialog.Builder(this).setTitle(R.string.lua_journal_delete_title)
                .setMessage(getString(R.string.lua_journal_delete_message, filename))
                .setPositiveButton(R.string.lua_journal_delete_confirm, (d,w) -> delete())
                .setNegativeButton(R.string.lua_journal_keep_archive, (d,w) -> finish())
                .setOnCancelListener(d -> finish()).show();
    }

    private void delete() {
        phase = 3;
        status.setText(R.string.lua_journal_delete_wait);
        final String digest = verifiedDigest;
        AppExecutors.IO.execute(() -> {
            try {
                new LuaScriptJournal(this).deleteConfirmedArchive(script, server, archiveName, digest);
                runOnUiThread(() -> result(R.string.lua_journal_delete_success));
            } catch (IOException | RuntimeException error) {
                runOnUiThread(() -> result(R.string.lua_journal_delete_failed));
            }
        });
    }

    private void retained(int message) { result(message); }

    private void result(int message) {
        if (isFinishing() || isDestroyed()) return;
        new AlertDialog.Builder(this).setMessage(message)
                .setPositiveButton(android.R.string.ok, (d,w) -> finish())
                .setOnCancelListener(d -> finish()).show();
    }
}
