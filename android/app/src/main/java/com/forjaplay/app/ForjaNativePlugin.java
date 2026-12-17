package com.forjaplay.app;

import android.view.WindowManager;
import android.content.Intent;
import android.app.Activity;
import androidx.activity.result.ActivityResult;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.JSObject;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

@CapacitorPlugin(name = "ForjaNative")
public class ForjaNativePlugin extends Plugin {
    // Read-only geometry of the camera cutout. No change to storage or backups.
    @PluginMethod public void getDisplayCutout(PluginCall call) {
        getActivity().runOnUiThread(() -> {
            JSObject result = new JSObject();
            result.put("available", false);
            try {
                if (android.os.Build.VERSION.SDK_INT < 30 || getBridge() == null) {
                    result.put("reason", "api");
                    call.resolve(result);
                    return;
                }
                android.view.View web = getBridge().getWebView();
                android.view.View decor = getActivity().getWindow().getDecorView();
                android.view.WindowInsets insets = web.getRootWindowInsets();
                int[] location = new int[2];
                web.getLocationInWindow(location);
                // Never pretend a natively padded WebView covers the full window.
                if (insets == null || web.getWidth() <= 0 || web.getHeight() <= 0 ||
                    Math.abs(location[0]) > 2 || Math.abs(location[1]) > 2 ||
                    Math.abs(web.getWidth() - decor.getWidth()) > 2 ||
                    Math.abs(web.getHeight() - decor.getHeight()) > 2) {
                    result.put("reason", "webview_not_full");
                    android.util.Log.d("ForjaCutout", "WebView not full: " + web.getWidth() + "x" + web.getHeight()
                        + " decor=" + decor.getWidth() + "x" + decor.getHeight() + " offset=" + location[0] + "," + location[1]);
                    call.resolve(result);
                    return;
                }
                android.view.DisplayCutout cutout = insets.getDisplayCutout();
                if (cutout == null || cutout.getBoundingRects().isEmpty()) {
                    result.put("reason", "no_cutout");
                    call.resolve(result);
                    return;
                }
                JSONArray rects = new JSONArray();
                for (android.graphics.Rect b : cutout.getBoundingRects()) {
                    JSObject r = new JSObject();
                    r.put("left", b.left); r.put("top", b.top);
                    r.put("right", b.right); r.put("bottom", b.bottom);
                    rects.put(r);
                }
                JSObject safe = new JSObject();
                safe.put("left", cutout.getSafeInsetLeft());
                safe.put("top", cutout.getSafeInsetTop());
                safe.put("right", cutout.getSafeInsetRight());
                safe.put("bottom", cutout.getSafeInsetBottom());
                android.graphics.Insets sys = insets.getInsets(android.view.WindowInsets.Type.systemBars());
                android.graphics.Insets wf = cutout.getWaterfallInsets();
                JSObject bars = new JSObject();
                bars.put("left", sys.left); bars.put("top", sys.top);
                bars.put("right", sys.right); bars.put("bottom", sys.bottom);
                JSObject waterfall = new JSObject();
                waterfall.put("left", wf.left); waterfall.put("top", wf.top);
                waterfall.put("right", wf.right); waterfall.put("bottom", wf.bottom);
                result.put("available", true);
                result.put("width", web.getWidth()); result.put("height", web.getHeight());
                result.put("rects", rects); result.put("safe", safe);
                result.put("bars", bars); result.put("waterfall", waterfall);
                android.util.Log.d("ForjaCutout", "Geometry: " + result.toString());
                call.resolve(result);
            } catch (Exception e) {
                result.put("available", false);
                result.put("reason", "geometry_error");
                android.util.Log.w("ForjaCutout", "Could not read geometry", e);
                call.resolve(result);
            }
        });
    }


