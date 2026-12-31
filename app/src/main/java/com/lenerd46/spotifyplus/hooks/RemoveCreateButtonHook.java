package com.lenerd46.spotifyplus.hooks;

import android.app.Activity;
import android.content.*;
import android.content.res.Resources;
import android.content.res.XModuleResources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.util.AttributeSet;
import android.util.Pair;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import android.window.OnBackInvokedDispatcher;
import androidx.annotation.NonNull;
import androidx.appcompat.widget.AppCompatTextView;
import androidx.documentfile.provider.DocumentFile;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.google.android.material.slider.LabelFormatter;
import com.google.android.material.slider.Slider;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.lenerd46.spotifyplus.*;
import com.lenerd46.spotifyplus.beautifullyrics.entities.LyricsPhase3Settings;
import com.lenerd46.spotifyplus.beautifullyrics.translation.LyricsTranslationService;
import com.lenerd46.spotifyplus.features.ShareTrackingSanitizer;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import org.json.JSONArray;
import org.json.JSONObject;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindField;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.enums.MatchType;
import org.luckypray.dexkit.query.matchers.*;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.ClassDataList;

import java.io.*;
import java.lang.ref.WeakReference;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

public class RemoveCreateButtonHook extends SpotifyHook {
    private static final int SETTINGS_OVERLAY_ID = 0x53504c53;

    private static final int DETAILED_SETTINGS_OVERLAY_ID = 0x53504c54;
    private static final int MARKETPLACE_OVERLAY_ID = 0x53504c55;
    private int idToUse = 8001;
    private int settingsTitleId;
    private SharedPreferences prefs;
    private final Context context;
    private final static ConcurrentHashMap<Pair<Integer, String>, List<SettingItem.SettingSection>> scriptSettings = new ConcurrentHashMap<>();
    private final static ConcurrentHashMap<Pair<Integer, String>, Runnable> scriptSideButtons = new ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicBoolean overlayShown = new java.util.concurrent.atomic.AtomicBoolean(false);
    private volatile Runnable settingsAction;
    private static volatile RemoveCreateButtonHook settingsOwner;

    public RemoveCreateButtonHook(final Context context) {
        this.context = context;
    }

