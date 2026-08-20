package com.termux.codeviewtabs;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;

public class MainActivity extends Activity {

    // Change this if your code-server listens on a different port.
    private static final String BASE_URL = "http://127.0.0.1:8080";
    private static final long RETRY_MS = 2000;

    private static final String WAIT_PAGE =
        "<html><body style='background:#1e1e1e;color:#ccc;font-family:sans-serif;" +
        "display:flex;align-items:center;justify-content:center;height:100vh;margin:0'>" +
        "<div style='text-align:center'><h2>Waiting for code-server&hellip;</h2>" +
        "<p>Start it in Termux, this app retries automatically.</p></div></body></html>";

    private static final String PREFS = "codeview";
    private static final String KEY_WORKSPACES = "workspaces"; // newline-separated
    private static final String KEY_LAST = "last";

    private LinearLayout tabBar;
    private FrameLayout container;
    private SharedPreferences prefs;
    private final HashMap<String, WebView> views = new HashMap<>(); // "" = default workspace
    private String current = "";
    private final Handler handler = new Handler(Looper.getMainLooper());

    private boolean isRemoteWorkspace(String key) {
        return key != null && (key.startsWith("http://") || key.startsWith("https://"));
    }

    private String urlFor(String key) {
        if (key.isEmpty()) return BASE_URL;
        if (isRemoteWorkspace(key)) return key;
        return BASE_URL + "/?folder=" + Uri.encode(key);
    }

    private ArrayList<String> loadWorkspaces() {
        String raw = prefs.getString(KEY_WORKSPACES, "");
        ArrayList<String> list = new ArrayList<>();
        for (String w : raw.split("\n")) if (!w.trim().isEmpty()) list.add(w.trim());
        return list;
    }

