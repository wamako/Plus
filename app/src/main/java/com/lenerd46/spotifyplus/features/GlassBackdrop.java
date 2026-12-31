package com.lenerd46.spotifyplus.features;

import android.graphics.*;
import com.lenerd46.spotifyplus.theme.BackdropBlur;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import java.util.Collections;
import com.lenerd46.spotifyplus.theme.ThemeContrast;

/** Software backdrop capture with the whole foreground subtree excluded. */
public final class GlassBackdrop {
    private static boolean capturing;
    private static final int[] ROOT_LOC = new int[2];
    private static final int[] TARGET_LOC = new int[2];
    private static int[] blurBufA = new int[0];
    private static int[] blurBufB = new int[0];
    private GlassBackdrop() {}
    public static boolean isCapturing(){return capturing;}
    static void recordContent(View content, Canvas canvas) {
        if (capturing) throw new IllegalStateException("Nested glass recording");
        capturing = true;
        try { content.draw(canvas); } finally { capturing = false; }
    }
    public static Bitmap capture(View view) {
        return capture(view, AppearanceProfiles.resolve(Collections.emptyMap(),
                AppearanceProfiles.SystemAccessibilityState.DEFAULT), null, 3, 3, BackdropBlur.Profile.UNIFORM);
    }

    public static Bitmap capture(View view, AppearanceProfiles.ResolvedAppearanceConfig config, Bitmap reuse) {
        return capture(view, config, reuse, config.blurPasses(), config.radius(), BackdropBlur.Profile.UNIFORM);
    }

    static Bitmap capture(View view, AppearanceProfiles.ResolvedAppearanceConfig config, Bitmap reuse,
                          BackdropBlur.Profile profile) {
        return capture(view, config, reuse, config.blurPasses(), config.radius(), profile);
    }

    private static Bitmap capture(View view, AppearanceProfiles.ResolvedAppearanceConfig config, Bitmap reuse,
                                  int passes, int radius, BackdropBlur.Profile profile) {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Capture must run on main");
        if (!config.captureEnabled() || capturing || view == view.getRootView()
                || view.getWidth() < 1 || view.getHeight() < 1) return null;
        AppearanceDiagnostics.Work.GLASS_CAPTURE.record();
        int visibility = view.getVisibility();
        Bitmap image = null;
        capturing = true;
        try {
            float divisor = Math.max(config.divisor(), Math.max(view.getWidth(), view.getHeight()) / (float) config.maxEdge());
            int width = Math.max(1, Math.min(config.maxEdge(), (int)Math.ceil(view.getWidth() / divisor)));
            int height = Math.max(1, Math.min(config.maxEdge(), (int)Math.ceil(view.getHeight() / divisor)));
            double scale = profile.captureScale(width,height,passes);
            width = Math.max(2,(int)(width*scale));
            height = Math.max(2,(int)(height*scale));
            image = reuse != null && !reuse.isRecycled() && reuse.isMutable() && reuse.getWidth() == width && reuse.getHeight() == height
                    ? reuse : Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            image.eraseColor(Color.TRANSPARENT);
            Canvas canvas = new Canvas(image);
            view.getRootView().getLocationOnScreen(ROOT_LOC);
            view.getLocationOnScreen(TARGET_LOC);
            canvas.scale(width / (float)view.getWidth(), height / (float)view.getHeight());
            canvas.translate(ROOT_LOC[0] - TARGET_LOC[0], ROOT_LOC[1] - TARGET_LOC[1]);
            view.setVisibility(View.INVISIBLE);
            int checkpoint=canvas.save();
            try {
                view.getRootView().draw(canvas);
            } catch (RuntimeException failure) {
                if(failure.getMessage()==null || !failure.getMessage().toLowerCase(java.util.Locale.ROOT).contains("hardware bitmap"))
                    throw failure;
                // A hardware bitmap in the host tree cannot be drawn on a software Canvas.
                // Recover by drawing the visible tree, isolating only incompatible nodes.
                canvas.restoreToCount(checkpoint);
                image.eraseColor(Color.TRANSPARENT);
                drawCompatible(view.getRootView(),canvas);
                checkpoint=canvas.save();
            } finally {
                canvas.restoreToCount(checkpoint);
            }
            blur(image, passes, radius, profile);
            return image;
        } catch (Throwable error) {
            android.util.Log.w("SpotifyPlusAppearance","Backdrop capture failed: "+error.getClass().getSimpleName());
            if (image != null && image != reuse) image.recycle();
            return null;
        } finally {
            try { view.setVisibility(visibility); }
            finally { capturing = false; }
        }
    }

