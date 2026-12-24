package io.mrarm.irc;

import android.app.Application;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AlertDialog;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33,application=Application.class)
public class StorageProgressLifecycleTest {
    public static class Host extends AppCompatActivity {
        @Override protected void onCreate(android.os.Bundle state){
            setTheme(androidx.appcompat.R.style.Theme_AppCompat);
            super.onCreate(state);
        }
    }
    @Test public void lateCompletionAfterDestroyIsSafe(){
        ActivityController<Host> controller=Robolectric.buildActivity(Host.class).setup();
        Host activity=controller.get();
        AlertDialog dialog=new AlertDialog.Builder(activity).setMessage("Working").show();
        assertTrue(StorageSettingsAdapter.activityAlive(dialog.getContext()));
        controller.pause().stop().destroy();
        assertFalse(StorageSettingsAdapter.activityAlive(dialog.getContext()));
        StorageSettingsAdapter.dismissProgress(dialog);
    }
}
