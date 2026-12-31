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
import io.mrarm.irc.identity.IdentityArchiveV2Schema;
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
    private static final int PAGE=50;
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
        Row(String text,Runnable action) {this(text,null,null,null,null,null,action);}
        Row(String text,String nick,String ident,String host,String account,String details,Runnable action) {
            this.text=text;this.nick=nick;this.ident=ident;this.host=host;
            this.account=account;this.details=details;this.action=action;
        }
        boolean identity() {return nick!=null||account!=null;}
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
    static boolean hasValue(String value) {return value!=null&&!value.isEmpty();}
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
            if(row.action!=null) {selectable(label);label.setOnClickListener(v->row.action.run());}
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

        LinearLayout fields=new LinearLayout(this);fields.setOrientation(LinearLayout.VERTICAL);
        if(row.nick!=null) {
            line(fields);copyField(fields,R.string.identity_browser_field_nick,shown(row.nick),row.nick);
            line(fields);copyField(fields,R.string.identity_browser_field_ident,shown(row.ident),row.ident);
            line(fields);copyField(fields,R.string.identity_browser_field_host,shown(row.host),row.host);
        }
        line(fields);copyField(fields,R.string.identity_browser_field_account,accountLabel(row.account),
                authenticated(row.account)?row.account:null);
        if(row.action!=null) {
            Button details=new Button(this);details.setAllCaps(false);
            details.setText(R.string.identity_browser_details_action);
            details.setOnClickListener(v->row.action.run());fields.addView(details);
        }
        card.addView(fields);
        if(row.details!=null&&!row.details.isEmpty()) {
            line(card);TextView dates=text(row.details,12,secondary,false);
            dates.setPadding(0,dp(8),dp(4),dp(2));card.addView(dates);
        }
        Runnable refresh=()->{
            fields.setVisibility(row.expanded?View.VISIBLE:View.GONE);
            expand.setRotation(row.expanded?180f:0f);
            expand.setContentDescription(tr(row.expanded?R.string.identity_browser_collapse_card:R.string.identity_browser_expand_card));
        };
        View.OnClickListener toggle=v->{row.expanded=!row.expanded;refresh.run();};
        heading.setOnClickListener(toggle);title.setOnClickListener(toggle);expand.setOnClickListener(toggle);
        refresh.run();AppFontManager.applyToHierarchy(card);return card;
    }
    private void copyField(LinearLayout parent,int labelId,String display,String raw) {
        LinearLayout row=new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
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
        load(g,a->a.searchConsolidated(network,f,q,exact,from,PAGE),result->{
            List<Row> data=new ArrayList<>();
            for(IdentityArchive.ConsolidatedSnapshot identity:result.identities) {
                String nick=identity.value(IdentityArchiveV2Schema.VALUE_NICK);
                String ident=identity.value(IdentityArchiveV2Schema.VALUE_IDENT);
                String host=identity.value(IdentityArchiveV2Schema.VALUE_HOST);
                String account=identity.value(IdentityArchiveV2Schema.VALUE_ACCOUNT);
                String title=!nick.isEmpty()?nick:!account.isEmpty()?account:!ident.isEmpty()?ident:host;
                data.add(new Row(shown(title),nick,ident,host,account,
                        networkDetails(identity.network)+dates(identity.lastSeen*1000L,identity.lastSeen*1000L),
                        ()->showConsolidatedIdentity(identity.id,g,this::returnToSearch)));
            }
            if(from>0)data.add(new Row(tr(R.string.identity_browser_previous),()->searchPage(from-PAGE)));
            if(result.more)data.add(new Row(tr(R.string.identity_browser_next),()->searchPage(from+PAGE)));
            int count=result.identities.size();
            String summary=count==0?tr(R.string.identity_browser_no_results)
                    :tr(R.string.identity_browser_results,count);
            if(from>0||result.more)summary+=" · "+tr(R.string.identity_browser_page_short,from/PAGE+1);
            render(summary,data);
        });
    }

    private void showConsolidatedIdentity(long id,long g,Runnable back) {
        showDetails(back);
        load(g,a->a.readConsolidatedIdentity(id),identity->{
            if(identity==null) {render(tr(R.string.identity_browser_changed),Collections.emptyList());return;}
            List<Row> data=new ArrayList<>();
            data.add(new Row(networkDetails(identity.network)+dates(identity.lastSeen*1000L,identity.lastSeen*1000L),null));
            for(IdentityArchive.ConsolidatedValue value:identity.values) {
                String label=valueLabel(value.type);
                data.add(new Row(label+": "+shown(value.value),
                        ()->confirmRemoveValue(id,value,g,back)));
            }
            render("",data);
        });
    }

    private String valueLabel(int type) {
        switch(type) {
            case IdentityArchiveV2Schema.VALUE_NICK:return tr(R.string.identity_browser_field_nick);
            case IdentityArchiveV2Schema.VALUE_IDENT:return tr(R.string.identity_browser_field_ident);
            case IdentityArchiveV2Schema.VALUE_HOST:return tr(R.string.identity_browser_field_host);
            case IdentityArchiveV2Schema.VALUE_ACCOUNT:return tr(R.string.identity_browser_field_account);
            case IdentityArchiveV2Schema.VALUE_PROVIDER:return tr(R.string.identity_browser_value_provider);
            case IdentityArchiveV2Schema.VALUE_IP1:return tr(R.string.identity_browser_value_ip1);
            default:return tr(R.string.identity_browser_value_realname);
        }
    }

    private void confirmRemoveValue(long id,IdentityArchive.ConsolidatedValue value,long g,Runnable back) {
        new AlertDialog.Builder(context).setTitle(R.string.identity_browser_remove_value)
                .setMessage(tr(R.string.identity_browser_remove_value_confirm)+"\n\n"+shown(value.value))
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(R.string.identity_browser_remove_value,(d,w)->load(g,
                        a->a.removeConsolidatedValue(id,value.type,value.value),removed->{
                            if(removed)showConsolidatedIdentity(id,g,back);
                            else render(tr(R.string.identity_browser_changed),Collections.emptyList());
                        })).show();
    }

}
