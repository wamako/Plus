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
    private static final int W=192, H=48;
    private final int[] pixels=new int[W*H], scratch=new int[W*H];
    private final Bitmap backdrop=Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888);
    private final Rect bounds=new Rect();
    private final RectF pill=new RectF();
    private final Path clip=new Path();
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private float density = 1f;
    private float strokeWidth = 1f;
    private float insetPx = 0.5f;
    private float cornerRadius;
    private AppearanceProfiles.ResolvedAppearanceConfig config;
    private int generation, strength=-1;
    private GlassLens lens;
    private PlayerGlassTint colors;
    private LinearGradient sheen, rim, playerGradient;
    private boolean glass, blur;

    GlassPreview(Context context) {
        super(context);
        density=Math.max(1f,getResources().getDisplayMetrics().density);
        setTextColor(Color.WHITE);
        setTextSize(14);
        setGravity(Gravity.CENTER);
        setMinHeight(Math.round(64*density));
        setPadding(Math.round(24*density),Math.round(6*density),Math.round(24*density),Math.round(6*density));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    void update(AppearanceProfiles.ResolvedAppearanceConfig next) {
        int gen=ThemeHook.paletteGeneration();
        float currentDensity=Math.max(1f,getResources().getDisplayMetrics().density);
        if (next.equals(config) && gen==generation && currentDensity==density) return;
        config=next;
        generation=gen;
        density=currentDensity;
        glass=config.wantsGlass("player",false);
        blur=glass && config.captureEnabled();
        boolean themed=ThemeHook.isCustomThemeActive();
        int base=ThemeHook.activeGlassSurface(), hi=ThemeHook.activeGlassHighlight();
        int accent=ThemeHook.activeGlassAccent();
        int a=themed ? accent : GlassThemeTint.FALLBACK_ACCENT, b=themed ? hi : GlassThemeTint.FALLBACK_SLATE;
        int darkBlock=0xff171820;
        int slateBlock=0xff2b353c;
        int brightBand=ThemeContrast.blend(b|0xff000000,Color.WHITE,.35f);
        // Common scene with fine edge bars, dark geometric blocks, and broad artwork bands so users
        // can judge diffusion, edge bending, and flat-mode translucency across all five styles.
        for (int y=0; y<H; y++) {
            for (int x=0; x<W; x++) {
                boolean edgeZone = x<46 || x>=W-46;
                boolean fineBar = edgeZone && (y>=10 && y<H-10);
                int pixel;
                if (fineBar && ((x+y/4)%4==0)) {
                    pixel = Color.WHITE;
                } else if (fineBar && ((x+y/4)%4==1)) {
                    pixel = darkBlock;
                } else if (x>=72 && x<120 && y>=14 && y<34) {
                    pixel = (x/12 + y/10) % 2 == 0 ? darkBlock : slateBlock;
                } else {
                    int stripe = edgeZone ? (x+y/2)/6 : (x+y/2)/22;
                    pixel = switch (stripe%4) {
                        case 0 -> a | 0xff000000;
                        case 1 -> darkBlock;
                        case 2 -> brightBand;
                        default -> slateBlock;
                    };
                }
                pixels[y*W+x]=pixel;
            }
        }
        if (blur) {
            int previewRadius = GlassGeometry.previewBlurRadius(config.radius());
            int previewPasses = GlassGeometry.previewBlurPasses(config.radius(), config.blurPasses());
            for (int i=0; i<previewPasses; i++) BackdropBlur.apply(pixels,scratch,W,H,previewRadius);
        }
        backdrop.setPixels(pixels,0,W,0,0,W,H);
        if (config.classic()) {
            var flat=GlassThemeTint.resolve(config,themed,base,hi,accent,
                    blur ? GlassBackdrop.brightestBackdrop(backdrop) : 0xffffffff);
            int alpha=flat.scrimAlpha();
            if (blur) alpha=config.playerScrim(alpha);
            colors=new PlayerGlassTint(flat,(alpha<<24)|(flat.baseColor()&0xffffff),0);
        } else colors=PlayerGlassTint.resolve(config,themed,base,hi,accent);
        String detail=GlassGeometry.previewStatus(config);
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
        density=Math.max(1f,getResources().getDisplayMetrics().density);
        strokeWidth=GlassGeometry.strokeWidthPx(density,false,true,config.highContrast());
        insetPx=GlassGeometry.insetPx(strokeWidth);
        bounds.set(0,0,getWidth(),getHeight());
        pill.set(bounds);
        pill.inset(insetPx,insetPx);
        cornerRadius=GlassGeometry.clampedCornerRadius(pill.height()*0.5f,getWidth(),getHeight(),insetPx);
        clip.reset();
        clip.addRoundRect(pill,cornerRadius,cornerRadius,Path.Direction.CW);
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
            return lens.preview(canvas,this,backdrop,bounds,paint,insetPx);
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
                } else {
                    if (!config.reducedTransparency()) canvas.drawBitmap(backdrop,null,bounds,paint);
                    PlayerGlass.drawFlat(canvas,colors,255,config.reducedTransparency(),paint,playerGradient);
                }
                paint.setShader(sheen);
                canvas.drawPath(clip,paint);
            }
            canvas.restoreToCount(save);
            if (glass) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(strokeWidth);
                paint.setShader(rim);
                canvas.drawPath(clip,paint);
            }
        }
        super.onDraw(canvas);
    }
}
