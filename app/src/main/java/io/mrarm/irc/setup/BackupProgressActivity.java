package io.mrarm.irc.setup;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.app.AlertDialog;
import android.os.ParcelFileDescriptor;
import java.io.InputStream;
import java.io.OutputStream;
import android.webkit.MimeTypeMap;

import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import net.lingala.zip4j.exception.ZipException;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import io.mrarm.irc.config.BackupManager;
import io.mrarm.irc.config.ClientCertificateRestoreDiagnostics;
import io.mrarm.irc.R;
import io.mrarm.irc.util.AppExecutors;
import io.mrarm.irc.util.DiagnosticLog;
import io.mrarm.irc.util.FilePersistence;

public class BackupProgressActivity extends SetupProgressActivity {

    public static final String ARG_USER_PASSWORD = "password";
    public static final String ARG_RESTORE_MODE = "restore_mode";
    public static final String ARG_CATEGORIES = "backup_categories";

    private boolean mRestoreMode = false;
    private File mBackupFile;
    private ActivityResultLauncher<Intent> mBackupFileLauncher;
    private ActivityResultLauncher<Intent> mBackupPasswordLauncher;
    private boolean mCompletionScheduled;
    private java.util.Set<String> mSelectedCategories;
    private java.util.ArrayList<String> mRestoreCredentialWarnings = new java.util.ArrayList<>();

    @Override
    protected void onDestroy() {
        BackupManager.setProgressListener(null);
        super.onDestroy();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        registerActivityResultLaunchers();

        if (getIntent().getBooleanExtra(ARG_RESTORE_MODE, false)) {
            mRestoreMode = true;
            DiagnosticLog.i(this, "BACKUP", () -> "Restore flow started");
            setTitle(R.string.title_activity_backup_progress_restore);
            askOpenBackup();
        } else {
            BackupRequest request = new BackupRequest();
            request.password = getIntent().getStringExtra(ARG_USER_PASSWORD);
            java.util.ArrayList<String> categories=getIntent().getStringArrayListExtra(ARG_CATEGORIES);
            request.categories=categories==null?io.mrarm.irc.util.BackupManifest.CATEGORIES:new java.util.HashSet<>(categories);
            final boolean passwordProtected = request.password != null && !request.password.isEmpty();
            DiagnosticLog.i(this, "BACKUP", () ->
                    "Backup flow started passwordProtected=" + passwordProtected);
            acquireExitLock();
            new BackupTask(this).execute(request);
        }
    }

