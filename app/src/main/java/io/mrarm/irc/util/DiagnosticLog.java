package io.mrarm.irc.util;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Locale;
import java.util.TimeZone;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import io.mrarm.irc.BuildConfig;

/**
 * Opt-in diagnostic logger for user-shareable troubleshooting logs.
 *
 * The logger is deliberately independent from Logcat: when disabled it performs no file I/O and
 * lazy message suppliers are not evaluated. When enabled it writes a rotating private log,
 * applying a final sanitization pass in addition to the rule that callers must never pass chat
 * contents or credentials in the first place.
 */
public final class DiagnosticLog {

    private static final String PREFS_NAME = "tiarca_diagnostics";
    private static final String PREF_ENABLED = "enabled";
    private static final String PREF_SEEN_EXITS = "seen_process_exits";
    private static final int MAX_EXIT_RECORDS = 128;
    private static final int MAX_SEEN_EXITS = 256;
    private static final String DIR_NAME = "diagnostics";
    private static final String LOG_NAME = "tiarca-debug.log";
    private static final String OLD_LOG_NAME = "tiarca-debug.1.log";
    // Diagnostics are opt-in and normally enabled only while reproducing a bug. Keep enough
    // history for verbose subsystem traces without losing the beginning of a reproduction.
    private static final long MAX_LOG_BYTES = 4L * 1024L * 1024L;
    private static final int MAX_MESSAGE_CHARS = 4000;
    private static final int MAX_STACK_FRAMES = 24;
    private static final int MAX_CAUSE_DEPTH = 3;

    private static final Pattern EMAIL = Pattern.compile(
            "\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern IPV4 = Pattern.compile(
            "(?<!\\d)(?:\\d{1,3}\\.){3}\\d{1,3}(?!\\d)");
    private static final Pattern URL_USERINFO = Pattern.compile(
            "(?i)(\\b[a-z][a-z0-9+.-]*://)[^\\s/@:]+(?::[^\\s/@]*)?@");
    private static final Pattern SECRET_KV = Pattern.compile(
            "(?i)\\b(pass(?:word)?|token|secret|authorization|authpass|sasl)\\s*[:=]\\s*([^\\s,;]+)");
    private static final Pattern IRC_SECRET_COMMAND = Pattern.compile(
            "(?i)\\b(PASS|AUTHENTICATE|OPER)\\s+\\S+");
    private static final Pattern NICKSERV_IDENTIFY = Pattern.compile(
            "(?i)\\b(PRIVMSG\\s+NickServ\\s+:?IDENTIFY|IDENTIFY)\\s+\\S+");

    private static volatile Context sContext;
    private static volatile boolean sInitialized;
    private static volatile boolean sEnabled;

    private DiagnosticLog() {
    }

    public static synchronized void initialize(Context context) {
        if (context == null)
            return;
        sContext = context.getApplicationContext();
        sEnabled = preferences(sContext).getBoolean(PREF_ENABLED, false);
        sInitialized = true;
        if (sEnabled) {
            writeLine("I", "APP", "Diagnostic logger resumed after process start commit=" +
                    BuildConfig.SOURCE_COMMIT, null);
            collectProcessExitsLocked();
            writePerformanceSnapshotLocked("startup");
        }
    }

    public static boolean isEnabled(Context context) {
        ensureInitialized(context);
        return sEnabled;
    }

    public static synchronized void setEnabled(Context context, boolean enabled) {
        ensureInitialized(context);
        if (sContext == null || sEnabled == enabled)
            return;
        if (enabled) {
            preferences(sContext).edit().putBoolean(PREF_ENABLED, true)
                    .remove(PREF_SEEN_EXITS).commit();
            sEnabled = true;
            clearFilesLocked();
            writeHeaderLocked();
            writeLine("I", "APP", "Diagnostic logging enabled", null);
            collectProcessExitsLocked();
        } else {
            writeLine("I", "APP", "Diagnostic logging disabled", null);
            preferences(sContext).edit().putBoolean(PREF_ENABLED, false).apply();
            sEnabled = false;
        }
    }

    public static void d(Context context, String category, Supplier<String> messageSupplier) {
        log(context, "D", category, messageSupplier, null);
    }

    public static void i(Context context, String category, Supplier<String> messageSupplier) {
        log(context, "I", category, messageSupplier, null);
    }

    public static void w(Context context, String category, Supplier<String> messageSupplier,
                         Throwable error) {
        log(context, "W", category, messageSupplier, error);
    }

    public static void e(Context context, String category, Supplier<String> messageSupplier,
                         Throwable error) {
        log(context, "E", category, messageSupplier, error);
    }

