package io.mrarm.irc.identity;

import android.content.Context;
import android.content.SharedPreferences;
import io.mrarm.chatlib.android.storage.PrivateHistoryEntry;
import io.mrarm.chatlib.android.storage.PrivateHistoryScope;
import io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.irc.ServerConnectionManager;
import io.mrarm.irc.config.ServerConfigData;
import io.mrarm.irc.config.ServerConfigManager;
import io.mrarm.irc.config.RestoreSafety;
import io.mrarm.irc.util.DefaultPreferences;
import java.io.File;
import java.util.*;

/** Worker-only history administration. All changes to a live history use its own
 * storage executor. The archive is the only source of identity relationships. */
public final class PrivateHistoryManager {
    public static final String RETENTION="private_history_message_expiry_days";
    public static final String PROTECTED_PREFIX="private_history_protected_";
    public static final String CHANNEL_RETENTION="channel_history_message_expiry_days";
    public static final String CHANNEL_PROTECTED_PREFIX="channel_history_protected_";
    public static final String PRIVATE_LIMIT_MB="private_history_limit_mb";
    public static final String CHANNEL_LIMIT_MB="channel_history_limit_mb";
    private PrivateHistoryManager() {}

    public static int sizeLimitMb(Context ctx,boolean channel) {
        try {
            int value=DefaultPreferences.get(ctx).getInt(channel?CHANNEL_LIMIT_MB:PRIVATE_LIMIT_MB,0);
            return value>=0&&value<=1048576?value:0;
        } catch(ClassCastException e) {return 0;}
    }
    public static void setSizeLimitMb(Context ctx,boolean channel,int value) {
        if(value<0||value>1048576)throw new IllegalArgumentException("Invalid history size limit");
        DefaultPreferences.get(ctx).edit().putInt(channel?CHANNEL_LIMIT_MB:PRIVATE_LIMIT_MB,value).apply();
    }

    public static int retentionDays(Context ctx,boolean channel) {
        int fallback=0;
        try {
            int days=DefaultPreferences.get(ctx).getInt(channel?CHANNEL_RETENTION:RETENTION,fallback);
            return validDays(days)?days:fallback;
        } catch(ClassCastException e) {return fallback;}
    }
    public static void setRetentionDays(Context ctx,boolean channel,int days) {
        if(!validDays(days))throw new IllegalArgumentException("Invalid history retention");
        DefaultPreferences.get(ctx).edit().putInt(channel?CHANNEL_RETENTION:RETENTION,days).apply();
    }
    public static synchronized Set<String> protectedChannels(Context ctx,UUID server) {
        return protections(ctx,CHANNEL_PROTECTED_PREFIX+server);
    }

    private static Set<String> protections(Context ctx,String key) {
        try {
            return new HashSet<>(DefaultPreferences.get(ctx).getStringSet(key,Collections.emptySet()));
        } catch(ClassCastException e) {return new HashSet<>();}
    }
    public static synchronized void setProtected(Context ctx,Row row,boolean protect) {
        setProtected(ctx,(row.channelHistory?CHANNEL_PROTECTED_PREFIX:PROTECTED_PREFIX)+row.server,row.owners,protect);
    }
    public static synchronized void reconcileChannels(Context ctx,UUID server,Set<String> channels) {
        reconcileProtectionSet(ctx,server,CHANNEL_PROTECTED_PREFIX,channels);
    }

    public static int retentionDays(Context ctx) {return retentionDays(ctx,false);}
    private static boolean validDays(int days) {
        return days>=0&&days<=36500;
    }
    public static void setRetentionDays(Context ctx,int days) {setRetentionDays(ctx,false,days);}
    public static synchronized Set<String> protectedOwners(Context ctx,UUID server) {
        return protections(ctx,PROTECTED_PREFIX+server);
    }
    public static synchronized void setProtected(Context ctx,UUID server,Collection<String> owners,boolean protect) {
        setProtected(ctx,PROTECTED_PREFIX+server,owners,protect);
    }
    private static void setProtected(Context ctx,String key,Collection<String> owners,boolean protect) {
        Set<String> current=protections(ctx,key);
        if(protect?current.addAll(owners):current.removeAll(owners))saveProtections(ctx,key,current);
    }

