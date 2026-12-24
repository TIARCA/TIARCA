package io.mrarm.irc;

import android.content.Context;
import android.content.DialogInterface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;
import android.text.style.ForegroundColorSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi;
import io.mrarm.chatlib.irc.ServerConnectionApi;
import io.mrarm.irc.config.CommandAliasManager;
import io.mrarm.irc.config.NotificationCountStorage;
import io.mrarm.irc.config.NotificationRuleManager;
import io.mrarm.irc.config.ServerConfigData;
import io.mrarm.irc.config.ServerConfigManager;
import io.mrarm.irc.util.AppExecutors;
import io.mrarm.irc.config.SettingsHelper;
import io.mrarm.irc.dialog.MenuBottomSheetDialog;
import io.mrarm.irc.util.ColoredTextBuilder;
import io.mrarm.irc.util.StubMessageStorageApi;
import io.mrarm.irc.view.SimpleBarChart;

public class StorageSettingsAdapter extends RecyclerView.Adapter {

    public static final int TYPE_SERVER_LOGS_SUMMARY = 0;
    public static final int TYPE_SERVER_LOGS = 1;
    public static final int TYPE_CONFIGURATION_SUMMARY = 2;
    private static final int TYPE_IDENTITY_ARCHIVE = 3;
    private static final int TYPE_PRIVATE_HISTORY = 4;
    private static final int TYPE_CHANNEL_HISTORY = 5;

    private List<ServerLogsEntry> mServerLogEntries = new ArrayList<>();
    private SpaceCalculateTask mAsyncTask = null;
    private long mConfigurationSize = 0L;
    private long mIdentityArchiveBytes = -1L;
    private boolean mServersExpanded;

    public StorageSettingsAdapter(Context context) {
        refreshServerLogs(context);

    }

    public void refreshServerLogs(Context context) {
        mServerLogEntries.clear();
        notifyDataSetChanged();
        mAsyncTask = new SpaceCalculateTask(context, this);
        mAsyncTask.execute();
    }

