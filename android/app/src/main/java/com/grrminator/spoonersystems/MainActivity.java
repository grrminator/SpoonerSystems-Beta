package com.grrminator.spoonersystems;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Android port of Spooner Systems (by CitizenSpooner, used with permission).
 *
 * 1. Copies his files (app/, server/, keybinds/ ...) out of the APK into app storage.
 * 2. Runs his own service (server/dash_server.pyc, unchanged) in Python 3.13 via android_main.py.
 * 3. Shows his dashboard page in a WebView, with bridge.js standing in for the Windows app.
 */
public class MainActivity extends Activity {
    static final String TAG = "SpoonerAndroid";
    static final String BASE = "http://127.0.0.1:7820/";
    /** Where ship hologram models are fetched from the first time the dash shows them (then kept on the device). */
    static final String MODELS_URL = "https://raw.githubusercontent.com/grrminator/SpoonerSystems-Beta/main/models/holo/";
    /** Spooner's page is designed for at least 960 x 540; smaller screens get a scaled-down 540-high page. */
    static final int MIN_PAGE_HEIGHT = 540;
    /** Spooner's 3D views render at most 1.5 x page pixels (setPixelRatio(Math.min(1.5, ...)) in ship3d.js / pilot3d.js). */
    static final float SPOONER_3D_CAP = 1.5f;
    /** Physical pixels per page pixel when the page is zoomed to fit (0 = not zoomed). */
    private volatile float trueDpr = 0;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout frame;
    private TextView splash;
    private TextView gear;
    private WebView web;
    private String bridgeJs = "";
    private File root, mirror;
    private PyObject androidMain;
    private volatile RelayClient relay;
    private volatile String relayStatus = "Not connected";
    private final Set<String> pressable = new HashSet<>();
    /** Last diagnostic lines (3D flicker checks etc.), shown in the gear menu and shareable. */
    private final java.util.ArrayDeque<String> diag = new java.util.ArrayDeque<>();

