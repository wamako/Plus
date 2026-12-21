package com.lenerd46.spotifyplus.features;
import android.app.*;
import android.content.*;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import com.lenerd46.spotifyplus.References;
import de.robv.android.xposed.*;
import org.json.*;
import java.util.*;

/** Custom timers use Spotify's own media session and survive screen-off during playback. */
public final class CustomSleepTimer {
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final SleepTimerState state=new SleepTimerState();
    private static volatile MediaController controller;
    private static AlarmManager alarms;
    private static AlarmManager.OnAlarmListener alarm;
    private static Runnable fallback;
    private static SharedPreferences preferences;
    private static boolean initialized;
    private CustomSleepTimer(){}
    public static void initialize(Context context){
        if(initialized)return;initialized=true;
        alarms=(AlarmManager)context.getSystemService(Context.ALARM_SERVICE);
        preferences=context.getSharedPreferences("SpotifyPlus",Context.MODE_PRIVATE);
        XposedHelpers.findAndHookMethod(MediaSession.class,"setPlaybackState",PlaybackState.class,new XC_MethodHook(){protected void afterHookedMethod(MethodHookParam p){MediaController current=((MediaSession)p.thisObject).getController();if("com.spotify.music".equals(current.getPackageName()))controller=current;}});
        com.lenerd46.spotifyplus.hooks.RemoveCreateButtonHook.registerSideButton("Sleep timer",-408,CustomSleepTimer::show);
    }
    public static void cancel(){
        state.cancel();if(alarm!=null&&alarms!=null)alarms.cancel(alarm);if(fallback!=null)main.removeCallbacks(fallback);alarm=null;fallback=null;
    }
    private static void start(long minutes){
        if(controller==null)throw new IllegalStateException("Start Spotify playback before setting a sleep timer.");
        cancel();long token=state.start(SystemClock.elapsedRealtime(),minutes);
        Runnable expire=()->{if(state.takeExpired(token,SystemClock.elapsedRealtime())){
            if(alarm!=null)alarms.cancel(alarm);if(fallback!=null)main.removeCallbacks(fallback);alarm=null;fallback=null;
            MediaController current=controller;if(current!=null)current.getTransportControls().pause();
        }};
        alarm=expire::run;fallback=expire;
        try{alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP,state.deadline(),"SpotifyPlusCustomSleepTimer",alarm,main);
            main.postDelayed(fallback,Math.multiplyExact(minutes,60000L));
        }catch(RuntimeException error){cancel();throw new IllegalStateException("Could not schedule the sleep timer: "+error.getMessage(),error);}
    }
    private static String label(long minutes){return minutes%60==0?(minutes/60)+((minutes==60)?" hour":" hours"):minutes+" minutes";}
    public static void show(){Activity a=References.currentActivity;if(a!=null&&preferences!=null)a.runOnUiThread(()->{PageState draft=new PageState();LayoutUi.recreateWith(a,(owner,dismiss)->FeatureSheets.showAdaptive("Sleep timer",root->new Page(owner,root,draft),dismiss));});}
    private static final class PageState { String duration=""; boolean hours,save,editing; }
    private static final class Page {
        final Activity activity;final LinearLayout presets;final TextView status,error;final EditText input;
        final SavedTimerDurations values;final PageState draft;
        Page(Activity a,LinearLayout root,PageState draft){
            this.draft=draft;
            values=new SavedTimerDurations(loadPresets(),this::persist);
            activity = a;
            LinearLayout summary = FeatureSheets.column(a);
            int pad = FeatureSheets.dp(a, LayoutUi.spacing(a).paddingDp());
            int gap = FeatureSheets.dp(a, LayoutUi.spacing(a).gapDp());
            summary.setPadding(pad, pad, pad, 0);
            status = FeatureSheets.text(a, "", 16);
            status.setPadding(0, 0, 0, gap);
            SheetStyle.notice(summary, status);
            summary.addView(status);
            summary.addView(SheetStyle.action(a, "Cancel active timer", () -> { cancel(); refreshStatus(); }));
            LinearLayout.LayoutParams summaryParams = new LinearLayout.LayoutParams(-1, -2);
            summaryParams.bottomMargin = gap;
            root.addView(summary, summaryParams);
            LinearLayout form = SheetStyle.card(a);
            root.addView(form);
            TextView duration = FeatureSheets.text(a, "Pause playback after a custom duration", 17);
            SheetStyle.heading(duration);
            SheetStyle.cardText(duration);
            duration.setPadding(0, 0, 0, gap);
            form.addView(duration);
            input = new EditText(a);
            SheetStyle.field(input);
            input.setHint("Duration");
            input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
            input.setSingleLine(true);
            input.setText(draft.duration);
            LayoutUi.watchText(input, value -> draft.duration = value);
            form.addView(input);
            LinearLayout units = new LayoutUi.AdaptiveRow(a, 240, LayoutUi.spacing(a).gapDp());
            units.setPadding(0, gap, 0, gap);
            Button min = SheetStyle.choice(a, "Minutes", () -> {});
            Button hr = SheetStyle.choice(a, "Hours", () -> {});
            Runnable select = () -> {
                SheetStyle.select(min, !draft.hours);
                SheetStyle.select(hr, draft.hours);
                min.setText(draft.hours ? "Minutes" : "✓ Minutes");
                hr.setText(draft.hours ? "✓ Hours" : "Hours");
            };
            min.setOnClickListener(v -> { draft.hours = false; select.run(); });
            hr.setOnClickListener(v -> { draft.hours = true; select.run(); });
            select.run();
            units.addView(min, new LinearLayout.LayoutParams(0, -2, 1));
            units.addView(hr, new LinearLayout.LayoutParams(0, -2, 1));
            form.addView(units);

            Button saving = SheetStyle.choice(a, "Save as preset: " + (draft.save ? "Yes" : "No"), () -> {});
            SheetStyle.select(saving, draft.save);
            saving.setOnClickListener(v -> {
                draft.save = !draft.save;
                SheetStyle.select(saving, draft.save);
                saving.setText(draft.save ? "Save as preset: Yes" : "Save as preset: No");
            });
            form.addView(saving);
            error = FeatureSheets.text(a, "", 14);
            SheetStyle.error(error);
            root.addView(error);
            root.addView(SheetStyle.primary(a,"Start sleep timer",()->{try{long minutes=SleepTimerState.minutes(input.getText().toString(),draft.hours);start(minutes);if(draft.save){values.add(minutes);render();}error.setText("");refreshStatus();}catch(Exception e){error.setText(e.getMessage());refreshStatus();}}));
            root.addView(SheetStyle.action(a,"Save preset for player menu",()->{try{long minutes=SleepTimerState.minutes(input.getText().toString(),draft.hours);values.add(minutes);render();error.setText("");FeatureSheets.toast("Saved. Reopen the player's Sleep timer menu to use it.");}catch(Exception e){error.setText(e.getMessage());}}));
            LinearLayout saved = new LayoutUi.AdaptiveRow(a, 320, LayoutUi.spacing(a).gapDp());
            saved.setGravity(Gravity.CENTER_VERTICAL);
            saved.addView(SheetStyle.section(a, "Saved timers"));
            Button edit = SheetStyle.choice(a, draft.editing ? "Done" : "Edit saved timers", () -> {});
            edit.setOnClickListener(v -> {
                draft.editing = !draft.editing;
                edit.setText(draft.editing ? "Done" : "Edit saved timers");
                render();
            });
            saved.addView(edit);
            saved.setPadding(0, 0, 0, gap);
            root.addView(saved);
            presets=FeatureSheets.column(a);root.addView(presets);
            render();refreshStatus();Runnable ticker=new Runnable(){public void run(){if(!status.isAttachedToWindow())return;refreshStatus();status.postDelayed(this,1000);}};
            status.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){public void onViewAttachedToWindow(View v){status.post(ticker);}public void onViewDetachedFromWindow(View v){status.removeCallbacks(ticker);}});
        }
        void refreshStatus(){long left=state.remaining(SystemClock.elapsedRealtime());status.setText(left==0?"No active custom timer":"Playback pauses in "+((left+59999)/60000)+" minutes");}
        List<Long> loadPresets(){
            List<Long> loaded=new ArrayList<>();
            try{JSONArray stored=new JSONArray(preferences.getString("custom_sleep_timers","[{\"value\":5,\"unit\":false},{\"value\":10,\"unit\":false},{\"value\":15,\"unit\":false},{\"value\":30,\"unit\":false},{\"value\":45,\"unit\":false},{\"value\":1,\"unit\":true}]"));for(int i=0;i<stored.length();i++){JSONObject item=stored.getJSONObject(i);try{loaded.add(SleepTimerState.minutes(item.get("value").toString(),item.optBoolean("unit")));}catch(Exception ignored){}}}catch(Exception ignored){}
            return loaded;
        }
        void persist(List<Long> durations){JSONArray array=new JSONArray();for(long minutes:durations){JSONObject value=new JSONObject();try{value.put("value",minutes);value.put("unit",false);array.put(value);}catch(JSONException e){throw new IllegalStateException(e);}}if(!preferences.edit().putString("custom_sleep_timers",array.toString()).commit())throw new IllegalStateException("Could not save timers");}
        void edit(Runnable action){try{action.run();render();error.setText("");}catch(Exception e){error.setText(e.getMessage());}}
        void render(){presets.removeAllViews();List<Long> durations=values.list();for(int i=0;i<durations.size();i++){final int index=i;long minutes=durations.get(i);LinearLayout row=new LayoutUi.AdaptiveRow(activity,300,LayoutUi.spacing(activity).gapDp());Button play=SheetStyle.action(activity,label(minutes),()->{try{start(minutes);error.setText("");refreshStatus();}catch(Exception e){error.setText(e.getMessage());}});row.addView(play,new LinearLayout.LayoutParams(0,-2,1));
            if(draft.editing){Button up=SheetStyle.action(activity,"↑",()->edit(()->values.moveUp(index)));up.setContentDescription("Move timer up");row.addView(up);Button remove=SheetStyle.action(activity,"×",()->edit(()->values.remove(index)));remove.setContentDescription("Remove timer");row.addView(remove);}row.setPadding(0, 0, 0, FeatureSheets.dp(activity, LayoutUi.spacing(activity).gapDp()));presets.addView(row);
        }}
    }
}
