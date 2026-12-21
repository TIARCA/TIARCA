package io.mrarm.irc;

import android.os.Bundle;
import android.view.MenuItem;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

public class StorageSettingsActivity extends IdentityArchiveTransferActivity {
    private StorageSettingsAdapter storageAdapter;

    @Override
    protected void onIdentityArchiveImported() {
        if (storageAdapter != null) storageAdapter.refreshServerLogs(this);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.simple_list);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);

        RecyclerView recyclerView = findViewById(R.id.items);
        LinearLayoutManager layoutManager = new LinearLayoutManager(this);
        recyclerView.setLayoutManager(layoutManager);
        storageAdapter = new StorageSettingsAdapter(this);
        recyclerView.setItemAnimator(null);
        recyclerView.setAdapter(storageAdapter);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

}
