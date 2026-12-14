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
    public static final String RETENTION="private_history_retention_days";
    public static final String PROTECTED_PREFIX="private_history_protected_";
    public static final String CHANNEL_RETENTION="channel_history_retention_days";
    public static final String CHANNEL_PROTECTED_PREFIX="channel_history_protected_";
    private PrivateHistoryManager() {}

    public static int retentionDays(Context ctx,boolean channel) {
        if(!channel)return retentionDays(ctx);
        try {
            int days=DefaultPreferences.get(ctx).getInt(CHANNEL_RETENTION,30);
            return validDays(days)?days:30;
        } catch(ClassCastException e) {return 30;}
    }
    public static void setRetentionDays(Context ctx,boolean channel,int days) {
        if(!channel){setRetentionDays(ctx,days);return;}
        if(!validDays(days))throw new IllegalArgumentException("Invalid channel retention");
        DefaultPreferences.get(ctx).edit().putInt(CHANNEL_RETENTION,days).apply();
    }
    public static synchronized Set<String> protectedChannels(Context ctx,UUID server) {
        try {
            return new HashSet<>(DefaultPreferences.get(ctx).getStringSet(CHANNEL_PROTECTED_PREFIX+server,Collections.emptySet()));
        } catch(ClassCastException e) {return new HashSet<>();}
    }
    private static void saveChannelProtections(Context ctx,UUID server,Set<String> channels) {
        SharedPreferences.Editor editor=DefaultPreferences.get(ctx).edit();
        if(channels.isEmpty())editor.remove(CHANNEL_PROTECTED_PREFIX+server);
        else editor.putStringSet(CHANNEL_PROTECTED_PREFIX+server,channels);
        editor.apply();
    }
    public static synchronized void setProtected(Context ctx,Row row,boolean protect) {
        if(!row.channelHistory){setProtected(ctx,row.server,row.owners,protect);return;}
        Set<String> current=protectedChannels(ctx,row.server);
        if(protect?current.addAll(row.owners):current.removeAll(row.owners))
            saveChannelProtections(ctx,row.server,current);
    }
    public static synchronized void reconcileChannels(Context ctx,UUID server,Set<String> channels) {
        try (RestoreSafety.Maintenance lease = RestoreSafety.tryMaintenance(ctx)) {
            if (lease == null) return;
            if (historyInventoryIncomplete(ctx, server)) return;
            Set<String> current=protectedChannels(ctx,server);
            if(current.retainAll(channels))saveChannelProtections(ctx,server,current);
        }
    }

    public static int retentionDays(Context ctx) {
        try {
            int days=DefaultPreferences.get(ctx).getInt(RETENTION,0);
            return validDays(days)?days:0;
        } catch(ClassCastException e) {return 0;}
    }
    private static boolean validDays(int days) {
        return days==0||days==30||days==60||days==90||days==180||days==365;
    }
    public static void setRetentionDays(Context ctx,int days) {
        if(!validDays(days))throw new IllegalArgumentException("Invalid private retention");
        DefaultPreferences.get(ctx).edit().putInt(RETENTION,days).apply();
    }
    public static synchronized Set<String> protectedOwners(Context ctx,UUID server) {
        try {
            return new HashSet<>(DefaultPreferences.get(ctx).getStringSet(PROTECTED_PREFIX+server,Collections.emptySet()));
        } catch(ClassCastException e) {return new HashSet<>();}
    }
    public static synchronized void setProtected(Context ctx,UUID server,Collection<String> owners,boolean protect) {
        Set<String> current=protectedOwners(ctx,server);
        boolean changed=protect?current.addAll(owners):current.removeAll(owners);
        if(changed)saveProtections(ctx,server,current);
    }
    private static void saveProtections(Context ctx,UUID server,Set<String> owners) {
        SharedPreferences.Editor editor=DefaultPreferences.get(ctx).edit();
        if(owners.isEmpty())editor.remove(PROTECTED_PREFIX+server);
        else editor.putStringSet(PROTECTED_PREFIX+server,owners);
        editor.apply();
    }
    public static synchronized void propagateProtection(Context ctx,UUID server,PrivateHistoryScope scope) {
        Set<String> current=protectedOwners(ctx,server);
        if(!Collections.disjoint(current,scope.visibleOwners)&&current.add(scope.owner))
            saveProtections(ctx,server,current);
    }
    public static synchronized void reconcileProtections(Context ctx,UUID server,Set<String> owners) {
        try (RestoreSafety.Maintenance lease = RestoreSafety.tryMaintenance(ctx)) {
            if (lease == null) return;
            if (historyInventoryIncomplete(ctx, server)) return;
            Set<String> current=protectedOwners(ctx,server);
            if(current.retainAll(owners))saveProtections(ctx,server,current);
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
        Map<String,String> parent=new LinkedHashMap<>();
        Map<String,PrivateHistoryScope> scopes=new HashMap<>();
        for(String owner:entries.keySet())parent.put(owner,owner);
        synchronized(archive) {
            for(String owner:entries.keySet())scopes.put(owner,PrivateHistoryRouter.storedScope(archive,owner,now));
            for(String owner:entries.keySet()) {
                PrivateHistoryScope scope=scopes.get(owner);
                for(String related:scope.visibleOwners) {
                    if(owner.equals(related)||!parent.containsKey(related))continue;
                    PrivateHistoryScope other=scopes.get(related);
                    boolean anchor=scope.owner.equals(related)&&related.contains("/account/");
                    if(anchor||other.visibleOwners.contains(owner)) {
                        String left=root(parent,owner),right=root(parent,related);
                        if(!left.equals(right))parent.put(left,right);
                    }
                }
            }
        }
        Map<String,Set<String>> result=new LinkedHashMap<>();
        for(String owner:parent.keySet())
            result.computeIfAbsent(root(parent,owner),k->new LinkedHashSet<>()).add(owner);
        return new ArrayList<>(result.values());
    }
    private static String root(Map<String,String> parent,String owner) {
        String root=owner;
        while(!root.equals(parent.get(root)))root=parent.get(root);
        while(!owner.equals(root)) {
            String next=parent.get(owner);
            parent.put(owner,root);
            owner=next;
        }
        return root;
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
            if(!archive.needsAccountPinInventory())return;
            String namespace=archive.archiveInstance();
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
            archive.maintain(System.currentTimeMillis(),true);
        }
    }

    public static List<Row> list(Context ctx,boolean channel) throws Exception {
        if(!channel)return list(ctx);
        List<Row> result=new ArrayList<>();
        for(Map.Entry<UUID,String> server:servers(ctx).entrySet()) {
            UUID id=server.getKey();
            Map<String,PrivateHistoryEntry> entries=withStorage(ctx,id,storage->storage.listChannelHistories().get());
            if(entries==null) {entries=Collections.emptyMap();reconcileChannels(ctx,id,Collections.emptySet());}
            Set<String> protectedSet=protectedChannels(ctx,id);
            for(PrivateHistoryEntry entry:entries.values())
                result.add(new Row(id,server.getValue(),entry,protectedSet));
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
    public static List<Row> list(Context ctx) throws Exception {
        List<Row> result=new ArrayList<>();
        IdentityArchive archive=IdentityArchive.get(ctx);
        for(Map.Entry<UUID,String> server:servers(ctx).entrySet()) {
            UUID id=server.getKey();
            Map<String,PrivateHistoryEntry> entries=withStorage(ctx,id,storage->storage.listPrivateHistories().get());
            if(entries==null) {reconcile(ctx,id,Collections.emptySet());continue;}
            for(Set<String> owners:groups(ctx,entries))
                result.add(new Row(id,server.getValue(),owners,entries,archive,protectedOwners(ctx,id)));
        }
        return result;
    }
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
        try (RestoreSafety.Maintenance lease = RestoreSafety.tryMaintenance(ctx)) {
            if (lease == null) return 0;
            int days=retentionDays(ctx);
            Integer deleted=withStorage(ctx,server,storage->{
                if(days==0){storage.listPrivateHistories().get();return 0;}
                return storage.deleteInactivePrivateHistories(System.currentTimeMillis()-days*86400000L,
                        ()->protectedOwners(ctx,server),entries->groups(ctx,entries)).get();
            });
            if(deleted==null)reconcile(ctx,server,Collections.emptySet());
            return deleted==null?0:deleted;
        }
    }
    public static int maintainChannels(Context ctx,UUID server) throws Exception {
        try (RestoreSafety.Maintenance lease = RestoreSafety.tryMaintenance(ctx)) {
            if (lease == null) return 0;
            int days=retentionDays(ctx,true);
            Integer deleted=withStorage(ctx,server,storage->{
                if(days==0){storage.listChannelHistories().get();return 0;}
                // The deletion path already inventories and reconciles protected channels.
                return storage.deleteChannelHistories(Collections.emptySet(),
                        System.currentTimeMillis()-days*86400000L,()->protectedChannels(ctx,server)).get();
            });
            if(deleted==null)reconcileChannels(ctx,server,Collections.emptySet());
            return deleted==null?0:deleted;
        }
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
                return storage.maintainHistories(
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
    public static void clearServerHistories(Context ctx,UUID server) throws Exception {
        Integer result=withStorage(ctx,server,storage->{
            // clearHistories reconciles both inventories, even when empty.
            storage.clearHistories().get();storage.pruneEmptyDailyFiles().get();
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