    private static void saveProtections(Context ctx,String key,Set<String> owners) {
        SharedPreferences.Editor editor=DefaultPreferences.get(ctx).edit();
        if(owners.isEmpty())editor.remove(key);
        else editor.putStringSet(key,owners);
        editor.apply();
    }
    public static synchronized void propagateProtection(Context ctx,UUID server,PrivateHistoryScope scope) {
        Set<String> current=protectedOwners(ctx,server);
        if(!Collections.disjoint(current,scope.visibleOwners)&&current.add(scope.owner))
            saveProtections(ctx,PROTECTED_PREFIX+server,current);
    }
    public static synchronized void reconcileProtections(Context ctx,UUID server,Set<String> owners) {
        reconcileProtectionSet(ctx,server,PROTECTED_PREFIX,owners);
    }

    private static void reconcileProtectionSet(Context ctx,UUID server,String prefix,Set<String> actual) {
        try (RestoreSafety.Maintenance lease = RestoreSafety.tryMaintenance(ctx)) {
            if (lease == null || historyInventoryIncomplete(ctx, server)) return;
            String key=prefix+server;
            Set<String> current=protections(ctx,key);
            if(current.retainAll(actual))saveProtections(ctx,key,current);
        }
    }

    /**
     * Never treat an incomplete migration or unavailable volume as evidence
     * that protected histories or account anchors no longer exist.
     */
    static boolean historyInventoryIncomplete(Context ctx, UUID server) {
        File external = ctx.getExternalFilesDir(null);
        if (external == null) return true;
        File fallback = new File(ctx.getFilesDir(), "chat-logs");
        if (fallback.equals(new File(external, "chat-logs"))) return false;
        if (!fallback.exists()) return false;
        File[] children = fallback.listFiles();
        if (children == null) return true;
        for (File child : children)
            if (child.getName().equals(server.toString())) return true;
        return false;
    }

    private interface StorageTask<T> { T run(SQLiteMessageStorageApi storage) throws Exception; }
    private static <T> T withStorage(Context ctx,UUID server,StorageTask<T> task) throws Exception {
        if (historyInventoryIncomplete(ctx, server))
            throw new java.io.IOException("Chat log inventory incomplete; maintenance deferred");
        ServerConnectionManager manager=ServerConnectionManager.getInstance(null);
        ServerConnectionInfo connection=manager==null?null:manager.getConnection(server);
        if(connection!=null&&connection.getApiInstance()!=null
                &&connection.getApiInstance().getMessageStorageApi() instanceof SQLiteMessageStorageApi)
            return task.run((SQLiteMessageStorageApi)connection.getApiInstance().getMessageStorageApi());
        File dir=ServerConfigManager.getInstance(ctx).getServerChatLogDir(server);
        if(!dir.isDirectory()) {
            File root=ServerConfigManager.getInstance(ctx).getChatLogDir();
            if(ctx.getExternalFilesDir(null)==null||root.listFiles()==null)
                throw new java.io.IOException("Chat log directory unavailable");
            return null;
        }
        SQLiteMessageStorageApi storage=new SQLiteMessageStorageApi(dir);
        storage.setPrivateHistoryListeners(null,owners->reconcile(ctx,server,owners));
        storage.setChannelInventoryListener(channels->reconcileChannels(ctx,server,channels));
        try {return task.run(storage);} finally {storage.dispose();}
    }
    public static void reconcile(Context ctx,UUID server,Set<String> owners) {
        try (RestoreSafety.Maintenance lease = RestoreSafety.tryMaintenance(ctx)) {
            if (lease == null) return;
            if (historyInventoryIncomplete(ctx, server)) return;
            IdentityArchive.get(ctx).reconcilePrivateOwners(server.toString(),owners);
            reconcileProtections(ctx,server,owners);
        }
    }

