package io.mrarm.irc;

import android.os.Bundle;
import android.net.Uri;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import io.mrarm.irc.identity.IdentityArchive;
import io.mrarm.irc.util.AppExecutors;
import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import android.view.MenuItem;

public class StorageSettingsActivity extends ThemedActivity {
    private final ActivityResultLauncher<String> identityExport = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("application/zip"),this::saveIdentityArchive);

    void exportIdentityArchive() {
        try { identityExport.launch("tiarca-archivio-identita.zip"); }
        catch(RuntimeException error) { Toast.makeText(this,R.string.identity_archive_export_failed,Toast.LENGTH_LONG).show(); }
    }

    private void saveIdentityArchive(Uri uri) {
        if(uri==null)return;
        if(!"content".equals(uri.getScheme())) {
            Toast.makeText(this,R.string.identity_archive_export_failed,Toast.LENGTH_LONG).show();return;
        }
        AppExecutors.IO.execute(()->{
            File snapshot=null;boolean success=false;
            try {
                snapshot=File.createTempFile("identity-export-", ".db",getCacheDir());
                IdentityArchive.get(this).snapshotTo(snapshot);
                OutputStream destination=getContentResolver().openOutputStream(uri,"wt");
                if(destination==null)throw new IOException("No export stream");
                try(ZipOutputStream zip=new ZipOutputStream(destination);
                    FileInputStream input=new FileInputStream(snapshot)) {
                    zip.putNextEntry(new ZipEntry("identity.sqlite"));
                    byte[] buffer=new byte[32768];int count;
                    while((count=input.read(buffer))!=-1)zip.write(buffer,0,count);
                    zip.closeEntry();
                }
                success=true;
            } catch(IOException|RuntimeException error) {
                android.util.Log.w("IdentityArchive","Export failed",error);
            } finally { if(snapshot!=null&&!snapshot.delete())snapshot.deleteOnExit(); }
            final boolean complete=success;
            runOnUiThread(()->{
                if(!isFinishing()&&!isDestroyed())Toast.makeText(this,complete?
                        R.string.identity_archive_export_done:R.string.identity_archive_export_failed,Toast.LENGTH_LONG).show();
            });
        });
    }


    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.simple_list);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);

        RecyclerView recyclerView = findViewById(R.id.items);
        LinearLayoutManager layoutManager = new LinearLayoutManager(this);
        recyclerView.setLayoutManager(layoutManager);
        StorageSettingsAdapter adapter = new StorageSettingsAdapter(this);
        recyclerView.setItemAnimator(null);
        recyclerView.setAdapter(adapter);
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
