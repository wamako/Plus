package com.lenerd46.spotifyplus.features;

import com.lenerd46.spotifyplus.theme.ThemeContrast;
import org.junit.Test;
import static org.junit.Assert.*;

public class CapsuleStyleTest {
    @Test public void travelIsBoundedAndReversibleForUnequalTabs() {
        for (float end : new float[]{-300,-3,0,10,250}) {
            for (int i=0; i<=100; i++) {
                float t = i/100f;
                float left = CapsuleStyle.edge(0,end,t,24,false);
                float right = CapsuleStyle.edge(80,end+60,t,24,true);
                assertTrue(left>=Math.min(0,end) && left<=Math.max(0,end));
                assertTrue(right>=Math.min(80,end+60) && right<=Math.max(80,end+60));
                assertTrue(right-left>=60);
                assertEquals(left,CapsuleStyle.edge(end,0,1-t,24,false),.001);
                assertEquals(right,CapsuleStyle.edge(end+60,80,1-t,24,true),.001);
                // A rapid re-selection starts from the exact visible shape.
                assertEquals(left,CapsuleStyle.edge(left,23,0,24,false),0);
                assertEquals(right,CapsuleStyle.edge(right,98,0,24,true),0);
            }
        }
        assertEquals(92,CapsuleStyle.edge(80,280,.5f,24,true)-CapsuleStyle.edge(0,200,.5f,24,false),0);
    }

    @Test public void fillPreservesThemeAndBudgetsForSheen() {
        for (int accent : new int[]{0xff000000,0xffffffff,0xff01ff00,0xffff0088,0xffaa77ff}) {
            for (boolean high : new boolean[]{false,true}) {
                int sheen = high ? 0 : 0x12ffffff;
                int fill = CapsuleStyle.fill(accent,sheen,high);
                assertTrue(ThemeContrast.ratio(0xffffffff,ThemeContrast.over(sheen,fill)) >= (high ? 7 : 4.5));
            }
        }
        assertNotEquals(CapsuleStyle.fill(0xff0000ff,0,false),CapsuleStyle.fill(0xffff0000,0,false));
    }

    @Test public void playerActionsAreNotNavigation() {
        for (String id : new String[]{"navigation_bar","bottom_navigation_container","bottom_nav","tab_bar","bottom_bar"}) {
            assertTrue(GlassTargets.navigation(id));
            assertEquals("player",GlassTargets.category("",id,false));
        }
        assertFalse(GlassTargets.navigation("now_playing_bar"));
        assertFalse(GlassTargets.navigation("mini_player"));
    }
}
