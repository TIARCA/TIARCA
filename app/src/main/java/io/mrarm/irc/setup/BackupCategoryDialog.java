package io.mrarm.irc.setup;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ScrollView;
import androidx.appcompat.widget.AppCompatCheckBox;
import io.mrarm.irc.R;
import io.mrarm.irc.util.BackupManifest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Seven-category picker with dependency-aware controls shared by export and restore. */
final class BackupCategoryDialog {
    interface Result { void selected(Set<String> categories); }
    private static final String[] IDS={"interface","servers","identity","pvt","public","automation","general"};
    private static final int[] TITLES={R.string.backup_category_interface,R.string.backup_category_servers,
            R.string.backup_category_identity,R.string.backup_category_pvt,R.string.backup_category_public,
            R.string.backup_category_automation,R.string.backup_category_general};
    private static final int[] DETAILS={R.string.backup_category_interface_desc,R.string.backup_category_servers_desc,
            R.string.backup_category_identity_desc,R.string.backup_category_pvt_desc,R.string.backup_category_public_desc,
            R.string.backup_category_automation_desc,R.string.backup_category_general_desc};
    private BackupCategoryDialog() {}
    static void show(Activity activity,Set<String> available,Set<String> initial,Result result) {
        Set<String> selected=new HashSet<>(BackupManifest.normalizeSelection(initial,available));
        LinearLayout body=new LinearLayout(activity);body.setOrientation(LinearLayout.VERTICAL);
        TextView summary=new TextView(activity);body.addView(summary);
        AppCompatCheckBox[] checks=new AppCompatCheckBox[IDS.length];
        for(int i=0;i<IDS.length;i++) {
            final int index=i;
            LinearLayout row=new LinearLayout(activity);row.setOrientation(LinearLayout.VERTICAL);
            AppCompatCheckBox check=new AppCompatCheckBox(activity);checks[i]=check;check.setText(TITLES[i]);
            check.setChecked(selected.contains(IDS[i]));
            if(available!=null&&!available.contains(IDS[i]))check.setEnabled(false);
            TextView detail=new TextView(activity);detail.setText(DETAILS[i]);
            check.setContentDescription(activity.getString(TITLES[i])+". "+activity.getString(DETAILS[i]));
            row.addView(check);row.addView(detail);body.addView(row);
            check.setOnCheckedChangeListener((button,checked)->{
                Set<String> next=BackupManifest.toggleSelection(selected,IDS[index],checked,available);
                selected.clear();selected.addAll(next);refresh(checks,selected,available,summary);
            });
        }
        ScrollView scroll=new ScrollView(activity);scroll.addView(body);
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle(R.string.backup_categories_title)
                .setView(scroll).setPositiveButton(R.string.backup_continue,(d,w)->result.selected(new HashSet<>(selected)))
                .setNegativeButton(android.R.string.cancel,null)
                .setNeutralButton(R.string.backup_select_all,null).create();
        dialog.setOnShowListener(v->{dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(x->{
            selected.clear();selected.addAll(BackupManifest.normalizeSelection(
                    available==null?new HashSet<>(Arrays.asList(IDS)):available,available));
            refresh(checks,selected,available,summary);
        });
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText(R.string.backup_deselect_all);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(x->{selected.clear();refresh(checks,selected,available,summary);});
            refresh(checks,selected,available,summary);
        });
        dialog.show();
    }
    private static void refresh(AppCompatCheckBox[] checks,Set<String> selected,Set<String> available,TextView summary) {
        for(int i=0;i<checks.length;i++) {
            AppCompatCheckBox check=checks[i];if(check==null)continue;
            boolean enabled=available==null||available.contains(IDS[i]);
            if(i==3)enabled&=selected.contains("servers")&&selected.contains("identity");
            else if(i==4||i==5)enabled&=selected.contains("servers");
            check.setEnabled(enabled);
            check.setOnCheckedChangeListener(null);check.setChecked(selected.contains(IDS[i]));
            final int index=i;
            check.setOnCheckedChangeListener((button,checked)->{
                Set<String> next=BackupManifest.toggleSelection(selected,IDS[index],checked,available);
                selected.clear();selected.addAll(next);refresh(checks,selected,available,summary);
            });
        }
        summary.setText(summary.getContext().getString(R.string.backup_categories_selected,selected.size()));
    }
}
