package io.mrarm.irc.dialog;

import android.content.Context;
import android.content.DialogInterface;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.json.*;
import io.mrarm.chatlib.dto.ModeList;
import io.mrarm.chatlib.dto.NickWithPrefix;
import io.mrarm.chatlib.irc.IRCConnection;
import io.mrarm.chatlib.irc.IrcIdentityCache;
import io.mrarm.chatlib.irc.ServerSupportList;
import io.mrarm.irc.R;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.irc.config.OperatorReasonSettings;
import io.mrarm.irc.util.ChannelOperatorUtils;
import io.mrarm.irc.util.DefaultPreferences;
import io.mrarm.irc.view.DialogImeInsets;
import static io.mrarm.irc.dialog.OperatorCommandComposer.*;

/** Ordered native moderation actions; execution always requires confirmation. */
public final class OperatorActionsComposerDialog {
    private static final String PRESETS = "operator_sequence_presets_v1";
    private final Context context;
    private final ServerConnectionInfo connection;
    private final IRCConnection api;
    private final State state = new State();
    private final Dialect dialect;
    private final String extban, accountExtban;
    private final long registration;
    private final IrcIdentityCache.Identity observed;
    private final Object membership;
    private final boolean present;
    private final List<Action> actions = new ArrayList<>();
    private LinearLayout sequence, editor, modeRow;
    private ScrollView scroll;
    private Spinner reasonChoice;
    private EditText reasonText;
    private List<String> reasons;
    private int editingIndex=-1, linkedIndex=-1;
    private Supplier<Action> readAction;
    private EditText preview;
    private TextView warning;
    private Button execute, regenerate;
    private boolean updating, manual;

    public OperatorActionsComposerDialog(Context context, ServerConnectionInfo connection,
            String channel, String nick, String ident, String host, String realName,
            String account, String countryCode, boolean targetPresent) {
        this.context = context;
        this.connection = connection;
        present = targetPresent;
        state.channel = channel; state.nick = nick; state.ident = ident;
        state.host = host; state.realname = realName; state.account = account;
        if (countryCode != null && countryCode.matches("(?i)[A-Z]{2}") && !"XX".equalsIgnoreCase(countryCode))
            state.matchingValues.put('G', countryCode.toUpperCase(Locale.ROOT));
        api = (IRCConnection) connection.getApiInstance();
        ServerSupportList support = api.getServerConnectionData().getSupportList();
        extban = support.getExtban(); accountExtban = support.getAccountExtban();
        dialect = new Dialect(extban, accountExtban);
        registration = api.getServerConnectionData().getRegistrationTimeMillis();
        IrcIdentityCache cache = api.getServerConnectionData().getIdentityCache();
        observed = cache.get(nick); membership = cache.membershipToken(channel, nick);
        if (present && observed != null && membership != null) {
            if (state.ident == null) state.ident = observed.ident;
            if (state.host == null) state.host = observed.host;
            if (state.realname == null) state.realname = observed.realname;
            if (state.account == null && observed.accountKnown && observedAccount(observed.account))
                state.account = observed.account;
        }
        state.currentModes.putAll(currentModes());
    }

    private Map<Character,Boolean> currentModes() {
        Map<Character,Boolean> result = new LinkedHashMap<>();
        ServerSupportList s = api.getServerConnectionData().getSupportList();
        ModeList pm = s.getSupportedNickPrefixModes(), pp = s.getSupportedNickPrefixes();
        NickWithPrefix target = ChannelOperatorUtils.findMember(connection,state.channel,state.nick);
        for (int i=0;i<pm.length() && i<pp.length();i++)
            result.put(pm.get(i), hasPrefix(target,pp.get(i)));
        return result;
    }
    private static boolean hasPrefix(NickWithPrefix m,char p) {
        return m!=null && m.getNickPrefixes()!=null && m.getNickPrefixes().contains(p);
    }
    private List<String> memberModes() {
        List<String> modes = new ArrayList<>();
        if (!present) return modes;
        ServerSupportList s = api.getServerConnectionData().getSupportList();
        ModeList pm=s.getSupportedNickPrefixModes(), pp=s.getSupportedNickPrefixes();
        NickWithPrefix own=ChannelOperatorUtils.findMember(connection,state.channel,connection.getUserNick());
        boolean allowed=false;
        for(int i=0;i<pm.length() && i<pp.length();i++) {
            allowed |= hasPrefix(own,pp.get(i));
            if(allowed) { modes.add("+"+pm.get(i));modes.add("-"+pm.get(i)); }
        }
        return modes;
    }

