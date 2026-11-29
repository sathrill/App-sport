package app.carnet.entrainement;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import androidx.core.content.FileProvider;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.io.File;
import java.io.FileOutputStream;
import android.os.Vibrator;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.WebViewAssetLoader;

public class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private WebView web;
    private ValueCallback<Uri[]> fileCb;
    private Uri camUri;
    private static final int REQ_FILE = 42;

    private Uri cacheUri(String prefix, String ext) throws Exception {
        File f = File.createTempFile(prefix, ext, getCacheDir());
        return FileProvider.getUriForFile(this, getPackageName() + ".files", f);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.parseColor("#0c110f"));
        getWindow().setNavigationBarColor(Color.parseColor("#0c110f"));

        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);

        // Sert les fichiers embarqués (dossier web/) sous une adresse https locale, sans réseau.
        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return loader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (HOST.equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                return true;
            }
        });

        // Choix d'une photo : appareil photo ou galerie.
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                Intent pick = params.createIntent();
                Intent cam = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                try {
                    camUri = cacheUri("photo", ".jpg");
                    cam.putExtra(MediaStore.EXTRA_OUTPUT, camUri);
                    cam.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception e) { cam = null; camUri = null; }
                Intent chooser = Intent.createChooser(pick, "Photo du plat");
                if (cam != null) chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{cam});
                try { startActivityForResult(chooser, REQ_FILE); }
                catch (Exception e) { fileCb = null; return false; }
                return true;
            }
        });

        web.addJavascriptInterface(new Bridge(), "Android");

        if (state != null) web.restoreState(state);
        else web.loadUrl("https://" + HOST + "/assets/index.html");
        handleStravaReturn(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleStravaReturn(intent);
    }

    // Retour de l'autorisation Strava : carnet://localhost/strava?code=...
    private void handleStravaReturn(Intent intent) {
        if (intent == null || intent.getData() == null) return;
        Uri u = intent.getData();
        if (!"carnet".equals(u.getScheme())) return;
        final String code = u.getQueryParameter("code");
        final String err = u.getQueryParameter("error");
        if (code != null && !code.isEmpty()) stravaExchangeCode(code);
        else stravaCallback("auth", "", err != null ? "Autorisation refusée sur Strava." : "Retour Strava sans code.");
    }

    // ---------- Strava ----------
    private SharedPreferences stPrefs() { return getSharedPreferences("carnet", MODE_PRIVATE); }

    private void stravaCallback(final String kind, final String data, final String err) {
        final String js = "window.onStrava&&window.onStrava(" + JSONObject.quote(kind) + "," + JSONObject.quote(data) + "," + JSONObject.quote(err) + ")";
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript(js, null); });
    }

    private static String readAll(InputStream is) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192]; int n;
        while (is != null && (n = is.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toString("UTF-8");
    }

    private String stravaHttp(String method, String url, String form, String bearer) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer);
        if (form != null) {
            c.setDoOutput(true);
            c.setRequestProperty("content-type", "application/x-www-form-urlencoded");
            try (OutputStream os = c.getOutputStream()) { os.write(form.getBytes(StandardCharsets.UTF_8)); }
        }
        int code = c.getResponseCode();
        String resp = readAll(code < 400 ? c.getInputStream() : c.getErrorStream());
        if (code >= 400) {
            String msg = resp;
            try { msg = new JSONObject(resp).optString("message", resp); } catch (Exception ignored) { }
            if (code == 401) throw new Exception("Accès Strava refusé (" + msg + "). Reconnecte ton compte.");
            if (code == 429) throw new Exception("Trop de requêtes vers Strava, réessaie dans 15 minutes.");
            throw new Exception("Erreur Strava " + code + " : " + msg);
        }
        return resp;
    }

    private void stravaSaveTokens(JSONObject o) {
        SharedPreferences.Editor e = stPrefs().edit()
                .putString("stAccess", o.optString("access_token"))
                .putLong("stExpires", o.optLong("expires_at"));
        if (o.has("refresh_token")) e.putString("stRefresh", o.optString("refresh_token"));
        JSONObject a = o.optJSONObject("athlete");
        if (a != null) e.putString("stName", (a.optString("firstname") + " " + a.optString("lastname")).trim());
        e.apply();
    }

    private String enc(String v) throws Exception { return URLEncoder.encode(v, "UTF-8"); }

    private void stravaExchangeCode(final String code) {
        new Thread(() -> {
            try {
                String id = stPrefs().getString("stId", ""), sec = stPrefs().getString("stSecret", "");
                if (id.isEmpty() || sec.isEmpty()) throw new Exception("Identifiants de l'application Strava manquants.");
                String r = stravaHttp("POST", "https://www.strava.com/oauth/token",
                        "client_id=" + enc(id) + "&client_secret=" + enc(sec) + "&code=" + enc(code) + "&grant_type=authorization_code", null);
                JSONObject o = new JSONObject(r);
                stravaSaveTokens(o);
                stravaCallback("auth", stPrefs().getString("stName", ""), "");
            } catch (Exception e) {
                stravaCallback("auth", "", e.getMessage() == null ? "Erreur réseau." : e.getMessage());
            }
        }).start();
    }

    private String stravaToken() throws Exception {
        SharedPreferences p = stPrefs();
        String refresh = p.getString("stRefresh", "");
        if (refresh.isEmpty()) throw new Exception("Compte Strava non connecté.");
        if (System.currentTimeMillis() / 1000 < p.getLong("stExpires", 0) - 120) return p.getString("stAccess", "");
        String r = stravaHttp("POST", "https://www.strava.com/oauth/token",
                "client_id=" + enc(p.getString("stId", "")) + "&client_secret=" + enc(p.getString("stSecret", ""))
                        + "&grant_type=refresh_token&refresh_token=" + enc(refresh), null);
        JSONObject o = new JSONObject(r);
        stravaSaveTokens(o);
        return o.optString("access_token");
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_FILE || fileCb == null) return;
        Uri[] result = null;
        if (res == RESULT_OK) {
            if (data != null && data.getData() != null) result = new Uri[]{data.getData()};
            else if (camUri != null) result = new Uri[]{camUri};
        }
        fileCb.onReceiveValue(result);
        fileCb = null;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        // Ferme d'abord une fenêtre ou revient à l'accueil ; sinon met l'app en arrière-plan.
        web.evaluateJavascript("window.appBack ? window.appBack() : false", value -> {
            if (!"true".equals(value)) moveTaskToBack(true);
        });
    }

    private class Bridge {
        @JavascriptInterface
        public void share(String text) {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_TEXT, text);
                startActivity(Intent.createChooser(i, "Envoyer le carnet"));
            });
        }

        @JavascriptInterface
        public void keepAwake(boolean on) {
            runOnUiThread(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        @JavascriptInterface
        @SuppressWarnings("deprecation")
        public void vibrate(long ms) {
            Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (v == null) return;
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
            else v.vibrate(ms);
        }

        @JavascriptInterface
        public void shareImage(String dataUrl, String text) {
            runOnUiThread(() -> {
                try {
                    String b64 = dataUrl.substring(dataUrl.indexOf(',') + 1);
                    byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                    File f = File.createTempFile("plat", ".jpg", getCacheDir());
                    FileOutputStream os = new FileOutputStream(f);
                    os.write(bytes);
                    os.close();
                    Uri uri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".files", f);
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType("image/jpeg");
                    i.putExtra(Intent.EXTRA_STREAM, uri);
                    i.putExtra(Intent.EXTRA_TEXT, text);
                    i.setClipData(ClipData.newRawUri("plat", uri));
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(i, "Envoyer le plat à Claude"));
                } catch (Exception e) {
                    share(text);
                }
            });
        }

        // Analyse automatique des photos de repas avec l'API Claude (clé de l'utilisateur, gardée sur le téléphone).
        private SharedPreferences prefs() { return getSharedPreferences("carnet", MODE_PRIVATE); }

        @JavascriptInterface
        public boolean hasKey() { return prefs().getString("apiKey", "").length() > 0; }

        @JavascriptInterface
        public void setKey(String key) { prefs().edit().putString("apiKey", key == null ? "" : key.trim()).apply(); }

        @JavascriptInterface
        public void analyze(final String id, final String dataUrl, final String prompt) {
            final String key = prefs().getString("apiKey", "");
            new Thread(() -> {
                String text = "", err = "";
                try {
                    if (key.isEmpty()) throw new Exception("Aucune clé API enregistrée.");
                    String b64 = dataUrl.substring(dataUrl.indexOf(',') + 1);
                    JSONObject img = new JSONObject().put("type", "image").put("source",
                            new JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", b64));
                    JSONObject txt = new JSONObject().put("type", "text").put("text", prompt);
                    JSONObject body = new JSONObject().put("model", "claude-sonnet-5-5").put("max_tokens", 500)
                            .put("messages", new JSONArray().put(new JSONObject().put("role", "user")
                                    .put("content", new JSONArray().put(img).put(txt))));
                    HttpURLConnection c = (HttpURLConnection) new URL("https://api.anthropic.com/v1/messages").openConnection();
                    c.setRequestMethod("POST");
                    c.setConnectTimeout(20000);
                    c.setReadTimeout(60000);
                    c.setDoOutput(true);
                    c.setRequestProperty("content-type", "application/json");
                    c.setRequestProperty("x-api-key", key);
                    c.setRequestProperty("anthropic-version", "2023-06-01");
                    try (OutputStream os = c.getOutputStream()) { os.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
                    int code = c.getResponseCode();
                    InputStream is = code < 400 ? c.getInputStream() : c.getErrorStream();
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192]; int n;
                    while (is != null && (n = is.read(buf)) > 0) bo.write(buf, 0, n);
                    String resp = bo.toString("UTF-8");
                    if (code >= 400) {
                        String msg = resp;
                        try { msg = new JSONObject(resp).getJSONObject("error").getString("message"); } catch (Exception ignored) { }
                        throw new Exception((code == 401 ? "Clé API refusée. " : "Erreur " + code + ". ") + msg);
                    }
                    JSONArray content = new JSONObject(resp).getJSONArray("content");
                    for (int i = 0; i < content.length(); i++) {
                        JSONObject part = content.getJSONObject(i);
                        if ("text".equals(part.optString("type"))) text += part.optString("text");
                    }
                } catch (Exception e) {
                    err = e.getMessage() == null ? "Erreur réseau." : e.getMessage();
                }
                final String js = "window.onAnalyse&&window.onAnalyse(" + JSONObject.quote(id) + "," + JSONObject.quote(text) + "," + JSONObject.quote(err) + ")";
                runOnUiThread(() -> web.evaluateJavascript(js, null));
            }).start();
        }

        @JavascriptInterface
        public String stravaInfo() {
            SharedPreferences p = prefs();
            try {
                return new JSONObject()
                        .put("app", p.getString("stId", "").length() > 0 && p.getString("stSecret", "").length() > 0)
                        .put("clientId", p.getString("stId", ""))
                        .put("connected", p.getString("stRefresh", "").length() > 0)
                        .put("name", p.getString("stName", "")).toString();
            } catch (Exception e) { return "{}"; }
        }

        @JavascriptInterface
        public void stravaSetApp(String id, String secret) {
            prefs().edit().putString("stId", id == null ? "" : id.trim()).putString("stSecret", secret == null ? "" : secret.trim()).apply();
        }

        @JavascriptInterface
        public void stravaOpenAuth() { openAuth("carnet://localhost/strava"); }

        // Variante sans retour automatique : Strava renvoie vers http://localhost, l'adresse est recopiée dans l'app.
        @JavascriptInterface
        public void stravaOpenAuthWeb() { openAuth("http://localhost/exchange_token"); }

        private void openAuth(String redirect) {
            String id = prefs().getString("stId", "");
            Uri u = Uri.parse("https://www.strava.com/oauth/authorize").buildUpon()
                    .appendQueryParameter("client_id", id)
                    .appendQueryParameter("redirect_uri", redirect)
                    .appendQueryParameter("response_type", "code")
                    .appendQueryParameter("approval_prompt", "auto")
                    .appendQueryParameter("scope", "read,activity:read_all").build();
            runOnUiThread(() -> { try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { } });
        }

        @JavascriptInterface
        public void stravaCode(String codeOrUrl) {
            String code = codeOrUrl == null ? "" : codeOrUrl.trim();
            int i = code.indexOf("code=");
            if (i >= 0) { code = code.substring(i + 5); int j = code.indexOf('&'); if (j >= 0) code = code.substring(0, j); }
            if (code.isEmpty()) { stravaCallback("auth", "", "Aucun code trouvé."); return; }
            stravaExchangeCode(code);
        }

        @JavascriptInterface
        public void stravaFetch(final long after) {
            new Thread(() -> {
                try {
                    String tok = stravaToken();
                    JSONArray all = new JSONArray();
                    for (int page = 1; page <= 10; page++) {
                        String r = stravaHttp("GET", "https://www.strava.com/api/v3/athlete/activities?per_page=100&page=" + page + "&after=" + after, null, tok);
                        JSONArray a = new JSONArray(r);
                        for (int k = 0; k < a.length(); k++) all.put(a.get(k));
                        if (a.length() < 100) break;
                    }
                    stravaCallback("acts", all.toString(), "");
                } catch (Exception e) {
                    stravaCallback("acts", "", e.getMessage() == null ? "Erreur réseau." : e.getMessage());
                }
            }).start();
        }

        @JavascriptInterface
        public void stravaLogout() {
            prefs().edit().remove("stAccess").remove("stRefresh").remove("stExpires").remove("stName").apply();
        }

        @JavascriptInterface
        public void copy(String text) {
            runOnUiThread(() -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Carnet", text));
            });
        }
    }
}