    @PluginMethod public void keepAwake(PluginCall call) {
        boolean enabled = Boolean.TRUE.equals(call.getBoolean("enabled", false));
        getActivity().runOnUiThread(() -> {
            if (enabled) getActivity().getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getActivity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            call.resolve();
        });
    }
    @PluginMethod public void exportBackup(PluginCall call) {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip");
        i.putExtra(Intent.EXTRA_TITLE, "ForjaPlay-backup-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".zip");
        startActivityForResult(call, i, "exportResult");
    }
    @PluginMethod public void restoreBackup(PluginCall call) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip");
        startActivityForResult(call, i, "restoreResult");
    }
    private void cancelled(PluginCall c) { JSObject r=new JSObject(); r.put("cancelled",true); c.resolve(r); }
    private File root(){return getContext().getFilesDir();}
    private static void copy(InputStream in, OutputStream out) throws IOException { byte[] b=new byte[65536]; int n; while((n=in.read(b))!=-1) out.write(b,0,n); }
    private static void zipFile(ZipOutputStream z, File f, String path) throws IOException {
        if(f.isDirectory()){File[] files=f.listFiles(); if(files==null)throw new IOException("Pasta ilegível"); for(File x:files)zipFile(z,x,path+"/"+x.getName());}
        else {z.putNextEntry(new ZipEntry(path)); try(InputStream in=new FileInputStream(f)){copy(in,z);} z.closeEntry();}
    }
    private static String read(File f) throws IOException {try(InputStream in=new FileInputStream(f); ByteArrayOutputStream b=new ByteArrayOutputStream()){copy(in,b);return b.toString("UTF-8");}}
    private static void write(File f,String s) throws IOException {try(OutputStream o=new FileOutputStream(f)){o.write(s.getBytes("UTF-8"));}}
    private static void remove(File f){if(f.isDirectory()){File[] a=f.listFiles();if(a!=null)for(File x:a)remove(x);}f.delete();}
    private static void treeCopy(File a,File b) throws IOException {if(a.isDirectory()){if(!b.mkdirs()&&!b.isDirectory())throw new IOException("Pasta indisponível");File[] files=a.listFiles();if(files==null)throw new IOException("Pasta ilegível");for(File f:files)treeCopy(f,new File(b,f.getName()));}else{try(InputStream in=new FileInputStream(a);OutputStream out=new FileOutputStream(b)){copy(in,out);}}}
    @ActivityCallback private void exportResult(PluginCall c, ActivityResult r){
        if(c==null)return;if(r.getResultCode()!=Activity.RESULT_OK||r.getData()==null){cancelled(c);return;}
        new Thread(()->{try(OutputStream out=getContext().getContentResolver().openOutputStream(r.getData().getData());ZipOutputStream z=new ZipOutputStream(out)){
            JSONObject m=new JSONObject();m.put("format",1);m.put("lastDeck",c.getString("lastDeck",""));z.putNextEntry(new ZipEntry("manifest.json"));z.write(m.toString().getBytes("UTF-8"));z.closeEntry();
            zipFile(z,new File(root(),"decks"),"decks");File cache=new File(root(),"shared-images");if(cache.exists())zipFile(z,cache,"shared-images");z.finish();
        }catch(Exception e){c.reject("Falha ao exportar: "+e.getMessage());return;}c.resolve();}).start();
    }
    private static boolean allowed(String p){return p.equals("manifest.json")||p.equals("decks/index.json")||p.matches("decks/[a-zA-Z0-9_-]+/(deck\\.txt|metadata\\.json|refs/[a-zA-Z0-9_-]+\\.(webp|png|jpg|jpeg)\\.json|images/[a-zA-Z0-9_-]+\\.(webp|png|jpg|jpeg))")||p.matches("shared-images/([a-f0-9]{64}\\.(webp|png|jpg|jpeg)|aliases/[a-f0-9]{64}\\.json)");}
    private static void validate(File base,JSONArray list) throws Exception {
        Set<String> ids=new HashSet<>();for(int i=0;i<list.length();i++){JSONObject d=list.getJSONObject(i);String id=d.getString("id");if(!id.matches("[a-zA-Z0-9_-]+")||!ids.add(id)||!d.optBoolean("downloadComplete"))throw new IOException("Deck inválido ou incompleto");File dir=new File(base,"decks/"+id);JSONObject meta=new JSONObject(read(new File(dir,"metadata.json")));if(!meta.toString().equals(d.toString())||read(new File(dir,"deck.txt")).trim().isEmpty())throw new IOException("Metadados inválidos");JSONArray imgs=d.getJSONArray("images");for(int k=0;k<imgs.length();k++){String n=imgs.getJSONObject(k).getString("filename");if(!n.matches("[a-zA-Z0-9_-]+\\.(webp|png|jpg|jpeg)"))throw new IOException("Imagem inválida");File ref=new File(dir,"refs/"+n+".json");if(ref.isFile()){String target=read(ref);if(!target.matches("[a-f0-9]{64}\\.(webp|png|jpg|jpeg)")||!new File(base,"shared-images/"+target).isFile())throw new IOException("Imagem ausente");}else if(!new File(dir,"images/"+n).isFile())throw new IOException("Imagem ausente");}}
    }
    @ActivityCallback private void restoreResult(PluginCall c,ActivityResult r){
        if(c==null)return;if(r.getResultCode()!=Activity.RESULT_OK||r.getData()==null){cancelled(c);return;}
        new Thread(()->{File stage=null;List<File> added=new ArrayList<>();boolean committed=false;try{
            stage=new File(getContext().getCacheDir(),"restore-"+UUID.randomUUID());if(!stage.mkdirs())throw new IOException("Falha ao preparar restauração");
            long total=0;int count=0;Set<String> seen=new HashSet<>();byte[] buf=new byte[65536];
            try(ZipInputStream z=new ZipInputStream(getContext().getContentResolver().openInputStream(r.getData().getData()))){ZipEntry e;while((e=z.getNextEntry())!=null){String n=e.getName();if(e.isDirectory())continue;if(!allowed(n)||!seen.add(n)||++count>100000)throw new IOException("Entrada ZIP inválida: "+n);File f=new File(stage,n);f.getParentFile().mkdirs();try(OutputStream o=new FileOutputStream(f)){int k;while((k=z.read(buf))!=-1){total+=k;if(total>2147483648L)throw new IOException("Backup excede 2 GB");o.write(buf,0,k);}}z.closeEntry();}}
            JSONObject manifest=new JSONObject(read(new File(stage,"manifest.json")));if(manifest.getInt("format")!=1)throw new IOException("Formato incompatível");JSONArray incoming=new JSONArray(read(new File(stage,"decks/index.json")));validate(stage,incoming);
            File index=new File(root(),"decks/index.json");JSONArray current=new JSONArray(read(index));Set<String> ids=new HashSet<>();for(int i=0;i<current.length();i++)ids.add(current.getJSONObject(i).getString("id"));
            File cache=new File(root(),"shared-images");cache.mkdirs();File[] images=new File(stage,"shared-images").listFiles();if(images!=null)for(File f:images){if(f.isDirectory())continue;File dest=new File(cache,f.getName());if(!dest.exists()){added.add(dest);treeCopy(f,dest);}else if(!Arrays.equals(java.security.MessageDigest.getInstance("SHA-256").digest(java.nio.file.Files.readAllBytes(f.toPath())),java.security.MessageDigest.getInstance("SHA-256").digest(java.nio.file.Files.readAllBytes(dest.toPath()))))throw new IOException("Conflito de imagem");}
            String last=manifest.optString("lastDeck","");int restored=0;for(int i=0;i<incoming.length();i++){JSONObject d=incoming.getJSONObject(i);String old=d.getString("id"),id=old;while(ids.contains(id)||new File(root(),"decks/"+id).exists())id="restored-"+UUID.randomUUID();ids.add(id);File dest=new File(root(),"decks/"+id);added.add(dest);treeCopy(new File(stage,"decks/"+old),dest);d.put("id",id);write(new File(dest,"metadata.json"),d.toString());current.put(d);if(old.equals(last))last=id;restored++;}
            File temp=new File(index.getParentFile(),"index.restore.tmp");write(temp,current.toString());if(!temp.renameTo(index))throw new IOException("Falha ao atualizar índice");committed=true;JSObject result=new JSObject();result.put("restored",restored);result.put("lastDeck",ids.contains(last)?last:"");c.resolve(result);
        }catch(Exception e){if(!committed)for(File f:added)remove(f);c.reject("Falha ao restaurar: "+e.getMessage());}finally{if(stage!=null)remove(stage);}}).start();
    }
}
