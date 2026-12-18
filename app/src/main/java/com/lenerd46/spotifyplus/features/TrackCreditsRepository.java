package com.lenerd46.spotifyplus.features;

import com.lenerd46.spotifyplus.References;
import okhttp3.OkHttpClient;

import java.lang.reflect.Field;

/**
 * Process-wide singleton repository sharing one bounded credits cache, OkHttp pool, and
 * rate-limit cooldown between Item 25 ({@link TrackCreditsSheet}) and Item 26
 * ({@code NativeCreditsBridge}).
 */
public final class TrackCreditsRepository {
    public static final int SHARED_CACHE_CAPACITY = 512;

    private static final TrackCredits.CreditsCache CACHE =
            new TrackCredits.CreditsCache(SHARED_CACHE_CAPACITY);
    private static final TrackCreditsClient CLIENT = new TrackCreditsClient(
            new OkHttpClient(),
            TrackCreditsRepository::captureCredentials,
            CACHE
    );

    private TrackCreditsRepository() {}

    public static TrackCreditsClient client() {
        return CLIENT;
    }

    public static TrackCredits.CreditsCache cache() {
        return CACHE;
    }

    static TrackCreditsClient.Credentials captureCredentials() {
        String access = pickValidToken(References.accessToken, readUtilsString("token"));
        String client = pickValidToken(References.clientToken, readUtilsString("clientToken"));
        return new TrackCreditsClient.Credentials(access, client);
    }

    private static String pickValidToken(String primary, String fallback) {
        if (TrackCreditsClient.Credentials.isValidHeaderToken(primary)) {
            return primary;
        }
        if (TrackCreditsClient.Credentials.isValidHeaderToken(fallback)) {
            return fallback;
        }
        return "";
    }

    private static String readUtilsString(String fieldName) {
        try {
            Class<?> utilsClass = Class.forName("com.lenerd.spotifyplus.module.Utils");
            Field field = utilsClass.getField(fieldName);
            Object value = field.get(null);
            return value instanceof String ? (String) value : "";
        } catch (Throwable ignored) {
            return "";
        }
    }
}
