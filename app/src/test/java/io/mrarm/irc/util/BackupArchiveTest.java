package io.mrarm.irc.util;

import net.lingala.zip4j.ZipFile;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.zip.ZipEntry;
import static org.junit.Assert.*;

public class BackupArchiveTest {
    @Rule public TemporaryFolder folder=new TemporaryFolder();

    @Test public void sequentialPlainAndEncryptedEntriesRoundTrip() throws Exception {
        for(String password:new String[]{null,"example-password"}){
            File file=folder.newFile(),target=folder.newFile();
            byte[] binary=new byte[50001];
            new java.util.Random(42).nextBytes(binary);
            try(OutputStream output=new FileOutputStream(file);
                BackupArchive.Writer archive=new BackupArchive.Writer(output,password)){
                archive.put("preferences.json","{}".getBytes(StandardCharsets.UTF_8));
                archive.write("lua_scripts/stats.bin",out->out.write(binary));
                archive.put("empty",new byte[0]);
            }
            try(ZipFile zip=new ZipFile(file,password==null?null:password.toCharArray())){
                BackupArchive archive=new BackupArchive(zip);
                assertEquals(Arrays.asList("preferences.json","lua_scripts/stats.bin","empty"),new ArrayList<>(archive.names()));
                assertEquals(password!=null,archive.encrypted("preferences.json"));
                assertArrayEquals("{}".getBytes(StandardCharsets.UTF_8),archive.bytes("preferences.json",2));
                assertEquals(0,archive.bytes("empty",1).length);
                assertEquals(binary.length,archive.copy("lua_scripts/stats.bin",target,binary.length));
                assertArrayEquals(binary,Files.readAllBytes(target.toPath()));
                try{archive.copy("lua_scripts/stats.bin",target,binary.length-1);fail("Oversized copy accepted");}
                catch(IOException expected){}
                assertArrayEquals(binary,Files.readAllBytes(target.toPath()));
                assertFalse(archive.has("PREFERENCES.JSON"));
            }
        }
    }

    @Test public void duplicateNamesAreRejectedBeforeAnySectionIsOpened() throws Exception {
        File file=folder.newFile();
        try(java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(new FileOutputStream(file))){
            for(String name:new String[]{"a.json","b.json"}){
                zip.putNextEntry(new ZipEntry(name));zip.write(42);zip.closeEntry();
            }
        }
        // java.util.zip refuses to produce a duplicate name. Change the
        // equal-length second name in both local and central headers.
        byte[] raw=Files.readAllBytes(file.toPath()),name="b.json".getBytes(StandardCharsets.US_ASCII);
        int replaced=0;
        for(int i=0;i<=raw.length-name.length;i++){
            int n=0;while(n<name.length&&raw[i+n]==name[n])n++;
            if(n==name.length){raw[i]='a';replaced++;}
        }
        assertEquals(2,replaced);
        Files.write(file.toPath(),raw);
        try(ZipFile zip=new ZipFile(file)){
            try{new BackupArchive(zip);fail("Duplicate names accepted");}
            catch(IOException expected){}
        }
    }
}
