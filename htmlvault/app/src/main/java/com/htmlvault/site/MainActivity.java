package com.htmlvault.site;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * The whole app: one WebView, no UI chrome, and a site that only exists in RAM.
 *
 * <p>Startup order matters - {@code assets/site.c} is decrypted by native code
 * that first pulls one key share out of every {@code libvault_s###.so}, so the
 * vault is opened on a worker thread and the WebView is created afterwards.
 */
public class MainActivity extends Activity {

    private static final int BACKGROUND = 0xFF101014;
    private static final int FOREGROUND = 0xFFE8E8EC;
    private static final int ACCENT = 0xFF6EE7D2;

    private FrameLayout root;
    private TextView status;
    private WebView webView;
    private VaultSite site;
    private volatile boolean finished;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        root = new FrameLayout(this);
        root.setBackgroundColor(BACKGROUND);

        status = new TextView(this);
        status.setText("…");
        status.setTextColor(FOREGROUND);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        FrameLayout.LayoutParams centered = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        centered.gravity = Gravity.CENTER;
        root.addView(status, centered);

        setContentView(root);
        WebView.setWebContentsDebuggingEnabled(false);

        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                openVault();
            }
        }, "vault-open");
        worker.start();
    }

    private void openVault() {
        try {
            final VaultSite opened = VaultSite.open(getApplicationContext());
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (!finished) {
                        showSite(opened);
                    }
                }
            });
        } catch (final Throwable t) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (!finished) {
                        showError(t);
                    }
                }
            });
        }
    }

    private void showSite(VaultSite opened) {
        this.site = opened;
        root.removeAllViews();
        try {
            webView = new WebView(this);
        } catch (Throwable t) {
            showError(t);
            return;
        }
        configure(webView.getSettings());
        webView.setBackgroundColor(BACKGROUND);
        webView.setWebViewClient(new VaultWebViewClient());
        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        webView.loadUrl(VaultSite.BASE_URL + opened.entryPath());
    }

    private void configure(WebSettings settings) {
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setTextZoom(100);
        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        if (webView != null) {
            cookies.setAcceptThirdPartyCookies(webView, true);
        }
    }

    private void showError(Throwable t) {
        root.removeAllViews();
        TextView text = new TextView(this);
        int pad = dp(20);
        text.setPadding(pad, pad, pad, pad);
        text.setTextColor(FOREGROUND);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        text.setTextIsSelectable(true);
        text.setLineSpacing(0f, 1.25f);

        StringBuilder sb = new StringBuilder();
        sb.append("Сейф не открылся\n\n");
        sb.append(t.getClass().getSimpleName()).append(": ")
                .append(String.valueOf(t.getMessage())).append("\n\n");
        String loadError = VaultNative.loadError();
        if (loadError != null) {
            sb.append("Загрузка библиотек: ").append(loadError).append('\n');
        }
        sb.append("Ключевых библиотек загружено: ").append(VaultNative.loadedShareCount()).append('\n');
        try {
            if (VaultNative.isCoreLoaded()) {
                sb.append("Нативная ошибка: ").append(VaultNative.nativeLastError()).append('\n');
            }
        } catch (Throwable ignored) {
            // the native side is not available, there is nothing more to report
        }
        if (site != null) {
            sb.append("Файлов в сейфе: ").append(site.fileCount()).append('\n');
        }
        text.setText(sb.toString());

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BACKGROUND);
        scroll.addView(text, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
        }
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            webView.onPause();
        }
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        finished = true;
        if (webView != null) {
            root.removeView(webView);
            webView.stopLoading();
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    /** Serves the vault, lets everything else go wherever the site wants. */
    private final class VaultWebViewClient extends WebViewClient {

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            Uri uri = request == null ? null : request.getUrl();
            if (uri == null || site == null) {
                return null;
            }
            if (VaultSite.HOST.equalsIgnoreCase(uri.getHost())) {
                return site.respond(uri);
            }
            return null;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request == null ? null : request.getUrl();
            if (uri == null) {
                return false;
            }
            String scheme = uri.getScheme();
            if (scheme == null || scheme.equals("http") || scheme.equals("https")) {
                return false;
            }
            // tel:, mailto:, geo:, intent: ... hand over to the system, never crash
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
            } catch (Throwable ignored) {
                // no activity can handle it - simply ignore the click
            }
            return true;
        }
    }
}