    private void saveWorkspaces(ArrayList<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String w : list) { if (sb.length() > 0) sb.append('\n'); sb.append(w); }
        prefs.edit().putString(KEY_WORKSPACES, sb.toString()).apply();
    }

    private static String shortName(String path) {
        String p = path.trim();
        if (p.isEmpty()) return p;
        if (p.startsWith("http://") || p.startsWith("https://")) {
            Uri uri = Uri.parse(p);
            String pathPart = uri.getPath();
            if (pathPart != null && !pathPart.isEmpty()) {
                String clean = pathPart.replaceAll("^/+", "").replaceAll("/+$", "");
                String[] parts = clean.split("/");
                if (parts.length >= 2) return parts[parts.length - 2] + "/" + parts[parts.length - 1];
                if (parts.length == 1) return parts[0];
            }
            return uri.getLastPathSegment() != null ? uri.getLastPathSegment() : p;
        }
        p = p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
        int i = p.lastIndexOf('/');
        return i >= 0 ? p.substring(i + 1) : p;
    }

    private String normalizeWorkspaceInput(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) return "";

        if (value.startsWith("git@github.com:")) {
            value = "https://github.com/" + value.substring("git@github.com:".length());
        } else if (value.startsWith("github.com/")) {
            value = "https://" + value;
        } else if (value.startsWith("www.github.com/")) {
            value = "https://" + value;
        } else if (value.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) {
            value = "https://github.com/" + value;
        }

        if (value.startsWith("http://") || value.startsWith("https://")) {
            return value.replaceAll("\\.git$", "").replaceAll("/?$", "");
        }
        return value;
    }

    private String ensureGitHubRepoWorkspace(String githubUrl) {
        Uri uri = Uri.parse(githubUrl);
        String host = uri.getHost();
        if (host == null || !(host.equals("github.com") || host.equals("www.github.com"))) {
            return githubUrl;
        }

        String[] parts = uri.getPath() == null ? new String[0] : uri.getPath().split("/");
        if (parts.length < 3) return githubUrl;

        String owner = parts[1];
        String repo = parts[2].replace(".git", "");
        if (owner.isEmpty() || repo.isEmpty()) return githubUrl;

        File root = new File("/data/data/com.termux/files/home/codeview-github");
        File repoDir = new File(root, owner + "/" + repo);
        if (!repoDir.exists()) {
            root.mkdirs();
            String gitBin = new File("/data/data/com.termux/files/usr/bin/git").exists()
                ? "/data/data/com.termux/files/usr/bin/git"
                : "git";
            String cloneUrl = githubUrl.replace(".git", "") + ".git";
            try {
                ProcessBuilder pb = new ProcessBuilder(gitBin, "clone", "--depth", "1", cloneUrl, repoDir.getAbsolutePath());
                pb.redirectErrorStream(true);
                Process p = pb.start();
                BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
                String line;
                while ((line = br.readLine()) != null) { /* consume output */ }
                int code = p.waitFor();
                if (code != 0) {
                    repoDir = new File(root, owner + "/" + repo);
                    if (!repoDir.exists()) {
                        return githubUrl;
                    }
                }
            } catch (Exception ignored) {
                return githubUrl;
            }
        }
        return repoDir.getAbsolutePath();
    }

    private int dp(int v) {
        return (int) (getResources().getDisplayMetrics().density * v + 0.5f);
    }

    private void rebuildTabs() {
        tabBar.removeAllViews();
        addTab("Home", "");
        for (String w : loadWorkspaces()) addTab(shortName(w), w);

        TextView github = makeTabView(" GitHub ");
        github.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { promptAddGitHubRepo(); }
        });
        tabBar.addView(github);

        TextView plus = makeTabView(" + ");
        plus.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { promptAddWorkspace(); }
        });
        tabBar.addView(plus);
    }

    private TextView makeTabView(String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setSingleLine(true);
        tv.setTextColor(Color.parseColor("#cccccc"));
        tv.setTextSize(14);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(14), 0, dp(14), 0);
        tv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return tv;
    }

    private void addTab(String label, final String key) {
        TextView tv = makeTabView(label);
        tv.setTag(key);
        tv.setBackgroundColor(key.equals(current) ? Color.parseColor("#3c3c3c") : Color.TRANSPARENT);
        tv.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { selectTab(key); }
        });
        if (!key.isEmpty()) {
            tv.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) { confirmRemove(key); return true; }
            });
        }
        tabBar.addView(tv);
    }

    private void updateTabHighlight() {
        for (int i = 0; i < tabBar.getChildCount(); i++) {
            View c = tabBar.getChildAt(i);
            Object tag = c.getTag();
            if (tag instanceof String) {
                c.setBackgroundColor(tag.equals(current) ? Color.parseColor("#3c3c3c") : Color.TRANSPARENT);
            }
        }
    }

    private void selectTab(String key) {
        current = key;
        prefs.edit().putString(KEY_LAST, key).apply();
        for (int i = 0; i < container.getChildCount(); i++) {
            container.getChildAt(i).setVisibility(View.GONE);
        }
        WebView v = views.get(key);
        if (v == null) {
            v = createWebView(key);
            views.put(key, v);
            container.addView(v, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            v.loadUrl(urlFor(key));
        }
        v.setVisibility(View.VISIBLE);
        updateTabHighlight();
    }

    private void confirmRemove(final String key) {
        new AlertDialog.Builder(this)
            .setTitle("Close workspace")
            .setMessage(key)
            .setPositiveButton("Remove", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    ArrayList<String> ws = loadWorkspaces();
                    ws.remove(key);
                    saveWorkspaces(ws);
                    WebView v = views.remove(key);
                    if (v != null) { container.removeView(v); v.destroy(); }
                    rebuildTabs();
                    if (key.equals(current)) selectTab("");
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void promptAddWorkspace() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("/data/data/com.termux/files/home/myproject");
        new AlertDialog.Builder(this)
            .setTitle("Folder path (as seen by code-server)")
            .setView(input)
            .setPositiveButton("Open", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    String path = input.getText().toString().trim();
                    if (path.isEmpty()) return;
                    ArrayList<String> ws = loadWorkspaces();
                    if (!ws.contains(path)) { ws.add(path); saveWorkspaces(ws); }
                    rebuildTabs();
                    selectTab(path);
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void promptAddGitHubRepo() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("owner/repo or https://github.com/owner/repo");
        new AlertDialog.Builder(this)
            .setTitle("Open GitHub repo in code-server")
            .setView(input)
            .setPositiveButton("Open", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    String raw = input.getText().toString();
                    String workspace = normalizeWorkspaceInput(raw);
                    if (workspace.isEmpty()) return;
                    if (workspace.startsWith("http://") || workspace.startsWith("https://")) {
                        workspace = ensureGitHubRepoWorkspace(workspace);
                    }
                    ArrayList<String> ws = loadWorkspaces();
                    if (!ws.contains(workspace)) { ws.add(workspace); saveWorkspaces(ws); }
                    rebuildTabs();
                    selectTab(workspace);
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private WebView createWebView(final String key) {
        WebView web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        s.setSupportZoom(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);

        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri url = req.getUrl();
                String host = url.getHost();
                if (isRemoteWorkspace(key)) {
                    if (host != null && host.equals(Uri.parse(key).getHost())) {
                        return false;
                    }
                }
                if (host != null && (host.equals("127.0.0.1") || host.equals("localhost"))) {
                    return false;
                }
                // External links open in the default browser.
                try { startActivity(new Intent(Intent.ACTION_VIEW, url)); } catch (Exception ignored) {}
                return true;
            }

            @Override
            public void onReceivedError(final WebView view, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame()) {
                    view.loadDataWithBaseURL(null, WAIT_PAGE, "text/html", "utf-8", null);
                    handler.postDelayed(new Runnable() {
                        @Override public void run() { view.loadUrl(urlFor(key)); }
                    }, RETRY_MS);
                }
            }
        });
        return web;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WebView.setWebContentsDebuggingEnabled(true);

        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#1e1e1e"));

        HorizontalScrollView strip = new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        strip.addView(tabBar, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(strip, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(36)));

        container = new FrameLayout(this);
        root.addView(container, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        rebuildTabs();
        String last = prefs.getString(KEY_LAST, "");
        if (!last.isEmpty() && !loadWorkspaces().contains(last)) last = "";
        selectTab(last);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            WebView v = views.get(current);
            if (v != null && v.canGoBack()) {
                v.goBack();
            } else {
                moveTaskToBack(true);
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        for (WebView v : views.values()) v.destroy();
        views.clear();
        super.onDestroy();
    }
}