    /** Mutual authorization for node groups; an account anchor is an exact owner.
     * Ambiguous/unrelated histories remain separate and are never deleted together. */
    public static List<Set<String>> groups(Context ctx,Map<String,PrivateHistoryEntry> entries) {
        return groups(IdentityArchive.get(ctx),entries,System.currentTimeMillis());
    }
    static List<Set<String>> groups(IdentityArchive archive,Map<String,PrivateHistoryEntry> entries,long now) {
        Set<String> remaining=new LinkedHashSet<>(entries.keySet());
        List<Set<String>> result=new ArrayList<>();
        synchronized(archive){
            while(!remaining.isEmpty()){
                String owner=remaining.iterator().next();
                Set<String> group=new LinkedHashSet<>(PrivateHistoryRouter.storedScope(archive,owner,now).visibleOwners);
                group.retainAll(remaining);group.add(owner);
                remaining.removeAll(group);result.add(group);
            }
        }
        return result;
    }

    public static final class Row {
        public final UUID server;
        public final String serverName,nick,account;
        public final Set<String> owners,aliases;
        public final long lastMessage,count,bytes;
        public final boolean protectedHistory,channelHistory;
        Row(UUID server,String serverName,Set<String> owners,Map<String,PrivateHistoryEntry> entries,
            IdentityArchive archive,Set<String> protectedOwners) {
            this.server=server;this.serverName=serverName;this.owners=Collections.unmodifiableSet(new TreeSet<>(owners));
            channelHistory=false;
            long last=0,messages=0,size=0;String name="",acct="";
            Set<String> names=new LinkedHashSet<>();
            String instance=archive.archiveInstance();
            for(String owner:owners) {
                PrivateHistoryEntry entry=entries.get(owner);
                names.addAll(entry.aliases);
                if(entry.lastMessage>=last&&!entry.nick.isEmpty())name=entry.nick;
                last=Math.max(last,entry.lastMessage);messages+=entry.messages;size+=entry.bytes;
                if(instance==null||!owner.startsWith(instance+"/"))continue;
                try {
                    if(owner.startsWith(instance+"/account/")) {
                        IdentityArchive.AccountAnchor anchor=archive.readAccountAnchor(
                                Long.parseLong(owner.substring((instance+"/account/").length())));
                        if(anchor!=null)acct=anchor.account;
                    } else if(owner.startsWith(instance+"/node/")) {
                        IdentityArchive.Snapshot snap=archive.readIdentity(Long.parseLong(owner.substring((instance+"/node/").length())));
                        if(snap!=null)for(IdentityArchive.Mask mask:snap.masks) {
                            names.add(mask.nick);
                            if(name.isEmpty())name=mask.nick;
                            if(acct.isEmpty()&&IdentityRecognition.authenticated(mask.account))acct=mask.account;
                        }
                    }
                } catch(NumberFormatException ignored) {}
            }
            if(name.isEmpty())name=acct;
            nick=name;account=acct;aliases=Collections.unmodifiableSet(names);
            lastMessage=last;count=messages;bytes=size;
            protectedHistory=!Collections.disjoint(owners,protectedOwners);
        }
        Row(UUID server,String serverName,PrivateHistoryEntry entry,Set<String> protectedChannels) {
            this.server=server;this.serverName=serverName;channelHistory=true;
            owners=Collections.singleton(entry.owner);aliases=entry.aliases;
            nick=entry.nick;account="";lastMessage=entry.lastMessage;count=entry.messages;bytes=entry.bytes;
            protectedHistory=protectedChannels.contains(entry.owner);
        }
        public String key() {return server+"/"+(channelHistory?"channel/":"private/")+String.join("|",owners);}
        public boolean matches(String query) {
            String q=query.toLowerCase(Locale.ROOT);
            if(nick.toLowerCase(Locale.ROOT).contains(q)||account.toLowerCase(Locale.ROOT).contains(q)
                    ||serverName.toLowerCase(Locale.ROOT).contains(q))return true;
            for(String alias:aliases)if(alias.toLowerCase(Locale.ROOT).contains(q))return true;
            return false;
        }
    }

