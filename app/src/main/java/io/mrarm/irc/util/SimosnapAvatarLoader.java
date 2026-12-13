package io.mrarm.irc.util;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;

import io.mrarm.irc.R;
import io.mrarm.irc.ServerConnectionInfo;

/** Loads the public Simosnap account avatars without adding an image-loading dependency. */
public final class SimosnapAvatarLoader {

    public interface Callback { void onResult(boolean loaded); }

    private static final String SMALL_BASE =
            "https://www.simosnap.org/uploads/avatars/40/";
    private static final String LARGE_BASE =
            "https://www.simosnap.org/uploads/avatars/default/";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final java.util.concurrent.ThreadPoolExecutor EXECUTOR =
            (java.util.concurrent.ThreadPoolExecutor)Executors.newFixedThreadPool(3);
    private static final AvatarRequestQueue<String,Bitmap> REQUESTS=new AvatarRequestQueue<>(EXECUTOR,MAIN);

    private static void detach(ImageView view) {
        Object old=view.getTag(R.id.tag_simosnap_avatar_url);
        if(old instanceof String)REQUESTS.cancel((String)old,view);
    }
    private static final int MAX_MISSING_ENTRIES = 1024;
    private static final long MISSING_TTL_MS = 5 * 60_000L;
    /**
     * Negative cache only for confirmed HTTP 404s. Transient network/HTTP/decode failures are
     * never remembered, so a temporary failure cannot hide an avatar for the whole app process.
     */
    private static final Map<String, Long> MISSING =
            new LinkedHashMap<String, Long>(64, .75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                    return size() > MAX_MISSING_ENTRIES;
                }
            };
    static final int SMALL_CACHE_BYTES = 16 * 1024 * 1024;
    static final int LARGE_CACHE_BYTES = 8 * 1024 * 1024;
    static final long IMAGE_TTL_MS = 24 * 60 * 60_000L;

    // Independent byte-weighted LRU caches. A full-size request cannot evict
    // thumbnails used by the message list. Expired images refresh on demand.
    static final class AvatarCache {
        private static final class Entry {
            final Bitmap bitmap;
            final long loadedAt;
            Entry(Bitmap bitmap,long loadedAt) {
                this.bitmap=bitmap;
                this.loadedAt=loadedAt;
            }
        }
        private final LruCache<String,Entry> entries;
        AvatarCache(int maxBytes) {
            entries=new LruCache<String,Entry>(maxBytes) {
                @Override protected int sizeOf(String key,Entry entry) {
                    return Math.max(1,entry.bitmap.getByteCount());
                }
            };
        }
        synchronized Bitmap get(String key,long now) {
            Entry entry=entries.get(key);
            if(entry==null)return null;
            if(now<entry.loadedAt||now-entry.loadedAt>=IMAGE_TTL_MS) {
                entries.remove(key);
                return null;
            }
            return entry.bitmap;
        }
        synchronized void put(String key,Bitmap bitmap,long now) {
            entries.put(key,new Entry(bitmap,now));
        }
    }

    private static final AvatarCache SMALL_CACHE=new AvatarCache(SMALL_CACHE_BYTES);
    private static final AvatarCache LARGE_CACHE=new AvatarCache(LARGE_CACHE_BYTES);

    static AvatarCache cacheForUrl(String url) {
        return url.startsWith(LARGE_BASE)?LARGE_CACHE:SMALL_CACHE;
    }

    private static Bitmap cached(String url) {
        return cacheForUrl(url).get(url,SystemClock.elapsedRealtime());
    }

    private SimosnapAvatarLoader() { }

    public static void load(ImageView view, ServerConnectionInfo connection, String account,
                            boolean large, Callback callback) {
        // Check before URL construction and cache lookup, not just before downloading.
        if (!SimosnapAvatarManager.isSupported(connection)) {
            clear(view, callback);
            return;
        }
        String[] urls = getCandidateUrls(account, large);
        if (urls.length == 0) {
            clear(view, callback);
            return;
        }

        String requestKey = urls[0];
        // Rebinding the same image must not cancel and restart its download.
        if(!requestKey.equals(view.getTag(R.id.tag_simosnap_avatar_url)))detach(view);
        view.setTag(R.id.tag_simosnap_avatar_url, requestKey);
        view.setImageDrawable(null);
        view.setVisibility(View.GONE);

        // A cached thumbnail is only a fallback for a large request. Do not let it suppress a
        // first attempt to fetch the full-size avatar.
        Bitmap cached = cached(requestKey);
        if (cached != null) {
            detach(view);
            showIfCurrent(view, requestKey, cached, callback);
            return;
        }
        if (urls.length > 1 && isRecentlyMissing(requestKey)) {
            Bitmap fallbackCached = cached(urls[1]);
            if (fallbackCached != null) {
                detach(view);
                showIfCurrent(view, requestKey, fallbackCached, callback);
                return;
            }
        }

        REQUESTS.request(requestKey,view,cancelled->{
            Bitmap bitmap = null;
            for (String url : urls) {
                if(cancelled.getAsBoolean())return null;
                Bitmap cachedCandidate = cached(url);
                if (cachedCandidate != null) {
                    bitmap = cachedCandidate;
                    break;
                }
                if (isRecentlyMissing(url))
                    continue;

                DownloadResult result = download(url);
                if (result.bitmap != null) {
                    cacheForUrl(url).put(url,result.bitmap,SystemClock.elapsedRealtime());
                    bitmap = result.bitmap;
                    break;
                }
                if (result.notFound)
                    rememberMissing(url);
            }
            return bitmap;
        },resolved->showIfCurrent(view,requestKey,resolved,callback));
    }

    static String[] getCandidateUrls(String account, boolean large) {
        if (account == null || account.trim().isEmpty())
            return new String[0];
        String hash = md5(account);
        if (hash == null)
            return new String[0];
        String small = SMALL_BASE + hash + ".png";
        if (!large)
            return new String[] { small };
        return new String[] { LARGE_BASE + hash + ".png", small };
    }

    private static boolean isRecentlyMissing(String url) {
        long now = SystemClock.elapsedRealtime();
        synchronized (MISSING) {
            Long recorded = MISSING.get(url);
            if (recorded == null)
                return false;
            if (now - recorded >= MISSING_TTL_MS) {
                MISSING.remove(url);
                return false;
            }
            return true;
        }
    }

    private static void rememberMissing(String url) {
        synchronized (MISSING) {
            MISSING.put(url, SystemClock.elapsedRealtime());
        }
    }

    public static void clear(ImageView view, Callback callback) {
        detach(view);
        view.setTag(R.id.tag_simosnap_avatar_url, null);
        view.setImageDrawable(null);
        view.setVisibility(View.GONE);
        if (callback != null)
            callback.onResult(false);
    }

    private static void showIfCurrent(ImageView view, String requestKey, Bitmap bitmap,
                                      Callback callback) {
        if (!requestKey.equals(view.getTag(R.id.tag_simosnap_avatar_url)))
            return;
        if (bitmap != null) {
            view.setImageBitmap(bitmap);
            view.setVisibility(View.VISIBLE);
        } else {
            view.setImageDrawable(null);
            view.setVisibility(View.GONE);
        }
        if (callback != null)
            callback.onResult(bitmap != null);
    }

    private static DownloadResult download(String value) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(value).openConnection();
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(8000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("Accept", "image/png,image/*");
            int status = connection.getResponseCode();
            if (isPermanentMissingStatus(status))
                return DownloadResult.notFound();
            if (status != HttpURLConnection.HTTP_OK)
                return DownloadResult.failed();

            String type = connection.getContentType();
            if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("image/"))
                return DownloadResult.failed();
            try (InputStream stream = connection.getInputStream()) {
                Bitmap bitmap = BitmapFactory.decodeStream(stream);
                return bitmap == null ? DownloadResult.failed() : DownloadResult.loaded(bitmap);
            }
        } catch (Exception ignored) {
            return DownloadResult.failed();
        } finally {
            if (connection != null)
                connection.disconnect();
        }
    }

    static boolean isPermanentMissingStatus(int status) {
        return status == HttpURLConnection.HTTP_NOT_FOUND;
    }

    private static String md5(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] result = digest.digest(value.getBytes("UTF-8"));
            StringBuilder out = new StringBuilder(32);
            for (byte b : result)
                out.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            return out.toString();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static final class DownloadResult {
        final Bitmap bitmap;
        final boolean notFound;

        private DownloadResult(Bitmap bitmap, boolean notFound) {
            this.bitmap = bitmap;
            this.notFound = notFound;
        }

        static DownloadResult loaded(Bitmap bitmap) {
            return new DownloadResult(bitmap, false);
        }

        static DownloadResult notFound() {
            return new DownloadResult(null, true);
        }

        static DownloadResult failed() {
            return new DownloadResult(null, false);
        }
    }
}
