package com.lenerd46.spotifyplus.theme;

import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.lenerd46.spotifyplus.theme.BackdropBlur.Profile.*;

public class ProgressiveBlurTest {
    @Test public void largeSheetsAreBoundedButHeadersAndPlayerKeepTheirResolution() {
        assertEquals(1,HEADER.captureScale(180,40,3),0);
        assertEquals(1,UNIFORM.captureScale(240,240,3),0);
        for (int passes=1;passes<=3;passes++) {
            double scale=SHEET.captureScale(180,240,passes);
            assertTrue((int)(180*scale)*(int)(240*scale)*passes<=36000);
        }
    }

    @Test public void frostReversesAcrossHeadersAndSheets() {
        int width=25, height=41;
        int[] header=new int[width*height], scratch=new int[header.length];
        Arrays.fill(header,0xff000000);
        for (int y=0;y<height;y++) header[y*width+12]=0xffffffff;
        int[] sheet=header.clone();
        BackdropBlur.apply(header,scratch,width,height,4,HEADER);
        BackdropBlur.apply(sheet,scratch,width,height,4,SHEET);
        int previous=0, steps=0;
        for (int y=0;y<height;y++) {
            int center=header[y*width+12];
            assertEquals(center,sheet[(height-1-y)*width+12]);
            int bright=center & 255;
            assertTrue(bright>=previous && bright<255);
            if (bright>previous) steps++;
            previous=bright;
        }
        assertTrue("Expected a smooth change, not just integer radii",steps>12);
    }

    @Test public void packedChannelsDoNotBleedAcrossFractionalKernels() {
        int[] source=new java.util.Random(8).ints(23*14).toArray();
        int[] scratch=new int[source.length];
        for (var profile : new BackdropBlur.Profile[]{HEADER,SHEET}) {
            for (int radius=1;radius<=5;radius++) {
                int[] full=source.clone();
                BackdropBlur.apply(full,scratch,23,14,radius,profile);
                for (int shift : new int[]{0,8,16,24}) {
                    int[] channel=source.clone();
                    for (int i=0;i<channel.length;i++) channel[i]=(channel[i]>>>shift)&255;
                    BackdropBlur.apply(channel,scratch,23,14,radius,profile);
                    for (int i=0;i<channel.length;i++) assertEquals((full[i]>>>shift)&255,channel[i]);
                }
            }
        }
    }

    @Test public void uniformPathStaysIdenticalAndScratchDoesNotBleed() {
        int[] src={0xff00ff00,0xff334477,0xffffff00,0xffff00ff,0xff331122,0xffcc0033};
        int[] actual=src.clone(), scratch=new int[6];
        BackdropBlur.apply(src,scratch,3,2,2);
        BackdropBlur.apply(actual,scratch,3,2,2,UNIFORM);
        assertArrayEquals(src,actual);
        for (var profile : BackdropBlur.Profile.values()) {
            for (int w : new int[]{1,2,6}) {
                Arrays.fill(actual,0x892f4511);
                BackdropBlur.apply(actual,scratch,w,6/w,4,profile);
                for(int color : actual) assertEquals(0x892f4511,color);
            }
        }
    }

    @Test public void cardsReserveContrastForActualSheen() {
        var config=com.lenerd46.spotifyplus.features.AppearanceProfiles.resolve(
                java.util.Map.of("enabled",true),
                com.lenerd46.spotifyplus.features.AppearanceProfiles.SystemAccessibilityState.DEFAULT);
        var card=GlassThemeTint.resolveCard(config,true,0xffffffff,0xffffffff,0xffffffff);
        assertTrue(ThemeContrast.ratio(0xffffffff,card.compositedOver(0xffffffff))>=4.5);
    }
}
