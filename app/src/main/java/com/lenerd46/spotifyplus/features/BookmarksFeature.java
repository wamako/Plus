package com.lenerd46.spotifyplus.features;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import com.lenerd46.spotifyplus.References;
import java.util.*;
import java.util.concurrent.*;
import java.net.*;
import java.io.*;

/** Native counterpart of LeNerd46/bookmarks for the legacy Spotify Plus runtime. */
public final class BookmarksFeature {
    private static BookmarkCollection store;
    private static final ExecutorService images=new ThreadPoolExecutor(0,2,20,TimeUnit.SECONDS,new ArrayBlockingQueue<>(24),new ThreadPoolExecutor.DiscardPolicy());
    private BookmarksFeature(){}
    public static synchronized BookmarkCollection store(){
        if(store==null){
            Activity a=References.currentActivity;if(a==null)throw new IllegalStateException("Spotify is not ready");
            SharedPreferences prefs=a.getSharedPreferences("SpotifyPlusBookmarks",Context.MODE_PRIVATE);
            store=new BookmarkCollection(new BookmarkCollection.Storage(){
                public String read(){return prefs.getString("items","[]");}
                public void write(String json){if(!prefs.edit().putString("items",json).commit())throw new IllegalStateException("Could not save bookmarks");}
            });
        }
        return store;
    }
    public static void add(String uri,String title,String artist,String artwork){
        try{boolean added=store().add(new BookmarkCollection.Item(uri,title,artist,artwork));FeatureSheets.toast(added?"Added to Bookmarks":"Already bookmarked");}
        catch(Exception e){FeatureSheets.toast("Could not save bookmark: "+e.getMessage());}
    }
    public static void show(){
        Activity a=References.currentActivity;if(a==null)return;
        a.runOnUiThread(()->{
            try{PageState draft=new PageState();LayoutUi.recreateWith(a,(owner,dismiss)->FeatureSheets.showAdaptiveList("Bookmarks",root->new Page(owner,root,draft),dismiss));}
            catch(Exception e){FeatureSheets.toast("Could not open Bookmarks: "+e.getMessage());}
        });
    }
    private static final class PageState {
        String filter="all", linkUri="", linkTitle="";
        boolean editing, linkOpen;
        BookmarkCollection.Removed removed;
    }
    private static final class Page extends BaseAdapter {
        final java.util.Map<String, Button> filterButtons = new java.util.LinkedHashMap<>();
        final Activity activity; final TextView counts,empty; final ListView list; final Button edit,undo;
        List<BookmarkCollection.Item> visible=List.of(); final PageState draft;
        Page(Activity a,LinearLayout root,PageState draft){
            this.draft=draft;
            activity=a;LinearLayout controls=FeatureSheets.column(a);counts=FeatureSheets.text(a,"",14);
            SheetStyle.muted(counts);
            counts.setGravity(Gravity.CENTER);
            int gap = FeatureSheets.dp(a, LayoutUi.spacing(a).gapDp());
            counts.setPadding(0, 0, 0, gap);
            controls.addView(counts);
            LinearLayout tools=new LayoutUi.AdaptiveRow(a,280,4);edit=SheetStyle.action(a,"Edit",()->{draft.editing=!draft.editing;if(draft.editing)draft.filter="all";reload();});
            tools.addView(edit,new LinearLayout.LayoutParams(-2,-2));tools.addView(SheetStyle.action(a,"Add link",this::addLink),new LinearLayout.LayoutParams(-2,-2));
            undo=SheetStyle.action(a,"Undo",()->{try{if(store().undo(draft.removed)){draft.removed=null;reload();}}catch(Exception e){FeatureSheets.toast("Could not restore bookmark");}});tools.addView(undo,new LinearLayout.LayoutParams(-2,-2));controls.addView(tools,new LinearLayout.LayoutParams(-1,-2));
            LinearLayout filters=new LayoutUi.AdaptiveRow(a,320,4);String[] types={"all","track","album","artist"},names={"All","Songs","Albums","Artists"};
            filters.setPadding(0, gap, 0, gap);
            for (int i = 0; i < types.length; i++) {
                String type = types[i];
                Button filter = SheetStyle.choice(a, names[i], () -> {
                    if (draft.editing) { FeatureSheets.toast("Finish editing to filter bookmarks"); return; }
                    draft.filter = type;
                    reload();
                });
                filter.setPadding(0, gap, 0, gap);
                filterButtons.put(type, filter);
                filters.addView(filter, new LinearLayout.LayoutParams(-2, -2));
            }
            controls.addView(filters, new LinearLayout.LayoutParams(-1, -2));
            empty=SheetStyle.text(a,"",16);empty.setPadding(0,FeatureSheets.dp(a,24),0,0);controls.addView(empty);
            list=new ListView(a);list.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));list.setDividerHeight(FeatureSheets.dp(a,LayoutUi.spacing(a).gapDp()));list.addHeaderView(controls,null,false);list.setAdapter(this);root.addView(list,new LinearLayout.LayoutParams(-1,0,1));reload();if(draft.linkOpen)root.post(this::addLink);
        }
        void reload(){
            try{
                visible=store().list(draft.filter);List<BookmarkCollection.Item> all=store().list("all");
                counts.setText(all.size()+" saved · "+store().list("track").size()+" songs · "+store().list("album").size()+" albums · "+store().list("artist").size()+" artists");
                filterButtons.forEach((type, button) -> SheetStyle.select(button, type.equals(draft.filter)));
                undo.setAlpha(draft.removed == null ? .5f : 1f);
                edit.setText(draft.editing?"Done":"Edit");undo.setEnabled(draft.removed!=null);
                empty.setText(all.isEmpty()?"Save a song, album or artist from its menu, or add a Spotify link.":"No bookmarks in this category.");empty.setVisibility(visible.isEmpty()?View.VISIBLE:View.GONE);notifyDataSetChanged();
            }catch(Exception e){FeatureSheets.toast(e.getMessage());}
        }
        void addLink(){
            draft.linkOpen=true;
            LinearLayout fields=FeatureSheets.column(activity);int p=FeatureSheets.dp(activity,16);fields.setPadding(p,p,p,p);
            EditText uri=new EditText(activity);uri.setHint("Spotify link or URI");uri.setSingleLine(true);uri.setText(draft.linkUri);LayoutUi.watchText(uri,value->draft.linkUri=value);uri.setMinHeight(FeatureSheets.dp(activity,48));fields.addView(uri);
            EditText title=new EditText(activity);title.setHint("Name (optional)");title.setText(draft.linkTitle);LayoutUi.watchText(title,value->draft.linkTitle=value);title.setMinHeight(FeatureSheets.dp(activity,48));fields.addView(title);
            ScrollView scroll=new ScrollView(activity);scroll.addView(fields);AlertDialog d=new AlertDialog.Builder(activity).setTitle("Add bookmark").setView(scroll).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();
            d.setOnShowListener(x->d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                try{store().add(new BookmarkCollection.Item(uri.getText().toString(),title.getText().toString(),"",""));reload();d.dismiss();}
                catch(Exception e){uri.setError(e.getMessage());}
            }));d.setOnDismissListener(dialog->{if(!activity.isChangingConfigurations()){draft.linkOpen=false;draft.linkUri="";draft.linkTitle="";}});d.show();if(d.getWindow()!=null)d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        public int getCount(){return visible.size();}public Object getItem(int p){return visible.get(p);}public long getItemId(int p){return p;}
        public View getView(int position,View convert,ViewGroup parent){
            BookmarkCollection.Item item=visible.get(position);LinearLayout row=new LinearLayout(activity);row.setGravity(Gravity.CENTER_VERTICAL);int p=FeatureSheets.dp(activity,LayoutUi.spacing(activity).gapDp());row.setPadding(p,p,p,p);row.setMinimumHeight(FeatureSheets.dp(activity,LayoutUi.spacing(activity).targetDp()));
            if (!draft.editing) row.setOnClickListener(v -> FeatureSheets.openSpotify(item.uri));
            SheetStyle.decorateRow(row);
            ImageView art=new ImageView(activity);art.setScaleType(ImageView.ScaleType.CENTER_CROP);art.setContentDescription(item.type);art.setImageResource(android.R.drawable.ic_media_play);row.addView(art,new LinearLayout.LayoutParams(FeatureSheets.dp(activity,46),FeatureSheets.dp(activity,46)));loadArtwork(art,item.artwork);
            LinearLayout labels=FeatureSheets.column(activity);labels.setPadding(p,0,p,0);TextView name=FeatureSheets.text(activity,item.title,16);name.setMaxLines(Integer.MAX_VALUE);SheetStyle.cardText(name);labels.addView(name);TextView subtitle=FeatureSheets.text(activity,item.artist.isBlank()?item.type:item.artist+" · "+item.type,12);SheetStyle.cardText(subtitle);labels.addView(subtitle);row.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
            if(draft.editing){
                LinearLayout card=FeatureSheets.column(activity);
                card.addView(row,new LinearLayout.LayoutParams(-1,-2));
                LinearLayout actions=new LayoutUi.AdaptiveRow(activity,240,4);
                actions.addView(small("↑",()->{store().move(item.uri,-1);reload();}));
                actions.addView(small("↓",()->{store().move(item.uri,1);reload();}));
                actions.addView(small("×",()->{draft.removed=store().remove(item.uri);reload();}));
                card.addView(actions,new LinearLayout.LayoutParams(-1,-2));
                return card;
            }
            TextView arrow = FeatureSheets.text(activity, "›", 22);
            arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            SheetStyle.cardText(arrow);
            row.addView(arrow, new LinearLayout.LayoutParams(-2, -2));
            return row;
        }
        Button small(String label,Runnable r){Button b=SheetStyle.action(activity,label,()->{try{r.run();}catch(Exception e){FeatureSheets.toast("Could not save bookmarks");}});b.setContentDescription(label.equals("↑")?"Move bookmark up":label.equals("↓")?"Move bookmark down":"Remove bookmark");b.setMinWidth(FeatureSheets.dp(activity,48));b.setMinimumWidth(FeatureSheets.dp(activity,48));b.setPadding(0,0,0,0);return b;}
    }
    private static void loadArtwork(ImageView image,String value){
        String url=value==null?"":value;
        if(url.startsWith("spotify:image:"))url="https://i.scdn.co/image/"+url.substring(14);
        if(!url.startsWith("https://i.scdn.co/image/"))return;
        final String source=url;image.setTag(source);
        images.execute(()->{
            HttpURLConnection connection=null;
            try{
                connection=(HttpURLConnection)new URL(source).openConnection();connection.setConnectTimeout(5000);connection.setReadTimeout(5000);connection.setInstanceFollowRedirects(false);
                if(connection.getResponseCode()!=200)return;
                ByteArrayOutputStream bytes=new ByteArrayOutputStream();try(InputStream in=connection.getInputStream()){byte[] buffer=new byte[8192];int n;while((n=in.read(buffer))!=-1){if(bytes.size()+n>2_000_000)return;bytes.write(buffer,0,n);}}
                byte[] data=bytes.toByteArray();BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(data,0,data.length,bounds);
                int sample=1;while(bounds.outWidth/sample>256||bounds.outHeight/sample>256)sample*=2;
                BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=sample;Bitmap bitmap=BitmapFactory.decodeByteArray(data,0,data.length,options);
                image.post(()->{if(source.equals(image.getTag())&&bitmap!=null)image.setImageBitmap(bitmap);});
            }catch(Exception ignored){}finally{if(connection!=null)connection.disconnect();}
        });
    }
}
