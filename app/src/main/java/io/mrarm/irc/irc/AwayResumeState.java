package io.mrarm.irc.irc;

import android.content.Context;
import android.util.AtomicFile;
import android.util.Log;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Small, per-server crash-recovery state. Not configuration or a backup preference. */
public final class AwayResumeState {
    final String message;
    final String nickname;

    AwayResumeState(String message, String nickname) {
        this.message = AwayStateManager.sanitizeMessage(message);
        this.nickname = AwayStateManager.sanitizeNickname(nickname);
    }

    private static File directory(Context context) {
        return new File(context.getNoBackupFilesDir(), "away_resume");
    }

    private static AtomicFile file(Context context, UUID server) {
        return new AtomicFile(new File(directory(context), server.toString() + ".json"));
    }

    static synchronized AwayResumeState read(Context context, UUID server) {
        try {
            JSONObject json = new JSONObject(new String(file(context, server).readFully(),
                    StandardCharsets.UTF_8));
            AwayResumeState state = new AwayResumeState(json.getString("message"),
                    json.optString("nickname", ""));
            return state.message.isEmpty() ? null : state;
        } catch (Exception unavailable) {
            return null;
        }
    }

    static synchronized void write(Context context, UUID server, AwayResumeState state) {
        if (state == null || state.message.isEmpty()) {
            clear(context, server);
            return;
        }
        AtomicFile target = file(context, server);
        FileOutputStream stream = null;
        try {
            File dir = directory(context);
            if (!dir.exists() && !dir.mkdirs())
                throw new java.io.IOException("Cannot create away recovery directory");
            JSONObject json = new JSONObject().put("message", state.message)
                    .put("nickname", state.nickname);
            stream = target.startWrite();
            stream.write(json.toString().getBytes(StandardCharsets.UTF_8));
            target.finishWrite(stream);
        } catch (Exception error) {
            if (stream != null)
                target.failWrite(stream);
            Log.w("AwayResumeState", "Unable to save away recovery state");
        }
    }

    public static synchronized void clear(Context context, UUID server) {
        file(context, server).delete();
    }

    public static synchronized void clearAll(Context context) {
        File dir = directory(context);
        File[] files = dir.listFiles();
        if (files != null)
            for (File file : files)
                if (file.isFile()) file.delete();
        dir.delete();
    }
}
