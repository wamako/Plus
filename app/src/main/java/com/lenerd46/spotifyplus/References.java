package com.lenerd46.spotifyplus;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.XModuleResources;
import android.content.res.XResources;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.Log;
import android.util.Pair;
import com.lenerd46.spotifyplus.beautifullyrics.entities.PlayerStateUpdatedListener;
import com.lenerd46.spotifyplus.beautifullyrics.entities.TrackStateChangedListener;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindField;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.FieldMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.ClassDataList;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class References {
    public static Activity currentActivity = null;
    public static WeakReference<Object> playerState = new WeakReference<>(null);
    public static WeakReference<Object> playerStateWrapper = new WeakReference<>(null);
    public static String accessToken = "";
    public static String clientToken = "";
    public static String spotifyUsername = "";
    public static ClassLoader spotifyClassLoader;
    private static volatile Typeface retainedBeautifulFont = null;
    public static WeakReference<Typeface> beautifulFont = new WeakReference<>(null);
    public static WeakReference<Pair<String, String>> contextMenuTrack = new WeakReference<>(null);
    public static XModuleResources modResources = null;
    public static XResources xresources = null;

    public static void setBeautifulFont(Typeface typeface) {
        retainedBeautifulFont = typeface;
        beautifulFont = new WeakReference<>(typeface);
    }

    private static final Pattern DIGITS = Pattern.compile("\\d+");
    private static Method hasTrackMethod;
    private static Method getContextTrack;
    private static volatile Class<?> playbackPositionStateClass;
    private static volatile Field playbackPositionField;

    public static SpotifyTrack getTrackTitle(XC_LoadPackage.LoadPackageParam lpparam, DexKitBridge bridge) {
        if(playerState == null || playerState.get() == null) {
            XposedBridge.log("[SpotifyPlus] playerState is null");
            return null;
        }

        Object state = playerState.get();

        try {
            Object wrapper = XposedHelpers.callMethod(state, "track");
            if (wrapper == null) {
                return null;
            }

            if (hasTrackMethod == null) {
                Method resolvedHasTrack = null;
                if (bridge != null) {
                    try {
                        var clazz = bridge.findClass(FindClass.create().matcher(ClassMatcher.create().className(wrapper.getClass().getName())));
                        var found = bridge.findMethod(FindMethod.create().searchInClass(clazz).matcher(MethodMatcher.create().modifiers(Modifier.PUBLIC | Modifier.FINAL).returnType(boolean.class).paramCount(0)));
                        if (!found.isEmpty()) {
                            resolvedHasTrack = found.get(0).getMethodInstance(lpparam.classLoader);
                        }
                    } catch (IllegalStateException ignored) {
                        // DexKitBridge is closed after startup hook initialization; fall back to reflection below.
                    }
                }
                if (resolvedHasTrack == null) {
                    for (Class<?> c = wrapper.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                        for (Method m : c.getDeclaredMethods()) {
                            if (Modifier.isPublic(m.getModifiers()) && m.getParameterCount() == 0 && m.getReturnType() == boolean.class
                                    && !m.getName().equals("equals")) {
                                resolvedHasTrack = m;
                                break;
                            }
                        }
                        if (resolvedHasTrack != null) break;
                    }
                }
                if (resolvedHasTrack == null) {
                    return null;
                }
                hasTrackMethod = resolvedHasTrack;
            }

            boolean hasTrack = (Boolean) XposedHelpers.callMethod(wrapper, hasTrackMethod.getName());
            if(hasTrack) {
                if(getContextTrack == null) {
                    Method resolvedGetTrack = null;
                    if (bridge != null) {
                        try {
                            var clazz = bridge.findClass(FindClass.create().matcher(ClassMatcher.create().className(wrapper.getClass().getName())));
                            var found = bridge.findMethod(FindMethod.create().searchInClass(clazz).matcher(MethodMatcher.create().modifiers(Modifier.PUBLIC | Modifier.FINAL).paramCount(0).returnType(Object.class)));
                            if (!found.isEmpty()) {
                                resolvedGetTrack = found.get(0).getMethodInstance(lpparam.classLoader);
                            }
                        } catch (IllegalStateException ignored) {
                            // DexKitBridge is closed after startup hook initialization; fall back to reflection below.
                        }
                    }
                    if (resolvedGetTrack == null) {
                        Class<?> expectedTrackClass = XposedHelpers.findClassIfExists("com.spotify.player.model.ContextTrack", lpparam.classLoader);
                        for (Class<?> c = wrapper.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                            for (Method m : c.getDeclaredMethods()) {
                                if (Modifier.isPublic(m.getModifiers()) && m.getParameterCount() == 0 && m.getReturnType() == Object.class
                                        && !m.getName().equals("clone") && !m.getName().equals("toString")) {
                                    if (expectedTrackClass != null) {
                                        try {
                                            Object candidate = m.invoke(wrapper);
                                            if (expectedTrackClass.isInstance(candidate)) {
                                                resolvedGetTrack = m;
                                                break;
                                            }
                                        } catch (Throwable ignored) {
                                        }
                                    } else {
                                        resolvedGetTrack = m;
                                        break;
                                    }
                                }
                            }
                            if (resolvedGetTrack != null) break;
                        }
                    }
                    if (resolvedGetTrack == null) {
                        return null;
                    }
                    getContextTrack = resolvedGetTrack;
                }

                Object ct = XposedHelpers.callMethod(wrapper, getContextTrack.getName());
                Class<?> contextClass = XposedHelpers.findClass("com.spotify.player.model.ContextTrack", lpparam.classLoader);
                if(contextClass.isInstance(ct)) {
                    Object track = contextClass.cast(ct);

                    String uri = (String) XposedHelpers.callMethod(track, "uri");

                    @SuppressWarnings("unchecked")
                    Map<String, String> md = (Map<String, String>) XposedHelpers.callMethod(track, "metadata");

                    String title = md.get("title");
                    String artist = md.get("artist_name");
                    String album = md.get("album_title");
                    String color = md.get("extracted_color");
                    String imageId = md.get("image_large_url");
                    if (imageId == null || imageId.isEmpty()) imageId = md.get("image_url");
                    long position = 0;
                    long timestamp = 0;

                    Object posOpt = XposedHelpers.callMethod(state, "positionAsOfTimestamp");
                    Matcher m = DIGITS.matcher(posOpt.toString());
                    if(m.find()) {
                        long basePos = Long.parseLong(m.group());
                        timestamp = (Long) XposedHelpers.callMethod(state, "timestamp");
                        position = basePos + (System.currentTimeMillis() - timestamp);
                    }

                    Map<?, ?> metadata = (Map<?, ?>) XposedHelpers.getObjectField(track, "metadata");
                    boolean saved = false;

                    if(metadata.containsKey("collection.in_collection")) {
                        String savedValue = (String) metadata.get("collection.in_collection");
                        saved = Boolean.parseBoolean(savedValue);
                    }

                    // Duration and URI come from this same player-state snapshot.
                    long duration = 0L;
                    try {
                        Object value = XposedHelpers.callMethod(state, "duration");
                        if (!(value instanceof Number)) {
                            value = com.lenerd.spotifyplus.module.symbols.Optionals.get(value);
                        }
                        if (value instanceof Number number) duration = Math.max(0L, number.longValue());
                    } catch (Throwable ignored) {
                        // Missing duration must not hide otherwise valid track metadata.
                    }
                    return new SpotifyTrack(title, artist, album, uri, position, color, timestamp, imageId, duration, saved);
                } else {
                    XposedBridge.log("[SpotifyPlus] ContextTrack not found!");
                    return null;
                }
            } else {
                XposedBridge.log("[SpotifyPlus] No track found");
                return null;
            }
        } catch(Exception e) {
            Log.e("SpotifyPlus", "Error getting track information", e);
            return null;
        }
    }

    private static long previousMs;
    public static long getCurrentPlaybackPosition(DexKitBridge bridge, XC_LoadPackage.LoadPackageParam lpparam) {
        Object wrapper = References.playerStateWrapper == null ? null : References.playerStateWrapper.get();
        if (wrapper == null) return -1;

        Object state;
        try {
            state = XposedHelpers.callMethod(wrapper, "getState");

            if (state == null) return -1;
        } catch (Throwable t) {
            return -1;
        }

        try {
            Field field = playbackPositionField;
            if(field == null || playbackPositionStateClass != state.getClass()) {
                synchronized(References.class) {
                    field = playbackPositionField;
                    if(field == null || playbackPositionStateClass != state.getClass()) {
                        var progressList = bridge.findField(FindField.create().searchInClass(Arrays.asList(bridge.getClassData(state.getClass()))).matcher(FieldMatcher.create().type(long.class)));
                        if(progressList.isEmpty()) {
                            XposedBridge.log("[SpotifyPlus] Failed to get progress: " + state.getClass().getName());
                            return -1;
                        }
                        field = progressList.get(0).getFieldInstance(lpparam.classLoader);
                        playbackPositionStateClass = state.getClass();
                        playbackPositionField = field;
                    }
                }
            }
            return field.getLong(state);
        } catch(Exception e) {
            XposedBridge.log(e);
        }

        return -1;
    }

    public static SharedPreferences getPreferences() {
        Activity activity = currentActivity;
        if(activity == null) return null;

        return activity.getSharedPreferences("SpotifyPlus", Context.MODE_PRIVATE);
    }

    public static String getString(int resId) {
        if(modResources == null) return null;

        try {
            return modResources.getString(resId);
        } catch(Exception e) {
            XposedBridge.log(e);
            return null;
        }
    }

    public static String getString(int resId, Object... formatArgs) {
        if(modResources == null) return null;

        try {
            return modResources.getString(resId, formatArgs);
        } catch(Exception e) {
            XposedBridge.log(e);
            return null;
        }
    }

    public static String getQuantityString(int resId, int quantity, Object... formatArgs) {
        if (modResources == null) return null;

        try {
            return modResources.getQuantityString(resId, quantity, formatArgs);
        } catch (Exception e) {
            XposedBridge.log(e);
            return null;
        }
    }

    public static SharedPreferences getScriptPreferences(String name, Context activity) {
        if(activity == null) {
            XposedBridge.log("[SpotifyPlus] No activity found");
            return null;
        }

        return activity.getSharedPreferences(name, Context.MODE_PRIVATE);
    }

    private static final List<PlayerStateUpdatedListener> listeners = new CopyOnWriteArrayList<>();
    private static final List<TrackStateChangedListener> trackListeners = new CopyOnWriteArrayList<>();

    public static void registerPlayerStateListener(PlayerStateUpdatedListener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public static void unregisterPlayerStateListener(PlayerStateUpdatedListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public static void notifyPlayerStateChanged(Object playerState) {
        for(PlayerStateUpdatedListener listener : listeners) {
            listener.onPlayerStateUpdated(playerState);
        }
    }

    public static void notifyTrackStateChanged(Object track) {
        for(TrackStateChangedListener listener : trackListeners) {
            listener.onTrackStateChanged(track);
        }
    }
}

