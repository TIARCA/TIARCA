package io.mrarm.irc;

import android.os.Bundle;
import android.net.Uri;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import io.mrarm.irc.identity.IdentityArchiveImport;
import io.mrarm.irc.identity.PrivateHistoryManager;
import io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi;
import io.mrarm.chatlib.irc.IRCConnection;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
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
    private StorageSettingsAdapter storageAdapter;
    private File pendingIdentityImport;
    private final ActivityResultLauncher<String[]> identityImport = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(),this::prepareIdentityImport);
    private final ActivityResultLauncher<String> identityExport = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("application/zip"),this::saveIdentityArchive);

    void exportIdentityArchive() {
        try { identityExport.launch("tiarca-archivio-identita.zip"); }
        catch(RuntimeException error) { Toast.makeText(this,R.string.identity_archive_export_failed,Toast.LENGTH_LONG).show(); }
    }

    void importIdentityArchive() {
        try { identityImport.launch(new String[]{"application/zip","application/octet-stream"}); }
        catch(RuntimeException error) { Toast.makeText(this,R.string.identity_archive_import_failed,Toast.LENGTH_LONG).show(); }
    }

    private void prepareIdentityImport(Uri uri) {
        if(uri==null)return;
        AppExecutors.IO.execute(()->{
            File staged=null;
            try {
                staged=IdentityArchiveImport.prepare(this,uri);
                final File prepared=staged;
                runOnUiThread(()->{
                    if(isFinishing()||isDestroyed()){IdentityArchiveImport.discard(prepared);return;}
                    pendingIdentityImport=prepared;
                    new AlertDialog.Builder(this).setTitle(R.string.identity_archive_import)
                            .setMessage(R.string.identity_archive_import_confirm)
                            .setNegativeButton(R.string.action_cancel,(dialog,which)->discardPendingIdentityImport())
                            .setOnCancelListener(dialog->discardPendingIdentityImport())
                            .setOnDismissListener(dialog->discardPendingIdentityImport())
                            .setPositiveButton(android.R.string.ok,(dialog,which)->{pendingIdentityImport=null;applyIdentityImport(prepared);})
                            .show();
                });
            } catch(IOException|RuntimeException error) {
                if(staged!=null)IdentityArchiveImport.discard(staged);
                android.util.Log.w("IdentityArchive","Import validation failed",error);
                runOnUiThread(()->{
                    if(!isFinishing()&&!isDestroyed())
                        Toast.makeText(this,R.string.identity_archive_import_failed,Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void discardPendingIdentityImport() {
        File old=pendingIdentityImport;pendingIdentityImport=null;if(old!=null)IdentityArchiveImport.discard(old);
    }

    @Override protected void onDestroy() {
        discardPendingIdentityImport();
        super.onDestroy();
    }

    private void applyIdentityImport(File staged) {
        if(!IdentityArchiveImport.begin()) {
            IdentityArchiveImport.discard(staged);Toast.makeText(this,R.string.identity_archive_import_failed,Toast.LENGTH_LONG).show();return;
        }
        ServerConnectionManager manager;
        List<IRCConnection> transports=new ArrayList<>();
        List<SQLiteMessageStorageApi> historyStores=new ArrayList<>();
        try {
            manager=ServerConnectionManager.getInstance(this);
            for(ServerConnectionInfo connection:manager.getConnections()) {
                if(connection.getApiInstance() instanceof IRCConnection) {
                    IRCConnection api=(IRCConnection)connection.getApiInstance();
                    transports.add(api);
                    if(api.getMessageStorageApi() instanceof SQLiteMessageStorageApi) {
                        SQLiteMessageStorageApi history=(SQLiteMessageStorageApi)api.getMessageStorageApi();
                        if(!historyStores.contains(history))historyStores.add(history);
                    }
                }
            }
            manager.disconnectAndRemoveAllConnections(true);
        } catch(RuntimeException error) {
            IdentityArchiveImport.end();IdentityArchiveImport.discard(staged);
            Toast.makeText(this,R.string.identity_archive_import_failed,Toast.LENGTH_LONG).show();return;
        }
        Toast.makeText(this,R.string.identity_archive_import_wait,Toast.LENGTH_LONG).show();
        try {AppExecutors.IO.execute(()->{
            boolean success=false,privateConflict=false;
            try {
                if(!manager.getConnections().isEmpty())throw new IOException("Servers did not disconnect");
                long until=android.os.SystemClock.elapsedRealtime()+30000L;
                for(IRCConnection transport:transports)while(!transport.isFullyStopped()) {
                    if(android.os.SystemClock.elapsedRealtime()>=until)throw new IOException("IRC transport did not stop");
                    Thread.sleep(100);
                }
                for(SQLiteMessageStorageApi history:historyStores) {
                    long left=until-android.os.SystemClock.elapsedRealtime();
                    if(left<=0)throw new IOException("History queues did not drain");
                    history.listPrivateHistories().get(left,TimeUnit.MILLISECONDS);
                    history.dispose();
                }
                Set<String> owners=PrivateHistoryManager.importOwnerInventory(this);
                IdentityArchive.get(this).replaceFrom(staged,owners);
                success=true;
            } catch(Exception error) {
                privateConflict=error instanceof IdentityArchiveImport.PrivateHistoryConflict;
                if(error instanceof InterruptedException)Thread.currentThread().interrupt();
                android.util.Log.w("IdentityArchive","Import failed",error);
            } finally {
                try {IdentityArchiveImport.discard(staged);} finally {IdentityArchiveImport.end();}
            }
            final boolean complete=success,conflict=privateConflict;
            runOnUiThread(()->{
                if(isFinishing()||isDestroyed())return;
                if(complete&&storageAdapter!=null)storageAdapter.refreshServerLogs(this);
                Toast.makeText(this,complete?R.string.identity_archive_import_done:
                        conflict?R.string.identity_archive_import_pvt_conflict:R.string.identity_archive_import_failed,Toast.LENGTH_LONG).show();
            });
        });} catch(RuntimeException error) {
            IdentityArchiveImport.end();IdentityArchiveImport.discard(staged);
            Toast.makeText(this,R.string.identity_archive_import_failed,Toast.LENGTH_LONG).show();
        }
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
