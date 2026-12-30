package com.lenerd46.spotifyplus.features;

import android.content.Context;
import android.graphics.*;
import android.os.Build;
import android.view.Gravity;
import android.widget.TextView;
import com.lenerd46.spotifyplus.hooks.ThemeHook;
import com.lenerd46.spotifyplus.theme.BackdropBlur;
import com.lenerd46.spotifyplus.theme.GlassThemeTint;
import com.lenerd46.spotifyplus.theme.PlayerGlassTint;
import com.lenerd46.spotifyplus.theme.ThemeContrast;

/** Local palette sample. Never captures the editor or reads the user's media. */
final class GlassPreview extends TextView {
    private static final int W=96, H=24;
    private final int[] pixels=new int[W*H], scratch=new int[W*H];
    private final Bitmap backdrop=Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888);
    private final Rect bounds=new Rect();
    private final RectF pill=new RectF();
    private final Path clip=new Path();
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final float dp;
    private AppearanceProfiles.ResolvedAppearanceConfig config;
    private int generation, strength=-1;
    private GlassLens lens;
    private PlayerGlassTint colors;
    private LinearGradient sheen, rim, playerGradient;
    private boolean glass, blur;

    GlassPreview(Context context) {
        super(context);
        dp=getResources().getDisplayMetrics().density;
        setTextColor(Color.WHITE);
        setTextSize(14);
        setGravity(Gravity.CENTER);
        setMinHeight(Math.round(64*dp));
        setPadding(Math.round(24*dp),Math.round(6*dp),Math.round(24*dp),Math.round(6*dp));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    void update(AppearanceProfiles.ResolvedAppearanceConfig next) {
        int gen=ThemeHook.paletteGeneration();
        if (next.equals(config) && gen==generation) return;
        config=next;
        generation=gen;
        glass=config.wantsGlass("player",false);
        blur=glass && config.captureEnabled();
        boolean themed=ThemeHook.isCustomThemeActive();
        int base=ThemeHook.activeGlassSurface(), hi=ThemeHook.activeGlassHighlight();
        int accent=ThemeHook.activeGlassAccent();
        int a=themed ? accent : 0xffbf91ff, b=themed ? hi : 0xff49cca8;
        // High and low contrast shapes let the user judge diffusion and edge bending.
        for (int y=0; y<H; y++) for (int x=0; x<W; x++) {
            // Mix broad bands and fine detail so blur remains visible on a small preview.
            int stripe=(x+y/2)/12;
            if (x<23 || x>=W-23) stripe=(x+y/2)/4;
            pixels[y*W+x]=switch (stripe%4) {
                case 0 -> a | 0xff000000;
                case 1 -> 0xff171820;
                case 2 -> ThemeContrast.blend(b|0xff000000,Color.WHITE,.35f);
                default -> 0xff383240;
            };
        }
        if (blur) {
            for (int i=0;i<config.blurPasses();i++) BackdropBlur.apply(pixels,scratch,W,H,config.radius());
            backdrop.setPixels(pixels,0,W,0,0,W,H);
        }
        if (config.classic()) {
            var flat=GlassThemeTint.resolve(config,themed,base,hi,accent,
                    blur ? GlassBackdrop.brightestBackdrop(backdrop) : 0xff202020);
            int alpha=flat.scrimAlpha();
            if (blur) alpha=config.playerScrim(alpha);
            colors=new PlayerGlassTint(flat,(alpha<<24)|(flat.baseColor()&0xffffff),0);
        } else colors=PlayerGlassTint.resolve(config,themed,base,hi,accent);
        String detail=!config.glassEnabled() ? "Glass disabled" : !config.player() ? "Player glass disabled"
                : config.reducedTransparency() ? "Opaque surfaces" : config.powerSave() ? "Battery Saver · Flat glass" : !blur ? "Flat glass"
                : "Blur radius "+config.radius()+" · "+config.captureIntervalMs()+" ms";
        setText(config.style().label+"\n"+detail);
        setContentDescription("Mini-player preview, "+config.style().label+", "+detail);
        geometry();
        invalidate();
    }

    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH) {
        super.onSizeChanged(w,h,oldW,oldH);
        geometry();
    }

    private void geometry() {
        if (colors==null || getWidth()==0 || getHeight()==0) return;
        bounds.set(0,0,getWidth(),getHeight());
        pill.set(bounds);
        pill.inset(dp,dp);
        clip.reset();
        clip.addRoundRect(pill,pill.height()/2,pill.height()/2,Path.Direction.CW);
        playerGradient=PlayerGlass.gradient(colors,pill.left,pill.right);
        sheen=new LinearGradient(0,0,getWidth(),getHeight(),colors.fallback().sheenColors(),null,Shader.TileMode.CLAMP);
        rim=new LinearGradient(0,0,getWidth(),getHeight(),colors.fallback().strokeColors(),null,Shader.TileMode.CLAMP);
    }

    private boolean drawLens(Canvas canvas) {
        if (Build.VERSION.SDK_INT<33 || !config.lensEnabled(Build.VERSION.SDK_INT)
                || !canvas.isHardwareAccelerated()) {
            if (lens!=null) {
                lens.release();
                lens=null;
                strength=-1;
            }
            return false;
        }
        int intensity=config.lensIntensity();
        try {
            if (lens==null) {
                lens=new GlassLens(intensity);
                strength=intensity;
            } else if (strength!=intensity) {
                strength=intensity;
                lens.setIntensity(intensity);
            }
            return lens.preview(canvas,this,backdrop,bounds,paint);
        } catch (RuntimeException | LinkageError | OutOfMemoryError unavailable) {
            if (lens!=null) {
                lens.release();
                lens=null;
            }
            strength=-1;
            return false;
        }
    }

    @Override protected void onDetachedFromWindow() {
        if (lens!=null) {
            lens.release();
            lens=null;
        }
        strength=-1;
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (colors!=null && sheen!=null) {
            int save=canvas.save();
            canvas.clipPath(clip);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(null);
            paint.setColor(Color.WHITE);
            canvas.drawColor(0xff171820);
            if (glass) {
                if (blur) {
                    if (!drawLens(canvas)) canvas.drawBitmap(backdrop,null,bounds,paint);
                    PlayerGlass.draw(canvas,colors,255,paint,playerGradient);
                } else canvas.drawColor(colors.tint());
                paint.setShader(sheen);
                canvas.drawPath(clip,paint);
            }
            canvas.restoreToCount(save);
            if (glass) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(config.highContrast()?2*dp:dp);
                paint.setShader(rim);
                canvas.drawPath(clip,paint);
            }
        }
        super.onDraw(canvas);
    }
}
