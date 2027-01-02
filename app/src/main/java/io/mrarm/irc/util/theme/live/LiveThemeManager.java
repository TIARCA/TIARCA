package io.mrarm.irc.util.theme.live;

import android.app.Activity;
import android.graphics.drawable.ColorDrawable;
import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.mrarm.irc.R;
import io.mrarm.irc.util.StyledAttributesHelper;

public class LiveThemeManager {

    private Activity mActivity;
    private Map<Integer, Integer> mColors = new HashMap<>();
    private Map<Integer, List<ColorPropertyApplier>> mColorAppliers = new HashMap<>();

    public LiveThemeManager(Activity activity) {
        mActivity = activity;

        if (activity instanceof AppCompatActivity)
            addColorProperty(R.attr.colorPrimary, (c) -> {
                androidx.appcompat.app.ActionBar bar=((AppCompatActivity)activity).getSupportActionBar();
                if(bar!=null)bar.setBackgroundDrawable(new ColorDrawable(c));
                if (activity.findViewById(R.id.action_bar_container) != null)
                    activity.findViewById(R.id.action_bar_container).invalidateOutline();
            });
        addColorProperty(R.attr.colorPrimaryDark,
                (c) -> setStatusBarColorCompat(activity, c));
        addColorProperty(android.R.attr.colorBackground, (c) ->
                activity.getWindow().setBackgroundDrawable(new ColorDrawable(c)));
    }

    @SuppressWarnings("deprecation")
    private static void setStatusBarColorCompat(Activity activity, int color) {
        // Kept for supported pre-edge-to-edge Android releases; on newer Android versions the
        // system may ignore direct status-bar colors.
        activity.getWindow().setStatusBarColor(color);
    }

    public int getColor(int res) {
        res = mapKnownProperty(res);
        Integer color=mColors.get(res);
        return color!=null?color:StyledAttributesHelper.getColor(mActivity,res,0);
    }

    public void setColorProperty(int res, int value) {
        res=mapKnownProperty(res);
        mColors.put(res,value);
        List<ColorPropertyApplier> appliers = mColorAppliers.get(res);
        if (appliers != null) {
            for (ColorPropertyApplier applier : new ArrayList<>(appliers))
                applier.onApplyColor(value);
        }
    }

    public void addColorProperty(int res, LiveThemeManager.ColorPropertyApplier applier) {
        res = mapKnownProperty(res);
        List<ColorPropertyApplier> appliers = mColorAppliers.get(res);
        if (appliers == null) {
            appliers = new ArrayList<>();
            mColorAppliers.put(res, appliers);
        }
        appliers.add(applier);
        Integer color = mColors.get(res);
        if (color != null)
            applier.onApplyColor(color);
    }

    void removeColorProperty(int res,ColorPropertyApplier applier) {
        res=mapKnownProperty(res);
        List<ColorPropertyApplier> list=mColorAppliers.get(res);
        if(list!=null) {
            list.remove(applier);
            if(list.isEmpty())mColorAppliers.remove(res);
        }
    }

    private int mapKnownProperty(int res) {
        if (res == R.color.lt_colorPrimary)
            res = R.attr.colorPrimary;
        if (res == R.color.lt_colorPrimaryDark)
            res = R.attr.colorPrimaryDark;
        if (res == R.color.lt_colorAccent)
            res = R.attr.colorAccent;
        if (res == R.color.lt_colorBackgroundFloating)
            res = R.attr.colorBackgroundFloating;
        if (res == R.color.lt_textColorPrimary)
            res = android.R.attr.textColorPrimary;
        if (res == R.color.lt_textColorSecondary)
            res = android.R.attr.textColorSecondary;
        if (res == R.color.lt_actionBarTextColorPrimary)
            res = R.attr.actionBarTextColorPrimary;
        if (res == R.color.lt_actionBarTextColorSecondary)
            res = R.attr.actionBarTextColorSecondary;

        return res;
    }

    public interface ColorPropertyApplier {

        void onApplyColor(int color);

    }

}
