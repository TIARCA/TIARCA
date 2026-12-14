package io.mrarm.irc.config;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDoneException;
import android.database.sqlite.SQLiteStatement;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import io.mrarm.irc.util.SettableFuture;

public class NotificationCountStorage {

    private static NotificationCountStorage sInstance;

    private static final int FLUSH_DELAY = 10 * 1000;

    private static final int DB_VERSION = 2;
    private static final long CLOSE_TIMEOUT_SECONDS = 30;
    static final String INSERT_COUNTER = "INSERT OR IGNORE INTO notification_count (server, channel, count, firstMessageId) VALUES (?1, ?2, ?3, ?4)";
    static final String SET_FIRST_MESSAGE_ID = "UPDATE notification_count SET firstMessageId=?3 WHERE server=?1 AND channel=?2 AND firstMessageId IS NULL";

    public static synchronized NotificationCountStorage getInstance(Context ctx) {
        if (sInstance == null)
            sInstance = new NotificationCountStorage(getFile(ctx).getAbsolutePath());
        return sInstance;
    }

    public static File getFile(Context ctx) {
        return new File(ctx.getFilesDir(), "notification-count.db");
    }

    private final String mPath;
    private final Object mDatabaseLock = new Object();
    private SQLiteDatabase mDatabase;
    private SQLiteStatement mGetNotificationCountStatement;
    private SQLiteStatement mIncrementNotificationCountStatement;
    private SQLiteStatement mCreateNotificationCountStatement;
    private SQLiteStatement mGetFirstMessageIdStatement;
    private SQLiteStatement mSetFirstMessageIdStatement;
    private SQLiteStatement mResetFirstMessageIdStatement;
    private final Handler mHandler;
    private final HandlerThread mHandlerThread;
    private final PendingOperations mPending = new PendingOperations();
    private boolean mDrainScheduled;
    private boolean mRetryPending;
    // Guarded by mDatabaseLock. A deliberate backup close must never trigger auto-open.
    private CloseRequest mBackupPause;

    private static final class CloseRequest {
        final SettableFuture<RuntimeException> completion = new SettableFuture<>();
        volatile boolean abandoned;
    }

    public NotificationCountStorage(String path) {
        mPath = path;
        mHandlerThread = new HandlerThread("NotificationCountStorage Thread");
        mHandlerThread.start();
        mHandler = new Handler(mHandlerThread.getLooper());

        mHandler.post(this::drainOrRetry);
    }

    public void open() {
        try {
            synchronized (mDatabaseLock) {
                mBackupPause = null;
                openDatabaseLocked();
            }
        } finally {
            // Resume pending work even when reopening failed transiently.
            mHandler.post(this::drainOrRetry);
        }
    }

    private void openDatabaseLocked() {
        if (mDatabase != null) return;
        mDatabase = SQLiteDatabase.openOrCreateDatabase(mPath, null);
        try {
            initializeSchema(mDatabase);
            mGetNotificationCountStatement = mDatabase.compileStatement("SELECT count FROM 'notification_count' WHERE server=?1 AND channel=?2");
            mIncrementNotificationCountStatement = mDatabase.compileStatement("UPDATE 'notification_count' SET count=count+?3 WHERE server=?1 AND channel=?2");
            mCreateNotificationCountStatement = mDatabase.compileStatement(INSERT_COUNTER);
            mGetFirstMessageIdStatement = mDatabase.compileStatement("SELECT firstMessageId FROM 'notification_count' WHERE server=?1 AND channel=?2");
            mSetFirstMessageIdStatement = mDatabase.compileStatement(SET_FIRST_MESSAGE_ID);
            mResetFirstMessageIdStatement = mDatabase.compileStatement("UPDATE 'notification_count' SET firstMessageId=NULL WHERE server=?1 AND channel=?2");
        } catch (RuntimeException error) {
            try {
                closeDatabaseLocked();
            } catch (RuntimeException closeError) {
                error.addSuppressed(closeError);
            }
            throw error;
        }
    }