    private void addEntry(ServerLogsEntry entry) {
        int index = mServerLogEntries.size();
        if (entry.size > 0) {
            int ec = mServerLogEntries.size();
            for (int i = 0; i < ec; i++) {
                if (entry.size > mServerLogEntries.get(i).size) {
                    index = i;
                    break;
                }
            }
        }
        mServerLogEntries.add(index, entry);
        if(mServersExpanded)notifyItemInserted(4 + index);
        notifyItemChanged(3);
    }

    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
        if (viewType == TYPE_SERVER_LOGS_SUMMARY) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.settings_storage_chat_logs_summary, parent, false);
            return new ServerLogsSummaryHolder(view);
        } else if (viewType == TYPE_SERVER_LOGS) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.settings_storage_chat_logs_entry, parent, false);
            return new ServerLogsHolder(view);
        } else if (viewType == TYPE_IDENTITY_ARCHIVE) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.settings_storage_chat_logs_entry, parent, false);
            return new IdentityArchiveHolder(view);
        } else if (viewType == TYPE_PRIVATE_HISTORY || viewType == TYPE_CHANNEL_HISTORY) {
            View view=LayoutInflater.from(parent.getContext()).inflate(R.layout.settings_storage_chat_logs_entry,parent,false);
            return new PrivateHistoryHolder(view,viewType==TYPE_CHANNEL_HISTORY);
        } else if (viewType == TYPE_CONFIGURATION_SUMMARY) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.settings_storage_configuration_summary, parent, false);
            return new ConfigurationSummaryHolder(view);
        }
        return null;
    }

    @Override
    public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
        int type = holder.getItemViewType();
        if (type == TYPE_SERVER_LOGS_SUMMARY) {
            ((ServerLogsSummaryHolder) holder).bind();
        } else if (type == TYPE_SERVER_LOGS) {
            ((ServerLogsHolder) holder).bind(mServerLogEntries.get(position - 4), position - 4);
        } else if (type == TYPE_IDENTITY_ARCHIVE) {
            ((IdentityArchiveHolder) holder).bind();
        } else if (type == TYPE_PRIVATE_HISTORY || type == TYPE_CHANNEL_HISTORY) {
            ((PrivateHistoryHolder)holder).bind();
        } else if (type == TYPE_CONFIGURATION_SUMMARY) {
            ((ConfigurationSummaryHolder) holder).bind();
        }
    }

    @Override
    public int getItemCount() {
        return 5 + (mServersExpanded?mServerLogEntries.size():0);
    }

    @Override
    public int getItemViewType(int position) {
        if (position == 0) return TYPE_IDENTITY_ARCHIVE;
        if (position == 1) return TYPE_PRIVATE_HISTORY;
        if (position == 2) return TYPE_CHANNEL_HISTORY;
        if (position == 3) return TYPE_SERVER_LOGS_SUMMARY;
        int servers=mServersExpanded?mServerLogEntries.size():0;
        if (position >= 4 && position < 4 + servers)
            return TYPE_SERVER_LOGS;
        if (position == 4 + servers)
            return TYPE_CONFIGURATION_SUMMARY;
        return -1;
    }

    public class ServerLogsSummaryHolder extends RecyclerView.ViewHolder {

        private SimpleBarChart mChart;
        private TextView mTotal;
        private android.widget.Button mToggleServers;

        public ServerLogsSummaryHolder(View view) {
            super(view);
            mChart = view.findViewById(R.id.chart);
            mTotal = view.findViewById(R.id.total_value);
            mToggleServers=view.findViewById(R.id.toggle_servers);
            mToggleServers.setOnClickListener(v->{mServersExpanded=!mServersExpanded;notifyDataSetChanged();});
            view.findViewById(R.id.clear_chat_logs).setOnClickListener((View v) -> {
                new AlertDialog.Builder(v.getContext())
                        .setTitle(R.string.pref_storage_clear_all_chat_logs)
                        .setMessage(R.string.pref_storage_clear_all_chat_logs_confirm)
                        .setPositiveButton(R.string.action_delete, (DialogInterface di, int i) -> {
                            new RemoveDataTask(v.getContext(), false, null).execute();
                        })
                        .setNegativeButton(R.string.action_cancel, null)
                        .show();
            });
        }

        public void bind() {
            mToggleServers.setText(mServersExpanded?R.string.storage_hide_servers:R.string.storage_show_servers);
            int count = Math.min(4, mServerLogEntries.size());
            long total = 0;
            if (count > 0) {
                float[] values = new float[count];
                int[] colors = new int[count];
                colors[0] = ContextCompat.getColor(mChart.getContext(), R.color.storageSettingsChartFirst);
                if (count > 1)
                    colors[1] = ContextCompat.getColor(mChart.getContext(), R.color.storageSettingsChartSecond);
                if (count > 2)
                    colors[2] = ContextCompat.getColor(mChart.getContext(), R.color.storageSettingsChartThird);
                if (count > 3)
                    colors[3] = ContextCompat.getColor(mChart.getContext(), R.color.storageSettingsChartOthers);
                for (int i = mServerLogEntries.size() - 1; i >= 0; --i) {
                    long val = mServerLogEntries.get(i).size;
                    total += val;
                    values[Math.min(i, count - 1)] += (float) (val / 1024.0 / 1024.0);
                }
                mChart.setData(values, colors);
                mChart.setVisibility(View.VISIBLE);
                itemView.setPadding(itemView.getPaddingLeft(), itemView.getPaddingTop(), itemView.getPaddingRight(), itemView.getResources().getDimensionPixelSize(R.dimen.storage_chat_logs_summary_padding_bottom));
            } else {
                mChart.setVisibility(View.GONE);
                itemView.setPadding(itemView.getPaddingLeft(), itemView.getPaddingTop(), itemView.getPaddingRight(), itemView.getResources().getDimensionPixelSize(R.dimen.storage_chat_logs_summary_padding_bottom_no_items));
            }
            mTotal.setText(formatFileSize(total));
        }

    }

    private static class ServerLogsEntry {

        String name;
        UUID uuid;
        long size;

        public ServerLogsEntry(String name, UUID uuid, long size) {
            this.name = name;
            this.uuid = uuid;
            this.size = size;
        }

    }

    public class ServerLogsHolder extends RecyclerView.ViewHolder {

        private TextView mText;

        public ServerLogsHolder(View view) {
            super(view);
            mText = view.findViewById(R.id.text);
            view.setOnClickListener((View v) -> showActionsMenu());
            view.setOnLongClickListener((View v) -> {
                showActionsMenu();
                return true;
            });
        }

        private void showActionsMenu() {
            MenuBottomSheetDialog menu = new MenuBottomSheetDialog(itemView.getContext());
            menu.addItem(R.string.pref_storage_clear_server_chat_logs, R.drawable.ic_delete, (MenuBottomSheetDialog.Item it) -> {
                UUID server=(UUID)mText.getTag();
                new AlertDialog.Builder(itemView.getContext()).setTitle(R.string.pref_storage_clear_server_chat_logs)
                        .setMessage(R.string.history_clear_server_confirm)
                        .setPositiveButton(R.string.action_delete,(d,w)->new RemoveDataTask(itemView.getContext(),false,server).execute())
                        .setNegativeButton(R.string.action_cancel,null).show();
                return true;
            });
            menu.show();
        }

        public void bind(ServerLogsEntry entry, int pos) {
            int colorId = R.color.storageSettingsChartOthers;
            if (entry.size > 0L) {
                if (pos == 0)
                    colorId = R.color.storageSettingsChartFirst;
                else if (pos == 1)
                    colorId = R.color.storageSettingsChartSecond;
                else if (pos == 2)
                    colorId = R.color.storageSettingsChartThird;
            }
            ColoredTextBuilder builder = new ColoredTextBuilder();
            builder.append(entry.name, new ForegroundColorSpan(
                    ContextCompat.getColor(mText.getContext(), colorId)));
            builder.append("  ");
            builder.append(formatFileSize(entry.size));
            mText.setText(builder.getSpannable());
            mText.setTag(entry.uuid);
        }

    }

    private static class PrivateHistoryHolder extends RecyclerView.ViewHolder {
        private final TextView text;
        private final boolean channel;
        PrivateHistoryHolder(View view,boolean channel) {
            super(view);text=view.findViewById(R.id.text);this.channel=channel;
            view.setOnClickListener(v->{
                if(channel)io.mrarm.irc.dialog.PrivateHistoryDialogs.showChannelSettings(v.getContext());
                else io.mrarm.irc.dialog.PrivateHistoryDialogs.showSettings(v.getContext());
            });
        }
        void bind() {text.setText(channel?R.string.channel_history_title:R.string.private_history_title);}
    }

    private class IdentityArchiveHolder extends RecyclerView.ViewHolder {
        private final TextView text;
        IdentityArchiveHolder(View view) {
            super(view);
            text = view.findViewById(R.id.text);
            view.setOnClickListener(v -> showArchiveOptions(v.getContext()));
        }

        void bind() {
            String title = text.getContext().getString(R.string.identity_archive_title);
            text.setText(mIdentityArchiveBytes < 0 ? title : title + " · "
                    + android.text.format.Formatter.formatShortFileSize(text.getContext(), mIdentityArchiveBytes));
        }

        private void showArchiveOptions(Context ctx) {
            boolean enabled = io.mrarm.irc.identity.IdentityArchiveSettings.isEnabled(ctx);
            int days = io.mrarm.irc.identity.IdentityArchiveSettings.retentionDays(ctx);
            int limit = io.mrarm.irc.identity.IdentityArchiveSettings.sizeLimitMb(ctx);
            int expiry = io.mrarm.irc.identity.IdentityArchiveSettings.expiryDays(ctx);
            String[] options = {
                    ctx.getString(enabled ? R.string.identity_archive_disable : R.string.identity_archive_enable),
                    ctx.getString(R.string.identity_archive_retention, days),
                    ctx.getString(R.string.identity_archive_clear),
                    ctx.getString(R.string.identity_browser_title),
                    ctx.getString(R.string.identity_archive_export),
                    ctx.getString(R.string.identity_archive_import),
                    ctx.getString(R.string.identity_archive_size_limit,limit==0
                            ?ctx.getString(R.string.private_history_unlimited):limit+" MiB"),
                    ctx.getString(R.string.private_history_period,expiry==0
                            ?ctx.getString(R.string.private_history_unlimited):ctx.getString(R.string.identity_archive_days,expiry))
            };
            new AlertDialog.Builder(ctx)
                    .setTitle(mIdentityArchiveBytes < 0 ? ctx.getString(R.string.identity_archive_title)
                            : ctx.getString(R.string.identity_archive_title) + " · "
                            + android.text.format.Formatter.formatShortFileSize(ctx, mIdentityArchiveBytes))
                    .setItems(options, (dialog, which) -> {
                        if (which == 0) {
                            io.mrarm.irc.identity.IdentityArchiveSettings.setEnabled(ctx, !enabled);
                            showArchiveOptions(ctx);
                        } else if (which == 1) {
                            int[] periods = {7, 14, 30};
                            String[] labels = new String[periods.length];
                            int selected = 2;
                            for (int i = 0; i < periods.length; i++) {
                                labels[i] = ctx.getString(R.string.identity_archive_days, periods[i]);
                                if (periods[i] == days) selected = i;
                            }
                            new AlertDialog.Builder(ctx).setTitle(R.string.identity_archive_retention_title)
                                    .setSingleChoiceItems(labels, selected, (choice, index) -> {
                                        io.mrarm.irc.identity.IdentityArchiveSettings.setRetentionDays(ctx, periods[index]);
                                        choice.dismiss();
                                        runArchiveTask(ctx, false);
                                    })
                                    .setNegativeButton(R.string.action_cancel, null).show();
                        } else if (which == 3) {
                            io.mrarm.irc.dialog.IdentityArchiveBrowser.show(ctx,null,null);
                        } else if (which == 4 || which == 5) {
                            Context activity=ctx;
                            while(activity instanceof android.content.ContextWrapper
                                    && !(activity instanceof IdentityArchiveTransferActivity)) {
                                Context base=((android.content.ContextWrapper)activity).getBaseContext();
                                if(base==activity)break;
                                activity=base;
                            }
                            if(activity instanceof IdentityArchiveTransferActivity) {
                                if(which==4)((IdentityArchiveTransferActivity)activity).exportIdentityArchive();
                                else ((IdentityArchiveTransferActivity)activity).importIdentityArchive();
                            } else {
                                android.widget.Toast.makeText(ctx, which == 4
                                        ? R.string.identity_archive_export_failed
                                        : R.string.identity_archive_import_failed,
                                        android.widget.Toast.LENGTH_LONG).show();
                            }
                        } else if (which == 6) {
                            chooseSizeLimit(ctx,limit);
                        } else if (which == 7) {
                            chooseExpiry(ctx,expiry);
                        } else {
                            io.mrarm.irc.dialog.IdentityArchiveBrowser.confirmReset(ctx,()->refreshServerLogs(ctx));
                        }
                    })
                    .setNegativeButton(R.string.action_cancel, null)
                    .show();
        }

        private void chooseExpiry(Context ctx,int current) {
            android.widget.EditText input=new android.widget.EditText(ctx);
            input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            input.setHint(R.string.history_expiry_days_hint);
            if(current>0)input.setText(Integer.toString(current));
            AlertDialog dialog=new AlertDialog.Builder(ctx).setTitle(R.string.identity_archive_expiry_title)
                    .setView(input).setNegativeButton(R.string.action_cancel,null)
                    .setNeutralButton(R.string.private_history_unlimited,(d,w)->{
                        io.mrarm.irc.identity.IdentityArchiveSettings.setExpiryDays(ctx,0);
                        showArchiveOptions(ctx);
                    }).setPositiveButton(android.R.string.ok,null).create();
            dialog.setOnShowListener(ignored->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                int value;
                try {value=Integer.parseInt(input.getText().toString());}
                catch(NumberFormatException e) {input.setError(ctx.getString(R.string.history_expiry_days_hint));return;}
                if(value<1||value>36500){input.setError(ctx.getString(R.string.history_expiry_days_hint));return;}
                dialog.dismiss();
                new AlertDialog.Builder(ctx).setMessage(ctx.getString(R.string.identity_archive_expiry_confirm,value))
                        .setNegativeButton(R.string.action_cancel,(d,w)->showArchiveOptions(ctx))
                        .setPositiveButton(android.R.string.ok,(d,w)->{
                            io.mrarm.irc.identity.IdentityArchiveSettings.setExpiryDays(ctx,value);
                            runArchiveTask(ctx,false);
                        }).show();
            }));
            dialog.show();
        }

        private void chooseSizeLimit(Context ctx,int current) {
            android.widget.LinearLayout layout=new android.widget.LinearLayout(ctx);
            layout.setOrientation(android.widget.LinearLayout.VERTICAL);
            int padding=(int)(20*ctx.getResources().getDisplayMetrics().density+.5f);
            layout.setPadding(padding,padding,padding,0);
            android.widget.TextView note=new android.widget.TextView(ctx);
            note.setText(R.string.identity_archive_size_limit_note);layout.addView(note);
            android.widget.EditText input=new android.widget.EditText(ctx);
            input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            input.setHint(R.string.history_size_limit_hint);
            if(current>0)input.setText(Integer.toString(current));
            layout.addView(input);
            AlertDialog dialog=new AlertDialog.Builder(ctx).setTitle(R.string.identity_archive_size_limit_title)
                    .setView(layout).setNegativeButton(R.string.action_cancel,null)
                    .setNeutralButton(R.string.private_history_unlimited,(d,w)->{
                        io.mrarm.irc.identity.IdentityArchiveSettings.setSizeLimitMb(ctx,0);
                        showArchiveOptions(ctx);
                    }).setPositiveButton(android.R.string.ok,null).create();
            dialog.setOnShowListener(ignored->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                int value;
                try {value=Integer.parseInt(input.getText().toString());}
                catch(NumberFormatException e) {input.setError(ctx.getString(R.string.history_size_limit_hint));return;}
                if(value<1||value>1048576){input.setError(ctx.getString(R.string.history_size_limit_hint));return;}
                dialog.dismiss();
                new AlertDialog.Builder(ctx).setMessage(R.string.identity_archive_size_limit_confirm)
                        .setNegativeButton(R.string.action_cancel,(d,w)->showArchiveOptions(ctx))
                        .setPositiveButton(android.R.string.ok,(d,w)->{
                            io.mrarm.irc.identity.IdentityArchiveSettings.setSizeLimitMb(ctx,value);
                            runArchiveTask(ctx,false);
                        }).show();
            }));
            dialog.show();
        }

        private void runArchiveTask(Context ctx, boolean clear) {
            AppExecutors.IO.execute(() -> {
                boolean success = true;
                try {
                    if(!clear&&(io.mrarm.irc.identity.IdentityArchiveSettings.sizeLimitMb(ctx)>0
                            ||io.mrarm.irc.identity.IdentityArchiveSettings.expiryDays(ctx)>0))
                        io.mrarm.irc.identity.PrivateHistoryManager.initializeAccountPins(ctx);
                    io.mrarm.irc.identity.IdentityArchive archive =
                            io.mrarm.irc.identity.IdentityArchive.get(ctx);
                    if (clear) success = archive.clear();
                    else archive.maintain(System.currentTimeMillis(), true);
                } catch (Exception e) {
                    success = false;
                }
                final boolean ok = success;
                new Handler(Looper.getMainLooper()).post(() -> {
                    android.widget.Toast.makeText(ctx, ok ? R.string.identity_archive_done :
                            R.string.identity_archive_failed, android.widget.Toast.LENGTH_SHORT).show();
                    refreshServerLogs(ctx);
                });
            });
        }
    }

    public class ConfigurationSummaryHolder extends RecyclerView.ViewHolder {

        private TextView mTotal;

        public ConfigurationSummaryHolder(View view) {
            super(view);
            mTotal = view.findViewById(R.id.total_value);
            view.findViewById(R.id.reset).setOnClickListener((View v) -> {
                new AlertDialog.Builder(v.getContext())
                        .setTitle(R.string.pref_storage_reset_configuration)
                        .setMessage(R.string.pref_storage_reset_configuration_confirm)
                        .setPositiveButton(R.string.action_reset, (DialogInterface di, int i) -> {
                            new RemoveDataTask(v.getContext(), true, null).execute();
                        })
                        .setNegativeButton(R.string.action_cancel, null)
                        .show();
            });
        }

        public void bind() {
            mTotal.setText(formatFileSize(mConfigurationSize));
        }

    }


    private static class SpaceCalculateTask implements Runnable {

        private WeakReference<StorageSettingsAdapter> mAdapter;
        private ServerConfigManager mServerManager;
        private File mDataDir;
        private Context mAppContext;
        private StatFs mStatFs;
        private Handler mMainHandler = new Handler(Looper.getMainLooper());

        public SpaceCalculateTask(Context context, StorageSettingsAdapter adapter) {
            mAppContext = context.getApplicationContext();
            mServerManager = ServerConfigManager.getInstance(context);
            mDataDir = new File(context.getApplicationInfo().dataDir);
            mAdapter = new WeakReference<>(adapter);
        }

        public void execute() {
            AppExecutors.IO.execute(this);
        }

        @Override
        public void run() {
            long identityBytes = io.mrarm.irc.identity.IdentityArchive.diskBytes(mAppContext);
            mMainHandler.post(() -> {
                StorageSettingsAdapter adapter = mAdapter.get();
                if (adapter == null || adapter.mAsyncTask != this) return;
                adapter.mIdentityArchiveBytes = identityBytes;
                adapter.notifyItemChanged(0);
            });
            long dataBlockSize = getBlockSize(mDataDir);
            long dataSize = 0L;
            File[] dataFiles = mDataDir.listFiles();
            if (dataFiles != null) {
                for (File file : dataFiles) {
                    if (file.getName().equals("cache") || file.getName().equals("lib"))
                        continue;
                    dataSize += calculateDirectorySize(file, dataBlockSize);
                }
            }
            publish(dataSize);
            List<File> processedDirs = new ArrayList<>();
            for (ServerConfigData data : mServerManager.getServers()) {
                if (mAdapter.get() == null)
                    return;
                File file = mServerManager.getServerChatLogDir(data.uuid);
                processedDirs.add(file);
                if (!file.exists())
                    continue;
                long size = calculateDirectorySize(file, getBlockSize(file));
                if (size == 0L)
                    continue;
                publish(new ServerLogsEntry(data.name, data.uuid, size));
            }
            File[] files = mServerManager.getChatLogDir().listFiles();
            if (files != null) {
                for (File file : files) {
                    if (processedDirs.contains(file))
                        continue;
                    long size = calculateDirectorySize(file, getBlockSize(file));
                    if (size == 0L)
                        continue;
                    UUID uuid = null;
                    try {
                        uuid = UUID.fromString(file.getName());
                    } catch (IllegalArgumentException ignored) {
                    }
                    publish(new ServerLogsEntry(file.getName(), uuid, size));
                }
            }
            mMainHandler.post(() -> {
                StorageSettingsAdapter adapter = mAdapter.get();
                if (adapter != null && adapter.mAsyncTask == this)
                    adapter.mAsyncTask = null;
            });
        }

        private long getBlockSize(File file) {
            if (mStatFs != null)
                mStatFs.restat(file.getAbsolutePath());
            else
                mStatFs = new StatFs(file.getAbsolutePath());
            return mStatFs.getBlockSizeLong();
        }

        private long calculateDirectorySize(File file, long blockSize) {
            File[] files = file.listFiles();
            if (files == null)
                return file.isFile()?(file.length()+blockSize-1)/blockSize*blockSize:0L;
            long ret = blockSize;
            for (File subfile : files) {
                if (subfile.isDirectory())
                    ret += calculateDirectorySize(subfile, blockSize);
                else
                    ret += (subfile.length() + blockSize - 1) / blockSize * blockSize;
            }
            return ret;
        }

        private void publish(Object value) {
            mMainHandler.post(() -> {
                StorageSettingsAdapter adapter = mAdapter.get();
                if (adapter == null || adapter.mAsyncTask != this)
                    return;
                if (value instanceof ServerLogsEntry) {
                    adapter.addEntry((ServerLogsEntry) value);
                } else if (value instanceof Long) {
                    adapter.mConfigurationSize = (Long) value;
                    adapter.notifyItemChanged(adapter.getItemCount() - 1);
                }
            });
        }

    }

    public static boolean activityAlive(Context context) {
        while(context instanceof android.content.ContextWrapper) {
            if(context instanceof android.app.Activity) {
                android.app.Activity activity=(android.app.Activity)context;
                return !activity.isFinishing()&&!activity.isDestroyed();
            }
            Context base=((android.content.ContextWrapper)context).getBaseContext();
            if(base==context)break;
            context=base;
        }
        return false;
    }

    public static void dismissProgress(AlertDialog dialog) {
        if(!dialog.isShowing()||!activityAlive(dialog.getContext())||dialog.getWindow()==null||
                !dialog.getWindow().getDecorView().isAttachedToWindow())return;
        try {dialog.dismiss();}
        catch(IllegalArgumentException detached) {
            android.util.Log.w("ChatLogStorage","Progress window already detached",detached);
        }
    }

    private class RemoveDataTask {

        private Context mContext;
        private AlertDialog mAlertDialog;
        private boolean mDeleteConfig;
        private UUID mDeleteServerLogs;

        public RemoveDataTask(Context context, boolean deleteConfig, UUID deleteOnlyServerLogs) {
            mContext = context;
            mDeleteConfig = deleteConfig;
            mDeleteServerLogs = deleteOnlyServerLogs;
            mAlertDialog = new AlertDialog.Builder(context)
                    .setCancelable(false)
                    .setView(R.layout.dialog_please_wait)
                    .show();
        }

        public void execute() {
            AppExecutors.IO.execute(() -> {
                boolean success=true;
                try {removeData();}
                catch(Exception e) {android.util.Log.w("ChatLogStorage","Unable to clear data",e);success=false;}
                final boolean ok=success;
                new Handler(Looper.getMainLooper()).post(() -> {
                    dismissProgress(mAlertDialog);
                    if (activityAlive(mContext)) {
                        refreshServerLogs(mContext);
                        if(!ok)android.widget.Toast.makeText(mContext,R.string.history_failed,android.widget.Toast.LENGTH_LONG).show();
                    }
                });
            });
        }

        private void removeData() throws Exception {
            Context ctx = mContext;
            if(!mDeleteConfig) {
                if(mDeleteServerLogs==null)io.mrarm.irc.identity.PrivateHistoryManager.clearAllHistories(ctx);
                else io.mrarm.irc.identity.PrivateHistoryManager.clearServerHistories(ctx,mDeleteServerLogs);
                ChatLogStorageManager.getInstance(ctx).refreshAfterPrivateHistoryChange();
                return;
            }
            if (mDeleteConfig) {
                ServerConnectionManager mgr = ServerConnectionManager.getInstance(null);
                if (mgr != null)
                    mgr.disconnectAndRemoveAllConnections(true);
                else
                    new File(ctx.getFilesDir(),
                            ServerConnectionManager.CONNECTED_SERVERS_FILE_PATH).delete();
                ServerConfigManager.getInstance(ctx).deleteAllServers(true);
                NotificationRuleManager.getUserRules(ctx).clear();
                CommandAliasManager.getInstance(ctx).getUserAliases().clear();
                SettingsHelper.getInstance(ctx).clear();
                io.mrarm.irc.identity.IdentityArchive.get(ctx).clear();
                NotificationCountStorage.getInstance(ctx).close();

                File files = ctx.getFilesDir();
                for (File file : files.listFiles()) {
                    if (file.getName().equals("cache") || file.getName().equals("lib"))
                        continue;
                    deleteRecursive(file);
                }

                NotificationCountStorage.getInstance(ctx).open();
            }
            if (mDeleteServerLogs != null) {
                deleteChatLogDir(mDeleteServerLogs);
            } else {
                File[] logFiles = ServerConfigManager.getInstance(mContext).getChatLogDir().listFiles();
                if (logFiles == null)
                    logFiles = new File[0];
                for (File file : logFiles) {
                    try {
                        deleteChatLogDir(UUID.fromString(file.getName()));
                    } catch (IllegalArgumentException ignored) {
                        deleteRecursive(file);
                    }
                }
            }

        }

        private void deleteChatLogDir(UUID uuid) {
            ServerConnectionManager connectionManager = ServerConnectionManager.getInstance(null);
            if (connectionManager != null)
                connectionManager.killDisconnectingConnection(uuid);
            ServerConnectionInfo connection = connectionManager != null ? connectionManager.getConnection(uuid) : null;
            SQLiteMessageStorageApi storageApi = null;
            if (connection != null && connection.getApiInstance() != null &&
                    connection.getApiInstance() instanceof ServerConnectionApi &&
                    connection.getApiInstance().getMessageStorageApi() != null &&
                    connection.getApiInstance().getMessageStorageApi() instanceof SQLiteMessageStorageApi) {
                storageApi = (SQLiteMessageStorageApi) connection.getApiInstance().getMessageStorageApi();
                storageApi.close();
                ((ServerConnectionApi) connection.getApiInstance()).getServerConnectionData().setMessageStorageApi(new StubMessageStorageApi());
            }
            File file = ServerConfigManager.getInstance(mContext).getServerChatLogDir(uuid);
            deleteRecursive(file);
            if (storageApi != null) {
                storageApi.open();
                ((ServerConnectionApi) connection.getApiInstance()).getServerConnectionData().setMessageStorageApi(storageApi);
            }
        }

        private void deleteRecursive(File file) {
            if (file.isDirectory()) {
                File[] files = file.listFiles();
                if (files != null) {
                    for (File subfile : files)
                        deleteRecursive(subfile);
                }
            }
            file.delete();
        }

    }

    private static String formatFileSize(long size) {
        if (size / 1024L >= 128)
            return String.format(Locale.getDefault(), "%.2f MB", size / 1024.0 / 1024.0);
        else
            return String.format(Locale.getDefault(), "%.2f KB", size / 1024.0);
    }

}
