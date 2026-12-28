package dev.reflite.app;

import android.app.Activity;
import android.app.Application;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.Display;
import android.view.KeyEvent;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicBoolean;

/** Local, same-UID customization of the existing Cobalt Shell developer build. */
public final class PatchApplication extends dev.cobalt.app.CobaltApplication {
    private static final String SOCK="content_shell_devtools_remote";
    private static final String[] KEYS={"quality","afr","news","shorts","mixes","watched","channels","compact","ads","captions"};
    private static final String[] LABELS={"Highest quality (up to 2160p)","Auto frame rate","Hide Breaking News","Hide Shorts shelves","Hide Mixes","Hide fully watched videos","Hide Top channels you watch","Compact Home thumbnails","Skip detectable ads (experimental)","Subtitles / captions when available"};
    private final Handler main=new Handler(Looper.getMainLooper());
    private final AtomicBoolean running=new AtomicBoolean();
    private volatile Activity active;
    private volatile String status="Waiting for YouTube";
    private volatile boolean[] prefs;
    private volatile long generation;
    private String script;
    private int priorMode, appliedMode;
    private long lastMatch, lastVideo;
    private boolean settingsOpen;
    private final SecureRandom random=new SecureRandom();

    @Override public void onCreate() {
        super.onCreate();
        prefs=readPrefs();
        try(InputStream s=getAssets().open("reflite/controls.js")) {script=new String(readAll(s,120000),StandardCharsets.UTF_8);}
        catch(Exception e){status="Customization unavailable";return;}
        registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks(){
            @Override public void onActivityCreated(Activity a,Bundle b) {
                if(!a.getClass().getName().equals("dev.cobalt.app.MainActivity"))return;
                hookWindow(a);
            }
            @Override public void onActivityResumed(Activity a){
                if(!a.getClass().getName().equals("dev.cobalt.app.MainActivity"))return;
                active=a;prefs=readPrefs();generation++;priorMode=a.getWindow().getAttributes().preferredDisplayModeId;
                main.postDelayed(()->{if(active==a)hookWindow(a);},1000);
                if(running.compareAndSet(false,true))new Thread(PatchApplication.this::worker,"RefliteLocalControls").start();
                if(!getPrefs().getBoolean("settings_shown_v2",false)){
                    main.postDelayed(()->{if(active==a&&!a.isFinishing()) {getPrefs().edit().putBoolean("settings_shown_v2",true).apply();showSettings(a);}},3500);
                }
            }
            @Override public void onActivityPaused(Activity a){if(active==a){restore(a);active=null;}}
            @Override public void onActivityDestroyed(Activity a){if(active==a){restore(a);active=null;}}
            @Override public void onActivityStarted(Activity a){}
            @Override public void onActivityStopped(Activity a){}
            @Override public void onActivitySaveInstanceState(Activity a,Bundle b){}
        });
    }
    private void hookWindow(Activity a){
                final Window w=a.getWindow(); final Window.Callback orig=w.getCallback();
                if(orig==null || Proxy.isProxyClass(orig.getClass()))return;
                Window.Callback wrap=(Window.Callback)Proxy.newProxyInstance(PatchApplication.class.getClassLoader(),new Class[]{Window.Callback.class},(proxy,m,args)->{
                    if(m.getName().equals("dispatchKeyEvent") && args!=null && args[0] instanceof KeyEvent){
                        KeyEvent e=(KeyEvent)args[0]; int k=e.getKeyCode();
                        if(k==KeyEvent.KEYCODE_MENU){
                            if(e.getAction()==KeyEvent.ACTION_UP)showSettings(a);
                            return true;
                        }
                        // A long press of Play/Pause opens settings; short presses still work normally.
                        if(k==KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && e.getAction()==KeyEvent.ACTION_DOWN && e.getRepeatCount()==1){
                            showSettings(a); return true;
                        }
                    }
                    try{return m.invoke(orig,args);}catch(InvocationTargetException ex){throw ex.getCause();}
                });
                w.setCallback(wrap);
    }
    private SharedPreferences getPrefs(){return getSharedPreferences("reflite_controls_v1",MODE_PRIVATE);}
    private boolean[] readPrefs(){
        boolean[] p=new boolean[KEYS.length];
        for(int i=0;i<p.length;i++)p[i]=getPrefs().getBoolean(KEYS[i],!KEYS[i].equals("captions"));
        return p;
    }
    void showSettings(Activity a){
        if(settingsOpen||a.isFinishing())return;
        settingsOpen=true;boolean[] draft=readPrefs();
        new AlertDialog.Builder(a).setTitle("Reflite settings · "+status)
            .setMultiChoiceItems(LABELS,draft,(d,i,on)->draft[i]=on)
            .setPositiveButton("Apply",(d,w)->{
                SharedPreferences.Editor e=getPrefs().edit();
                for(int i=0;i<draft.length;i++)e.putBoolean(KEYS[i],draft[i]);
                e.apply();prefs=draft.clone();generation++;
                if(!draft[1])restore(a);
            }).setNegativeButton("Cancel",null)
            .setOnDismissListener(d->{settingsOpen=false;if(a instanceof SettingsActivity)a.finish();}).show();
    }
    private String settingsJson()throws Exception{
        JSONObject o=new JSONObject();boolean[] p=prefs;
        for(int i=0;i<p.length;i++)o.put(KEYS[i],p[i]);
        o.put("revision",generation);return o.toString();
    }
    private boolean allowed(String url){
        try{android.net.Uri u=android.net.Uri.parse(url);
            return "https".equals(u.getScheme()) && ("www.youtube.com".equals(u.getHost())||"youtube.com".equals(u.getHost())) && u.getPath()!=null && u.getPath().startsWith("/tv");
        }catch(Exception e){return false;}
    }
    private void worker(){
        try {
            while(active!=null){
                try {
                    JSONArray list=new JSONArray(httpList());
                    String path=null;
                    for(int i=0;i<list.length();i++){
                        JSONObject t=list.getJSONObject(i);
                        if(!allowed(t.optString("url")))continue;
                        String ws=t.optString("webSocketDebuggerUrl");
                        int j=ws.indexOf("/devtools/page/");
                        if(j>=0){path=ws.substring(j);break;}
                    }
                    if(path==null){status="Waiting for YouTube";Thread.sleep(1500);continue;}
                    try(Ws ws=new Ws(path)){
                        status="Local engine connected";long rev=Long.MIN_VALUE;
                        int ticks=0;
                        while(active!=null){
                            if(rev!=generation || ticks%10==0){
                                // The page script contains its own strict origin check.
                                String expr="("+script+")("+settingsJson()+")";
                                JSONObject applied=ws.evaluate(expr);
                                if(applied.optBoolean("connected"))status="Controls active";
                                boolean changed=rev!=generation;rev=generation;
                                // Only unambiguous advertising endpoints; no media CDN, identity, or telemetry blocking.
                                JSONObject blocked=new JSONObject();JSONArray urls=new JSONArray();
                                if(prefs[8]){
                                    urls.put("*://googleads.g.doubleclick.net/pagead/ads*");
                                    urls.put("*://www.youtube.com/pagead/ads*");
                                }
                                blocked.put("urls",urls);
                                if(changed)try{ws.command("Network.setBlockedURLs",blocked);}catch(Exception ignored){}
                            }
                            JSONObject v=ws.evaluate("(()=>{if(location.protocol!=='https:'||location.hostname!=='www.youtube.com'||!location.pathname.startsWith('/tv'))return {};return window.__refliteState?window.__refliteState():{};})()");
                            final boolean playing=v.optBoolean("video",false);
                            final double fps=v.optDouble("fps",0);
                            main.post(()->updateDisplay(playing,fps));
                            ticks++;Thread.sleep(1000);
                        }
                    }
                }catch(Exception e){status="Waiting for local engine";main.post(()->updateDisplay(false,0));Thread.sleep(2000);}
            }
        }catch(InterruptedException ignored){}finally{
            running.set(false);
            if(active!=null && running.compareAndSet(false,true))new Thread(this::worker,"RefliteLocalControls").start();
        }
    }
    private void updateDisplay(boolean video,double fps){
        Activity a=active;if(a==null)return;
        long now=android.os.SystemClock.elapsedRealtime();
        if(!prefs[1]){restore(a);return;}
        if(!video){if(now-lastVideo>3000)restore(a);return;}
        lastVideo=now;if(fps<20||fps>125||now-lastMatch<2500)return;
        Display d=a.getWindowManager().getDefaultDisplay();
        Display.Mode cur=d.getMode(),best=null;double bestScore=1e9;
        for(Display.Mode m:d.getSupportedModes()){
            if(m.getPhysicalWidth()!=cur.getPhysicalWidth()||m.getPhysicalHeight()!=cur.getPhysicalHeight())continue;
            double ratio=m.getRefreshRate()/fps;int mult=(int)Math.round(ratio);
            if(mult<1||mult>5)continue;
            double err=Math.abs(m.getRefreshRate()-fps*mult);
            if(err>0.15)continue;
            // Prefer exact 1x or 2x over large multiples; 25/50 and 30/60 match normally.
            double score=err*100+Math.abs(mult-1)*0.12;
            if(score<bestScore){best=m;bestScore=score;}
        }
        if(best!=null && best.getModeId()!=appliedMode && best.getModeId()!=cur.getModeId()){
            WindowManager.LayoutParams p=a.getWindow().getAttributes();
            p.preferredDisplayModeId=best.getModeId();a.getWindow().setAttributes(p);
            appliedMode=best.getModeId();lastMatch=now;
        }
    }
    private void restore(Activity a){
        if(appliedMode==0)return;WindowManager.LayoutParams p=a.getWindow().getAttributes();
        p.preferredDisplayModeId=priorMode;a.getWindow().setAttributes(p);appliedMode=0;
    }
    private LocalSocket socket()throws IOException{
        LocalSocket s=new LocalSocket();
        try{s.connect(new LocalSocketAddress(SOCK,LocalSocketAddress.Namespace.ABSTRACT));s.setSoTimeout(3500);return s;}
        catch(IOException e){s.close();throw e;}
    }
    private static byte[] readAll(InputStream in,int limit)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] tmp=new byte[8192];
        int n;while((n=in.read(tmp))>=0){if(out.size()+n>limit)throw new IOException("Response too large");out.write(tmp,0,n);}return out.toByteArray();
    }
    private static String header(InputStream in)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();int n,tail=0;
        while((n=in.read())>=0){out.write(n);tail=(tail<<8)|n;if(tail==0x0d0a0d0a)return out.toString("UTF-8");if(out.size()>16000)break;}
        throw new IOException("Bad HTTP header");
    }
    private static byte[] take(InputStream in,int n)throws IOException{
        byte[] a=new byte[n];int i=0;while(i<n){int k=in.read(a,i,n-i);if(k<0)throw new EOFException();i+=k;}return a;
    }
    private String httpList()throws IOException{
        try(LocalSocket s=socket()){
            OutputStream o=s.getOutputStream();o.write("GET /json/list HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));o.flush();
            InputStream in=s.getInputStream();String h=header(in);
            if(!h.startsWith("HTTP/1.1 200"))throw new IOException("DevTools unavailable");
            for(String l:h.split("\r\n"))if(l.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")){int n=Integer.parseInt(l.substring(15).trim());if(n<0||n>1000000)throw new IOException("length");return new String(take(in,n),StandardCharsets.UTF_8);}
            return new String(readAll(in,1000000),StandardCharsets.UTF_8);
        }
    }
    private final class Ws implements Closeable{
        final LocalSocket s;final InputStream in;final OutputStream out;int ids=0;
        Ws(String path)throws Exception{
            if(!path.matches("/devtools/page/[A-Za-z0-9_-]+"))throw new IOException("Bad target");
            s=socket();in=s.getInputStream();out=s.getOutputStream();
            try{
                byte[] nonce=new byte[16];random.nextBytes(nonce);
                String key=Base64.encodeToString(nonce,Base64.NO_WRAP);
                String req="GET "+path+" HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: "+key+"\r\nSec-WebSocket-Version: 13\r\n\r\n";
                out.write(req.getBytes(StandardCharsets.US_ASCII));out.flush();
                String h=header(in);
                String expected=Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-1").digest((key+"258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)),Base64.NO_WRAP);
                if(!h.startsWith("HTTP/1.1 101")||!h.contains(expected))throw new IOException("WebSocket denied");
            }catch(Exception e){s.close();throw e;}
        }
        void send(int op,byte[] data)throws IOException{
            out.write(0x80|op);int n=data.length;if(n<126)out.write(0x80|n);
            else if(n<=65535){out.write(0xfe);out.write(n>>>8);out.write(n);}
            else{out.write(0xff);for(int i=7;i>=0;i--)out.write((int)(((long)n>>>(i*8))&255));}
            byte[] mask=new byte[4];random.nextBytes(mask);out.write(mask);
            byte[] a=data.clone();for(int i=0;i<a.length;i++)a[i]^=mask[i&3];out.write(a);out.flush();
        }
        String message()throws IOException{
            ByteArrayOutputStream collected=new ByteArrayOutputStream();
            while(true){
                int a=in.read(),b=in.read();if(a<0||b<0)throw new EOFException();
                boolean fin=(a&128)!=0;int op=a&15;long len=b&127;
                if(len==126){byte[] p=take(in,2);len=((p[0]&255)<<8)|(p[1]&255);}
                else if(len==127){len=0;for(byte x:take(in,8))len=(len<<8)|(x&255);}
                if(len<0||len>1000000||collected.size()+len>1000000)throw new IOException("Frame too large");
                byte[] mask=(b&128)!=0?take(in,4):null;byte[] payload=take(in,(int)len);
                if(mask!=null)for(int i=0;i<payload.length;i++)payload[i]^=mask[i&3];
                if(op==8)throw new EOFException();if(op==9){send(10,payload);continue;}if(op==10)continue;
                if(op!=1&&op!=0)continue;collected.write(payload);
                if(fin)return collected.toString("UTF-8");
            }
        }
        JSONObject command(String method,JSONObject params)throws Exception{
            int id=++ids;JSONObject q=new JSONObject();q.put("id",id);q.put("method",method);q.put("params",params);
            send(1,q.toString().getBytes(StandardCharsets.UTF_8));
            for(int i=0;i<200;i++){JSONObject r=new JSONObject(message());if(r.optInt("id",-1)==id){if(r.has("error"))throw new IOException(method+" rejected");return r.optJSONObject("result");}}
            throw new IOException("No response");
        }
        JSONObject evaluate(String expr)throws Exception{
            JSONObject p=new JSONObject();p.put("expression",expr);p.put("returnByValue",true);
            JSONObject r=command("Runtime.evaluate",p);
            if(r==null||r.has("exceptionDetails"))return new JSONObject();
            JSONObject v=r.optJSONObject("result");return v==null||v.optJSONObject("value")==null?new JSONObject():v.optJSONObject("value");
        }
        public void close()throws IOException{s.close();}
    }
}
