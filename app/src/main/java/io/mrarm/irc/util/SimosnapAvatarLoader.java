package io.mrarm.irc.util;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;

import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicLong;

import io.mrarm.irc.R;
import io.mrarm.irc.ServerConnectionInfo;

/** Account-addressed, bounded image caches; no disk I/O on the UI thread. */
public final class SimosnapAvatarLoader {
    public interface Callback { void onResult(boolean loaded); }
    private static final String BASE="https://www.simosnap.org/uploads/avatars/";
    private static final String SMALL_BASE=BASE+"40/",LARGE_BASE=BASE+"default/";
    static final int SMALL_CACHE_BYTES=16*1024*1024,LARGE_CACHE_BYTES=8*1024*1024;
    static final long IMAGE_TTL_MS=24*60*60_000L;
    private static final long MISSING_TTL_MS=5*60_000L;
    private static final AvatarCache SMALL_CACHE=new AvatarCache(SMALL_CACHE_BYTES),LARGE_CACHE=new AvatarCache(LARGE_CACHE_BYTES);
    private static final LruCache<String,Long> MISSING=new LruCache<>(1024);
    private static final AvatarRequestQueue<String,Bitmap> REQUESTS=new AvatarRequestQueue<>(
            (ThreadPoolExecutor)Executors.newFixedThreadPool(3),new Handler(Looper.getMainLooper()));
    private static final AtomicLong ramHits=new AtomicLong(),diskHits=new AtomicLong(),
            downloads=new AtomicLong(),downloaded=new AtomicLong(),errors=new AtomicLong(),missingHits=new AtomicLong();

    static final class AvatarCache {
        private static final class Entry {
            final Bitmap image;final long at;
            Entry(Bitmap image,long at){this.image=image;this.at=at;}
        }
        private final LruCache<String,Entry> entries;
        AvatarCache(int maxBytes){
            entries=new LruCache<String,Entry>(maxBytes){
                @Override protected int sizeOf(String key,Entry e){return Math.max(1,e.image.getByteCount());}
            };
        }
        synchronized Bitmap get(String key,long now){
            Entry e=entries.get(key);
            if(e==null)return null;
            if(now<e.at||now-e.at>=IMAGE_TTL_MS){entries.remove(key);return null;}
            return e.image;
        }
        synchronized void put(String key,Bitmap image,long now){entries.put(key,new Entry(image,now));}
        int size(){return entries.size();}
    }
    private SimosnapAvatarLoader(){}
    private static boolean large(String url){return url.startsWith(LARGE_BASE);}
    static AvatarCache cacheForUrl(String url){return large(url)?LARGE_CACHE:SMALL_CACHE;}
    private static Bitmap cached(String url){
        Bitmap image=cacheForUrl(url).get(url,SystemClock.elapsedRealtime());
        if(image!=null)ramHits.incrementAndGet();
        return image;
    }
    private static boolean missing(String url){
        Long at=MISSING.get(url);
        return at!=null&&SystemClock.elapsedRealtime()-at<MISSING_TTL_MS;
    }
    private static void detach(ImageView view){
        Object key=view.getTag(R.id.tag_simosnap_avatar_url);
        if(key instanceof String)REQUESTS.cancel((String)key,view);
    }

    public static void load(ImageView view,ServerConnectionInfo connection,String account,boolean large,Callback callback){
        load(view,connection,account,large,null,callback);
    }
    public static void load(ImageView view,ServerConnectionInfo connection,String account,boolean large,Drawable fallback,Callback callback){
        String[] urls=SimosnapAvatarManager.isSupported(connection)?getCandidateUrls(account,large):new String[0];
        if(urls.length==0){clear(view,callback);return;}
        String key=urls[0];
        boolean same=key.equals(view.getTag(R.id.tag_simosnap_avatar_url));
        if(!same)detach(view);
        view.setTag(R.id.tag_simosnap_avatar_url,key);
        Bitmap image=cached(key);
        if(image==null&&urls.length>1&&missing(key))image=cached(urls[1]);
        if(image!=null){detach(view);show(view,key,image,fallback,callback);return;}
        if(!same||view.getDrawable()==null){
            view.setImageDrawable(fallback);view.setVisibility(fallback==null?View.GONE:View.VISIBLE);
        }
        Context context=view.getContext().getApplicationContext();
        REQUESTS.request(key,view,cancelled->{
            for(String url:urls){
                if(cancelled.getAsBoolean())break;
                Bitmap result=cached(url);
                if(result==null)result=diskRead(context,url);
                if(result!=null)return result;
                if(missing(url)){missingHits.incrementAndGet();continue;}
                result=download(context,url);
                if(result!=null)return result;
            }
            return null;
        },result->show(view,key,result,fallback,callback));
    }
    private static void show(ImageView view,String key,Bitmap image,Drawable fallback,Callback callback){
        if(!key.equals(view.getTag(R.id.tag_simosnap_avatar_url)))return;
        if(image!=null){
            Drawable current=view.getDrawable();
            if(!(current instanceof android.graphics.drawable.BitmapDrawable)||
                    ((android.graphics.drawable.BitmapDrawable)current).getBitmap()!=image)view.setImageBitmap(image);
        }else view.setImageDrawable(fallback);
        view.setVisibility(image!=null||fallback!=null?View.VISIBLE:View.GONE);
        if(callback!=null)callback.onResult(image!=null);
    }
    public static void clear(ImageView view,Callback callback){
        detach(view);view.setTag(R.id.tag_simosnap_avatar_url,null);
        view.setImageDrawable(null);view.setVisibility(View.GONE);
        if(callback!=null)callback.onResult(false);
    }
    static String[] getCandidateUrls(String account,boolean large){
        if(account==null||account.trim().isEmpty())return new String[0];
        try{
            byte[] digest=MessageDigest.getInstance("MD5").digest(account.getBytes(StandardCharsets.UTF_8));
            StringBuilder name=new StringBuilder(36);
            for(byte b:digest)name.append(Character.forDigit((b&255)>>4,16)).append(Character.forDigit(b&15,16));
            String file=name+".png",small=SMALL_BASE+file;
            return large?new String[]{LARGE_BASE+file,small}:new String[]{small};
        }catch(Exception failure){return new String[0];}
    }
    static boolean isPermanentMissingStatus(int status){return status==404;}

