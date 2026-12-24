package com.lenerd46.spotifyplus.theme;

import org.junit.Test;

import java.lang.reflect.Field;

import static org.junit.Assert.*;

public class NativePaletteRefreshTest {

    @SuppressWarnings("unused")
    private static class BaseSample {
        private int inheritedColor = 0xFF112233;
    }

    @SuppressWarnings("unused")
    private static class SubSample extends BaseSample {
        private Object label = "ok";
    }

    @Test
    public void cachedFieldReturnsSameHandleAndResolvesSuperclassFields() {
        Field first = NativePaletteRefresh.cachedField(SubSample.class, "label");
        Field second = NativePaletteRefresh.cachedField(SubSample.class, "label");
        assertNotNull(first);
        assertSame(first, second);

        Field inherited1 = NativePaletteRefresh.cachedField(SubSample.class, "inheritedColor");
        Field inherited2 = NativePaletteRefresh.cachedField(SubSample.class, "inheritedColor");
        assertNotNull(inherited1);
        assertSame(inherited1, inherited2);

        SubSample sample = new SubSample();
        assertEquals("ok", NativePaletteRefresh.getObjectField(sample, "label"));
        assertEquals(Integer.valueOf(0xFF112233), NativePaletteRefresh.getIntField(sample, "inheritedColor"));
    }

    @Test
    public void missingFieldIsNegativelyCachedAndReturnsNullSafely() {
        assertNull(NativePaletteRefresh.cachedField(SubSample.class, "doesNotExistOnSdk37"));
        assertNull(NativePaletteRefresh.cachedField(SubSample.class, "doesNotExistOnSdk37"));

        SubSample sample = new SubSample();
        assertNull(NativePaletteRefresh.getObjectField(sample, "doesNotExistOnSdk37"));
        assertNull(NativePaletteRefresh.getIntField(sample, "doesNotExistOnSdk37"));
    }

    @Test
    public void mapColorsIfChangedReturnsNullWhenPaletteIsUnchanged() {
        int[] bgs = {0xFF121212, 0xFF1F1F1F, 0x1AFFFFFF, 0xFF1F1F1F, 0xFF000000, 0xFF2A2A2A,
                0xFF191919, 0x24FFFFFF, 0x36FFFFFF, 0xFF1ED760, 0xFF3BE477, 0xFF1ABC54, 0xFF292929};
        int[] fgs = {0xFFFFFFFF, 0xFFB3B3B3, 0xFF1ED760, 0xFF000000, 0xFFFFFFFF, 0xFF539DF5, 0xFFED2C3F, 0xFFFFA42B, 0xFF1ED760};
        PaletteColors palette = new PaletteColors(bgs, fgs);

        int[] current = {0xFFFFFFFF, 0xFFB3B3B3, 0xFF1ED760};
        assertNull(NativePaletteRefresh.mapColorsIfChanged(current, current, palette, palette, true));
        assertTrue(NativePaletteRefresh.matchesRendered(current, new int[]{0xFFFFFFFF, 0xFFB3B3B3, 0xFF1ED760}));
        assertFalse(NativePaletteRefresh.matchesRendered(current, new int[]{0xFFFFFFFF, 0xFF000000, 0xFF1ED760}));
    }

    @Test
    public void mapColorsIfChangedAllocatesAndRemapsWhenColorsChange() {
        int[] bgs = {0xFF121212, 0xFF1F1F1F, 0x1AFFFFFF, 0xFF1F1F1F, 0xFF000000, 0xFF2A2A2A,
                0xFF191919, 0x24FFFFFF, 0x36FFFFFF, 0xFF1ED760, 0xFF3BE477, 0xFF1ABC54, 0xFF292929};
        int[] fgsOld = {0xFFFFFFFF, 0xFFB3B3B3, 0xFF1ED760, 0xFF000000, 0xFFFFFFFF, 0xFF539DF5, 0xFFED2C3F, 0xFFFFA42B, 0xFF1ED760};
        int[] fgsNew = {0xFFFFFFFF, 0xFFD0D8E8, 0xFF66B2FF, 0xFF000000, 0xFFFFFFFF, 0xFF539DF5, 0xFFED2C3F, 0xFFFFA42B, 0xFF66B2FF};
        PaletteColors oldPalette = new PaletteColors(bgs, fgsOld);
        PaletteColors newPalette = new PaletteColors(bgs, fgsNew);

        int[] current = {0xFFFFFFFF, 0xFF1ED760};
        int[] mapped = NativePaletteRefresh.mapColorsIfChanged(current, current, oldPalette, newPalette, true);
        assertNotNull(mapped);
        assertEquals(0xFFFFFFFF, mapped[0]);
        assertEquals(0xFF66B2FF, mapped[1]);
        // Original array must remain unmodified.
        assertEquals(0xFF1ED760, current[1]);
    }
}
