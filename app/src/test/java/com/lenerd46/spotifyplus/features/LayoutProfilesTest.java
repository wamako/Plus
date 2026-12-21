package com.lenerd46.spotifyplus.features;

import org.junit.Test;
import java.util.Map;
import static org.junit.Assert.*;
import static com.lenerd46.spotifyplus.features.LayoutProfiles.*;

public class LayoutProfilesTest {
    @Test public void defaultsInvalidAndFutureValues() {
        assertEquals(DEFAULT, read(Map.of()));
        assertEquals(DEFAULT, read(Map.of("density", 2, "width", "invalid")));
        assertEquals(new Profile(Density.COMPACT, Width.ADAPTIVE), read(Map.of("density", "compact")));
        assertFalse(supported(Map.of("schema_version", 2)));
        assertEquals(DEFAULT, read(Map.of("schema_version", 2, "density", "spacious")));
    }

    @Test public void serializationOwnsOnlyLayoutKeys() {
        Profile profile = new Profile(Density.SPACIOUS, Width.FULL);
        assertEquals(profile, read(write(profile)));
        assertEquals(Map.of("schema_version", 1, "density", "spacious", "width", "full"), write(profile));
    }

    @Test public void measuredWidthsAndTouchTargets() {
        assertEquals(390, resolve(DEFAULT, 390, 1).widthDp());
        assertEquals(600, resolve(DEFAULT, 800, 1).widthDp());
        assertEquals(720, resolve(DEFAULT, 1000, 1).widthDp());
        assertEquals(599, resolve(DEFAULT, 599, 1).widthDp());
        assertEquals(600, resolve(DEFAULT, 839, 1).widthDp());
        assertEquals(720, resolve(DEFAULT, 840, 1).widthDp());
        assertEquals(1000, resolve(new Profile(Density.COMPACT, Width.FULL), 1000, 1).widthDp());
        for (Density density : Density.values()) {
            Resolved result = resolve(new Profile(density, Width.ADAPTIVE), 320, 2);
            assertTrue(result.targetDp() >= MIN_TOUCH_DP);
            assertTrue(result.largeText());
        }
        assertEquals(800, resolve(DEFAULT, 800, 1.3f).widthDp());
        assertEquals(1000, resolve(DEFAULT, 1000, 2).widthDp());
        assertFalse(sideBySide(1000, 1.5f));
        assertTrue(sideBySide(800, 1f));
        assertFalse(densityCards(320, 1f));
    }

    @Test public void draftPreservedAcrossResolutionAndResetIsTransactional() {
        Draft draft = new Draft(DEFAULT);
        draft.density(Density.SPACIOUS);
        draft.width(Width.FULL);
        Profile edited = draft.current();
        for (int width : new int[]{390, 800, 320, 1000}) resolve(draft.current(), width, 1.5f);
        assertEquals(edited, draft.current());
        assertTrue(draft.dirty());
        draft.applied();
        assertFalse(draft.dirty());
        draft.reset();
        assertEquals(DEFAULT, draft.current());
        draft.discard();
        assertEquals(edited, draft.current());
        assertFalse(draft.dirty());
    }
}
