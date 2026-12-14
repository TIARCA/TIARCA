package io.mrarm.chatlib.android.storage;

import android.os.Handler;
import android.os.Looper;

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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.concurrent.Future;

public class SQLiteMessageStorageApi implements WritableMessageStorageApi {

    private static final MyMessageIdParser MESSAGE_ID_PARSER = new MyMessageIdParser();

    private static final SimpleDateFormat fileNameFormat = new SimpleDateFormat("'messages-'yyyy-MM-dd'.db'", Locale.getDefault());

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SimpleRequestExecutor executor = new SimpleRequestExecutor();
    private final List<MessageListener> globalListeners = new ArrayList<>();
    private final Map<String, List<MessageListener>> listeners = new HashMap<>();
    final Map<Long, SQLiteMessageStorageFile> files = new HashMap<>();
    private final SortedSet<Long> availableFilesAsc = new TreeSet<>();
    private final SortedSet<Long> availableFilesDesc = new TreeSet<>(Collections.reverseOrder());
    private final File directory;
    // Valid only for this open storage instance, never persisted across restore.
    private long openEpoch;
    private long dailyFileAcquisitions;

    // Count reference acquisitions, not necessarily physical SQLite opens.
    long dailyFileAcquisitions() { synchronized(files) { return dailyFileAcquisitions; } }
    private boolean legacyUpgradeComplete;
    private SQLiteMessageStorageFile currentFile;
    private volatile java.util.function.BiFunction<String,MessageInfo,java.util.function.Supplier<PrivateHistoryScope>> privateRouter;

    private volatile java.util.function.Consumer<PrivateHistoryScope> privateWriteListener;
    private volatile java.util.function.Consumer<java.util.Set<String>> privateInventoryListener;
    private volatile java.util.function.Consumer<java.util.Set<String>> channelInventoryListener;
    public void setChannelInventoryListener(java.util.function.Consumer<java.util.Set<String>> listener) {
        channelInventoryListener=listener;
    }
    public void setPrivateHistoryListeners(java.util.function.Consumer<PrivateHistoryScope> beforeWrite,
            java.util.function.Consumer<java.util.Set<String>> inventory) {
        privateWriteListener=beforeWrite;privateInventoryListener=inventory;
    }

    public void setPrivateHistoryRouter(java.util.function.BiFunction<String,MessageInfo,
            java.util.function.Supplier<PrivateHistoryScope>> router) { privateRouter=router; }

    public void queuePrivateTransition(Runnable task) { executor.queue(task); }

    private java.util.function.Supplier<PrivateHistoryScope> captureHistory(String channel,MessageInfo message) {
        java.util.function.BiFunction<String,MessageInfo,java.util.function.Supplier<PrivateHistoryScope>> router=privateRouter;
        java.util.function.Supplier<PrivateHistoryScope> captured=router==null?null:router.apply(channel,message);
        return captured==null?()->null:captured;
    }

    public SQLiteMessageStorageApi(File directory) {
        this.directory = directory;
        open();
    }

    Handler getHandler() {
        return handler;
    }

    private long getDateIdentifier(Date date) {
        Calendar c = Calendar.getInstance();
        c.setTime(date);
        return c.get(Calendar.DATE) + c.get(Calendar.MONTH) * 32 + c.get(Calendar.YEAR) * 32 * 12;
    }

