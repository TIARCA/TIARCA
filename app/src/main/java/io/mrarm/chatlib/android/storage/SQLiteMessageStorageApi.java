package io.mrarm.chatlib.android.storage;


import io.mrarm.chatlib.ResponseCallback;
import io.mrarm.chatlib.ResponseErrorCallback;
import io.mrarm.chatlib.dto.MessageFilterOptions;
import io.mrarm.chatlib.dto.MessageId;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.MessageList;
import io.mrarm.chatlib.dto.MessageListAfterIdentifier;
import io.mrarm.chatlib.message.MessageListener;
import io.mrarm.chatlib.message.WritableMessageStorageApi;
import io.mrarm.chatlib.util.SimpleRequestExecutor;

import java.io.File;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import java.util.function.Function;
import java.util.function.Consumer;
import java.util.function.BiFunction;

public class SQLiteMessageStorageApi implements WritableMessageStorageApi {

    private static final MyMessageIdParser MESSAGE_ID_PARSER = new MyMessageIdParser();

    private static final SimpleDateFormat fileNameFormat = new SimpleDateFormat("'messages-'yyyy-MM-dd'.db'", Locale.getDefault());

    public interface CommittedHistory extends Supplier<PrivateHistoryScope> {
        void onCommitted();
    }

    private final HistoryExecutor executor;
    private final List<MessageListener> globalListeners = new ArrayList<>();
    private final Map<String, List<MessageListener>> listeners = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final File directory;
    private final SQLiteMessageStorageFile store;
    private static final int VOLATILE_MESSAGE_LIMIT=1000;
    private final List<VolatilePrivateRow> volatilePrivateRows=new ArrayList<>();
    private static final class VolatilePrivateRow {
        final String owner,channel;final long day,order;final MessageInfo message;
        VolatilePrivateRow(String owner,String channel,long day,long order,MessageInfo message) {
            this.owner=owner;this.channel=channel;this.day=day;this.order=order;this.message=message;
        }
    }
    private long volatileOrder;
    private boolean imported;
    private static final java.util.concurrent.atomic.AtomicLong historyTransactions=new java.util.concurrent.atomic.AtomicLong(),
            historyRows=new java.util.concurrent.atomic.AtomicLong(),historyBatches=new java.util.concurrent.atomic.AtomicLong(),
            historyRollbacks=new java.util.concurrent.atomic.AtomicLong(),
            historyRunnableBarriers=new java.util.concurrent.atomic.AtomicLong(),
            historyCallableBarriers=new java.util.concurrent.atomic.AtomicLong();
    public static long[] performanceCounters(){return new long[]{historyTransactions.get(),historyRows.get(),historyBatches.get(),historyRollbacks.get(),
            historyRunnableBarriers.get(),historyCallableBarriers.get(),0};} // legacy waits slot

    long databaseOpenCount(){return store.openCount();}
    private volatile BiFunction<String,MessageInfo,Supplier<PrivateHistoryScope>> privateRouter;

    private volatile Consumer<PrivateHistoryScope> privateWriteListener;
    private volatile Consumer<Set<String>> privateInventoryListener;
    private volatile Consumer<Set<String>> channelInventoryListener;
    public void setChannelInventoryListener(Consumer<Set<String>> listener) {
        channelInventoryListener=listener;
    }
    public void setPrivateHistoryListeners(Consumer<PrivateHistoryScope> beforeWrite,
            Consumer<Set<String>> inventory) {
        privateWriteListener=beforeWrite;privateInventoryListener=inventory;
    }

    public void setPrivateHistoryRouter(BiFunction<String,MessageInfo,
            Supplier<PrivateHistoryScope>> router) { privateRouter=router; }

    public void queuePrivateTransition(Runnable task) { executor.queue(task); }

    private Supplier<PrivateHistoryScope> captureHistory(String channel,MessageInfo message) {
        BiFunction<String,MessageInfo,Supplier<PrivateHistoryScope>> router=privateRouter;
        Supplier<PrivateHistoryScope> captured=router==null?null:router.apply(channel,message);
        return captured==null?()->null:captured;
    }

    public SQLiteMessageStorageApi(File directory) {
        this(directory,150L);
    }

    SQLiteMessageStorageApi(File directory,long coalesceMs) {
        if(coalesceMs<0)throw new IllegalArgumentException("Negative coalescing interval");
        this.executor=new HistoryExecutor(coalesceMs);
        this.directory=directory;
        this.store=new SQLiteMessageStorageFile(new File(directory,SQLiteMessageStorageFile.FILE_NAME));
        open();
    }

    private long getDateIdentifier(Date date) {
        Calendar c = Calendar.getInstance();
        c.setTime(date);
        return c.get(Calendar.DATE) + c.get(Calendar.MONTH) * 32 + c.get(Calendar.YEAR) * 32 * 12;
    }

    private long getDateIdFromFileName(String fileName) throws ParseException {
        synchronized(fileNameFormat) {
            java.text.ParsePosition pos=new java.text.ParsePosition(0);
            Date date=fileNameFormat.parse(fileName,pos);
            if(date==null||pos.getIndex()!=fileName.length()||!fileNameFormat.format(date).equals(fileName))
                throw new ParseException("Not a daily chat database",0);
            return getDateIdentifier(date);
        }
    }

    // Migration is lazy on the storage worker, not during connection creation.
    // Two temporary/offline storage instances cannot migrate the same sources concurrently.
    private synchronized int importDailyFiles() {
        if(imported)return 0;
        final long importStarted=android.os.SystemClock.elapsedRealtime();
        int dailyFilesSeen=0;
        synchronized(SQLiteMessageStorageFile.class){
            File[] children=directory.listFiles();
            if(children==null)throw new IllegalStateException("Unreadable chat log directory");
            int discarded=0;
            for(File child:children)if(child.isFile()){
                long day;
                try{day=getDateIdFromFileName(child.getName());}
                catch(ParseException ignored){continue;}
                dailyFilesSeen++;
                discarded+=store.importDaily(child,day);
            }
            imported=true;
            final int filesSeen=dailyFilesSeen;
            final int discardedRows=discarded;
            final long duration=android.os.SystemClock.elapsedRealtime()-importStarted;
            if(duration>=250||filesSeen>0)
                io.mrarm.irc.util.DiagnosticLog.i("STARTUP",()->
                        "phase=legacy_history_import duration_ms="+duration+
                                " daily_files="+filesSeen+" discarded_rows="+discardedRows);
            return discarded;
        }
    }

    private SQLiteMessageStorageFile store(){importDailyFiles();return store;}

    public synchronized void open(){
        directory.mkdirs();
        imported=false;
    }

    public synchronized void close(){store.close();imported=false;}

    /** Queue a checkpointed portable snapshot behind every pending message write. */
    public Future<Void> snapshotHistoryStreams(File destination,boolean privateStream,boolean publicStream) {
        return executor.queue(()->{store().snapshotStreams(destination,privateStream,publicStream);return null;},null,null);
    }

    /** Apply selected streams transactionally after all earlier storage work. */
    public Future<Void> restoreHistoryStreams(File source,boolean privateStream,boolean publicStream,
                                              boolean replace) {
        return executor.queue(()->{store().mergeStreams(source,privateStream,publicStream,replace);return null;},null,null);
    }

