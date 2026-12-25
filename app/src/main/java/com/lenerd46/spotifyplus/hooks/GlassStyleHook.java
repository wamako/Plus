package com.lenerd46.spotifyplus.hooks;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.view.Display;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsPhase3Settings;
import com.lenerd46.spotifyplus.beautifullyrics.entities.ScreenAwakePolicy;
import com.lenerd46.spotifyplus.features.GlassStyle;
import de.robv.android.xposed.*;
public final class GlassStyleHook extends SpotifyHook {
    private final Context context;
    public GlassStyleHook(Context context){this.context=context;}
    protected void hook(){
        GlassStyle.initialize(context);
        XposedHelpers.findAndHookMethod(android.app.Activity.class,"onResume",new XC_MethodHook(){
            protected void beforeHookedMethod(MethodHookParam p){com.lenerd46.spotifyplus.features.AppearanceDiagnostics.snapshot("resume",(android.app.Activity)p.thisObject);}
            protected void afterHookedMethod(MethodHookParam p){
                Activity activity = (Activity) p.thisObject;
                com.lenerd46.spotifyplus.features.AppearanceController.onResume(activity);
                GlassStyle.observe(activity);
                applyPreferredDisplayMode(activity);
            }
        });
        XposedHelpers.findAndHookMethod(android.app.Activity.class,"onPause",new XC_MethodHook(){
            protected void beforeHookedMethod(MethodHookParam p){GlassStyle.pause((android.app.Activity)p.thisObject);}
        });
        if (com.lenerd46.spotifyplus.BuildConfig.DEBUG) {
            XposedHelpers.findAndHookMethod(android.app.Activity.class,"onStop",new XC_MethodHook(){
                protected void afterHookedMethod(MethodHookParam p){com.lenerd46.spotifyplus.features.AppearanceDiagnostics.snapshot("stop",(android.app.Activity)p.thisObject);}
            });
        }
        XposedHelpers.findAndHookMethod(View.class,"onDetachedFromWindow",new XC_MethodHook(){
            protected void beforeHookedMethod(MethodHookParam p){
                if(!GlassStyle.shouldHandleViewEvents())return;
                GlassStyle.detach((View)p.thisObject);
            }
        });
        XposedHelpers.findAndHookMethod(View.class,"onAttachedToWindow",new XC_MethodHook(){
            protected void afterHookedMethod(MethodHookParam p){
                if(!GlassStyle.shouldHandleViewEvents())return;
                try{GlassStyle.apply((View)p.thisObject);}catch(Throwable error){XposedBridge.log("[SpotifyPlus][Glass] "+error);}
            }
        });
    }

    /**
     * Applies or resets {@link WindowManager.LayoutParams#preferredDisplayModeId} at the active
     * physical resolution when {@code display_force_120hz} is toggled in {@code SpotifyPlus} prefs.
     */
    public static void applyPreferredDisplayMode(Activity activity) {
        if (activity == null || activity.isFinishing() || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return;
        }
        try {
            if (activity.isDestroyed()) return;
            Window window = activity.getWindow();
            if (window == null) return;
            WindowManager.LayoutParams lp = window.getAttributes();
            if (lp == null) return;
            SharedPreferences prefs = activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
            boolean force120Hz = LyricsPhase3Settings.isDisplayForce120Hz(prefs);
            int targetModeId = 0;
            if (force120Hz) {
                Display display = null;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    try {
                        display = activity.getDisplay();
                    } catch (RuntimeException ignored) {
                    }
                }
                if (display == null && activity.getWindowManager() != null) {
                    display = activity.getWindowManager().getDefaultDisplay();
                }
                if (display != null) {
                    Display.Mode activeMode = display.getMode();
                    Display.Mode[] supportedModes = display.getSupportedModes();
                    if (activeMode != null && supportedModes != null && supportedModes.length > 0) {
                        ScreenAwakePolicy.DisplayModeCandidate[] candidates =
                                new ScreenAwakePolicy.DisplayModeCandidate[supportedModes.length];
                        for (int i = 0; i < supportedModes.length; i++) {
                            Display.Mode mode = supportedModes[i];
                            if (mode != null) {
                                candidates[i] = new ScreenAwakePolicy.DisplayModeCandidate(
                                        mode.getModeId(),
                                        mode.getPhysicalWidth(),
                                        mode.getPhysicalHeight(),
                                        mode.getRefreshRate()
                                );
                            }
                        }
                        targetModeId = ScreenAwakePolicy.selectBestHighRefreshModeId(
                                true,
                                Build.VERSION.SDK_INT,
                                candidates,
                                activeMode.getPhysicalWidth(),
                                activeMode.getPhysicalHeight(),
                                ScreenAwakePolicy.DEFAULT_HIGH_REFRESH_MIN_HZ
                        );
                    }
                }
            }
            if (lp.preferredDisplayModeId != targetModeId) {
                lp.preferredDisplayModeId = targetModeId;
                window.setAttributes(lp);
            }
        } catch (RuntimeException ignored) {
        } catch (Throwable error) {
            XposedBridge.log("[SpotifyPlus][Display] " + error);
        }
    }
}
