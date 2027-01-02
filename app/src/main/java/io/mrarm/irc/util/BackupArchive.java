package io.mrarm.irc.util;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.FileHeader;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.io.outputstream.ZipOutputStream;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.CompressionLevel;
import net.lingala.zip4j.model.enums.CompressionMethod;
import net.lingala.zip4j.model.enums.EncryptionMethod;
import io.mrarm.irc.BuildConfig;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** One validated catalog for all sections of a portable backup.
 * The caller owns the ZipFile; only explicitly requested entries are read. */
public final class BackupArchive {
    private final ZipFile zip;
    private final Map<String,FileHeader> entries=new LinkedHashMap<>();
    private BackupManifest manifest;

    public BackupArchive(ZipFile zip) throws IOException {
        this.zip=zip;
        for(FileHeader header:zip.getFileHeaders())
            if(!header.isDirectory()&&entries.put(header.getFileName(),header)!=null)
                throw new IOException("Duplicate backup entry");
    }

    public Set<String> names(){return Collections.unmodifiableSet(entries.keySet());}
    public boolean has(String name){return entries.containsKey(name);}

    /** Declared expanded entry size, used only for aggregate progress/diagnostics. */
    public long uncompressedSize(String name) throws IOException {
        return require(name).getUncompressedSize();
    }

    /** Validate every payload before any restore operation touches live data. */
    public void validateIntegrity() throws IOException {
        if (!has(BackupManifest.PATH)) return; // Compatible with historical TIARCA ZIPs.
        manifest=BackupManifest.parse(bytes(BackupManifest.PATH,1024*1024));
        Set<String> actual=new LinkedHashSet<>(entries.keySet());
        actual.remove(BackupManifest.PATH);
        if(!actual.equals(manifest.payloadNames()))throw new IOException("Backup manifest payload list mismatch");
        byte[] buffer=new byte[32768];
        for(String name:actual){
            FileHeader header=entries.get(name);
            if(header.getUncompressedSize()!=manifest.size(name))throw new IOException("Backup payload size mismatch");
            MessageDigest digest;
            try{digest=MessageDigest.getInstance("SHA-256");}
            catch(NoSuchAlgorithmException impossible){throw new IOException("SHA-256 unavailable",impossible);}
            long total=0;
            try(InputStream input=open(name)){
                int count;
                while((count=input.read(buffer))!=-1){digest.update(buffer,0,count);total+=count;}
            }
            if(total!=manifest.size(name)||!hex(digest.digest()).equals(manifest.sha256(name)))
                throw new IOException("Backup payload integrity check failed");
        }
    }

    public BackupManifest manifest(){return manifest;}

    private static String hex(byte[] bytes){
        StringBuilder value=new StringBuilder(bytes.length*2);
        for(byte b:bytes)value.append(String.format(Locale.ROOT,"%02x",b&255));
        return value.toString();
    }

    private FileHeader require(String name) throws IOException {
        FileHeader header=entries.get(name);
        if(header==null)throw new IOException("Missing backup section: "+name);
        return header;
    }

    public boolean encrypted(String name) throws IOException {return require(name).isEncrypted();}
    public InputStream open(String name) throws IOException {return zip.getInputStream(require(name));}
    public Reader reader(String name) throws IOException {
        return new BufferedReader(new InputStreamReader(open(name),StandardCharsets.UTF_8.newDecoder()));
    }

    public byte[] bytes(String name,int limit) throws IOException {
        try(InputStream input=open(name)){
            return FilePersistence.readLimited(input,limit,16384,"Backup entry too large");
        }
    }

    /** Caller supplies the destination, never an unchecked path from the archive. */
    public long copy(String name,File target,long limit) throws IOException {
        long expected=require(name).getUncompressedSize();
        if(expected<0||expected>limit)throw new IOException("Backup entry too large");
        FilePersistence.ensureParent(target);
        try(InputStream input=open(name);FileOutputStream output=new FileOutputStream(target)){
            long count=FilePersistence.copyLimited(input,output,expected,16384,"Incorrect backup entry size");
            if(count!=expected)throw new IOException("Incomplete backup entry");
            output.getFD().sync();
            return count;
        }
    }

    @FunctionalInterface
    public interface EntryWriter {void write(OutputStream output) throws IOException;}

    /** Sequential export. The central directory is emitted once at close. */
    public static final class Writer implements Closeable {
        private final ZipOutputStream zip;
        private final ZipParameters params=new ZipParameters();
        private final Set<String> names=new HashSet<>();
        private final Map<String,com.google.gson.JsonObject> entries=new LinkedHashMap<>();
        private final Set<String> presentCategories=new LinkedHashSet<>();
        private final boolean includeManifest;
        private boolean failed;

