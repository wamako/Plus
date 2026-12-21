package com.lenerd46.spotifyplus.features;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Map;

public final class LayoutPreferences {
    public static final String STORE = "SpotifyPlusLayout";

    private LayoutPreferences() {}

    private static SharedPreferences store(Context context) {
        return context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
    }

    public static LayoutProfiles.Profile load(Context context) {
        return LayoutProfiles.read(store(context).getAll());
    }

    public static synchronized boolean save(Context context, LayoutProfiles.Profile profile) {
        SharedPreferences preferences = store(context);
        if (!LayoutProfiles.supported(preferences.getAll())) return false;
        Map<String, Object> values = LayoutProfiles.write(profile);
        return preferences.edit()
                .putInt("schema_version", (Integer) values.get("schema_version"))
                .putString("density", (String) values.get("density"))
                .putString("width", (String) values.get("width")).commit();
    }

    public static boolean editable(Context context) {
        return LayoutProfiles.supported(store(context).getAll());
    }
}