    /**
     * Context-free overloads for application-layer helpers that do not own an Android Context.
     * They intentionally do nothing until the application has initialized diagnostics.
     */
    public static void d(String category, Supplier<String> messageSupplier) {
        logCurrent("D", category, messageSupplier, null);
    }

    public static void i(String category, Supplier<String> messageSupplier) {
        logCurrent("I", category, messageSupplier, null);
    }

    public static void w(String category, Supplier<String> messageSupplier, Throwable error) {
        logCurrent("W", category, messageSupplier, error);
    }

    public static void e(String category, Supplier<String> messageSupplier, Throwable error) {
        logCurrent("E", category, messageSupplier, error);
    }

    private static void logCurrent(String level, String category,
                                   Supplier<String> messageSupplier, Throwable error) {
        Context context = sContext;
        if (context == null || !sInitialized)
            return;
        log(context, level, category, messageSupplier, error);
    }

    private static void log(Context context, String level, String category,
                            Supplier<String> messageSupplier, Throwable error) {
        if (!isEnabled(context))
            return;
        String message;
        try {
            message = messageSupplier == null ? "" : messageSupplier.get();
        } catch (RuntimeException ignored) {
            message = "<diagnostic message unavailable>";
        }
        writeLine(level, category, message, error);
    }

    /** Returns a stable, irreversible short label suitable for correlating one local object. */
    public static String pseudonym(String prefix, String value) {
        String safePrefix = prefix == null || prefix.trim().isEmpty() ? "item" :
                prefix.replaceAll("[^A-Za-z0-9_.-]", "_");
        if (value == null)
            return safePrefix + "-unknown";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 4; i++)
                hex.append(String.format(Locale.US, "%02x", digest[i] & 0xff));
            return safePrefix + "-" + hex;
        } catch (NoSuchAlgorithmException impossible) {
            return safePrefix + "-unknown";
        }
    }

    public static synchronized File createShareFile(Context context) throws IOException {
        ensureInitialized(context);
        if (sContext == null)
            throw new IOException("Diagnostic logger is not initialized");
        collectProcessExitsLocked();
        if (sEnabled) writePerformanceSnapshotLocked("share");
        File cacheDir = new File(sContext.getCacheDir(), DIR_NAME);
        if (!cacheDir.exists() && !cacheDir.mkdirs())
            throw new IOException("Unable to create diagnostics cache directory");
        File output = new File(cacheDir, "tiarca-log-" + new SimpleDateFormat(
                "yyyy-MM-dd-HH.mm.ss", Locale.US).format(new Date()) + ".log");
        try (BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(output))) {
            File old = oldLogFile();
            if (old.isFile()) {
                copy(old, out);
                out.write("\n--- continued ---\n".getBytes(StandardCharsets.UTF_8));
            }
            File current = logFile();
            if (current.isFile())
                copy(current, out);
            else
                out.write("TIARCA diagnostic log is empty.\n".getBytes(StandardCharsets.UTF_8));
        }
        return output;
    }

    public static synchronized void clear(Context context) {
        ensureInitialized(context);
        if (sContext == null)
            return;
        clearFilesLocked();
        if (sEnabled) {
            writeHeaderLocked();
            writeLine("I", "APP", "Diagnostic log cleared", null);
        }
    }

    /**
     * Android keeps a bounded system history even when diagnostics are off. Query it only
     * during an opted-in session (including on first enable), never in ordinary operation.
     * Retain only structured fields: OEM descriptions and raw traces may contain private data.
     */
    private static void collectProcessExitsLocked() {
        if (!sEnabled || sContext == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R)
            return;
        try {
            ActivityManager manager = sContext.getSystemService(ActivityManager.class);
            if (manager == null)
                return;
            List<ApplicationExitInfo> records = new ArrayList<>(
                    manager.getHistoricalProcessExitReasons(sContext.getPackageName(), 0,
                            MAX_EXIT_RECORDS));
            records.sort(Comparator.comparingLong(ApplicationExitInfo::getTimestamp));
            SharedPreferences prefs = preferences(sContext);
            Set<String> seen = new HashSet<>(prefs.getStringSet(PREF_SEEN_EXITS,
                    Collections.emptySet()));
            boolean changed = false;
            for (ApplicationExitInfo record : records) {
                String process = record.getProcessName();
                String packageName = sContext.getPackageName();
                String role;
                if (packageName.equals(process))
                    role = "main";
                else if (process != null && process.startsWith(packageName + ":lua_sandbox"))
                    role = "lua_sandbox";
                else if (process != null && process.startsWith(packageName + ":"))
                    role = "other";
                else
                    continue;
                String key = String.format(Locale.US, "%019d:%d:%s",
                        record.getTimestamp(), record.getPid(), role);
                if (seen.contains(key))
                    continue;
                String description = record.getDescription();
                String safeDescription = description == null ? "none" :
                        "isolated not needed".equals(description) ? "isolated_not_needed" :
                                "available_omitted";
                writeLine("I", "PROCESS_EXIT", "process=" + role +
                        ", exitTime=" + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z",
                        Locale.US).format(new Date(record.getTimestamp())) +
                        ", pid=" + record.getPid() +
                        ", reason=" + exitReasonName(record.getReason()) +
                        "(" + record.getReason() + ")" +
                        ", status=" + record.getStatus() +
                        ", importance=" + record.getImportance() +
                        ", pssKiB=" + record.getPss() +
                        ", rssKiB=" + record.getRss() +
                        ", description=" + safeDescription, null);
                seen.add(key);
                changed = true;
            }
            if (changed) {
                List<String> sorted = new ArrayList<>(seen);
                Collections.sort(sorted);
                Set<String> recent = new HashSet<>(sorted.subList(
                        Math.max(0, sorted.size() - MAX_SEEN_EXITS), sorted.size()));
                prefs.edit().putStringSet(PREF_SEEN_EXITS, recent).apply();
            }
        } catch (RuntimeException e) {
            // OEM history access is best-effort; it must not interfere with IRC startup.
            writeLine("W", "PROCESS_EXIT", "Android exit history unavailable", e);
        }
    }

    /** One-shot resource snapshot; no polling or background monitoring. */
    private static void writePerformanceSnapshotLocked(String trigger) {
        if (!sEnabled || sContext == null) return;
        try {
            Runtime runtime = Runtime.getRuntime();
            android.os.Debug.MemoryInfo memory = new android.os.Debug.MemoryInfo();
            android.os.Debug.getMemoryInfo(memory);
            writeLine("I", "PERF", "trigger=" + trigger +
                    ", elapsedRealtimeMs=" + android.os.SystemClock.elapsedRealtime() +
                    ", processCpuMs=" + android.os.Process.getElapsedCpuTime() +
                    ", pssKiB=" + memory.getTotalPss() +
                    ", javaUsedBytes=" + (runtime.totalMemory() - runtime.freeMemory()) +
                    ", javaMaxBytes=" + runtime.maxMemory() +
                    ", nativeAllocatedBytes=" + android.os.Debug.getNativeHeapAllocatedSize() +
                    ", javaThreads=" + Thread.getAllStackTraces().size(), null);
        } catch (RuntimeException error) {
            writeLine("W", "PERF", "Resource snapshot unavailable", error);
        }
    }

    private static String exitReasonName(int reason) {
        switch (reason) {
            case ApplicationExitInfo.REASON_EXIT_SELF: return "EXIT_SELF";
            case ApplicationExitInfo.REASON_SIGNALED: return "SIGNALED";
            case ApplicationExitInfo.REASON_LOW_MEMORY: return "LOW_MEMORY";
            case ApplicationExitInfo.REASON_CRASH: return "CRASH";
            case ApplicationExitInfo.REASON_CRASH_NATIVE: return "CRASH_NATIVE";
            case ApplicationExitInfo.REASON_ANR: return "ANR";
            case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE: return "INITIALIZATION_FAILURE";
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE: return "PERMISSION_CHANGE";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: return "EXCESSIVE_RESOURCE_USAGE";
            case ApplicationExitInfo.REASON_USER_REQUESTED: return "USER_REQUESTED";
            case ApplicationExitInfo.REASON_USER_STOPPED: return "USER_STOPPED";
            case ApplicationExitInfo.REASON_DEPENDENCY_DIED: return "DEPENDENCY_DIED";
            case ApplicationExitInfo.REASON_OTHER: return "OTHER";
            case ApplicationExitInfo.REASON_FREEZER: return "FREEZER";
            case ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE: return "PACKAGE_STATE_CHANGE";
            case ApplicationExitInfo.REASON_PACKAGE_UPDATED: return "PACKAGE_UPDATED";
            default: return "UNKNOWN";
        }
    }

    private static synchronized void writeLine(String level, String category, String message,
                                               Throwable error) {
        if (!sEnabled || sContext == null)
            return;
        try {
            File dir = diagnosticsDir();
            if (!dir.exists() && !dir.mkdirs())
                return;
            rotateIfNeededLocked();
            File file = logFile();
            try (PrintWriter writer = new PrintWriter(new OutputStreamWriter(
                    new FileOutputStream(file, true), StandardCharsets.UTF_8))) {
                writer.print(timestamp());
                writer.print(' ');
                writer.print(level);
                writer.print('/');
                writer.print(sanitizeCategory(category));
                writer.print(" [");
                writer.print(sanitizeThreadName(Thread.currentThread().getName()));
                writer.print("] ");
                writer.println(sanitize(message));
                if (error != null)
                    writeSafeStackTrace(writer, error);
            }
        } catch (IOException ignored) {
            // Diagnostics must never affect normal app behavior.
        }
    }

    private static void writeHeaderLocked() {
        if (sContext == null)
            return;
        try {
            File dir = diagnosticsDir();
            if (!dir.exists() && !dir.mkdirs())
                return;
            try (PrintWriter writer = new PrintWriter(new OutputStreamWriter(
                    new FileOutputStream(logFile(), true), StandardCharsets.UTF_8))) {
                writer.println("TIARCA diagnostic log");
                writer.println("Version: " + BuildConfig.VERSION_NAME + " (" +
                        BuildConfig.VERSION_CODE + ")");
                writer.println("Commit: " + BuildConfig.SOURCE_COMMIT);
                writer.println("Android: " + Build.VERSION.RELEASE + " (SDK " +
                        Build.VERSION.SDK_INT + ")");
                writer.println("Device: " + safeHeaderValue(Build.MANUFACTURER) + " " +
                        safeHeaderValue(Build.MODEL));
                writer.println("Locale: " + Locale.getDefault().toLanguageTag());
                writer.println("Timezone: " + TimeZone.getDefault().getID());
                writer.println("Privacy: chat contents and credentials are intentionally excluded; " +
                        "logged values also pass through a redaction filter.");
                writer.println();
            }
        } catch (IOException ignored) {
        }
    }

    private static void writeSafeStackTrace(PrintWriter writer, Throwable error) {
        Throwable current = error;
        int depth = 0;
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            writer.println((depth == 0 ? "  exception=" : "  causedBy=") +
                    current.getClass().getName());
            StackTraceElement[] stack = current.getStackTrace();
            int count = Math.min(stack.length, MAX_STACK_FRAMES);
            for (int i = 0; i < count; i++)
                writer.println("    at " + stack[i]);
            if (stack.length > count)
                writer.println("    ... " + (stack.length - count) + " more");
            Throwable next = current.getCause();
            if (next == current)
                break;
            current = next;
            depth++;
        }
        if (current != null)
            writer.println("    ... additional cause(s) omitted");
    }

    static String sanitizeForTests(String value) {
        return sanitize(value);
    }

    private static String sanitize(String value) {
        if (value == null)
            return "";
        String result = value.replace('\r', ' ').replace('\n', ' ');
        result = URL_USERINFO.matcher(result).replaceAll("$1[redacted]@");
        result = NICKSERV_IDENTIFY.matcher(result).replaceAll("$1 [redacted]");
        result = IRC_SECRET_COMMAND.matcher(result).replaceAll("$1 [redacted]");
        result = SECRET_KV.matcher(result).replaceAll("$1=[redacted]");
        result = EMAIL.matcher(result).replaceAll("[email]");
        result = IPV4.matcher(result).replaceAll("[ip]");
        if (result.length() > MAX_MESSAGE_CHARS)
            result = result.substring(0, MAX_MESSAGE_CHARS) + "…";
        return result;
    }

    private static String sanitizeCategory(String value) {
        if (value == null || value.trim().isEmpty())
            return "GENERAL";
        return value.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    private static String sanitizeThreadName(String value) {
        if (value == null || value.trim().isEmpty())
            return "unknown";
        String sanitized = value.replaceAll("[^A-Za-z0-9_.-]", "_");
        return sanitized.length() <= 80 ? sanitized : sanitized.substring(0, 80);
    }

    private static String safeHeaderValue(String value) {
        if (value == null || value.trim().isEmpty())
            return "unknown";
        return value.replace('\r', ' ').replace('\n', ' ').trim();
    }

    private static void ensureInitialized(Context context) {
        if (sInitialized)
            return;
        initialize(context);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static File diagnosticsDir() {
        return new File(sContext.getFilesDir(), DIR_NAME);
    }

    private static File logFile() {
        return new File(diagnosticsDir(), LOG_NAME);
    }

    private static File oldLogFile() {
        return new File(diagnosticsDir(), OLD_LOG_NAME);
    }

    private static void rotateIfNeededLocked() {
        File current = logFile();
        if (!current.isFile() || current.length() < MAX_LOG_BYTES)
            return;
        File old = oldLogFile();
        if (old.exists())
            old.delete();
        current.renameTo(old);
        writeHeaderLocked();
    }

    private static void clearFilesLocked() {
        File current = logFile();
        File old = oldLogFile();
        if (current.exists())
            current.delete();
        if (old.exists())
            old.delete();
    }

    private static void copy(File source, BufferedOutputStream output) throws IOException {
        try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(source))) {
            byte[] buffer = new byte[16 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1)
                output.write(buffer, 0, count);
        }
    }

    private static String timestamp() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
    }

    static synchronized void resetForTests() {
        sContext = null;
        sInitialized = false;
        sEnabled = false;
    }
}