    private String tr(int id) { return context.getString(id); }
    private int dp(int n) { return Math.round(context.getResources().getDisplayMetrics().density*n); }
    private void toast(String message) { Toast.makeText(context,message,Toast.LENGTH_LONG).show(); }
    private LinearLayout group(boolean horizontal) {
        LinearLayout l=new LinearLayout(context);
        l.setOrientation(horizontal?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        if(horizontal) l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    private TextView text(String value,int size) {
        TextView t=new TextView(context);t.setText(value);t.setTextSize(size);return t;
    }
    private void section(LinearLayout l,String title) {
        TextView t=text(title,14);t.setTypeface(null,android.graphics.Typeface.BOLD);
        t.setPadding(0,dp(8),0,dp(2));l.addView(t);
    }
    private Button button(LinearLayout row,String label,Runnable action) {
        Button b=new Button(context);b.setText(label);b.setAllCaps(false);b.setTextSize(12);
        b.setMinHeight(dp(44));b.setOnClickListener(v->action.run());
        row.addView(b,new LinearLayout.LayoutParams(0,-2,1));
        return b;
    }
    private EditText field(LinearLayout l,String hint,String value) {
        EditText e=new EditText(context);e.setSingleLine(true);e.setHint(hint);e.setText(value);l.addView(e);return e;
    }
    private Spinner select(LinearLayout l,String label,List<String> items,int index) {
        LinearLayout row=group(true);
        row.addView(text(label,12),new LinearLayout.LayoutParams(0,-2,1));
        Spinner s=new Spinner(context);
        ArrayAdapter<String> adapter=new ArrayAdapter<>(context,android.R.layout.simple_spinner_item,items);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(adapter);s.setSelection(Math.max(0,index));
        row.addView(s,new LinearLayout.LayoutParams(0,-2,2));l.addView(row);return s;
    }
    private void selectListener(Spinner s,Runnable r) {
        s.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(AdapterView<?> p) {}
            @Override public void onItemSelected(AdapterView<?> p,View v,int i,long id) { r.run(); }
        });
    }
    private static TextWatcher watch(Runnable r) {
        return new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,int st,int c,int a) {}
            @Override public void onTextChanged(CharSequence s,int st,int b,int c) { r.run(); }
            @Override public void afterTextChanged(Editable s) {}
        };
    }
    private void confirm(int message,Runnable r) {
        new AlertDialog.Builder(context).setMessage(message).setNegativeButton(R.string.action_cancel,null)
                .setPositiveButton(R.string.action_ok,(d,w)->r.run()).show();
    }
    private void menu(String title,String[] labels,Consumer<Integer> choose) {
        new AlertDialog.Builder(context).setTitle(title).setItems(labels,(d,i)->choose.accept(i))
                .setNegativeButton(R.string.action_cancel,null).show();
    }

    private String kindLabel(Kind kind) {
        switch (kind) {
            case KICK: return tr(R.string.operator_composer_kick);
            case UNBAN: return tr(R.string.operator_composer_remove_ban);
            case MODE: return "MODE";
            default: return tr(R.string.operator_composer_ban);
        }
    }

    private String actionLabel(Action a) {
        if (a.kind == Kind.MODE) return "MODE " + a.mode;
        if (a.kind == Kind.KICK) return kindLabel(a.kind);
        String prefix = (a.acting == '\0' ? "" : a.acting + ":") +
                (a.unauthenticated ? "U:" : "") + (a.matching == '\0' ? "" : a.matching + ":");
        return kindLabel(a.kind) + (prefix.isEmpty() ? "" : " · " + prefix) +
                (a.kind == Kind.UNBAN ? "" : " · " +
                        (a.duration.isEmpty() ? tr(R.string.operator_seq_permanent) : a.duration));
    }

    private String targetLabel(Target target) {
        switch (target) {
            case HOST: return tr(R.string.operator_composer_host);
            case REDUCED_HOST: return tr(R.string.operator_seq_reduced);
            case NICK: return tr(R.string.operator_composer_nickname);
            case IDENT: return tr(R.string.operator_composer_ident);
            case IDENT_HOST: return "Ident + Host";
            case NICK_HOST: return "Nick + Host";
            case FULL_MASK: return "Nick + Ident + Host";
            case ACCOUNT_NICK: return tr(R.string.operator_seq_account_nick);
            default: return tr(R.string.operator_seq_custom);
        }
    }

    private String codeLabel(char c, boolean acting) {
        if (c == '\0') return acting ? tr(R.string.operator_composer_ban) : tr(R.string.operator_seq_standard);
        switch (c) {
            case 'm': return tr(R.string.operator_composer_mute);
            case 'N': return tr(R.string.operator_composer_nonick);
            case 'u': return tr(R.string.operator_composer_auditorium);
            case 'R': return tr(R.string.operator_composer_account);
            case 'U': return tr(R.string.operator_composer_unauth);
            case 'G': return tr(R.string.operator_composer_country);
            case 'a': return "a: RealMask";
            case 'r': return "r: Realname";
            case 'A': return "A: INVITE";
            case 'c': return "c: " + tr(R.string.operator_seq_block_colors);
            case 'C': return "C: CTCP";
            case 'S': return "S: " + tr(R.string.operator_seq_strip_colors);
            case 'T': return "T: NOTICE";
            case 'Q': return "Q: KICK";
            case 'j': return "j: " + tr(R.string.operator_seq_channel);
            case 's': return "s: Server";
            case 'z': return "z: " + tr(R.string.operator_seq_certificate);
            case 'B': return "B: Bot";
            case 'o': return "o: IRCop";
            case 'O': return "O: IRCop";
            case 'n': return "n: " + tr(R.string.operator_seq_class);
            case 'w': return "w: Gateway";
            case 'b': return "b: " + tr(R.string.operator_seq_shared);
            default: return c + ":";
        }
    }


    private boolean put(int index,Action a) {
        if(index<0) {
            if(actions.size()>=MAX_ACTIONS) {toast(tr(R.string.operator_seq_limit));return false;}
            actions.add(a);
        } else actions.set(index,a);
        return true;
    }
    private void replace(List<Action> list,int index) {
        Runnable r=()->{
            actions.clear();actions.addAll(list);manual=false;linkedIndex=index;
            if(index<0)resetEditor();else loadEditor(index,list.get(index));
            refresh();
        };
        if(actions.isEmpty()&&!manual&&editingIndex<0) r.run();else confirm(R.string.operator_seq_replace,r);
    }
    private void refresh() {
        refreshModes();
        sequence.removeAllViews();
        if(actions.isEmpty()) sequence.addView(text(tr(R.string.operator_seq_empty),13));
        for(int i=0;i<actions.size();i++) {
            final int index=i;
            Action a=actions.get(i);
            String detail=a.kind==Kind.KICK?a.reason:a.kind==Kind.MODE?state.nick:actionMask(a,state,dialect);
            TextView label=text((i+1)+". "+actionLabel(a)+"\n"+(detail==null?tr(R.string.operator_seq_invalid):detail),13);
            label.setPadding(dp(4),dp(6),dp(4),dp(4));
            if(editingIndex<0) label.setOnClickListener(v->edit(index,a));
            sequence.addView(label);
            LinearLayout row=group(true);
            button(row,tr(R.string.operator_seq_edit),()->edit(index,a)).setEnabled(editingIndex<0);
            Button more=button(row,"⋮",()->menu(actionLabel(a),new String[]{tr(R.string.operator_seq_up),
                    tr(R.string.operator_seq_down),tr(R.string.operator_seq_duplicate),tr(R.string.operator_seq_delete)},choice->{
                if(linkedIndex>=0)resetEditor();
                if(choice==0&&index>0) Collections.swap(actions,index,index-1);
                if(choice==1&&index+1<actions.size()) Collections.swap(actions,index,index+1);
                if(choice==2&&actions.size()<MAX_ACTIONS) actions.add(index+1,a);
                if(choice==3) actions.remove(index);
                refresh();
            }));
            more.setContentDescription(tr(R.string.operator_seq_more));
            more.setEnabled(editingIndex<0);
            sequence.addView(row);
            View line=new View(context);line.setBackgroundColor(0xFF808080);
            sequence.addView(line,new LinearLayout.LayoutParams(-1,dp(1)));
        }
        updatePreview();
    }

    private Action defaultBan(Kind kind) {
        return new Action(kind,state.host==null?Target.NICK:Target.HOST,'\0','\0',false,"","","","","");
    }
    private void buildReason(LinearLayout content) {
        reasons=OperatorReasonSettings.getReasons(context);
        List<String> labels=new ArrayList<>(reasons);
        labels.add(tr(R.string.operator_custom_reason));
        reasonChoice=select(content,tr(R.string.operator_reason_optional),labels,0);
        reasonText=field(content,tr(R.string.operator_reason_optional),"");
        Runnable update=()->{
            reasonText.setVisibility(reasonChoice.getSelectedItemPosition()==reasons.size()?View.VISIBLE:View.GONE);
            if(linkedIndex>=0)for(int i=0;i<actions.size();i++)
                if(actions.get(i).kind==Kind.KICK){
                    actions.set(i,Action.kick(defaultReason()));refresh();break;
                }
        };
        selectListener(reasonChoice,update);reasonText.addTextChangedListener(watch(update));update.run();
    }
    private String defaultReason() {
        int p=reasonChoice.getSelectedItemPosition();
        return p>=0&&p<reasons.size()?reasons.get(p):reasonText.getText().toString();
    }
    private void chooseReason(String value) {
        int i=reasons.indexOf(value);
        if(i<0) reasonText.setText(value);
        reasonChoice.setSelection(i<0?reasons.size():i);
    }
    private Action initial(Kind kind) {
        if(kind==Kind.KICK) return Action.kick(defaultReason());
        if(kind==Kind.MODE) {
            List<String> modes=memberModes();
            return Action.mode(modes.isEmpty()?"":modes.get(0));
        }
        return defaultBan(kind);
    }
    private void resetEditor() {linkedIndex=-1;loadEditor(-1,defaultBan(Kind.BAN));}
    private void edit(int index,Action a) {
        linkedIndex=-1;loadEditor(index,a);
        refresh();
        editor.post(()->editor.requestRectangleOnScreen(new android.graphics.Rect(0,0,
                editor.getWidth(),Math.min(editor.getHeight(),scroll.getHeight())),false));
    }
    private void loadEditor(int index,Action a) {
        boolean linked=linkedIndex>=0;
        editingIndex=linked?-1:index;
        editor.removeAllViews();
        if(index>=0&&!linked) section(editor,tr(R.string.operator_seq_edit)+" #"+(index+1));
        List<Kind> kinds=new ArrayList<>(Arrays.asList(Kind.BAN,Kind.UNBAN));
        if(present) kinds.add(Kind.KICK);
        if(!memberModes().isEmpty()) kinds.add(Kind.MODE);
        if(!kinds.contains(a.kind)) kinds.add(a.kind);
        List<String> labels=new ArrayList<>();
        for(Kind k:kinds) labels.add(kindLabel(k));
        Spinner kind=select(editor,tr(R.string.operator_seq_type),labels,kinds.indexOf(a.kind));
        kind.setEnabled(!linked);
        LinearLayout fields=group(false);editor.addView(fields);
        if(a.kind==Kind.KICK&&!linked) chooseReason(a.reason);
        renderFields(fields,a);
        final Kind[] shown={a.kind};
        TextView error=text("",12);
        selectListener(kind,()->{
            if(fields.getParent()!=editor) return;
            int p=kind.getSelectedItemPosition();
            if(p>=0&&kinds.get(p)!=shown[0]) {
                shown[0]=kinds.get(p);
                error.setText("");
                renderFields(fields,initial(shown[0]));
            }
        });
        LinearLayout row=group(true);
        button(row,index<0?"+ "+tr(R.string.operator_seq_add):tr(R.string.action_ok),()->{
            if(kind.getSelectedItemPosition()<0||kinds.get(kind.getSelectedItemPosition())!=shown[0]) return;
            Action x=readAction.get();
            Result r=buildSequence(state,dialect,Collections.singletonList(x));
            if(r.error!=null||(x.kind==Kind.KICK&&!present)||(x.kind==Kind.MODE&&!memberModes().contains(x.mode))) {
                error.setText(r.error==null?tr(R.string.operator_seq_invalid):r.error);return;
            }
            if(linked||put(index,x)) {resetEditor();refresh();}
        });
        if(index>=0&&!linked) button(row,tr(R.string.action_cancel),()->{resetEditor();refresh();});
        editor.addView(row);editor.addView(error);
    }
    private void renderFields(LinearLayout fields,Action a) {
        fields.removeAllViews();
        if(a.kind==Kind.KICK) {
            readAction=()->Action.kick(defaultReason());
        } else if(a.kind==Kind.MODE) {
            List<String> modes=memberModes();
            if(!modes.contains(a.mode)) modes.add(a.mode);
            Spinner mode=select(fields,"MODE",modes,modes.indexOf(a.mode));
            readAction=()->Action.mode(modes.get(mode.getSelectedItemPosition()));
        } else readAction=restriction(fields,a);
    }
    private void refreshModes() {
        modeRow.removeAllViews();
        List<String> allowed=memberModes();
        for(char c:state.currentModes.keySet()) {
            String m=nextMode(state,actions,c);
            String label=m==null?String.valueOf(c):m;
            Button b=button(modeRow,label,()->{if(put(-1,Action.mode(m))) {if(linkedIndex>=0)resetEditor();refresh();}});
            b.setContentDescription("MODE "+label);
            b.setEnabled(m!=null&&editingIndex<0&&allowed.contains(m));
        }
    }
    private List<Character> codes(boolean acting,char initial) {
        List<Character> result=new ArrayList<>();result.add('\0');
        for(char c:(acting?"mNuAcCSTQ":"aRUGrjszBoOnwb").toCharArray())
            if(acting?dialect.supportsActing(c):dialect.supportsMatching(c)) result.add(c);
        if(!result.contains(initial)) result.add(initial);
        return result;
    }
    private Supplier<Action> restriction(LinearLayout form,Action a) {
        List<Character> acts=codes(true,a.acting),matches=codes(false,a.matching);
        List<String> al=new ArrayList<>(),ml=new ArrayList<>(),tl=new ArrayList<>();
        for(char c:acts) al.add(codeLabel(c,true));
        for(char c:matches) ml.add(codeLabel(c,false));
        List<Target> targets=Arrays.asList(Target.values());
        for(Target t:targets) tl.add(targetLabel(t));
        Spinner acting=select(form,tr(R.string.operator_composer_acting),al,acts.indexOf(a.acting));
        Spinner matching=select(form,tr(R.string.operator_composer_matching),ml,matches.indexOf(a.matching));
        CheckBox unauth=new CheckBox(context);unauth.setText(R.string.operator_composer_unauth);
        unauth.setChecked(a.unauthenticated);form.addView(unauth);
        LinearLayout masks=group(false);form.addView(masks);
        Spinner target=select(masks,tr(R.string.operator_composer_mask_match),tl,targets.indexOf(a.target));
        EditText custom=field(masks,tr(R.string.operator_mask),a.customMask);
        EditText value=field(form,tr(R.string.operator_seq_match_value),a.value);
        LinearLayout timing=group(false);form.addView(timing);
        EditText duration=field(timing,tr(R.string.operator_seq_permanent)+" / 15m / 3h / 24h",a.duration);
        LinearLayout row=group(true);
        for(String d:new String[]{"","15m","1h","3h","6h","24h"})
            button(row,d.isEmpty()?"∞":d,()->duration.setText(d));
        timing.addView(row);timing.setVisibility(a.kind==Kind.BAN?View.VISIBLE:View.GONE);
        TextView sample=text("",12);form.addView(sample);
        Supplier<Action> read=()->{
            char m=matches.get(matching.getSelectedItemPosition());
            Target t=targets.get(target.getSelectedItemPosition());
            boolean mask=m=='\0'||m=='a'||m=='U';
            return new Action(a.kind,mask?t:Target.HOST,acts.get(acting.getSelectedItemPosition()),m,
                    m=='a'&&unauth.isChecked(),a.kind==Kind.BAN?duration.getText().toString().trim():"",
                    mask||m=='R'?"":value.getText().toString().trim(),"","",
                    mask&&t==Target.CUSTOM?custom.getText().toString().trim():"");
        };
        Runnable update=()->{
            if(form.getParent()!=editor)return;
            Action x=read.get();char m=x.matching;
            unauth.setVisibility(m=='a'&&dialect.supportsMatching('U')?View.VISIBLE:View.GONE);
            masks.setVisibility(m=='\0'||m=='a'||m=='U'?View.VISIBLE:View.GONE);
            custom.setVisibility(x.target==Target.CUSTOM?View.VISIBLE:View.GONE);
            value.setVisibility(m!='\0'&&m!='a'&&m!='R'&&m!='U'?View.VISIBLE:View.GONE);
            Result r=buildSequence(state,dialect,Collections.singletonList(x));
            sample.setText(r.error==null?r.preview():r.error);
            String selected=x.duration.isEmpty()?"∞":x.duration;
            for(int i=0;i<row.getChildCount();i++){
                Button b=(Button)row.getChildAt(i);
                b.setTypeface(null,selected.contentEquals(b.getText())?1:0);
            }
            if(linkedIndex>=0){
                actions.set(linkedIndex,x);refresh();
            }
        };
        for(Spinner s:new Spinner[]{acting,matching,target}) selectListener(s,update);
        for(EditText e:new EditText[]{custom,value,duration}) e.addTextChangedListener(watch(update));
        unauth.setOnCheckedChangeListener((b,v)->update.run());update.run();
        return read;
    }

    private void kill() {
        if(!present||!targetCurrent()||!ChannelOperatorUtils.hasOperatorPrivileges(connection,state.channel,false)) {
            toast(tr(R.string.operator_seq_stale));return;
        }
        for(Map.Entry<Character,Boolean> e:state.currentModes.entrySet())
            if(e.getValue()&&e.getKey()!='v') {toast(tr(R.string.operator_seq_protected));return;}
        boolean voice=Boolean.TRUE.equals(state.currentModes.get('v'));
        String reason=defaultReason();
        Result r=buildKill(state,dialect,voice,reason);
        if(r.error!=null) toast(r.error);else replace(killActions(state.nick,state.account,voice,reason),voice?3:2);
    }

    private void quickPlan(boolean kick,boolean ban){
        Action draft=readAction.get();
        List<Action> plan=quickActions(kick,ban,defaultReason(),draft.kind==Kind.BAN?draft:defaultBan(Kind.BAN));
        replace(plan,plan.size()-1);
    }
    private void quick(LinearLayout content) {
        section(content,tr(R.string.operator_seq_presets));
        LinearLayout row=group(true);
        button(row,tr(R.string.operator_composer_kick),()->quickPlan(true,false)).setEnabled(present);
        button(row,tr(R.string.operator_composer_ban),()->quickPlan(false,true));
        button(row,"Kick + Ban",()->quickPlan(true,true)).setEnabled(present);
        button(row,"Kill",this::kill).setEnabled(present && dialect.supportsActing('N') &&
                dialect.supportsActing('m') && dialect.supportsMatching('a') && dialect.supportsMatching('U'));
        content.addView(row);
        LinearLayout restrictions=group(true);
        for(String d:new String[]{"15m","3h","6h"}) {
            char act="6h".equals(d)?'N':'m';
            button(restrictions,(act=='N'?"Nonick ":"Mute ")+d,()->replace(Collections.singletonList(
                    Action.ban(Target.HOST,act,'\0',false,d)),0)).setEnabled(dialect.supportsActing(act) && dialect.supportsTimed() && state.host!=null);
        }
        content.addView(restrictions);
        LinearLayout saved=group(true);
        button(saved,tr(R.string.operator_seq_saved),this::presets);
        button(saved,tr(R.string.operator_seq_save),this::savePreset);content.addView(saved);
    }

    // Versioned rules contain only selectors, not the current user's mask or matching value.
    private JSONArray readPresets() throws JSONException {
        try {return new JSONArray(DefaultPreferences.get(context).getString(PRESETS,"[]"));}
        catch(ClassCastException e) {throw new JSONException("Invalid preset storage");}
    }
    private void store(JSONArray list) {
        DefaultPreferences.get(context).edit().putString(PRESETS,list.toString()).apply();
    }
    private JSONArray encode() throws JSONException {
        JSONArray list=new JSONArray();
        for(Action a:actions) {
            if(!a.portable()) throw new JSONException("Literal target");
            list.put(new JSONArray(Arrays.asList(a.kind.name(),a.target.name(),(int)a.acting,
                    (int)a.matching,a.unauthenticated,a.duration,a.reason,a.mode)));
        }
        return list;
    }
    private List<Action> decode(JSONArray list) throws JSONException {
        if(list.length()==0||list.length()>MAX_ACTIONS) throw new JSONException("Invalid size");
        List<Action> rules=new ArrayList<>();
        for(int i=0;i<list.length();i++) {
            JSONArray a=list.getJSONArray(i);int act=a.getInt(2),match=a.getInt(3);
            if(act<0||act>127||match<0||match>127) throw new JSONException("Invalid extban");
            Action rule=new Action(Kind.valueOf(a.getString(0)),Target.valueOf(a.getString(1)),
                    (char)act,(char)match,a.getBoolean(4),a.getString(5),"",a.getString(6),a.getString(7),"");
            if(!rule.portable()) throw new JSONException("Literal target");
            rules.add(rule);
        }
        return rules;
    }
    private void savePreset() {
        if(editingIndex>=0||manual||actions.isEmpty()||buildSequence(state,dialect,actions).error!=null) {
            toast(tr(R.string.operator_seq_save_structured));return;
        }
        try {namePreset(readPresets(),-1,encode());}
        catch(JSONException e) {toast(tr(R.string.operator_seq_save_literal));}
    }
    private void namePreset(JSONArray list,int index,JSONArray rules) throws JSONException {
        EditText name=new EditText(context);name.setSingleLine(true);name.setHint(R.string.operator_seq_name);
        if(index>=0) name.setText(list.getJSONObject(index).getString("name"));
        AlertDialog dialog=new AlertDialog.Builder(context).setTitle(R.string.operator_seq_name).setView(name)
                .setNegativeButton(R.string.action_cancel,null).setPositiveButton(R.string.action_ok,null).create();
        dialog.setOnShowListener(v->dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(b->{
            String title=name.getText().toString().trim();
            if(title.isEmpty()||title.length()>60) {name.setError(tr(R.string.operator_seq_name));return;}
            try {
                int slot=index;
                for(int i=0;i<list.length();i++) if(title.equalsIgnoreCase(list.getJSONObject(i).getString("name"))) {
                    if(index>=0&&index!=i) {name.setError(tr(R.string.operator_seq_replace));return;}slot=i;
                }
                if(slot<0&&list.length()>=30) {toast(tr(R.string.operator_seq_limit));return;}
                JSONObject item=new JSONObject().put("name",title).put("actions",rules);
                int destination=slot;
                Runnable save=()->{
                    try {if(destination<0) list.put(item);else list.put(destination,item);store(list);dialog.dismiss();}
                    catch(JSONException e) {toast(tr(R.string.operator_seq_invalid));}
                };
                if(index<0&&slot>=0) confirm(R.string.operator_seq_replace,save);else save.run();
            } catch(JSONException e) {toast(tr(R.string.operator_seq_invalid));}
        }));dialog.show();
    }
    private void presets() {
        try {
            JSONArray list=readPresets();
            String[] names=new String[list.length()+1];
            for(int i=0;i<list.length();i++) names[i]=list.getJSONObject(i).getString("name");
            names[list.length()]=tr(R.string.operator_seq_reset);
            menu(tr(R.string.operator_seq_saved),names,i->{
                if(i==list.length()) confirm(R.string.operator_seq_reset_confirm,
                        ()->DefaultPreferences.get(context).edit().remove(PRESETS).apply());
                else presetMenu(list,i,names[i]);
            });
        } catch(JSONException e) {confirm(R.string.operator_seq_reset_confirm,
                ()->DefaultPreferences.get(context).edit().remove(PRESETS).apply());}
    }
    private void presetMenu(JSONArray list,int i,String name) {
        menu(name,new String[]{tr(R.string.operator_seq_load),tr(R.string.operator_seq_name),
                tr(R.string.operator_seq_delete),tr(R.string.operator_seq_up),tr(R.string.operator_seq_down)},choice->{
            try {
                JSONArray rules=list.getJSONObject(i).getJSONArray("actions");
                if(choice==0) replace(decode(rules),-1);
                else if(choice==1) namePreset(list,i,rules);
                else if(choice==2) confirm(R.string.operator_seq_delete_confirm,()->{list.remove(i);store(list);});
                else {
                    int j=choice==3?i-1:i+1;
                    if(j>=0&&j<list.length()) {Object tmp=list.get(i);list.put(i,list.get(j));list.put(j,tmp);store(list);}
                }
            } catch(JSONException|IllegalArgumentException e) {toast(tr(R.string.operator_seq_invalid));}
        });
    }

    private void updatePreview() {
        if(preview==null) return;
        Result result=buildSequence(state,dialect,actions);
        if(manual) warning.setText(R.string.operator_composer_modified);
        else {updating=true;preview.setText(result.preview());updating=false;warning.setText(result.error==null?"":result.error);}
        regenerate.setVisibility(manual?View.VISIBLE:View.GONE);
        if(execute!=null) {
            Result parsed=parsePreview(preview.getText().toString(),state.channel);
            execute.setText(context.getString(R.string.operator_seq_execute,parsed.commands.size()));
            execute.setEnabled(editingIndex<0&&parsed.error==null&&(manual||result.error==null));
        }
    }
    private boolean sessionCurrent() {
        ServerSupportList s=api.getServerConnectionData().getSupportList();
        return connection.isConnected()&&connection.getApiInstance()==api&&
                api.getServerConnectionData().getRegistrationTimeMillis()==registration&&
                Objects.equals(extban,s.getExtban())&&Objects.equals(accountExtban,s.getAccountExtban())&&
                ChannelOperatorUtils.hasOperatorPrivileges(connection,state.channel,true);
    }
    private static boolean sameHost(String a,String b) {return a==null?b==null:b!=null&&a.equalsIgnoreCase(b);}
    private boolean targetCurrent() {
        if(!sessionCurrent()) return false;
        NickWithPrefix live=ChannelOperatorUtils.findMember(connection,state.channel,state.nick);
        if(!present) return live==null;
        IrcIdentityCache cache=api.getServerConnectionData().getIdentityCache();
        IrcIdentityCache.Identity now=cache.get(state.nick);
        return live!=null&&observed!=null&&now!=null&&membership!=null&&membership==cache.membershipToken(state.channel,state.nick)&&
                Objects.equals(observed.ident,now.ident)&&sameHost(observed.host,now.host)&&
                observed.accountKnown==now.accountKnown&&Objects.equals(observed.account,now.account)&&Objects.equals(observed.realname,now.realname)&&
                (state.ident==null||Objects.equals(state.ident,now.ident))&&(state.host==null||sameHost(state.host,now.host))&&
                (state.realname==null||Objects.equals(state.realname,now.realname))&&
                (state.account==null||(now.accountKnown&&Objects.equals(state.account,now.account)))&&
                state.currentModes.equals(currentModes())&&!api.getServerConnectionData().getSupportList().getCaseMapping().equals(state.nick,connection.getUserNick());
    }
    private boolean validSelected(List<String> commands) {
        List<String> modes=memberModes();boolean kicked=false;
        io.mrarm.chatlib.irc.IRCCaseMapping mapping=api.getServerConnectionData().getSupportList().getCaseMapping();
        for(String command:commands) {
            for(int i=0;i<command.length();i++) if(Character.isISOControl(command.charAt(i))) return false;
            String[] p=command.split(" +",5);
            if(p.length<3||!mapping.equals(state.channel,p[1])) return false;
            switch(p[0].toUpperCase(Locale.ROOT)) {
                case "KICK":
                    if(kicked||!present||!mapping.equals(state.nick,p[2])||(p.length>3&&!p[3].startsWith(":"))) return false;
                    kicked=true;break;
                case "MODE":
                    if(p.length!=4||p[3].isEmpty()||p[3].startsWith(":")) return false;
                    if("+b".equals(p[2])||"-b".equals(p[2])) break;
                    if(kicked||!present||!modes.contains(p[2])||!mapping.equals(state.nick,p[3])) return false;
                    break;
                case "TBAN":
                    if(p.length!=4||!dialect.isInspStyle()||!p[2].matches("(?i)[1-9][0-9]*[smhdw]")||
                            p[3].isEmpty()||p[3].startsWith(":")) return false;
                    break;
                default:return false;
            }
        }
        return true;
    }
    private void execute(AlertDialog dialog) {
        if(editingIndex>=0) return;
        if(!targetCurrent()) {toast(tr(R.string.operator_seq_stale));return;}
        Result generated=buildSequence(state,dialect,actions),parsed=parsePreview(preview.getText().toString(),state.channel);
        if((!manual&&generated.error!=null)||parsed.error!=null||!validSelected(parsed.commands)) {
            warning.setText(tr(R.string.operator_seq_invalid));return;
        }
        execute.setEnabled(false);dialog.dismiss();
        new Thread(()->{
            int sent=0;
            try {
                if(targetCurrent()&&validSelected(parsed.commands)) for(String command:parsed.commands) {
                    if(!sessionCurrent()) break;
                    api.sendCommandRaw(command,null,null).get();sent++;
                }
            } catch(Exception failure) {if(failure instanceof InterruptedException) Thread.currentThread().interrupt();}
            int completed=sent;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(()->
                    toast(context.getString(R.string.lua_eject_sent,completed,parsed.commands.size())));
        },"operator-sequence").start();
    }

    public void showHistoricalBan(String mask) {
        actions.add(new Action(Kind.BAN, Target.CUSTOM, '\0', '\0', false, "", "", "", "", mask));
        show();
    }

    public void show() {
        LinearLayout content=group(false);content.setPadding(dp(8),dp(2),dp(8),dp(6));
        scroll=new ScrollView(context);scroll.setFocusableInTouchMode(true);scroll.addView(content);
        section(content,context.getString(R.string.operator_composer_user_modes,state.channel));
        TextView identity=text(state.nick+"!"+(state.ident==null?"*":state.ident)+"@"+(state.host==null?"*":state.host),14);
        identity.setTextIsSelectable(true);content.addView(identity);
        content.addView(text(context.getString(R.string.operator_composer_details,
                state.realname==null?"—":state.realname,state.account==null?"—":state.account),12));
        modeRow=group(true);content.addView(modeRow);
        buildReason(content);quick(content);
        editor=group(false);content.addView(editor);resetEditor();
        section(content,tr(R.string.operator_seq_sequence));
        sequence=group(false);content.addView(sequence);
        LinearLayout row=group(true);
        button(row,tr(R.string.operator_seq_clear),()->replace(Collections.emptyList(),-1));content.addView(row);
        preview=new EditText(context);preview.setTextSize(12);preview.setTypeface(android.graphics.Typeface.MONOSPACE);
        preview.setMinLines(2);preview.setMaxLines(8);preview.setGravity(Gravity.TOP|Gravity.START);
        preview.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);preview.setHorizontallyScrolling(false);
        LinearLayout header=group(true);button(header,tr(R.string.operator_composer_preview)+" ▾",()->
                preview.setVisibility(preview.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE));
        content.addView(header);content.addView(preview);warning=text("",12);content.addView(warning);
        regenerate=new Button(context);regenerate.setText(R.string.operator_composer_regenerate);
        regenerate.setOnClickListener(v->{manual=false;updatePreview();});content.addView(regenerate);
        preview.addTextChangedListener(watch(()->{if(!updating){manual=true;updatePreview();}}));
        AlertDialog dialog=new AlertDialog.Builder(context).setTitle(context.getString(R.string.operator_actions_for,state.channel))
                .setView(scroll).setNegativeButton(R.string.action_cancel,null).setPositiveButton(R.string.action_ok,null).create();
        dialog.setOnShowListener(v->{execute=dialog.getButton(DialogInterface.BUTTON_POSITIVE);
            execute.setOnClickListener(b->execute(dialog));updatePreview();});
        Window window=dialog.getWindow();
        DialogImeInsets.prepare(window);
        dialog.show();
        DialogImeInsets.attach(window, scroll, dp(16));
        if(window!=null) window.setLayout(context.getResources().getDisplayMetrics().widthPixels-dp(8),ViewGroup.LayoutParams.MATCH_PARENT);
        scroll.requestFocus();refresh();
    }
}
