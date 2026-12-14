package fr.enzo.capeinvisible;

import android.Manifest;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.webkit.WebViewAssetLoader;

import java.io.IOException;
import java.io.OutputStream;

/**
 * Affiche l'app web de la cape (incluse dans l'APK) dans une WebView.
 * Les fichiers sont servis depuis https://appassets.androidplatform.net,
 * une origine sécurisée : la caméra et les modules JavaScript y fonctionnent.
 */
public class MainActivity extends Activity {
    private static final String START_URL = "https://appassets.androidplatform.net/assets/index.html";
    private static final int PERMISSIONS_REQUEST = 1;

    private WebView webView;
    private PermissionRequest pendingRequest;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        final WebViewAssetLoader assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        webView = new WebView(this);
        webView.setBackgroundColor(0xFF0B0D12);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                // Les liens externes s'ouvrent dans le navigateur.
                Uri url = request.getUrl();
                if ("appassets.androidplatform.net".equals(url.getHost())) return false;
                startActivity(new Intent(Intent.ACTION_VIEW, url));
                return true;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(PermissionRequest request) {
                runOnUiThread(() -> handlePermissionRequest(request));
            }
        });

        webView.addJavascriptInterface(new Bridge(), "CapeAndroid");
        setContentView(webView);
        webView.loadUrl(START_URL);
    }

    /** La page demande la caméra ou le micro : on demande d'abord la permission Android. */
    private void handlePermissionRequest(PermissionRequest request) {
        boolean needsCamera = false;
        boolean needsMic = false;
        for (String r : request.getResources()) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) needsCamera = true;
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) needsMic = true;
        }
        boolean cameraOk = !needsCamera || granted(Manifest.permission.CAMERA);
        boolean micOk = !needsMic || granted(Manifest.permission.RECORD_AUDIO);
        if (cameraOk && micOk) {
            request.grant(request.getResources());
            return;
        }
        pendingRequest = request;
        java.util.List<String> ask = new java.util.ArrayList<>();
        if (!cameraOk) ask.add(Manifest.permission.CAMERA);
        if (!micOk) ask.add(Manifest.permission.RECORD_AUDIO);
        requestPermissions(ask.toArray(new String[0]), PERMISSIONS_REQUEST);
    }

    private boolean granted(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != PERMISSIONS_REQUEST || pendingRequest == null) return;
        java.util.List<String> allowed = new java.util.ArrayList<>();
        for (String r : pendingRequest.getResources()) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r) && granted(Manifest.permission.CAMERA)) allowed.add(r);
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r) && granted(Manifest.permission.RECORD_AUDIO)) allowed.add(r);
        }
        if (allowed.isEmpty()) pendingRequest.deny();
        else pendingRequest.grant(allowed.toArray(new String[0]));
        pendingRequest = null;
    }

    @Override
    protected void onPause() {
        super.onPause();
        webView.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        webView.onResume();
    }

    @Override
    protected void onDestroy() {
        webView.destroy();
        super.onDestroy();
    }

    /**
     * Reçoit une photo ou une vidéo de la page (en morceaux base64),
     * l'enregistre dans la galerie puis ouvre le menu de partage (WhatsApp…).
     */
    private class Bridge {
        private OutputStream out;
        private Uri uri;
        private String mime;

        @JavascriptInterface
        public synchronized boolean begin(String name, String mimeType) {
            try {
                close();
                mime = mimeType;
                boolean video = mimeType.startsWith("video/");
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
                values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                        (video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES) + "/Cape invisible");
                values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                Uri collection = video
                        ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                        : MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                ContentResolver resolver = getContentResolver();
                uri = resolver.insert(collection, values);
                out = resolver.openOutputStream(uri);
                return out != null;
            } catch (Exception e) {
                close();
                return false;
            }
        }

        @JavascriptInterface
        public synchronized boolean append(String base64) {
            try {
                out.write(Base64.decode(base64, Base64.DEFAULT));
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public synchronized boolean finish(boolean share) {
            if (out == null || uri == null) return false;
            final Uri saved = uri;
            final String type = mime;
            try {
                out.close();
                out = null;
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.IS_PENDING, 0);
                getContentResolver().update(saved, values, null, null);
            } catch (IOException e) {
                close();
                return false;
            }
            uri = null;
            runOnUiThread(() -> {
                Toast.makeText(MainActivity.this, "Enregistré dans la galerie", Toast.LENGTH_SHORT).show();
                if (share) {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType(type);
                    send.putExtra(Intent.EXTRA_STREAM, saved);
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(send, "Partager"));
                }
            });
            return true;
        }

        private void close() {
            try {
                if (out != null) out.close();
            } catch (IOException ignored) {
            }
            if (uri != null) getContentResolver().delete(uri, null, null);
            out = null;
            uri = null;
        }
    }
}