    @Override
    protected void hook() {
        try {
            if (prefs == null) {
                prefs = context.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
            }

            new SwipePlayNextHook(prefs).init(lpparm, bridge);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                registerSideButton("Marketplace", -405, () -> com.lenerd.spotifyplus.module.hooks.SideDrawerHook.openRegistered("com.lenerd.marketplace"));
                registerSideButton("Extension settings", -406, () -> com.lenerd.spotifyplus.module.hooks.SideDrawerHook.openRegistered("com.lenerd.settings"));
                registerSideButton("Extensions", -407, com.lenerd.spotifyplus.module.hooks.SideDrawerHook::showExtensions);
            }
            registerSideButton("Bookmarks", -401, com.lenerd46.spotifyplus.features.BookmarksFeature::show);
            registerSideButton("Liquid Glass", -402, com.lenerd46.spotifyplus.features.GlassStyle::show);
            registerSideButton("Pocket lock", -410, com.lenerd46.spotifyplus.features.PocketTouchLock::show);
            registerSideButton("Desk HUD", -411, com.lenerd46.spotifyplus.features.DeskHud::show);

            // var clazz =
            // bridge.findClass(FindClass.create().matcher(ClassMatcher.create().usingStrings("tracks_section",
            // "footer_section",
            // "location").fieldCount(3).methodCount(2))).get(0).getInstance(lpparm.classLoader).getInterfaces()[0];
            //
            // var testThing =
            // bridge.findClass(FindClass.create().matcher(ClassMatcher.create().interfaceCount(0).modifiers(Modifier.PUBLIC
            // |
            // Modifier.FINAL).superClass(ClassMatcher.create()).methods(MethodsMatcher.create().count(3)
            // .add(MethodMatcher.create().modifiers(Modifier.PUBLIC |
            // Modifier.FINAL).returnType(boolean.class).params(ParametersMatcher.create().add(Object.class)).name("equals"))
            // .add(MethodMatcher.create().name("hashCode").returnType(int.class).paramCount(0).usingNumbers(31,
            // 0))
            // .add(MethodMatcher.create().name("<init>").paramCount(3))
            // ).fields(FieldsMatcher.create().count(3)
            // .add(FieldMatcher.create().type(Object.class))
            // .add(FieldMatcher.create().type(clazz))
            // )));
            //
            // XposedBridge.log("[SpotifyPlus] Test Thing Count: " +
            // testThing.toArray().length);
            // testThing.forEach(x -> XposedBridge.log("[SpotifyPlus] " + x.getName()));

            new NavigationBarHook(context, prefs).init(lpparm, bridge);

            settingsTitleId = SpotifyTitleOverride.registerTitle(References.getString(R.string.settings_header));

            // Spotify 9.2 sometimes dispatches the cloned drawer row's placeholder URI
            // through Activity.startActivity even when the callback proxy is accepted.
            // Consume that fallback before App Manager's generic spotify: interceptor sees it.
            XC_MethodHook settingsFallback = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Activity activity = (Activity) param.thisObject;
                    Intent intent = (Intent) param.args[0];
                    if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())
                            || !"spotify:null".equals(intent.getDataString())
                            || !intent.getBooleanExtra("is_internal_navigation", false)
                            || !"com.spotify.music.SpotifyMainActivity".equals(activity.getClass().getName())) return;
                    Runnable action = settingsAction;
                    if (action == null) return;
                    param.setResult(null);
                    activity.runOnUiThread(() -> runSideDrawerClick(settingsTitleId, action));
                }
            };
            XposedHelpers.findAndHookMethod(Activity.class, "startActivity", Intent.class, settingsFallback);
            XposedHelpers.findAndHookMethod(Activity.class, "startActivity", Intent.class, Bundle.class, settingsFallback);

            // var list =
            // bridge.findClass(FindClass.create().matcher(ClassMatcher.create().usingStrings("spotify:artist:",
            // "Failed requirement.", "spotify:concept:", "spotify:list:",
            // "podcast-chapters", "spotify:show:")));
            // Class<?> clazz = list.get(0).getInstance(lpparm.classLoader);

            Class<?> main = XposedHelpers.findClass("com.spotify.music.SpotifyMainActivity", lpparm.classLoader);
            XposedBridge.hookAllMethods(main, "onNewIntent", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    android.app.Activity act = (android.app.Activity) param.thisObject;
                    Intent it = (Intent) param.args[0];
                    if (it != null && it.getStringExtra("spx") != null
                            && it.getStringExtra("spx").startsWith("spotifyplus:")) {
                        act.runOnUiThread(() -> {
                        });
                    } else {
                        act.runOnUiThread(() -> {
                            android.view.View v = act.getWindow().getDecorView().findViewById(SETTINGS_OVERLAY_ID);
                            android.view.View detailed = act.getWindow().getDecorView()
                                    .findViewById(DETAILED_SETTINGS_OVERLAY_ID);

                            if (detailed != null) {
                                ((android.view.ViewGroup) v.getParent()).removeView(detailed);
                                ((android.view.ViewGroup) v.getParent()).removeView(v);

                                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("spotify:settings"));
                                i.putExtra("spx", "spotifyplus");
                                i.setClassName("com.spotify.music", "com.spotify.music.SpotifyMainActivity");
                                i.putExtra("is_internal_navigation", true);
                                i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                                act.startActivity(i);
                            } else if (v != null) {
                                ((android.view.ViewGroup) v.getParent()).removeView(v);
                                overlayShown.set(false);
                            }
                        });
                    }
                }
            });

            // 9.1.94 uses a byte discriminator and a boolean coroutine label.
            // Match the array-consuming coroutine rather than R8's field layout;
            // the live Settings destination below limits which arrays we modify.
            var modifyDataListClass = bridge.findClass(FindClass.create().matcher(ClassMatcher.create()
                    .interfaceCount(1).methodCount(3)
                    .fields(FieldsMatcher.create().count(4).add(FieldMatcher.create().type(Object[].class)))
                    .addMethod(MethodMatcher.create().name("invokeSuspend")
                            .returnType(Object.class).paramTypes(Object.class))));

            // var things =
            // bridge.findClass(FindClass.create().matcher(ClassMatcher.create().modifiers(Modifier.PUBLIC
            // |
            // Modifier.FINAL).interfaceCount(1).methodCount(3).fields(FieldsMatcher.create()
            // .count(4)
            // .add(FieldMatcher.create().modifiers(Modifier.PUBLIC |
            // Modifier.FINAL).type(int.class))
            // .add(FieldMatcher.create().modifiers(Modifier.PUBLIC).type(int.class))
            // .add(FieldMatcher.create().modifiers(Modifier.PUBLIC).type(Object[].class))
            // )));

            // var things =
            // bridge.findMethod(FindMethod.create().searchInClass(modifyDataListClass).matcher(MethodMatcher.create().returnType(Object.class).modifiers(Modifier.PUBLIC
            // | Modifier.FINAL).paramCount(1).paramTypes(Object.class)));
            // XposedBridge.log("[SpotifyPlus] Test Thing Count: " +
            // things.toArray().length);
            // things.forEach(x -> XposedBridge.log("[SpotifyPlus] " +
            // x.getDeclaredClassName()));

            var methodsThing = bridge.findMethod(FindMethod.create().searchInClass(modifyDataListClass)
                    .matcher(MethodMatcher.create().name("invokeSuspend").returnType(Object.class)
                            .paramTypes(Object.class)));
            List<Method> invokeSuspendMethods = new ArrayList<>();
            for (var methodData : methodsThing) {
                Method method = methodData.getMethodInstance(lpparm.classLoader);
                if (!invokeSuspendMethods.contains(method)) invokeSuspendMethods.add(method);
            }
            Set<Method> listBuilders = new HashSet<>();
            int nativeSettingsTitle = context.getResources().getIdentifier(
                    "sidedrawer_link_settings", "string", context.getPackageName());
            if (nativeSettingsTitle != 0) {
                // Follow the Settings factory to its content type, then to the row
                // constructor. 9.1.94 returns a List of those rows from a coroutine.
                Set<Class<?>> contentTypes = new HashSet<>();
                for (var factory : bridge.findMethod(FindMethod.create().matcher(
                        MethodMatcher.create().usingNumbers(nativeSettingsTitle)))) {
                    for (var call : factory.getInvokes()) {
                        var types = call.getParamTypeNames();
                        if (call.isConstructor() && types.size() == 7
                                && types.get(1).equals(Integer.class.getName())
                                && types.get(2).equals(String.class.getName())
                                && types.get(6).equals("int")) {
                            contentTypes.add(call.getConstructorInstance(lpparm.classLoader).getDeclaringClass());
                        }
                    }
                }
                for (Class<?> content : contentTypes) {
                    for (var row : bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                            .name("<init>").paramTypes("int", content.getName(), null)))) {
                        Class<?> rowType = row.getConstructorInstance(lpparm.classLoader).getDeclaringClass();
                        for (var builder : bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                                .name("invokeSuspend").paramTypes(Object.class).returnType(Object.class)
                                .addInvoke(MethodMatcher.create().name("<init>").declaredClass(rowType))))) {
                            listBuilders.add(builder.getMethodInstance(lpparm.classLoader));
                        }
                    }
                }
            }
            for (Method builder : listBuilders) if (!invokeSuspendMethods.contains(builder)) invokeSuspendMethods.add(builder);
            XposedBridge.log("[SpotifyPlus] Side-drawer mutation candidates: " + invokeSuspendMethods.stream().map(method -> method.getDeclaringClass().getName() + "#" + method.getName()).collect(java.util.stream.Collectors.joining(", ")));

            // Identify the destination in the live array before cloning. The wrapper,
            // navigation props and instrumentation have changed independently of it.
            if (invokeSuspendMethods.isEmpty()) {
                XposedBridge.log("[SpotifyPlus] No side-drawer callback matched");
                return;
            }

            XC_MethodHook drawerMutation = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (listBuilders.contains(param.method)) return;
                    // Field a =
                    // bridge.findField(FindField.create().searchInClass(modifyDataListClass).matcher(FieldMatcher.create().modifiers(Modifier.PUBLIC
                    // |
                    // Modifier.FINAL).type(int.class))).get(0).getFieldInstance(lpparm.classLoader);
                    List<Field> arrayFields = Arrays.stream(param.thisObject.getClass().getDeclaredFields())
                            .filter(field -> !Modifier.isStatic(field.getModifiers()) && field.getType() == Object[].class)
                            .collect(java.util.stream.Collectors.toList());
                    if (arrayFields.size() != 1) return;
                    Field d = arrayFields.get(0);
                    d.setAccessible(true);

                    // int number = a.getInt(param.thisObject);
                    // if(number != 20) return;

                    Object[] originalItemsWithNull = (Object[]) d.get(param.thisObject);
                    injectRows(param, originalItemsWithNull, d);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (!listBuilders.contains(param.method) || !(param.getResult() instanceof List<?> rows)) return;
                    injectRows(param, rows.toArray(), null);
                }

                private void injectRows(MethodHookParam param, Object[] originalItemsWithNull, Field d) throws Throwable {
                    if (originalItemsWithNull == null)
                        return;
                    Object[] originalItems = Arrays.stream(originalItemsWithNull).filter(Objects::nonNull)
                            .toArray(Object[]::new);

                    // This should work in theory. Spotify seems to keep changing the amount of
                    // buttons, sooo
                    if (originalItems.length < 4) return;
                    if (Arrays.stream(originalItems).anyMatch(item -> containsDrawerDestination(item, 4, new IdentityHashMap<>(), "spotify:null"))) return;
                    Class<?> runtimeButtonClass = originalItems[0].getClass();
                    if (Arrays.stream(originalItems).anyMatch(item -> !runtimeButtonClass.isInstance(item))) return;
                    int settingsItemIndex = findSettingsItemIndex(originalItems);
                    if (settingsItemIndex < 0) return;
                    int customItemIndex = settingsItemIndex + 1;
                    Object tempalte = originalItems[settingsItemIndex];
                    Object runtimeSideDrawerItem = findDirectChildContainingSettings(tempalte);
                    Object runtimeProperties = findDirectChildContainingSettings(runtimeSideDrawerItem);
                    if (runtimeSideDrawerItem == null || runtimeProperties == null) {
                        XposedBridge.log("[SpotifyPlus] Could not identify the runtime side-drawer wrapper and Settings properties.");
                        return;
                    }
                    Object newArray = Array.newInstance(runtimeButtonClass, originalItems.length + 1 + scriptSideButtons.size());

                    for (int i = 0; i < originalItems.length; i++) {
                        Array.set(newArray, i < customItemIndex ? i : i + 1, originalItems[i]);
                    }

                    Object tempalteLightning = tempalte;

                    Object settingsButton = createSideDrawerButton(References.getString(R.string.settings_header), tempalte, settingsTitleId, () -> {
                        try {
                            XModuleResources modResources = References.modResources;
                            Activity activity = References.currentActivity;
                            ViewGroup root = (ViewGroup) activity.getWindow().getDecorView();
                            AtomicReference<View> currentDetailedSettingsPage = new AtomicReference<>();

                            int themeOverlay = R.style.Theme_SpotifyPlus;
                            Context themedCtx = new ModuleContextWrapper(activity.getApplicationContext(), themeOverlay, modResources, ModuleContextWrapper.class.getClassLoader());
                            LayoutInflater inflater = LayoutInflater.from(activity.getApplicationContext()).cloneInContext(themedCtx);
                            View settingsPage = inflater.inflate(R.layout.settings_page, root, false);
                            root.addView(settingsPage);
                            settingsPage.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                                @Override public void onViewAttachedToWindow(View view) {}
                                @Override public void onViewDetachedFromWindow(View view) {
                                    overlayShown.set(false);
                                    currentDetailedSettingsPage.set(null);
                                }
                            });

                            if (android.os.Build.VERSION.SDK_INT >= 33) {
                                final android.window.OnBackInvokedDispatcher dispatcher = activity.getOnBackInvokedDispatcher();

                                final android.window.OnBackInvokedCallback callback = new android.window.OnBackInvokedCallback() {
                                    @Override
                                    public void onBackInvoked() {
                                        View detailedPage = currentDetailedSettingsPage.get();
                                        boolean homePage = detailedPage == null;

                                        if (homePage) {
                                            dispatcher.unregisterOnBackInvokedCallback(this);

                                            ViewParent parent = settingsPage.getParent();
                                            if (parent instanceof ViewGroup) {
                                                animatePageOut(settingsPage, () -> {
                                                    ((ViewGroup) parent).removeView(settingsPage);
                                                    overlayShown.set(false);
                                                });
                                            } else {
                                                overlayShown.set(false);
                                            }
                                        } else {
                                            ViewParent parent = detailedPage.getParent();
                                            if (parent instanceof ViewGroup) {
                                                currentDetailedSettingsPage.set(null);
                                                animatePageOut(detailedPage, () -> {
                                                    ((ViewGroup) parent).removeView(detailedPage);
                                                });
                                            } else {
                                                currentDetailedSettingsPage.set(null);
                                            }
                                        }
                                    }
                                };

                                try {
                                    dispatcher.registerOnBackInvokedCallback(
                                            OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback);
                                    settingsPage.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                                        @Override public void onViewAttachedToWindow(View view) {}
                                        @Override public void onViewDetachedFromWindow(View view) {
                                            dispatcher.unregisterOnBackInvokedCallback(callback);
                                        }
                                    });
                                } catch (Exception e) {
                                    XposedBridge.log(e);
                                }
                            }

                            MaterialToolbar toolbar = settingsPage.findViewById(R.id.toolbar);
                            toolbar.setNavigationOnClickListener(v -> {
                                ViewParent parent = settingsPage.getParent();
                                if (parent instanceof ViewGroup) {
                                    animatePageOut(settingsPage, () -> {
                                        ((ViewGroup) parent).removeView(settingsPage);
                                        overlayShown.set(false);
                                    });
                                } else {
                                    overlayShown.set(false);
                                }
                            });

                            View generalSettings = settingsPage.findViewById(R.id.settings_general);
                            View lyricsSettings = settingsPage.findViewById(R.id.settings_lyrics);
                            View themeSettings = settingsPage.findViewById(R.id.settings_theme);
                            settingsPage.findViewById(R.id.settings_layout).setOnClickListener(v -> com.lenerd46.spotifyplus.features.LayoutSettings.show());
                            View experimentalSettings = settingsPage.findViewById(R.id.settings_experimental);
                            View extensionsSettings = settingsPage.findViewById(R.id.settings_extensions);
                            // View scriptingSettings = settingsPage.findViewById(R.id.settings_scripting);
                            View aboutSettings = settingsPage.findViewById(R.id.settings_about);

                            // Spotify 9.2 no longer exposes the drawer collection used by the
                            // legacy row injector. Keep extension pages reachable from the
                            // module's own, already-compatible settings overlay.
                            extensionsSettings.setOnClickListener(v ->
                                    com.lenerd.spotifyplus.module.hooks.SideDrawerHook.showExtensions());

                            generalSettings.setOnClickListener(v -> {
                                View view = inflater.inflate(R.layout.general_settings_page, root, false);
                                root.addView(view);
                                com.lenerd46.spotifyplus.features.NativeSettingsMenu.styleDetail(view);
                                animatePageIn(view);
                                currentDetailedSettingsPage.set(view);

                                MaterialToolbar detailedToolbar = view.findViewById(R.id.general_toolbar);
                                detailedToolbar.setNavigationOnClickListener(w -> {
                                    currentDetailedSettingsPage.compareAndSet(view, null);
                                    ViewParent parent = view.getParent();
                                    if (parent instanceof ViewGroup) {
                                        animatePageOut(view, () -> {
                                            ((ViewGroup) parent).removeView(view);
                                        });
                                    }
                                });

                                MaterialSwitch update = view.findViewById(R.id.switch_check_update);
                                MaterialSwitch swipePlayNext = view.findViewById(R.id.switch_swipe_play_next);
                                MaterialSwitch nowPlayingHeart = view.findViewById(R.id.switch_now_playing_heart);
                                nowPlayingHeart.setChecked(prefs.getBoolean(NowPlayingHeartHook.PREFERENCE, false));
                                nowPlayingHeart.setOnCheckedChangeListener((check, value) -> prefs.edit().putBoolean(NowPlayingHeartHook.PREFERENCE, value).apply());
                                ((View) nowPlayingHeart.getParent()).setOnClickListener(row -> nowPlayingHeart.toggle());
                                swipePlayNext.setChecked(prefs.getBoolean(SwipePlayNextHook.PREFERENCE, false));
                                swipePlayNext.setOnCheckedChangeListener((check, value) -> prefs.edit().putBoolean(SwipePlayNextHook.PREFERENCE, value).apply());
                                ((View) swipePlayNext.getParent()).setOnClickListener(row -> swipePlayNext.toggle());

                                MaterialSwitch stripShareTracking = view.findViewById(R.id.switch_strip_share_tracking);
                                stripShareTracking.setChecked(prefs.getBoolean(ShareTrackingSanitizer.PREF_KEY, true));
                                stripShareTracking.setOnCheckedChangeListener((check, value) -> prefs.edit().putBoolean(ShareTrackingSanitizer.PREF_KEY, value).apply());
                                ((View) stripShareTracking.getParent()).setOnClickListener(row -> stripShareTracking.toggle());

                                update.setVisibility(View.GONE);
                                ((View)update.getParent()).setOnClickListener(row -> {
                                    android.content.Intent link=new android.content.Intent(android.content.Intent.ACTION_VIEW,
                                            android.net.Uri.parse("https://github.com/wamako/Plus/pull/2"));
                                    link.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                                    row.getContext().startActivity(link);
                                });

                                MaterialButton lastfm = view.findViewById(R.id.btn_set_lastfm);
                                LinearLayout group = view.findViewById(R.id.current_lastfm_username_group);
                                TextView textView = view.findViewById(R.id.current_lastfm_username_text);

                                lastfm.setOnClickListener(button -> {
                                    try {
                                        int themeOverlayLast = R.style.Theme_SpotifyPlus;
                                        Context themedCtxLast = new ModuleContextWrapper(activity.getApplicationContext(), themeOverlayLast, modResources, ModuleContextWrapper.class.getClassLoader());
                                        LayoutInflater inflaterLast = LayoutInflater.from(activity.getApplicationContext()).cloneInContext(themedCtxLast);

                                        View lastfmThing = inflaterLast.inflate(modResources.getIdentifier("lastfm_username_view", "layout", "com.lenerd46.spotifyplus"), null, false);
                                        SpotifyBottomSheet sheet = new SpotifyBottomSheet(lpparm.classLoader, activity);
                                        sheet.create(lastfmThing);

                                        TextInputEditText input = lastfmThing.findViewById(modResources.getIdentifier("input_lastfm_username", "id", "com.lenerd46.spotifyplus"));
                                        MaterialButton confirmButton = lastfmThing.findViewById(modResources.getIdentifier("btn_submit_lastfm", "id", "com.lenerd46.spotifyplus"));
                                        MaterialButton clearButton = lastfmThing.findViewById(modResources.getIdentifier("btn_clear_lastfm", "id", "com.lenerd46.spotifyplus"));
                                        MaterialButton closeButton = lastfmThing.findViewById(modResources.getIdentifier("btn_cancel_lastfm", "id", "com.lenerd46.spotifyplus"));

                                        if (!prefs.getString("last_fm_username", "null").equals("null")) {
                                            input.setText(prefs.getString("last_fm_username", "null"));
                                        }

                                        confirmButton.setOnClickListener(confirm -> {
                                            if (input.getText().toString().isEmpty())
                                                return;

                                            prefs.edit().putString("last_fm_username", input.getText().toString()).apply();

                                            group.setVisibility(LinearLayout.VISIBLE);
                                            textView.setText(References.getString(R.string.lastfm_set_to, input.getText().toString()));
                                            XposedHelpers.callMethod(sheet, "dismiss");
                                        });

                                        clearButton.setOnClickListener(clear -> {
                                            prefs.edit().putString("last_fm_username", "null").apply();

                                            group.setVisibility(LinearLayout.INVISIBLE);
                                            textView.setText(References.getString(R.string.lastfm_set_to, ""));
                                            sheet.dismiss();
                                        });

                                        closeButton.setOnClickListener(close -> {
                                            sheet.dismiss();
                                        });
                                    } catch (Throwable t) {
                                        XposedBridge.log(t);
                                    }
                                });

                                MaterialSwitch blockAds = view.findViewById(R.id.switch_block_ads);
                                blockAds.setOnCheckedChangeListener((check, value) -> prefs.edit().putBoolean("block_ads", value).apply());

                                blockAds.setChecked(prefs.getBoolean("block_ads", false));

                                MaterialSwitch privateSession = view.findViewById(R.id.switch_private_session);
                                privateSession.setOnCheckedChangeListener((check, value) -> prefs.edit().putBoolean("private_session", value).apply());

                                privateSession.setChecked(prefs.getBoolean("private_session", false));

                                MaterialButton manageSleepTimers = view.findViewById(R.id.btn_manage_timers);

                                manageSleepTimers.setOnClickListener(managerView -> com.lenerd46.spotifyplus.features.CustomSleepTimer.show());

                                MaterialRadioButton home = view.findViewById(R.id.rb_home);
                                MaterialRadioButton search = view.findViewById(R.id.rb_search);
                                MaterialRadioButton explore = view.findViewById(R.id.rb_explore);
                                MaterialRadioButton library = view.findViewById(R.id.rb_library);

                                home.setOnClickListener(c -> {
                                    prefs.edit().putString("startup_page", "HOME").apply();

                                    home.setChecked(true);
                                    search.setChecked(false);
                                    explore.setChecked(false);
                                    library.setChecked(false);
                                });

                                search.setOnClickListener(c -> {
                                    prefs.edit().putString("startup_page", "SEARCH").apply();

                                    home.setChecked(false);
                                    search.setChecked(true);
                                    explore.setChecked(false);
                                    library.setChecked(false);
                                });

                                explore.setOnClickListener(c -> {
                                    prefs.edit().putString("startup_page", "EXPLORE").apply();

                                    home.setChecked(false);
                                    search.setChecked(false);
                                    explore.setChecked(true);
                                    library.setChecked(false);
                                });

                                library.setOnClickListener(c -> {
                                    prefs.edit().putString("startup_page", "LIBRARY").apply();

                                    home.setChecked(false);
                                    search.setChecked(false);
                                    explore.setChecked(false);
                                    library.setChecked(true);
                                });

                                group.setVisibility(prefs.getString("last_fm_username", "null").equals("null") ? LinearLayout.INVISIBLE : LinearLayout.VISIBLE);
                                textView.setText(prefs.getString("last_fm_username", "null").equals("null") ? "" : References.getString(R.string.lastfm_set_to, prefs.getString("last_fm_username", "null")));

                                String page = prefs.getString("startup_page", "HOME");
                                home.setChecked(page.equals("HOME"));
                                search.setChecked(page.equals("SEARCH"));
                                explore.setChecked(page.equals("EXPLORE"));
                                library.setChecked(page.equals("LIBRARY"));
                            });

                            lyricsSettings.setOnClickListener(v -> {
                                View view = inflater.inflate(R.layout.beautiful_lyrics_settings_page, root, false);
                                root.addView(view);
                                com.lenerd46.spotifyplus.features.NativeSettingsMenu.styleDetail(view);
                                animatePageIn(view);
                                currentDetailedSettingsPage.set(view);

                                MaterialToolbar detailedToolbar = view.findViewById(R.id.lyrics_toolbar);
                                detailedToolbar.setNavigationOnClickListener(w -> {
                                    currentDetailedSettingsPage.compareAndSet(view, null);
                                    ViewParent parent = view.getParent();
                                    if (parent instanceof ViewGroup) {
                                        animatePageOut(view, () -> ((ViewGroup) parent).removeView(view));
                                    }
                                });

                                MaterialRadioButton visualBeautiful = view.findViewById(R.id.rb_beautiful_lyrics_anim);
                                MaterialRadioButton visualApple = view.findViewById(R.id.rb_apple_music_anim);

                                visualBeautiful.setOnClickListener(c -> {
                                    prefs.edit().putString("lyric_animation_style", "Beautiful Lyrics").apply();

                                    visualBeautiful.setChecked(true);
                                    visualApple.setChecked(false);
                                });

                                visualApple.setOnClickListener(c -> {
                                    prefs.edit().putString("lyric_animation_style", "Apple Music").apply();

                                    visualBeautiful.setChecked(false);
                                    visualApple.setChecked(true);
                                });

                                MaterialRadioButton fontSpotify = view.findViewById(R.id.font_spotify);
                                MaterialRadioButton fontBeautifulLyrics = view.findViewById(R.id.font_beautiful_lyrics);
                                MaterialRadioButton fontApple = view.findViewById(R.id.font_apple_music);

                                fontSpotify.setOnClickListener(c -> {
                                    try {
                                        References.setBeautifulFont(Typeface.createFromAsset(modResources.getAssets(), "fonts/spotifymix-medium.ttf"));
                                        prefs.edit().putString("lyrics_font", "spotify").apply();

                                        fontSpotify.setChecked(true);
                                        fontBeautifulLyrics.setChecked(false);
                                        fontApple.setChecked(false);
                                    } catch (Exception e) {
                                        Toast.makeText(activity, References.getString(R.string.ui_failed_to_change_font), Toast.LENGTH_SHORT).show();
                                    }
                                });

                                fontBeautifulLyrics.setOnClickListener(c -> {
                                    try {
                                        References.setBeautifulFont(Typeface.createFromAsset(modResources.getAssets(), "fonts/lyrics_medium.ttf"));
                                        prefs.edit().putString("lyrics_font", "default").apply();

                                        fontSpotify.setChecked(false);
                                        fontBeautifulLyrics.setChecked(true);
                                        fontApple.setChecked(false);
                                    } catch (Exception e) {
                                        Toast.makeText(activity, References.getString(R.string.ui_failed_to_change_font), Toast.LENGTH_SHORT).show();
                                    }
                                });

                                fontApple.setOnClickListener(c -> {
                                    try {
                                        References.setBeautifulFont(Typeface.createFromAsset(modResources.getAssets(), "fonts/sf-pro-display-bold.ttf"));
                                        prefs.edit().putString("lyrics_font", "apple").apply();

                                        fontSpotify.setChecked(false);
                                        fontBeautifulLyrics.setChecked(false);
                                        fontApple.setChecked(true);
                                    } catch (Exception e) {
                                        Toast.makeText(activity, References.getString(R.string.ui_failed_to_change_font), Toast.LENGTH_SHORT).show();
                                    }
                                });

                                MaterialRadioButton interludeBeautiful = view.findViewById(R.id.rb_beautiful_lyrics_interlude);
                                MaterialRadioButton interludeSpicy = view.findViewById(R.id.rb_spicy_lyrics_interlude);
                                MaterialRadioButton interludeSpotifyPlus = view.findViewById(R.id.rb_spotify_plus_interlude);
                                MaterialRadioButton interludeApple = view.findViewById(R.id.rb_apple_music_interlude);

                                interludeBeautiful.setOnClickListener(c -> {
                                    prefs.edit().putString("lyric_interlude_duration", "Beautiful Lyrics").apply();

                                    interludeBeautiful.setChecked(true);
                                    interludeSpicy.setChecked(false);
                                    interludeSpotifyPlus.setChecked(false);
                                    interludeApple.setChecked(false);
                                });

                                interludeSpicy.setOnClickListener(c -> {
                                    prefs.edit().putString("lyric_interlude_duration", "Spicy Lyrics")
                                            .apply();

                                    interludeBeautiful.setChecked(false);
                                    interludeSpicy.setChecked(true);
                                    interludeSpotifyPlus.setChecked(false);
                                    interludeApple.setChecked(false);
                                });

                                interludeSpotifyPlus.setOnClickListener(c -> {
                                    prefs.edit().putString("lyric_interlude_duration", "Spotify Plus")
                                            .apply();

                                    interludeBeautiful.setChecked(false);
                                    interludeSpicy.setChecked(false);
                                    interludeSpotifyPlus.setChecked(true);
                                    interludeApple.setChecked(false);
                                });

                                interludeApple.setOnClickListener(c -> {
                                    prefs.edit().putString("lyric_interlude_duration", "Apple Music")
                                            .apply();

                                    interludeBeautiful.setChecked(false);
                                    interludeSpicy.setChecked(false);
                                    interludeSpotifyPlus.setChecked(false);
                                    interludeApple.setChecked(true);
                                });

                                Slider slider = view.findViewById(R.id.line_spacing_slider);
                                TextView valueLabel = view.findViewById(R.id.line_spacing_value_label);
                                FrameLayout sliderContainer = view.findViewById(R.id.line_spacing_slider_container);

                                slider.setThumbRadius(dpToPx(8));
                                slider.setHaloRadius(0);

                                slider.addOnChangeListener((s, value, fromUser) -> {
                                    String text;
                                    switch (Math.round(value)) {
                                        case 0:
                                            text = References.getString(R.string.line_spacing_small);
                                            prefs.edit().putString("line_spacing", "compact").apply();
                                            break;
                                        case 1:
                                            text = References.getString(R.string.line_spacing_0);
                                            prefs.edit().putString("line_spacing", "default").apply();
                                            break;
                                        case 2:
                                            text = References.getString(R.string.line_spacing_1);
                                            prefs.edit().putString("line_spacing", "spacious").apply();
                                            break;
                                        case 3:
                                            text = References.getString(R.string.line_spacing_2);
                                            prefs.edit().putString("line_spacing", "more").apply();
                                            break;
                                        case 4:
                                            text = References.getString(R.string.line_spacing_large);
                                            prefs.edit().putString("line_spacing", "max").apply();
                                            break;
                                        default:
                                            text = "";
                                            break;
                                    }

                                    valueLabel.setText(text);

                                    slider.post(() -> {
                                        float fraction = (value - slider.getValueFrom()) / (slider.getValueTo() - slider.getValueFrom());
                                        int sliderWidth = slider.getWidth();
                                        int thumbX = (int) (fraction * sliderWidth);

                                        valueLabel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);

                                        int labelWidth = valueLabel.getMeasuredWidth();
                                        float x = thumbX - (labelWidth / 2f);

                                        x = Math.max(0, Math.min(x, sliderWidth - labelWidth));

                                        valueLabel.setX(x);
                                        valueLabel.setY(dpToPx(-12));
                                    });
                                });

                                slider.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
                                    @Override
                                    public void onStartTrackingTouch(Slider slider) {
                                        valueLabel.setVisibility(View.VISIBLE);
                                    }

                                    @Override
                                    public void onStopTrackingTouch(Slider slider) {
                                        valueLabel.setVisibility(View.GONE);
                                    }
                                });

                                String sliderValueThing = prefs.getString("line_spacing", "default");
                                switch (sliderValueThing) {
                                    case "compact":
                                        slider.setValue(0);
                                        break;
                                    case "default":
                                        slider.setValue(1);
                                        break;
                                    case "spacious":
                                        slider.setValue(2);
                                        break;
                                    case "more":
                                        slider.setValue(3);
                                        break;
                                    case "max":
                                        slider.setValue(4);
                                        break;
                                    default:
                                        slider.setValue(1);
                                        break;
                                }

                                MaterialSwitch background = view.findViewById(R.id.switch_enable_background);
                                MaterialSwitch lineGradient = view.findViewById(R.id.switch_enable_line_gradient);

                                MaterialRadioButton high = view.findViewById(R.id.rb_background_high);
                                MaterialRadioButton mid = view.findViewById(R.id.rb_background_mid);
                                MaterialRadioButton low = view.findViewById(R.id.rb_background_low);
                                MaterialRadioButton superLow = view.findViewById(R.id.rb_background_superlow);

                                high.setOnClickListener(c -> {
                                    prefs.edit().putString("lyric_background_quality", "high").apply();

                                    high.setChecked(true);
                                    mid.setChecked(false);
                                    low.setChecked(false);
                                    superLow.setChecked(false);
                                });

                                mid.setOnClickListener(c -> {
                                    prefs.edit().putString("lyric_background_quality", "mid").apply();

                                    high.setChecked(false);
                                    mid.setChecked(true);
                                    low.setChecked(false);
                                    superLow.setChecked(false);
                                });

                                low.setOnClickListener(c -> {
                                    prefs.edit().putString("lyric_background_quality", "low").apply();

                                    high.setChecked(false);
                                    mid.setChecked(false);
                                    low.setChecked(true);
                                    superLow.setChecked(false);
                                });

                                superLow.setOnClickListener(c -> {
                                    prefs.edit().putString("lyric_background_quality", "superLow").apply();

                                    high.setChecked(false);
                                    mid.setChecked(false);
                                    low.setChecked(false);
                                    superLow.setChecked(true);
                                });

                                MaterialSwitch lrclib = view.findViewById(R.id.switch_lyrics_lrclib);
                                lrclib.setChecked(prefs.getBoolean("lyrics_lrclib_enabled", false));
                                lrclib.setOnCheckedChangeListener((button, value) -> {
                                    prefs.edit().putBoolean("lyrics_lrclib_enabled", value).apply();
                                    WordTimedLyrics.providerChanged(null);
                                });
                                MaterialSwitch lyricsPlus = view.findViewById(R.id.switch_lyrics_lyricsplus);
                                lyricsPlus.setChecked(prefs.getBoolean("lyrics_lyricsplus_enabled", false));
                                lyricsPlus.setOnCheckedChangeListener((button, value) -> {
                                    prefs.edit().putBoolean("lyrics_lyricsplus_enabled", value).apply();
                                    WordTimedLyrics.providerChanged(null);
                                });
                                MaterialSwitch genius = view.findViewById(R.id.switch_lyrics_genius);
                                genius.setChecked(prefs.getBoolean(GeniusMeaningClient.PREF_ENABLED, false));
                                genius.setOnCheckedChangeListener((button, value) -> {
                                    prefs.edit().putBoolean(GeniusMeaningClient.PREF_ENABLED, value).apply();
                                    if (!value) GeniusMeaningClient.SHARED.clearCache();
                                });
                                installGeniusSettingsSection(activity, prefs, genius);

                                MaterialSwitch externalSwitch = view.findViewById(R.id.switch_lyrics_external);
                                TextInputEditText externalEndpoint = view.findViewById(R.id.input_external_endpoint);
                                TextInputEditText externalName = view.findViewById(R.id.input_external_name);
                                MaterialSwitch externalAuthSwitch = view.findViewById(R.id.switch_lyrics_external_auth);
                                TextInputEditText externalToken = view.findViewById(R.id.input_external_token);
                                TextView externalAuthStatus = view.findViewById(R.id.txt_external_auth_status);
                                android.widget.Button btnExternalSaveToken = view.findViewById(R.id.btn_external_save_token);
                                android.widget.Button btnExternalRemoveToken = view.findViewById(R.id.btn_external_remove_token);
                                TextView externalStatus = view.findViewById(R.id.txt_external_status);
                                android.widget.Button btnExternalTest = view.findViewById(R.id.btn_external_test);
                                android.widget.Button btnExternalClearCache = view.findViewById(R.id.btn_external_clear_cache);
                                android.widget.Button btnExternalReset = view.findViewById(R.id.btn_external_reset);

                                if (externalSwitch != null) {
                                    var authPrefs = ExternalLyricsCredentialStore.authPrefs(activity);
                                    externalEndpoint.setText(prefs.getString(ExternalLyricsProvider.PREF_ENDPOINT, ""));
                                    externalName.setText(prefs.getString(ExternalLyricsProvider.PREF_DISPLAY_NAME, ""));
                                    externalSwitch.setChecked(prefs.getBoolean(ExternalLyricsProvider.PREF_ENABLED, false));
                                    externalStatus.setText(externalSwitch.isChecked() ? "Enabled" : "Disabled");
                                    if (externalAuthSwitch != null) {
                                        externalAuthSwitch.setChecked(ExternalLyricsProvider.AUTH_MODE_BEARER.equals(
                                                prefs.getString(ExternalLyricsProvider.PREF_AUTH_MODE, ExternalLyricsProvider.AUTH_MODE_NONE)));
                                    }
                                    Runnable refreshAuthStatus = () -> {
                                        if (externalAuthStatus == null) return;
                                        String ep = String.valueOf(externalEndpoint.getText());
                                        var url = ExternalLyricsProvider.validateEndpoint(ep, false);
                                        String norm = url == null ? "" : ExternalLyricsProvider.normalizeEndpointKey(url.toString());
                                        boolean has = ExternalLyricsCredentialStore.SHARED.hasCredential(authPrefs, norm);
                                        externalAuthStatus.setText(has ? "Credential: Configured (encrypted)" : "Credential: Not configured");
                                    };
                                    refreshAuthStatus.run();
                                    var testing = new java.util.concurrent.atomic.AtomicReference<LyricsSession>();
                                    Runnable stopTest = () -> {
                                        var old = testing.getAndSet(null);
                                        if (old != null) old.close();
                                    };
                                    externalStatus.addOnAttachStateChangeListener(new android.view.View.OnAttachStateChangeListener() {
                                        public void onViewAttachedToWindow(android.view.View v) {}
                                        public void onViewDetachedFromWindow(android.view.View v) {
                                            stopTest.run();
                                            if (externalToken != null) externalToken.setText("");
                                        }
                                    });
                                    if (externalAuthSwitch != null) {
                                        externalAuthSwitch.setOnCheckedChangeListener((button, value) -> {
                                            stopTest.run();
                                            externalSwitch.setChecked(false);
                                            prefs.edit().putString(ExternalLyricsProvider.PREF_AUTH_MODE,
                                                    value ? ExternalLyricsProvider.AUTH_MODE_BEARER : ExternalLyricsProvider.AUTH_MODE_NONE).apply();
                                            ExternalLyricsProvider.SHARED.clearCache();
                                            WordTimedLyrics.providerChanged(null);
                                        });
                                    }
                                    if (btnExternalSaveToken != null && externalToken != null) {
                                        btnExternalSaveToken.setOnClickListener(ignored -> {
                                            var url = ExternalLyricsProvider.validateEndpoint(String.valueOf(externalEndpoint.getText()), false);
                                            if (url == null) {
                                                externalAuthStatus.setText("Enter a valid HTTPS endpoint before saving a key.");
                                                return;
                                            }
                                            String rawTok = String.valueOf(externalToken.getText()).trim();
                                            if (rawTok.isEmpty()) {
                                                externalAuthStatus.setText("Enter a non-empty API key to save or replace.");
                                                return;
                                            }
                                            String norm = ExternalLyricsProvider.normalizeEndpointKey(url.toString());
                                            stopTest.run();
                                            boolean saved = ExternalLyricsCredentialStore.SHARED.saveCredential(authPrefs, norm, rawTok);
                                            externalToken.setText("");
                                            if (saved) {
                                                externalSwitch.setChecked(false);
                                                if (externalAuthSwitch != null) externalAuthSwitch.setChecked(true);
                                                ExternalLyricsProvider.SHARED.clearCache();
                                                WordTimedLyrics.providerChanged(null);
                                            }
                                            externalAuthStatus.setText(saved ? "Key saved. Enable the provider to test."
                                                    : "Key unavailable. Check the key format and device storage.");
                                        });
                                    }
                                    if (btnExternalRemoveToken != null) {
                                        btnExternalRemoveToken.setOnClickListener(ignored -> {
                                            stopTest.run();
                                            externalSwitch.setChecked(false);
                                            ExternalLyricsCredentialStore.SHARED.clearCredential(authPrefs);
                                            if (externalToken != null) externalToken.setText("");
                                            ExternalLyricsProvider.SHARED.clearCache();
                                            WordTimedLyrics.providerChanged(null);
                                            externalAuthStatus.setText("Credential: Removed");
                                        });
                                    }
                                    externalSwitch.setOnCheckedChangeListener((button, value) -> {
                                        stopTest.run();
                                        var url = ExternalLyricsProvider.validateEndpoint(String.valueOf(externalEndpoint.getText()), false);
                                        if (value && url == null) {
                                            button.setChecked(false);
                                            externalStatus.setText("Enter a public HTTPS endpoint first.");
                                            return;
                                        }
                                        if (value) {
                                            String norm = ExternalLyricsProvider.normalizeEndpointKey(url.toString());
                                            String mode = prefs.getString(ExternalLyricsProvider.PREF_AUTH_MODE, ExternalLyricsProvider.AUTH_MODE_NONE);
                                            if (!ExternalLyricsProvider.AUTH_MODE_NONE.equals(mode)
                                                    && (!ExternalLyricsProvider.AUTH_MODE_BEARER.equals(mode)
                                                    || !ExternalLyricsCredentialStore.SHARED.hasCredential(authPrefs, norm))) {
                                                button.setChecked(false);
                                                externalAuthStatus.setText("Save a valid key for this endpoint first.");
                                                return;
                                            }
                                            String bound = authPrefs.getString(ExternalLyricsCredentialStore.PREF_BOUND_ENDPOINT, "");
                                            if (!bound.isEmpty() && !bound.equals(norm))
                                                ExternalLyricsCredentialStore.SHARED.clearCredential(authPrefs);
                                            refreshAuthStatus.run();
                                        }
                                        synchronized (LyricsSession.class) {
                                            var edit = prefs.edit().putBoolean(ExternalLyricsProvider.PREF_ENABLED, value);
                                            if (value) edit.putString(ExternalLyricsProvider.PREF_ENDPOINT, url.toString())
                                                    .putString(ExternalLyricsProvider.PREF_DISPLAY_NAME,
                                                            ExternalLyricsProvider.sanitizeLabel(String.valueOf(externalName.getText()), 48));
                                            edit.apply();
                                            ExternalLyricsProvider.SHARED.clearCache();
                                        }
                                        externalStatus.setText(value ? "Enabled" : "Disabled");
                                        WordTimedLyrics.providerChanged(null);
                                    });
                                    var fieldsChanged = new android.text.TextWatcher() {
                                        public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                                        public void onTextChanged(CharSequence s, int start, int before, int count) {}
                                        public void afterTextChanged(android.text.Editable s) {
                                            stopTest.run();
                                            externalSwitch.setChecked(false);
                                            if (s == externalEndpoint.getText()) {
                                                if (externalToken != null) externalToken.setText("");
                                                externalAuthStatus.setText("Check the key for this endpoint before enabling.");
                                            }
                                            externalStatus.setText("Enable to save and use these settings.");
                                        }
                                    };
                                    externalEndpoint.addTextChangedListener(fieldsChanged);
                                    externalName.addTextChangedListener(fieldsChanged);
                                    btnExternalTest.setOnClickListener(ignored -> {
                                        if (!externalSwitch.isChecked()) {
                                            externalStatus.setText("Enable the provider before testing.");
                                            return;
                                        }
                                        stopTest.run();
                                        var test = new LyricsSession();
                                        testing.set(test);
                                        externalStatus.setText("Testing connection…");
                                        new Thread(() -> {
                                            try (test) {
                                                var health = ExternalLyricsProvider.SHARED.checkConfiguredHealth(prefs, test);
                                                activity.runOnUiThread(() -> {
                                                    if (testing.compareAndSet(test, null) && externalStatus.isAttachedToWindow())
                                                        externalStatus.setText(health.message());
                                                });
                                            } catch (java.util.concurrent.CancellationException cancelled) { }
                                        }, "Plus-LyricsHealth").start();
                                    });
                                    btnExternalClearCache.setOnClickListener(ignored -> {
                                        stopTest.run();
                                        ExternalLyricsProvider.SHARED.clearCache();
                                        WordTimedLyrics.providerChanged(null);
                                        externalStatus.setText("External provider cache cleared.");
                                    });
                                    btnExternalReset.setOnClickListener(ignored -> {
                                        stopTest.run();
                                        externalSwitch.setChecked(false);
                                        if (externalAuthSwitch != null) externalAuthSwitch.setChecked(false);
                                        ExternalLyricsProvider.clearConfiguration(prefs, authPrefs);
                                        if (externalToken != null) externalToken.setText("");
                                        if (externalAuthStatus != null) externalAuthStatus.setText("Credential: Not configured");
                                        externalEndpoint.setText("");
                                        externalName.setText("");
                                        refreshAuthStatus.run();
                                        externalStatus.setText("Configuration removed.");
                                    });
                                }
                                MaterialSwitch swapTranslations = view.findViewById(R.id.switch_swap_translations);
                                MaterialSwitch hideOriginal = view.findViewById(R.id.switch_hide_original);
                                TextInputLayout translationLanguageLayout = view.findViewById(R.id.translation_language_layout);
                                TextInputEditText translationLanguage = view.findViewById(R.id.input_translation_language);

                                background.setOnCheckedChangeListener((button, value) -> prefs.edit().putBoolean("lyric_enable_background", value).apply());
                                lineGradient.setOnCheckedChangeListener((button, value) -> prefs.edit().putBoolean("lyric_enable_line_gradient", value).apply());
                                swapTranslations.setOnCheckedChangeListener((button, value) -> prefs.edit().putBoolean("lyrics_swap_translations", value).apply());
                                hideOriginal.setOnCheckedChangeListener((button, value) -> prefs.edit().putBoolean("lyrics_hide_original", value).apply());

                                String style = prefs.getString("lyric_animation_style", "Beautiful Lyrics");
                                visualBeautiful.setChecked(style.equals("Beautiful Lyrics"));
                                visualApple.setChecked(style.equals("Apple Music"));

                                String font = prefs.getString("lyrics_font", "default");
                                fontSpotify.setChecked(font.equals("spotify"));
                                fontBeautifulLyrics.setChecked(font.equals("default"));
                                fontApple.setChecked(font.equals("apple"));

                                String interludeDuration = prefs.getString("lyric_interlude_duration", "Spotify Plus");
                                interludeBeautiful.setChecked(interludeDuration.equals("Beautiful Lyrics"));
                                interludeSpicy.setChecked(interludeDuration.equals("Spicy Lyrics"));
                                interludeSpotifyPlus.setChecked(interludeDuration.equals("Spotify Plus"));
                                interludeApple.setChecked(interludeDuration.equals("Apple Music"));

                                background.setChecked(prefs.getBoolean("lyric_enable_background", true));
                                lineGradient.setChecked(prefs.getBoolean("lyric_enable_line_gradient", true));

                                String quality = prefs.getString("lyric_background_quality", "high");
                                high.setChecked(quality.equals("high"));
                                mid.setChecked(quality.equals("mid"));
                                low.setChecked(quality.equals("low"));
                                superLow.setChecked(quality.equals("superLow"));

                                swapTranslations.setChecked(prefs.getBoolean("lyrics_swap_translations", false));
                                hideOriginal.setChecked(prefs.getBoolean("lyrics_hide_original", false));
                                String configuredTranslationLanguage = LyricsTranslationService.normalizeTargetLanguage(prefs.getString("lyrics_translation_language", LyricsTranslationService.DEFAULT_TARGET_LANGUAGE));
                                translationLanguage.setText(configuredTranslationLanguage.isEmpty() ? LyricsTranslationService.DEFAULT_TARGET_LANGUAGE : configuredTranslationLanguage);
                                translationLanguage.addTextChangedListener(new android.text.TextWatcher() {
                                    @Override
                                    public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

                                    @Override
                                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                                    @Override
                                    public void afterTextChanged(android.text.Editable editable) {
                                        String text = editable.toString();
                                        String language = LyricsTranslationService.normalizeTargetLanguage(text);
                                        translationLanguageLayout.setError(!text.isBlank() && text.length() >= 2 && language.isEmpty() ? References.getString(R.string.ui_enter_a_valid_iso_language_code) : null);
                                        if (!language.isEmpty() && !language.equals(prefs.getString("lyrics_translation_language", ""))) {
                                            prefs.edit().putString("lyrics_translation_language", language).apply();
                                            if (prefs.getBoolean(ExternalLyricsProvider.PREF_ENABLED, false)) WordTimedLyrics.providerChanged(null);
                                        }
                                    }
                                });

                                MaterialSwitch calmerMotionSwitch = view.findViewById(R.id.switch_lyrics_calmer_motion);
                                calmerMotionSwitch.setChecked(LyricsPhase3Settings.isCalmerMotion(prefs));
                                calmerMotionSwitch.setOnCheckedChangeListener((check, value) -> prefs.edit().putBoolean(LyricsPhase3Settings.PREF_CALMER_MOTION, value).apply());
                                ((View) calmerMotionSwitch.getParent()).setOnClickListener(row -> calmerMotionSwitch.toggle());

                                MaterialSwitch keepScreenOnSwitch = view.findViewById(R.id.switch_lyrics_keep_screen_on);
                                keepScreenOnSwitch.setChecked(LyricsPhase3Settings.isKeepScreenOn(prefs));
                                keepScreenOnSwitch.setOnCheckedChangeListener((check, value) -> {
                                    prefs.edit().putBoolean(LyricsPhase3Settings.PREF_KEEP_SCREEN_ON, value).apply();
                                    BeautifulLyricsHook.refreshKeepScreenOnState();
                                });
                                ((View) keepScreenOnSwitch.getParent()).setOnClickListener(row -> keepScreenOnSwitch.toggle());

                                MaterialSwitch keepScreenOnPauseGuardSwitch = view.findViewById(R.id.switch_lyrics_keep_screen_on_pause_guard);
                                keepScreenOnPauseGuardSwitch.setChecked(LyricsPhase3Settings.isKeepScreenOnPauseGuard(prefs));
                                keepScreenOnPauseGuardSwitch.setOnCheckedChangeListener((check, value) -> {
                                    prefs.edit().putBoolean(LyricsPhase3Settings.PREF_KEEP_SCREEN_ON_PAUSE_GUARD, value).apply();
                                    BeautifulLyricsHook.refreshKeepScreenOnState();
                                });
                                ((View) keepScreenOnPauseGuardSwitch.getParent()).setOnClickListener(row -> keepScreenOnPauseGuardSwitch.toggle());

                                MaterialSwitch keepScreenOnProximityGuardSwitch = view.findViewById(R.id.switch_lyrics_keep_screen_on_proximity_guard);
                                keepScreenOnProximityGuardSwitch.setChecked(LyricsPhase3Settings.isKeepScreenOnProximityGuard(prefs));
                                keepScreenOnProximityGuardSwitch.setOnCheckedChangeListener((check, value) -> {
                                    prefs.edit().putBoolean(LyricsPhase3Settings.PREF_KEEP_SCREEN_ON_PROXIMITY_GUARD, value).apply();
                                    BeautifulLyricsHook.refreshKeepScreenOnState();
                                });
                                ((View) keepScreenOnProximityGuardSwitch.getParent()).setOnClickListener(row -> keepScreenOnProximityGuardSwitch.toggle());

                                MaterialSwitch displayForce120HzSwitch = view.findViewById(R.id.switch_display_force_120hz);
                                displayForce120HzSwitch.setChecked(LyricsPhase3Settings.isDisplayForce120Hz(prefs));
                                displayForce120HzSwitch.setOnCheckedChangeListener((check, value) -> {
                                    prefs.edit().putBoolean(LyricsPhase3Settings.PREF_DISPLAY_FORCE_120HZ, value).apply();
                                    GlassStyleHook.applyPreferredDisplayMode(activity);
                                });
                                ((View) displayForce120HzSwitch.getParent()).setOnClickListener(row -> displayForce120HzSwitch.toggle());

                                int[] paletteButtonIds = new int[]{
                                        R.id.rb_palette_artwork,
                                        R.id.rb_palette_midnight_slate,
                                        R.id.rb_palette_warm_espresso,
                                        R.id.rb_palette_forest_dusk,
                                        R.id.rb_palette_twilight_plum,
                                        R.id.rb_palette_charcoal
                                };
                                String[] paletteKeys = new String[]{
                                        LyricsPhase3Settings.PALETTE_ARTWORK,
                                        LyricsPhase3Settings.PALETTE_MIDNIGHT_SLATE,
                                        LyricsPhase3Settings.PALETTE_WARM_ESPRESSO,
                                        LyricsPhase3Settings.PALETTE_FOREST_DUSK,
                                        LyricsPhase3Settings.PALETTE_TWILIGHT_PLUM,
                                        LyricsPhase3Settings.PALETTE_SPOTIFY_CHARCOAL
                                };
                                String currentPalette = LyricsPhase3Settings.getStaticPalette(prefs);
                                MaterialRadioButton[] paletteButtons = new MaterialRadioButton[paletteButtonIds.length];
                                for (int idx = 0; idx < paletteButtonIds.length; idx++) {
                                    MaterialRadioButton rb = view.findViewById(paletteButtonIds[idx]);
                                    paletteButtons[idx] = rb;
                                    rb.setChecked(paletteKeys[idx].equals(currentPalette));
                                    final int selectedIdx = idx;
                                    rb.setOnClickListener(clicked -> {
                                        prefs.edit().putString(LyricsPhase3Settings.PREF_STATIC_PALETTE, paletteKeys[selectedIdx]).apply();
                                        for (int j = 0; j < paletteButtons.length; j++) {
                                            paletteButtons[j].setChecked(j == selectedIdx);
                                        }
                                    });
                                }
                            });

                            experimentalSettings.setOnClickListener(v -> {
                                View view = inflater.inflate(R.layout.experimental_settings_page, root, false);
                                root.addView(view);
                                com.lenerd46.spotifyplus.features.NativeSettingsMenu.styleDetail(view);
                                animatePageIn(view);
                                currentDetailedSettingsPage.set(view);

                                MaterialToolbar detailedToolbar = view.findViewById(R.id.experimental_toolbar);
                                detailedToolbar.setNavigationOnClickListener(w -> {
                                    currentDetailedSettingsPage.compareAndSet(view, null);
                                    ViewParent parent = view.getParent();
                                    if (parent instanceof ViewGroup) {
                                        animatePageOut(view, () -> ((ViewGroup) parent).removeView(view));
                                    }
                                });

                                MaterialSwitch scrollingAnimation = view.findViewById(R.id.switch_new_scroller);
                                scrollingAnimation.setOnCheckedChangeListener((button, value) -> prefs.edit().putBoolean("experiment_scroll", value).apply());
                                scrollingAnimation.setChecked(prefs.getBoolean("experiment_scroll", true));

                                MaterialSwitch nowPlayingView = view.findViewById(R.id.switch_now_playing_view);
                                nowPlayingView.setChecked(prefs.getBoolean(NowPlayingViewHook.PREFERENCE, false));
                                nowPlayingView.setOnCheckedChangeListener((button, value) -> {
                                    prefs.edit().putBoolean(NowPlayingViewHook.PREFERENCE, value).apply();
                                    NowPlayingViewHook.setEnabled(value);
                                });
                                view.findViewById(R.id.row_now_playing_view).setOnClickListener(w -> nowPlayingView.toggle());

                                MaterialSwitch animatedTheme = view.findViewById(R.id.switch_animated_theme_background);
                                animatedTheme.setChecked(prefs.getBoolean(ThemeHook.ANIMATED_BACKGROUND_PREFERENCE, false));
                                animatedTheme.setOnCheckedChangeListener((button, value) -> {
                                    prefs.edit().putBoolean(ThemeHook.ANIMATED_BACKGROUND_PREFERENCE, value).apply();
                                    ThemeHook.setAnimatedBackgroundEnabled(value, lpparm.classLoader);
                                });
                                view.findViewById(R.id.row_animated_theme_background).setOnClickListener(w -> animatedTheme.toggle());

                                MaterialSwitch driftBackground = view.findViewById(R.id.switch_drift_background);
                                driftBackground.setChecked(prefs.getBoolean("experiment_drift_background", false));
                                driftBackground.setOnCheckedChangeListener((button, value) -> prefs.edit().putBoolean("experiment_drift_background", value).apply());
                                view.findViewById(R.id.row_drift_background).setOnClickListener(w -> driftBackground.toggle());

                                MaterialSwitch newBackground = view.findViewById(R.id.switch_animated_art);
                                newBackground.setOnCheckedChangeListener((button, value) -> prefs.edit().putBoolean("experiment_animated_art", value).apply());
                                newBackground.setChecked(prefs.getBoolean("experiment_animated_art", true));
                                MaterialSwitch immersiveArtwork = view.findViewById(R.id.switch_immersive_animated_art);
                                immersiveArtwork.setChecked(prefs.getBoolean(ImmersiveAnimatedArtwork.PREFERENCE, false));
                                immersiveArtwork.setOnCheckedChangeListener((button, value) -> prefs.edit()
                                        .putBoolean(ImmersiveAnimatedArtwork.PREFERENCE, value).apply());
                                view.findViewById(R.id.row_immersive_animated_art).setOnClickListener(w -> immersiveArtwork.toggle());
                            });

                            themeSettings.setOnClickListener(v -> {
                                View view = inflater.inflate(R.layout.theme_settings_page, root, false);
                                root.addView(view);
                                com.lenerd46.spotifyplus.features.NativeSettingsMenu.styleDetail(view);
                                animatePageIn(view);
                                currentDetailedSettingsPage.set(view);

                                // Appearance & Glass has its own native transactional editor in Settings.
                                view.findViewById(R.id.appearance_editor).setVisibility(View.GONE);
                                view.findViewById(R.id.appearance_actions).setVisibility(View.GONE);
                                MaterialToolbar detailedToolbar = view.findViewById(R.id.theme_toolbar);
                                detailedToolbar.setNavigationOnClickListener(w -> {
                                    currentDetailedSettingsPage.compareAndSet(view, null);
                                    ViewParent parent = view.getParent();
                                    if (parent instanceof ViewGroup) {
                                        animatePageOut(view, () -> ((ViewGroup) parent).removeView(view));
                                    }
                                });

                                com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State initialUnified =
                                        com.lenerd46.spotifyplus.theme.UnifiedThemeStore.loadAndMigrate(activity);
                                MaterialSwitch themeEnabled = view.findViewById(R.id.switch_theme_enabled);
                                MaterialSwitch autoTheme = view.findViewById(R.id.switch_auto_theme);
                                MaterialSwitch autoThemeFade = view.findViewById(R.id.switch_auto_theme_fade);
                                MaterialButton resetOverrides = view.findViewById(R.id.btn_reset_manual_overrides);
                                View completeControlHeader = view.findViewById(R.id.row_complete_control_header);
                                View completeControlContainer = view.findViewById(R.id.complete_control_container);
                                TextView completeControlIndicator = view.findViewById(R.id.toggle_complete_control_indicator);

                                final com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State[] confirmedState = { initialUnified };
                                final java.util.Map<String, Object> draftMap = new java.util.LinkedHashMap<>(
                                        com.lenerd46.spotifyplus.theme.UnifiedThemeStore.toLegacyMap(initialUnified));
                                final java.util.Set<String> editedLegacyColorKeys = new java.util.LinkedHashSet<>();
                                final boolean[] bindingUi = { false };
                                final long[] latestAppliedRevision = {
                                        com.lenerd46.spotifyplus.theme.UnifiedThemeStore.latestCommittedRevision()
                                };
                                final java.util.List<Runnable> colorRowRefreshes = new java.util.ArrayList<>();
                                final Runnable[] syncAutoStyleRadios = { () -> {} };

                                Runnable renderConfirmedControls = () -> {
                                    bindingUi[0] = true;
                                    try {
                                        com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State current = confirmedState[0];
                                        themeEnabled.setChecked(current.enabled);
                                        autoTheme.setChecked(current.autoTheme);
                                        if (autoThemeFade != null) {
                                            autoThemeFade.setChecked(current.autoThemeFade);
                                        }
                                        draftMap.put(com.lenerd46.spotifyplus.theme.UnifiedThemeStore.KEY_ENABLED, current.enabled);
                                        draftMap.put(com.lenerd46.spotifyplus.theme.UnifiedThemeStore.KEY_AUTO_THEME, current.autoTheme);
                                        draftMap.put(com.lenerd46.spotifyplus.theme.UnifiedThemeStore.KEY_AUTO_FADE, current.autoThemeFade);
                                        draftMap.put(com.lenerd46.spotifyplus.theme.UnifiedThemeStore.KEY_AUTO_STYLE, current.autoThemeStyle.id());
                                        draftMap.put(com.lenerd46.spotifyplus.theme.UnifiedThemeStore.KEY_MANUAL_OVERRIDES, current.manualOverrides);
                                        syncAutoStyleRadios[0].run();
                                        if (resetOverrides != null) {
                                            resetOverrides.setVisibility(current.manualOverrides ? View.VISIBLE : View.GONE);
                                        }
                                    } finally {
                                        bindingUi[0] = false;
                                    }
                                };

                                final java.util.function.BiConsumer<com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State, Integer> commitNative =
                                        (candidate, flags) -> {
                                            boolean refreshArtwork = (flags & 1) != 0;
                                            boolean syncDraftColors = (flags & 2) != 0;
                                            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.saveAsync(activity, candidate, result -> {
                                                if (result.committed) {
                                                    if (result.revision > 0L && result.revision < latestAppliedRevision[0]) {
                                                        return;
                                                    }
                                                    latestAppliedRevision[0] = Math.max(latestAppliedRevision[0], result.revision);
                                                    confirmedState[0] = candidate;
                                                    if (syncDraftColors) {
                                                        draftMap.clear();
                                                        draftMap.putAll(com.lenerd46.spotifyplus.theme.UnifiedThemeStore.toLegacyMap(candidate));
                                                        editedLegacyColorKeys.clear();
                                                        for (Runnable refresh : colorRowRefreshes) {
                                                            refresh.run();
                                                        }
                                                    }
                                                    renderConfirmedControls.run();
                                                    ThemeHook.syncFromUnified(candidate, null, result.revision);
                                                    ThemeHook.syncApi2FromUnifiedStore(candidate, result.revision);
                                                    if (refreshArtwork) {
                                                        ThemeHook.refreshCurrentArtwork(true);
                                                    }
                                                } else {
                                                    renderConfirmedControls.run();
                                                    com.lenerd46.spotifyplus.features.FeatureSheets.toast(
                                                            "Could not save theme: " + result.errorMessage);
                                                }
                                            });
                                        };

                                if (resetOverrides != null) {
                                    resetOverrides.setVisibility(initialUnified.manualOverrides ? View.VISIBLE : View.GONE);
                                    resetOverrides.setOnClickListener(btn -> {
                                        com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State candidate =
                                                confirmedState[0].withoutManualOverrides();
                                        commitNative.accept(candidate, 3);
                                    });
                                }
                                if (completeControlHeader != null && completeControlContainer != null) {
                                    completeControlHeader.setOnClickListener(header -> {
                                        boolean open = completeControlContainer.getVisibility() != View.VISIBLE;
                                        completeControlContainer.setVisibility(open ? View.VISIBLE : View.GONE);
                                        if (completeControlIndicator != null) {
                                            completeControlIndicator.setText(open ? "Hide" : "Show");
                                        }
                                    });
                                }

                                bindingUi[0] = true;
                                try {
                                    themeEnabled.setChecked(initialUnified.enabled);
                                    autoTheme.setChecked(initialUnified.autoTheme);
                                    if (autoThemeFade != null) {
                                        autoThemeFade.setChecked(initialUnified.autoThemeFade);
                                    }
                                } finally {
                                    bindingUi[0] = false;
                                }

                                themeEnabled.setOnCheckedChangeListener((button, value) -> {
                                    if (bindingUi[0]) return;
                                    com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State cur = confirmedState[0];
                                    com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State candidate =
                                            new com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State(
                                                    value, cur.autoTheme, cur.autoThemeStyle, cur.autoThemeFade,
                                                    cur.seedColor, cur.generatorStyle, cur.manualOverrides,
                                                    cur.artworkBlend, cur.colors, cur.overrideSlots);
                                    commitNative.accept(candidate, 0);
                                });

                                autoTheme.setOnCheckedChangeListener((button, value) -> {
                                    if (bindingUi[0]) return;
                                    com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State cur = confirmedState[0];
                                    boolean nextEnabled = value || cur.enabled;
                                    com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State candidate =
                                            new com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State(
                                                    nextEnabled, value, cur.autoThemeStyle, cur.autoThemeFade,
                                                    cur.seedColor, cur.generatorStyle, cur.manualOverrides,
                                                    cur.artworkBlend, cur.colors, cur.overrideSlots);
                                    commitNative.accept(candidate, value ? 1 : 0);
                                });

                                if (autoThemeFade != null) {
                                    autoThemeFade.setOnCheckedChangeListener((button, value) -> {
                                        if (bindingUi[0]) return;
                                        com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State cur = confirmedState[0];
                                        com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State candidate =
                                                new com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State(
                                                        cur.enabled, cur.autoTheme, cur.autoThemeStyle, value,
                                                        cur.seedColor, cur.generatorStyle, cur.manualOverrides,
                                                        cur.artworkBlend, cur.colors, cur.overrideSlots);
                                        commitNative.accept(candidate, 0);
                                    });
                                    View fadeRow = view.findViewById(R.id.row_auto_theme_fade);
                                    if (fadeRow != null) fadeRow.setOnClickListener(r -> autoThemeFade.toggle());
                                }

                                bindRadioButtons(view, draftMap, bindingUi, "generated_theme_mode", "neutral",
                                        new int[]{R.id.rb_generated_light, R.id.rb_generated_neutral, R.id.rb_generated_dark},
                                        new String[]{"light", "neutral", "dark"}, null);
                                syncAutoStyleRadios[0] = bindRadioButtons(view, draftMap, bindingUi, "auto_theme_mode", "neutral",
                                        new int[]{R.id.rb_auto_light, R.id.rb_auto_neutral, R.id.rb_auto_dark},
                                        new String[]{"light", "neutral", "dark"}, selectedStyle -> {
                                            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State cur = confirmedState[0];
                                            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State candidate =
                                                    new com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State(
                                                            cur.enabled, cur.autoTheme,
                                                            com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.parse(selectedStyle),
                                                            cur.autoThemeFade, cur.seedColor, cur.generatorStyle,
                                                            cur.manualOverrides, cur.artworkBlend, cur.colors, cur.overrideSlots);
                                            commitNative.accept(candidate, 1);
                                        });

                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_generated_theme_color, "theme_base", 0xFF0077B6, false);
                                view.findViewById(R.id.btn_generate_theme).setOnClickListener(z -> {
                                    int seedColor = draftMap.get("theme_base") instanceof Integer i ? i : 0xFF0077B6;
                                    String mode = draftMap.get("generated_theme_mode") instanceof String s ? s : "neutral";
                                    com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style genStyle =
                                            com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.Style.parse(mode);
                                    java.util.Map<String, Integer> generatedColors =
                                            com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.generate(seedColor | 0xFF000000, genStyle);
                                    com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State cur = confirmedState[0];
                                    com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State candidate =
                                            new com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State(
                                                    true, false, cur.autoThemeStyle, cur.autoThemeFade,
                                                    seedColor | 0xFF000000, genStyle, false, cur.artworkBlend,
                                                    generatedColors, java.util.Collections.emptyMap());
                                    commitNative.accept(candidate, 2);
                                });

                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_background, "theme_background", ThemeHook.BACKGROUND, true);
                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_background_highlight, "theme_background_highlight", ThemeHook.BACKGROUND_HIGHLIGHT, true);
                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_background_press, "theme_background_press", ThemeHook.BACKGROUND_PRESS, true);

                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_surface, "theme_surface", ThemeHook.SURFACE, true);
                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_surface_highlight, "theme_surface_highlight", ThemeHook.SURFACE_HIGHLIGHT, true);
                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_surface_press, "theme_surface_press", ThemeHook.SURFACE_PRESS, true);

                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_tinted, "theme_tinted", ThemeHook.TINTED, true);
                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_tinted_highlight, "theme_tinted_highlight", ThemeHook.TINTED_HIGHLIGHT, true);
                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_tinted_press, "theme_tinted_press", ThemeHook.TINTED_PRESS, true);

                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_text, "theme_text", ThemeHook.TEXT, true);
                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_text_subdued, "theme_text_subdued", ThemeHook.TEXT_SUBDUED, true);

                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_accent, "theme_accent", ThemeHook.ACCENT, true);
                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_accent_highlight, "theme_accent_highlight", ThemeHook.ACCENT_HIGHLIGHT, true);
                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_accent_press, "theme_accent_press", ThemeHook.ACCENT_PRESS, true);

                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_announcement, "theme_announcement", ThemeHook.ANNOUNCEMENT, true);
                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_decorative, "theme_decorative", ThemeHook.DECORATIVE, true);
                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_decorative_subdued, "theme_decorative_subdued", ThemeHook.DECORATIVE_SUBDUED, true);

                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_negative, "theme_negative", ThemeHook.NEGATIVE, true);
                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_warning, "theme_warning", ThemeHook.WARNING, true);
                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_positive, "theme_positive", ThemeHook.POSITIVE, true);

                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_scrim, "theme_scrim", ThemeHook.SCRIM, true);
                                bindColorRow(activity, view, draftMap, editedLegacyColorKeys, colorRowRefreshes, R.id.row_color_on_accent, "theme_on_accent", ThemeHook.ON_ACCENT, true);
                                view.findViewById(R.id.btn_apply_custom_theme).setOnClickListener(x -> {
                                    java.util.Map<String, Object> candidateMap = new java.util.LinkedHashMap<>(draftMap);
                                    candidateMap.put(com.lenerd46.spotifyplus.theme.UnifiedThemeStore.KEY_ENABLED, Boolean.TRUE);
                                    candidateMap.put(com.lenerd46.spotifyplus.theme.UnifiedThemeStore.KEY_PALETTE_SAVED, Boolean.TRUE);
                                    com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State parsed =
                                            com.lenerd46.spotifyplus.theme.UnifiedThemeStore.fromLegacyMap(candidateMap);
                                    java.util.Map<String, Integer> nextColors = new java.util.LinkedHashMap<>(parsed.colors);
                                    java.util.Map<String, Integer> mergedOverrides = new java.util.LinkedHashMap<>(confirmedState[0].overrideSlots);
                                    for (String legacyKey : editedLegacyColorKeys) {
                                        String role = legacyKeyToApi2Role(legacyKey);
                                        if (role != null && nextColors.containsKey(role)) {
                                            mergedOverrides.put(role, nextColors.get(role));
                                        }
                                    }
                                    boolean accentEdited = editedLegacyColorKeys.contains("theme_accent");
                                    boolean onAccentEdited = editedLegacyColorKeys.contains("theme_on_accent");
                                    if (accentEdited && !onAccentEdited && !mergedOverrides.containsKey("onAccent")) {
                                        Integer accent = nextColors.get("accent");
                                        if (accent != null) {
                                            nextColors.put("onAccent",
                                                    com.lenerd46.spotifyplus.theme.ThemePaletteGenerator.readableOnAccent(accent));
                                        }
                                    }
                                    com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State candidate =
                                            new com.lenerd46.spotifyplus.theme.UnifiedThemeStore.State(
                                                    true, confirmedState[0].autoTheme, confirmedState[0].autoThemeStyle,
                                                    confirmedState[0].autoThemeFade, parsed.seedColor, parsed.generatorStyle,
                                                    true, confirmedState[0].artworkBlend, nextColors, mergedOverrides);
                                    commitNative.accept(candidate, 2);
                                });
                            });

                            aboutSettings.setOnClickListener(v -> {
                                View view = inflater.inflate(R.layout.about_settings_page, root, false);
                                root.addView(view);
                                com.lenerd46.spotifyplus.features.NativeSettingsMenu.styleDetail(view);
                                animatePageIn(view);
                                currentDetailedSettingsPage.set(view);

                                ((TextView) view.findViewById(R.id.about_module_version)).setText(
                                        com.lenerd46.spotifyplus.BuildConfig.VERSION_NAME);
                                ((TextView) view.findViewById(R.id.compatibility_report_summary)).setText(
                                        com.lenerd46.spotifyplus.StartupDiagnostics.compatibilitySummary(activity));
                                view.findViewById(R.id.copy_compatibility_report).setOnClickListener(button -> {
                                    ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                                    if (clipboard == null) {
                                        com.lenerd46.spotifyplus.features.FeatureSheets.toast("Could not access clipboard");
                                        return;
                                    }
                                    clipboard.setPrimaryClip(ClipData.newPlainText("Spotify Plus diagnostics",
                                            com.lenerd46.spotifyplus.StartupDiagnostics.buildReport(activity)));
                                    com.lenerd46.spotifyplus.features.FeatureSheets.toast("Diagnostics copied");
                                });

                                MaterialToolbar detailedToolbar = view.findViewById(R.id.about_toolbar);
                                detailedToolbar.setNavigationOnClickListener(w -> {
                                    currentDetailedSettingsPage.compareAndSet(view, null);
                                    ViewParent parent = view.getParent();
                                    if (parent instanceof ViewGroup) {
                                        animatePageOut(view, () -> ((ViewGroup) parent).removeView(view));
                                    }
                                });

                                view.findViewById(R.id.open_extension_runtime_info).setOnClickListener(button ->
                                        com.lenerd.spotifyplus.module.hooks.SideDrawerHook.openSettingsPage("about"));
                                View github = view.findViewById(R.id.open_github);

                                github.setOnClickListener(button -> {
                                    Intent browserIntent = new Intent(Intent.ACTION_VIEW,
                                            Uri.parse("https://github.com/LeNerd46/SpotifyPlus"));
                                    activity.startActivity(browserIntent);
                                });

                                View telegram = view.findViewById(R.id.open_telegram);

                                telegram.setOnClickListener(button -> {
                                    Intent browserIntent = new Intent(Intent.ACTION_VIEW,
                                            Uri.parse("https://t.me/spotifypluscool"));
                                    activity.startActivity(browserIntent);
                                });

                                // TextView text = view.findViewById(R.id.translate_text);
                                // MaterialButton button = view.findViewById(R.id.translate_button);
                                //
                                // button.setOnClickListener(button1 -> {
                                // try {
                                // final String originalText = text.getText().toString();
                                // text.setText("Translating...");
                                //
                                //
                                // } catch (Exception e) {
                                // XposedBridge.log("[SpotifyPlus] " + e);
                                // }
                                // });
                            });
                            com.lenerd46.spotifyplus.features.NativeSettingsMenu.install(settingsPage);
                        } catch (Exception e) {
                            XposedBridge
                                    .log("[SpotifyPlus] Could not inflate layout: " + e.getMessage());
                            XposedBridge.log(e);
                        }
                    });
                    if (settingsButton == null) {
                        XposedBridge.log("[SpotifyPlus] Failed to clone the Settings and privacy side-drawer row.");
                        return;
                    }
                    Array.set(newArray, customItemIndex, settingsButton);

                    // Array.set(newArray, originalItems.length + 1,
                    // createSideDrawerButton("Marketplace", tempalteLightning, buttonClass,
                    // sideDrawerItem, propertiesClass, onClickClass, qbpInterface, zpj0Interface,
                    // cbpInterface, 2131957896, () -> XposedBridge.log("[SpotifyPlus] Hello!")));

                    int index = originalItems.length + 1;

                    for (var item : scriptSideButtons.keySet()) {
                        Runnable run = scriptSideButtons.get(item);
                        Array.set(newArray, index, createSideDrawerButton(item.second, tempalteLightning, SpotifyTitleOverride.registerTitle(item.second), run));
                        index++;
                    }

                    if (d == null) param.setResult(new ArrayList<>(Arrays.asList((Object[]) newArray)));
                    else d.set(param.thisObject, newArray);
                    XposedBridge.log("[SpotifyPlus] Injected Spotify Plus Settings after side-drawer item " + settingsItemIndex + " using " + runtimeButtonClass.getName() + " -> " + runtimeSideDrawerItem.getClass().getName() + " -> " + runtimeProperties.getClass().getName());
                }
            };
            for (Method callback : invokeSuspendMethods) XposedBridge.hookMethod(callback, drawerMutation);
        } catch (Exception e) {
            XposedBridge.log(e);
            XposedBridge.log("[SpotifyPlus] Could not find class: " + e.getMessage());
        }
    }

    private int findSettingsItemIndex(Object[] items) {
        for (int i = 0; i < items.length; i++) {
            if (containsSettingsDestination(items[i], 4, new IdentityHashMap<>())) return i;
        }
        return -1;
    }

    private boolean containsSettingsDestination(Object value, int remainingDepth, IdentityHashMap<Object, Boolean> visited) {
        return containsDrawerDestination(value, remainingDepth, visited, "spotify:settings", "spotify:preferences", "spotify:config");
    }

    private boolean containsDrawerDestination(Object value, int remainingDepth, IdentityHashMap<Object, Boolean> visited, String... destinations) {
        if (value instanceof String && Arrays.asList(destinations).contains(value)) return true;
        if (value == null || remainingDepth == 0 || visited.put(value, Boolean.TRUE) != null) return false;
        Class<?> valueClass = value.getClass();
        if (valueClass.isPrimitive() || valueClass.isEnum() || valueClass.isArray() || valueClass.getName().startsWith("java.") || valueClass.getName().startsWith("android.") || valueClass.getName().startsWith("kotlin.")) return false;
        for (Class<?> type = valueClass; type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                try {
                    field.setAccessible(true);
                    if (containsDrawerDestination(field.get(value), remainingDepth - 1, visited, destinations)) return true;
                } catch (Throwable ignored) {
                }
            }
        }
        return false;
    }

    private Object findDirectChildContainingSettings(Object owner) {
        if (owner == null) return null;
        for (Class<?> type = owner.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                try {
                    field.setAccessible(true);
                    Object value = field.get(owner);
                    if (containsSettingsDestination(value, 3, new IdentityHashMap<>())) return value;
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private Object createSideDrawerButton(String title, Object template, int resId, Runnable onClick) {
        try {
            if (resId == settingsTitleId) { settingsAction = onClick; settingsOwner = this; }
            Object originalContent = findDirectChildContainingSettings(template);
            Object originalProps = findDirectChildContainingSettings(originalContent);
            if (originalContent == null || originalProps == null) throw new IllegalStateException("[RemoveCreateButtonHook] Could not resolve the live Settings row content and props.");
            List<Field> propsFields = getInstanceFields(originalProps.getClass());
            int instrumentationIndex = findInstrumentationIndex(originalProps, propsFields);
            Object originalInstrumentation = readField(propsFields.get(instrumentationIndex), originalProps);
            List<Field> instrumentationFields = getInstanceFields(originalInstrumentation.getClass());
            Object[] instrumentationValues = readFieldValues(originalInstrumentation, instrumentationFields);
            int clickIndex = findClickIndex(instrumentationFields, instrumentationValues);
            Constructor<?> instrumentationConstructor = findCompatibleConstructor(originalInstrumentation.getClass(), instrumentationValues);
            instrumentationValues[clickIndex] = createClickCallback(instrumentationFields.get(clickIndex).getType(), instrumentationConstructor.getParameterTypes()[clickIndex], instrumentationValues[clickIndex], resId, onClick);
            Object newInstrumentation = instantiateLike(originalInstrumentation.getClass(), instrumentationValues);
            Object[] propsValues = readFieldValues(originalProps, propsFields);
            boolean replacedTitleResource = false;
            for (int i = 0; i < propsValues.length; i++) {
                if (i == instrumentationIndex) propsValues[i] = newInstrumentation;
                else if (propsValues[i] instanceof String && containsSettingsDestination(propsValues[i], 1, new IdentityHashMap<>())) propsValues[i] = "spotify:null";
                else if (propsValues[i] instanceof String && isSettingsTitle((String) propsValues[i])) propsValues[i] = title;
                else if (propsValues[i] instanceof Integer && isSettingsTitleResource((Integer) propsValues[i])) {
                    propsValues[i] = resId;
                    replacedTitleResource = true;
                }
            }
            if (!replacedTitleResource) {
                List<Integer> integerFields = new ArrayList<>();
                for (int i = 0; i < propsFields.size(); i++) if (propsFields.get(i).getType() == int.class || propsFields.get(i).getType() == Integer.class) integerFields.add(i);
                if (integerFields.size() == 1) propsValues[integerFields.get(0)] = resId;
            }

            Object newProps = instantiateLike(originalProps.getClass(), propsValues);
            Object newContent = cloneReplacingIdentity(originalContent, originalProps, newProps, null);
            Object newButton = cloneReplacingIdentity(template, originalContent, newContent, idToUse++);
            XposedBridge.log("[SpotifyPlus] Injected " + title + " by cloning runtime classes " + template.getClass().getName() + " -> " + originalContent.getClass().getName() + " -> " + originalProps.getClass().getName() + " -> " + originalInstrumentation.getClass().getName());
            return newButton;
        } catch (Throwable throwable) {
            XposedBridge.log(throwable);
            return null;
        }
    }

    private List<Field> getInstanceFields(Class<?> type) {
        List<Field> fields = Arrays.stream(type.getDeclaredFields()).filter(field -> !Modifier.isStatic(field.getModifiers())).collect(java.util.stream.Collectors.toList());
        fields.forEach(field -> field.setAccessible(true));
        return fields;
    }

    private Object readField(Field field, Object owner) throws IllegalAccessException {
        field.setAccessible(true);
        return field.get(owner);
    }

    private Object[] readFieldValues(Object owner, List<Field> fields) throws IllegalAccessException {
        Object[] values = new Object[fields.size()];
        for (int i = 0; i < fields.size(); i++) values[i] = readField(fields.get(i), owner);
        return values;
    }

    private int findInstrumentationIndex(Object props, List<Field> fields) throws IllegalAccessException {
        List<Integer> candidates = new ArrayList<>();
        for (int i = 0; i < fields.size(); i++) {
            Object value = readField(fields.get(i), props);
            if (value == null) continue;
            List<Field> childFields = getInstanceFields(value.getClass());
            if (childFields.size() < 2 || childFields.size() > 3) continue;
            Object[] childValues = readFieldValues(value, childFields);
            if (findClickIndexOrNegative(childFields, childValues) >= 0) candidates.add(i);
        }
        if (candidates.size() != 1) throw new IllegalStateException("[RemoveCreateButtonHook] Expected one live Settings instrumentation field in " + props.getClass().getName() + " but found " + candidates.size() + ": " + candidates);
        return candidates.get(0);
    }

    private int findClickIndex(List<Field> fields, Object[] values) {
        int index = findClickIndexOrNegative(fields, values);
        if (index < 0) throw new IllegalStateException("[RemoveCreateButtonHook] Could not identify the live Settings click callback.");
        return index;
    }

    private int findClickIndexOrNegative(List<Field> fields, Object[] values) {
        if (fields.size() > 1 && isInvokeCallback(fields.get(1).getType(), values[1])) return 1;
        List<Integer> candidates = new ArrayList<>();
        for (int i = 0; i < fields.size(); i++) if (isInvokeCallback(fields.get(i).getType(), values[i])) candidates.add(i);
        return candidates.size() == 1 ? candidates.get(0) : -1;
    }

    private boolean isInvokeCallback(Class<?> declaredType, Object value) {
        if (Arrays.stream(declaredType.getMethods()).anyMatch(method -> method.getName().equals("invoke"))) return true;
        return value != null && Arrays.stream(value.getClass().getMethods()).anyMatch(method -> method.getName().equals("invoke"));
    }

    private Object createClickCallback(Class<?> fieldType, Class<?> constructorType, Object originalClick, int resId, Runnable onClick) throws Exception {
        if (fieldType.isInterface() && constructorType.isInterface()) {
            // Spotify 9.1.94 casts this callback's result to a nullable
            // instrumentation event. The overlay handles the action itself;
            // null means no native event. kotlin.Unit crashes that cast.
            return com.lenerd46.spotifyplus.compat.SpotifyCallback.create(
                    lpparm.classLoader, constructorType, null, () -> runSideDrawerClick(resId, onClick));
        }
        List<Field> clickFields = getInstanceFields(originalClick.getClass());
        Object clonedClick = instantiateCallbackLike(originalClick, readFieldValues(originalClick, clickFields));
        XposedBridge.hookAllMethods(clonedClick.getClass(), "invoke", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.thisObject != clonedClick) return;
                runSideDrawerClick(resId, onClick);
                param.setResult(defaultValue(((Method) param.method).getReturnType()));
            }
        });
        return clonedClick;
    }

    private Object instantiateCallbackLike(Object originalClick, Object[] values) throws Exception {
        try {
            return instantiateLike(originalClick.getClass(), values);
        } catch (IllegalStateException ignored) {
            int invokeArity = Arrays.stream(originalClick.getClass().getDeclaredMethods()).filter(method -> method.getName().equals("invoke") && !method.isBridge()).mapToInt(Method::getParameterCount).max().orElse(0);
            List<Constructor<?>> candidates = Arrays.stream(originalClick.getClass().getDeclaredConstructors()).filter(constructor -> constructor.getParameterCount() == values.length + 1 && wrapPrimitive(constructor.getParameterTypes()[0]) == Integer.class && parametersAccept(Arrays.copyOfRange(constructor.getParameterTypes(), 1, constructor.getParameterCount()), values)).collect(java.util.stream.Collectors.toList());
            if (candidates.size() != 1) throw new IllegalStateException("[RemoveCreateButtonHook] Could not clone concrete click callback " + originalClick.getClass().getName() + " from its captured fields; constructors: " + Arrays.toString(originalClick.getClass().getDeclaredConstructors()));
            candidates.get(0).setAccessible(true);
            Object[] constructorValues = new Object[values.length + 1];
            constructorValues[0] = invokeArity;
            System.arraycopy(values, 0, constructorValues, 1, values.length);
            return candidates.get(0).newInstance(constructorValues);
        }
    }

    /** Open the existing native editor from the built-in unified settings menu. */
    public static boolean openNativeSettings(Activity activity, String page) {
        int target = switch (page) {
            case "general" -> R.id.settings_general;
            case "lyrics" -> R.id.settings_lyrics;
            case "experimental" -> R.id.settings_experimental;
            case "theme" -> R.id.settings_theme;
            case "home" -> 0;
            default -> -1;
        };
        RemoveCreateButtonHook owner = settingsOwner;
        if (target == -1 || owner == null || owner.settingsAction == null || activity == null) return false;
        activity.runOnUiThread(() -> {
            if (References.currentActivity != activity || activity.isFinishing() || activity.isDestroyed()) return;
            if (!overlayShown.get()) owner.runSideDrawerClick(owner.settingsTitleId,owner.settingsAction);
            if (target != 0) {
                View row = activity.getWindow().getDecorView().findViewById(target);
                if (row != null && row.isAttachedToWindow()) row.performClick();
            }
        });
        return true;
    }
    private void runSideDrawerClick(int resId, Runnable onClick) {
        if (resId == settingsTitleId && !overlayShown.compareAndSet(false, true)) return;
        try {
            onClick.run();
        } catch (Throwable throwable) {
            if (resId == settingsTitleId) overlayShown.set(false);
            XposedBridge.log(throwable);
        }
    }

    private Constructor<?> findCompatibleConstructor(Class<?> type, Object[] values) {
        List<Constructor<?>> candidates = Arrays.stream(type.getDeclaredConstructors()).filter(constructor -> constructor.getParameterCount() == values.length).filter(constructor -> parametersAccept(constructor.getParameterTypes(), values)).collect(java.util.stream.Collectors.toList());
        if (candidates.size() != 1) throw new IllegalStateException("[RemoveCreateButtonHook] Expected one primary constructor in " + type.getName() + " for " + values.length + " live fields but found " + candidates.size() + ": " + Arrays.toString(type.getDeclaredConstructors()));
        candidates.get(0).setAccessible(true);
        return candidates.get(0);
    }

    private boolean parametersAccept(Class<?>[] parameterTypes, Object[] values) {
        for (int i = 0; i < parameterTypes.length; i++) if (values[i] == null ? parameterTypes[i].isPrimitive() : !wrapPrimitive(parameterTypes[i]).isInstance(values[i])) return false;
        return true;
    }

    private Class<?> wrapPrimitive(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == boolean.class) return Boolean.class;
        if (type == byte.class) return Byte.class;
        if (type == short.class) return Short.class;
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == float.class) return Float.class;
        if (type == double.class) return Double.class;
        if (type == char.class) return Character.class;
        return Void.class;
    }

    private Object instantiateLike(Class<?> type, Object[] values) throws Exception {
        return findCompatibleConstructor(type, values).newInstance(values);
    }

    private Object cloneReplacingIdentity(Object template, Object oldChild, Object newChild, Integer replacementId) throws Exception {
        List<Field> fields = getInstanceFields(template.getClass());
        Object[] values = readFieldValues(template, fields);
        boolean childReplaced = false;
        boolean hasIdField = fields.stream().anyMatch(field -> field.getType() == int.class || field.getType() == Integer.class) || Arrays.stream(values).anyMatch(value -> value instanceof Integer);
        boolean idReplaced = replacementId == null || !hasIdField;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == oldChild) {
                values[i] = newChild;
                childReplaced = true;
            } else if (!idReplaced && (fields.get(i).getType() == int.class || fields.get(i).getType() == Integer.class || values[i] instanceof Integer)) {
                values[i] = replacementId;
                idReplaced = true;
            }
        }
        if (!childReplaced || !idReplaced) throw new IllegalStateException("[RemoveCreateButtonHook] Could not clone " + template.getClass().getName() + ": childReplaced=" + childReplaced + ", idReplaced=" + idReplaced);
        return instantiateLike(template.getClass(), values);
    }

    private boolean isSettingsTitle(String value) {
        String normalized = value.toLowerCase(Locale.ROOT);
        return normalized.contains("settings") || normalized.contains("privacy");
    }

    private boolean isSettingsTitleResource(int resourceId) {
        try {
            String entryName = context.getResources().getResourceEntryName(resourceId).toLowerCase(Locale.ROOT);
            if (entryName.contains("settings") || entryName.contains("privacy")) return true;
            return isSettingsTitle(context.getString(resourceId));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private Object defaultValue(Class<?> returnType) {
        if (!returnType.isPrimitive() || returnType == void.class) return null;
        if (returnType == boolean.class) return false;
        if (returnType == char.class) return '\0';
        if (returnType == byte.class) return (byte) 0;
        if (returnType == short.class) return (short) 0;
        if (returnType == int.class) return 0;
        if (returnType == long.class) return 0L;
        if (returnType == float.class) return 0.0f;
        return 0.0d;
    }

    private void animatePageIn(View page) {
        int duration = com.lenerd46.spotifyplus.features.AppearanceController.getActiveConfig().transitionMs(180);
        if (duration == 0) { page.setAlpha(1f); page.setTranslationX(0f); return; }
        page.setAlpha(0.0f);
        page.setTranslationX(dpToPx(24));

        page.animate()
                .alpha(1.0f)
                .translationX(0.0f)
                .setDuration(duration)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .start();
    }

    private void animatePageOut(View page, Runnable onComplete) {
        com.lenerd46.spotifyplus.features.AppearanceSettings.cancel(page.findViewById(R.id.appearance_editor));
        int duration = com.lenerd46.spotifyplus.features.AppearanceController.getActiveConfig().transitionMs(150);
        if (duration == 0) { onComplete.run(); return; }
        page.animate()
                .alpha(0.0f)
                .translationX(dpToPx(24))
                .setDuration(duration)
                .setInterpolator(new android.view.animation.AccelerateInterpolator())
                .withEndAction(onComplete)
                .start();
    }

    public static void registerSettingSection(String title, int id, SettingItem.SettingSection section) {
        var key = scriptSettings.keySet().stream().filter(entry -> entry.first.equals(id)).findFirst().orElse(null);

        if (key == null) {
            scriptSettings.put(Pair.create(id, title), new ArrayList<>(Arrays.asList(section)));
        } else {
            var sections = scriptSettings.get(key);
            sections.add(section);
            scriptSettings.put(key, sections);
        }
    }

    public static void unregisterSideButton(int id) {
        scriptSideButtons.keySet().removeIf(key -> key.first == id);
    }

    public static void registerSideButton(String title, int id, Runnable onClick) {
        try {
            var key = scriptSideButtons.keySet().stream().filter(entry -> entry.first.equals(id)).findFirst()
                    .orElse(null);

            if (key == null) {
                scriptSideButtons.put(Pair.create(id, title), onClick);
            }
        } catch (Exception e) {
            XposedBridge.log(e);
        }
    }

    private String getAboslutePath(DocumentFile file) {
        Uri uri = file.getUri();

        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            File tempFile = new File(context.getCacheDir(), "test.apk");

            try (OutputStream out = new FileOutputStream(tempFile)) {
                byte[] buffer = new byte[4096];
                int len;

                while ((len = in.read(buffer)) != -1) {
                    out.write(buffer, 0, len);
                }
            }

            return tempFile.getAbsolutePath();
        } catch (Exception e) {
            XposedBridge.log(e);
            return null;
        }
    }

    private int dpToPx(int dp) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                dp,
                context.getResources().getDisplayMetrics());
    }

    private ArrayList<SleepTimerHook.SleepTimerInfo> loadSleepTimerPresets(SharedPreferences prefs) {
        ArrayList<SleepTimerHook.SleepTimerInfo> presets = new ArrayList<>();

        try {
            JSONArray array = new JSONArray(prefs.getString("custom_sleep_timers", "[{\"value\":5,\"unit\":false},{\"value\":10,\"unit\":false},{\"value\":15,\"unit\":false},{\"value\":30,\"unit\":false},{\"value\":45,\"unit\":false},{\"value\":1,\"unit\":true}]"));

            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.getJSONObject(i);
                presets.add(new SleepTimerHook.SleepTimerInfo(object.getInt("value"), object.getBoolean("unit")));
            }
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        return presets;
    }

    private void saveSleepTimerPresets(SharedPreferences prefs, ArrayList<SleepTimerHook.SleepTimerInfo> presets) {
        try {
            JSONArray array = new JSONArray();

            for (SleepTimerHook.SleepTimerInfo preset : presets) {
                JSONObject object = new JSONObject();
                object.put("value", preset.value);
                object.put("unit", preset.unit);
                array.put(object);
            }

            prefs.edit().putString("custom_sleep_timers", array.toString()).apply();
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    public static void resetSettingsOverlayState() {overlayShown.set(false);}

    private static class SleepTimerPresetAdapter extends RecyclerView.Adapter<SleepTimerPresetAdapter.Holder> {
        private final Context context;
        private final Resources modResources;
        private final LayoutInflater inflater;
        private final ArrayList<SleepTimerHook.SleepTimerInfo> presets;
        private final Runnable onChanged;

        SleepTimerPresetAdapter(Context context, Resources modResources, LayoutInflater inflater,
                                ArrayList<SleepTimerHook.SleepTimerInfo> presets, Runnable onChanged) {
            this.context = context;
            this.modResources = modResources;
            this.inflater = inflater;
            this.presets = presets;
            this.onChanged = onChanged;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = inflater.inflate(
                    modResources.getIdentifier("item_custom_sleep_timer", "layout", "com.lenerd46.spotifyplus"), parent,
                    false);
            return new Holder(view, modResources);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            SleepTimerHook.SleepTimerInfo preset = presets.get(position);

            holder.title.setText(preset.getTitle());

            holder.deleteButton.setOnClickListener(v -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos == RecyclerView.NO_POSITION)
                    return;

                presets.remove(pos);
                notifyItemRemoved(pos);
                onChanged.run();
            });
        }

        @Override
        public int getItemCount() {
            return presets.size();
        }

        static class Holder extends RecyclerView.ViewHolder {
            TextView title;
            TextView subtitle;
            View deleteButton;

            Holder(@NonNull View itemView, Resources modResources) {
                super(itemView);

                title = itemView.findViewById(
                        modResources.getIdentifier("sleep_timer_preset_title", "id", "com.lenerd46.spotifyplus"));
                subtitle = itemView.findViewById(
                        modResources.getIdentifier("sleep_timer_preset_subtitle", "id", "com.lenerd46.spotifyplus"));
                deleteButton = itemView.findViewById(
                        modResources.getIdentifier("btn_delete_sleep_timer_preset", "id", "com.lenerd46.spotifyplus"));
            }
        }
    }

    private void sortSleepTimerPresets(ArrayList<SleepTimerHook.SleepTimerInfo> presets) {
        presets.sort(Comparator.comparingLong(this::getSleepTimerDurationMillis));
    }

    private long getSleepTimerDurationMillis(SleepTimerHook.SleepTimerInfo preset) {
        return preset.unit ? java.util.concurrent.TimeUnit.HOURS.toMillis(preset.value) : java.util.concurrent.TimeUnit.MINUTES.toMillis(preset.value);
    }

    private Runnable bindRadioButtons(
            View root,
            java.util.Map<String, Object> draftMap,
            boolean[] bindingUi,
            String prefKey,
            String defaultValue,
            int[] buttonIds,
            String[] values,
            java.util.function.Consumer<String> onSelected
    ) {
        MaterialRadioButton[] buttons = new MaterialRadioButton[buttonIds.length];
        for (int i = 0; i < buttonIds.length; i++) {
            buttons[i] = root.findViewById(buttonIds[i]);
        }
        Runnable syncSelection = () -> {
            String selectedValue = draftMap.get(prefKey) instanceof String s ? s : defaultValue;
            boolean prev = bindingUi[0];
            bindingUi[0] = true;
            try {
                for (int i = 0; i < buttons.length; i++) {
                    buttons[i].setChecked(values[i].equals(selectedValue));
                }
            } finally {
                bindingUi[0] = prev;
            }
        };
        syncSelection.run();
        for (int i = 0; i < buttons.length; i++) {
            int selectedIndex = i;
            buttons[i].setOnCheckedChangeListener((button, checked) -> {
                if (bindingUi[0] || !checked) return;
                boolean prev = bindingUi[0];
                bindingUi[0] = true;
                try {
                    for (int j = 0; j < buttons.length; j++) {
                        if (j != selectedIndex) buttons[j].setChecked(false);
                    }
                } finally {
                    bindingUi[0] = prev;
                }
                draftMap.put(prefKey, values[selectedIndex]);
                if (onSelected != null) onSelected.accept(values[selectedIndex]);
            });
        }
        return syncSelection;
    }

    private void bindColorRow(
            Activity activity,
            View root,
            java.util.Map<String, Object> draftMap,
            java.util.Set<String> editedLegacyColorKeys,
            java.util.List<Runnable> refreshers,
            int rowId,
            String prefKey,
            int defaultColor,
            boolean trackOverride
    ) {
        View row = root.findViewById(rowId);
        TextView value = (TextView) ((ViewGroup) row).getChildAt(1);
        MaterialCardView swatch = (MaterialCardView) ((ViewGroup) row).getChildAt(2);

        Runnable refresh = () -> {
            int color = draftMap.get(prefKey) instanceof Integer i ? i : defaultColor;
            value.setText(String.format("#%08X", color));
            swatch.setCardBackgroundColor(color);
        };
        refresh.run();
        if (refreshers != null) {
            refreshers.add(refresh);
        }

        row.setOnClickListener(v -> {
            int current = draftMap.get(prefKey) instanceof Integer i ? i : defaultColor;
            openColorPicker(activity, current, selectedColor -> {
                draftMap.put(prefKey, selectedColor);
                if (trackOverride && editedLegacyColorKeys != null) {
                    editedLegacyColorKeys.add(prefKey);
                }
                value.setText(String.format("#%08X", selectedColor));
                swatch.setCardBackgroundColor(selectedColor);
            });
        });
    }

    private static String legacyKeyToApi2Role(String legacyKey) {
        if (legacyKey == null) return null;
        return switch (legacyKey) {
            case "theme_background" -> "background";
            case "theme_background_highlight" -> "backgroundHighlight";
            case "theme_background_press" -> "backgroundPress";
            case "theme_surface" -> "surface";
            case "theme_surface_highlight" -> "surfaceHighlight";
            case "theme_surface_press" -> "surfacePress";
            case "theme_text" -> "text";
            case "theme_text_subdued" -> "textSubdued";
            case "theme_accent" -> "accent";
            case "theme_accent_highlight" -> "accentHighlight";
            case "theme_accent_press" -> "accentPress";
            case "theme_on_accent" -> "onAccent";
            case "theme_decorative_subdued" -> "decorative";
            case "theme_negative" -> "negative";
            case "theme_warning" -> "warning";
            case "theme_positive" -> "positive";
            case "theme_announcement" -> "announcement";
            default -> null;
        };
    }

    private void openColorPicker(Activity activity, int initialColor, java.util.function.IntConsumer onColorSelected) {
        try {
            XModuleResources modResources = References.modResources;
            Context themedContext = new ModuleContextWrapper(activity.getApplicationContext(), R.style.Theme_SpotifyPlus, modResources, ModuleContextWrapper.class.getClassLoader());
            LayoutInflater inflater = LayoutInflater.from(activity.getApplicationContext()).cloneInContext(themedContext);
            View picker = inflater.inflate(modResources.getIdentifier("color_picker_view", "layout", "com.lenerd46.spotifyplus"), null, false);
            SpotifyBottomSheet sheet = new SpotifyBottomSheet(lpparm.classLoader, activity);
            FrameLayout colorFieldContainer = picker.findViewById(modResources.getIdentifier("color_picker_field", "id", "com.lenerd46.spotifyplus"));
            FrameLayout hueContainer = picker.findViewById(modResources.getIdentifier("color_picker_hue", "id", "com.lenerd46.spotifyplus"));
            MaterialCardView preview = picker.findViewById(modResources.getIdentifier("color_picker_preview", "id", "com.lenerd46.spotifyplus"));
            TextInputLayout hexLayout = picker.findViewById(modResources.getIdentifier("color_picker_hex_layout", "id", "com.lenerd46.spotifyplus"));
            TextInputEditText hex = picker.findViewById(modResources.getIdentifier("input_color_picker_hex", "id", "com.lenerd46.spotifyplus"));
            MaterialButton cancel = picker.findViewById(modResources.getIdentifier("btn_cancel_color_picker", "id", "com.lenerd46.spotifyplus"));
            MaterialButton select = picker.findViewById(modResources.getIdentifier("btn_select_color_picker", "id", "com.lenerd46.spotifyplus"));
            ColorFieldView colorField = new ColorFieldView(themedContext);
            HueBarView hueBar = new HueBarView(themedContext);
            colorFieldContainer.addView(colorField, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            hueContainer.addView(hueBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            float[] hsv = new float[3];
            Color.colorToHSV(initialColor, hsv);
            int[] alpha = {Color.alpha(initialColor)};
            int[] selectedColor = {initialColor};
            boolean[] syncing = {false};
            colorField.setHue(hsv[0]);
            colorField.setSelection(hsv[1], hsv[2]);
            hueBar.setHue(hsv[0]);
            preview.setCardBackgroundColor(initialColor);
            hex.setText(String.format("#%08X", initialColor));

            Runnable updateColor = () -> {
                if (syncing[0]) return;
                selectedColor[0] = Color.HSVToColor(alpha[0], hsv);
                syncing[0] = true;
                preview.setCardBackgroundColor(selectedColor[0]);
                hex.setText(String.format("#%08X", selectedColor[0]));
                hex.setSelection(hex.length());
                hexLayout.setError(null);
                syncing[0] = false;
            };

            colorField.setOnColorChanged((saturation, value) -> {
                hsv[1] = saturation;
                hsv[2] = value;
                updateColor.run();
            });
            hueBar.setOnHueChanged(hue -> {
                hsv[0] = hue;
                colorField.setHue(hue);
                updateColor.run();
            });
            hex.addTextChangedListener(new android.text.TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {}

                @Override
                public void afterTextChanged(android.text.Editable editable) {
                    if (syncing[0]) return;
                    String text = editable.toString();
                    boolean valid = text.matches("#?(?:[0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})");
                    hexLayout.setError(!valid && text.length() >= 7 ? References.getString(R.string.ui_enter_rrggbb_or_aarrggbb) : null);
                    if (!valid) return;
                    selectedColor[0] = Color.parseColor(text.startsWith("#") ? text : "#" + text);
                    Color.colorToHSV(selectedColor[0], hsv);
                    alpha[0] = Color.alpha(selectedColor[0]);
                    syncing[0] = true;
                    preview.setCardBackgroundColor(selectedColor[0]);
                    colorField.setHue(hsv[0]);
                    colorField.setSelection(hsv[1], hsv[2]);
                    hueBar.setHue(hsv[0]);
                    hexLayout.setError(null);
                    syncing[0] = false;
                }
            });

            cancel.setOnClickListener(v -> sheet.dismiss());
            select.setOnClickListener(v -> {
                String text = hex.getText() == null ? "" : hex.getText().toString();
                if (!text.matches("#?(?:[0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})")) {
                    hexLayout.setError(References.getString(R.string.ui_enter_rrggbb_or_aarrggbb));
                    return;
                }
                onColorSelected.accept(selectedColor[0]);
                sheet.dismiss();
            });
            sheet.create(picker);
            sheet.setDraggable(false);
        } catch (Throwable throwable) {
            XposedBridge.log("[SpotifyPlus] Could not open color picker");
            XposedBridge.log(throwable);
        }
    }

    private static class ColorFieldView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float hue;
        private float saturation;
        private float value = 1f;
        private java.util.function.BiConsumer<Float, Float> onColorChanged;

        ColorFieldView(Context context) {super(context);}

        void setHue(float hue) {
            this.hue = hue;
            invalidate();
        }

        void setSelection(float saturation, float value) {
            this.saturation = saturation;
            this.value = value;
            invalidate();
        }

        void setOnColorChanged(java.util.function.BiConsumer<Float, Float> onColorChanged) {this.onColorChanged = onColorChanged;}

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new LinearGradient(0, 0, getWidth(), 0, Color.WHITE, Color.HSVToColor(new float[]{hue, 1f, 1f}), Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
            paint.setShader(new LinearGradient(0, 0, 0, getHeight(), Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
            paint.setShader(null);
            float x = saturation * getWidth();
            float y = (1f - value) * getHeight();
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(4));
            paint.setColor(Color.BLACK);
            canvas.drawCircle(x, y, dp(10), paint);
            paint.setStrokeWidth(dp(2));
            paint.setColor(Color.WHITE);
            canvas.drawCircle(x, y, dp(10), paint);
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent event) {
            if (event.getAction() != android.view.MotionEvent.ACTION_DOWN && event.getAction() != android.view.MotionEvent.ACTION_MOVE) return true;
            saturation = Math.max(0f, Math.min(1f, event.getX() / getWidth()));
            value = 1f - Math.max(0f, Math.min(1f, event.getY() / getHeight()));
            invalidate();
            if (onColorChanged != null) onColorChanged.accept(saturation, value);
            return true;
        }

        private float dp(float value) {return value * getResources().getDisplayMetrics().density;}
    }

    private static class HueBarView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float hue;
        private java.util.function.Consumer<Float> onHueChanged;

        HueBarView(Context context) {super(context);}

        void setHue(float hue) {
            this.hue = hue;
            invalidate();
        }

        void setOnHueChanged(java.util.function.Consumer<Float> onHueChanged) {this.onHueChanged = onHueChanged;}

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int[] colors = {Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED};
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new LinearGradient(0, 0, getWidth(), 0, colors, null, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
            paint.setShader(null);
            float x = hue / 360f * getWidth();
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(4));
            paint.setColor(Color.BLACK);
            canvas.drawCircle(x, getHeight() / 2f, dp(10), paint);
            paint.setStrokeWidth(dp(2));
            paint.setColor(Color.WHITE);
            canvas.drawCircle(x, getHeight() / 2f, dp(10), paint);
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent event) {
            if (event.getAction() != android.view.MotionEvent.ACTION_DOWN && event.getAction() != android.view.MotionEvent.ACTION_MOVE) return true;
            hue = Math.max(0f, Math.min(360f, event.getX() / getWidth() * 360f));
            invalidate();
            if (onHueChanged != null) onHueChanged.accept(hue);
            return true;
        }

        private float dp(float value) {return value * getResources().getDisplayMetrics().density;}
    }

    private void installGeniusSettingsSection(Activity activity, SharedPreferences prefs, MaterialSwitch geniusSwitch) {
        if (activity == null || prefs == null || geniusSwitch == null) return;
        ViewParent parent = geniusSwitch.getParent();
        if (!(parent instanceof LinearLayout container)) return;
        if (container.findViewWithTag("plus_genius_settings_section") != null) return;

        Context ui = geniusSwitch.getContext();
        float density = ui.getResources().getDisplayMetrics().density;
        int dp4 = Math.round(4f * density);
        int dp6 = Math.round(6f * density);
        int dp8 = Math.round(8f * density);
        int dp12 = Math.round(12f * density);

        LinearLayout section = new LinearLayout(ui);
        section.setTag("plus_genius_settings_section");
        section.setOrientation(LinearLayout.VERTICAL);
        section.setPadding(0, dp4, 0, dp12);

        TextView disclosure = new TextView(ui);
        disclosure.setText(References.getString(R.string.ui_lyrics_genius_disclosure));
        disclosure.setTextColor(Color.WHITE);
        disclosure.setAlpha(0.75f);
        disclosure.setTextSize(12f);
        disclosure.setPadding(0, 0, 0, dp8);
        section.addView(disclosure, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        MaterialSwitch longPressSwitch = new MaterialSwitch(ui);
        longPressSwitch.setSaveEnabled(false);
        longPressSwitch.setText(References.getString(R.string.ui_lyrics_genius_long_press_enable));
        longPressSwitch.setChecked(prefs.getBoolean(GeniusMeaningClient.PREF_LINE_LONG_PRESS_ENABLED, false));
        longPressSwitch.setOnCheckedChangeListener((button, value) ->
                prefs.edit().putBoolean(GeniusMeaningClient.PREF_LINE_LONG_PRESS_ENABLED, value).apply());
        section.addView(longPressSwitch, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView longPressDesc = new TextView(ui);
        longPressDesc.setText(References.getString(R.string.ui_lyrics_genius_long_press_desc));
        longPressDesc.setTextColor(Color.WHITE);
        longPressDesc.setAlpha(0.7f);
        longPressDesc.setTextSize(12f);
        longPressDesc.setPadding(0, 0, 0, dp8);
        section.addView(longPressDesc, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        android.widget.EditText tokenInput = new android.widget.EditText(ui);
        tokenInput.setHint(References.getString(R.string.ui_lyrics_genius_token_hint));
        tokenInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        tokenInput.setMaxLines(1);
        tokenInput.setSingleLine(true);
        tokenInput.setSaveEnabled(false);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            tokenInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        }
        section.addView(tokenInput, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView tokenStatus = new TextView(ui);
        tokenStatus.setTextColor(Color.WHITE);
        tokenStatus.setAlpha(0.85f);
        tokenStatus.setTextSize(12f);
        tokenStatus.setPadding(0, dp4, 0, dp6);
        section.addView(tokenStatus, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        ExternalLyricsCredentialStore.SHARED.ensurePrivateDirectory(activity);
        SharedPreferences authPrefs = ExternalLyricsCredentialStore.authPrefs(activity);
        Runnable refreshTokenStatus = () -> {
            boolean hasToken = ExternalLyricsCredentialStore.SHARED.hasGeniusToken(authPrefs);
            tokenStatus.setText(References.getString(hasToken
                    ? R.string.ui_lyrics_genius_token_configured
                    : R.string.ui_lyrics_genius_token_not_configured));
        };
        refreshTokenStatus.run();

        LinearLayout buttons = new LinearLayout(ui);
        buttons.setOrientation(LinearLayout.HORIZONTAL);

        android.widget.Button saveBtn = new android.widget.Button(ui);
        saveBtn.setText(References.getString(R.string.ui_lyrics_genius_save_token));
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        buttons.addView(saveBtn, saveLp);

        android.widget.Button clearBtn = new android.widget.Button(ui);
        clearBtn.setText(References.getString(R.string.ui_lyrics_genius_clear_reset));
        LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        clearLp.setMarginStart(dp6);
        buttons.addView(clearBtn, clearLp);

        section.addView(buttons, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        saveBtn.setOnClickListener(ignored -> {
            String raw = String.valueOf(tokenInput.getText()).trim();
            if (raw.isEmpty() || !ExternalLyricsCredentialStore.validToken(raw)) {
                tokenStatus.setText(References.getString(R.string.ui_lyrics_genius_token_invalid));
                return;
            }
            ExternalLyricsCredentialStore.SHARED.ensurePrivateDirectory(activity);
            boolean saved = ExternalLyricsCredentialStore.SHARED.saveGeniusToken(authPrefs, raw);
            tokenInput.setText("");
            if (saved) {
                GeniusMeaningClient.SHARED.resetSessionState();
                tokenStatus.setText(References.getString(R.string.ui_lyrics_genius_token_saved));
            } else {
                tokenStatus.setText(References.getString(R.string.ui_lyrics_genius_token_unavailable));
            }
        });

        clearBtn.setOnClickListener(ignored -> {
            ExternalLyricsCredentialStore.SHARED.clearGeniusToken(authPrefs);
            tokenInput.setText("");
            geniusSwitch.setChecked(false);
            longPressSwitch.setChecked(false);
            prefs.edit()
                    .putBoolean(GeniusMeaningClient.PREF_ENABLED, false)
                    .putBoolean(GeniusMeaningClient.PREF_LINE_LONG_PRESS_ENABLED, false)
                    .apply();
            GeniusMeaningClient.SHARED.resetSessionState();
            tokenStatus.setText(References.getString(R.string.ui_lyrics_genius_token_cleared));
        });

        section.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) {
                tokenInput.setText("");
            }
        });

        int idx = container.indexOfChild(geniusSwitch);
        if (idx >= 0) {
            container.addView(section, idx + 1);
        } else {
            container.addView(section);
        }
    }
}
