package io.mrarm.irc.dialog;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import io.mrarm.irc.ChatLogStorageManager;
import io.mrarm.irc.R;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.irc.identity.PrivateHistoryManager;
import io.mrarm.irc.util.AppExecutors;
import java.text.DateFormat;
import java.util.*;

public final class PrivateHistoryDialogs {
    private PrivateHistoryDialogs() {}
    private interface Task<T> {T run() throws Exception;}
    private interface Result<T> {void accept(T result);}
    private static <T> void run(Context ctx,Task<T> task,Result<T> result) {
        AlertDialog progress=new AlertDialog.Builder(ctx).setView(R.layout.dialog_please_wait).setCancelable(false).show();
        AppExecutors.IO.execute(()->{
            T value=null;boolean success=false;
            try {value=task.run();success=true;}
            catch(Exception e) {android.util.Log.w("PrivateHistory","History administration failed",e);}
            final T data=value;final boolean ok=success;
            new Handler(Looper.getMainLooper()).post(()->{
                io.mrarm.irc.StorageSettingsAdapter.dismissProgress(progress);
                if(!io.mrarm.irc.StorageSettingsAdapter.activityAlive(ctx))return;
                if(ok)result.accept(data);
                else Toast.makeText(ctx,R.string.history_failed,Toast.LENGTH_LONG).show();
            });
        });
    }
    private static String period(Context ctx,int days) {
        return days==0?ctx.getString(R.string.private_history_unlimited):ctx.getString(R.string.identity_archive_days,days);
    }
    private static void changed(Context ctx) {
        ChatLogStorageManager.getInstance(ctx).refreshAfterPrivateHistoryChange();
    }
    public static void showSettings(Context ctx) {showSettings(ctx,false);}
    public static void showChannelSettings(Context ctx) {showSettings(ctx,true);}
    private static void showSettings(Context ctx,boolean channel) {
        int days=PrivateHistoryManager.retentionDays(ctx,channel);
        int limit=PrivateHistoryManager.sizeLimitMb(ctx,channel);
        new AlertDialog.Builder(ctx).setTitle(channel?R.string.channel_history_title:R.string.private_history_title)
                .setItems(new String[]{ctx.getString(channel?R.string.channel_history_manage:R.string.private_history_manage),
                        ctx.getString(R.string.private_history_period,period(ctx,days)),
                        ctx.getString(channel?R.string.channel_history_clean_now:R.string.private_history_clean_now),ctx.getString(R.string.private_history_policy_title),
                        ctx.getString(R.string.history_size_limit,limit==0?ctx.getString(R.string.private_history_unlimited):limit+" MiB")},(d,which)->{
                    if(which==0)showList(ctx,channel);
                    else if(which==1)choosePeriod(ctx,channel);
                    else if(which==4)chooseSizeLimit(ctx,channel);
                    else if(which==3)new AlertDialog.Builder(ctx).setMessage(channel?R.string.channel_history_policy_note:R.string.private_history_policy_note)
                            .setPositiveButton(android.R.string.ok,null).show();
                    else if(days==0)new AlertDialog.Builder(ctx).setMessage(R.string.private_history_cleanup_disabled)
                            .setPositiveButton(android.R.string.ok,null).show();
                    else new AlertDialog.Builder(ctx).setMessage(ctx.getString(channel?R.string.channel_history_cleanup_confirm:R.string.private_history_cleanup_confirm,days))
                            .setNegativeButton(R.string.action_cancel,null).setPositiveButton(R.string.action_delete,(x,y)->
                                run(ctx,()->PrivateHistoryManager.cleanAll(ctx,channel),count->{
                                    changed(ctx);
                                    Toast.makeText(ctx,R.string.history_updated,Toast.LENGTH_SHORT).show();
                                })).show();
                }).setNegativeButton(R.string.action_cancel,null).show();
    }
    private static void chooseSizeLimit(Context ctx,boolean channel) {
        EditText input=new EditText(ctx);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        int current=PrivateHistoryManager.sizeLimitMb(ctx,channel);
        if(current>0)input.setText(Integer.toString(current));
        input.setHint(R.string.history_size_limit_hint);
        LinearLayout layout=new LinearLayout(ctx);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(ctx,20),dp(ctx,8),dp(ctx,20),0);
        TextView note=new TextView(ctx);note.setText(R.string.history_size_limit_note);layout.addView(note);
        layout.addView(input);
        AlertDialog dialog=new AlertDialog.Builder(ctx).setTitle(R.string.history_size_limit_title)
                .setView(layout).setNegativeButton(R.string.action_cancel,null)
                .setNeutralButton(R.string.private_history_unlimited,(d,w)->{
                    PrivateHistoryManager.setSizeLimitMb(ctx,channel,0);changed(ctx);showSettings(ctx,channel);
                }).setPositiveButton(android.R.string.ok,null).create();
        dialog.setOnShowListener(ignored->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            int value;
            try {value=Integer.parseInt(input.getText().toString());}
            catch(NumberFormatException e) {input.setError(ctx.getString(R.string.history_size_limit_hint));return;}
            if(value<1||value>1048576){input.setError(ctx.getString(R.string.history_size_limit_hint));return;}
            dialog.dismiss();
            new AlertDialog.Builder(ctx).setMessage(R.string.history_size_limit_confirm)
                    .setNegativeButton(R.string.action_cancel,(d,w)->showSettings(ctx,channel))
                    .setPositiveButton(android.R.string.ok,(d,w)->{
                        PrivateHistoryManager.setSizeLimitMb(ctx,channel,value);changed(ctx);showSettings(ctx,channel);
                    }).show();
        }));
        dialog.show();
    }
    private static void choosePeriod(Context ctx,boolean channel) {
        final EditText input=new EditText(ctx);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        int current=PrivateHistoryManager.retentionDays(ctx,channel);
        if(current>0)input.setText(Integer.toString(current));
        input.setHint(R.string.history_expiry_days_hint);
        AlertDialog dialog=new AlertDialog.Builder(ctx)
                .setTitle(channel?R.string.channel_history_period_title:R.string.private_history_period_title)
                .setView(input)
                .setNegativeButton(R.string.action_cancel,(d,w)->showSettings(ctx,channel))
                .setNeutralButton(R.string.private_history_unlimited,(d,w)->{
                    PrivateHistoryManager.setRetentionDays(ctx,channel,0);changed(ctx);showSettings(ctx,channel);
                })
                .setPositiveButton(android.R.string.ok,null).create();
        dialog.setOnShowListener(ignored->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            int days;
            try {days=Integer.parseInt(input.getText().toString());}
            catch(NumberFormatException e) {input.setError(ctx.getString(R.string.history_expiry_days_hint));return;}
            if(days<1||days>36500) {input.setError(ctx.getString(R.string.history_expiry_days_hint));return;}
            dialog.dismiss();
            new AlertDialog.Builder(ctx).setMessage(ctx.getString(channel?R.string.channel_history_cleanup_confirm:
                    R.string.private_history_cleanup_confirm,days))
                    .setNegativeButton(R.string.action_cancel,(x,y)->showSettings(ctx,channel))
                    .setPositiveButton(android.R.string.ok,(x,y)->{
                        PrivateHistoryManager.setRetentionDays(ctx,channel,days);changed(ctx);showSettings(ctx,channel);
                    }).show();
        }));
        dialog.show();
    }
    public static void showList(Context ctx) {showList(ctx,false);}
    private static void showList(Context ctx,boolean channel) {
        run(ctx,()->PrivateHistoryManager.list(ctx,channel),rows->showRows(ctx,rows,channel));
    }
    private static String name(Context ctx,PrivateHistoryManager.Row row) {
        if(row.channelHistory&&row.owners.contains("null"))return ctx.getString(R.string.channel_history_console);
        return row.nick.isEmpty()?ctx.getString(R.string.private_history_unknown):row.nick;
    }
    private static String label(Context ctx,PrivateHistoryManager.Row row) {
        String date=row.lastMessage<=0?"—":DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT)
                .format(new Date(row.lastMessage));
        String account=row.account.isEmpty()?"":" · "+row.account;
        String protection=row.protectedHistory?" · "+ctx.getString(R.string.private_history_protected):"";
        return name(ctx,row)+account+" · "+row.serverName+protection+"\n"
                +ctx.getString(R.string.private_history_row,date,row.count,
                android.text.format.Formatter.formatShortFileSize(ctx,row.bytes));
    }
    private static int dp(Context ctx,int n) {return (int)(ctx.getResources().getDisplayMetrics().density*n+.5f);}
    private static void showRows(Context ctx,List<PrivateHistoryManager.Row> rows,boolean channel) {
        if(rows.isEmpty()) {
            new AlertDialog.Builder(ctx).setTitle(channel?R.string.channel_history_manage:R.string.private_history_manage)
                    .setMessage(channel?R.string.channel_history_empty:R.string.private_history_empty)
                    .setPositiveButton(android.R.string.ok,null).show();return;
        }
        LinearLayout layout=new LinearLayout(ctx);layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(ctx,16),dp(ctx,8),dp(ctx,16),dp(ctx,8));
        EditText search=new EditText(ctx);search.setSingleLine(true);search.setHint(channel?R.string.channel_history_search:R.string.private_history_search);
        layout.addView(search);
        Spinner sort=new Spinner(ctx);
        String[] sorts={ctx.getString(R.string.private_history_sort_recent),ctx.getString(R.string.private_history_sort_old),
                ctx.getString(channel?R.string.channel_history_sort_name:R.string.private_history_sort_nick),ctx.getString(R.string.private_history_sort_count),
                ctx.getString(R.string.private_history_sort_size)};
        ArrayAdapter<String> sortAdapter=new ArrayAdapter<>(ctx,android.R.layout.simple_spinner_item,sorts);
        sortAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);sort.setAdapter(sortAdapter);layout.addView(sort);
        Button selectAll=new Button(ctx);selectAll.setText(R.string.private_history_select_all);layout.addView(selectAll);
        ListView list=new ListView(ctx);list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        int height=Math.max(100,Math.min(360,(int)(ctx.getResources().getDisplayMetrics().heightPixels/
                ctx.getResources().getDisplayMetrics().density)-340));
        layout.addView(list,new LinearLayout.LayoutParams(-1,dp(ctx,height)));
        TextView summary=new TextView(ctx);layout.addView(summary);
        Set<String> selected=new HashSet<>();List<PrivateHistoryManager.Row> visible=new ArrayList<>();
        Runnable count=()->summary.setText(ctx.getString(R.string.private_history_selected,selected.size()));
        Runnable refresh=()->{
            visible.clear();
            for(PrivateHistoryManager.Row row:rows)if(row.matches(search.getText().toString().trim())||name(ctx,row).toLowerCase(Locale.ROOT)
                    .contains(search.getText().toString().trim().toLowerCase(Locale.ROOT)))visible.add(row);
            Comparator<PrivateHistoryManager.Row> comparator;
            switch(sort.getSelectedItemPosition()) {
                case 1:comparator=Comparator.comparingLong(r->r.lastMessage);break;
                case 2:comparator=Comparator.comparing(r->name(ctx,r),String.CASE_INSENSITIVE_ORDER);break;
                case 3:comparator=Comparator.comparingLong((PrivateHistoryManager.Row r)->r.count).reversed();break;
                case 4:comparator=Comparator.comparingLong((PrivateHistoryManager.Row r)->r.bytes).reversed();break;
                default:comparator=Comparator.comparingLong((PrivateHistoryManager.Row r)->r.lastMessage).reversed();break;
            }
            visible.sort(comparator.thenComparing(PrivateHistoryManager.Row::key));
            ArrayList<String> labels=new ArrayList<>();
            for(PrivateHistoryManager.Row row:visible)labels.add(label(ctx,row));
            list.clearChoices();list.setAdapter(new ArrayAdapter<>(ctx,android.R.layout.simple_list_item_multiple_choice,labels));
            for(int i=0;i<visible.size();i++)list.setItemChecked(i,selected.contains(visible.get(i).key()));
            count.run();
        };
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){refresh.run();}
            public void afterTextChanged(Editable s){}
        });
        sort.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parent,View view,int position,long id){refresh.run();}
            public void onNothingSelected(AdapterView<?> parent){}
        });
        list.setOnItemClickListener((parent,view,position,id)->{
            String key=visible.get(position).key();
            if(list.isItemChecked(position))selected.add(key);else selected.remove(key);
            count.run();
        });
        selectAll.setOnClickListener(v->{
            boolean all=!visible.isEmpty();
            for(PrivateHistoryManager.Row row:visible)if(!selected.contains(row.key()))all=false;
            for(PrivateHistoryManager.Row row:visible) {
                if(all)selected.remove(row.key());else selected.add(row.key());
            }
            refresh.run();
        });
        AlertDialog dialog=new AlertDialog.Builder(ctx).setTitle(channel?R.string.channel_history_manage:R.string.private_history_manage).setView(layout)
                .setNegativeButton(R.string.action_close,null).setNeutralButton(R.string.private_history_protection,null)
                .setPositiveButton(R.string.action_delete,null).create();
        dialog.setOnShowListener(d->{
            refresh.run();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                List<PrivateHistoryManager.Row> chosen=chosen(rows,selected);
                if(!chosen.isEmpty())confirmDelete(ctx,chosen,()->{dialog.dismiss();showList(ctx,channel);});
            });
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{
                List<PrivateHistoryManager.Row> chosen=chosen(rows,selected);
                if(!chosen.isEmpty())chooseProtection(ctx,chosen,()->{dialog.dismiss();showList(ctx,channel);});
            });
        });
        dialog.show();
    }
    private static List<PrivateHistoryManager.Row> chosen(List<PrivateHistoryManager.Row> rows,Set<String> selected) {
        List<PrivateHistoryManager.Row> result=new ArrayList<>();
        for(PrivateHistoryManager.Row row:rows)if(selected.contains(row.key()))result.add(row);
        return result;
    }
    private static void confirmDelete(Context ctx,List<PrivateHistoryManager.Row> rows,Runnable done) {
        boolean channel=rows.get(0).channelHistory;
        new AlertDialog.Builder(ctx).setTitle(channel?R.string.channel_history_delete:R.string.private_history_delete)
                .setMessage(ctx.getString(channel?R.string.channel_history_delete_confirm:R.string.private_history_delete_confirm,rows.size()))
                .setNegativeButton(R.string.action_cancel,null)
                .setPositiveButton(R.string.action_delete,(d,w)->run(ctx,()->PrivateHistoryManager.delete(ctx,rows),count->{
                    changed(ctx);Toast.makeText(ctx,R.string.history_updated,Toast.LENGTH_SHORT).show();
                    if(done!=null)done.run();
                })).show();
    }
    private static void chooseProtection(Context ctx,List<PrivateHistoryManager.Row> rows,Runnable done) {
        new AlertDialog.Builder(ctx).setTitle(R.string.private_history_protection)
                .setItems(new String[]{ctx.getString(R.string.private_history_protect),ctx.getString(R.string.private_history_unprotect)},(d,which)->{
                    for(PrivateHistoryManager.Row row:rows)PrivateHistoryManager.setProtected(ctx,row,which==0);
                    changed(ctx);if(done!=null)done.run();
                }).setNegativeButton(R.string.action_cancel,null).show();
    }
    public static void showConversation(Context ctx,ServerConnectionInfo server,String nick,boolean delete) {
        showConversation(ctx,server,nick,delete,false);
    }
    public static void showConversation(Context ctx,ServerConnectionInfo server,String nick,boolean delete,boolean channel) {
        if((nick==null&&!channel)||server==null)return;
        run(ctx,()->channel?PrivateHistoryManager.currentChannel(ctx,server,nick):PrivateHistoryManager.current(ctx,server,nick),row->{
            if(row==null){Toast.makeText(ctx,channel?R.string.channel_history_empty:R.string.private_history_empty,Toast.LENGTH_SHORT).show();return;}
            List<PrivateHistoryManager.Row> rows=Collections.singletonList(row);
            if(delete)confirmDelete(ctx,rows,null);
            else chooseProtection(ctx,rows,null);
        });
    }
}