    private void registerActivityResultLaunchers() {
        mBackupFileLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), this::handleBackupFileResult);
        mBackupPasswordLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), this::handleBackupPasswordResult);
    }

    public void setDone(int resId) {
        if (mCompletionScheduled)
            return;
        mCompletionScheduled = true;
        BackupManager.setProgressListener(null);
        DiagnosticLog.i(this, "BACKUP", () ->
                "Backup flow completion scheduled restoreMode=" + mRestoreMode +
                        ", resultResId=" + resId);
        releaseExitLock();
        // Activity results can be delivered while DocumentsUI is still completing its close
        // transition. Starting the completion activity immediately leaves the old progress
        // surface visible on some MIUI versions even though the restore has already finished.
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (isFinishing() || isDestroyed())
                return;
            Intent intent = new Intent(BackupProgressActivity.this,
                    BackupCompleteActivity.class);
            intent.putExtra(BackupCompleteActivity.ARG_DESC_TEXT, resId);
            if (mRestoreMode)
                intent.putExtra(BackupCompleteActivity.ARG_RESTORE_MODE, true);
            if (mRestoreMode && !mRestoreCredentialWarnings.isEmpty())
                intent.putStringArrayListExtra(BackupCompleteActivity.ARG_CREDENTIAL_WARNINGS,
                        mRestoreCredentialWarnings);
            startNextActivity(intent);
        }, 350);
    }

    public void askOpenBackup() {
        DiagnosticLog.d(this, "BACKUP", () -> "Opening document picker for restore source");
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(MimeTypeMap.getSingleton().getMimeTypeFromExtension("zip"));
        mBackupFileLauncher.launch(intent);
        setSlideAnimation(false);
    }

    public void onBackupDone(File file) {
        if (file == null) {
            DiagnosticLog.w(this, "BACKUP", () -> "Backup creation returned no file", null);
            setDone(R.string.error_generic);
            return;
        }
        DiagnosticLog.i(this, "BACKUP", () ->
                "Backup archive created bytes=" + file.length() + "; requesting destination");
        mBackupFile = file;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(MimeTypeMap.getSingleton().getMimeTypeFromExtension("zip"));
        String date = new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(new Date());
        intent.putExtra(Intent.EXTRA_TITLE, "tiarca-backup-" + date + ".zip");
        mBackupFileLauncher.launch(intent);
        setSlideAnimation(false);
    }

    public void onRestoreDone(Integer result, java.util.ArrayList<String> credentialWarnings) {
        final int restoreResult = result == null ? -1 : result;
        DiagnosticLog.i(this, "BACKUP", () -> "Restore task completed result=" + restoreResult);
        if (result == null) {
            setDone(R.string.error_generic);
        } else if (result == RestoreTask.RESULT_OK) {
            mRestoreCredentialWarnings = credentialWarnings == null
                    ? new java.util.ArrayList<>() : credentialWarnings;
            setDone(R.string.backup_restored);
        } else if (result == RestoreTask.RESULT_PRIVATE_HISTORY_CONFLICT) {
            setDone(R.string.backup_restore_identity_history_conflict);
        } else if (result == RestoreTask.RESULT_ERROR) {
            setDone(R.string.error_generic);
        } else if (result == RestoreTask.RESULT_INVALID_PASSWORD) {
            Intent intent = new Intent(BackupProgressActivity.this, BackupPasswordActivity.class);
            intent.putExtra(BackupPasswordActivity.ARG_RESTORE_MODE, true);
            intent.putExtra(BackupPasswordActivity.ARG_WAS_INVALID, true);
            mBackupPasswordLauncher.launch(intent);
        }
    }

    public void onBackupCopyDone(boolean success) {
        DiagnosticLog.i(this, "BACKUP", () ->
                "Backup document copy completed success=" + success +
                        ", restoreMode=" + mRestoreMode);
        if (success) {
            if (mRestoreMode) {
                validateRestoreArchive();
            } else {
                deleteTemporaryArchive();
                setDone(R.string.backup_created);
            }
        } else {
            deleteTemporaryArchive();
            setDone(R.string.error_generic);
        }
    }

    private void deleteTemporaryArchive() {
        if (mBackupFile != null) {
            mBackupFile.delete();
            mBackupFile = null;
        }
    }

    public void startRestoreTask(String password) {
        final boolean passwordProvided = password != null && !password.isEmpty();
        DiagnosticLog.i(this, "BACKUP", () ->
                "Starting restore task passwordProvided=" + passwordProvided);
        acquireExitLock();
        RestoreRequest request = new RestoreRequest();
        request.file = mBackupFile;
        request.password = password;
        request.categories=mSelectedCategories;
        new RestoreTask(this).execute(request);
    }

    private void validateRestoreArchive() {
        File selected=mBackupFile;
        AppExecutors.IO.execute(()->{
            // Avoid a full payload integrity pass here. availableCategories
            // validates the archive immediately after the optional password
            // prompt and before presenting any restore choices.
            boolean encrypted=BackupManager.isBackupPasswordProtected(selected);
            new Handler(Looper.getMainLooper()).post(()->{
                if(isFinishing()||isDestroyed())return;
                DiagnosticLog.d(this,"BACKUP",()->"Restore archive passwordProtected="+encrypted);
                if(encrypted){
                    requestRestorePassword(false);
                } else showRestoreCategories(null);
            });
        });
    }

    private void showProgressPhase(String phase) {
        final int text;
        switch(phase) {
            case "export.prepare": text=R.string.backup_progress_prepare; break;
            case "restore.validate": text=R.string.backup_progress_validate; break;
            case "restore.prepare": text=R.string.backup_progress_stage; break;
            case "restore.recovery": text=R.string.backup_progress_recovery; break;
            case "restore.identity": text=R.string.backup_progress_identity; break;
            case "restore.pvt": text=R.string.backup_progress_pvt; break;
            case "restore.public": text=R.string.backup_progress_public; break;
            case "restore.interface": text=R.string.backup_progress_interface; break;
            case "restore.servers": text=R.string.backup_progress_servers; break;
            case "restore.automation": text=R.string.backup_progress_automation; break;
            case "restore.general": text=R.string.backup_progress_general; break;
            default: text=R.string.backup_progress_apply; break;
        }
        setDescriptionText(text);
    }

    private void listenForProgress() {
        WeakReference<BackupProgressActivity> activity=new WeakReference<>(this);
        BackupManager.setProgressListener(phase->new Handler(Looper.getMainLooper()).post(()->{
            BackupProgressActivity target=activity.get();
            if(target!=null&&!target.isFinishing()&&!target.isDestroyed())target.showProgressPhase(phase);
        }));
    }

    private void showRestoreCategories(String password) {
        File selected=mBackupFile;
        AppExecutors.IO.execute(()->{
            try {
                java.util.Set<String> available=BackupManager.availableCategories(selected,password);
                new Handler(Looper.getMainLooper()).post(()->{
                    if(isFinishing()||isDestroyed())return;
                    BackupCategoryDialog.show(this,available,available,categories->{
                        mSelectedCategories=categories;
                        AppExecutors.IO.execute(()->{
                            try {
                                java.util.List<String> restrictive=BackupManager.restrictiveRetentionChanges(
                                        getApplicationContext(),selected,password,categories);
                                new Handler(Looper.getMainLooper()).post(()->{
                                    if(isFinishing()||isDestroyed())return;
                                    if(!restrictive.isEmpty()) {
                                        StringBuilder details=new StringBuilder();
                                        for(String change:restrictive)details.append("• ").append(change).append('\n');
                                        new AlertDialog.Builder(this).setTitle(R.string.backup_restore_retention_title)
                                                .setMessage(getString(R.string.backup_restore_retention_message,details.toString()))
                                                .setNegativeButton(R.string.backup_restore_retention_cancel,(d,w)->{})
                                                .setPositiveButton(R.string.backup_restore_retention_apply,(d,w)->startRestoreTask(password))
                                                .show();
                                    } else startRestoreTask(password);
                                });
                            } catch(IOException error) {
                                new Handler(Looper.getMainLooper()).post(()->{
                                    if(isFinishing()||isDestroyed())return;
                                    if(password!=null&&BackupManager.isBackupPasswordProtected(selected))requestRestorePassword(true);
                                    else {
                                        DiagnosticLog.e(this,"BACKUP",()->"Unable to inspect restore retention",error);
                                        deleteTemporaryArchive();
                                        setDone(R.string.backup_restore_invalid);
                                    }
                                });
                            }
                        });
                    });
                });
            } catch(IOException error) {
                new Handler(Looper.getMainLooper()).post(()->{
                    if(isFinishing()||isDestroyed())return;
                    if(password!=null&&BackupManager.isBackupPasswordProtected(selected))requestRestorePassword(true);
                    else {
                        DiagnosticLog.e(this,"BACKUP",()->"Unable to inspect backup categories",error);
                        deleteTemporaryArchive();
                        setDone(R.string.backup_restore_invalid);
                    }
                });
            }
        });
    }

    private void requestRestorePassword(boolean invalid) {
        DiagnosticLog.i(this,"BACKUP",()->"Restore archive is password protected; requesting password");
        Intent intent=new Intent(this,BackupPasswordActivity.class);
        intent.putExtra(BackupPasswordActivity.ARG_RESTORE_MODE,true);
        intent.putExtra(BackupPasswordActivity.ARG_WAS_INVALID,invalid);
        mBackupPasswordLauncher.launch(intent);
    }

    public void cancel() {
        DiagnosticLog.i(this, "BACKUP", () ->
                "Backup flow cancelled restoreMode=" + mRestoreMode);
        deleteTemporaryArchive();
        setDone(mRestoreMode ? R.string.backup_restore_cancelled : R.string.backup_cancelled);
        setSlideAnimation(true);
    }

    private void handleBackupFileResult(ActivityResult result) {
        Intent data = result.getData();
        if (data == null || data.getData() == null) {
            DiagnosticLog.d(this, "BACKUP", () -> "Document picker returned no URI");
            cancel();
            return;
        }
        try {
            Uri uri = data.getData();
            if (mRestoreMode) {
                DiagnosticLog.d(this, "BACKUP", () -> "Opening selected restore source");
                mBackupFile = File.createTempFile("tiarca-restore-", ".zip", getCacheDir());
                new CopyFileTask(this).execute(new CopyRequest(uri, mBackupFile, true));
            } else {
                DiagnosticLog.d(this, "BACKUP", () -> "Opening selected backup destination");
                if (mBackupFile == null) throw new IOException("Backup archive unavailable");
                new CopyFileTask(this).execute(new CopyRequest(uri, mBackupFile, false));
            }
        } catch (IOException e) {
            e.printStackTrace();
            DiagnosticLog.e(this, "BACKUP", () ->
                    "Unable to open backup source/destination restoreMode=" + mRestoreMode, e);
            deleteTemporaryArchive();
            setDone(R.string.error_generic);
        }
    }

    private void handleBackupPasswordResult(ActivityResult result) {
        Intent data = result.getData();
        if (result.getResultCode() == BackupPasswordActivity.RESULT_CODE_PASSWORD && data != null) {
            DiagnosticLog.d(this, "BACKUP", () -> "Restore password supplied by user");
            showRestoreCategories(data.getStringExtra(BackupPasswordActivity.RET_PASSWORD));
        } else {
            DiagnosticLog.d(this, "BACKUP", () -> "Restore password prompt cancelled");
            cancel();
        }
    }

    private static class BackupRequest {
        public String password;
        public java.util.Set<String> categories;
    }

    private static class BackupTask {
        private WeakReference<BackupProgressActivity> mActivity;
        private Context mContext;

        public BackupTask(BackupProgressActivity activity) {
            mActivity = new WeakReference<>(activity);
            mContext = activity.getApplicationContext();
        }

        public void execute(BackupRequest request) {
            DiagnosticLog.d(mContext, "BACKUP", () -> "Backup worker scheduled");
            BackupProgressActivity owner=mActivity.get();
            if(owner!=null)owner.listenForProgress();
            AppExecutors.IO.execute(() -> {
                File file = createBackup(request);
                new Handler(Looper.getMainLooper()).post(() -> {
                    BackupProgressActivity activity = mActivity.get();
                    if (activity != null && !activity.isFinishing() && !activity.isDestroyed())
                        activity.onBackupDone(file);
                    else if (file != null)
                        file.delete();
                });
            });
        }

        private File createBackup(BackupRequest request) {
            File backupFile = null;
            try {
                backupFile = File.createTempFile("tiarca-export-", ".zip", mContext.getCacheDir());
                DiagnosticLog.d(mContext, "BACKUP", () -> "Creating backup archive");
                BackupManager.createBackup(mContext, backupFile, request.password,request.categories);
                final long archiveSize = backupFile.length();
                DiagnosticLog.i(mContext, "BACKUP", () ->
                        "Backup archive generation succeeded bytes=" + archiveSize);
            } catch (IOException e) {
                e.printStackTrace();
                DiagnosticLog.e(mContext, "BACKUP", () -> "Backup archive generation failed", e);
                if (backupFile != null) backupFile.delete();
                return null;
            }
            return backupFile;
        }
    }


    private static class RestoreRequest {
        public File file;
        public boolean deleteFile = true;
        public String password;
        public java.util.Set<String> categories;
        public java.util.ArrayList<String> clientCredentialWarnings = new java.util.ArrayList<>();
    }

    private static class RestoreTask {
        public static final int RESULT_OK = 0;
        public static final int RESULT_ERROR = 1;
        public static final int RESULT_INVALID_PASSWORD = 2;
        public static final int RESULT_PRIVATE_HISTORY_CONFLICT = 3;

        private WeakReference<BackupProgressActivity> mActivity;
        private Context mContext;

        public RestoreTask(BackupProgressActivity activity) {
            mActivity = new WeakReference<>(activity);
            mContext = mActivity.get().getApplicationContext();
        }

        public void execute(RestoreRequest request) {
            DiagnosticLog.d(mContext, "BACKUP", () -> "Restore worker scheduled");
            BackupProgressActivity owner=mActivity.get();
            if(owner!=null)owner.listenForProgress();
            AppExecutors.IO.execute(() -> {
                int result = restoreBackup(request);
                new Handler(Looper.getMainLooper()).post(() -> {
                    BackupProgressActivity activity = mActivity.get();
                    if (activity != null && !activity.isFinishing() && !activity.isDestroyed())
                        activity.onRestoreDone(result, request.clientCredentialWarnings);
                    else if (result == RESULT_INVALID_PASSWORD && request.deleteFile)
                        request.file.delete();
                });
            });
        }

        private int restoreBackup(RestoreRequest request) {
            try {
                DiagnosticLog.d(mContext, "BACKUP", () -> "Restoring backup archive");
                java.util.List<io.mrarm.irc.config.ServerConfigData> restoredServers =
                        BackupManager.restoreBackup(mContext, request.file, request.password, request.categories);
                for (ClientCertificateRestoreDiagnostics.Issue issue :
                        ClientCertificateRestoreDiagnostics.inspect(restoredServers)) {
                    String problem = mContext.getString(problemString(issue.problem));
                    request.clientCredentialWarnings.add(mContext.getString(
                            R.string.backup_restore_certificate_issue_row, issue.serverName, problem));
                }
                if (request.deleteFile)
                    request.file.delete();
                DiagnosticLog.i(mContext, "BACKUP", () -> "Restore archive applied successfully");
                return RESULT_OK;
            } catch (IOException e) {
                e.printStackTrace();
                if (isWrongBackupPassword(e)) {
                    DiagnosticLog.w(mContext, "BACKUP", () ->
                            "Restore failed because archive password was rejected", e);
                    return RESULT_INVALID_PASSWORD;
                }
                if(e instanceof io.mrarm.irc.identity.IdentityArchiveImport.PrivateHistoryConflict) {
                    io.mrarm.irc.identity.IdentityArchiveImport.PrivateHistoryConflict conflict=
                            (io.mrarm.irc.identity.IdentityArchiveImport.PrivateHistoryConflict)e;
                    DiagnosticLog.e(mContext, "BACKUP", () ->
                            "Restore archive rejected reason="+conflict.reasonCode(), e);
                    if(request.deleteFile)request.file.delete();
                    return RESULT_PRIVATE_HISTORY_CONFLICT;
                }
                String reason=restoreFailureReason(e);
                DiagnosticLog.e(mContext, "BACKUP", () -> "Restore archive failed reason="+reason, e);
                if (request.deleteFile)
                    request.file.delete();
                return RESULT_ERROR;
            }
        }

        private static int problemString(ClientCertificateRestoreDiagnostics.Problem problem) {
            switch (problem) {
                case CERTIFICATE_MISSING: return R.string.backup_restore_cert_missing;
                case CERTIFICATE_INVALID: return R.string.backup_restore_cert_invalid;
                case CERTIFICATE_EXPIRED: return R.string.backup_restore_cert_expired;
                case CERTIFICATE_NOT_YET_VALID: return R.string.backup_restore_cert_not_yet_valid;
                case PRIVATE_KEY_MISSING: return R.string.backup_restore_key_missing;
                case PROTECTED_KEY_MISSING: return R.string.backup_restore_protected_key_missing;
                case KEYSTORE_UNAVAILABLE: return R.string.backup_restore_keystore_unavailable;
                case PRIVATE_KEY_INVALID: return R.string.backup_restore_key_invalid;
                case KEY_CERTIFICATE_MISMATCH: return R.string.backup_restore_key_mismatch;
                case PRIVATE_KEY_UNUSABLE: return R.string.backup_restore_key_unusable;
                default: throw new IllegalArgumentException("Unknown client credential problem");
            }
        }

        private static String restoreFailureReason(IOException error) {
            for(Throwable cause=error;cause!=null;cause=cause.getCause()) {
                if(cause instanceof io.mrarm.chatlib.android.storage.SQLiteMessageStorageFile.SnapshotValidationException)
                    return ((io.mrarm.chatlib.android.storage.SQLiteMessageStorageFile.SnapshotValidationException)cause)
                            .reasonCode();
                if(cause instanceof io.mrarm.irc.identity.IdentityArchiveImport.PrivateHistoryConflict)
                    return ((io.mrarm.irc.identity.IdentityArchiveImport.PrivateHistoryConflict)cause).reasonCode();
            }
            return "RESTORE_IO_OR_VALIDATION";
        }

    }


    /** Zip4j 2.x may surface password errors directly or wrapped in IOException. */
    private static boolean isWrongBackupPassword(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ZipException &&
                    ((ZipException) cause).getType() == ZipException.Type.WRONG_PASSWORD)
                return true;
        }
        return false;
    }

    private static class CopyRequest {
        final Uri uri;
        final File archive;
        final boolean restore;
        CopyRequest(Uri uri, File archive, boolean restore) {
            this.uri = uri;
            this.archive = archive;
            this.restore = restore;
        }
    }

    private static class CopyFileTask {
        private WeakReference<BackupProgressActivity> mActivity;
        private Context mContext;

        public CopyFileTask(BackupProgressActivity activity) {
            mActivity = new WeakReference<>(activity);
            mContext = activity.getApplicationContext();
        }

        public void execute(CopyRequest request) {
            DiagnosticLog.d(mContext, "BACKUP", () -> "Document copy worker scheduled");
            AppExecutors.IO.execute(() -> {
                boolean success = copyFile(request);
                new Handler(Looper.getMainLooper()).post(() -> {
                    BackupProgressActivity activity = mActivity.get();
                    if (activity != null && !activity.isFinishing() && !activity.isDestroyed())
                        activity.onBackupCopyDone(success);
                    else
                        request.archive.delete();
                });
            });
        }

        private boolean copyFile(CopyRequest request) {
            try {
                long bytes;
                if (request.restore) {
                    ParcelFileDescriptor fd = mContext.getContentResolver()
                            .openFileDescriptor(request.uri, "r");
                    if (fd == null) throw new IOException("Unable to open backup source");
                    try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(fd);
                         OutputStream output = new FileOutputStream(request.archive)) {
                        bytes = copyArchive(input, output);
                    }
                } else {
                    // Open the local source before creating/truncating the chosen destination.
                    try (InputStream input = new FileInputStream(request.archive)) {
                        ParcelFileDescriptor fd = mContext.getContentResolver()
                                .openFileDescriptor(request.uri, "wt");
                        if (fd == null) throw new IOException("Unable to open backup destination");
                        try (OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(fd)) {
                            bytes = copyArchive(input, output);
                        }
                    }
                }
                final long copiedBytes = bytes;
                DiagnosticLog.i(mContext, "BACKUP", () -> "Document copy succeeded bytes=" + copiedBytes);
                return true;
            } catch (IOException | RuntimeException error) {
                DiagnosticLog.e(mContext, "BACKUP", () -> "Document copy failed", error);
                return false;
            }
        }
    }

    static long copyArchive(InputStream input, OutputStream output) throws IOException {
        long total = FilePersistence.copyLimited(input, output, Long.MAX_VALUE, 16384, "Backup size overflow");
        output.flush();
        return total;
    }
}
