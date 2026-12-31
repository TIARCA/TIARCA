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
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Crash-recoverable one-time deletion of incompatible identity and chat-history state. */
public final class IdentityCutoverReset {
    private static final String MARKER="identity-cutover-c-v1.state";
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
        return resetOnce(marker,new File(app.getNoBackupFilesDir(),ARCHIVE),roots,
                ()->clearProtectionPreferences(preferences));
    }

    static void clearProtectionPreferences(SharedPreferences preferences) throws IOException {
        SharedPreferences.Editor edit=preferences.edit();boolean changed=false;
        for(String key:preferences.getAll().keySet())if(key.startsWith(PVT_PROTECTION_PREFIX)){
            edit.remove(key);changed=true;
        }
        if(changed&&!edit.commit())throw new IOException("Cannot reset old private-history owner preferences");
    }

    static boolean resetOnce(File marker,File archive,List<File> historyRoots,ResetPreferences resetPreferences) throws IOException {
        if(marker.isFile()&&DONE.equals(read(marker)))return false;
        if(marker.exists()&&!marker.isFile())throw new IOException("Invalid cutover marker");
        write(marker,STARTED);
        deleteDatabase(archive);
        for(File root:historyRoots) {
            if(root==null||!"chat-logs".equals(root.getName()))throw new IOException("Refusing to reset an unscoped history path");
            deleteTree(root.toPath());
        }
        if(resetPreferences!=null)resetPreferences.run();
        write(marker,DONE);
        return true;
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
    private static void deleteTree(Path root) throws IOException {
        if(!Files.exists(root,java.nio.file.LinkOption.NOFOLLOW_LINKS))return;
        List<Path> paths=new ArrayList<>();
        try(java.util.stream.Stream<Path> walk=Files.walk(root)){walk.forEach(paths::add);}
        Collections.sort(paths,Collections.reverseOrder());
        for(Path path:paths)Files.delete(path);
    }
    interface ResetPreferences {void run() throws IOException;}
}
