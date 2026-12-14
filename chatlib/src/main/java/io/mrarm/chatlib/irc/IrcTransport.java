package io.mrarm.chatlib.irc;

import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/** One socket lifetime, one reader, one reusable line buffer and a stable write lock.
 * Closing the socket never waits for a blocked reader or writer. */
final class IrcTransport {
    private final Charset charset;
    private final byte[] line=new byte[8191+512];
    private final Object writeLock=new Object();
    private Socket raw;
    private SSLSocket tls;
    private Thread opening;
    private InputStream input;
    private volatile OutputStream output;
    private volatile Exception stopped;

    IrcTransport(Charset charset){this.charset=charset;}
    boolean cancelled(){return stopped!=null;}
    void checkOpen() throws IOException {
        if(cancelled())throw new IOException("IRC transport closed",stopped);
    }

    void open(IRCConnectionRequest request) throws IOException {
        Socket connected;
        synchronized(this){
            checkOpen();
            raw=new Socket();
            connected=raw;
            opening=Thread.currentThread();
        }
        try {
            connected.connect(new InetSocketAddress(request.getServerIP(),request.getServerPort()));
            connected.setKeepAlive(true);
            if(request.isUsingSSL()){
                tls=(SSLSocket)((SSLSocketFactory)request.getSSLSocketFactory())
                        .createSocket(connected,request.getServerIP(),request.getServerPort(),true);
                checkOpen();
                tls.setUseClientMode(true);
                tls.startHandshake();
                HostnameVerifier verifier=request.getSSLHostnameVerifier();
                if(verifier!=null&&!verifier.verify(request.getServerIP(),tls.getSession()))
                    throw new SSLPeerUnverifiedException("Failed to verify hostname: "+request.getServerIP());
                connected=tls;
            }
            synchronized(this){
                checkOpen();
                input=new BufferedInputStream(connected.getInputStream());
                output=connected.getOutputStream();
            }
        }finally{synchronized(this){opening=null;}}
    }

    String readLine() throws IOException {
        checkOpen();
        return readLine(input,line,charset);
    }

    static String readLine(InputStream input,byte[] line,Charset charset) throws IOException {
        while(true){
            int count=0,value;
            boolean overflow=false;
            while((value=input.read())!=-1&&value!='\r'&&value!='\n'){
                if(count<line.length)line[count++]=(byte)value;
                else overflow=true;
            }
            if(value==-1)throw new EOFException("IRC transport reached end of stream");
            if(overflow||count==0)continue;
            if(line[0]=='@'){
                int split=1;
                while(split<count&&line[split]!=' ')split++;
                if(split==count||split+1>8191||count-split-1>510)continue;
                return new String(line,0,split+1,StandardCharsets.UTF_8)
                        +new String(line,split+1,count-split-1,charset);
            }
            return new String(line,0,count,charset);
        }
    }

    void write(byte[] bytes,boolean flush) throws IOException {
        synchronized(writeLock){
            checkOpen();
            OutputStream stream=output;
            if(stream==null)throw new IOException("IRC transport not ready");
            try {
                stream.write(bytes);
                if(flush)stream.flush();
            } catch(IOException failure){stop(failure);throw failure;}
        }
    }

    Exception stop(Exception reason){
        Socket closing;
        synchronized(this){
            if(stopped!=null)return stopped;
            stopped=reason;
            closing=raw;
            if(opening!=null&&opening!=Thread.currentThread())opening.interrupt();
        }
        if(closing!=null)try{closing.close();}catch(IOException ignored){}
        return reason;
    }

    /** TLS shutdown belongs to the finishing worker, never the Android UI. */
    void release(){
        if(tls!=null)try{tls.close();}catch(IOException ignored){}
        raw=null;
        tls=null;
        input=null;
        output=null;
    }
}