    private void addDiag(String line) {
        String t = new java.text.SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new java.util.Date()) + " " + line;
        synchronized (diag) {
            diag.addLast(t);
            while (diag.size() > 80) diag.removeFirst();
        }
    }

    private String diagText() {
        synchronized (diag) { return String.join("\n", diag); }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.rgb(6, 14, 22));
        splash = new TextView(this);
        splash.setTextColor(Color.rgb(95, 216, 245));
        splash.setTextSize(18);
        splash.setGravity(Gravity.CENTER);
        splash.setText("Starting Spooner Systems…");
        frame.addView(splash, new FrameLayout.LayoutParams(-1, -1));
        setContentView(frame);
        hideSystemBars();

        new Thread(this::start, "spooner-start").start();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    private void status(String s) {
        Log.i(TAG, s);
        ui.post(() -> splash.setText(s));
    }

    // ------------------------------------------------------------------ startup (background thread)

    private void start() {
        try {
            root = new File(getFilesDir(), "spooner");
            mirror = new File(getFilesDir(), "mirror");
            status("Preparing files…");
            prepareFiles(root);
            bridgeJs = readAsset("bridge.js");

            status("Starting Spooner's service…");
            if (!Python.isStarted()) Python.start(new AndroidPlatform(this));
            androidMain = Python.getInstance().getModule("android_main");
            androidMain.callAttr("run_in_thread", root.getAbsolutePath(), mirror.getAbsolutePath());
            loadPressable();
            if (prefs().getString("host", "").isEmpty()) ui.post(this::showRelaySettings);
            else startRelay();

            status("Waiting for the service…");
            long until = System.currentTimeMillis() + 90_000;
            while (System.currentTimeMillis() < until) {
                if (serviceUp()) { ui.post(this::showPage); return; }
                Thread.sleep(300);
            }
            status("Spooner's service didn't start. Check Logcat (tag python.stdout / python.stderr).");
        } catch (Throwable t) {
            Log.e(TAG, "startup failed", t);
            status("Startup failed: " + t);
        }
    }

    /** Copies assets/spooner into app storage once per installed APK version. Keeps his data/ (settings). */
    private void prepareFiles(File root) throws Exception {
        PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
        String stamp = pi.lastUpdateTime + "";
        File stampFile = new File(root, ".apk-stamp");
        if (stampFile.exists() && stamp.equals(readFile(stampFile))) return;
        copyAssetDir("spooner", root);
        try (OutputStream o = new FileOutputStream(stampFile)) { o.write(stamp.getBytes(StandardCharsets.UTF_8)); }
    }

    private void copyAssetDir(String asset, File dest) throws IOException {
        String[] kids = getAssets().list(asset);
        if (kids == null || kids.length == 0) {          // a file
            File parent = dest.getParentFile();
            if (parent != null) parent.mkdirs();
            try (InputStream in = getAssets().open(asset); OutputStream out = new FileOutputStream(dest)) {
                byte[] buf = new byte[1 << 16];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            }
            return;
        }
        dest.mkdirs();
        for (String k : kids) copyAssetDir(asset + "/" + k, new File(dest, k));
    }

    private boolean serviceUp() {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(BASE + "api/appver").openConnection();
            c.setConnectTimeout(500);
            c.setReadTimeout(1500);
            int code = c.getResponseCode();
            c.disconnect();
            return code == 200;
        } catch (IOException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ the relay (game PC connection)

    private SharedPreferences prefs() { return getSharedPreferences("relay", MODE_PRIVATE); }

    private synchronized void startRelay() {
        if (relay != null) { relay.stop(); relay = null; }
        SharedPreferences p = prefs();
        String host = p.getString("host", "").trim();
        if (host.isEmpty()) return;
        relay = new RelayClient(host, p.getInt("port", 50600), p.getString("token", ""), mirror,
                new File(getFilesDir(), "relay"), 50051, new RelayClient.Listener() {
            @Override public void onStatus(String text) { relayStatus = text; }
            @Override public void onGameRunning(boolean running) {
                try { if (androidMain != null) androidMain.callAttr("set_game_running", running, "LIVE"); }
                catch (Throwable t) { Log.w(TAG, "set_game_running failed", t); }
            }
            @Override public void onLog(String line) { Log.i(TAG, line); }
        });
        relay.start();
    }

    /**
     * Small gear in the bottom-left corner: opens the game PC connection settings.
     * Its colour is the connection light: teal = connected, orange = not connected, grey = not set up.
     */
    private void addGearButton() {
        float dp = getResources().getDisplayMetrics().density;
        gear = new TextView(this);
        gear.setText("\u2699");
        gear.setTextSize(20);
        gear.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        bg.setColor(Color.argb(170, 6, 14, 22));
        bg.setStroke((int) (1.5f * dp), Color.argb(140, 95, 216, 245));
        gear.setBackground(bg);
        gear.setAlpha(0.75f);
        gear.setContentDescription("Game PC connection settings");
        gear.setOnClickListener(v -> showRelaySettings());
        int size = (int) (40 * dp), margin = (int) (8 * dp);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.BOTTOM | Gravity.START);
        lp.setMargins(margin, margin, margin, margin);
        frame.addView(gear, lp);
        updateGear();
    }

    private void updateGear() {
        if (gear == null) return;
        RelayClient r = relay;
        int c = r == null ? Color.rgb(140, 150, 160)              // not set up
                : r.isConnected() ? Color.rgb(51, 209, 185)         // connected
                : Color.rgb(245, 170, 80);                          // trying / not reachable
        gear.setTextColor(c);
        ui.postDelayed(this::updateGear, 2000);
    }

    // ------------------------------------------------------------------ 3D flicker fix (display side)
    //
    // Spooner draws its 3D views at 24-30 fps and skips the other screen refreshes on purpose. On some
    // phones (seen on a Galaxy Z Fold 4 at up to 120 Hz) the browser then sometimes shows an OLDER buffered
    // frame of the 3D canvas on a skipped refresh: the hologram snaps back a pixel and forward again,
    // which looks like flicker. Measured in a screen recording; not visible on Windows.
    //   hwlayer - draw the whole WebView into its own hardware layer, so the screen takes the current
    //             picture from there instead of straight from the canvas's buffers
    //   60hz    - ask the display for a steady 60 Hz while the dash is open
    //   off     - as before

    private String displayFix() { return prefs().getString("displayfix4", "off"); }

    @SuppressWarnings("deprecation")
    private void applyDisplayFix() {
        String m = displayFix();
        if (web != null)
            web.setLayerType(m.contains("hwlayer") ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE, null);
        try {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            int want = 0;                                             // 0 = let the phone decide
            if (m.contains("60hz")) {
                android.view.Display d = getWindowManager().getDefaultDisplay();
                android.view.Display.Mode cur = d.getMode();
                float best = Float.MAX_VALUE;
                for (android.view.Display.Mode md : d.getSupportedModes()) {
                    if (md.getPhysicalWidth() != cur.getPhysicalWidth() || md.getPhysicalHeight() != cur.getPhysicalHeight()) continue;
                    float diff = Math.abs(md.getRefreshRate() - 60f);
                    if (diff < best) { best = diff; want = md.getModeId(); }
                }
            }
            lp.preferredDisplayModeId = want;
            getWindow().setAttributes(lp);
            addDiag("display fix=" + m + " layer=" + (web != null ? web.getLayerType() : -1) + " modeId=" + want);
        } catch (Exception e) {
            Log.w(TAG, "display fix failed", e);
        }
    }

    /** The gear button and the phone's Back button open this; it also opens on first run. */
    private void showRelaySettings() {
        SharedPreferences p = prefs();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);

        TextView info = new TextView(this);
        info.setText("Connects to SpoonerRelay on your game PC (Game PC mode).\n"
                + "Use the same token and port as there.\n\nNow: " + relayStatus);
        EditText host = field("Game PC address (e.g. 192.168.10.50)", p.getString("host", ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText port = field("Relay port", String.valueOf(p.getInt("port", 50600)), InputType.TYPE_CLASS_NUMBER);
        EditText token = field("Shared token", p.getString("token", ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        Button test = new Button(this);
        test.setText("Test connection");
        test.setOnClickListener(v -> {
            String h = host.getText().toString().trim(), t = token.getText().toString().trim();
            int pt = parsePort(port.getText().toString());
            test.setEnabled(false);
            test.setText("Testing…");
            new Thread(() -> {
                boolean ok = RelayClient.test(h, pt, t);
                ui.post(() -> {
                    test.setEnabled(true);
                    test.setText("Test connection");
                    Toast.makeText(this, ok ? "Connected, and the token matches."
                            : "Couldn't connect. Check the address, port and token, that the relay runs on the game PC in Game PC mode, and its firewall rule.", Toast.LENGTH_LONG).show();
                });
            }).start();
        });
        String[] fixes = {"off", "ctx-noaa", "ctx-opaque", "ctx-nopdb", "ctx-hp", "ctx-noaa ctx-opaque", "steady"};
        String[] fixNames = {"off (default)", "test: no anti-aliasing", "test: solid background", "test: don't keep frame",
                "test: high-performance GPU", "test: no AA + solid background", "test: steady 30 fps"};
        Button glfix = new Button(this);
        final int[] fixIdx = {Math.max(0, java.util.Arrays.asList(fixes).indexOf(displayFix()))};
        glfix.setText("3D flicker fix: " + fixNames[fixIdx[0]] + "  (tap to change)");
        glfix.setOnClickListener(v -> {
            fixIdx[0] = (fixIdx[0] + 1) % fixes.length;
            p.edit().putString("displayfix4", fixes[fixIdx[0]]).apply();
            glfix.setText("3D flicker fix: " + fixNames[fixIdx[0]] + "  (tap to change)");
            applyDisplayFix();
            if (web != null) web.reload();          // the page reloads with the new setting
        });

        box.addView(info);
        box.addView(host);
        box.addView(port);
        box.addView(token);
        box.addView(test);
        box.addView(glfix);

        TextView diagTitle = new TextView(this);
        diagTitle.setText("\nDiagnostics (newest last):");
        TextView diagView = new TextView(this);
        String dt = diagText();
        diagView.setText(dt.isEmpty() ? "(nothing yet - open a screen with a hologram and wait 10 s)" : dt);
        diagView.setTextSize(11);
        diagView.setTypeface(android.graphics.Typeface.MONOSPACE);
        diagView.setTextIsSelectable(true);
        Button share = new Button(this);
        share.setText("Share diagnostics");
        share.setOnClickListener(v -> {
            String text = "Spooner Systems for Android - diagnostics\n"
                    + "Device: " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL + ", Android " + android.os.Build.VERSION.RELEASE + "\n"
                    + "Connection: " + relayStatus + "\n3D fix: " + displayFix() + "\n\n" + diagText();
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_SUBJECT, "Spooner Android diagnostics");
            send.putExtra(Intent.EXTRA_TEXT, text);
            startActivity(Intent.createChooser(send, "Share diagnostics"));
        });
        box.addView(diagTitle);
        box.addView(diagView);
        box.addView(share);

        new AlertDialog.Builder(this)
                .setTitle("Game PC connection")
                .setView(wrapScroll(box))
                .setPositiveButton("Save & connect", (d, w) -> {
                    String t = token.getText().toString().trim();
                    if (t.length() < 16) { Toast.makeText(this, "The token must be at least 16 characters.", Toast.LENGTH_LONG).show(); return; }
                    p.edit().putString("host", host.getText().toString().trim())
                            .putInt("port", parsePort(port.getText().toString()))
                            .putString("token", t).apply();
                    new Thread(this::startRelay).start();
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private View wrapScroll(View v) {
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(v);
        return sv;
    }

    private EditText field(String hint, String value, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setInputType(type);
        e.setSingleLine(true);
        return e;
    }

    private static int parsePort(String s) {
        try { int v = Integer.parseInt(s.trim()); return v >= 1024 && v <= 65535 ? v : 50600; } catch (Exception e) { return 50600; }
    }

    /** Same allow-list as the Windows app: server/pressable.json (Keys.Allowed if unreadable). */
    private void loadPressable() {
        try {
            JSONArray a = new JSONObject(readFile(new File(root, "server/pressable.json"))).getJSONArray("actions");
            for (int i = 0; i < a.length(); i++) pressable.add(a.getString(i));
        } catch (Exception e) {
            Log.w(TAG, "pressable.json unreadable", e);
        }
    }

    // ------------------------------------------------------------------ the page

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void showPage() {
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        web.setBackgroundColor(Color.rgb(6, 14, 22));
        applyDisplayFix();
        web.addJavascriptInterface(new Host(), "AndroidHost");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if ("127.0.0.1".equals(u.getHost()) && u.getPath() != null && "GET".equals(req.getMethod())) {
                    if (u.getPath().equals("/api/models")) return modelList();
                    // The ship viewer asks for models/<ship>.glb (his service maps /models/ to models/holo/);
                    // the tour's preload asks for models/holo/<ship>.glb. Both end up in models/holo/.
                    if (u.getPath().startsWith("/models/") && u.getPath().endsWith(".glb")) return model(u.getLastPathSegment());
                }
                // Put bridge.js in front of the page's own scripts: fetch his page and add one <script>.
                boolean page = "GET".equals(req.getMethod()) && "127.0.0.1".equals(u.getHost())
                        && (u.getPath() == null || u.getPath().equals("/") || u.getPath().endsWith(".html"));
                return page ? withBridge(u.toString()) : null;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                tellHost();
            }
        });
        frame.addView(web, new FrameLayout.LayoutParams(-1, -1));
        splash.setVisibility(View.GONE);
        addGearButton();
        web.loadUrl(BASE);
    }

    private WebResourceResponse withBridge(String url) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(2000);
            String type = c.getContentType();
            if (c.getResponseCode() != 200 || type == null || !type.startsWith("text/html")) { c.disconnect(); return null; }
            String html;
            try (InputStream in = c.getInputStream()) { html = new String(readAll(in), StandardCharsets.UTF_8); }
            c.disconnect();
            html = fitViewport(html);
            String tag = "<script>window.__spoonerGlFix=\"off\";window.__spoonerDisplayFix=" + JSONObject.quote(displayFix())
                    + ";window.__spoonerTrueDpr=" + (trueDpr > 0 ? String.format(Locale.ROOT, "%.4f", trueDpr) : "0") + ";" + bridgeJs + "</script>";
            int head = html.toLowerCase(Locale.ROOT).indexOf("<head>");
            html = head >= 0 ? html.substring(0, head + 6) + tag + html.substring(head + 6) : tag + html;
            return new WebResourceResponse("text/html", "utf-8", new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)));
        } catch (IOException e) {
            Log.w(TAG, "page fetch for bridge failed", e);
            return null;
        }
    }

    /**
     * His page asks for width=device-width. A phone on its side is only ~850 x 390 in web pixels, so the
     * dash (made for 960 x 540 and up) overflows. Give it a wider virtual screen that is 540 high and let
     * the WebView scale that down to fit. Screens that are already big enough are left alone.
     */
    private String fitViewport(String html) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float physW = Math.max(dm.widthPixels, dm.heightPixels), physH = Math.min(dm.widthPixels, dm.heightPixels);
        float hDp = physH / dm.density;
        if (hDp >= MIN_PAGE_HEIGHT) { trueDpr = 0; return html; }
        // Zoom the page so one page pixel = exactly SPOONER_3D_CAP phone pixels (but at least 540 page pixels
        // high). Spooner renders its 3D views at min(1.5, devicePixelRatio x scale); with the real ratio at 1.5
        // they come out 1:1 with the screen's pixels, like on a PC. Any other ratio means the screen resamples
        // them and the fine scanlines shimmer (the "flicker").
        float ratio = Math.min(SPOONER_3D_CAP, physH / MIN_PAGE_HEIGHT);
        int width = Math.round(physW / ratio);
        trueDpr = physW / width;
        return html.replaceFirst("<meta name=\"viewport\"[^>]*>",
                "<meta name=\"viewport\" content=\"width=" + width + ", user-scalable=no\">");
    }

    // ------------------------------------------------------------------ ship models, fetched on first use

    private final ConcurrentHashMap<String, Object> modelLocks = new ConcurrentHashMap<>();

    /** api/models: every ship in the index (models-index.txt), plus any already on the device. */
    private WebResourceResponse modelList() {
        Set<String> names = new java.util.TreeSet<>();
        for (String n : readFile(new File(root, "models-index.txt")).split("\n")) if (!n.trim().isEmpty()) names.add(n.trim());
        File[] have = new File(root, "models/holo").listFiles((d, n) -> n.endsWith(".glb"));
        if (have != null) for (File f : have) if (f.length() > 0) names.add(f.getName().substring(0, f.getName().length() - 4));
        if (names.isEmpty()) return null;                  // nothing known: let his service answer
        org.json.JSONArray a = new org.json.JSONArray(new ArrayList<>(names));
        String body = "{\"models\": " + a + "}";
        return new WebResourceResponse("application/json", "utf-8", new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * models/holo/<name>.glb: if it isn't on the device yet, download it once into his models/holo folder,
     * then let his own service send it (exactly as on Windows). Returning null = "load it normally".
     */
    private WebResourceResponse model(String file) {
        if (file == null || !file.matches("[a-z0-9_]+\\.glb")) {
            Log.w(TAG, "model request with an unexpected name: " + file);
            return null;
        }
        File dest = new File(root, "models/holo/" + file);
        Object lock = modelLocks.computeIfAbsent(file, k -> new Object());
        synchronized (lock) {
            if (dest.isFile() && dest.length() > 0) return null;
            File tmp = new File(dest.getPath() + ".part");
            String why = null;
            HttpURLConnection c = null;
            try {
                dest.getParentFile().mkdirs();
                c = (HttpURLConnection) new URL(MODELS_URL + file).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(60000);
                int code = c.getResponseCode();
                if (code != 200) why = "HTTP " + code + " from GitHub";
                else {
                    long total = 0;
                    try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
                        byte[] buf = new byte[1 << 16];
                        for (int n; (n = in.read(buf)) > 0; ) { out.write(buf, 0, n); total += n; }
                    }
                    byte[] magic = new byte[4];
                    try (InputStream in = new java.io.FileInputStream(tmp)) { if (in.read(magic) != 4) magic = new byte[4]; }
                    if (!new String(magic, StandardCharsets.US_ASCII).equals("glTF")) why = "the download isn't a 3D model (" + total + " bytes)";
                    else if (!tmp.renameTo(dest)) why = "couldn't save it on the device";
                    else Log.i(TAG, "model " + file + " downloaded (" + total / 1024 + " KB)");
                }
            } catch (IOException e) {
                why = e.getClass().getSimpleName() + ": " + e.getMessage();
            } finally {
                if (c != null) c.disconnect();
                tmp.delete();
            }
            if (why != null) {
                Log.w(TAG, "model " + file + " download failed: " + why);
                final String msg = "Ship model " + file + " didn't download: " + why;
                ui.post(() -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show());
            }
        }
        return null;
    }

    /** What the Windows app tells the page after it loads (TellHost in SpoonerSystems.cs), Android edition. */
    private void tellHost() {
        deliver("{\"type\":\"host\",\"mode\":\"edge\",\"pinned\":false,\"filled\":true,\"mirror\":false,"
                + "\"browser\":true,\"copy\":true,\"overlay\":false,\"ovsize\":\"m\",\"android\":true}");
    }

    /** Android -> page, like WebView2's PostWebMessageAsString. */
    void deliver(String json) {
        ui.post(() -> {
            if (web != null) web.evaluateJavascript("window.__spoonerHostDeliver&&window.__spoonerHostDeliver(" + JSONObject.quote(json) + ")", null);
        });
    }

    // ------------------------------------------------------------------ page -> Android (the Windows app's message handler)

    class Host {
        @JavascriptInterface
        public void post(String msg) {
            ui.post(() -> handle(msg));
        }
    }

    private void handle(String msg) {
        if (msg == null || msg.startsWith("mirror:")) return;          // pop-out mirroring: not on Android
        String type;
        JSONObject d;
        try { d = new JSONObject(msg); type = d.optString("type"); } catch (Exception e) { return; }
        switch (type) {
            case "copy": {                                                // same rules as CopyText(): short, no control chars
                String t = d.optString("text", "");
                if (t.isEmpty() || t.length() > 64) return;
                for (char ch : t.toCharArray()) if (Character.isISOControl(ch)) return;
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Spooner", t));
                break;
            }
            case "openurl": {                                             // same allow-list as UrlFrom()
                Uri u = Uri.parse(d.optString("url", ""));
                String h = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
                if ("https".equals(u.getScheme()) && (h.equals("id.twitch.tv") || h.equals("party.citizenspooner.com")))
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                break;
            }
            case "debug":                                                 // page log lines (incl. the 3D diagnostics)
                Log.i(TAG, "page: " + d.optString("t", msg));
                addDiag(d.optString("t", msg));
                break;
            case "quit":
                finish();
                break;
            case "press":
                onPress(d);
                break;
            default:
                Log.d(TAG, "page message not handled on Android: " + type);   // lock, pin, drag, fill, popout, overlay*, update-apply, debug ...
        }
    }

    /**
     * A dash button was tapped. Same checks as OnPress() in the Windows app, but instead of "is Star Citizen
     * the window in front here?" the key goes to the game PC, whose relay presses it only while Star Citizen
     * is in front there.
     */
    private void onPress(JSONObject d) {
        String action = d.optString("action", "");
        int hold = d.optInt("hold", 60);
        String why = null, keys = null;
        RelayClient r = relay;
        if (!pressable.isEmpty() && !pressable.contains(action)) why = "not an action the dash may press";
        else if (r == null || !r.keysConnected()) why = "not connected to the game PC (press Back for connection settings)";
        else if (!r.isGameRunning()) why = "Star Citizen isn't running on the game PC";
        else {
            JSONObject binds = d.optJSONObject("binds");
            keys = binds == null ? null : binds.optString("LIVE", null);
            if (keys == null || keys.isEmpty()) why = "no keyboard key for it in LIVE";
        }
        List<Integer> codes = why == null ? Keys.parse(keys) : null;
        if (why == null && codes == null) why = "the key '" + keys + "' is not one the dash knows how to press";
        final String fwhy = why, fkeys = keys;
        new Thread(() -> {
            String w = fwhy;
            boolean ok = false;
            if (w == null) {
                try { ok = Keys.press(r, codes, hold); } catch (InterruptedException ignored) { }
                if (!ok) w = "too quick - one press at a time";
            }
            Log.i(TAG, (ok ? "sent " : "did not send ") + action + (fkeys != null ? " (" + fkeys + ")" : "") + (ok ? " to the game PC" : " - " + w));
            deliver("{\"type\":\"pressed\",\"action\":" + JSONObject.quote(action) + ",\"ok\":" + ok
                    + ",\"why\":" + JSONObject.quote(w == null ? "" : w) + "}");
        }, "press").start();
    }

    // ------------------------------------------------------------------ helpers

    private String readAsset(String name) throws IOException {
        try (InputStream in = getAssets().open(name)) { return new String(readAll(in), StandardCharsets.UTF_8); }
    }

    private static String readFile(File f) {
        try (InputStream in = new java.io.FileInputStream(f)) { return new String(readAll(in), StandardCharsets.UTF_8).trim(); }
        catch (IOException e) { return ""; }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[1 << 16];
        for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
        return b.toByteArray();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        showRelaySettings();          // Back = game PC connection settings (the dashboard stays on screen)
    }

    @Override
    protected void onDestroy() {
        RelayClient r = relay;
        if (r != null) r.stop();
        super.onDestroy();
    }
}