    public static Map<UUID,String> servers(Context ctx) {
        ServerConfigManager manager=ServerConfigManager.getInstance(ctx);
        Map<UUID,String> result=new LinkedHashMap<>();
        for(ServerConfigData server:manager.getServers())result.put(server.uuid,server.name);
        File[] dirs=manager.getChatLogDir().listFiles();
        if(dirs!=null)for(File dir:dirs)if(dir.isDirectory())try {
            UUID id=UUID.fromString(dir.getName());result.putIfAbsent(id,id.toString());
        } catch(IllegalArgumentException ignored) {}
        for(String server:IdentityArchive.get(ctx).privateOwnerServers())try {
            UUID id=UUID.fromString(server);result.putIfAbsent(id,id.toString());
        } catch(IllegalArgumentException ignored) {}
        for(String key:DefaultPreferences.get(ctx).getAll().keySet()) {
            String prefix=key.startsWith(PROTECTED_PREFIX)?PROTECTED_PREFIX:
                    key.startsWith(CHANNEL_PROTECTED_PREFIX)?CHANNEL_PROTECTED_PREFIX:null;
            if(prefix!=null)try {
                UUID id=UUID.fromString(key.substring(prefix.length()));result.putIfAbsent(id,id.toString());
            } catch(IllegalArgumentException ignored) {}
        }
        return result;
    }
    /** Run only on a maintenance worker, never while holding the archive lock.
     * Bootstrap existing account IDs from real daily inventories, including
     * closed/deleted configurations with retained logs. Failed scans retry. */
    public static void initializeAccountPins(Context ctx) throws Exception {
        try (RestoreSafety.Maintenance lease = RestoreSafety.tryMaintenance(ctx)) {
            if (lease == null) return;
            IdentityArchive archive=IdentityArchive.get(ctx);
            if(!archive.needsAccountPinInventory()&&!archive.needsQuotaPinInventory())return;
            String namespace=archive.archiveInstance();
            long generation=IdentityArchive.generation();
            File root=ServerConfigManager.getInstance(ctx).getChatLogDir();
            // An unavailable external volume is not proof that histories are absent.
            if(ctx.getExternalFilesDir(null)==null||root.listFiles()==null)
                throw new java.io.IOException("Chat log directory unavailable");
            File fallback=new File(ctx.getFilesDir(),"chat-logs");
            if(!root.equals(fallback)&&fallback.exists()) {
                File[] remaining=fallback.listFiles();
                if(remaining==null||remaining.length>0)
                    throw new java.io.IOException("Chat log migration incomplete");
            }
            for(UUID server:servers(ctx).keySet()) {
                Map<String,PrivateHistoryEntry> entries=withStorage(ctx,server,s->s.listPrivateHistories().get());
                if(entries==null)reconcile(ctx,server,Collections.emptySet());
            }
            archive.finishAccountPinInventory(namespace);
            archive.finishQuotaPinInventory(namespace,generation);
            archive.maintain(System.currentTimeMillis(),false);
        }
    }

    /** Complete on-device PVT owner inventory for offline archive replacement. */
    public static Set<String> importOwnerInventory(Context ctx) throws Exception {
        File root=ServerConfigManager.getInstance(ctx).getChatLogDir();
        if(!root.isDirectory()||root.listFiles()==null)
            throw new java.io.IOException("Private history directory unavailable");
        File fallback=new File(ctx.getFilesDir(),"chat-logs");
        if(!fallback.getCanonicalFile().equals(root.getCanonicalFile())&&fallback.exists()) {
            File[] legacy=fallback.listFiles();
            if(legacy==null||legacy.length>0)
                throw new java.io.IOException("Legacy private history inventory is incomplete");
        }
        Set<String> owners=new HashSet<>();
        for(Row row:list(ctx,false))owners.addAll(row.owners);
        return owners;
    }