    private static File directory(Context context,boolean large){
        return new File(context.getCacheDir(),large?"avatars-large":"avatars-small");
    }
    static File diskFile(Context context,String url){
        return new File(directory(context,large(url)),url.substring(url.lastIndexOf('/')+1));
    }
    static long diskAge(File f,long now){
        long age=now-f.lastModified();
        return f.isFile()&&age>=0&&age<IMAGE_TTL_MS?age:-1;
    }
    private static Bitmap diskRead(Context context,String url){
        File f=diskFile(context,url);long age=diskAge(f,System.currentTimeMillis());
        if(age<0)return null;
        Bitmap image=BitmapFactory.decodeFile(f.getPath());
        if(image!=null){diskHits.incrementAndGet();cacheForUrl(url).put(url,image,SystemClock.elapsedRealtime()-age);}
        return image;
    }
    private static final long[] diskSize={-1,-1};
    private static final int[] diskCount=new int[2];
    // Cache is disposable: atomic rename but no fsync. Keep the original HTTP bytes.
    private static synchronized void diskWrite(Context context,String url,byte[] data){
        File f=diskFile(context,url),dir=f.getParentFile(),temp=null;
        try{
            FilePersistence.ensureParent(f);
            int i=large(url)?1:0,limit=i==1?16*1024*1024:32*1024*1024;
            long previous=f.length();boolean existed=f.isFile();
            temp=File.createTempFile("avatar-",".tmp",dir);
            Files.write(temp.toPath(),data);
            Files.move(temp.toPath(),f.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
            if(diskSize[i]>=0){
                diskSize[i]+=data.length-previous;if(!existed)diskCount[i]++;
                if(diskSize[i]<=limit&&diskCount[i]<=4096)return;
            }
            File[] files=dir.listFiles();
            if(files==null)return;
            Arrays.sort(files,Comparator.comparingLong(File::lastModified));
            long total=0;int count=files.length;
            for(File item:files)total+=item.length();
            long now=System.currentTimeMillis();
            for(File item:files)if(total>limit||count>4096||diskAge(item,now)<0){
                long size=item.length();if(item.delete()){total-=size;count--;}
            }
            diskSize[i]=total;diskCount[i]=count;
        }catch(Exception ignored){}
        finally{if(temp!=null)temp.delete();}
    }
    private static Bitmap download(Context context,String url){
        downloads.incrementAndGet();
        HttpURLConnection conn=null;
        try{
            conn=(HttpURLConnection)new URL(url).openConnection();
            conn.setConnectTimeout(8000);conn.setReadTimeout(8000);conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Accept","image/png,image/*");
            int status=conn.getResponseCode();
            if(isPermanentMissingStatus(status)){MISSING.put(url,SystemClock.elapsedRealtime());return null;}
            String type=conn.getContentType();
            if(status==200&&type!=null&&type.toLowerCase(Locale.ROOT).startsWith("image/")){
                try(InputStream stream=conn.getInputStream()){
                    byte[] data=FilePersistence.readLimited(stream,large(url)?8*1024*1024:1024*1024,8192,"Avatar too large");
                    Bitmap image=BitmapFactory.decodeByteArray(data,0,data.length);
                    if(image!=null){
                        cacheForUrl(url).put(url,image,SystemClock.elapsedRealtime());
                        downloaded.incrementAndGet();diskWrite(context,url,data);return image;
                    }
                }
            }
        }catch(Exception ignored){}
        finally{if(conn!=null)conn.disconnect();}
        errors.incrementAndGet();return null;
    }
    private static long diskBytes(Context context,boolean large){
        File[] files=directory(context,large).listFiles();long size=0;
        if(files!=null)for(File f:files)size+=f.length();return size;
    }
    public static String[] perf(Context context){
        return new String[]{"RAM hit "+ramHits.get()+"; disco hit "+diskHits.get()+"; download "+downloads.get()+"; riusciti "+downloaded.get()+"; errori "+errors.get()+"; 404 evitati "+missingHits.get(),
                "Cache RAM byte: "+SMALL_CACHE.size()+" / "+LARGE_CACHE.size()+"; disco byte: "+diskBytes(context,false)+" / "+diskBytes(context,true),
                "Richieste immagini annullate "+REQUESTS.cancellations()+"; "+SimosnapAvatarManager.perf()};
    }
}
