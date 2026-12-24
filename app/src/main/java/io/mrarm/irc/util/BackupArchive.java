package io.mrarm.irc.util;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.FileHeader;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.io.outputstream.ZipOutputStream;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.CompressionLevel;
import net.lingala.zip4j.model.enums.CompressionMethod;
import net.lingala.zip4j.model.enums.EncryptionMethod;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** One validated catalog for all sections of a portable backup.
 * The caller owns the ZipFile; only explicitly requested entries are read. */
public final class BackupArchive {
    private final ZipFile zip;
    private final Map<String,FileHeader> entries=new LinkedHashMap<>();

    public BackupArchive(ZipFile zip) throws IOException {
        this.zip=zip;
        for(FileHeader header:zip.getFileHeaders())
            if(!header.isDirectory()&&entries.put(header.getFileName(),header)!=null)
                throw new IOException("Duplicate backup entry");
    }

    public Set<String> names(){return Collections.unmodifiableSet(entries.keySet());}
    public boolean has(String name){return entries.containsKey(name);}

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

        public Writer(OutputStream output,String password) throws IOException {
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
            if(!names.add(name))throw new IOException("Duplicate backup entry");
            params.setFileNameInZip(name);
            zip.putNextEntry(params);
            // Row serializers write small primitives. Buffer within this entry
            // without closing the archive when the serializer returns.
            BufferedOutputStream entry=new BufferedOutputStream(zip,16384);
            writer.write(entry);
            entry.flush();
            zip.closeEntry();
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
        @Override public void close() throws IOException {zip.close();}
    }
}