    public static List<Row> list(Context ctx,boolean channel) throws Exception {
        List<Row> result=new ArrayList<>();
        IdentityArchive archive=channel?null:IdentityArchive.get(ctx);
        for(Map.Entry<UUID,String> server:servers(ctx).entrySet()) {
            UUID id=server.getKey();
            Map<String,PrivateHistoryEntry> entries=withStorage(ctx,id,storage->
                    (channel?storage.listChannelHistories():storage.listPrivateHistories()).get());
            if(entries==null) {
                if(channel)reconcileChannels(ctx,id,Collections.emptySet());
                else reconcile(ctx,id,Collections.emptySet());
                continue;
            }
            if(channel) {
                Set<String> protectedSet=protectedChannels(ctx,id);
                for(PrivateHistoryEntry entry:entries.values())
                    result.add(new Row(id,server.getValue(),entry,protectedSet));
            } else {
                Set<String> protectedSet=protectedOwners(ctx,id);
                for(Set<String> owners:groups(archive,entries,System.currentTimeMillis()))
                    result.add(new Row(id,server.getValue(),owners,entries,archive,protectedSet));
            }
        }
        return result;
    }
    public static Row currentChannel(Context ctx,ServerConnectionInfo connection,String channel) throws Exception {
        if(connection==null||connection.getApiInstance()==null
                ||!(connection.getApiInstance().getMessageStorageApi() instanceof SQLiteMessageStorageApi))return null;
        SQLiteMessageStorageApi storage=(SQLiteMessageStorageApi)connection.getApiInstance().getMessageStorageApi();
        if(storage.getPrivateHistoryScope(channel).get()!=null)return null;
        Map<String,PrivateHistoryEntry> entries=storage.listChannelHistories().get();
        PrivateHistoryEntry entry=entries.get(io.mrarm.chatlib.android.storage.SQLiteMessageStorageFile.channelHistoryKey(channel));
        UUID server=connection.getUUID();
        return entry==null?null:new Row(server,servers(ctx).getOrDefault(server,server.toString()),entry,protectedChannels(ctx,server));
    }
    public static List<Row> list(Context ctx) throws Exception {return list(ctx,false);}
    public static Row current(Context ctx,ServerConnectionInfo connection,String nick) throws Exception {
        if(connection==null||connection.getApiInstance()==null
                ||!(connection.getApiInstance().getMessageStorageApi() instanceof SQLiteMessageStorageApi))return null;
        SQLiteMessageStorageApi storage=(SQLiteMessageStorageApi)connection.getApiInstance().getMessageStorageApi();
        PrivateHistoryScope scope=storage.getPrivateHistoryScope(nick).get();
        if(scope==null)return null;
        Map<String,PrivateHistoryEntry> entries=storage.listPrivateHistories().get();
        Set<String> owners=new LinkedHashSet<>(scope.visibleOwners);owners.retainAll(entries.keySet());
        // A direct deletion never reaches outside the currently authorized view.
        if(owners.isEmpty())return null;
        UUID server=connection.getUUID();
        String serverName=servers(ctx).getOrDefault(server,server.toString());
        return new Row(server,serverName,owners,entries,IdentityArchive.get(ctx),protectedOwners(ctx,server));
    }
    public static int delete(Context ctx,Collection<Row> rows) throws Exception {
        Map<UUID,Set<String>> selected=new LinkedHashMap<>();
        Map<UUID,Set<String>> channels=new LinkedHashMap<>();
        for(Row row:rows)(row.channelHistory?channels:selected).computeIfAbsent(row.server,k->new HashSet<>()).addAll(row.owners);
        int deleted=0;
        for(Map.Entry<UUID,Set<String>> server:channels.entrySet()) {
            UUID id=server.getKey();
            Integer count=withStorage(ctx,id,storage->{
                return storage.deleteChannelHistories(server.getValue(),0,Collections::emptySet).get();
            });
            if(count!=null)deleted+=count;
        }
        for(Map.Entry<UUID,Set<String>> server:selected.entrySet()) {
            Integer count=withStorage(ctx,server.getKey(),s->s.deletePrivateHistories(server.getValue(),0,Collections.emptySet()).get());
            if(count!=null)deleted+=count;
        }
        return deleted;
    }
    public static int maintain(Context ctx,UUID server) throws Exception {
        return maintain(ctx,server,false);
    }

