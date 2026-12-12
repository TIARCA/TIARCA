package io.mrarm.irc.dialog;

import android.app.Activity;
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
    private static final int[] PERIODS={0,30,60,90,180,365};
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
                if(progress.isShowing())progress.dismiss();
                if(ctx instanceof Activity&&(((Activity)ctx).isFinishing()||((Activity)ctx).isDestroyed()))return;
                if(ok)result.accept(data);
                else Toast.makeText(ctx,R.string.private_history_failed,Toast.LENGTH_LONG).show();
            });
        });
    }
    private static String period(Context ctx,int days) {
        return days==0?ctx.getString(R.string.private_history_unlimited):ctx.getString(R.string.identity_archive_days,days);
    }
    private static void changed(Context ctx) {
        ChatLogStorageManager.getInstance(ctx).refreshAfterPrivateHistoryChange();
    }
    public static void showSettings(Context ctx) {
        int days=PrivateHistoryManager.retentionDays(ctx);
        new AlertDialog.Builder(ctx).setTitle(R.string.private_history_title)
                .setItems(new String[]{ctx.getString(R.string.private_history_manage),
                        ctx.getString(R.string.private_history_period,period(ctx,days)),
                        ctx.getString(R.string.private_history_clean_now),ctx.getString(R.string.private_history_policy_title)},(d,which)->{
                    if(which==0)showList(ctx);
                    else if(which==1)choosePeriod(ctx);
                    else if(which==3)new AlertDialog.Builder(ctx).setMessage(R.string.private_history_policy_note)
                            .setPositiveButton(android.R.string.ok,null).show();
                    else if(days==0)new AlertDialog.Builder(ctx).setMessage(R.string.private_history_cleanup_disabled)
                            .setPositiveButton(android.R.string.ok,null).show();
                    else new AlertDialog.Builder(ctx).setMessage(ctx.getString(R.string.private_history_cleanup_confirm,days))
                            .setNegativeButton(R.string.action_cancel,null).setPositiveButton(R.string.action_delete,(x,y)->
                                run(ctx,()->PrivateHistoryManager.cleanAll(ctx),count->{
                                    changed(ctx);
                                    Toast.makeText(ctx,R.string.private_history_done,Toast.LENGTH_SHORT).show();
                                })).show();
                }).setNegativeButton(R.string.action_cancel,null).show();
    }
    private static void choosePeriod(Context ctx) {
        String[] labels=new String[PERIODS.length];int selected=0;
        for(int i=0;i<PERIODS.length;i++) {
            labels[i]=period(ctx,PERIODS[i]);
            if(PERIODS[i]==PrivateHistoryManager.retentionDays(ctx))selected=i;
        }
        new AlertDialog.Builder(ctx).setTitle(R.string.private_history_period_title)
                .setSingleChoiceItems(labels,selected,(d,which)->{
                    PrivateHistoryManager.setRetentionDays(ctx,PERIODS[which]);
                    d.dismiss();showSettings(ctx);
                }).setNegativeButton(R.string.action_cancel,null).show();
    }
    public static void showList(Context ctx) {
        run(ctx,()->PrivateHistoryManager.list(ctx),rows->showRows(ctx,rows));
    }
    private static String name(Context ctx,PrivateHistoryManager.Row row) {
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
    private static void showRows(Context ctx,List<PrivateHistoryManager.Row> rows) {
        if(rows.isEmpty()) {
            new AlertDialog.Builder(ctx).setTitle(R.string.private_history_manage).setMessage(R.string.private_history_empty)
                    .setPositiveButton(android.R.string.ok,null).show();return;
        }
        LinearLayout layout=new LinearLayout(ctx);layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(ctx,16),dp(ctx,8),dp(ctx,16),dp(ctx,8));
        EditText search=new EditText(ctx);search.setSingleLine(true);search.setHint(R.string.private_history_search);
        layout.addView(search);
        Spinner sort=new Spinner(ctx);
        String[] sorts={ctx.getString(R.string.private_history_sort_recent),ctx.getString(R.string.private_history_sort_old),
                ctx.getString(R.string.private_history_sort_nick),ctx.getString(R.string.private_history_sort_count),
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
            for(PrivateHistoryManager.Row row:rows)if(row.matches(search.getText().toString().trim()))visible.add(row);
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
        AlertDialog dialog=new AlertDialog.Builder(ctx).setTitle(R.string.private_history_manage).setView(layout)
                .setNegativeButton(R.string.action_close,null).setNeutralButton(R.string.private_history_protection,null)
                .setPositiveButton(R.string.action_delete,null).create();
        dialog.setOnShowListener(d->{
            refresh.run();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                List<PrivateHistoryManager.Row> chosen=chosen(rows,selected);
                if(!chosen.isEmpty())confirmDelete(ctx,chosen,()->{dialog.dismiss();showList(ctx);});
            });
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{
                List<PrivateHistoryManager.Row> chosen=chosen(rows,selected);
                if(!chosen.isEmpty())chooseProtection(ctx,chosen,()->{dialog.dismiss();showList(ctx);});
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
        new AlertDialog.Builder(ctx).setTitle(R.string.private_history_delete)
                .setMessage(ctx.getString(R.string.private_history_delete_confirm,rows.size()))
                .setNegativeButton(R.string.action_cancel,null)
                .setPositiveButton(R.string.action_delete,(d,w)->run(ctx,()->PrivateHistoryManager.delete(ctx,rows),count->{
                    changed(ctx);Toast.makeText(ctx,R.string.private_history_done,Toast.LENGTH_SHORT).show();
                    if(done!=null)done.run();
                })).show();
    }
    private static void chooseProtection(Context ctx,List<PrivateHistoryManager.Row> rows,Runnable done) {
        new AlertDialog.Builder(ctx).setTitle(R.string.private_history_protection)
                .setItems(new String[]{ctx.getString(R.string.private_history_protect),ctx.getString(R.string.private_history_unprotect)},(d,which)->{
                    for(PrivateHistoryManager.Row row:rows)PrivateHistoryManager.setProtected(ctx,row.server,row.owners,which==0);
                    changed(ctx);if(done!=null)done.run();
                }).setNegativeButton(R.string.action_cancel,null).show();
    }
    public static void showConversation(Context ctx,ServerConnectionInfo server,String nick,boolean delete) {
        if(nick==null||server==null)return;
        run(ctx,()->PrivateHistoryManager.current(ctx,server,nick),row->{
            if(row==null){Toast.makeText(ctx,R.string.private_history_empty,Toast.LENGTH_SHORT).show();return;}
            List<PrivateHistoryManager.Row> rows=Collections.singletonList(row);
            if(delete)confirmDelete(ctx,rows,null);
            else chooseProtection(ctx,rows,null);
        });
    }
}
