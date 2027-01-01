package io.mrarm.irc.identity;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;

/** Crash-recoverable one-time reset of endpoint-scoped identities and incompatible PVT owners. */
public final class IdentityCutoverReset {
    private static final String MARKER="identity-network-v21-cutover.state";
    private static final String DONE="DONE\n";
    private static final String STARTED="STARTED\n";
    private static final String ARCHIVE="irc-identities.db";
    private static final String PVT_PROTECTION_PREFIX="private_history_protected_";
    private IdentityCutoverReset() {}

    /** Must run before settings, history or identity stores are initialized. */
    public static boolean run(Context context) throws IOException {
        Context app=context.getApplicationContext();
        File marker=new File(app.getNoBackupFilesDir(),MARKER);
        File external=app.getExternalFilesDir(null);
        List<File> roots=new ArrayList<>();
        roots.add(new File(app.getFilesDir(),"chat-logs"));
        if(external!=null)roots.add(new File(external,"chat-logs"));
        SharedPreferences preferences=io.mrarm.irc.util.DefaultPreferences.get(app);
        return resetNetworkNamespaceOnce(marker,new File(app.getNoBackupFilesDir(),ARCHIVE),roots,
                ()->clearProtectionPreferences(preferences));
    }

    static boolean resetNetworkNamespaceOnce(File marker,File archive,List<File> historyRoots,
            ResetPreferences resetPreferences) throws IOException {
        if(marker.isFile()&&DONE.equals(read(marker)))return false;
        if(marker.exists()&&!marker.isFile())throw new IOException("Invalid network cutover marker");
        write(marker,STARTED);
        deleteDatabase(archive);
        for(File root:historyRoots)clearPrivateStreams(root);
        if(resetPreferences!=null)resetPreferences.run();
        write(marker,DONE);
        return true;
    }

    private static void clearPrivateStreams(File root) throws IOException {
        if(root==null||!"chat-logs".equals(root.getName()))
            throw new IOException("Refusing to reset an unscoped history path");
        if(!root.isDirectory())return;
        List<Path> databases=new ArrayList<>();
        try(java.util.stream.Stream<Path> walk=Files.walk(root.toPath())) {
            walk.filter(path->Files.isRegularFile(path)
                    &&"messages-history.db".equals(path.getFileName().toString())).forEach(databases::add);
        }
        for(Path path:databases) {
            io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi storage=
                    new io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi(path.toFile().getParentFile());
            try { storage.clearHistoryStreams(true,false).get(); }
            catch(InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while clearing incompatible private histories",error);
            } catch(ExecutionException error) {
                throw new IOException("Unable to clear incompatible private histories",error.getCause());
            } finally { storage.dispose(); }
        }
    }

    static void clearProtectionPreferences(SharedPreferences preferences) throws IOException {
        SharedPreferences.Editor edit=preferences.edit();boolean changed=false;
        for(String key:preferences.getAll().keySet())if(key.startsWith(PVT_PROTECTION_PREFIX)){
            edit.remove(key);changed=true;
        }
        if(changed&&!edit.commit())throw new IOException("Cannot reset old private-history owner preferences");
    }

    private static String read(File file) throws IOException {return new String(Files.readAllBytes(file.toPath()),java.nio.charset.StandardCharsets.UTF_8);}
    private static void write(File marker,String value) throws IOException {
        File parent=marker.getParentFile();if(parent!=null&&!parent.isDirectory()&&!parent.mkdirs())throw new IOException("Cannot create cutover marker directory");
        File temp=new File(marker.getPath()+".tmp");
        try(FileOutputStream output=new FileOutputStream(temp)){output.write(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));output.getFD().sync();}
        try{Files.move(temp.toPath(),marker.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
        catch(IOException error){Files.deleteIfExists(temp.toPath());throw error;}
    }
    private static void deleteDatabase(File file) throws IOException {
        if(file==null)return;
        for(String suffix:new String[]{"","-wal","-shm","-journal"})Files.deleteIfExists(new File(file.getPath()+suffix).toPath());
    }
    interface ResetPreferences {void run() throws IOException;}
}
