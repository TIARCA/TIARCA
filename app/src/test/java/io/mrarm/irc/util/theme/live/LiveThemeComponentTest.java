package io.mrarm.irc.util.theme.live;

import android.app.Activity;
import android.view.View;
import android.widget.FrameLayout;
import android.content.res.ColorStateList;
import android.content.res.XmlResourceParser;

import io.mrarm.irc.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class LiveThemeComponentTest {
    @Test public void detachedRowsDoNotReceiveUpdatesAndReattachOnlyOnce() {
        ActivityController<Activity> controller=Robolectric.buildActivity(Activity.class).setup();
        try {
            Activity activity=controller.get();
            FrameLayout root=new FrameLayout(activity);
            activity.setContentView(root);
            LiveThemeManager manager=new LiveThemeManager(activity);
            int key=R.attr.colorAccent;
            manager.setColorProperty(key,0xff123456);
            View row=new View(activity);
            List<Integer> colors=new ArrayList<>();
            LiveThemeComponent component=new LiveThemeComponent(activity);
            component.addColorProperty(R.color.lt_colorAccent,colors::add);
            component.bind(row,manager);
            assertTrue(colors.isEmpty());
            root.addView(row);
            assertTrue(row.isAttachedToWindow());
            assertEquals(Collections.singletonList(0xff123456),colors);
            manager.setColorProperty(R.color.lt_colorAccent,0xff345678);
            assertEquals(Arrays.asList(0xff123456,0xff345678),colors);
            root.removeView(row);
            manager.setColorProperty(key,0xff567890);
            assertEquals(2,colors.size());
            root.addView(row);
            assertEquals(3,colors.size());
            assertEquals(Integer.valueOf(0xff567890),colors.get(2));
            manager.setColorProperty(key,0xffabcdef);
            assertEquals(4,colors.size());
            assertEquals(Integer.valueOf(0xffabcdef),colors.get(3));
            assertEquals(0xffabcdef,manager.getColor(R.color.lt_colorAccent));
            root.removeView(row);
        }finally {controller.pause().stop().destroy();}
    }

    @Test public void selectorSnapshotsAreIndependentOfLaterColorChanges() throws Exception {
        ActivityController<Activity> controller=Robolectric.buildActivity(Activity.class).setup();
        try {
            Activity activity=controller.get();
            android.content.res.Resources resources=activity.getResources();
            android.content.res.Resources.Theme theme=resources.newTheme();
            theme.applyStyle(R.style.LiveThemeHelperTheme,true);
            ThemedColorStateList selector;
            try(XmlResourceParser parser=resources.getXml(R.color.abc_tint_edittext)) {
                selector=ThemedColorStateList.createFromXml(resources,parser,theme);
            }
            ColorStateList before=selector.createColorStateList();
            int[] focused={android.R.attr.state_enabled,android.R.attr.state_focused};
            int old=before.getColorForState(focused,0);
            LiveThemeManager manager=new LiveThemeManager(activity);
            FrameLayout root=new FrameLayout(activity);
            activity.setContentView(root);
            View row=new View(activity);
            LiveThemeComponent component=new LiveThemeComponent(activity);
            selector.attachToComponent(component,()->{});
            component.bind(row,manager);
            root.addView(row);
            manager.setColorProperty(R.attr.colorAccent,0xff123456);
            assertEquals(old,before.getColorForState(focused,0));
            assertNotNull(selector.createColorStateList());
            root.removeView(row);
        }finally {controller.pause().stop().destroy();}
    }
}
