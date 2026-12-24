package io.mrarm.irc.dialog;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MenuItem;
import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Typeface;
import android.view.ViewGroup;
import android.widget.Toast;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.activity.OnBackPressedCallback;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import io.mrarm.irc.ThemedActivity;
import io.mrarm.irc.util.AppFontManager;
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
public final class IdentityArchiveBrowser extends ThemedActivity {
    private static final int PAGE=50, DETAIL_LIMIT=128;
    private static final long DAY_MS=86_400_000L;
    private static final String EXTRA_NETWORK="archive_network", EXTRA_NICK="archive_nick";
    private Context context;
    private String network;
    private LinearLayout searchControls;
    private EditText query;
    private ImageButton search;
    private CheckBox exactMatch;
    private boolean lastExact;
    private TextView status;
    private ListView list;
    private Runnable detailsBack;
    private final List<Button> filters=new ArrayList<>();
    private int selectedField;
    private int background,primary,secondary,surface,outline,highlight;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final List<Row> rows=new ArrayList<>();
    private ArrayAdapter<Row> adapter;
    private int sequence,offset;
    private String lastQuery="";
    private IdentityArchive.SearchField lastField=IdentityArchive.SearchField.NICK;

    private static final class Row {
        final String text,nick,ident,host,account,details;
        final Runnable action;
        boolean expanded;
        List<IdentityArchive.Mask> observations;
        String archiveNetwork;
        Row(String text,Runnable action) {this(text,null,null,null,null,null,action);}
        Row(String text,String nick,String ident,String host,String account,String details,Runnable action) {
            this.text=text;this.nick=nick;this.ident=ident;this.host=host;
            this.account=account;this.details=details;this.action=action;
        }
        boolean identity() {return nick!=null||account!=null;}
    }
    private static final class NodeData {
        final IdentityArchive.Snapshot snapshot;
        final IdentityArchive.MembershipPage memberships;
        final List<IdentityArchive.Mask> masks;
        final java.util.Map<Long,IdentityArchive.Mask> linkedMasks;
        NodeData(IdentityArchive.Snapshot snapshot,IdentityArchive.MembershipPage memberships,
                 List<IdentityArchive.Mask> masks,java.util.Map<Long,IdentityArchive.Mask> linkedMasks) {
            this.snapshot=snapshot;this.memberships=memberships;this.masks=masks;
            this.linkedMasks=linkedMasks;
        }
    }
    private static final class RelatedData {
        final IdentityArchive.Candidates candidates;
        final List<IdentityArchive.Snapshot> nodes;
        final int total;
        RelatedData(IdentityArchive.Candidates candidates,List<IdentityArchive.Snapshot> nodes,int total) {
            this.candidates=candidates;this.nodes=nodes;this.total=total;
        }
    }
    private static final class StaleArchive extends RuntimeException {}

    public static void show(Context context,String network,String initialNick) {
        if(context==null)return;
        Intent intent=new Intent(context,IdentityArchiveBrowser.class)
                .putExtra(EXTRA_NETWORK,network).putExtra(EXTRA_NICK,initialNick);
        if(!(context instanceof android.app.Activity))intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    /** Shared explicit reset: command and Storage settings use the same operation. */
    public static void confirmReset(Context context,Runnable completed) {
        new AlertDialog.Builder(context)
                .setTitle(R.string.identity_archive_clear)
                .setMessage(R.string.identity_browser_reset_confirm)
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(R.string.action_delete,(d,w)->AppExecutors.IO.execute(()->{
                    boolean success;
                    try {success=IdentityArchive.get(context).clear();}
                    catch(RuntimeException e) {success=false;}
                    final boolean ok=success;
                    new Handler(Looper.getMainLooper()).post(()->{
                        Toast.makeText(context,ok?R.string.identity_archive_done:R.string.identity_archive_failed,
                                Toast.LENGTH_LONG).show();
                        if(completed!=null)completed.run();
                    });
                })).show();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        context=this;
        String scope=getIntent().getStringExtra(EXTRA_NETWORK);
        network=scope==null||scope.isEmpty()?null:scope;
        setTitle(R.string.identity_browser_title);
        if(getSupportActionBar()!=null)getSupportActionBar().setDisplayHomeAsUpEnabled(true);

        TextView probe=new TextView(this);
        primary=themeColor(android.R.attr.textColorPrimary,probe.getCurrentTextColor());
        background=themeColor(android.R.attr.colorBackground,Color.BLACK);
        // Derive every surface from the current theme, including custom presets.
        secondary=ColorUtils.blendARGB(background,primary,.76f);
        surface=ColorUtils.blendARGB(background,primary,.065f);
        outline=ColorUtils.blendARGB(background,primary,.22f);
        int accent=themeColor(androidx.appcompat.R.attr.colorAccent,primary);
        highlight=ColorUtils.blendARGB(surface,accent,.19f);

        LinearLayout root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12),dp(8),dp(12),0);
        root.setBackgroundColor(background);
        root.setFocusableInTouchMode(true);

