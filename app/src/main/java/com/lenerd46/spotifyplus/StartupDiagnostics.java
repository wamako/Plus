package com.lenerd46.spotifyplus;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.util.Log;

import com.lenerd46.spotifyplus.api2.Api2Runtime;
import com.lenerd46.spotifyplus.api2.DiagnosticDigest;
import com.lenerd.spotifyplus.module.diagnostics.HookHealth;

import de.robv.android.xposed.XposedBridge;

import java.util.Map;
import java.util.Arrays;
import java.util.concurrent.ConcurrentSkipListMap;

/** Collects non-sensitive startup and compatibility details for troubleshooting. */
public final class StartupDiagnostics {
    private static final String TAG = "SpotifyPlus:Startup";
    private static final Map<String, String> initialized = new ConcurrentSkipListMap<>();
    private static final Map<String, String> setupFailures = new ConcurrentSkipListMap<>();
    private static final Map<String, String> runtimeFailures = new ConcurrentSkipListMap<>();

    @FunctionalInterface
    public interface Setup {
        void run() throws Throwable;
    }

    private StartupDiagnostics() {}

    public static void initialize(String name, Setup setup) {
        try {
            setup.run();
            initialized.put(name, "ready");
            setupFailures.remove(name);
        } catch (Throwable error) {
            if (error instanceof VirtualMachineError fatal) throw fatal;
            if (error instanceof ThreadDeath death) throw death;
            setupFailures.put(name, error.getClass().getSimpleName());
            initialized.remove(name);
            Log.e(TAG, name + " could not initialize; continuing without it", error);
            XposedBridge.log("[SpotifyPlus] " + name + " could not initialize; continuing without it: " + error.getClass().getSimpleName());
        }
    }

    public static void recordRuntimeFailure(String name, Throwable error) {
        runtimeFailures.put(name, error == null ? "Unknown error" : error.getClass().getSimpleName());
        Log.e(TAG, name + " failed during startup", error);
        XposedBridge.log("[SpotifyPlus] " + name + " failed during startup: " + runtimeFailures.get(name));
    }

    public static String compatibilitySummary(Context context) {
        String spotifyVersion = spotifyVersion(context);
        return "Spotify " + spotifyVersion + " — " + compatibilityStatus(spotifyVersion)
                + "\nExtensions: " + Api2Runtime.diagnosticStatus()
                + "\nOptional hook setup failures: " + setupFailures.size();
    }

    public static String buildReport(Context context) {
        String spotifyVersion = spotifyVersion(context);
        StringBuilder report = new StringBuilder("Spotify Plus diagnostics\n");
        report.append("Spotify Plus: ").append(BuildConfig.VERSION_NAME).append("\n");
        report.append("Spotify: ").append(spotifyVersion).append("\n");
        report.append("Compatibility: ").append(compatibilityStatus(spotifyVersion)).append("\n");
        report.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append("\n");
        report.append("Android: ").append(Build.VERSION.RELEASE).append(" (API ")
                .append(Build.VERSION.SDK_INT).append(")\n");
        report.append("ABI: ").append(Build.SUPPORTED_ABIS.length == 0 ? "unknown" : Build.SUPPORTED_ABIS[0]).append("\n");
        report.append("Extensions: ").append(Api2Runtime.diagnosticStatus()).append("\n");

        report.append("Optional hook setup: ").append(initialized.size()).append(" ready, ")
                .append(setupFailures.size()).append(" failed\n");
        for (Map.Entry<String, String> failure : setupFailures.entrySet()) {
            report.append("  Failed: ").append(failure.getKey()).append(" — ").append(failure.getValue()).append("\n");
        }
        report.append("Startup operation failures: ").append(runtimeFailures.size()).append("\n");
        for (Map.Entry<String, String> failure : runtimeFailures.entrySet()) {
            report.append("  Failed: ").append(failure.getKey()).append(" — ").append(failure.getValue()).append("\n");
        }

        int api2Hooks = 0;
        int api2SetupFailures = 0;
        long api2RuntimeErrors = 0;
        try {
            for (HookHealth.Snapshot snapshot : HookHealth.snapshots()) {
                api2Hooks++;
                if (snapshot.setupFailed()) api2SetupFailures++;
                api2RuntimeErrors += snapshot.errorCount();
            }
        } catch (Throwable ignored) {
            // Diagnostics must remain available even if the optional API-2 reporter fails.
        }
        report.append("API-2 hook health: ").append(api2Hooks).append(" tracked, ")
                .append(api2SetupFailures).append(" setup failures, ")
                .append(api2RuntimeErrors).append(" runtime errors\n");
        return report.toString().trim();
    }

    /** Returns only Spotify Plus-owned startup and hook diagnostics, redacted and byte bounded. */
    public static String buildBoundedReport(Context context) {
        return DiagnosticDigest.digest(
                Arrays.asList(buildReport(context).split("\\R")),
                DiagnosticDigest.DEFAULT_MAX_UTF8_BYTES);
    }

    private static String spotifyVersion(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo("com.spotify.music", 0);
            return info.versionName == null || info.versionName.isBlank() ? "unknown" : info.versionName;
        } catch (Throwable error) {
            return "unavailable (" + error.getClass().getSimpleName() + ")";
        }
    }

    private static String compatibilityStatus(String version) {
        if ("9.2.0.2053".equals(version)) {
            return "partial validation; playback command resolution was adapted, while legacy UI/resource hooks are not fully validated";
        }
        if ("9.1.94.1929".equals(version)) {
            return "configured reference version; validate features on-device after updates";
        }
        return "no validation record for this Spotify version";
    }

}
