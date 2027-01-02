package io.mrarm.irc.setup;

import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;

import io.mrarm.irc.R;

public class BackupCompleteActivity extends SetupBigHeaderActivity {

    public static final String ARG_DESC_TEXT = "desc_text";
    public static final String ARG_RESTORE_MODE = "restore_mode";
    public static final String ARG_CREDENTIAL_WARNINGS = "credential_warnings";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setCustomContentView(R.layout.activity_backup_complete);
        super.onCreate(savedInstanceState);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                setSetupFinished();
            }
        });
        if (getIntent().getBooleanExtra(ARG_RESTORE_MODE, false))
            setTitle(R.string.title_activity_restore);

        int desc = getIntent().getIntExtra(ARG_DESC_TEXT, -1);
        if (desc != -1) {
            TextView description = findViewById(R.id.desc);
            description.setText(desc);
            if (getIntent().getBooleanExtra(ARG_RESTORE_MODE, false) &&
                    desc == R.string.backup_restored) {
                java.util.ArrayList<String> warnings = getIntent().getStringArrayListExtra(
                        ARG_CREDENTIAL_WARNINGS);
                if (warnings != null && !warnings.isEmpty()) {
                    description.append("\n\n" + getString(
                            R.string.backup_restore_credentials_unavailable,
                            TextUtils.join("\n", warnings)));
                }
            }
        }
        findViewById(R.id.finish).setOnClickListener((View v) -> {
            setSetupFinished();
        });
    }

}