    public Future<Void> clearHistoryStreams(boolean privateStream,boolean publicStream) {
        return executor.queue(()->{store().clearStreams(privateStream,publicStream);return null;},null,null);
    }

    public Future<Set<String>> stagedPrivateOwners(File source) {
        return executor.queue(()->SQLiteMessageStorageFile.privateOwners(source),null,null);
    }

    public static void validateHistorySnapshot(File source) throws java.io.IOException {
        SQLiteMessageStorageFile.validateSnapshot(source);
    }

    public static Set<String> historyOwners(File source) throws java.io.IOException {
        return SQLiteMessageStorageFile.privateOwners(source);
    }

    /** Read live owner keys without imposing the reduced portable-snapshot schema. */
    public static Set<String> liveHistoryOwners(File source) throws java.io.IOException {
        return SQLiteMessageStorageFile.livePrivateOwners(source);
    }

    /** Only for a temporary offline inventory/storage session, not a reconnect. */
    public void dispose() { close(); executor.dispose(); }

    private static final class PendingWrite {
        final long day;final String channel;final MessageInfo message;
        final Supplier<PrivateHistoryScope> history;
        final ResponseCallback<Void> callback;final ResponseErrorCallback error;
        final CompletableFuture<Void> future=new CompletableFuture<>();
        PrivateHistoryScope resolvedScope;
        SQLiteMessageStorageFile.Write row;
        PendingWrite(long day,String channel,MessageInfo message,Supplier<PrivateHistoryScope> history,
                     ResponseCallback<Void> callback,ResponseErrorCallback error){
            this.day=day;this.channel=channel;this.message=message;this.history=history;
            this.callback=callback;this.error=error;
        }
    }

