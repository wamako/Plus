package com.lenerd.spotifyplus.module.scripting;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class NativeEventDispatcherTest {
    @Test
    public void buffersEventsUntilJniLibraryIsReady() {
        List<String> delivered = new ArrayList<>();
        boolean[] nativeReady = { false };
        NativeEventDispatcher dispatcher = new NativeEventDispatcher(
            Runnable::run,
            (name, payload) -> {
                if (!nativeReady[0]) throw new UnsatisfiedLinkError("JNI bridge not loaded");
                delivered.add(name + ":" + payload);
            }
        );

        dispatcher.send("event.updateToken", "first");
        dispatcher.send("spotify.event", "second");
        assertTrue(delivered.isEmpty());

        // Once ready, queued events must arrive in order and no early JNI call may escape.
        nativeReady[0] = true;
        dispatcher.markNativeReady();
        assertEquals(List.of("event.updateToken:first", "spotify.event:second"), delivered);
    }

    @Test
    public void doesNotReplayExpiredVisibilityQueries() {
        List<String> delivered = new ArrayList<>();
        NativeEventDispatcher dispatcher = new NativeEventDispatcher(
            Runnable::run,
            (name, payload) -> delivered.add(name + ":" + payload)
        );

        dispatcher.send("menu.visibility", "expired");
        dispatcher.markNativeReady();

        assertTrue(delivered.isEmpty());
    }
}