    private static void drawCompatible(View view,Canvas canvas) {
        if(view.getVisibility()!=View.VISIBLE || view.getAlpha()==0f) return;
        int checkpoint=canvas.save();
        try {
            if(!(view instanceof ViewGroup group)) {
                try { view.draw(canvas); } catch(RuntimeException ignored) {}
                return;
            }
            if(view.getBackground()!=null) {
                try { view.getBackground().draw(canvas); } catch(RuntimeException ignored) {}
            }
            for(int i=0;i<group.getChildCount();i++) {
                View child=group.getChildAt(i);
                int childState=canvas.save();
                try {
                    canvas.translate(child.getLeft()-group.getScrollX(),child.getTop()-group.getScrollY());
                    canvas.concat(child.getMatrix());
                    canvas.clipRect(0,0,child.getWidth(),child.getHeight());
                    drawCompatible(child,canvas);
                } finally { canvas.restoreToCount(childState); }
            }
        } finally { canvas.restoreToCount(checkpoint); }
    }

    /** Channel-wise bound on the transformed captured image, including transparent pixels. */
    public static int brightestBackdrop(Bitmap bitmap) {
        int width=bitmap.getWidth(),height=bitmap.getHeight();
        int[] pixels=blurBufA.length>=width*height?blurBufA:new int[width*height];
        bitmap.getPixels(pixels,0,width,0,0,width,height);
        int red=0,green=0,blue=0;
        for (int i=0;i<width*height;i++) {
            int color=ThemeContrast.over(pixels[i],0xff121212);
            red=Math.max(red,(color>>>16)&255);
            green=Math.max(green,(color>>>8)&255);
            blue=Math.max(blue,color&255);
        }
        return 0xff000000|(red<<16)|(green<<8)|blue;
    }

    public static void trimBuffers() {
        blurBufA = new int[0];
        blurBufB = new int[0];
    }

    private static void blur(Bitmap image, int passes, int radius, BackdropBlur.Profile profile) {
        int w = image.getWidth(), h = image.getHeight(), size = w * h;
        if (blurBufA.length < size || blurBufB.length < size) {
            int[] first=new int[size],second=new int[size];
            blurBufA=first;blurBufB=second;
        }
        image.getPixels(blurBufA, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < passes; pass++) {
            BackdropBlur.apply(blurBufA, blurBufB, w, h, radius, profile);
        }
        image.setPixels(blurBufA, 0, w, 0, 0, w, h);
    }
    private static int averageHorizontal(int[] pixels,int row,int w,int x) {
        int a=0,r=0,g=0,b=0,maxX=w-1;
        for(int d=-3;d<=3;d++) {
            int cx=x+d;
            if(cx<0)cx=0;else if(cx>maxX)cx=maxX;
            int p=pixels[row+cx];
            a+=(p>>>24);r+=(p>>16)&0xFF;g+=(p>>8)&0xFF;b+=p&0xFF;
        }
        return ((a/7)<<24)|((r/7)<<16)|((g/7)<<8)|(b/7);
    }
    private static int averageVertical(int[] pixels,int w,int h,int x,int y) {
        int a=0,r=0,g=0,b=0,maxY=h-1;
        for(int d=-3;d<=3;d++) {
            int cy=y+d;
            if(cy<0)cy=0;else if(cy>maxY)cy=maxY;
            int p=pixels[cy*w+x];
            a+=(p>>>24);r+=(p>>16)&0xFF;g+=(p>>8)&0xFF;b+=p&0xFF;
        }
        return ((a/7)<<24)|((r/7)<<16)|((g/7)<<8)|(b/7);
    }
}
