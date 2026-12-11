package io.mrarm.irc.dialog;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import io.mrarm.irc.MainActivity;
import io.mrarm.irc.R;
import io.mrarm.irc.identity.IdentityArchive;
import io.mrarm.irc.identity.IdentityArchiveSettings;
import io.mrarm.irc.util.AppExecutors;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Read-only local discovery, apart from explicitly confirmed reversible evidence edits.
 * Never sends an IRC command, opens a PVT or changes moderation history.
 */
public final class IdentityArchiveBrowser {
    private static final int PAGE=50, DETAIL_LIMIT=128;
    private static final long DAY_MS=86_400_000L;
    private final Context context;
    private final String network;
    private final AlertDialog dialog;
    private final LinearLayout searchControls;
    private final EditText query;
    private final Spinner field;
    private final Button search,back;
    private final TextView status;
    private final ListView list;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final List<Row> rows=new ArrayList<>();
    private final ArrayAdapter<String> adapter;
    private int sequence,offset;
    private String lastQuery="";
    private IdentityArchive.SearchField lastField=IdentityArchive.SearchField.NICK;

    private static final class Row {
        final String text;
        final Runnable action;
        Row(String text,Runnable action) {this.text=text;this.action=action;}
    }
    private static final class NodeData {
        final IdentityArchive.Snapshot snapshot;
        final IdentityArchive.MembershipPage memberships;
        final List<IdentityArchive.Mask> masks;
        NodeData(IdentityArchive.Snapshot snapshot,IdentityArchive.MembershipPage memberships,List<IdentityArchive.Mask> masks) {
            this.snapshot=snapshot;this.memberships=memberships;this.masks=masks;
        }
    }
    private static final class RelatedData {
        final IdentityArchive.Candidates candidates;
        final List<IdentityArchive.Snapshot> nodes;
        RelatedData(IdentityArchive.Candidates candidates,List<IdentityArchive.Snapshot> nodes) {
            this.candidates=candidates;this.nodes=nodes;
        }
    }
    private static final class StaleArchive extends RuntimeException {}

    public static void show(Context context,String network,String initialNick) {
        if(context==null)return;
        new IdentityArchiveBrowser(context,network,initialNick).open();
    }