        public Writer(OutputStream output,String password) throws IOException {
            this(output,password,false);
        }

        public Writer(OutputStream output,String password,boolean includeManifest) throws IOException {
            this.includeManifest=includeManifest;
            params.setCompressionMethod(CompressionMethod.DEFLATE);
            params.setCompressionLevel(CompressionLevel.NORMAL);
            if(password!=null){
                params.setEncryptFiles(true);
                params.setEncryptionMethod(EncryptionMethod.AES);
                params.setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_256);
            }
            zip=password==null?new ZipOutputStream(output):new ZipOutputStream(output,password.toCharArray());
        }

        public void write(String name,EntryWriter writer) throws IOException {
            if(BackupManifest.PATH.equals(name))throw new IOException("Backup manifest is reserved");
            writeEntry(name, writer);
        }

        private void writeEntry(String name,EntryWriter writer) throws IOException {
            if(!names.add(name))throw new IOException("Duplicate backup entry");
            params.setFileNameInZip(name);
            zip.putNextEntry(params);
            // Row serializers write small primitives. Buffer within this entry
            // without closing the archive when the serializer returns.
            EntryMeasurement measurement=new EntryMeasurement(zip);
            BufferedOutputStream entry=new BufferedOutputStream(measurement,16384);
            try {
                writer.write(entry);
                entry.flush();
                zip.closeEntry();
            } catch(IOException | RuntimeException error) {
                failed=true;
                throw error;
            }
            com.google.gson.JsonObject metadata=new com.google.gson.JsonObject();
            metadata.addProperty("category",category(name));
            metadata.addProperty("size",measurement.size);
            metadata.addProperty("sha256",hex(measurement.digest.digest()));
            entries.put(name,metadata);
            presentCategories.add(category(name));
        }

        public void markCategoryPresent(String category) throws IOException {
            if(!BackupManifest.CATEGORIES.contains(category))throw new IOException("Invalid backup category");
            presentCategories.add(category);
        }

        private static String category(String name){
            if(name.startsWith("preferences/")) {
                String[] parts=name.split("/",3);
                if(parts.length>1&&BackupManifest.CATEGORIES.contains(parts[1]))return parts[1];
            }
            if(name.startsWith("pref_values/"))return "interface";
            if(name.startsWith("servers/")||"server_order.json".equals(name))return "servers";
            if(name.startsWith("themes/")||name.startsWith("interface/"))return "interface";
            if(name.startsWith("identity/"))return "identity";
            if(name.startsWith("history/private/"))return "pvt";
            if(name.startsWith("history/public/")||name.startsWith("history/public-metadata/"))return "public";
            if(name.startsWith("lua_scripts/")||"command_aliases.json".equals(name))return "automation";
            if("user_presets.json".equals(name))return "interface";
            return "general";
        }

        private static final class EntryMeasurement extends OutputStream {
            final OutputStream target;
            final MessageDigest digest;
            long size;
            EntryMeasurement(OutputStream target)throws IOException{
                this.target=target;
                try{digest=MessageDigest.getInstance("SHA-256");}
                catch(NoSuchAlgorithmException impossible){throw new IOException("SHA-256 unavailable",impossible);}
            }
            @Override public void write(int value)throws IOException{target.write(value);digest.update((byte)value);size++;}
            @Override public void write(byte[] data,int offset,int length)throws IOException{
                target.write(data,offset,length);digest.update(data,offset,length);size+=length;
            }
            @Override public void flush()throws IOException{target.flush();}
        }

        public void put(String name,InputStream input) throws IOException {
            write(name,out->FilePersistence.copyLimited(input,out,Long.MAX_VALUE,16384,"Backup size overflow"));
        }
        public void put(String name,byte[] bytes) throws IOException {
            write(name,out->out.write(bytes));
        }
        public void put(String name,File file) throws IOException {
            try(InputStream input=new FileInputStream(file)){put(name,input);}
        }
        @Override public void close() throws IOException {
            IOException failure=null;
            if(includeManifest&&!failed)try {
                    byte[] data=BackupManifest.create(BuildConfig.VERSION_NAME,entries,presentCategories).encode();
                    BackupManifest.parse(data);
                    // The manifest is emitted only by this finalization path;
                    // public serializers cannot supply or replace it.
                    writeEntry(BackupManifest.PATH,out -> out.write(data));
                } catch(IOException error){failure=error;}
                catch(RuntimeException error){failure=new IOException("Invalid backup manifest",error);}
            try{zip.close();}catch(IOException error){if(failure==null)failure=error;else failure.addSuppressed(error);}
            if(failure!=null)throw failure;
        }
    }
}