    /** SQLite statements retain database references; release them before exporting the file. */
    private void closeDatabaseLocked() {
        SQLiteStatement[] statements = {mGetNotificationCountStatement,
                mIncrementNotificationCountStatement, mCreateNotificationCountStatement,
                mGetFirstMessageIdStatement, mSetFirstMessageIdStatement, mResetFirstMessageIdStatement};
        mGetNotificationCountStatement = null;
        mIncrementNotificationCountStatement = null;
        mCreateNotificationCountStatement = null;
        mGetFirstMessageIdStatement = null;
        mSetFirstMessageIdStatement = null;
        mResetFirstMessageIdStatement = null;
        SQLiteDatabase database = mDatabase;
        mDatabase = null;
        RuntimeException failure = null;
        for (SQLiteStatement statement : statements) {
            if (statement == null) continue;
            try {
                statement.close();
            } catch (RuntimeException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
        }
        try {
            if (database != null) database.close();
        } catch (RuntimeException error) {
            if (failure == null) failure = error;
            else failure.addSuppressed(error);
        }
        if (failure != null) throw failure;
    }

    // Keep schema version 2 for portable backups. The unique index is an
    // additive invariant; older restored databases are repaired on first open.
    static void initializeSchema(SQLiteDatabase db) {
        db.beginTransaction();
        try {
            if (db.getVersion() < DB_VERSION)
                db.execSQL("DROP TABLE IF EXISTS notification_count");
            db.execSQL("CREATE TABLE IF NOT EXISTS notification_count (server TEXT, channel TEXT, count INTEGER, firstMessageId TEXT)");
            boolean indexed;
            try (Cursor cursor = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='index' AND name='notification_count_conversation'", null)) {
                indexed = cursor.moveToFirst();
            }
            if (!indexed) {
                // Older code inserted another row whenever firstMessageId
                // was already set. All subsequent increments updated every
                // duplicate, so summing would inflate the unread counter.
                // Keep the original row, including its first unread marker.
                db.execSQL("DELETE FROM notification_count WHERE rowid NOT IN "
                        + "(SELECT MIN(rowid) FROM notification_count GROUP BY server, channel)");
                db.execSQL("CREATE UNIQUE INDEX notification_count_conversation ON notification_count(server, channel)");
            }
            db.setVersion(DB_VERSION);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public void close() {
        close(CLOSE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    void close(long timeout, TimeUnit unit) {
        if (Looper.myLooper() == mHandler.getLooper())
            throw new IllegalStateException("Cannot wait for notification worker from its callback");
        CloseRequest request = new CloseRequest();
        if (!mHandler.post(() -> closeOnWorker(request)))
            throw new IllegalStateException("Notification worker is stopped");
        try {
            RuntimeException failure = request.completion.get(timeout, unit);
            if (failure != null) throw failure;
        } catch (InterruptedException | ExecutionException | TimeoutException error) {
            request.abandoned = true;
            // A request can time out before it starts, during its drain, or
            // just after closing. Resume only this request's own pause.
            mHandler.post(() -> resumeAbandonedClose(request));
            if (error instanceof InterruptedException)
                Thread.currentThread().interrupt();
            throw new RuntimeException(error);
        }
    }

    private void closeOnWorker(CloseRequest request) {
        if (request.abandoned) return;
        try {
            synchronized (mDatabaseLock) {
                if (mBackupPause != null)
                    throw new IllegalStateException("Notification database already paused");
                openDatabaseLocked();
            }
            drainPendingChanges();
            synchronized (mDatabaseLock) {
                if (request.abandoned) return;
                closeDatabaseLocked();
                mBackupPause = request;
            }
            request.completion.set(null);
        } catch (RuntimeException error) {
            mRetryPending = true;
            scheduleDrain();
            request.completion.set(error);
        }
    }

    private void resumeAbandonedClose(CloseRequest request) {
        synchronized (mDatabaseLock) {
            if (mBackupPause != request) return;
            mBackupPause = null;
        }
        drainOrRetry();
    }

    @Override
    protected void finalize() throws Throwable {
        close();
        // No more messages can be posted as this is .finalize; .close will finish after processing
        // all previous ones so it's safe to quit the HandlerThread not safely.
        mHandlerThread.quit();
        super.finalize();
    }

    private void waitForDatabase() {
        // Operations run on the worker. Never park it while the backup caller
        // has deliberately closed the DB; retain the head until open().
        if (mDatabase == null)
            throw new IllegalStateException("Notification database is not open");
    }

    private int getChannelCounter(UUID server, String channel) {
        synchronized (mDatabaseLock) {
            waitForDatabase();
            mGetNotificationCountStatement.bindString(1, server.toString());
            mGetNotificationCountStatement.bindString(2, channel);
            long ret;
            try {
                ret = mGetNotificationCountStatement.simpleQueryForLong();
            } catch (SQLiteDoneException e) {
                ret = 0;
            } finally {
                mGetNotificationCountStatement.clearBindings();
            }
            return (int) ret;
        }
    }

    private void incrementChannelCounter(UUID server, String channel, long i) {
        synchronized (mDatabaseLock) {
            waitForDatabase();
            mIncrementNotificationCountStatement.bindString(1, server.toString());
            mIncrementNotificationCountStatement.bindString(2, channel);
            mIncrementNotificationCountStatement.bindLong(3, i);
            int ii;
            try {
                ii = mIncrementNotificationCountStatement.executeUpdateDelete();
            } finally {
                mIncrementNotificationCountStatement.clearBindings();
            }
            if (ii == 0) {
                mCreateNotificationCountStatement.bindString(1, server.toString());
                mCreateNotificationCountStatement.bindString(2, channel);
                mCreateNotificationCountStatement.bindLong(3, i);
                mCreateNotificationCountStatement.bindNull(4);
                try {
                    mCreateNotificationCountStatement.execute();
                } finally {
                    mCreateNotificationCountStatement.clearBindings();
                }
            }
        }
    }

    private void resetChannelCounter(UUID server, String channel) {
        synchronized (mDatabaseLock) {
            waitForDatabase();
            mDatabase.execSQL("DELETE FROM 'notification_count' WHERE server=?1 AND channel=?2",
                    new Object[]{server.toString(), channel});
        }
    }

    private void removeServerCounters(UUID server) {
        synchronized (mDatabaseLock) {
            waitForDatabase();
            mDatabase.execSQL("DELETE FROM 'notification_count' WHERE server=?1",
                    new Object[]{server.toString()});
        }
    }

    private String getFirstMessageId(UUID server, String channel) {
        synchronized (mDatabaseLock) {
            waitForDatabase();
            mGetFirstMessageIdStatement.bindString(1, server.toString());
            mGetFirstMessageIdStatement.bindString(2, channel);
            String ret;
            try {
                ret = mGetFirstMessageIdStatement.simpleQueryForString();
            } catch (SQLiteDoneException ignored) {
                ret = null;
            } finally {
                mGetFirstMessageIdStatement.clearBindings();
            }
            return ret;
        }
    }

    private void setFirstMessageId(UUID server, String channel, String messageId) {
        synchronized (mDatabaseLock) {
            waitForDatabase();
            setFirstMessageId(mSetFirstMessageIdStatement, mCreateNotificationCountStatement,
                    server, channel, messageId);
        }
    }

    static void setFirstMessageId(SQLiteStatement update, SQLiteStatement insert,
                                  UUID server, String channel, String messageId) {
        int changed;
        try {
            update.bindString(1, server.toString());
            update.bindString(2, channel);
            update.bindString(3, messageId);
            changed = update.executeUpdateDelete();
        } finally {
            update.clearBindings();
        }
        if (changed == 0) {
            // An existing non-null first ID also produces zero updated rows.
            // INSERT OR IGNORE preserves that original row and its count.
            try {
                insert.bindString(1, server.toString());
                insert.bindString(2, channel);
                insert.bindLong(3, 0);
                insert.bindString(4, messageId);
                insert.executeInsert();
            } finally {
                insert.clearBindings();
            }
        }
    }

    private void resetFirstMessageId(UUID server, String channel) {
        synchronized (mDatabaseLock) {
            waitForDatabase();
            mResetFirstMessageIdStatement.bindString(1, server.toString());
            mResetFirstMessageIdStatement.bindString(2, channel);
            try {
                mResetFirstMessageIdStatement.executeUpdateDelete();
            } finally {
                mResetFirstMessageIdStatement.clearBindings();
            }
        }
    }

    // All queue mutations happen on the same HandlerThread. Adjacent increments
    // are aggregated; a reset/read/marker update is an ordering barrier.
    static final class PendingOperations {
        private final ArrayDeque<Runnable> operations = new ArrayDeque<>();

        void add(Runnable operation) { operations.addLast(operation); }
        boolean isEmpty() { return operations.isEmpty(); }
        Runnable last() { return operations.peekLast(); }

        void drain() {
            while (!operations.isEmpty()) {
                operations.getFirst().run();
                // Only discard the operation after successful completion.
                operations.removeFirst();
            }
        }
    }

    private final class IncrementBatch implements Runnable {
        final Map<UUID, Map<String, Long>> changes = new HashMap<>();

        void increment(UUID server, String channel) {
            changes.computeIfAbsent(server, key -> new HashMap<>())
                    .merge(channel, 1L, Long::sum);
        }

        @Override public void run() {
            synchronized (mDatabaseLock) {
                waitForDatabase();
                inTransaction(mDatabase, () -> {
                    for (Map.Entry<UUID, Map<String, Long>> values : changes.entrySet())
                        for (Map.Entry<String, Long> entry : values.getValue().entrySet())
                            incrementChannelCounter(values.getKey(), entry.getKey(), entry.getValue());
                });
            }
        }
    }

    static void inTransaction(SQLiteDatabase db, Runnable work) {
        db.beginTransaction();
        try {
            work.run();
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private void drainPendingChanges() {
        mHandler.removeCallbacks(mFlushQueuedChangesRunnable);
        mDrainScheduled = false;
        mPending.drain();
        mRetryPending = false;
    }

    private void scheduleDrain() {
        if (!mDrainScheduled) {
            mDrainScheduled = true;
            mHandler.postDelayed(mFlushQueuedChangesRunnable, FLUSH_DELAY);
        }
    }

    private void drainOrRetry() {
        try {
            synchronized (mDatabaseLock) {
                if (mBackupPause != null)
                    return;
                // Recover a transient initial open failure on the worker.
                // Explicit open() resumes a database paused for backup.
                openDatabaseLocked();
            }
            drainPendingChanges();
        } catch (RuntimeException error) {
            Log.w("NotificationCountStorage", "Unable to apply pending notification changes; will retry", error);
            mRetryPending = true;
            scheduleDrain();
        }
    }

    private void enqueueBarrier(Runnable operation) {
        mHandler.post(() -> {
            boolean wasEmpty = mPending.isEmpty();
            mPending.add(operation);
            // Do not retry a failing head on every new request. An increment
            // batch normally has only a delayed drain; a barrier must flush it.
            if (wasEmpty || !mRetryPending)
                drainOrRetry();
            else
                scheduleDrain();
        });
    }

    static boolean isPersistentConversation(UUID server, String channel) {
        return server != null && channel != null;
    }

    public void requestGetChannelCounter(UUID server, String channel, WeakReference<OnChannelCounterResult> result) {
        if (!isPersistentConversation(server, channel) || result == null)
            return;
        enqueueBarrier(() -> {
            int res = getChannelCounter(server, channel);
            String msgId = getFirstMessageId(server, channel);
            OnChannelCounterResult cb = result.get();
            if (cb != null) {
                try {
                    cb.onChannelCounterResult(server, channel, res, msgId);
                } catch (RuntimeException error) {
                    // A client callback is not a failed database operation.
                    Log.w("NotificationCountStorage", "Notification counter callback failed", error);
                }
            }
        });
    }

    public void requestIncrementChannelCounter(UUID server, String channel) {
        if (!isPersistentConversation(server, channel))
            return;
        mHandler.post(() -> {
            Runnable last = mPending.last();
            IncrementBatch batch;
            if (last instanceof IncrementBatch) {
                batch = (IncrementBatch) last;
            } else {
                batch = new IncrementBatch();
                mPending.add(batch);
            }
            batch.increment(server, channel);
            scheduleDrain();
        });
    }

    public void requestResetChannelCounter(UUID server, String channel) {
        if (!isPersistentConversation(server, channel))
            return;
        enqueueBarrier(() -> resetChannelCounter(server, channel));
    }

    public void requestRemoveServerCounters(UUID server) {
        if (server == null)
            return;
        enqueueBarrier(() -> removeServerCounters(server));
    }

    public void requestSetFirstMessageId(UUID server, String channel, String messageId) {
        if (!isPersistentConversation(server, channel) || messageId == null)
            return;
        enqueueBarrier(() -> setFirstMessageId(server, channel, messageId));
    }

    public void requestResetFirstMessageId(UUID server, String channel) {
        if (!isPersistentConversation(server, channel))
            return;
        enqueueBarrier(() -> resetFirstMessageId(server, channel));
    }

    public interface OnChannelCounterResult {
        void onChannelCounterResult(UUID server, String channel, int messages, String firstMessageId);
    }

    private final Runnable mFlushQueuedChangesRunnable = () -> {
        mDrainScheduled = false;
        drainOrRetry();
    };

}
