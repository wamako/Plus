package com.lenerd46.spotifyplus.theme;

import android.content.res.ColorStateList;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

public final class NativePaletteRefresh {
    private static final Object MISSING = new Object();
    private static final Map<Class<?>, ConcurrentHashMap<String, Object>> fieldCache = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Object> onStateChangeCache = new ConcurrentHashMap<>();
    private static final Map<Class<?>, List<Field>> artworkDrawableFields = new ConcurrentHashMap<>();
    private static final Map<Class<?>, List<Field>> colorFields = new ConcurrentHashMap<>();
    // Keep the color role of an existing native property while AMOLED/high contrast
    // converge distinct source colors. Weak keys retire records with their owners.
    private static final Map<Object, PaletteColors.ColorHistory> colorHistory = new WeakHashMap<>();
    private static final Map<ColorStateList, ListHistory> listHistory = new WeakHashMap<>();

    private final Set<Drawable> visited = Collections.newSetFromMap(new IdentityHashMap<>());

    private record ListHistory(PaletteColors palette, int[] colors, int[] rendered, boolean foreground) {}

    public static Field cachedField(Class<?> type, String name) {
        if (type == null || name == null) return null;
        ConcurrentHashMap<String, Object> perClass = fieldCache.computeIfAbsent(type, k -> new ConcurrentHashMap<>());
        Object entry = perClass.get(name);
        if (entry == MISSING) return null;
        if (entry instanceof Field field) return field;
        Field found = findField(type, name);
        perClass.put(name, found != null ? found : MISSING);
        return found;
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    static Object getObjectField(Object target, String name) {
        if (target == null) return null;
        Field field = cachedField(target.getClass(), name);
        if (field == null) return null;
        try {
            return field.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Integer getIntField(Object target, String name) {
        if (target == null) return null;
        Field field = cachedField(target.getClass(), name);
        if (field == null) return null;
        try {
            return field.getInt(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method cachedOnStateChange(Class<?> type) {
        if (type == null) return null;
        Object entry = onStateChangeCache.get(type);
        if (entry == MISSING) return null;
        if (entry instanceof Method method) return method;
        Method found = null;
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            try {
                Method method = current.getDeclaredMethod("onStateChange", int[].class);
                method.setAccessible(true);
                found = method;
                break;
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable ignored) {
                break;
            }
        }
        onStateChangeCache.put(type, found != null ? found : MISSING);
        return found;
    }

    private static void invokeOnStateChange(Drawable drawable, int[] state) {
        Method method = cachedOnStateChange(drawable.getClass());
        if (method == null) return;
        try {
            method.invoke(drawable, (Object) state);
        } catch (Throwable ignored) {
        }
    }

    private static int mapped(Object owner, int current, PaletteColors old, PaletteColors next, boolean foreground) {
        PaletteColors.ColorHistory history = PaletteColors.ColorHistory.update(colorHistory.get(owner), current, old, next, foreground);
        colorHistory.put(owner, history);
        return history.rendered();
    }

    public boolean refresh(View view, PaletteColors old, PaletteColors next) {
        boolean changed = false;
        changed |= drawable(view.getBackground(), old, next, false);
        changed |= drawable(view.getForeground(), old, next, true);
        ColorStateList currentBgTint = view.getBackgroundTintList();
        ColorStateList backgroundTint = colors(currentBgTint, old, next, false);
        if (backgroundTint != currentBgTint) {
            view.setBackgroundTintList(backgroundTint);
            changed = true;
        }
        ColorStateList currentFgTint = view.getForegroundTintList();
        ColorStateList foregroundTint = colors(currentFgTint, old, next, true);
        if (foregroundTint != currentFgTint) {
            view.setForegroundTintList(foregroundTint);
            changed = true;
        }
        if (view instanceof TextView text) {
            ColorStateList currentText = text.getTextColors();
            ColorStateList color = colors(currentText, old, next, true);
            if (color != currentText) {
                text.setTextColor(color);
                changed = true;
            }
            ColorStateList currentHint = text.getHintTextColors();
            color = colors(currentHint, old, next, true);
            if (color != currentHint) {
                text.setHintTextColor(color);
                changed = true;
            }
            ColorStateList currentLink = text.getLinkTextColors();
            color = colors(currentLink, old, next, true);
            if (color != currentLink) {
                text.setLinkTextColor(color);
                changed = true;
            }
            ColorStateList currentCompound = text.getCompoundDrawableTintList();
            color = colors(currentCompound, old, next, true);
            if (color != currentCompound) {
                text.setCompoundDrawableTintList(color);
                changed = true;
            }
            for (Drawable icon : text.getCompoundDrawablesRelative()) {
                changed |= drawable(icon, old, next, true);
            }
        }
        if (view instanceof ImageView image) {
            changed |= refreshArtworkPlaceholder(image, old, next);
            changed |= drawable(image.getDrawable(), old, next, true);
            ColorStateList currentTint = image.getImageTintList();
            ColorStateList tint = colors(currentTint, old, next, true);
            if (tint != currentTint) {
                image.setImageTintList(tint);
                changed = true;
            }
            if (image.getColorFilter() instanceof PorterDuffColorFilter filter) {
                Integer colorObj = getIntField(filter, "mColor");
                Object modeObj = getObjectField(filter, "mMode");
                if (colorObj != null && modeObj instanceof PorterDuff.Mode mode) {
                    int color = colorObj;
                    PaletteColors.ColorHistory history = PaletteColors.ColorHistory.update(colorHistory.get(filter), color, old, next, true);
                    int mapped = history.rendered();
                    if (mapped != color) {
                        image.setColorFilter(mapped, mode);
                        changed = true;
                    }
                    if (image.getColorFilter() != null) colorHistory.put(image.getColorFilter(), history);
                }
            }
        }
        if (changed) {
            view.invalidate();
        }
        return changed;
    }

    static boolean matchesRendered(int[] rendered, int[] current) {
        if (rendered == null || current == null || rendered.length != current.length) return false;
        for (int i = 0; i < current.length; i++) {
            if (rendered[i] != current[i]) return false;
        }
        return true;
    }

    static int[] mapColorsIfChanged(int[] source, int[] current, PaletteColors sourcePalette, PaletteColors next, boolean foreground) {
        int[] mapped = null;
        for (int i = 0; i < current.length; i++) {
            int nextColor = sourcePalette.map(source[i], next, foreground);
            if (nextColor != current[i]) {
                if (mapped == null) {
                    mapped = new int[current.length];
                    System.arraycopy(current, 0, mapped, 0, i);
                }
                mapped[i] = nextColor;
            } else if (mapped != null) {
                mapped[i] = current[i];
            }
        }
        return mapped;
    }

    public ColorStateList colors(ColorStateList list, PaletteColors old, PaletteColors next, boolean foreground) {
        if (list == null) return null;
        Object rawColors = getObjectField(list, "mColors");
        if (!(rawColors instanceof int[] current)) return list;
        ListHistory history = listHistory.get(list);
        boolean freshHistory = history == null || history.foreground() != foreground || !matchesRendered(history.rendered(), current);
        PaletteColors sourcePalette = freshHistory ? old : history.palette();
        int[] sourceColors = freshHistory ? current : history.colors();
        int[] mapped = mapColorsIfChanged(sourceColors, current, sourcePalette, next, foreground);
        if (mapped == null) {
            if (freshHistory) {
                int[] snapshot = current.clone();
                listHistory.put(list, new ListHistory(old, snapshot, snapshot, foreground));
            }
            return list;
        }
        Object rawSpecs = getObjectField(list, "mStateSpecs");
        if (!(rawSpecs instanceof int[][] specs)) return list;
        ColorStateList result = new ColorStateList(specs, mapped);
        int[] sourceSnapshot = freshHistory ? current.clone() : history.colors();
        listHistory.put(result, new ListHistory(sourcePalette, sourceSnapshot, mapped, foreground));
        return result;
    }

    public boolean drawable(Drawable drawable, PaletteColors old, PaletteColors next, boolean foreground) {
        if (drawable == null || !visited.add(drawable)) return false;

        if (drawable instanceof BitmapDrawable || drawable instanceof AlbumArtworkGradient
                || drawable instanceof FrostedPlayerDrawable || drawable instanceof FrostedSurfaceDrawable) return false;
        boolean changed = false;
        if (!(drawable instanceof ColorDrawable) && !(drawable instanceof GradientDrawable)
                && !(drawable instanceof RippleDrawable)) {
            changed |= refreshStoredColors(drawable, old, next, foreground);
        }
        if (drawable instanceof ColorDrawable solid) {
            int current = solid.getColor();
            int mapped = mapped(solid, current, old, next, foreground);
            if (mapped != current) {
                solid.setColor(mapped);
                changed = true;
            }
        } else if (drawable instanceof GradientDrawable gradient) {
            int[] stops = gradient.getColors();
            if (stops != null && stops.length > 0) {
                int end = stops.length - 1;
                int mapped = mapped(gradient, stops[end], old, next, false);
                if (mapped != stops[end]) {
                    int[] updated = stops.clone();
                    updated[end] = mapped;
                    if (Build.VERSION.SDK_INT >= 29) {
                        Object state = getObjectField(gradient, "mGradientState");
                        Object posObj = state != null ? getObjectField(state, "mPositions") : null;
                        float[] positions = posObj instanceof float[] arr ? arr : null;
                        gradient.setColors(updated, positions);
                    } else {
                        gradient.setColors(updated);
                    }
                    changed = true;
                }
            } else {
                ColorStateList currentFill = gradient.getColor();
                ColorStateList fill = colors(currentFill, old, next, foreground);
                if (fill != currentFill) {
                    gradient.setColor(fill);
                    changed = true;
                }
            }
        }
        if (drawable instanceof RippleDrawable ripple) {
            Object state = getObjectField(ripple, "mState");
            Object colorObj = state != null ? getObjectField(state, "mColor") : null;
            if (colorObj instanceof ColorStateList currentRipple) {
                ColorStateList replacement = colors(currentRipple, old, next, true);
                if (replacement != currentRipple) {
                    ripple.setColor(replacement);
                    changed = true;
                }
            }
        }
        if (drawable instanceof LayerDrawable layers) {
            for (int i = 0; i < layers.getNumberOfLayers(); i++) {
                changed |= drawable(layers.getDrawable(i), old, next, foreground);
            }
        } else if (drawable instanceof StateListDrawable states && Build.VERSION.SDK_INT >= 29) {
            for (int i = 0; i < states.getStateCount(); i++) {
                changed |= drawable(states.getStateDrawable(i), old, next, foreground);
            }
        } else if (drawable.getCurrent() != drawable) {
            changed |= drawable(drawable.getCurrent(), old, next, foreground);
        }
        return changed;
    }

    private boolean refreshArtworkPlaceholder(ImageView image, PaletteColors old, PaletteColors next) {
        String name = image.getClass().getName();
        if (!name.equals("com.spotify.encoreconsumermobile.elements.artwork.ArtworkView")
                && !name.equals("com.spotify.creativeworkplatform.encore.elements.ArtworkView")) return false;

        List<Field> fields = artworkDrawableFields.computeIfAbsent(image.getClass(), key -> {
            List<Field> found = new ArrayList<>();
            for (Field field : key.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || !Drawable.class.isAssignableFrom(field.getType())) continue;
                field.setAccessible(true);
                found.add(field);
            }
            return found;
        });
        boolean changed = false;
        for (Field field : fields) {
            try {
                changed |= drawable((Drawable) field.get(image), old, next, false);
            } catch (IllegalAccessException exception) {
                throw new IllegalStateException(exception);
            }
        }
        return changed;
    }

    private boolean refreshStoredColors(Drawable drawable, PaletteColors old, PaletteColors next, boolean foreground) {
        Drawable.ConstantState state = drawable.getConstantState();
        boolean stateChanged = hasChangedColors(state, old, next, foreground);
        boolean directChanged = hasChangedColors(drawable, old, next, true);
        if (!stateChanged && !directChanged) return false;
        drawable.mutate();
        if (stateChanged) replaceStoredColors(drawable.getConstantState(), old, next, foreground);
        if (directChanged) replaceStoredColors(drawable, old, next, true);
        invokeOnStateChange(drawable, drawable.getState());
        if (stateChanged) invokeOnStateChange(drawable, drawable.getState());
        drawable.invalidateSelf();
        return true;
    }

    private boolean hasChangedColors(Object owner, PaletteColors old, PaletteColors next, boolean foreground) {
        if (owner == null) return false;
        for (Field field : storedColorFields(owner.getClass())) {
            try {
                ColorStateList value = (ColorStateList) field.get(owner);
                if (colors(value, old, next, foreground) != value) return true;
            } catch (IllegalAccessException exception) {
                throw new IllegalStateException(exception);
            }
        }
        return false;
    }

    private void replaceStoredColors(Object owner, PaletteColors old, PaletteColors next, boolean foreground) {
        if (owner == null) return;
        for (Field field : storedColorFields(owner.getClass())) {
            try {
                ColorStateList value = (ColorStateList) field.get(owner);
                ColorStateList replacement = colors(value, old, next, foreground);
                if (replacement != value) field.set(owner, replacement);
            } catch (IllegalAccessException exception) {
                throw new IllegalStateException(exception);
            }
        }
    }

    private static List<Field> storedColorFields(Class<?> type) {
        return colorFields.computeIfAbsent(type, key -> {
            List<Field> result = new ArrayList<>();
            for (Class<?> current = key; current != null && current != Object.class; current = current.getSuperclass()) {
                for (Field field : current.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.getType() != ColorStateList.class) continue;
                    field.setAccessible(true);
                    result.add(field);
                }
            }
            return result;
        });
    }
}