        searchControls=new LinearLayout(this);
        searchControls.setOrientation(LinearLayout.VERTICAL);
        HorizontalScrollView filterScroll=new HorizontalScrollView(this);
        filterScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout filterRow=new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] baseLabels=getResources().getStringArray(R.array.identity_browser_fields);
        String[] labels=java.util.Arrays.copyOf(baseLabels,baseLabels.length+1);
        labels[baseLabels.length]=tr(R.string.identity_browser_all_fields);
        for(int i=0;i<labels.length;i++) {
            final int choice=i;
            Button chip=new Button(this);
            chip.setText(labels[i]);chip.setAllCaps(false);chip.setTextSize(14);
            chip.setMinHeight(dp(44));chip.setMinimumHeight(dp(44));
            chip.setMinWidth(0);chip.setMinimumWidth(0);
            chip.setPadding(dp(15),0,dp(15),0);
            LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,dp(44));
            cp.setMarginEnd(dp(6));filterRow.addView(chip,cp);filters.add(chip);
            chip.setOnClickListener(v->{
                if(selectedField==choice)return;
                selectField(choice);
                if(query.length()>0)submit();
            });
        }
        filterScroll.addView(filterRow);
        searchControls.addView(filterScroll);
        selectField(0);

        LinearLayout input=new LinearLayout(this);
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setBackground(rounded(surface,outline,12));
        LinearLayout.LayoutParams ip=new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
        ip.topMargin=dp(10);ip.bottomMargin=dp(6);
        searchControls.addView(input,ip);
        search=iconButton(R.drawable.ic_search_white,tr(R.string.identity_browser_search));
        search.setOnClickListener(v->submit());
        input.addView(search,new LinearLayout.LayoutParams(dp(48),dp(48)));
        query=new EditText(this);
        query.setHint(R.string.identity_browser_query);
        query.setSingleLine(true);
        query.setTextSize(16);
        query.setBackground(null);
        query.setPadding(0,dp(8),0,dp(8));
        query.setTextColor(primary);query.setHintTextColor(secondary);
        query.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        query.setContentDescription(tr(R.string.identity_browser_query));
        input.addView(query,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1));
        ImageButton clear=iconButton(R.drawable.ic_close,tr(R.string.identity_browser_clear_search));
        clear.setOnClickListener(v->{
            query.setText("");lastQuery="";offset=0;++sequence;
            render(searchIntro(),Collections.emptyList());query.requestFocus();
        });
        input.addView(clear,new LinearLayout.LayoutParams(dp(48),dp(48)));
        exactMatch=new CheckBox(this);
        exactMatch.setText(R.string.identity_browser_exact_match);
        exactMatch.setTextColor(primary);
        exactMatch.setOnCheckedChangeListener((button,checked)->{if(query.length()>0)submit();});
        searchControls.addView(exactMatch);
        root.addView(searchControls);
        status=new TextView(this);
        status.setTextColor(secondary);
        status.setTextSize(14);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(dp(2),dp(8),dp(2),dp(8));
        root.addView(status);

        list=new ListView(this);
        list.setDivider(new ColorDrawable(Color.TRANSPARENT));list.setDividerHeight(dp(8));
        list.setClipToPadding(false);list.setItemsCanFocus(true);
        list.setPadding(0,0,0,dp(8));
        adapter=new ArrayAdapter<Row>(this,android.R.layout.simple_list_item_1,new ArrayList<Row>()) {
            @Override public View getView(int position,View convertView,ViewGroup parent) {
                Row row=getItem(position);
                return row==null?new View(getContext()):resultCard(row);
            }
        };
        list.setAdapter(adapter);
        root.addView(list,new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,0,1));
        query.setOnEditorActionListener((v,action,event)->{
            if(action==EditorInfo.IME_ACTION_SEARCH) {submit();return true;}
            return false;
        });
        setContentView(root);
        // Keep the result list clear of navigation bars; ThemedActivity handles
        // the action-bar overlap separately. Do not add a second top inset.
        ViewCompat.setOnApplyWindowInsetsListener(list,(v,insets)->{
            int bottom=insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;
            v.setPadding(0,0,0,dp(8)+bottom);
            return insets;
        });
        getOnBackPressedDispatcher().addCallback(this,new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {navigateBack();}
        });
        root.requestFocus();
        showSearchControls();
        render(searchIntro(),Collections.emptyList());
        if(state!=null) {
            selectField(Math.max(0,Math.min(filters.size()-1,state.getInt("field"))));
            query.setText(state.getString("query",""));
            lastQuery=state.getString("lastQuery","");
            lastExact=state.getBoolean("lastExact",false);
            exactMatch.setOnCheckedChangeListener(null);
            exactMatch.setChecked(state.getBoolean("exact",false));
            exactMatch.setOnCheckedChangeListener((button,checked)->{if(query.length()>0)submit();});
            lastField=IdentityArchive.SearchField.values()[Math.max(0,Math.min(filters.size()-1,
                    state.getInt("lastField")))];
            if(!lastQuery.isEmpty())searchPage(state.getInt("offset"));
        } else {
            String initial=getIntent().getStringExtra(EXTRA_NICK);
            if(initial!=null&&!initial.isEmpty()) {query.setText(initial);submit();}
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("query",query.getText().toString());
        out.putBoolean("exact",exactMatch.isChecked());out.putBoolean("lastExact",lastExact);
        out.putInt("field",selectedField);out.putString("lastQuery",lastQuery);
        out.putInt("lastField",lastField.ordinal());out.putInt("offset",offset);
        super.onSaveInstanceState(out);
    }

    @Override public boolean onOptionsItemSelected(MenuItem item) {
        if(item.getItemId()==android.R.id.home) {navigateBack();return true;}
        return super.onOptionsItemSelected(item);
    }
    private void navigateBack() {
        if(detailsBack!=null)detailsBack.run();else finish();
    }

    private int themeColor(int attr,int fallback) {
        android.content.res.TypedArray array=obtainStyledAttributes(new int[]{attr});
        try {return array.getColor(0,fallback);} finally {array.recycle();}
    }
    private GradientDrawable rounded(int fill,int border,int radius) {
        GradientDrawable shape=new GradientDrawable();
        shape.setColor(fill);shape.setCornerRadius(dp(radius));shape.setStroke(dp(1),border);
        return shape;
    }
    private void selectable(View view) {
        TypedValue value=new TypedValue();
        if(getTheme().resolveAttribute(android.R.attr.selectableItemBackground,value,true)
                && value.resourceId!=0)view.setBackgroundResource(value.resourceId);
    }
    private ImageButton iconButton(int drawable,String description) {
        ImageButton icon=new ImageButton(this);
        icon.setImageResource(drawable);icon.setColorFilter(primary);
        icon.setContentDescription(description);
        icon.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        icon.setPadding(dp(12),dp(12),dp(12),dp(12));
        selectable(icon);
        return icon;
    }
    private void selectField(int selected) {
        selectedField=selected;
        for(int i=0;i<filters.size();i++) {
            Button chip=filters.get(i);
            boolean active=i==selected;
            chip.setSelected(active);
            chip.setTextColor(primary);
            chip.setTypeface(null,active?Typeface.BOLD:Typeface.NORMAL);
            chip.setBackground(new RippleDrawable(ColorStateList.valueOf(outline),
                    rounded(active?highlight:surface,active?secondary:outline,24),null));
        }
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
        return IdentityArchiveSettings.isEnabled(context)?"":tr(R.string.identity_browser_disabled);
    }
    private boolean authenticated(String account) {
        return account!=null&&!account.isEmpty()&&!"*".equals(account)&&!"0".equals(account);
    }
    private String accountLabel(String account) {
        if("*".equals(account)||"0".equals(account))return tr(R.string.identity_browser_logged_out);
        return shown(account);
    }
    private String dates(long first,long last) {
        return first==last?date(first):tr(R.string.identity_browser_dates,date(first),date(last));
    }
    private String networkDetails(String value) {
        // Only cross-network searches need a network label to disambiguate results.
        return network==null?scope(value)+"\n":"";
    }
    private Row maskRow(IdentityArchive.Mask m,String scope,String extra,Runnable action) {
        return new Row(shown(m.nick),m.nick,m.ident,m.host,m.account==null?"":m.account,
                networkDetails(scope)+dates(m.firstSeen,m.lastSeen)
                        +(extra==null||extra.isEmpty()?"":"\n"+extra),action);
    }
    private Row accountRow(IdentityArchive.AccountAnchor a,Runnable action) {
        return new Row(a.account,null,null,null,a.account,networkDetails(a.network)
                +dates(a.firstSeen,a.lastSeen),action);
    }
    static boolean hasValue(String value) {return value!=null&&!value.isEmpty();}
    static String fullMask(String nick,String ident,String host) {
        return hasValue(nick)&&hasValue(ident)&&hasValue(host)?nick+"!"+ident+"@"+host:null;
    }
    private TextView text(String value,int size,int color,boolean bold) {
        TextView v=new TextView(this);
        v.setText(value);v.setTextSize(size);v.setTextColor(color);
        if(bold)v.setTypeface(null,Typeface.BOLD);
        return v;
    }
    private void line(LinearLayout parent) {
        View divider=new View(this);divider.setBackgroundColor(outline);
        parent.addView(divider,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,dp(1)));
    }
    private View resultCard(Row row) {
        LinearLayout card=new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12),dp(6),dp(8),dp(8));
        card.setBackground(rounded(surface,outline,14));
        if(!row.identity()) {
            TextView label=text(row.text,15,primary,false);
            label.setPadding(dp(2),dp(10),dp(6),dp(10));
            card.addView(label);
            if(row.action!=null) {
                selectable(label);label.setOnClickListener(v->row.action.run());
            }
            AppFontManager.applyToHierarchy(card);
            return card;
        }

        LinearLayout heading=new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView title=text(row.text,17,primary,true);
        title.setPadding(0,dp(8),0,dp(8));
        heading.addView(title,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1));
        ImageButton expand=iconButton(R.drawable.ic_expand,
                tr(row.expanded?R.string.identity_browser_collapse_card:R.string.identity_browser_expand_card));
        heading.addView(expand,new LinearLayout.LayoutParams(dp(48),dp(48)));
        card.addView(heading);
        if(hasValue(row.nick))copyOnHold(title,row.nick);
        else if(authenticated(row.account))copyOnHold(title,row.account);

        LinearLayout fields=new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        if(row.observations!=null) {
            groupField(row,fields,R.string.identity_browser_field_nick,row.observations,0);
            groupField(row,fields,R.string.identity_browser_field_ident,row.observations,1);
            groupField(row,fields,R.string.identity_browser_field_host,row.observations,2);
            groupField(row,fields,R.string.identity_browser_field_account,row.observations,3);
            groupField(row,fields,R.string.identity_browser_field_mask,row.observations,4);
        } else {
            if(row.nick!=null) {
                line(fields);
                copyField(fields,R.string.identity_browser_field_nick,shown(row.nick),row.nick,false);
                line(fields);
                copyField(fields,R.string.identity_browser_field_ident,shown(row.ident),row.ident,false);
                line(fields);
                copyField(fields,R.string.identity_browser_field_host,shown(row.host),row.host,false);
            }
            line(fields);
            copyField(fields,R.string.identity_browser_field_account,accountLabel(row.account),
                    authenticated(row.account)?row.account:null,false);
            if(row.nick!=null) {
                String mask=fullMask(row.nick,row.ident,row.host);
                line(fields);
                copyField(fields,R.string.identity_browser_field_mask,
                        mask==null?tr(R.string.identity_browser_mask_unavailable):mask,mask,true);
            }
        }
        if(row.action!=null) {
            Button related=new Button(this);
            related.setAllCaps(false);
            related.setText(row.nick!=null?R.string.identity_browser_details_action:
                    R.string.identity_browser_find_account_observations);
            related.setOnClickListener(v->row.action.run());
            fields.addView(related);
        }
        card.addView(fields);
        if(row.details!=null&&!row.details.isEmpty()) {
            line(card);
            TextView dates=text(row.details,12,secondary,false);
            dates.setPadding(0,dp(8),dp(4),dp(2));card.addView(dates);
        }
        Runnable refresh=()->{
            fields.setVisibility(row.expanded?View.VISIBLE:View.GONE);
            expand.setRotation(row.expanded?180f:0f);
            expand.setContentDescription(tr(row.expanded?R.string.identity_browser_collapse_card:
                    R.string.identity_browser_expand_card));
        };
        View.OnClickListener toggle=v->{row.expanded=!row.expanded;refresh.run();};
        heading.setOnClickListener(toggle);title.setOnClickListener(toggle);expand.setOnClickListener(toggle);
        refresh.run();
        AppFontManager.applyToHierarchy(card);
        return card;
    }
    private void groupField(Row owner,LinearLayout parent,int labelId,List<IdentityArchive.Mask> masks,int field) {
        java.util.LinkedHashMap<String,Long> values=new java.util.LinkedHashMap<>();
        for(IdentityArchive.Mask mask:masks) {
            String value=field==0?mask.nick:field==1?mask.ident:field==2?mask.host:
                    field==3?(authenticated(mask.account)?mask.account:null):fullMask(mask.nick,mask.ident,mask.host);
            if(!hasValue(value))continue;
            Long previous=values.get(value);
            if(previous==null||mask.lastSeen>previous)values.put(value,mask.lastSeen);
        }
        line(parent);
        if(values.isEmpty()) {copyField(parent,labelId,tr(R.string.identity_browser_unknown),null,field==4);return;}
        LinearLayout group=new LinearLayout(this);group.setOrientation(LinearLayout.VERTICAL);
        LinearLayout heading=new LinearLayout(this);heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView label=text(tr(labelId),13,secondary,true);
        label.setPadding(dp(3),dp(5),dp(5),dp(5));
        heading.addView(label,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1));
        LinearLayout entries=new LinearLayout(this);entries.setOrientation(LinearLayout.VERTICAL);
        int index=0;
        for(java.util.Map.Entry<String,Long> entry:values.entrySet()) {
            LinearLayout item=new LinearLayout(this);item.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout description=new LinearLayout(this);description.setOrientation(LinearLayout.VERTICAL);
            TextView value=text(entry.getKey(),15,primary,false);
            value.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
            description.addView(value);
            if(entry.getValue()>0)description.addView(text(date(entry.getValue()),12,secondary,false));
            item.addView(description,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1));
            ImageButton copy=iconButton(R.drawable.ic_content_copy,tr(R.string.identity_browser_copy_field,tr(labelId)));
            copy.setOnClickListener(v->copyValue(entry.getKey()));
            item.addView(copy,new LinearLayout.LayoutParams(dp(48),dp(48)));
            ImageButton moderate=iconButton(R.drawable.ic_operator_actions,tr(R.string.operator_actions));
            boolean usable=field==3?OperatorCommandComposer.observedAccount(entry.getKey())
                    :OperatorCommandComposer.archiveMask(field,entry.getKey())!=null;
            moderate.setEnabled(usable);moderate.setAlpha(usable?1f:.3f);
            if(usable)moderate.setOnClickListener(v->openArchiveModeration(owner,field,entry.getKey()));
            item.addView(moderate,new LinearLayout.LayoutParams(dp(48),dp(48)));
            if(index++==0)group.addView(item);else entries.addView(item);
        }
        if(values.size()>1) {
            ImageButton expand=iconButton(R.drawable.ic_expand,tr(R.string.identity_browser_expand_card));
            heading.addView(expand,new LinearLayout.LayoutParams(dp(48),dp(48)));
            entries.setVisibility(View.GONE);
            expand.setOnClickListener(v->{boolean open=entries.getVisibility()!=View.VISIBLE;
                entries.setVisibility(open?View.VISIBLE:View.GONE);expand.setRotation(open?180f:0f);
                expand.setContentDescription(tr(open?R.string.identity_browser_collapse_card:R.string.identity_browser_expand_card));});
        }
        group.addView(entries);
        group.addView(heading,0);
        parent.addView(group);
    }

    private void openArchiveModeration(Row row,int field,String value) {
        final boolean account=field==3;
        String mask=account?null:OperatorCommandComposer.archiveMask(field,value);
        String nick=field==0?value:field==4?value.substring(0,value.indexOf('!')):row.nick;
        if(!hasValue(row.archiveNetwork)||OperatorCommandComposer.archiveMask(0,nick)==null
                ||(account?!OperatorCommandComposer.observedAccount(value):mask==null))return;
        List<io.mrarm.irc.ServerConnectionInfo> servers=new ArrayList<>();
        List<String> channels=new ArrayList<>(),labels=new ArrayList<>();
        for(io.mrarm.irc.ServerConnectionInfo server:io.mrarm.irc.ServerConnectionManager.getInstance(context).getConnections()) {
            if(!server.isConnected()||!row.archiveNetwork.equals(server.getIdentityArchiveNetwork())
                    ||!(server.getApiInstance() instanceof io.mrarm.chatlib.irc.IRCConnection))continue;
            io.mrarm.chatlib.irc.IRCConnection api=(io.mrarm.chatlib.irc.IRCConnection)server.getApiInstance();
            if(account) {
                io.mrarm.chatlib.irc.ServerSupportList support=api.getServerConnectionData().getSupportList();
                OperatorCommandComposer.Dialect dialect=new OperatorCommandComposer.Dialect(support.getExtban(),support.getAccountExtban());
                if(!dialect.supportsMatching('R'))continue;
            }
            for(String channel:api.getServerConnectionData().getJoinedChannelList()) {
                if(!UserBottomSheetDialog.hasOperatorPrivileges(server,channel))continue;
                servers.add(server);channels.add(channel);labels.add(server.getName()+" · "+channel);
            }
        }
        if(labels.isEmpty()) {Toast.makeText(context,R.string.operator_no_eligible_channels,Toast.LENGTH_LONG).show();return;}
        java.util.function.IntConsumer open=position->{
            io.mrarm.irc.ServerConnectionInfo server=servers.get(position);
            String channel=channels.get(position);
            if(!server.isConnected()||!row.archiveNetwork.equals(server.getIdentityArchiveNetwork())
                    ||!(server.getApiInstance() instanceof io.mrarm.chatlib.irc.IRCConnection)
                    ||!UserBottomSheetDialog.hasOperatorPrivileges(server,channel)) {
                Toast.makeText(context,R.string.operator_seq_stale,Toast.LENGTH_LONG).show();return;
            }
            new OperatorActionsComposerDialog(context,server,channel,nick,null,null,null,
                    account?value:null,null,false).showArchiveDraft(mask,account);
        };
        if(labels.size()==1)open.accept(0);
        else new AlertDialog.Builder(context).setTitle(R.string.operator_choose_channel)
                .setItems(labels.toArray(new String[0]),(dialog,index)->open.accept(index))
                .setNegativeButton(R.string.action_cancel,null).show();
    }

    private void copyField(LinearLayout parent,int labelId,String display,String raw,boolean mask) {
        LinearLayout row=new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        if(mask)row.setBackground(rounded(highlight,outline,8));
        TextView label=text(tr(labelId),13,secondary,true);
        label.setPadding(dp(3),dp(5),dp(5),dp(5));
        // Vertical label + value uses the available width even in narrow
        // split-screen or enlarged font layouts; the copy target stays 48dp.
        LinearLayout words=new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(label);
        TextView value=text(display,15,primary,false);
        value.setPadding(dp(3),0,dp(5),dp(6));
        value.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        words.addView(value,new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(words,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1));
        ImageButton button=iconButton(R.drawable.ic_content_copy,tr(R.string.identity_browser_copy_field,tr(labelId)));
        row.addView(button,new LinearLayout.LayoutParams(dp(48),dp(48)));
        boolean valid=hasValue(raw);
        button.setEnabled(valid);
        button.setAlpha(valid?1f:.3f);
        if(valid) {
            button.setOnClickListener(v->copyValue(raw));
            copyOnHold(label,raw);copyOnHold(value,raw);copyOnHold(words,raw);
        }
        parent.addView(row,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
    }
    private boolean copyValue(String value) {
        if(!hasValue(value))return false;
        ClipboardManager clipboard=(ClipboardManager)getSystemService(Context.CLIPBOARD_SERVICE);
        if(clipboard==null)return false;
        clipboard.setPrimaryClip(ClipData.newPlainText(tr(R.string.identity_browser_title),value));
        Toast.makeText(this,R.string.identity_browser_copied,Toast.LENGTH_SHORT).show();
        return true;
    }
    private void copyOnHold(View view,String value) {
        if(hasValue(value))view.setOnLongClickListener(v->copyValue(value));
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
    private String membershipText(IdentityArchive.Membership m,IdentityArchive.Mask linked) {
        String detail;
        if(m.other==0) detail=IdentityArchive.describeKey(m.kind,m.key);
        else if(linked==null) detail=tr(R.string.identity_browser_link_unavailable);
        else {
            String mask=fullMask(linked.nick,linked.ident,linked.host);
            detail=tr(R.string.identity_browser_linked_mask,mask==null?shown(linked.nick):mask)
                    +"\n"+tr(R.string.identity_browser_account_value,accountLabel(linked.account));
        }
        // Links are undirected. Never label the other observation as the
        // previous account or infer a login/logout direction from its ID.
        return (m.blocked?tr(R.string.identity_browser_blocked):tr(R.string.identity_browser_active))
                +" · "+kind(m.kind)+"\n"+detail+"\n"+tr(R.string.identity_browser_last,date(m.lastSeen));
    }
    private void showSearchControls() {
        searchControls.setVisibility(View.VISIBLE);
        detailsBack=null;
    }
    private void showDetails(Runnable onBack) {
        searchControls.setVisibility(View.GONE);
        detailsBack=onBack;
    }
    private void render(String text,List<Row> result) {
        status.setText(text);
        status.setVisibility(text.isEmpty()?View.GONE:View.VISIBLE);
        rows.clear();rows.addAll(result);
        // Open the first identity card. Remaining results can be expanded
        // independently, without changing their actual observation IDs.
        for(Row row:rows)if(row.identity()) {row.expanded=true;break;}
        adapter.setNotifyOnChange(false);
        adapter.clear();
        adapter.addAll(rows);
        adapter.notifyDataSetChanged();
        list.setSelection(0);
        search.setEnabled(true);
    }
    private boolean alive() {
        return !isFinishing()&&!isDestroyed();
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
        IdentityArchive.SearchField f=IdentityArchive.SearchField.values()[selectedField];
        if(q.isEmpty()||q.length()>((f==IdentityArchive.SearchField.HOST||f==IdentityArchive.SearchField.ALL)?192:64)
                ||q.matches(".*[\\s\\p{Cntrl}].*")) {
            query.setError(tr(R.string.identity_browser_invalid_query));return;
        }
        InputMethodManager keyboard=(InputMethodManager)context.getSystemService(Context.INPUT_METHOD_SERVICE);
        if(keyboard!=null)keyboard.hideSoftInputFromWindow(query.getWindowToken(),0);
        query.clearFocus();
        lastQuery=q;lastField=f;lastExact=exactMatch.isChecked();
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
        boolean exact=lastExact;
        load(g,a->a.searchGrouped(network,f,q,System.currentTimeMillis(),from,PAGE,exact),result->{
            List<Row> data=new ArrayList<>();
            for(IdentityArchive.IdentityGroup group:result.groups) {
                if(group.node==0) {
                    IdentityArchive.AccountAnchor account=group.account;
                    data.add(accountRow(account,()->showAccount(account.id,g)));
                } else {
                    IdentityArchive.Mask mask=group.observations.get(0);
                    long first=Long.MAX_VALUE,last=0;
                    for(IdentityArchive.Mask observation:group.observations) {
                        first=Math.min(first,observation.firstSeen);last=Math.max(last,observation.lastSeen);
                    }
                    Row row=new Row(shown(mask.nick),mask.nick,mask.ident,mask.host,
                            mask.account==null?"":mask.account,networkDetails(group.network)+dates(first,last),
                            ()->showNode(group.node,g,this::returnToSearch));
                    row.observations=group.observations;row.archiveNetwork=group.network;data.add(row);
                }
            }
            if(from>0)data.add(new Row(tr(R.string.identity_browser_previous),()->searchPage(from-PAGE)));
            if(result.more)data.add(new Row(tr(R.string.identity_browser_next),()->searchPage(from+PAGE)));
            int count=result.groups.size();
            String summary=count==0?tr(R.string.identity_browser_no_results)
                    :tr(R.string.identity_browser_results,count);
            if(from>0||result.more)summary+=" · "+tr(R.string.identity_browser_page_short,from/PAGE+1);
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
            data.add(accountRow(account,null));
            data.add(new Row(tr(R.string.identity_browser_find_account_observations),()->{
                selectField(IdentityArchive.SearchField.ACCOUNT.ordinal());
                query.setText(account.account);submit();
            }));
            render("",data);
        });
    }
    private void showNode(long id,long g,Runnable onBack) {
        showNode(id,g,onBack,0);
    }

    private void showNode(long id,long g,Runnable onBack,int offset) {
        showDetails(onBack);
        load(g,a->{
            long now=System.currentTimeMillis();
            IdentityArchive.Snapshot s=a.readIdentity(id);
            if(s==null)return null;
            long cutoff=now-IdentityArchiveSettings.retentionDays(context)*DAY_MS;
            List<IdentityArchive.Mask> masks=new ArrayList<>();
            if(a.retained(id))masks.addAll(s.masks);
            else for(IdentityArchive.Mask m:s.masks)if(m.lastSeen>=cutoff)masks.add(m);
            if(masks.isEmpty())return null;
            IdentityArchive.MembershipPage memberships=a.inspectMemberships(id,now,offset,DETAIL_LIMIT);
            java.util.Map<Long,IdentityArchive.Mask> linked=new java.util.HashMap<>();
            // Bounded by the existing membership page, entirely on the I/O
            // worker. The UI never exposes database IDs as identity values.
            for(IdentityArchive.Membership m:memberships.rows) {
                if(m.other==0||linked.containsKey(m.other))continue;
                IdentityArchive.Snapshot other=a.readIdentity(m.other);
                IdentityArchive.Mask newest=null;
                if(other!=null&&s.network.equals(other.network)) {
                    for(IdentityArchive.Mask mask:other.masks)
                        if((mask.lastSeen>=cutoff||a.retained(m.other))&&(newest==null||mask.lastSeen>newest.lastSeen))newest=mask;
                }
                linked.put(m.other,newest);
            }
            return new NodeData(s,memberships,masks,linked);
        },result->{
            if(result==null) {render(tr(R.string.identity_browser_changed),Collections.emptyList());return;}
            List<Row> data=new ArrayList<>();
            data.add(new Row(tr(R.string.identity_browser_related),()->showRelated(id,g,0)));
            for(IdentityArchive.Mask m:result.masks)data.add(maskRow(m,result.snapshot.network,null,null));
            data.add(new Row(tr(R.string.identity_browser_exclude)+" / "+tr(R.string.identity_browser_restore),
                    ()->showParameters(id,g,onBack,0)));
            if(!result.snapshot.complete)data.add(new Row(tr(R.string.identity_browser_masks_limited),null));
            if(result.memberships.rows.isEmpty())
                data.add(new Row(tr(R.string.identity_browser_no_evidence),null));
            else data.add(new Row(tr(R.string.identity_browser_evidence_help),null));
            for(IdentityArchive.Membership m:result.memberships.rows) {
                String description=membershipText(m,result.linkedMasks.get(m.other));
                data.add(new Row(description,m.parameterBlocked?null:()->confirmEdit(m,g,onBack,description)));
            }
            if(offset>0)data.add(new Row(tr(R.string.identity_browser_previous),()->showNode(id,g,onBack,offset-DETAIL_LIMIT)));
            if(!result.memberships.complete)
                data.add(new Row(tr(R.string.identity_browser_next),()->showNode(id,g,onBack,offset+DETAIL_LIMIT)));
            render(offset>0?tr(R.string.identity_browser_page_short,offset/DETAIL_LIMIT+1):"",data);
        });
    }
    private void showRelated(long id,long g,int offset) {
        showDetails(()->showNode(id,g,this::returnToSearch));
        load(g,a->{
            long now=System.currentTimeMillis();
            IdentityArchive.Candidates candidates=a.relatedComplete(id,now);
            List<IdentityArchive.Snapshot> nodes=new ArrayList<>();
            long cutoff=now-IdentityArchiveSettings.retentionDays(context)*DAY_MS;
            int total=0;
            for(long node:candidates.ids) {
                IdentityArchive.Snapshot s=a.readIdentity(node);
                if(s!=null&&!s.masks.isEmpty()&&(s.masks.get(0).lastSeen>=cutoff||a.retained(node))) {
                    if(total>=offset&&nodes.size()<PAGE)nodes.add(s);
                    total++;
                }
            }
            return new RelatedData(candidates,nodes,total);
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
                StringBuilder label=new StringBuilder();
                if(s.id==id)label.append(tr(R.string.identity_browser_selected));
                if(s.id!=id) {
                    List<String> reasons=new ArrayList<>();
                    for(IdentityArchive.Evidence edge:result.candidates.evidence)
                        if(edge.to==s.id) {
                            String reason=kind(edge.kind);
                            if(!edge.key.isEmpty())reason+=" ("+IdentityArchive.describeKey(edge.kind,edge.key)+")";
                            if(!reasons.contains(reason))reasons.add(reason);
                        }
                    if(!reasons.isEmpty())label.append(tr(R.string.identity_browser_path,
                            android.text.TextUtils.join("; ",reasons.subList(0,Math.min(3,reasons.size()))))
                            + (reasons.size()>3?" …":""));
                }
                data.add(maskRow(s.masks.get(0),s.network,label.toString(),
                        ()->showNode(s.id,g,()->showRelated(id,g,offset))));
            }
            if(offset>0)data.add(new Row(tr(R.string.identity_browser_previous),()->showRelated(id,g,offset-PAGE)));
            if(offset+PAGE<result.total)data.add(new Row(tr(R.string.identity_browser_next),()->showRelated(id,g,offset+PAGE)));
            String summary=tr(R.string.identity_browser_related_count,result.total);
            if(offset>0||offset+PAGE<result.total)summary+=" · "+tr(R.string.identity_browser_page_short,offset/PAGE+1);
            render(summary,data);
        });
    }
    private void showParameters(long id,long g,Runnable back,int offset){
        load(g,a->a.parameters(id,System.currentTimeMillis(),offset,PAGE+1),page->{
            boolean more=page.size()>PAGE;
            if(more)page.remove(PAGE);
            String[] labels=new String[page.size()];
            boolean[] excluded=new boolean[page.size()];
            String[] fields={tr(R.string.identity_browser_field_nick),tr(R.string.identity_browser_field_ident),
                    tr(R.string.identity_browser_field_host),tr(R.string.identity_kind_account),"Provider","IP1","IP2"};
            for(int i=0;i<page.size();i++){
                IdentityArchive.Parameter p=page.get(i);
                labels[i]=fields[p.field]+": "+p.value;excluded[i]=p.blocked;
            }
            AlertDialog.Builder dialog=new AlertDialog.Builder(context).setTitle(R.string.identity_browser_exclude)
                    .setMultiChoiceItems(labels,excluded,(d,i,value)->excluded[i]=value)
                    .setNegativeButton(android.R.string.cancel,null)
                    .setPositiveButton(android.R.string.ok,(d,w)->load(g,a->a.setParameters(id,g,page,excluded),
                            ok->{if(!ok)Toast.makeText(context,R.string.identity_browser_changed,Toast.LENGTH_SHORT).show();
                                showNode(id,g,back);}));
            if(more)dialog.setNeutralButton(R.string.identity_browser_next,(d,w)->showParameters(id,g,back,offset+PAGE));
            else if(offset>0)dialog.setNeutralButton(R.string.identity_browser_previous,(d,w)->showParameters(id,g,back,0));
            dialog.show();
        });
    }

    private void confirmEdit(IdentityArchive.Membership m,long g,Runnable onBack,String description) {
        new AlertDialog.Builder(context)
                .setTitle(m.blocked?R.string.identity_browser_restore:R.string.identity_browser_exclude)
                .setMessage(description+"\n\n"+tr(m.blocked?R.string.identity_browser_restore_confirm:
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
