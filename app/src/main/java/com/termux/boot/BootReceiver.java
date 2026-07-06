package com.termux.boot;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.util.Arrays;

public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "termux";

    @SuppressLint("SdCardPath")
    private static final String BOOT_SCRIPT_PATH = "/data/data/com.termux/files/home/.termux/boot";

    // Constants from TermuxService.
    private static final String TERMUX_SERVICE = "com.termux.app.TermuxService";
    private static final String ACTION_EXECUTE = "com.termux.service_execute";
    private static final String EXTRA_EXECUTE_IN_BACKGROUND = "com.termux.execute.background";

    // Historically this receiver scheduled a JobScheduler job (with a short
    // override deadline) per boot script, and that job -- once it ran --
    // would ask TermuxService to run the script as a foreground service. On
    // at least one device/Android version the scheduled job never actually
    // gets dispatched (JobStatus stays READY/RUNNABLE indefinitely, well
    // past its own deadline, and BootJobService#onStartJob is simply never
    // called) -- a silent, unrecoverable failure with nothing to catch or
    // log.
    //
    // A tempting alternative is to skip TermuxService entirely and exec the
    // scripts directly from this process (it shares Termux's UID, see the
    // sharedUserId in AndroidManifest, so it can read/exec files under
    // PREFIX/HOME directly). That was tried, and it does run the script --
    // but the forked daemon (e.g. sshd) never escapes this process's own
    // per-process cgroup, and when Android eventually reclaims this
    // short-lived receiver-triggered process (which it always does, no
    // matter how long a helper Service artificially stays started), the
    // cgroup teardown kills everything still in it, including the
    // already-detached daemon. Forking the same daemon from an interactive
    // Termux session never has this problem, because that fork happens
    // inside TermuxService's own (long-lived, normally-foreground) process
    // instead. So: still skip the unreliable JobScheduler hop, but still
    // hand the actual execution to TermuxService, just triggered directly
    // and synchronously from here instead of through a job that may never
    // run.
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;

        File bootScriptDir = new File(BOOT_SCRIPT_PATH);
        File[] files = bootScriptDir.listFiles();
        if (files == null) files = new File[0];

        // Sort files so that they get executed in a repeatable and logical order.
        Arrays.sort(files, (f1, f2) -> f1.getName().compareTo(f2.getName()));

        StringBuilder logMessage = new StringBuilder();
        for (File file : files) {
            if (!file.isFile()) continue;

            if (logMessage.length() > 0) logMessage.append(", ");
            logMessage.append(file.getName());

            ensureFileReadableAndExecutable(file);
            executeScript(context, file);
        }

        if (logMessage.length() > 0) {
            Log.i(TAG, "Executed files at boot: " + logMessage);
        } else {
            Log.i(TAG, "No files to execute at boot");
        }
    }

    private static void executeScript(Context context, File file) {
        Uri scriptUri = new Uri.Builder().scheme("com.termux.file").path(file.getAbsolutePath()).build();
        Intent executeIntent = new Intent(ACTION_EXECUTE, scriptUri);
        executeIntent.setClassName("com.termux", TERMUX_SERVICE);
        executeIntent.putExtra(EXTRA_EXECUTE_IN_BACKGROUND, true);

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(executeIntent);
            } else {
                context.startService(executeIntent);
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to start TermuxService for boot script: " + file.getAbsolutePath(), e);
        }
    }

    /** Ensure readable and executable file if user forgot to do so. */
    @SuppressWarnings("ResultOfMethodCallIgnored")
    private static void ensureFileReadableAndExecutable(File file) {
        if (!file.canRead()) file.setReadable(true);
        if (!file.canExecute()) file.setExecutable(true);
    }
}
