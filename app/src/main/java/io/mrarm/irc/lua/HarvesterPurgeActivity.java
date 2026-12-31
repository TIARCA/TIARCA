package io.mrarm.irc.lua;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import io.mrarm.irc.R;
import java.io.IOException;
import java.util.Locale;

/** Explicit Android confirmation for the destructive Harvester journal purge. */
public final class HarvesterPurgeActivity extends Activity {
    static final String SCRIPT_ID="harvester_script_id";
    static final String SERVER_ID="harvester_server_id";
    static final String ALL_NETWORKS="harvester_all_networks";
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String script=getIntent().getStringExtra(SCRIPT_ID),server=getIntent().getStringExtra(SERVER_ID);
        boolean all=getIntent().getBooleanExtra(ALL_NETWORKS,false);
        if(script==null||server==null){finish();return;}
        final long bytes;
        try{bytes=LuaScriptDispatcher.get(this).estimateHarvesterPurge(script,server,all);}
        catch(IOException error){new AlertDialog.Builder(this).setTitle(R.string.harvester_purge_unavailable)
                .setMessage(error.getMessage()).setPositiveButton(android.R.string.ok,(d,w)->finish()).setOnCancelListener(d->finish()).show();return;}
        String scope=getString(all?R.string.harvester_purge_scope_all:R.string.harvester_purge_scope_network);
        String message=getString(R.string.harvester_purge_message,scope,format(bytes));
        new AlertDialog.Builder(this).setTitle(R.string.harvester_purge_title).setMessage(message)
                .setNegativeButton(R.string.backup_restore_retention_cancel,(d,w)->finish())
                .setPositiveButton(R.string.harvester_purge_delete,(d,w)->{
                    LuaScriptDispatcher.get(this).purgeHarvesterJournals(script,server,all);finish();
                }).setOnCancelListener(d->finish()).show();
    }
    private static String format(long bytes) {
        if(bytes<1024)return bytes+" B";
        if(bytes<1024L*1024)return String.format(Locale.ROOT,"%.1f KiB",bytes/1024.0);
        return String.format(Locale.ROOT,"%.1f MiB",bytes/(1024.0*1024.0));
    }
}
