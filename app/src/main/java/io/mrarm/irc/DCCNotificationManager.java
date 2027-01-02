package io.mrarm.irc;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import androidx.core.app.NotificationCompat;

import java.util.HashMap;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.Map;

import io.mrarm.chatlib.irc.dcc.DCCClient;
import io.mrarm.chatlib.irc.dcc.DCCServer;
import io.mrarm.chatlib.irc.dcc.DCCServerManager;
import io.mrarm.irc.util.FormatUtils;

public class DCCNotificationManager implements DCCServerManager.UploadListener,
        DCCManager.DownloadListener {

    private static final String NOTIFICATION_CHANNEL = "DCCTransfers";
    public static final String NOTIFICATION_GROUP_DCC = "dcc";

    public static final int DCC_SUMMARY_NOTIFICATION_ID = 102;
    public static final int DCC_NOTIFICATION_ID_START = 30000000;
    public static final int DCC_SECOND_INTENT_ID_START = 40000000;

    private final Context mContext;
    private final NotificationManager mNotificationManager;
    private int mNextNotificationId = DCC_NOTIFICATION_ID_START;
    // Only notification identifiers are owned here; transfer state belongs to DCCManager.
    private final Map<Object,Integer> mNotificationIds=new HashMap<>();
    private final Map<Integer,Object> mDisplayedNotificationIds=new HashMap<>();
    private final AtomicBoolean refreshQueued=new AtomicBoolean();
    private final Runnable mNotificationUpdateRunnable=()->refresh(false);
    private PendingIntent mOpenTransfersIntent;
    private boolean mSummaryUpdateQueued;

    private final Handler mHandler = new Handler(Looper.getMainLooper());

    public DCCNotificationManager(Context context) {
        mContext = context.getApplicationContext();
        mNotificationManager = (NotificationManager)
                mContext.getSystemService(Context.NOTIFICATION_SERVICE);
    }

    @Override public void onUploadCreated(DCCServerManager.UploadEntry entry){requestRefresh();}
    @Override public void onUploadDestroyed(DCCServerManager.UploadEntry entry){requestRefresh();}
    @Override public void onSessionCreated(DCCServer server,DCCServer.UploadSession session){requestRefresh();}
    @Override public void onSessionDestroyed(DCCServer server,DCCServer.UploadSession session){requestRefresh();}
    @Override public void onDownloadCreated(DCCManager.DownloadInfo download){requestRefresh();}
    @Override public void onDownloadDestroyed(DCCManager.DownloadInfo download){requestRefresh();}
    @Override public void onDownloadUpdated(DCCManager.DownloadInfo download){requestRefresh();}

    private void requestRefresh(){
        if(refreshQueued.compareAndSet(false,true))
            mHandler.post(()->{refreshQueued.set(false);refresh(true);});
    }

    private void refresh(boolean changed){
        List<Object> rows=DCCManager.getInstance(mContext).transferRows();
        Set<Object> live=new HashSet<>(rows);
        java.util.Iterator<Map.Entry<Object,Integer>> old=mNotificationIds.entrySet().iterator();
        while(old.hasNext()){
            Map.Entry<Object,Integer> item=old.next();
            if(!live.contains(item.getKey())){
                cancelNotification(item.getValue());old.remove();
            }
        }
        boolean active=false;
        for(Object row:rows){
            int id=mNotificationIds.computeIfAbsent(row,key->mNextNotificationId++);
            boolean progressing=row instanceof DCCServer.UploadSession||
                    row instanceof DCCManager.DownloadInfo&&!((DCCManager.DownloadInfo)row).isPending();
            active|=progressing;
            if(!changed&&!progressing&&mDisplayedNotificationIds.containsKey(id))continue;
            if(row instanceof DCCServer.UploadSession)
                createUploadNotification((DCCServer.UploadSession)row,id);
            else if(row instanceof DCCManager.DownloadInfo)
                createDownloadNotification((DCCManager.DownloadInfo)row,id);
            else createUploadNotification((DCCServerManager.UploadEntry)row,id);
        }
        mHandler.removeCallbacks(mNotificationUpdateRunnable);
        if(active)mHandler.postDelayed(mNotificationUpdateRunnable,500L);
    }

    private PendingIntent getOpenTransfersIntent() {
        if (mOpenTransfersIntent == null) {
            Intent intent = new Intent(mContext, DCCActivity.class);
            mOpenTransfersIntent = PendingIntent.getActivity(mContext, DCC_SUMMARY_NOTIFICATION_ID,
                    intent, PendingIntent.FLAG_IMMUTABLE);
        }
        return mOpenTransfersIntent;
    }

    private NotificationCompat.Action createCancelAction(int notId) {
        return new NotificationCompat.Action.Builder(R.drawable.ic_close,
                mContext.getString(R.string.action_cancel),
                PendingIntent.getBroadcast(mContext, notId,
                        ActionReceiver.getCancelIntent(mContext, notId),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                .build();
    }

    private void createNotificationChannel() {
        NotificationChannel channel = new NotificationChannel(NOTIFICATION_CHANNEL,
                mContext.getString(R.string.notification_channel_dcc),
                NotificationManager.IMPORTANCE_DEFAULT);
        channel.setShowBadge(false);
        mNotificationManager.createNotificationChannel(channel);
    }

    private void createSummaryNotification() {
        if (mDisplayedNotificationIds.isEmpty()) {
            mNotificationManager.cancel(DCC_SUMMARY_NOTIFICATION_ID);
            return;
        }
        NotificationCompat.Builder builder = new NotificationCompat.Builder(mContext,
                NOTIFICATION_CHANNEL)
                .setContentTitle(mContext.getString(R.string.dcc_summary_notification_title))
                .setContentText(mContext.getResources().getQuantityString(
                        R.plurals.dcc_summary_notification_text,
                        mDisplayedNotificationIds.size(), mDisplayedNotificationIds.size()))
                .setContentIntent(getOpenTransfersIntent())
                .setSmallIcon(R.drawable.ic_notification_connected)
                .setGroup(NOTIFICATION_GROUP_DCC)
                .setGroupSummary(true)
                .setOnlyAlertOnce(true);
        io.mrarm.irc.NotificationManager.postNotification(mContext,
                DCC_SUMMARY_NOTIFICATION_ID, builder.build());
    }

    private void requestSummaryUpdate() {
        if (mSummaryUpdateQueued) return;
        mSummaryUpdateQueued = true;
        mHandler.post(() -> {
            mSummaryUpdateQueued = false;
            createSummaryNotification();
        });
    }

    private void publishNotification(int id, Object data, NotificationCompat.Builder builder) {
        if (io.mrarm.irc.NotificationManager.postNotification(mContext, id, builder.build())) {
            if (mDisplayedNotificationIds.put(id, data) == null)
                requestSummaryUpdate();
        } else if (mDisplayedNotificationIds.remove(id) != null) {
            mNotificationManager.cancel(id);
            requestSummaryUpdate();
        }
    }

    private void cancelNotification(Integer notificationId) {
        if (mDisplayedNotificationIds.remove(notificationId) != null) {
            mNotificationManager.cancel(notificationId);
            requestSummaryUpdate();
        }
    }

    private void createUploadNotification(DCCServerManager.UploadEntry uploadEntry,int id) {
        NotificationCompat.Builder builder = transferBuilder(uploadEntry.getFileName(), true)
                .setContentText(mContext.getString(R.string.dcc_active_waiting_for_connection))
                .setOnlyAlertOnce(true).addAction(createCancelAction(id));
        publishNotification(id, uploadEntry, builder);
    }

    private void createUploadNotification(DCCServer.UploadSession uploadSession,int id) {
        DCCServerManager.UploadEntry entry = DCCManager.getInstance(mContext)
                .getUploadEntry(uploadSession.getServer());
        if (entry == null)
            return;
        NotificationCompat.Builder builder = transferBuilder(entry.getFileName(), true)
                .setOnlyAlertOnce(true).addAction(createCancelAction(id));
        setProgress(builder, uploadSession.getAcknowledgedSize(), uploadSession.getTotalSize());
        publishNotification(id, uploadSession, builder);
    }

    private void createDownloadNotification(DCCManager.DownloadInfo download,int id) {
        NotificationCompat.Builder builder = transferBuilder(download.getUnescapedFileName(), false)
                .setOnlyAlertOnce(true);
        DCCClient client = download.getClient();
        if (download.isPending()) {
            builder.setContentText(mContext.getString(R.string.dcc_approve_notification_body,
                    download.getSender(), download.getServerName()));
            builder.addAction(R.drawable.ic_done_white, mContext.getString(R.string.action_accept),
                    PendingIntent.getBroadcast(mContext, id,
                            ActionReceiver.getApproveIntent(mContext, id, true),
                            PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            builder.addAction(R.drawable.ic_close, mContext.getString(R.string.action_reject),
                    PendingIntent.getBroadcast(mContext,
                            DCC_SECOND_INTENT_ID_START - DCC_NOTIFICATION_ID_START + id,
                            ActionReceiver.getApproveIntent(mContext, id, false),
                            PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        } else if (client != null) {
            setProgress(builder, client.getDownloadedSize(), client.getExpectedSize());
            builder.addAction(createCancelAction(id));
        } else {
            builder.setContentText(mContext.getString(R.string.dcc_active_waiting_for_connection))
                    .setProgress(0, 0, true)
                    .addAction(createCancelAction(id));
        }
        publishNotification(id, download, builder);
    }

    private NotificationCompat.Builder transferBuilder(String title, boolean upload) {
        createNotificationChannel();
        return new NotificationCompat.Builder(mContext, NOTIFICATION_CHANNEL)
                .setContentTitle(title).setContentIntent(getOpenTransfersIntent())
                .setSmallIcon(upload ? R.drawable.ic_notification_upload : R.drawable.ic_notification_download)
                .setOngoing(true).setGroup(NOTIFICATION_GROUP_DCC);
    }

    private static void setProgress(NotificationCompat.Builder builder, long transferred, long total) {
        int progress = io.mrarm.chatlib.irc.dcc.DCCUtils.progress(transferred, total);
        int unit = FormatUtils.getByteFormatUnit(Math.max(0, total));
        builder.setProgress(io.mrarm.chatlib.irc.dcc.DCCUtils.PROGRESS_MAX,
                Math.max(0, progress), progress < 0)
                .setContentText(FormatUtils.formatByteSize(transferred, unit) + "/"
                        + FormatUtils.formatByteSize(total, unit));
    }

    private boolean isCurrentNotification(int id,Object data){
        Integer current=mNotificationIds.get(data);
        return current!=null&&current==id&&DCCManager.getInstance(mContext).transferRows().contains(data);
    }

    public static class ActionReceiver extends BroadcastReceiver {

        private static final String ARG_NOT_ID = "not_id";
        private static final String ARG_TYPE = "type";

        private static final String TYPE_CANCEL = "cancel";
        private static final String TYPE_APPROVE = "approve";
        private static final String TYPE_REJECT = "reject";

        public static Intent getCancelIntent(Context context, int notificationId) {
            Intent intent = new Intent(context, ActionReceiver.class);
            intent.putExtra(ARG_NOT_ID, notificationId);
            intent.putExtra(ARG_TYPE, TYPE_CANCEL);
            return intent;
        }

        public static Intent getApproveIntent(Context context, int notificationId,
                                              boolean approve) {
            Intent intent = new Intent(context, ActionReceiver.class);
            intent.putExtra(ARG_NOT_ID, notificationId);
            intent.putExtra(ARG_TYPE, approve ? TYPE_APPROVE : TYPE_REJECT);
            return intent;
        }

        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String type = intent.getStringExtra(ARG_TYPE);
            if (!TYPE_CANCEL.equals(type) && !TYPE_APPROVE.equals(type) && !TYPE_REJECT.equals(type))
                return;

            DCCManager dccManager = DCCManager.getInstance(context);
            DCCNotificationManager manager = dccManager.getNotificationManager();
            int notId = intent.getIntExtra(ARG_NOT_ID, -1);
            Object notData = manager.mDisplayedNotificationIds.get(notId);
            if (notData == null || !manager.isCurrentNotification(notId, notData))
                return;

            if (type.equals(TYPE_APPROVE) && notData instanceof DCCManager.DownloadInfo) {
                if (!((DCCManager.DownloadInfo) notData).isPending()) return;
                if (dccManager.needsAskSystemDownloadsPermission())
                    context.startActivity(new Intent(context, DCCActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                else
                    ((DCCManager.DownloadInfo) notData).approve();
            } else if (type.equals(TYPE_REJECT) && notData instanceof DCCManager.DownloadInfo) {
                ((DCCManager.DownloadInfo) notData).reject();
            } else if (type.equals(TYPE_CANCEL)) {
                if (notData instanceof DCCManager.DownloadInfo)
                    ((DCCManager.DownloadInfo) notData).cancel();
                else if (notData instanceof DCCServer.UploadSession) {
                    DCCServerManager.UploadEntry entry = dccManager.getUploadEntry(
                            ((DCCServer.UploadSession) notData).getServer());
                    if (entry != null) dccManager.getServer().cancelUpload(entry);
                }
                else if (notData instanceof DCCServerManager.UploadEntry)
                    dccManager.getServer().cancelUpload((DCCServerManager.UploadEntry) notData);
            }
        }

    }

}
