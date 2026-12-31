package com.lenerd46.spotifyplus.features;

import android.app.Activity;
import android.app.UiModeManager;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.PowerManager;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Choreographer;
import java.util.HashMap;
import java.util.Collections;
import java.util.Set;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsPhase3Settings;
import static com.lenerd46.spotifyplus.features.AppearanceProfiles.*;

/** One persisted profile and at most one transient editing session. */
public final class AppearanceController {
    public static final String STORE = "SpotifyPlusGlass";
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private static volatile SharedPreferences prefs;
    private static Context context;
    private static Map<String, Object> persisted = new HashMap<>();
    private static Map<String, Object> draft;
    private static long nextSession, session;
    private static boolean safe = true, refreshPending;
    private static boolean initialized, powerSave;
    private static SystemAccessibilityState system = SystemAccessibilityState.DEFAULT;
    private static volatile long generation;
    private static volatile ResolvedAppearanceConfig active = resolve(Collections.emptyMap(), system);
    private AppearanceController() {}

    public static synchronized void initialize(Context owner) {
        if (initialized) return;
        context = owner.getApplicationContext() == null ? owner : owner.getApplicationContext();
        prefs = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        read();
        // One application receiver. Re-read the system state on resume if registration is restricted.
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context ignored, Intent intent) { refreshSystem(); }
            };
            IntentFilter filter = new IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
            if (Build.VERSION.SDK_INT>=33) context.registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED);
            else context.registerReceiver(receiver,filter);
        } catch (RuntimeException ignored) {}
        system = readSystem();
        initialized=true;
        publish();
        ContentObserver accessibilityObserver=new ContentObserver(main) {
            @Override public void onChange(boolean selfChange) { refreshSystem(); }
        };
        // Some Android versions expose transparency as a vendor setting. Missing
        // settings resolve to false; the explicit appearance override still works.
        for(Uri uri:new Uri[]{Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                Settings.Global.getUriFor("accessibility_reduce_transparency"),
                Settings.Secure.getUriFor("high_text_contrast_enabled"),
                Settings.Secure.getUriFor("reduce_transparency"),
                Settings.System.getUriFor("reduce_transparency_and_blur"),
                Settings.Secure.getUriFor("reduce_transparency_and_blur")}) {
            try { context.getContentResolver().registerContentObserver(uri,false,accessibilityObserver); }
            catch(RuntimeException ignored) {}
        }
        if(Build.VERSION.SDK_INT>=34) {
            try {
                UiModeManager manager=context.getSystemService(UiModeManager.class);
                if(manager!=null) manager.addContrastChangeListener(main::post,contrast->refreshSystem());
            } catch(RuntimeException ignored) {}
        }
        context.registerComponentCallbacks(new ComponentCallbacks2() {
            @Override public void onConfigurationChanged(Configuration config) { main.post(AppearanceController::refreshSystem); }
            @Override public void onLowMemory() { main.post(AppearanceController::disableCapture); }
            @Override public void onTrimMemory(int level) {
                if (level >= TRIM_MEMORY_RUNNING_LOW) main.post(AppearanceController::disableCapture);
            }
        });
    }

    private static void read() {
        Map<String, ?> existing = prefs.getAll();
        persisted = migrated(existing);
        if (integer(existing, "schema_version", 0) < 1) {
            SharedPreferences.Editor edit = prefs.edit().putInt("schema_version", 1).putString("preset", "balanced");
            if (persisted.containsKey("override_glass_intensity"))
                edit.putInt("override_glass_intensity", integer(persisted, "override_glass_intensity", -1));
            edit.apply();
        }
    }

    private static SystemAccessibilityState readSystem() {
        if (context == null) return SystemAccessibilityState.DEFAULT;
        try {
            PowerManager power=context.getSystemService(PowerManager.class);
            powerSave=power!=null && power.isPowerSaveMode();
        } catch (RuntimeException ignored) {}
        boolean high = false, transparency = false;
        try {
            high = Settings.Secure.getInt(context.getContentResolver(), "high_text_contrast_enabled", 0) != 0;
            transparency = Settings.Global.getInt(context.getContentResolver(), "accessibility_reduce_transparency", 0) != 0
                    || Settings.Secure.getInt(context.getContentResolver(), "reduce_transparency", 0) != 0
                    || Settings.Secure.getInt(context.getContentResolver(),"reduce_transparency_and_blur",0)!=0
                    || Settings.System.getInt(context.getContentResolver(),"reduce_transparency_and_blur",0)!=0;
        } catch (RuntimeException ignored) {}
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                UiModeManager manager = context.getSystemService(UiModeManager.class);
                high |= manager != null && manager.getContrast() >= .5f;
            } catch (RuntimeException ignored) {}
        }
        return new SystemAccessibilityState(high, transparency, !LyricsPhase3Settings.areSystemAnimatorsEnabled(context));
    }

    public static synchronized boolean isInitialized() { return initialized; }
    public static ResolvedAppearanceConfig getActiveConfig() { return active; }
    public static long generation() { return generation; }
    public static void addListener(Runnable listener) { listeners.addIfAbsent(listener); }
    public static void removeListener(Runnable listener) { listeners.remove(listener); }

    public static synchronized void onResume(Activity activity) {
        safe = true;
        refreshSystem();
    }
    private static synchronized void refreshSystem() {
        system = readSystem();
        publish();
    }
    public static synchronized void disableCapture() {
        if (!safe) return;
        safe = false;
        publish();
        // The latch changes immediately; release after a draw/capture has unwound.
        main.post(GlassStyle::releaseBitmaps);
    }
    /** Serialize restore and Apply so a stale editor can never overwrite a restored profile. */
    public static synchronized boolean restoreProfile(Context owner, Map<String,?> snapshot) {
        SharedPreferences store = owner.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        Map<String,Object> restored = AppearanceProfiles.restoreSnapshot(store.getAll(), snapshot);
        SharedPreferences.Editor edit = store.edit();
        for (String key : KEYS) if (!restored.containsKey(key)) edit.remove(key);
        for (Map.Entry<String,Object> entry : restored.entrySet()) put(edit,entry.getKey(),entry.getValue());
        boolean committed = edit.commit();
        if (prefs != null) {
            // Android changes the in-memory prefs even when disk commit fails.
            draft=null;
            read();
            publish();
            scheduleRefresh();
        }
        return committed;
    }

    private static void put(SharedPreferences.Editor edit, String key, Object value) {
        if (value instanceof Integer i) edit.putInt(key,i);
        else if (value instanceof Boolean b) edit.putBoolean(key,b);
        else if (value instanceof String text) edit.putString(key,text);
        else if (value instanceof Long l) edit.putLong(key,l);
        else if (value instanceof Float f) edit.putFloat(key,f);
        else if (value instanceof Set<?> set) {
            Set<String> strings=new java.util.HashSet<>();
            for (Object item:set) if (item instanceof String text) strings.add(text);
            edit.putStringSet(key,strings);
        } else edit.remove(key);
    }

    public static synchronized long beginPreview() {
        draft = new HashMap<>(persisted);
        session = ++nextSession;
        publish();
        scheduleRefresh();
        return session;
    }
    public static synchronized long beginPreviewIfIdle() {
        return draft == null ? beginPreview() : 0;
    }
    public static synchronized boolean hasChanges(long id) {
        return draft != null && id == session && !draft.equals(persisted);
    }
    public static synchronized Map<String, Object> previewValues(long id) {
        return new HashMap<>(draft != null && id == session ? draft : persisted);
    }
    public static synchronized boolean updatePreview(long id, String key, Object value) {
        if (draft == null || id != session || !KEYS.contains(key)) return false;
        if (value == null) draft.remove(key);
        else draft.put(key, value);
        publish();
        return true;
    }
    public static synchronized boolean isPreviewActive(long id) { return draft != null && id == session; }

    public static synchronized void resetOverrides(long id) {
        if (draft == null || id != session) return;
        OVERRIDES.forEach(draft::remove);
        publish();
    }
    public static synchronized void resetDefaults(long id) {
        if (draft == null || id != session) return;
        KEYS.forEach(draft::remove);
        publish();
    }
    public static synchronized boolean applyPreview(long id) {
        if (prefs == null || draft == null || id != session) return false;
        if (draft.equals(persisted)) { draft=null; publish(); return true; }
        SharedPreferences.Editor edit = prefs.edit();
        draft.put("intensity", active.intensity());
        for (String key : KEYS) {
            put(edit,key,draft.get(key));
        }
        edit.apply();
        persisted = draft;
        draft = null;
        publish();
        return true;
    }
    public static synchronized void cancelPreview(long id) {
        if (id == session && draft != null) { draft = null; publish(); }
    }

    private static synchronized void publish() {
        ResolvedAppearanceConfig resolved = resolve(draft == null ? persisted : draft, system, safe, powerSave);
        if (resolved.equals(active)) return;
        active = resolved;
        generation++;
        scheduleRefresh();
    }

    private static synchronized void scheduleRefresh() {
        if (refreshPending) return;
        refreshPending = true;
        main.post(() -> Choreographer.getInstance().postFrameCallback(time -> {
            synchronized (AppearanceController.class) { refreshPending = false; }
            for (Runnable listener : listeners) {
                try { listener.run(); } catch (Throwable error) { android.util.Log.w("SpotifyPlusAppearance","Appearance refresh failed: "+error.getClass().getSimpleName()); }
            }
            GlassStyle.refresh();
        }));
    }
}