    private File getFilePathFor(long dateId) {
        Calendar c = Calendar.getInstance();
        c.set((int) (dateId / 32 / 12), (int) ((dateId / 32) % 12), (int) (dateId % 32));
        synchronized(fileNameFormat) { return new File(directory, fileNameFormat.format(c.getTime())); }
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

    private SQLiteMessageStorageFile openFileFor(long dateId, boolean readOnly) {
        synchronized (files) {
            dailyFileAcquisitions++;
            SQLiteMessageStorageFile file = files.get(dateId);
            if (file != null && file.addReference())
                return file;
            if (!readOnly) {
                // A newly discovered daily file is checked before caching
                // completion again. New writes already migrate their own file.
                if(!availableFilesAsc.contains(dateId))legacyUpgradeComplete=false;
                availableFilesAsc.add(dateId);
                availableFilesDesc.add(dateId);
            }
            file = new SQLiteMessageStorageFile(this, dateId, getFilePathFor(dateId), readOnly);
            file.addReference();
            files.put(dateId, file);
            return file;
        }
    }

    private SQLiteMessageStorageFile openFileFor(Date date, boolean readOnly) {
        return openFileFor(getDateIdentifier(date), readOnly);
    }

    public void open() {
        synchronized (files) {
            ++openEpoch;legacyUpgradeComplete=false;
            directory.mkdirs();
            availableFilesAsc.clear();
            availableFilesDesc.clear();
            File[] children=directory.listFiles();
            if(children==null)throw new IllegalStateException("Unreadable chat log directory");
            for (File child : children) {
                if (child.isFile()) {
                    try {
                        long dateId = getDateIdFromFileName(child.getName());
                        availableFilesAsc.add(dateId);
                        availableFilesDesc.add(dateId);
                    } catch (ParseException ignored) {
                    }
                }
            }
        }
    }

    public void close() {
        synchronized (files) {
            ++openEpoch;legacyUpgradeComplete=false;
            for (SQLiteMessageStorageFile file : files.values()) {
                file.close(false);
            }
            files.clear();
        }
    }

    /** Only for a temporary offline inventory/storage session, not a reconnect. */
    public void dispose() { close(); executor.shutdown(); }

    @Override
    public Future<Void> addMessage(String channel, MessageInfo messageInfo, ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        java.util.function.Supplier<PrivateHistoryScope> history=captureHistory(channel,messageInfo);
        return executor.queue(() -> {
            PrivateHistoryScope scope=history.get();
            if(scope!=null&&privateWriteListener!=null
                    &&(messageInfo.getType()==MessageInfo.MessageType.NORMAL
                    ||messageInfo.getType()==MessageInfo.MessageType.NOTICE
                    ||messageInfo.getType()==MessageInfo.MessageType.ME))privateWriteListener.accept(scope);
            Date d = new Date();
            SQLiteMessageStorageFile file = openFileFor(d, false);
            long msgId;
            try { msgId = file.addMessage(channel, messageInfo,scope); }
            finally { file.removeReference(); }
            MessageId mgsIdObj = new MyMessageId(getDateIdentifier(d), (int) msgId,scope);
            if (messageInfo.getOutgoingId() != null) messageInfo.setStorageId(mgsIdObj);
            synchronized (listeners) {
                for (MessageListener listener : globalListeners)
                    listener.onMessage(channel, messageInfo, mgsIdObj);
                if (listeners.containsKey(channel)) {
                    for (MessageListener listener : listeners.get(channel))
                        listener.onMessage(channel, messageInfo, mgsIdObj);
                }
            }
            return null;
        }, callback, errorCallback);
    }

    @Override
    public Future<Boolean> updateOutgoingMessage(String channel, MessageInfo previous, MessageInfo replacement) {
        java.util.function.Supplier<PrivateHistoryScope> history=captureHistory(channel,null);
        return executor.queue(() -> {
            PrivateHistoryScope scope=history.get();
            if (!(previous.getStorageId() instanceof MyMessageId)) return false;
            MyMessageId id = (MyMessageId) previous.getStorageId();
            // The outgoing row has already been assigned. Confirm it in its original
            // physical store even if the peer changed nick or the view has since split.
            if(id.privateHistory) {
                if(id.scope==null)return false;
                scope=id.scope;
            } else if(scope!=null)return false;
            if(!getFilePathFor(id.fileDateId).isFile())return false;
            SQLiteMessageStorageFile file = openFileFor(id.fileDateId, false);
            boolean updated;
            try { updated = file.updateOutgoingMessage(channel, id.id, previous, replacement,scope); }
            finally { file.removeReference(); }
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

    private MessageList getMessagesImpl(String channel, int count, MessageFilterOptions options, MessageListAfterIdentifier after, PrivateHistoryScope scope) {
        MyMessageListOlderIdentifier a = (MyMessageListOlderIdentifier) after;
        boolean isNewer = a instanceof MyMessageListNewerIdentifier;
        MyMessageListOlderIdentifier otherId = null;
        if (a != null) {
            if (isNewer)
                otherId = new MyMessageListOlderIdentifier(a.fileDateId, a.afterId, a.offset);
            else
                otherId = new MyMessageListNewerIdentifier(a.fileDateId, a.afterId, a.offset);
        }
        long fileDateId = (a == null ? getDateIdentifier(new Date()) : a.fileDateId);
        SQLiteMessageStorageFile file = openFileFor(fileDateId, true);
        MessageQueryResult result;
        try {
            result = file.getMessages(channel, (a == null ? -1 : a.afterId),
                    (a == null ? 0 : a.offset), count, isNewer, options,scope);
        } finally { file.removeReference(); }
        List<MessageInfo> ret = new ArrayList<>();
        List<MessageId> retIds = new ArrayList<>();
        if (result != null) {
            int afterId = result.getAfterId();
            if (result.getMessages().size() == count) {
                if (isNewer)
                    return new MessageList(result.getMessages(), result.getMessageIds(), new MyMessageListNewerIdentifier(fileDateId, afterId, 0), otherId);
                else
                    return new MessageList(result.getMessages(), result.getMessageIds(), otherId, afterId == -1 ? null : new MyMessageListOlderIdentifier(fileDateId, afterId, 0));
            }
            ret.addAll(result.getMessages());
            retIds.addAll(result.getMessageIds());
        }

        List<Long> dates;
        synchronized (files) {
            dates = new ArrayList<>(isNewer ? availableFilesAsc.tailSet(fileDateId + 1)
                    : availableFilesDesc.tailSet(fileDateId - 1));
        }
        for (long i : dates) {
            file = openFileFor(i, true);
            try {
                result = file.getMessages(channel, -1, 0, count - ret.size(), isNewer, options,scope);
            } finally { file.removeReference(); }
            if (result != null) {
                if (isNewer) {
                    ret.addAll(result.getMessages());
                    retIds.addAll(result.getMessageIds());
                } else {
                    ret.addAll(0, result.getMessages());
                    retIds.addAll(0, result.getMessageIds());
                }
                int afterId = result.getAfterId();
                if (ret.size() == count) {
                    if (isNewer)
                        return new MessageList(ret, retIds, afterId == -1 ? null : new MyMessageListNewerIdentifier(i, afterId, 0), otherId);
                    else
                        return new MessageList(ret, retIds, otherId, afterId == -1 ? null : new MyMessageListOlderIdentifier(i, afterId, 0));
                }
            }
        }

        if (isNewer)
            return new MessageList(ret, retIds, null, otherId);
        else
            return new MessageList(ret, retIds, otherId, null);
    }

    @Override
    public Future<MessageList> getMessages(String channel, int count, MessageFilterOptions options, MessageListAfterIdentifier after, ResponseCallback<MessageList> callback, ResponseErrorCallback errorCallback) {
        java.util.function.Supplier<PrivateHistoryScope> history=captureHistory(channel,null);
        return executor.queue(() -> {
            PrivateHistoryScope scope=history.get();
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
        java.util.function.Supplier<PrivateHistoryScope> history=captureHistory(s,null);
        return executor.queue(() -> {
            PrivateHistoryScope scope=history.get();
            if (!(messageId instanceof MyMessageId))
                throw new RuntimeException("Invalid message id type");
            MyMessageId m = (MyMessageId) messageId;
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
            if(!getFilePathFor(id.fileDateId).isFile())return null;
            SQLiteMessageStorageFile file=openFileFor(id.fileDateId,true);
            try {
                MessageQueryResult page=file.getMessages(channel,id.id-1,0,1,true,null,scope);
                if(page==null||page.getMessageIds().isEmpty()||!id.equals(page.getMessageIds().get(0)))
                    return null;
                if(!searchViewKey(captureHistory(channel,null).get()).equals(expectedView))
                    throw new IllegalStateException("History view changed");
                return page.getMessages().get(0);
            } finally {file.removeReference();}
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
        java.util.function.Supplier<PrivateHistoryScope> history=captureHistory(channel,null);
        return executor.queue(() -> {
            PrivateHistoryScope scope=history.get();
            if (!(before instanceof MyMessageId) || ircId == null || ircId.isEmpty())
                return null;
            MyMessageId anchor = (MyMessageId) before;
            if(anchor.privateHistory!=(scope!=null))return null;
            List<Long> dates;
            synchronized (files) {
                dates = new ArrayList<>(availableFilesDesc.tailSet(anchor.fileDateId));
            }
            for (long date : dates) {
                SQLiteMessageStorageFile file = openFileFor(date, true);
                try {
                    ReplyOriginal original = file.findReplyOriginal(channel,
                            date == anchor.fileDateId ? anchor.id : -1, ircId, statusMessage,scope);
                    if (original != null)
                        return original;
                } finally {
                    file.removeReference();
                }
            }
            return null;
        }, callback, errorCallback);
    }

    @Override
    public Future<Void> deleteMessages(String channel, List<MessageId> list, ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        List<MessageId> requested = new ArrayList<>(list);
        java.util.function.Supplier<PrivateHistoryScope> history=captureHistory(channel,null);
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
                    if (previousFileId != -1&&getFilePathFor(previousFileId).isFile()) {
                        SQLiteMessageStorageFile file = openFileFor(previousFileId, true);
                        try {file.removeMessageRange(channel, previousFirstRowId, previousLastRowId,scope);}
                        finally {file.removeReference();}
                    }
                    previousFileId = mmid.fileDateId;
                    previousFirstRowId = previousLastRowId = mmid.id;
                }
            }
            if (previousFileId != -1&&getFilePathFor(previousFileId).isFile()) {
                SQLiteMessageStorageFile file = openFileFor(previousFileId, true);
                try {file.removeMessageRange(channel, previousFirstRowId, previousLastRowId,scope);}
                finally {file.removeReference();}
            }
            pruneEmptyDailyFilesNow();
            if(scope==null)channelInventory();else privateInventory();
            notifyHistoriesDeleted();
            return null;
        }, callback, errorCallback);
    }

    private List<Long> existingDailyFiles() {
        synchronized(files) {
            // The global space limiter may have removed old files outside this executor.
            availableFilesAsc.removeIf(id->!getFilePathFor(id).isFile());
            availableFilesDesc.retainAll(availableFilesAsc);
            return new ArrayList<>(availableFilesAsc);
        }
    }

    /** Serialized one-time database upgrade. Also works on disconnected servers. */
    public Future<Integer> resetLegacyHistories(
            ResponseCallback<Integer> callback,ResponseErrorCallback errorCallback) {
        return executor.queue(()->{
            final long epoch;
            synchronized(files) {
                if(legacyUpgradeComplete)return 0;
                epoch=openEpoch;
            }
            int removed=0;
            for(long id:existingDailyFiles()) {
                SQLiteMessageStorageFile file=openFileFor(id,true);
                try {
                    removed+=file.resetLegacyMessageTables();
                    if(!file.hasCurrentSchema())throw new IllegalStateException("Daily history upgrade incomplete");
                } finally {file.removeReference();file.close(true);}
            }
            synchronized(files) {if(openEpoch==epoch)legacyUpgradeComplete=true;}
            return removed;
        },callback,errorCallback);
    }

    private static final class HistoryInventory {
        final Map<String,PrivateHistoryEntry> channels=new HashMap<>();
        final Map<String,PrivateHistoryEntry> owners=new HashMap<>();

        void merge(HistoryInventory day) {
            for(PrivateHistoryEntry entry:day.owners.values())
                owners.merge(entry.owner,entry,PrivateHistoryEntry::combine);
            for(PrivateHistoryEntry entry:day.channels.values())
                channels.merge(entry.owner,entry,PrivateHistoryEntry::combine);
        }
    }

    private HistoryInventory readDayInventory(SQLiteMessageStorageFile file,boolean channels,boolean owners) {
        file.resetLegacyMessageTables();
        HistoryInventory day=new HistoryInventory();
        if(owners)for(PrivateHistoryEntry entry:file.privateHistoryEntries())day.owners.put(entry.owner,entry);
        if(channels)for(PrivateHistoryEntry entry:file.channelHistoryEntries())day.channels.put(entry.owner,entry);
        return day;
    }

    /** Snapshot valid only inside one serialized operation; never cache across writes,
     * reconnect, restore or changing identity relationships. */
    private Map<Long,HistoryInventory> dailyInventory() {
        Map<Long,HistoryInventory> days=new java.util.TreeMap<>();
        for(long id:existingDailyFiles()) {
            SQLiteMessageStorageFile file=openFileFor(id,true);
            try { days.put(id,readDayInventory(file,true,true)); }
            finally { file.removeReference(); }
        }
        return days;
    }

    private HistoryInventory aggregateInventory(Map<Long,HistoryInventory> days) {
        // Do not keep references to a file removed by the prune pass.
        days.keySet().retainAll(existingDailyFiles());
        HistoryInventory result=new HistoryInventory();
        for(HistoryInventory day:days.values())result.merge(day);
        reconcilePrivateInventory(result.owners);
        if(channelInventoryListener!=null)channelInventoryListener.accept(result.channels.keySet());
        return result;
    }

    private void reconcilePrivateInventory(Map<String,PrivateHistoryEntry> owners) {
        if(privateInventoryListener!=null) {
            java.util.Set<String> actualOwners=new java.util.HashSet<>();
            for(PrivateHistoryEntry entry:owners.values())if(entry.messages>0)actualOwners.add(entry.owner);
            privateInventoryListener.accept(actualOwners);
        }
    }

    private HistoryInventory inventory(boolean channels,boolean owners) {
        HistoryInventory result=new HistoryInventory();
        for(long id:existingDailyFiles()) {
            SQLiteMessageStorageFile file=openFileFor(id,true);
            try {
                // Merge directly in one traversal; the maintenance snapshot is
                // only retained by operations that need day-by-day changes.
                file.resetLegacyMessageTables();
                if(owners)for(PrivateHistoryEntry entry:file.privateHistoryEntries())
                    result.owners.merge(entry.owner,entry,PrivateHistoryEntry::combine);
                if(channels)for(PrivateHistoryEntry entry:file.channelHistoryEntries())
                    result.channels.merge(entry.owner,entry,PrivateHistoryEntry::combine);
            } finally {file.removeReference();}
        }
        if(owners)reconcilePrivateInventory(result.owners);
        if(channels&&channelInventoryListener!=null)channelInventoryListener.accept(result.channels.keySet());
        return result;
    }

    private HistoryInventory allInventory() {return inventory(true,true);}
    private Map<String,PrivateHistoryEntry> privateInventory() {return inventory(false,true).owners;}
    private Map<String,PrivateHistoryEntry> channelInventory() {return inventory(true,false).channels;}

    public Future<Map<String,PrivateHistoryEntry>> listChannelHistories() {
        return executor.queue(this::channelInventory,null,null);
    }

    /** All selection and expiry decisions run in the same queue as writes.
     * Presence events are included in size but never reset inactivity. */
    public Future<Integer> deleteChannelHistories(java.util.Set<String> selected,long inactiveBefore,
            java.util.function.Supplier<java.util.Set<String>> protections) {
        java.util.Set<String> requested=new java.util.HashSet<>(selected);
        return executor.queue(()->{
            Map<String,PrivateHistoryEntry> current=channelInventory();
            java.util.Set<String> remove;
            if(inactiveBefore>0)remove=inactiveChannels(current,inactiveBefore,protections.get());
            else {
                remove=new java.util.HashSet<>(requested);
                remove.retainAll(current.keySet());
            }
            return deleteHistoriesNow(remove,java.util.Collections.emptySet());
        },null,null);
    }

    public Future<Map<String,PrivateHistoryEntry>> listPrivateHistories() {
        return executor.queue(this::privateInventory,null,null);
    }

    /** Re-check inactivity in the same queue as incoming and outgoing writes. */
    public Future<PrivateHistoryScope> getPrivateHistoryScope(String channel) {
        java.util.function.Supplier<PrivateHistoryScope> captured=captureHistory(channel,null);
        return executor.queue(captured::get,null,null);
    }

    public Future<Integer> deleteInactivePrivateHistories(long cutoff,
            java.util.function.Supplier<java.util.Set<String>> protections,
            java.util.function.Function<Map<String,PrivateHistoryEntry>,List<java.util.Set<String>>> groups) {
        return executor.queue(()->{
            Map<String,PrivateHistoryEntry> current=privateInventory();
            return deletePrivateOwnersNow(inactivePrivateOwners(current,cutoff,protections.get(),groups));
        },null,null);
    }

    private java.util.Set<String> inactiveChannels(Map<String,PrivateHistoryEntry> current,long cutoff,
            java.util.Set<String> protections) {
        java.util.Set<String> remove=new java.util.HashSet<>();
        if(cutoff>0)for(PrivateHistoryEntry entry:current.values())
            if(entry.lastMessage<cutoff&&!protections.contains(entry.owner))remove.add(entry.owner);
        return remove;
    }

    private java.util.Set<String> inactivePrivateOwners(Map<String,PrivateHistoryEntry> current,long cutoff,
            java.util.Set<String> protections,
            java.util.function.Function<Map<String,PrivateHistoryEntry>,List<java.util.Set<String>>> groups) {
        java.util.Set<String> remove=new java.util.HashSet<>();
        for(java.util.Set<String> group:groups.apply(current)) {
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

    /** One queued operation for daily retention, both inventories and compaction.
     * A zero cutoff disables expiry for that history type, not reconciliation. */
    public Future<Integer> maintainHistories(long channelCutoff,long privateCutoff,
            java.util.function.Supplier<java.util.Set<String>> channelProtections,
            java.util.function.Supplier<java.util.Set<String>> privateProtections,
            java.util.function.Function<Map<String,PrivateHistoryEntry>,List<java.util.Set<String>>> groups) {
        return executor.queue(()->{
            Map<Long,HistoryInventory> days=dailyInventory();
            HistoryInventory current=aggregateInventory(days);
            java.util.Set<String> channels=inactiveChannels(current.channels,channelCutoff,channelProtections.get());
            java.util.Set<String> owners=privateCutoff>0
                    ?inactivePrivateOwners(current.owners,privateCutoff,privateProtections.get(),groups)
                    :Collections.emptySet();
            // The snapshot and all changes are serialized with message writes.
            // Re-read changed days, never re-query unaffected histories.
            for(Map.Entry<Long,HistoryInventory> day:days.entrySet()) {
                if(Collections.disjoint(day.getValue().channels.keySet(),channels)
                        &&Collections.disjoint(day.getValue().owners.keySet(),owners))continue;
                if(!getFilePathFor(day.getKey()).isFile())continue;
                SQLiteMessageStorageFile file=openFileFor(day.getKey(),true);
                try {
                    file.deleteChannelHistories(channels);
                    file.deletePrivateOwners(owners);
                    day.setValue(readDayInventory(file,true,true));
                } finally {file.removeReference();}
            }
            pruneEmptyDailyFilesNow();
            int removed=channels.size()+owners.size();
            if(removed>0) {
                aggregateInventory(days);
                notifyHistoriesDeleted();
            }
            return removed;
        },null,null);
    }

    private int deletePrivateOwnersNow(java.util.Set<String> owners) {
        return deleteHistoriesNow(java.util.Collections.emptySet(),owners);
    }

    private int deleteHistoriesNow(java.util.Set<String> channels,java.util.Set<String> owners) {
        if(channels.isEmpty()&&owners.isEmpty())return 0;
        for(long id:existingDailyFiles()) {
            SQLiteMessageStorageFile file=openFileFor(id,true);
            try {
                file.deleteChannelHistories(channels);
                file.deletePrivateOwners(owners);
            } finally {file.removeReference();}
        }
        pruneEmptyDailyFilesNow();
        allInventory();
        notifyHistoriesDeleted();
        return channels.size()+owners.size();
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

    private java.util.Set<String> protectedPrivateGroups(
            Map<String,PrivateHistoryEntry> owners,java.util.Set<String> protections,
            java.util.function.Function<Map<String,PrivateHistoryEntry>,List<java.util.Set<String>>> groups) {
        java.util.Set<String> keep=new java.util.HashSet<>(protections);
        for(java.util.Set<String> group:groups.apply(owners))
            if(!Collections.disjoint(group,protections))keep.addAll(group);
        return keep;
    }

    public Future<List<QuotaSegment>> listQuotaSegments(
            java.util.function.Supplier<java.util.Set<String>> channelProtections,
            java.util.function.Supplier<java.util.Set<String>> privateProtections,
            java.util.function.Function<Map<String,PrivateHistoryEntry>,List<java.util.Set<String>>> groups) {
        return executor.queue(()->{
            java.util.Set<String> channels=channelProtections.get();
            Map<String,PrivateHistoryEntry> aggregate=new HashMap<>();
            long today=getDateIdentifier(new Date());
            List<QuotaSegment> result=new ArrayList<>();
            // A single traversal also includes today's private rows in the
            // protection grouping, but never offers today's slices for deletion.
            for(long day:existingDailyFiles()) {
                SQLiteMessageStorageFile file=openFileFor(day,true);
                try {
                    file.resetLegacyMessageTables();
                    for(PrivateHistoryEntry entry:file.privateHistoryEntries()) {
                        aggregate.merge(entry.owner,entry,PrivateHistoryEntry::combine);
                        if(day<today)result.add(new QuotaSegment(day,entry,false));
                    }
                    if(day<today)for(PrivateHistoryEntry entry:file.channelHistoryEntries())
                        if(!channels.contains(entry.owner))result.add(new QuotaSegment(day,entry,true));
                } finally {file.removeReference();}
            }
            reconcilePrivateInventory(aggregate);
            java.util.Set<String> owners=protectedPrivateGroups(aggregate,privateProtections.get(),groups);
            result.removeIf(segment->!segment.channel&&owners.contains(segment.owner));
            return result;
        },null,null);
    }

    /** Recheck exact slices and protection on the storage queue. */
    public Future<Integer> deleteQuotaSegments(List<QuotaSegment> selected,
            java.util.function.Supplier<java.util.Set<String>> channelProtections,
            java.util.function.Supplier<java.util.Set<String>> privateProtections,
            java.util.function.Function<Map<String,PrivateHistoryEntry>,List<java.util.Set<String>>> groups) {
        List<QuotaSegment> requested=new ArrayList<>(selected);
        return executor.queue(()->{
            Map<Long,HistoryInventory> snapshot=dailyInventory();
            HistoryInventory current=aggregateInventory(snapshot);
            java.util.Set<String> protectedChannels=channelProtections.get();
            java.util.Set<String> protectedPrivate=protectedPrivateGroups(current.owners,privateProtections.get(),groups);
            long today=getDateIdentifier(new Date());
            Map<Long,List<QuotaSegment>> days=new java.util.TreeMap<>();
            for(QuotaSegment segment:requested)
                if(segment.day<today&&getFilePathFor(segment.day).isFile())
                    days.computeIfAbsent(segment.day,k->new ArrayList<>()).add(segment);
            int count=0;
            java.util.Set<Long> changedDays=new java.util.HashSet<>();
            for(Map.Entry<Long,List<QuotaSegment>> day:days.entrySet()) {
                HistoryInventory actual=snapshot.get(day.getKey());
                if(actual==null||!getFilePathFor(day.getKey()).isFile())continue;
                Map<String,PrivateHistoryEntry> channels=actual.channels,owners=actual.owners;
                    java.util.Set<String> removeChannels=new java.util.HashSet<>(),removePrivate=new java.util.HashSet<>();
                    for(QuotaSegment segment:day.getValue()) {
                        PrivateHistoryEntry entry=(segment.channel?channels:owners).get(segment.owner);
                        if(entry==null||entry.lastMessage!=segment.lastMessage||entry.messages!=segment.messages
                                ||entry.bytes!=segment.bytes)continue;
                        if(segment.channel) {
                            if(!protectedChannels.contains(segment.owner))removeChannels.add(segment.owner);
                        } else if(!protectedPrivate.contains(segment.owner))removePrivate.add(segment.owner);
                    }
                if(removeChannels.isEmpty()&&removePrivate.isEmpty())continue;
                SQLiteMessageStorageFile file=openFileFor(day.getKey(),true);
                try {
                    file.deleteChannelHistories(removeChannels);
                    file.deletePrivateOwners(removePrivate);
                    snapshot.put(day.getKey(),readDayInventory(file,true,true));
                    changedDays.add(day.getKey());
                    count+=removeChannels.size()+removePrivate.size();
                } finally {file.removeReference();}
            }
            if(count>0) {
                // Ordinary daily maintenance handles unrelated empty or fragmented files.
                pruneEmptyDailyFilesNow(changedDays);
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
            HistoryInventory inventory=allInventory();
            return deleteHistoriesNow(inventory.channels.keySet(),inventory.owners.keySet());
        },null,null);
    }

    /** Pages still occupied by SQLite data/indexes, excluding reusable freelist pages. */
    public Future<Long> occupiedBytes() {
        return executor.queue(()->{
            long bytes=0;
            for(long day:existingDailyFiles()) {
                SQLiteMessageStorageFile file=openFileFor(day,true);
                try {bytes+=file.occupiedBytes();}
                finally {file.removeReference();}
            }
            return bytes;
        },null,null);
    }

    public Future<Integer> pruneEmptyDailyFiles() {
        return executor.queue(this::pruneEmptyDailyFilesNow,null,null);
    }

    private int pruneEmptyDailyFilesNow() {
        return pruneEmptyDailyFilesNow(existingDailyFiles());
    }

    private int pruneEmptyDailyFilesNow(java.util.Collection<Long> candidates) {
        long today=getDateIdentifier(new Date());
        int count=0;
        for(long id:candidates) {
            if(!getFilePathFor(id).isFile())continue;
            SQLiteMessageStorageFile file=openFileFor(id,true);
            boolean empty;
            try {
                // Preserve today's message high-water markers, but check
                // fragmentation in every file, including the current day.
                empty=id<today&&file.isEmptyHistoryFile();
                if(!empty)file.compactFreedPages();
            } finally {file.removeReference();file.close(true);}
            if(!empty)continue;
            synchronized(files) {
                if(files.containsKey(id))continue;
                File path=getFilePathFor(id);
                if(android.database.sqlite.SQLiteDatabase.deleteDatabase(path)||!path.exists()) {
                    availableFilesAsc.remove(id);availableFilesDesc.remove(id);count++;
                }
            }
        }
        return count;
    }

    private void notifyHistoriesDeleted() {
        java.util.Set<MessageListener> notify=new java.util.HashSet<>();
        synchronized(listeners) {
            notify.addAll(globalListeners);
            for(List<MessageListener> list:listeners.values())notify.addAll(list);
        }
        for(MessageListener listener:notify)listener.onPrivateHistoriesDeleted();
    }

    public Future<Integer> deletePrivateHistories(java.util.Set<String> selected,long inactiveBefore,
            java.util.Set<String> protectedOwners) {
        java.util.Set<String> requested=new java.util.HashSet<>(selected);
        java.util.Set<String> protectedCopy=new java.util.HashSet<>(protectedOwners);
        return executor.queue(()->{
            Map<String,PrivateHistoryEntry> current=privateInventory();
            java.util.Set<String> remove=new java.util.HashSet<>();
            for(PrivateHistoryEntry entry:current.values()) {
                if(inactiveBefore>0) {
                    if(entry.lastMessage<inactiveBefore&&!protectedCopy.contains(entry.owner))remove.add(entry.owner);
                } else if(requested.contains(entry.owner))remove.add(entry.owner);
            }
            return deletePrivateOwnersNow(remove);
        },null,null);
    }

    public Future<Integer> deletePrivateHistory(String channel) {
        java.util.function.Supplier<PrivateHistoryScope> capture=captureHistory(channel,null);
        return executor.queue(()->{
            PrivateHistoryScope scope=capture.get();
            if(scope==null)return 0;
            java.util.Set<String> remove=new java.util.HashSet<>(scope.visibleOwners);
            remove.retainAll(privateInventory().keySet());
            return deletePrivateOwnersNow(remove);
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

        MyMessageId(long fileDateId, int id) {
            this(fileDateId,id,false,null);
        }
        MyMessageId(long fileDateId,int id,PrivateHistoryScope scope) {
            this(fileDateId,id,scope!=null,scope);
        }
        private MyMessageId(long fileDateId,int id,boolean privateHistory,PrivateHistoryScope scope) {
            this.fileDateId=fileDateId;this.id=id;this.privateHistory=privateHistory;this.scope=scope;
        }

        @Override
        public String toString() {
            return (privateHistory?"p:":"") + fileDateId + ":" + id;
        }

        @Override
        public boolean equals(Object obj) {
            if (obj instanceof MyMessageId)
                return fileDateId == ((MyMessageId) obj).fileDateId && id == ((MyMessageId) obj).id
                        && privateHistory==((MyMessageId)obj).privateHistory;
            return false;
        }
    }

    static class MyMessageIdParser implements MessageId.Parser {

        @Override
        public MessageId parse(String str) {
            boolean privateHistory=str.startsWith("p:");
            int start=privateHistory?2:0;
            int i = str.indexOf(':',start);
            long fileDateId = Long.parseLong(str.substring(start, i));
            long id = Long.parseLong(str.substring(i + 1));
            return new MyMessageId(fileDateId, (int) id,privateHistory,null);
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
