package io.mrarm.irc.setup;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;

import io.mrarm.irc.R;
import io.mrarm.irc.util.BackupManifest;
import java.util.HashSet;

public class BackupActivity extends SetupActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_backup);
        findViewById(R.id.create).setOnClickListener((View v) -> {
            BackupCategoryDialog.show(this,null,BackupManifest.CATEGORIES,categories->{
                Intent intent=new Intent(BackupActivity.this,BackupPasswordActivity.class);
                intent.putStringArrayListExtra(BackupProgressActivity.ARG_CATEGORIES,new java.util.ArrayList<>(categories));
                startNextActivity(intent);
            });
        });
        findViewById(R.id.restore).setOnClickListener((View v) -> {
            Intent intent = new Intent(BackupActivity.this, BackupProgressActivity.class);
            intent.putExtra(BackupProgressActivity.ARG_RESTORE_MODE, true);
            startNextActivity(intent);
        });
    }

}
