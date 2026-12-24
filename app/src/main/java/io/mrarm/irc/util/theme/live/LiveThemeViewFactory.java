package io.mrarm.irc.util.theme.live;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;
import android.widget.EditText;
import android.widget.CompoundButton;

import androidx.appcompat.widget.AppCompatTextView;
import androidx.appcompat.widget.AppCompatEditText;
import androidx.appcompat.widget.AppCompatButton;
import androidx.appcompat.widget.AppCompatCheckBox;
import androidx.appcompat.widget.AppCompatCheckedTextView;

import com.google.android.material.appbar.AppBarLayout;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import io.mrarm.irc.R;
import io.mrarm.irc.util.AppFontManager;

/** The editor uses ordinary widgets with lifecycle-bound preview colors. */
public final class LiveThemeViewFactory implements LayoutInflater.Factory2 {
    private final LiveThemeManager manager;
    private final LayoutInflater.Factory2 parentFactory;

    public LiveThemeViewFactory(LiveThemeManager manager, LayoutInflater.Factory2 parentFactory) {
        this.manager=manager;
        this.parentFactory=parentFactory;
    }

    public LiveThemeManager getLiveThemeManager() {return manager;}

    @Override public View onCreateView(View parent,String name,Context context,AttributeSet attrs) {
        if(manager!=null) {
            View view;
            int style=0, fallback=0;
            switch(name) {
                case "TextView": view=new AppCompatTextView(context,attrs);style=android.R.attr.textViewStyle;break;
                case "EditText": view=new AppCompatEditText(context,attrs);style=R.attr.editTextStyle;break;
                case "Button": view=new AppCompatButton(context,attrs);style=R.attr.buttonStyle;break;
                case "CheckBox": view=new AppCompatCheckBox(context,attrs);style=R.attr.checkboxStyle;break;
                case "CheckedTextView": view=new AppCompatCheckedTextView(context,attrs);style=R.attr.checkedTextViewStyle;break;
                case "com.google.android.material.textfield.TextInputEditText":
                    view=new TextInputEditText(context,attrs);style=R.attr.editTextStyle;break;
                case "com.google.android.material.textfield.TextInputLayout":
                    view=new TextInputLayout(context,attrs);break;
                case "androidx.appcompat.widget.Toolbar":
                    return new ThemedToolbar(context,attrs,manager);
                case "com.google.android.material.appbar.AppBarLayout":
                    view=new AppBarLayout(context,attrs);fallback=R.style.Widget_Design_AppBarLayout;break;
                case "com.google.android.material.tabs.TabLayout":
                    view=new TabLayout(context,attrs);style=R.attr.tabStyle;break;
                default: view=null;
            }
            if(view!=null) {
                LiveThemeComponent component=new LiveThemeComponent(view.getContext());
                ThemedView.setupTheming(view,component,attrs,style,fallback);
                if(view instanceof TextView)ThemedTextView.setupTheming((TextView)view,component,attrs,style);
                if(view instanceof EditText)ThemedEditText.setupTheming((EditText)view,component,attrs,style);
                if(view instanceof CompoundButton)ThemedCheckBox.setupTheming((CompoundButton)view,component,attrs,style);
                if(view instanceof TabLayout)ThemedTabLayout.setupTheming((TabLayout)view,component,attrs,style);
                component.bind(view,manager);
                AppFontManager.applyToView(view);
                return view;
            }
        }
        return parentFactory==null?null:parentFactory.onCreateView(parent,name,context,attrs);
    }

    @Override public View onCreateView(String name,Context context,AttributeSet attrs) {
        return onCreateView(null,name,context,attrs);
    }
}