    private static int maintain(Context ctx,UUID server,boolean channel) throws Exception {
        try (RestoreSafety.Maintenance lease = RestoreSafety.tryMaintenance(ctx)) {
            if (lease == null) return 0;
            int days=retentionDays(ctx,channel);
            Integer deleted=withStorage(ctx,server,storage->{
                if(days==0) {
                    (channel?storage.listChannelHistories():storage.listPrivateHistories()).get();
                    return 0;
                }
                long cutoff=System.currentTimeMillis()-days*86400000L;
                return storage.expireHistoryMessages(channel?cutoff:0,channel?0:cutoff,
                        ()->protectedChannels(ctx,server),()->protectedOwners(ctx,server),
                        entries->groups(ctx,entries)).get();
            });
            if(deleted==null) {
                if(channel)reconcileChannels(ctx,server,Collections.emptySet());
                else reconcile(ctx,server,Collections.emptySet());
            }
            return deleted==null?0:deleted;
        }
    }
    public static int maintainChannels(Context ctx,UUID server) throws Exception {
        return maintain(ctx,server,true);
    }
    public static int cleanAll(Context ctx) throws Exception {return cleanAll(ctx,false);}
    public static int cleanAll(Context ctx,boolean channel) throws Exception {
        int count=0;
        for(UUID server:servers(ctx).keySet())count+=channel?maintainChannels(ctx,server):maintain(ctx,server);
        return count;
    }

    public static long occupiedBytes(Context ctx,UUID server) throws Exception {
        Long size=withStorage(ctx,server,storage->storage.occupiedBytes().get());
        return size==null?0:size;
    }

    public static List<SQLiteMessageStorageApi.QuotaSegment> quotaSegments(Context ctx,UUID server) throws Exception {
        List<SQLiteMessageStorageApi.QuotaSegment> segments=withStorage(ctx,server,
                storage->storage.listQuotaSegments(()->protectedChannels(ctx,server),
                        ()->protectedOwners(ctx,server),entries->groups(ctx,entries)).get());
        if(segments==null) {
            reconcile(ctx,server,Collections.emptySet());reconcileChannels(ctx,server,Collections.emptySet());
            return Collections.emptyList();
        }
        return segments;
    }
    public static int deleteQuotaSegments(Context ctx,UUID server,List<SQLiteMessageStorageApi.QuotaSegment> segments) throws Exception {
        try (RestoreSafety.Maintenance lease = RestoreSafety.tryMaintenance(ctx)) {
            if (lease == null) return 0;
            Integer result=withStorage(ctx,server,storage->storage.deleteQuotaSegments(segments,
                    ()->protectedChannels(ctx,server),()->protectedOwners(ctx,server),entries->groups(ctx,entries)).get());
            return result==null?0:result;
        }
    }
    public static void maintainAllHistories(Context ctx,UUID server) throws Exception {
        try (RestoreSafety.Maintenance lease = RestoreSafety.tryMaintenance(ctx)) {
            if (lease == null) return;
            Integer result=withStorage(ctx,server,storage->{
                long now=System.currentTimeMillis();
                int privateDays=retentionDays(ctx),channelDays=retentionDays(ctx,true);
                return storage.expireHistoryMessages(
                        channelDays==0?0:now-channelDays*86400000L,
                        privateDays==0?0:now-privateDays*86400000L,
                        ()->protectedChannels(ctx,server),()->protectedOwners(ctx,server),
                        entries->groups(ctx,entries)).get();
            });
            if(result==null) {
                reconcile(ctx,server,Collections.emptySet());
                reconcileChannels(ctx,server,Collections.emptySet());
            }
        }
    }

    public static void enforceSizeLimits(Context ctx,UUID server) throws Exception {
        long channel=(long)sizeLimitMb(ctx,true)*1024*1024;
        long privateLimit=(long)sizeLimitMb(ctx,false)*1024*1024;
        if(channel==0&&privateLimit==0)return;
        withStorage(ctx,server,storage->storage.enforceHistorySizeLimits(channel,privateLimit,
                ()->protectedChannels(ctx,server),()->protectedOwners(ctx,server),
                entries->groups(ctx,entries)).get());
    }
    public static void clearServerHistories(Context ctx,UUID server) throws Exception {
        Integer result=withStorage(ctx,server,storage->{
            // clearHistories reconciles both inventories, even when empty.
            storage.clearHistories().get();
            return 0;
        });
        if(result==null) {
            reconcile(ctx,server,Collections.emptySet());reconcileChannels(ctx,server,Collections.emptySet());
        }
    }
    public static void clearAllHistories(Context ctx) throws Exception {
        for(UUID server:servers(ctx).keySet())clearServerHistories(ctx,server);
    }

}