    private IdentityArchiveBrowser(Context context,String network,String initialNick) {
        this.context=context;
        this.network=network==null||network.isEmpty()?null:network;
        AlertDialog.Builder builder=new AlertDialog.Builder(context);
        Context themed=builder.getContext();
        LinearLayout root=new LinearLayout(themed);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16),dp(8),dp(16),dp(8));

        searchControls=new LinearLayout(themed);
        searchControls.setOrientation(LinearLayout.VERTICAL);
        field=new Spinner(themed);
        ArrayAdapter<CharSequence> choices=ArrayAdapter.createFromResource(themed,R.array.identity_browser_fields,
                android.R.layout.simple_spinner_item);
        choices.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        field.setAdapter(choices);
        searchControls.addView(field);
        query=new EditText(themed);
        query.setHint(R.string.identity_browser_query);
        query.setSingleLine(true);
        query.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        if(initialNick!=null)query.setText(initialNick);
        searchControls.addView(query);
        search=new Button(themed);
        search.setText(R.string.identity_browser_search);
        searchControls.addView(search);
        root.addView(searchControls);

        back=new Button(themed);
        back.setText(R.string.identity_browser_back);
        back.setVisibility(View.GONE);
        root.addView(back);

        status=new TextView(themed);
        status.setTextIsSelectable(true);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(0,dp(6),0,dp(6));
        root.addView(status);
        list=new ListView(themed);
        list.setDividerHeight(dp(1));
        adapter=new ArrayAdapter<>(themed,android.R.layout.simple_list_item_1,new ArrayList<String>());
        list.setAdapter(adapter);
        int height=Math.max(dp(120),Math.min(dp(380),
                themed.getResources().getDisplayMetrics().heightPixels*2/5));
        root.addView(list,new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,height));
        list.setOnItemClickListener((parent,view,position,id)->{
            if(position<rows.size()&&rows.get(position).action!=null)rows.get(position).action.run();
        });

        dialog=builder.setTitle(R.string.identity_browser_title).setView(root)
                .setNegativeButton(android.R.string.cancel,null).create();
        search.setOnClickListener(v->submit());
        query.setOnEditorActionListener((v,action,event)->{
            if(action==EditorInfo.IME_ACTION_SEARCH) {if(search.isEnabled())submit();return true;}
            return false;
        });
    }

    private void open() {
        dialog.show();
        if(dialog.getWindow()!=null)
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                    |WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if(context instanceof MainActivity)((MainActivity)context).setFragmentDialog(dialog);
        showSearchControls();
        status.setText(searchIntro());
        if(query.length()>0)submit();
    }

    private int dp(int value) {
        return Math.round(value*context.getResources().getDisplayMetrics().density);
    }
    private String tr(int id,Object...args) {return context.getString(id,args);}
    private String date(long at) {
        return DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(new Date(at));
    }
    private String shown(String value) {
        return value==null||value.isEmpty()?tr(R.string.identity_browser_unknown):value;
    }
    private String scope(String value) {
        if("network:simosnap".equals(value))return "SimosNap";
        if(value.startsWith("endpoint:")) {
            int colon=value.indexOf(':',9);
            if(colon>=0)return value.substring(colon+1);
        }
        return value;
    }
    private String searchIntro() {
        return tr(R.string.identity_browser_intro,
                network==null?tr(R.string.identity_browser_all_networks):scope(network),
                IdentityArchiveSettings.retentionDays(context))
                +(IdentityArchiveSettings.isEnabled(context)?"":"\n"+tr(R.string.identity_browser_disabled));
    }
    private String maskText(IdentityArchive.Mask m) {
        return shown(m.nick)+"!"+shown(m.ident)+"@"+shown(m.host)
                +"\n"+tr(R.string.identity_browser_account_value,shown(m.account))
                +"\n"+tr(R.string.identity_browser_dates,date(m.firstSeen),date(m.lastSeen));
    }
    private String accountText(IdentityArchive.AccountAnchor a) {
        return tr(R.string.identity_browser_anchor_title,a.account,a.id)+"\n"+scope(a.network)
                +" · "+(a.mapping==null?tr(R.string.identity_browser_exact_case):a.mapping.name())
                +"\n"+tr(R.string.identity_browser_dates,date(a.firstSeen),date(a.lastSeen));
    }
    private String kind(String kind) {
        switch(kind) {
            case "ACCOUNT":return tr(R.string.identity_kind_account);
            case "NICK_CHANGE":return tr(R.string.identity_kind_nick_change);
            case "NICK_IDENT":return tr(R.string.identity_kind_nick_ident);
            case "NICK_PROVIDER":return tr(R.string.identity_kind_nick_provider);
            case "NICK_IP1":return tr(R.string.identity_kind_nick_ip1);
            case "NICK_IP2":return tr(R.string.identity_kind_nick_ip2);
            case "HOST_IDENT":return tr(R.string.identity_kind_host_ident);
            case "IDENT_PROVIDER":return tr(R.string.identity_kind_ident_provider);
            case "IDENT_IP1":return tr(R.string.identity_kind_ident_ip1);
            case "IDENT_IP2":return tr(R.string.identity_kind_ident_ip2);
            case "ACCOUNT_CHANGE":return tr(R.string.identity_kind_account_change);
            case "CHGHOST":return tr(R.string.identity_kind_chghost);
            default:return kind;
        }
    }
    private String membershipText(IdentityArchive.Membership m) {
        String detail=m.other==0?IdentityArchive.describeKey(m.kind,m.key)
                :tr(R.string.identity_browser_node_title,m.other);
        return (m.blocked?tr(R.string.identity_browser_blocked):tr(R.string.identity_browser_active))
                +" · "+kind(m.kind)+"\n"+detail+"\n"+tr(R.string.identity_browser_last,date(m.lastSeen));
    }
    private void showSearchControls() {
        searchControls.setVisibility(View.VISIBLE);
        back.setVisibility(View.GONE);
    }
    private void showDetails(Runnable onBack) {
        searchControls.setVisibility(View.GONE);
        back.setVisibility(View.VISIBLE);
        back.setOnClickListener(v->onBack.run());
    }
    private void render(String text,List<Row> result) {
        status.setText(text);
        rows.clear();rows.addAll(result);
        adapter.setNotifyOnChange(false);
        adapter.clear();
        List<String> labels=new ArrayList<>(rows.size());
        for(Row row:rows)labels.add(row.text);
        adapter.addAll(labels);
        adapter.notifyDataSetChanged();
        list.setSelection(0);
        search.setEnabled(true);
    }
    private boolean alive() {
        return dialog.isShowing() && (!(context instanceof Activity)
                ||(!((Activity)context).isFinishing()&&!((Activity)context).isDestroyed()));
    }
    private <T> void load(long expected,Function<IdentityArchive,T> task,Consumer<T> success) {
        int request=++sequence;
        render(tr(R.string.identity_browser_loading),Collections.emptyList());
        search.setEnabled(false);
        AppExecutors.IO.execute(()->{
            T result;
            try {
                IdentityArchive archive=IdentityArchive.get(context);
                synchronized(archive) {
                    if(expected!=IdentityArchive.generation())throw new StaleArchive();
                    result=task.apply(archive);
                }
            } catch(RuntimeException e) {
                main.post(()->{
                    if(!alive()||request!=sequence)return;
                    render(tr(e instanceof StaleArchive?R.string.identity_browser_changed:R.string.identity_browser_error),
                            Collections.singletonList(new Row(tr(R.string.identity_browser_back),this::returnToSearch)));
                });
                return;
            }
            main.post(()->{
                if(!alive()||request!=sequence)return;
                if(expected!=IdentityArchive.generation()) {
                    render(tr(R.string.identity_browser_changed),
                            Collections.singletonList(new Row(tr(R.string.identity_browser_back),this::returnToSearch)));
                    return;
                }
                success.accept(result);
            });
        });
    }
    private void submit() {
        String q=query.getText().toString().trim();
        IdentityArchive.SearchField f=IdentityArchive.SearchField.values()[field.getSelectedItemPosition()];
        if(q.isEmpty()||q.length()>(f==IdentityArchive.SearchField.HOST?192:64)
                ||q.matches(".*[\\s\\p{Cntrl}].*")) {
            query.setError(tr(R.string.identity_browser_invalid_query));return;
        }
        if(f==IdentityArchive.SearchField.ACCOUNT&&("*".equals(q)||"0".equals(q))) {
            query.setError(tr(R.string.identity_browser_invalid_query));return;
        }
        InputMethodManager keyboard=(InputMethodManager)context.getSystemService(Context.INPUT_METHOD_SERVICE);
        if(keyboard!=null)keyboard.hideSoftInputFromWindow(query.getWindowToken(),0);
        query.clearFocus();
        lastQuery=q;lastField=f;
        searchPage(0);
    }
    private void returnToSearch() {
        showSearchControls();
        if(lastQuery.isEmpty()) {
            ++sequence;render(searchIntro(),Collections.emptyList());
        } else searchPage(offset);
    }
    private void searchPage(int pageOffset) {
        showSearchControls();
        offset=Math.max(0,pageOffset);
        long g=IdentityArchive.generation();
        String q=lastQuery;
        IdentityArchive.SearchField f=lastField;
        int from=offset;
        load(g,a->a.searchLocal(network,f,q,System.currentTimeMillis(),from,PAGE),result->{
            List<Row> data=new ArrayList<>();
            for(IdentityArchive.AccountAnchor account:result.accounts)
                data.add(new Row(accountText(account),()->showAccount(account.id,g)));
            for(IdentityArchive.SearchHit hit:result.observations)
                data.add(new Row(tr(R.string.identity_browser_node_title,hit.id)+" · "+scope(hit.network)
                        +"\n"+maskText(hit.mask),()->showNode(hit.id,g,this::returnToSearch)));
            if(from>0)data.add(new Row(tr(R.string.identity_browser_previous),()->searchPage(from-PAGE)));
            if(result.more)data.add(new Row(tr(R.string.identity_browser_next),()->searchPage(from+PAGE)));
            String summary=searchIntro()+"\n"+tr(R.string.identity_browser_page,
                    from/PAGE+1,result.observations.size(),result.accounts.size());
            if(result.observations.isEmpty()&&result.accounts.isEmpty())
                summary+="\n"+tr(R.string.identity_browser_no_results);
            if(result.more)summary+="\n"+tr(R.string.identity_browser_more_results);
            render(summary,data);
        });
    }
    private void showAccount(long id,long g) {
        showDetails(this::returnToSearch);
        load(g,a->a.readAccountAnchor(id),account->{
            if(account==null) {
                render(tr(R.string.identity_browser_changed),Collections.emptyList());return;
            }
            List<Row> data=new ArrayList<>();
            data.add(new Row(accountText(account),null));
            data.add(new Row(tr(R.string.identity_browser_find_account_observations),()->{
                field.setSelection(IdentityArchive.SearchField.ACCOUNT.ordinal());
                query.setText(account.account);submit();
            }));
            render(tr(R.string.identity_browser_anchor_notice),data);
        });
    }
    private void showNode(long id,long g,Runnable onBack) {
        showDetails(onBack);
        load(g,a->{
            long now=System.currentTimeMillis();
            IdentityArchive.Snapshot s=a.readIdentity(id);
            if(s==null)return null;
            long cutoff=now-IdentityArchiveSettings.retentionDays(context)*DAY_MS;
            List<IdentityArchive.Mask> masks=new ArrayList<>();
            for(IdentityArchive.Mask m:s.masks)if(m.lastSeen>=cutoff)masks.add(m);
            if(masks.isEmpty())return null;
            return new NodeData(s,a.inspectMemberships(id,now,DETAIL_LIMIT),masks);
        },result->{
            if(result==null) {render(tr(R.string.identity_browser_changed),Collections.emptyList());return;}
            List<Row> data=new ArrayList<>();
            data.add(new Row(tr(R.string.identity_browser_related),()->showRelated(id,g,DETAIL_LIMIT)));
            for(IdentityArchive.Mask m:result.masks)data.add(new Row(maskText(m),null));
            if(!result.snapshot.complete)data.add(new Row(tr(R.string.identity_browser_masks_limited),null));
            if(result.memberships.rows.isEmpty())
                data.add(new Row(tr(R.string.identity_browser_no_evidence),null));
            else data.add(new Row(tr(R.string.identity_browser_evidence_help),null));
            for(IdentityArchive.Membership m:result.memberships.rows)
                data.add(new Row(membershipText(m),()->confirmEdit(m,g,onBack)));
            if(!result.memberships.complete)data.add(new Row(tr(R.string.identity_browser_limited),null));
            render(tr(R.string.identity_browser_node_title,id)+" · "+scope(result.snapshot.network)
                    +"\n"+tr(R.string.identity_browser_node_notice),data);
        });
    }
    private void showRelated(long id,long g,int limit) {
        showDetails(()->showNode(id,g,this::returnToSearch));
        load(g,a->{
            long now=System.currentTimeMillis();
            IdentityArchive.Candidates candidates=a.related(id,now,limit);
            List<IdentityArchive.Snapshot> nodes=new ArrayList<>();
            long cutoff=now-IdentityArchiveSettings.retentionDays(context)*DAY_MS;
            for(long node:candidates.ids) {
                IdentityArchive.Snapshot s=a.readIdentity(node);
                if(s!=null&&!s.masks.isEmpty()&&s.masks.get(0).lastSeen>=cutoff)nodes.add(s);
            }
            return new RelatedData(candidates,nodes);
        },result->{
            List<Row> data=new ArrayList<>();
            java.util.Set<String> nicks=new java.util.LinkedHashSet<>();
            long cutoff=System.currentTimeMillis()-IdentityArchiveSettings.retentionDays(context)*DAY_MS;
            for(IdentityArchive.Snapshot s:result.nodes)
                for(IdentityArchive.Mask m:s.masks)if(m.lastSeen>=cutoff)nicks.add(m.nick);
            if(!nicks.isEmpty()) {
                List<String> sample=new ArrayList<>(nicks);
                int max=Math.min(32,sample.size());
                data.add(new Row(tr(R.string.identity_browser_nicks,nicks.size(),
                        android.text.TextUtils.join(", ",sample.subList(0,max)))
                        +(sample.size()>max?" …":""),null));
            }
            for(IdentityArchive.Snapshot s:result.nodes) {
                StringBuilder label=new StringBuilder(tr(R.string.identity_browser_node_title,s.id));
                if(s.id==id)label.append(" · ").append(tr(R.string.identity_browser_selected));
                label.append("\n").append(maskText(s.masks.get(0)));
                if(s.id!=id) {
                    List<String> reasons=new ArrayList<>();
                    for(IdentityArchive.Evidence edge:result.candidates.evidence)
                        if(edge.to==s.id) {
                            String reason="#"+edge.from+" · "+kind(edge.kind);
                            if(!edge.key.isEmpty())reason+=" ("+IdentityArchive.describeKey(edge.kind,edge.key)+")";
                            if(!reasons.contains(reason))reasons.add(reason);
                        }
                    if(!reasons.isEmpty())label.append("\n").append(tr(R.string.identity_browser_path,
                            android.text.TextUtils.join("; ",reasons.subList(0,Math.min(3,reasons.size()))))
                            + (reasons.size()>3?" …":""));
                }
                data.add(new Row(label.toString(),()->showNode(s.id,g,()->showRelated(id,g,limit))));
            }
            if(!result.candidates.complete&&limit<512)
                data.add(new Row(tr(R.string.identity_browser_expand),()->showRelated(id,g,512)));
            String summary=tr(R.string.identity_browser_related_count,result.nodes.size())
                    +"\n"+tr(R.string.identity_browser_node_notice);
            if(!result.candidates.complete)summary+="\n"+tr(R.string.identity_browser_limited);
            render(summary,data);
        });
    }
    private void confirmEdit(IdentityArchive.Membership m,long g,Runnable onBack) {
        new AlertDialog.Builder(context)
                .setTitle(m.blocked?R.string.identity_browser_restore:R.string.identity_browser_exclude)
                .setMessage(membershipText(m)+"\n\n"+tr(m.blocked?R.string.identity_browser_restore_confirm:
                        R.string.identity_browser_exclude_confirm))
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(android.R.string.ok,(d,w)->{
                    if(!alive())return;
                    load(g,a->a.setMembershipBlocked(m,g,System.currentTimeMillis(),!m.blocked),ok->{
                        if(!ok) {
                            render(tr(R.string.identity_browser_changed),Collections.singletonList(
                                    new Row(tr(R.string.identity_browser_back),()->showNode(m.node,g,onBack))));
                        } else showNode(m.node,g,onBack);
                    });
                }).show();
    }
}