    /** Batch already queued writes; never delay a synchronous IRC producer.
     * Reads, updates and ownership transitions seal the batch. */
    private final class HistoryExecutor extends SimpleRequestExecutor {
        private final long coalesceMs;
        private final java.util.concurrent.ScheduledExecutorService coalesceScheduler=
                java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r->{
                    Thread t=new Thread(r,"TiarcaStorage-Coalesce");
                    t.setDaemon(true);
                    return t;
                });
        private List<PendingWrite> pending;
        HistoryExecutor(long coalesceMs){super("TiarcaStorage");this.coalesceMs=coalesceMs;}
        void dispose(){coalesceScheduler.shutdownNow();shutdown();}
        private void seal(){pending=null;}
        @Override public synchronized void queue(Runnable task){
            if(pending!=null){
                historyRunnableBarriers.incrementAndGet();
                List<PendingWrite> group=pending;
                seal();
                super.queue(()->drain(group));
            }
            super.queue(task);
        }
        @Override public synchronized <T> Future<T> queue(Callable<T> task,ResponseCallback<T> callback,
                ResponseErrorCallback error){
            if(pending!=null){
                historyCallableBarriers.incrementAndGet();
                List<PendingWrite> group=pending;
                seal();
                super.queue(()->drain(group));
            }
            return super.queue(task,callback,error);
        }
        synchronized Future<Void> write(PendingWrite item){
            if(pending==null){
                List<PendingWrite> group=new ArrayList<>(4);
                pending=group;
                coalesceScheduler.schedule(()->{
                    synchronized(HistoryExecutor.this){
                        if(pending==group){
                            seal();
                            HistoryExecutor.super.queue(()->drain(group));
                        }
                    }
                },coalesceMs,java.util.concurrent.TimeUnit.MILLISECONDS);
            }
            pending.add(item);
            if(pending.size()==64){
                List<PendingWrite> group=pending;
                seal();
                super.queue(()->drain(group));
            }
            return item.future;
        }
        synchronized Future<Void> writeImmediate(PendingWrite item) {
            List<PendingWrite> group=pending;
            if(group==null)group=new ArrayList<>(1);
            else seal();
            group.add(item);
            List<PendingWrite> ready=group;
            super.queue(()->drain(ready));
            return item.future;
        }
        private void drain(List<PendingWrite> group){
            processWrites(group);
        }
    }

    @Override
    public Future<Void> addMessage(String channel, MessageInfo messageInfo, ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        long day=getDateIdentifier(new Date());
        return executor.write(new PendingWrite(day,channel,messageInfo,captureHistory(channel,messageInfo),callback,errorCallback));
    }

    @Override public Future<Void> addMessageImmediate(String channel, MessageInfo messageInfo,
            ResponseCallback<Void> callback,ResponseErrorCallback errorCallback) {
        long day=getDateIdentifier(new Date());
        return executor.writeImmediate(new PendingWrite(day,channel,messageInfo,captureHistory(channel,messageInfo),callback,errorCallback));
    }

    @Override public Future<Void> addMessages(List<WritableMessageStorageApi.Write> messages) {
        List<PendingWrite> group=new ArrayList<>(messages.size());
        long day=getDateIdentifier(new Date());
        for(WritableMessageStorageApi.Write item:messages)
            group.add(new PendingWrite(day,item.channel,item.message,captureHistory(item.channel,item.message),null,null));
        if(group.isEmpty())return CompletableFuture.completedFuture(null);
        CompletableFuture<?>[] results=new CompletableFuture<?>[group.size()];
        for(int i=0;i<group.size();i++)results[i]=group.get(i).future;
        executor.queue(()->processWrites(group));
        return CompletableFuture.allOf(results);
    }

    private void processWrites(List<PendingWrite> group){
        List<PendingWrite> publicRows=new ArrayList<>(group.size());
        for(PendingWrite item:group){
            if(item.future.isCancelled())continue;
            try{
                PrivateHistoryScope scope=item.history.get();
                item.resolvedScope=scope;
                if(scope!=null&&!scope.persistent) {
                    retainVolatile(scope,item);
                    completeVolatile(item);
                    continue;
                }
                if(scope!=null)transferVolatile(scope);
                item.row=new SQLiteMessageStorageFile.Write(item.day,item.channel,item.message,scope);
                // Private ownership transitions and notifications remain individually ordered.
                if(scope!=null){
                    flushPublic(publicRows);
                    Consumer<PrivateHistoryScope> listener=privateWriteListener;
                    if(listener!=null&&item.message.isChatMessage())listener.accept(scope);
                    writeOne(item);
                }else publicRows.add(item);
            }catch(RuntimeException e){flushPublic(publicRows);failWrite(item,e);}
        }
        flushPublic(publicRows);
    }

    private void retainVolatile(PrivateHistoryScope scope,PendingWrite item) {
        volatilePrivateRows.add(new VolatilePrivateRow(scope.owner,item.channel,item.day,++volatileOrder,item.message));
        while(volatilePrivateRows.size()>VOLATILE_MESSAGE_LIMIT)volatilePrivateRows.remove(0);
    }

    private void completeVolatile(PendingWrite item) {
        try {
            if(item.history instanceof CommittedHistory)
                try {((CommittedHistory)item.history).onCommitted();}
                catch(RuntimeException e){android.util.Log.w("TiarcaStorage","Cannot retain volatile PVT view",e);}
            List<MessageListener> notify;
            synchronized(listeners) {
                notify=new ArrayList<>(globalListeners);
                if(listeners.containsKey(item.channel))notify.addAll(listeners.get(item.channel));
            }
            MessageId id=MyMessageId.volatileId(item.day,(int)volatileOrder,item.resolvedScope);
            if(item.message.getOutgoingId()!=null)item.message.setStorageId(id);
            for(MessageListener listener:notify)listener.onMessage(item.channel,item.message,id);
            if(item.callback!=null)item.callback.onResponse(null);
            item.future.complete(null);
        } catch(RuntimeException e) {failWrite(item,e);}
    }

    /** Move RAM-only session rows in one storage transaction after IEv2 confirms the peer. */
    private void transferVolatile(PrivateHistoryScope scope) {
        if(scope==null||!scope.persistent)return;
        List<VolatilePrivateRow> moving=new ArrayList<>();
        for(VolatilePrivateRow row:volatilePrivateRows)
            if(scope.visibleOwners.contains(row.owner))moving.add(row);
        if(moving.isEmpty())return;
        List<SQLiteMessageStorageFile.Write> writes=new ArrayList<>(moving.size());
        for(VolatilePrivateRow row:moving)
            writes.add(new SQLiteMessageStorageFile.Write(row.day,row.channel,row.message,scope));
        long[] ids=store().addBatch(writes);
        for(int i=0;i<Math.min(ids.length,moving.size());i++) {
            VolatilePrivateRow row=moving.get(i);
            if(row.message.getOutgoingId()!=null)
                row.message.setStorageId(new MyMessageId(row.day,(int)ids[i],scope));
        }
        volatilePrivateRows.removeAll(moving);
    }

    private void flushPublic(List<PendingWrite> pending){
        if(pending.isEmpty())return;
        if(pending.size()==1){writeOne(pending.remove(0));return;}
        List<SQLiteMessageStorageFile.Write> rows=new ArrayList<>(pending.size());
        for(PendingWrite item:pending)rows.add(item.row);
        try{
            long[] ids=store().addBatch(rows);
            historyTransactions.incrementAndGet();historyRows.addAndGet(ids.length);historyBatches.incrementAndGet();
            for(int i=0;i<ids.length;i++)completeWrite(pending.get(i),ids[i]);
        }catch(SQLiteMessageStorageFile.BatchRollback knownRollback){
            historyRollbacks.incrementAndGet();
            for(PendingWrite item:pending)writeOne(item);
        }catch(RuntimeException e){
            // COMMIT status may be unknown. Report, do not duplicate rows by retrying.
            for(PendingWrite item:pending)failWrite(item,e);
        }finally{pending.clear();}
    }

    private void writeOne(PendingWrite item){
        try{
            long id=store().addMessage(item.day,item.channel,item.message,item.row.scope);
            historyTransactions.incrementAndGet();historyRows.incrementAndGet();completeWrite(item,id);
        }
        catch(RuntimeException e){failWrite(item,e);}
    }

    private void completeWrite(PendingWrite item,long id){
        try{
            if (item.history instanceof CommittedHistory) {
                try { ((CommittedHistory) item.history).onCommitted(); }
                catch (RuntimeException e) { android.util.Log.w("TiarcaStorage", "Cannot retain private view", e); }
            }
            MessageId messageId=new MyMessageId(item.day,(int)id,item.row.scope);
            if(item.message.getOutgoingId()!=null)item.message.setStorageId(messageId);
            List<MessageListener> notify;
            synchronized(listeners){
                notify=new ArrayList<>(globalListeners);
                if(listeners.containsKey(item.channel))notify.addAll(listeners.get(item.channel));
            }
            for(MessageListener listener:notify)listener.onMessage(item.channel,item.message,messageId);
            if(item.callback!=null)item.callback.onResponse(null);
            item.future.complete(null);
        }catch(RuntimeException e){failWrite(item,e);}
    }

    private static void failWrite(PendingWrite item,RuntimeException failure){
        item.future.completeExceptionally(failure);
        android.util.Log.e("TiarcaStorage","History write failed",failure);
        if(item.error!=null)try{item.error.onError(failure);}
        catch(RuntimeException callbackError){android.util.Log.e("TiarcaStorage","History error callback failed",callbackError);}
    }

    @Override
    public Future<Boolean> updateOutgoingMessage(String channel, MessageInfo previous, MessageInfo replacement) {
        return executor.queue(() -> {
            if (!(previous.getStorageId() instanceof MyMessageId)) {
                for(int i=volatilePrivateRows.size()-1;i>=0;i--) {
                    VolatilePrivateRow row=volatilePrivateRows.get(i);
                    if(row.message==previous) {
                        if(replacement.getOutgoingId()!=null)replacement.setStorageId(null);
                        volatilePrivateRows.set(i,new VolatilePrivateRow(row.owner,row.channel,row.day,row.order,replacement));
                        synchronized(listeners) {
                            for(MessageListener listener:globalListeners)listener.onMessageUpdated(channel,replacement,null);
                            if(listeners.containsKey(channel))for(MessageListener listener:listeners.get(channel))
                                listener.onMessageUpdated(channel,replacement,null);
                        }
                        return true;
                    }
                }
                return false;
            }
            MyMessageId id = (MyMessageId) previous.getStorageId();
            if(id.volatileHistory) {
                for(int i=volatilePrivateRows.size()-1;i>=0;i--) {
                    VolatilePrivateRow row=volatilePrivateRows.get(i);
                    if(row.day==id.fileDateId&&row.order==id.id) {
                        volatilePrivateRows.set(i,new VolatilePrivateRow(row.owner,row.channel,row.day,row.order,replacement));
                        replacement.setStorageId(id);return true;
                    }
                }
                return false;
            }
            // Use the originally assigned owner, not a new identity lookup.
            if(id.privateHistory&&id.scope==null)return false;
            boolean updated=store().updateOutgoingMessage(channel,id.fileDateId,id.id,previous,replacement,id.scope);
            if (!updated) return false;
            replacement.setStorageId(id);
            synchronized (listeners) {
                for (MessageListener listener : globalListeners)
                    listener.onMessageUpdated(channel, replacement, id);
                if (listeners.containsKey(channel))
                    for (MessageListener listener : listeners.get(channel))
                        listener.onMessageUpdated(channel, replacement, id);
            }
            return true;
        }, null, null);
    }

    private MessageList getMessagesImpl(String channel,int count,MessageFilterOptions options,MessageListAfterIdentifier after,PrivateHistoryScope scope){
        if(scope!=null&&!scope.persistent) {
            List<VolatilePrivateRow> rows=new ArrayList<>();
            for(VolatilePrivateRow row:volatilePrivateRows)if(scope.visibleOwners.contains(row.owner))rows.add(row);
            rows.sort((a,b)->{int date=a.message.getDate().compareTo(b.message.getDate());return date!=0?date:Long.compare(a.order,b.order);});
            int start=Math.max(0,rows.size()-Math.max(0,count));
            List<MessageInfo> messages=new ArrayList<>();List<MessageId> ids=new ArrayList<>();
            for(int i=start;i<rows.size();i++) {
                VolatilePrivateRow row=rows.get(i);messages.add(row.message);
                ids.add(MyMessageId.volatileId(row.day,(int)row.order,scope));
            }
            return new MessageList(messages,ids,null,null);
        }
        transferVolatile(scope);
        MyMessageListOlderIdentifier a=(MyMessageListOlderIdentifier)after;
        boolean newer=a instanceof MyMessageListNewerIdentifier;
        long pageStarted=android.os.SystemClock.elapsedRealtime();
        MessageQueryResult result=store().page(channel,a==null?-1:a.fileDateId,a==null?-1:a.afterId,count,newer,options,scope);
        final long pageDuration=android.os.SystemClock.elapsedRealtime()-pageStarted;
        if(pageDuration>=500)io.mrarm.irc.util.DiagnosticLog.w("STARTUP",()->
                "phase=history_page duration_ms="+pageDuration+" requested="+count+
                        " rows="+result.getMessages().size()+" channel="+
                        io.mrarm.irc.util.DiagnosticLog.pseudonym("channel",channel),null);
        List<MessageId> ids=result.getMessageIds();
        MyMessageListOlderIdentifier next=null,other=null;
        if(!ids.isEmpty()&&ids.size()==count){
            MyMessageId id=(MyMessageId)ids.get(newer?ids.size()-1:0);
            next=newer?new MyMessageListNewerIdentifier(id.fileDateId,id.id,0):new MyMessageListOlderIdentifier(id.fileDateId,id.id,0);
        }
        if(a!=null)other=newer?new MyMessageListOlderIdentifier(a.fileDateId,a.afterId,0):
                new MyMessageListNewerIdentifier(a.fileDateId,a.afterId,0);
        return new MessageList(result.getMessages(),ids,newer?next:other,newer?other:next);
    }

    @Override
    public Future<MessageList> getMessages(String channel, int count, MessageFilterOptions options, MessageListAfterIdentifier after, ResponseCallback<MessageList> callback, ResponseErrorCallback errorCallback) {
        final long requestedAt=android.os.SystemClock.elapsedRealtime();
        final String diagnosticChannel=io.mrarm.irc.util.DiagnosticLog.pseudonym("channel",channel);
        return executor.queue(() -> {
            final long workerStarted=android.os.SystemClock.elapsedRealtime();
            final long queueWait=workerStarted-requestedAt;
            final long scopeStarted=workerStarted;
            PrivateHistoryScope scope=captureHistory(channel,null).get();
            final long scopeDuration=android.os.SystemClock.elapsedRealtime()-scopeStarted;
            if(queueWait>=500||scopeDuration>=500) {
                io.mrarm.irc.util.DiagnosticLog.w("STARTUP",()->"phase=history_request_ready channel="+
                        diagnosticChannel+" queue_wait_ms="+queueWait+
                        " scope_resolution_ms="+scopeDuration,null);
            }
            if(after instanceof MyMessageListOlderIdentifier) {
                String expected=((MyMessageListOlderIdentifier)after).view;
                if(expected!=null&&!expected.equals(searchViewKey(scope)))
                    throw new IllegalStateException("History view changed");
            }
            return bindHistoryView(getMessagesImpl(channel,count,options,after,scope),scope);
        }, callback, errorCallback);
    }

    @Override
    public Future<MessageList> getMessagesNear(String s, MessageId messageId, MessageFilterOptions filter, ResponseCallback<MessageList> callback, ResponseErrorCallback errorCallback) {
        final long requestedAt=android.os.SystemClock.elapsedRealtime();
        final String diagnosticChannel=io.mrarm.irc.util.DiagnosticLog.pseudonym("channel",s);
        return executor.queue(() -> {
            final long workerStarted=android.os.SystemClock.elapsedRealtime();
            final long queueWait=workerStarted-requestedAt;
            final long scopeStarted=workerStarted;
            PrivateHistoryScope scope=captureHistory(s,null).get();
            final long scopeDuration=android.os.SystemClock.elapsedRealtime()-scopeStarted;
            if(queueWait>=500||scopeDuration>=500) {
                io.mrarm.irc.util.DiagnosticLog.w("STARTUP",()->"phase=history_near_ready channel="+
                        diagnosticChannel+" queue_wait_ms="+queueWait+
                        " scope_resolution_ms="+scopeDuration,null);
            }
            if (!(messageId instanceof MyMessageId))
                throw new RuntimeException("Invalid message id type");
            MyMessageId m = (MyMessageId) messageId;
            if(m.volatileHistory)return bindHistoryView(getMessagesImpl(s,100,filter,null,scope),scope);
            if(m.privateHistory!=(scope!=null))
                return bindHistoryView(getMessagesImpl(s,100,filter,null,scope),scope);
            MessageList older = getMessagesImpl(s, 50, filter, new MyMessageListOlderIdentifier(m.fileDateId, m.id, 0),scope);
            MessageList newer = getMessagesImpl(s, 50, filter, new MyMessageListNewerIdentifier(m.fileDateId, m.id - 1 /* include the current message */, 0),scope);
            List<MessageInfo> ret = older.getMessages(); // we can mutate it just fine, as we control the object
            List<MessageId> retIds = older.getMessageIds();
            ret.addAll(newer.getMessages());
            retIds.addAll(newer.getMessageIds());
            return bindHistoryView(new MessageList(ret, retIds, newer.getNewer(), older.getOlder()),scope);
        }, callback, errorCallback);
    }

    private static MessageList bindHistoryView(MessageList list,PrivateHistoryScope scope) {
        for(MessageListAfterIdentifier identifier:new MessageListAfterIdentifier[]{list.getOlder(),list.getNewer()})
            if(identifier instanceof MyMessageListOlderIdentifier)
                ((MyMessageListOlderIdentifier)identifier).view=searchViewKey(scope);
        return list;
    }

    private static String searchViewKey(PrivateHistoryScope scope) {
        return scope==null?"":scope.owner+"\n"+scope.viewToken;
    }

    public static String searchViewKey(MessageId id) {
        if(!(id instanceof MyMessageId))throw new IllegalArgumentException("Invalid search ID");
        return searchViewKey(((MyMessageId)id).scope);
    }

    /** Fetch exactly one retained search match, never a nearby row. The original
     * authorized view is checked again, not reconstructed from the compact ID. */
    public Future<MessageInfo> readSearchResult(String channel,String encoded,String expectedView,
            ResponseCallback<MessageInfo> callback,ResponseErrorCallback error) {
        return executor.queue(()->{
            MyMessageId id=(MyMessageId)MESSAGE_ID_PARSER.parse(encoded);
            PrivateHistoryScope scope=captureHistory(channel,null).get();
            if(id.privateHistory!=(scope!=null)||!searchViewKey(scope).equals(expectedView))
                throw new IllegalStateException("History view changed");
            MessageInfo message=store().exact(channel,id.fileDateId,id.id,scope);
            if(!searchViewKey(captureHistory(channel,null).get()).equals(expectedView))
                throw new IllegalStateException("History view changed");
            return message;
        },callback,error);
    }

    /**
     * Scan retained history newest first in bounded batches. The visitor runs
     * on the existing storage executor; false stops at the current match.
     * Each batch yields to queued writes. No limit on the total rows scanned.
     * A private view that changes between batches must be searched again.
     */
    public void scanHistory(String channel, MessageFilterOptions options, boolean publicOnly,
            java.util.function.BooleanSupplier cancelled,
            java.util.function.BiPredicate<MessageId,MessageInfo> visitor,
            Runnable completed, ResponseErrorCallback error) {
        final class Scan implements Runnable {
            private MessageListAfterIdentifier after;
            private PrivateHistoryScope original;
            private boolean started;
            private PrivateHistoryScope scope() {
                PrivateHistoryScope current=captureHistory(channel,null).get();
                if(publicOnly&&current!=null)throw new IllegalStateException("Public history required");
                if(!started){original=current;started=true;}
                else if((original==null)!=(current==null)||
                        (original!=null&&(!original.owner.equals(current.owner)||
                                !original.viewToken.equals(current.viewToken))))
                    throw new IllegalStateException("History view changed");
                return current;
            }
            @Override public void run() {
                if(cancelled.getAsBoolean())return;
                try {
                    PrivateHistoryScope current=scope();
                    MessageList page=getMessagesImpl(channel,128,options,after,current);
                    List<MessageInfo> messages=page.getMessages();
                    List<MessageId> ids=page.getMessageIds();
                    if(messages.size()!=ids.size())throw new IllegalStateException("Invalid history page");
                    for(int i=messages.size()-1;i>=0;i--) {
                        if(cancelled.getAsBoolean())return;
                        if(!visitor.test(ids.get(i),messages.get(i))) {
                            scope();
                            if(!cancelled.getAsBoolean())completed.run();
                            return;
                        }
                    }
                    if(page.getOlder()==null||messages.isEmpty()) {
                        scope();
                        if(!cancelled.getAsBoolean())completed.run();
                        return;
                    }
                    after=page.getOlder();
                    executor.queue(this);
                } catch(Exception failure) {
                    if(!cancelled.getAsBoolean())error.onError(failure);
                }
            }
        }
        try {executor.queue(new Scan());}
        catch(RuntimeException failure){if(!cancelled.getAsBoolean())error.onError(failure);}
    }

    /** A local, conversation-scoped reference to an actual stored message. */
    public static final class ReplyOriginal {
        public final MessageId id;
        public final MessageInfo message;

        public ReplyOriginal(MessageId id, MessageInfo message) {
            this.id = id;
            this.message = message;
        }
    }

    /** Search retained daily history, newest first, never on the UI thread. */
    public Future<ReplyOriginal> findReplyOriginal(String channel, MessageId before, String ircId,
            boolean statusMessage, ResponseCallback<ReplyOriginal> callback,
            ResponseErrorCallback errorCallback) {
        Supplier<PrivateHistoryScope> history=captureHistory(channel,null);
        return executor.queue(() -> {
            PrivateHistoryScope scope=history.get();
            if (!(before instanceof MyMessageId) || ircId == null || ircId.isEmpty())
                return null;
            MyMessageId anchor = (MyMessageId) before;
            if(anchor.privateHistory!=(scope!=null))return null;
            return store().findReplyOriginal(channel,anchor.fileDateId,anchor.id,ircId,statusMessage,scope);
        }, callback, errorCallback);
    }

    @Override
    public Future<Void> deleteMessages(String channel, List<MessageId> list, ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        List<MessageId> requested = new ArrayList<>(list);
        Supplier<PrivateHistoryScope> history=captureHistory(channel,null);
        return executor.queue(() -> {
            // Validate the entire selection before the first destructive write.
            for (MessageId id : requested)
                if (!(id instanceof MyMessageId))
                    throw new IllegalArgumentException("Invalid message id type");
            PrivateHistoryScope scope=history.get();
            long previousFileId = -1;
            long previousFirstRowId = -1;
            long previousLastRowId = -1;
            for (MessageId messageId : requested) {
                MyMessageId mmid = (MyMessageId) messageId;
                if(mmid.privateHistory!=(scope!=null))continue;
                if (mmid.fileDateId == previousFileId && previousFirstRowId == mmid.id + 1) {
                    previousFirstRowId = mmid.id;
                } else if (mmid.fileDateId == previousFileId && previousLastRowId == mmid.id - 1) {
                    previousLastRowId = mmid.id;
                } else {
                    if(previousFileId!=-1)
                        store().removeMessageRange(channel,previousFileId,previousFirstRowId,previousLastRowId,scope);
                    previousFileId = mmid.fileDateId;
                    previousFirstRowId = previousLastRowId = mmid.id;
                }
            }
            if(previousFileId!=-1)
                store().removeMessageRange(channel,previousFileId,previousFirstRowId,previousLastRowId,scope);
            pruneEmptyDailyFilesNow();
            if(scope==null)channelInventory();else privateInventory();
            notifyHistoriesDeleted();
            return null;
        }, callback, errorCallback);
    }

    public Future<Integer> resetLegacyHistories(ResponseCallback<Integer> callback,ResponseErrorCallback errorCallback){
        return executor.queue(this::importDailyFiles,callback,errorCallback);
    }

    private static final class HistoryInventory {
        final Map<String,PrivateHistoryEntry> channels=new HashMap<>();
        final Map<String,PrivateHistoryEntry> owners=new HashMap<>();
        final Set<String> peers=new HashSet<>();

        void merge(HistoryInventory day) {
            for(PrivateHistoryEntry entry:day.owners.values())
                owners.merge(entry.owner,entry,PrivateHistoryEntry::combine);
            for(PrivateHistoryEntry entry:day.channels.values())
                channels.merge(entry.owner,entry,PrivateHistoryEntry::combine);
        }
    }

    private Map<Long,HistoryInventory> dailyInventory(){
        Map<Long,HistoryInventory> days=new java.util.TreeMap<>();
        for(boolean privateRows:new boolean[]{false,true})
            store().inventory(privateRows,slice->{
                HistoryInventory day=days.computeIfAbsent(slice.day,k->new HistoryInventory());
                (privateRows?day.owners:day.channels).put(slice.entry.owner,slice.entry);
            });
        for(Map.Entry<Long,Set<String>> peer:store().privatePeerOwners().entrySet())
            days.computeIfAbsent(peer.getKey(),k->new HistoryInventory()).peers.addAll(peer.getValue());
        return days;
    }

    private HistoryInventory aggregateInventory(Map<Long,HistoryInventory> days) {
        HistoryInventory result=new HistoryInventory();
        for(HistoryInventory day:days.values())result.merge(day);
        return publishInventory(result,true,true);
    }

    private void reconcilePrivateInventory(Map<String,PrivateHistoryEntry> owners) {
        if(privateInventoryListener!=null) {
            Set<String> actualOwners=new HashSet<>();
            for(PrivateHistoryEntry entry:owners.values())if(entry.messages>0)actualOwners.add(entry.owner);
            privateInventoryListener.accept(actualOwners);
        }
    }

    private HistoryInventory inventory(boolean channels,boolean owners){
        HistoryInventory result=new HistoryInventory();
        if(channels)store().inventory(false,slice->
            result.channels.merge(slice.entry.owner,slice.entry,PrivateHistoryEntry::combine));
        if(owners)store().inventory(true,slice->
            result.owners.merge(slice.entry.owner,slice.entry,PrivateHistoryEntry::combine));
        return publishInventory(result,channels,owners);
    }

    private HistoryInventory publishInventory(HistoryInventory result,boolean channels,boolean owners) {
        if(owners)reconcilePrivateInventory(result.owners);
        if(channels&&channelInventoryListener!=null)channelInventoryListener.accept(result.channels.keySet());
        return result;
    }

    private Map<String,PrivateHistoryEntry> privateInventory() {return inventory(false,true).owners;}
    private Map<String,PrivateHistoryEntry> channelInventory() {return inventory(true,false).channels;}

    public Future<Map<String,PrivateHistoryEntry>> listChannelHistories() {
        return executor.queue(this::channelInventory,null,null);
    }

    /** All selection and expiry decisions run in the same queue as writes.
     * Presence events are included in size but never reset inactivity. */
    public Future<Integer> deleteChannelHistories(Set<String> selected,long inactiveBefore,
            Supplier<Set<String>> protections) {
        Set<String> requested=new HashSet<>(selected);
        return executor.queue(()->{
            HistoryInventory current=inventory(true,true);
            return deleteHistoriesNow(current,selectHistories(current.channels,requested,inactiveBefore,protections),Collections.emptySet(),false);
        },null,null);
    }

    public Future<Map<String,PrivateHistoryEntry>> listPrivateHistories() {
        return executor.queue(this::privateInventory,null,null);
    }

    /** Re-check inactivity in the same queue as incoming and outgoing writes. */
    public Future<PrivateHistoryScope> getPrivateHistoryScope(String channel) {
        Supplier<PrivateHistoryScope> captured=captureHistory(channel,null);
        return executor.queue(captured::get,null,null);
    }

    public Future<Integer> deleteInactivePrivateHistories(long cutoff,
            Supplier<Set<String>> protections,
            Function<Map<String,PrivateHistoryEntry>,List<Set<String>>> groups) {
        return executor.queue(()->{
            HistoryInventory current=inventory(true,true);
            return deleteHistoriesNow(current,Collections.emptySet(),inactivePrivateOwners(current.owners,cutoff,protections.get(),groups),false);
        },null,null);
    }

    private Set<String> selectHistories(Map<String,PrivateHistoryEntry> current,Set<String> requested,
            long cutoff,Supplier<Set<String>> protections) {
        Set<String> remove=new HashSet<>(requested);
        if(cutoff>0) {
            remove.clear();
            Set<String> keep=protections.get();
            for(PrivateHistoryEntry entry:current.values())
                if(entry.lastMessage<cutoff&&!keep.contains(entry.owner))remove.add(entry.owner);
        } else remove.retainAll(current.keySet());
        return remove;
    }

    private Set<String> inactivePrivateOwners(Map<String,PrivateHistoryEntry> current,long cutoff,
            Set<String> protections,
            Function<Map<String,PrivateHistoryEntry>,List<Set<String>>> groups) {
        Set<String> remove=new HashSet<>();
        for(Set<String> group:groups.apply(current)) {
            long latest=0;boolean keep=false;
            for(String owner:group) {
                PrivateHistoryEntry row=current.get(owner);
                if(row==null||protections.contains(owner)){keep=true;break;}
                latest=Math.max(latest,row.lastMessage);
            }
            if(!keep&&latest<cutoff)remove.addAll(group);
        }
        return remove;
    }

    /** Expire individual messages on the write queue; protections apply to entire PVT groups. */
    public Future<Integer> expireHistoryMessages(long channelCutoff,long privateCutoff,
            Supplier<Set<String>> channelProtections,Supplier<Set<String>> privateProtections,
            Function<Map<String,PrivateHistoryEntry>,List<Set<String>>> groups) {
        return executor.queue(()->{
            HistoryInventory current=inventory(true,true);
            if(channelCutoff<=0&&privateCutoff<=0)return 0;
            Set<String> protectedOwners=protectedPrivateGroups(current.owners,privateProtections.get(),groups);
            int count=store().deleteExpiredMessages(channelCutoff,privateCutoff,
                    channelProtections.get(),protectedOwners);
            if(count>0) {
                store().prune(getDateIdentifier(new Date()),false);
                inventory(true,true);
                notifyHistoriesDeleted();
            }
            return count;
        },null,null);
    }

    /** One queued operation for daily retention, both inventories and compaction.
     * A zero cutoff disables expiry for that history type, not reconciliation. */
    public Future<Integer> maintainHistories(long channelCutoff,long privateCutoff,
            Supplier<Set<String>> channelProtections,
            Supplier<Set<String>> privateProtections,
            Function<Map<String,PrivateHistoryEntry>,List<Set<String>>> groups) {
        return executor.queue(()->{
            HistoryInventory current=inventory(true,true);
            Set<String> channels=selectHistories(current.channels,Collections.emptySet(),channelCutoff,channelProtections);
            Set<String> owners=privateCutoff>0
                    ?inactivePrivateOwners(current.owners,privateCutoff,privateProtections.get(),groups)
                    :Collections.emptySet();
            return deleteHistoriesNow(current,channels,owners,true,false);
        },null,null);
    }

    /** Whole-history deletion needs only the aggregate, not daily slices. */
    private int deleteHistoriesNow(HistoryInventory current,Set<String> channels,Set<String> owners,
                                   boolean maintenance) {
        return deleteHistoriesNow(current,channels,owners,maintenance,true);
    }

    private int deleteHistoriesNow(HistoryInventory current,Set<String> channels,Set<String> owners,
                                   boolean maintenance,boolean compact) {
        int count=channels.size()+owners.size();
        if(count>0){
            store().deleteHistories(-1,channels,owners);
            current.channels.keySet().removeAll(channels);
            current.owners.keySet().removeAll(owners);
        }
        if(maintenance||count>0)store().prune(getDateIdentifier(new Date()),compact);
        if(count>0){
            publishInventory(current,true,true);
            notifyHistoriesDeleted();
        }
        return count;
    }

    private boolean deleteDay(long id,HistoryInventory day,Set<String> channels,Set<String> owners){
        if(Collections.disjoint(day.channels.keySet(),channels)&&Collections.disjoint(day.owners.keySet(),owners)
                &&Collections.disjoint(day.peers,owners))return false;
        store().deleteHistories(id,channels,owners);
        day.channels.keySet().removeAll(channels);
        day.owners.keySet().removeAll(owners);
        day.peers.removeAll(owners);
        return true;
    }

    /** Quotas trim old daily slices, never an entire active conversation. */
    public static final class QuotaSegment {
        public final long day,lastMessage,bytes,messages;
        public final String owner;
        public final boolean channel;
        QuotaSegment(long day,PrivateHistoryEntry entry,boolean channel) {
            this.day=day;this.owner=entry.owner;this.channel=channel;
            lastMessage=entry.lastMessage;bytes=entry.bytes;messages=entry.messages;
        }
    }

    private Set<String> protectedPrivateGroups(
            Map<String,PrivateHistoryEntry> owners,Set<String> protections,
            Function<Map<String,PrivateHistoryEntry>,List<Set<String>>> groups) {
        Set<String> keep=new HashSet<>(protections);
        for(Set<String> group:groups.apply(owners))
            if(!Collections.disjoint(group,protections))keep.addAll(group);
        return keep;
    }

    /** Per-conversation limits use estimated message bytes, not shared SQLite pages.
     * Today's data and protected conversations are never trimmed. */
    public Future<Integer> enforceHistorySizeLimits(long channelLimit,long privateLimit,
            Supplier<Set<String>> channelProtections,Supplier<Set<String>> privateProtections,
            Function<Map<String,PrivateHistoryEntry>,List<Set<String>>> groups) {
        return executor.queue(()->{
            if(channelLimit<=0&&privateLimit<=0)return 0;
            Map<Long,HistoryInventory> days=dailyInventory();
            HistoryInventory all=aggregateInventory(days);
            long today=getDateIdentifier(new Date());
            Set<String> keepChannels=channelProtections.get();
            Set<String> keepPrivate=protectedPrivateGroups(all.owners,privateProtections.get(),groups);
            Map<Long,Set<String>> channels=new java.util.TreeMap<>(),owners=new java.util.TreeMap<>();
            if(channelLimit>0)for(String channel:all.channels.keySet()) {
                if(!keepChannels.contains(channel))selectOldSlices(days,all.channels,
                        Collections.singleton(channel),true,channelLimit,today,channels);
            }
            if(privateLimit>0)for(Set<String> group:groups.apply(all.owners)) {
                if(Collections.disjoint(group,keepPrivate))selectOldSlices(days,all.owners,
                        group,false,privateLimit,today,owners);
            }
            Set<Long> selectedDays=new java.util.TreeSet<>(channels.keySet());
            selectedDays.addAll(owners.keySet());
            int count=0;
            for(long day:selectedDays) {
                Set<String> c=channels.getOrDefault(day,Collections.emptySet());
                Set<String> p=owners.getOrDefault(day,Collections.emptySet());
                if(deleteDay(day,days.get(day),c,p))count+=c.size()+p.size();
            }
            if(count>0) {
                store().prune(today,false);
                aggregateInventory(days);
                notifyHistoriesDeleted();
            }
            return count;
        },null,null);
    }

    private static void selectOldSlices(Map<Long,HistoryInventory> days,
            Map<String,PrivateHistoryEntry> all,Set<String> group,boolean channel,
            long limit,long today,Map<Long,Set<String>> selected) {
        long total=0;
        for(String owner:group) {
            PrivateHistoryEntry entry=all.get(owner);
            if(entry!=null)total=entry.bytes>Long.MAX_VALUE-total?Long.MAX_VALUE:total+entry.bytes;
        }
        for(Map.Entry<Long,HistoryInventory> day:days.entrySet()) {
            if(total<=limit||day.getKey()>=today)break;
            Map<String,PrivateHistoryEntry> entries=channel?day.getValue().channels:day.getValue().owners;
            for(String owner:group) {
                if(total<=limit)break;
                PrivateHistoryEntry entry=entries.get(owner);
                if(entry!=null&&entry.bytes>0) {
                    selected.computeIfAbsent(day.getKey(),ignored->new HashSet<>()).add(owner);
                    total=Math.max(0,total-entry.bytes);
                }
            }
        }
    }

    public Future<List<QuotaSegment>> listQuotaSegments(
            Supplier<Set<String>> channelProtections,
            Supplier<Set<String>> privateProtections,
            Function<Map<String,PrivateHistoryEntry>,List<Set<String>>> groups) {
        return executor.queue(()->{
            Set<String> channels=channelProtections.get();
            Map<String,PrivateHistoryEntry> aggregate=new HashMap<>();
            long today=getDateIdentifier(new Date());
            List<QuotaSegment> result=new ArrayList<>();
            store().inventory(true,slice->{
                PrivateHistoryEntry entry=slice.entry;
                aggregate.merge(entry.owner,entry,PrivateHistoryEntry::combine);
                if(slice.day<today)result.add(new QuotaSegment(slice.day,entry,false));
            });
            store().inventory(false,slice->{
                if(slice.day<today&&!channels.contains(slice.entry.owner))
                    result.add(new QuotaSegment(slice.day,slice.entry,true));
            });
            reconcilePrivateInventory(aggregate);
            Set<String> owners=protectedPrivateGroups(aggregate,privateProtections.get(),groups);
            result.removeIf(segment->!segment.channel&&owners.contains(segment.owner));
            return result;
        },null,null);
    }

    /** Recheck exact slices and protection on the storage queue. */
    public Future<Integer> deleteQuotaSegments(List<QuotaSegment> selected,
            Supplier<Set<String>> channelProtections,
            Supplier<Set<String>> privateProtections,
            Function<Map<String,PrivateHistoryEntry>,List<Set<String>>> groups) {
        List<QuotaSegment> requested=new ArrayList<>(selected);
        return executor.queue(()->{
            Map<Long,HistoryInventory> snapshot=dailyInventory();
            HistoryInventory current=aggregateInventory(snapshot);
            Set<String> protectedChannels=channelProtections.get();
            Set<String> protectedPrivate=protectedPrivateGroups(current.owners,privateProtections.get(),groups);
            long today=getDateIdentifier(new Date());
            Map<Long,List<QuotaSegment>> days=new java.util.TreeMap<>();
            for(QuotaSegment segment:requested)
                if(segment.day<today)
                    days.computeIfAbsent(segment.day,k->new ArrayList<>()).add(segment);
            int count=0;
            for(Map.Entry<Long,List<QuotaSegment>> day:days.entrySet()) {
                HistoryInventory actual=snapshot.get(day.getKey());
                if(actual==null)continue;
                Map<String,PrivateHistoryEntry> channels=actual.channels,owners=actual.owners;
                    Set<String> removeChannels=new HashSet<>(),removePrivate=new HashSet<>();
                    for(QuotaSegment segment:day.getValue()) {
                        PrivateHistoryEntry entry=(segment.channel?channels:owners).get(segment.owner);
                        if(entry==null||entry.lastMessage!=segment.lastMessage||entry.messages!=segment.messages
                                ||entry.bytes!=segment.bytes)continue;
                        if(segment.channel) {
                            if(!protectedChannels.contains(segment.owner))removeChannels.add(segment.owner);
                        } else if(!protectedPrivate.contains(segment.owner))removePrivate.add(segment.owner);
                    }
                if(deleteDay(day.getKey(),actual,removeChannels,removePrivate)) {
                    count+=removeChannels.size()+removePrivate.size();
                }
            }
            if(count>0) {
                // Quota enforcement reuses free pages without blocking on VACUUM.
                store().prune(getDateIdentifier(new Date()),false);
                aggregateInventory(snapshot);
                notifyHistoriesDeleted();
            }
            return count;
        },null,null);
    }

    /** Explicit clear is allowed to remove protected histories. Do not
     * unlink a current file behind an active connection's storage worker. */
    public Future<Integer> clearHistories() {
        return executor.queue(()->{
            HistoryInventory current=inventory(true,true);
            return deleteHistoriesNow(current,current.channels.keySet(),current.owners.keySet(),true);
        },null,null);
    }

    /** Pages still occupied by SQLite data/indexes, excluding reusable freelist pages. */
    public Future<Long> occupiedBytes(){
        return executor.queue(()->store().occupiedBytes(),null,null);
    }

    public Future<Integer> pruneEmptyDailyFiles(){
        return executor.queue(this::pruneEmptyDailyFilesNow,null,null);
    }

    private int pruneEmptyDailyFilesNow(){
        return store().prune(getDateIdentifier(new Date()));
    }

    public void refreshPrivateHistory(String channel) {
        List<MessageListener> notify;
        synchronized(listeners) {
            notify=new ArrayList<>(listeners.getOrDefault(channel,Collections.emptyList()));
        }
        for(MessageListener listener:notify)listener.onPrivateHistoriesDeleted();
    }

    private void notifyHistoriesDeleted() {
        Set<MessageListener> notify=new HashSet<>();
        synchronized(listeners) {
            notify.addAll(globalListeners);
            for(List<MessageListener> list:listeners.values())notify.addAll(list);
        }
        for(MessageListener listener:notify)listener.onPrivateHistoriesDeleted();
    }

    public Future<Integer> deletePrivateHistories(Set<String> selected,long inactiveBefore,
            Set<String> protectedOwners) {
        Set<String> requested=new HashSet<>(selected);
        Set<String> protectedCopy=new HashSet<>(protectedOwners);
        return executor.queue(()->{
            HistoryInventory current=inventory(true,true);
            return deleteHistoriesNow(current,Collections.emptySet(),
                    selectHistories(current.owners,requested,inactiveBefore,()->protectedCopy),false);
        },null,null);
    }

    public Future<Integer> deletePrivateHistory(String channel) {
        Supplier<PrivateHistoryScope> capture=captureHistory(channel,null);
        return executor.queue(()->{
            PrivateHistoryScope scope=capture.get();
            if(scope==null)return 0;
            Set<String> remove=new HashSet<>(scope.visibleOwners);
            HistoryInventory current=inventory(true,true);
            remove.retainAll(current.owners.keySet());
            return deleteHistoriesNow(current,Collections.emptySet(),remove,false);
        },null,null);
    }

    @Override
    public Future<Void> subscribeChannelMessages(String channel, MessageListener messageListener, ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        synchronized (listeners) {
            if (channel != null) {
                if (!listeners.containsKey(channel))
                    listeners.put(channel, new ArrayList<>());
                listeners.get(channel).add(messageListener);
            } else
                globalListeners.add(messageListener);
        }
        return SimpleRequestExecutor.run(() -> null, callback, errorCallback);
    }

    @Override
    public Future<Void> unsubscribeChannelMessages(String channel, MessageListener messageListener, ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        synchronized (listeners) {
            if (channel != null) {
                List<MessageListener> registered = listeners.get(channel);
                if (registered != null) {
                    registered.remove(messageListener);
                    if (registered.isEmpty()) listeners.remove(channel);
                }
            } else
                globalListeners.remove(messageListener);
        }
        return SimpleRequestExecutor.run(() -> null, callback, errorCallback);
    }

    @Override
    public MessageId.Parser getMessageIdParser() {
        return getMessageIdParserInstance();
    }

    /** Transient view identity for the chat adapter; persisted IDs only carry
     * the storage namespace so a legacy row cannot address a new PVT row. */
    public static String privateHistoryViewToken(MessageId id) {
        if(!(id instanceof MyMessageId))return null;
        PrivateHistoryScope scope=((MyMessageId)id).scope;
        return scope==null?null:scope.viewToken;
    }

    static class MyMessageId implements MessageId {

        long fileDateId;
        int id;
        final boolean privateHistory;
        final PrivateHistoryScope scope;
        final boolean volatileHistory;

        MyMessageId(long fileDateId, int id) {
            this(fileDateId,id,false,null,false);
        }
        MyMessageId(long fileDateId,int id,PrivateHistoryScope scope) {
            this(fileDateId,id,scope!=null,scope,false);
        }
        static MyMessageId volatileId(long fileDateId,int id,PrivateHistoryScope scope) {
            return new MyMessageId(fileDateId,id,true,scope,true);
        }
        private MyMessageId(long fileDateId,int id,boolean privateHistory,PrivateHistoryScope scope,boolean volatileHistory) {
            this.fileDateId=fileDateId;this.id=id;this.privateHistory=privateHistory;this.scope=scope;
            this.volatileHistory=volatileHistory;
        }

        @Override
        public String toString() {
            return (volatileHistory?"v:":privateHistory?"p:":"") + fileDateId + ":" + id;
        }

        @Override
        public boolean equals(Object obj) {
            if (obj instanceof MyMessageId)
                return fileDateId == ((MyMessageId) obj).fileDateId && id == ((MyMessageId) obj).id
                        && privateHistory==((MyMessageId)obj).privateHistory
                        && volatileHistory==((MyMessageId)obj).volatileHistory;
            return false;
        }

        @Override public int hashCode() {
            int hash=Long.hashCode(fileDateId);
            hash=31*hash+id;
            hash=31*hash+Boolean.hashCode(privateHistory);
            return 31*hash+Boolean.hashCode(volatileHistory);
        }
    }

    static class MyMessageIdParser implements MessageId.Parser {

        @Override
        public MessageId parse(String str) {
            boolean volatileHistory=str.startsWith("v:");
            boolean privateHistory=volatileHistory||str.startsWith("p:");
            int start=privateHistory?2:0;
            int i = str.indexOf(':',start);
            long fileDateId = Long.parseLong(str.substring(start, i));
            long id = Long.parseLong(str.substring(i + 1));
            return new MyMessageId(fileDateId,(int)id,privateHistory,null,volatileHistory);
        }

    }

    /** Resume immediately outside a retained message window, without an
     * offset scan or a gap when previously loaded rows are released. */
    public static MessageListAfterIdentifier historyCursor(MessageId boundary,boolean newer) {
        if(!(boundary instanceof MyMessageId))return null;
        MyMessageId id=(MyMessageId)boundary;
        MyMessageListOlderIdentifier cursor=newer?new MyMessageListNewerIdentifier(id.fileDateId,id.id,0):
                new MyMessageListOlderIdentifier(id.fileDateId,id.id,0);
        cursor.view=searchViewKey(id.scope);
        return cursor;
    }

    static class MyMessageListOlderIdentifier implements MessageListAfterIdentifier {

        long fileDateId;
        int afterId = 1;
        int offset = 0;
        String view;

        MyMessageListOlderIdentifier(long fileDateId, int afterId, int offset) {
            this.fileDateId = fileDateId;
            this.afterId = afterId;
            this.offset = offset;
        }

    }


    static class MyMessageListNewerIdentifier extends MyMessageListOlderIdentifier {
        MyMessageListNewerIdentifier(long fileDateId, int afterId, int offset) {
            super(fileDateId, afterId, offset);
        }
    }

    public static MyMessageIdParser getMessageIdParserInstance() {
        return MESSAGE_ID_PARSER;
    }

}
