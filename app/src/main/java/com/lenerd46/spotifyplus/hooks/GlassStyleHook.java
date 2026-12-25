package com.lenerd46.spotifyplus.hooks;
import android.content.Context;
import android.view.View;
import com.lenerd46.spotifyplus.features.GlassStyle;
import de.robv.android.xposed.*;
public final class GlassStyleHook extends SpotifyHook {
    private final Context context;
    public GlassStyleHook(Context context){this.context=context;}
    protected void hook(){
        GlassStyle.initialize(context);
        XposedHelpers.findAndHookMethod(android.app.Activity.class,"onResume",new XC_MethodHook(){
            protected void beforeHookedMethod(MethodHookParam p){com.lenerd46.spotifyplus.features.AppearanceDiagnostics.snapshot("resume",(android.app.Activity)p.thisObject);}
            protected void afterHookedMethod(MethodHookParam p){com.lenerd46.spotifyplus.features.AppearanceController.onResume((android.app.Activity)p.thisObject); GlassStyle.observe((android.app.Activity)p.thisObject);}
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
}
