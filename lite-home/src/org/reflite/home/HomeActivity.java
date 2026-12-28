package org.reflite.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** Standalone experiment: the live YouTube web service, not a simulated native feed. */
public final class HomeActivity extends Activity {
    private static final String TV = "https://www.youtube.com/tv";
    private static final String WEB = "https://www.youtube.com/";
    private WebView web;
    private LinearLayout bar;
    private TextView status;
    private String selected = TV;
    private boolean failed;
    private final int ink = Color.rgb(24,41,53);

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ink);
        bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(12), dp(4), dp(12), dp(4));
        bar.setBackgroundColor(ink);
        Button tv = button("TV Home", () -> navigate(TV));
        Button desktop = button("Web Home", () -> navigate(WEB));
        Button reload = button("Reload", () -> { failed=false; web.reload(); web.requestFocus(); });
        Button hide = button("Full screen", () -> toggleBar(false));
        Button help = button("Help", this::showHelp);
        bar.addView(tv); bar.addView(desktop); bar.addView(reload); bar.addView(hide); bar.addView(help);
        status = new TextView(this);
        status.setTextColor(Color.rgb(137,224,199));
        status.setTextSize(12);
        status.setPadding(dp(10),0,0,0);
        status.setMaxLines(2);
        bar.addView(status,new LinearLayout.LayoutParams(0,-1,1));
        root.addView(bar,new LinearLayout.LayoutParams(-1,-2));

        web = new WebView(this);
        web.setBackgroundColor(ink);
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setSupportMultipleWindows(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        // Retain the actual system WebView user-agent. No official-client impersonation.
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,false);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                if (!req.isForMainFrame()) return false;
                return handleNavigation(req.getUrl());
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view,String url) {
                return handleNavigation(Uri.parse(url));
            }
            @Override public void onPageStarted(WebView view,String url,android.graphics.Bitmap icon) {
                failed=false;
                status.setText("Loading official site…");
            }
            @Override public void onPageFinished(WebView view,String url) {
                if (!failed) status.setText(describe(Uri.parse(url)));
                CookieManager.getInstance().flush();
            }
            @Override public void onReceivedError(WebView view,WebResourceRequest req,WebResourceError err) {
                if (req.isForMainFrame()) {
                    failed=true;
                    status.setText("Page unavailable · try Web Home or Reload");
                }
            }
        });
        root.addView(web,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        if (state!=null) {
            selected=state.getString("selected", TV);
            if (web.restoreState(state)==null) navigate(selected);
        } else navigate(TV);
    }

    private int dp(int n) { return Math.round(n*getResources().getDisplayMetrics().density); }
    private Button button(String text,Runnable action) {
        Button b=new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setOnClickListener(v->action.run());
        return b;
    }
    private void navigate(String url) {
        selected=url; failed=false;
        web.loadUrl(url); web.requestFocus();
    }
    private boolean handleNavigation(Uri uri) {
        String scheme=uri.getScheme(), h=uri.getHost();
        if ("https".equalsIgnoreCase(scheme) && h!=null) {
            h=h.toLowerCase(java.util.Locale.ROOT);
            if (h.equals("youtube.com") || h.endsWith(".youtube.com") ||
                h.equals("accounts.google.com") || h.equals("consent.google.com") ||
                h.equals("youtu.be") || h.equals("yt.be")) return false;
            Toast.makeText(this,"External link not opened",Toast.LENGTH_SHORT).show();
        }
        return true;
    }
    private String describe(Uri uri) {
        String h=uri.getHost(), p=uri.getPath();
        if (h==null) return "Page unavailable";
        if (h.equals("accounts.google.com")) return "Google sign-in";
        if (p!=null && p.startsWith("/tv")) return "Official TV web page";
        return "Official web page · "+h;
    }
    private void toggleBar(boolean show) {
        bar.setVisibility(show?View.VISIBLE:View.GONE);
        if (show) bar.getChildAt(0).requestFocus(); else web.requestFocus();
    }
    private void showHelp() {
        new AlertDialog.Builder(this).setTitle("Home feed test")
            .setMessage("TV Home opens YouTube's live TV web page. If YouTube offers device activation, follow its on-screen instructions on your phone. If the TV page redirects or fails, try Web Home. Some Android WebViews cannot sign in.\n\nUse the remote directional buttons. Menu restores the toolbar. No SmartTube code, feed filtering, ad blocking or SHINING renderer is included in this first experiment.")
            .setPositiveButton("OK",(d,w)->web.requestFocus()).show();
    }
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getKeyCode()==KeyEvent.KEYCODE_MENU && e.getAction()==KeyEvent.ACTION_UP) {
            toggleBar(bar.getVisibility()!=View.VISIBLE); return true;
        }
        return super.dispatchKeyEvent(e);
    }
    @Override public void onBackPressed() {
        if (bar.getVisibility()!=View.VISIBLE) { toggleBar(true); return; }
        if (web.canGoBack()) { web.goBack(); return; }
        super.onBackPressed();
    }
    @Override protected void onPause() {
        super.onPause(); web.onPause(); CookieManager.getInstance().flush();
    }
    @Override protected void onResume() { super.onResume(); if(web!=null) web.onResume(); }
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out); out.putString("selected",selected); web.saveState(out);
    }
    @Override protected void onDestroy() {
        if(web!=null) { web.stopLoading(); ((LinearLayout)web.getParent()).removeView(web); web.destroy(); }
        super.onDestroy();
    }
}
