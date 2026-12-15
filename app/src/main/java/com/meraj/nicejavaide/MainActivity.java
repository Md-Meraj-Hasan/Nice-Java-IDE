package com.meraj.nicejavaide;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.database.Cursor;
import android.provider.DocumentsContract;
import android.os.Bundle;
import android.os.Build;
import android.os.StatFs;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.PopupMenu;
import android.webkit.WebView;
import android.webkit.WebSettings;

import java.io.ByteArrayOutputStream;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

public class MainActivity extends Activity {
    private static final int REQUEST_OPEN = 101;
    private static final int REQUEST_SAVE_AS = 102;
    private static final int REQUEST_WORKSPACE_TREE = 103;
    private static final String STORAGE_PREFS = "nicejava_storage";
    private static final String STARTER = "public class Main {\n" +
            "    public static void main(String[] args) {\n" +
            "        System.out.println(\"Hello from Nice Java IDE!\");\n" +
            "    }\n" +
            "}\n";

    private EditText editor;
    private WebView ideWebView;
    private TextView status;
    private TextView fileLabel;
    private LinearLayout tabBar;
    private final List<File> openTabs = new ArrayList<>();
    private File workspace;
    private File currentFile;
    private Uri currentUri;
    private final ArrayDeque<String> undoStack = new ArrayDeque<>();
    private final ArrayDeque<String> redoStack = new ArrayDeque<>();
    private String lastEditorText = "";
    private boolean restoringEditor = false;
    private static final int HISTORY_LIMIT = 100;
    private File jdkHome;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        workspace = new File(getFilesDir(), "workspace");
        if (!workspace.exists() && !workspace.mkdirs()) {
            Toast.makeText(this, "Workspace could not be created", Toast.LENGTH_LONG).show();
        }
        currentFile = new File(workspace, "Main.java");
        buildUi();
        loadCurrentFile();
        if (getSharedPreferences(STORAGE_PREFS, MODE_PRIVATE).getString("tree_uri", null) == null) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Setup Downloads / NiceJava")
                    .setMessage("Choose your Downloads folder once. NiceJava will create Java/Projects, Kotlin/Projects, HTML_CSS and Libraries folders and remember access.")
                    .setPositiveButton("Setup now", (dialog, which) -> setupJavaStorage())
                    .setNegativeButton("Later", null)
                    .show();
        }
    }

    private void buildUi() {
        // Keep the native EditText as the bridge to the existing Java/Kotlin
        // compiler and file-management code. The visible editor is CodeMirror.
        editor = new EditText(this);
        editor.setText(STARTER);
        editor.setVisibility(View.GONE);
        status = new TextView(this);
        status.setVisibility(View.GONE);

        ideWebView = new WebView(this);
        WebSettings settings = ideWebView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        ideWebView.setBackgroundColor(0xFFF2F5FA);
        ideWebView.setWebChromeClient(new android.webkit.WebChromeClient() {
            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage message) {
                android.util.Log.e("NiceJava-WebView",
                        message.message() + " -- " + message.sourceId() + ":" + message.lineNumber());
                return true;
            }
        });
        ideWebView.setWebViewClient(new android.webkit.WebViewClient() {
            @Override
            public void onReceivedError(WebView view, android.webkit.WebResourceRequest request,
                                        android.webkit.WebResourceError error) {
                super.onReceivedError(view, request, error);
                String detail = "WebView resource error: " + request.getUrl()
                        + " | code=" + error.getErrorCode()
                        + " | " + error.getDescription()
                        + " | mainFrame=" + request.isForMainFrame();
                android.util.Log.e("NiceJava-WebView", detail);
                if (request.isForMainFrame() && status != null) status.setText(detail);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                String code = editor == null ? STARTER : editor.getText().toString();
                view.evaluateJavascript("window.setEditorCode && window.setEditorCode(" +
                        org.json.JSONObject.quote(code) + ")", null);
                String name = currentFile == null ? "Main.java" : currentFile.getName();
                view.evaluateJavascript("window.setFileName && window.setFileName(" +
                        org.json.JSONObject.quote(name) + ")", null);
                // Wait briefly for WebView to finish loading local JS assets, then
                // report exact startup state without hiding the page's own error message.
                view.postDelayed(() -> view.evaluateJavascript(
                        "(function(){var cm=window.CodeMirror;var ed=document.querySelector('.CodeMirror');" +
                        "var src=document.getElementById('source');var st=document.getElementById('status');" +
                        "return JSON.stringify({url:location.href,readyState:document.readyState," +
                        "codeMirror:typeof cm,fromTextArea:!!(cm&&cm.fromTextArea),editorNode:!!ed," +
                        "sourceTextarea:!!src,status:st?st.textContent:'missing'," +
                        "editorWidth:ed?Math.round(ed.getBoundingClientRect().width):0," +
                        "editorHeight:ed?Math.round(ed.getBoundingClientRect().height):0," +
                        "cmReady:document.body.classList.contains('codemirror-ready')," +
                        "cmTextArea:!!(ed&&ed.querySelector('textarea'))});})()",
                        result -> android.util.Log.i("NiceJava-WebView", "Startup diagnostics: " + result)), 500);
            }
        });
        ideWebView.addJavascriptInterface(new NiceIdeBridge(), "NativeIDE");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFF2F5FA);
        root.addView(ideWebView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(editor, new LinearLayout.LayoutParams(1, 1));
        root.addView(status, new LinearLayout.LayoutParams(1, 1));
        setContentView(root);

        jdkHome = new File(getFilesDir(), "openjdk-21");
        logJdkDiagnostics("APP_START");
        ideWebView.loadUrl("file:///android_asset/ide/index.html");
    }

    public final class NiceIdeBridge {
        @android.webkit.JavascriptInterface
        public String initialCode() {
            return editor == null ? STARTER : editor.getText().toString();
        }

        @android.webkit.JavascriptInterface
        public String fileName() {
            return currentFile == null ? "Main.java" : currentFile.getName();
        }

        @android.webkit.JavascriptInterface
        public void selectLanguage(String language, String fileName, String sample, String requestId, String currentContent) {
            runOnUiThread(() -> {
                String activeName = currentFile == null ? "Main.java" : currentFile.getName();
                try {
                    String extension;
                    String safeName;
                    switch (language == null ? "" : language.toLowerCase(java.util.Locale.ROOT)) {
                        case "java": extension = ".java"; safeName = "Main.java"; break;
                        case "kotlin": extension = ".kt"; safeName = "Main.kt"; break;
                        case "html": extension = ".html"; safeName = "index.html"; break;
                        case "css": extension = ".css"; safeName = "style.css"; break;
                        case "js": extension = ".js"; safeName = "script.js"; break;
                        case "text": case "txt": extension = ".txt"; safeName = "notes.txt"; break;
                        default: throw new IllegalArgumentException("Unsupported editor: " + language);
                    }
                    String name = fileName == null || fileName.trim().isEmpty() ? safeName : fileName.trim();
                    if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(extension)) name = safeName;
                    File target = new File(workspace, name).getCanonicalFile();
                    String rootPath = workspace.getCanonicalPath() + File.separator;
                    if (!target.getPath().startsWith(rootPath)) throw new IllegalArgumentException("Invalid workspace file name");
                    android.util.Log.i("NiceIDE-Language", "[DIAG][SWITCH_REQUEST] id=" + requestId + ", language=" + language + ", target=" + target + ", previous=" + currentFile);
                    // Receive the exact CodeMirror buffer with the switch request. The WebView
                    // JavaScript bridge is asynchronous relative to Android's UI thread; relying
                    // on a separate changed() callback can save stale text when switching quickly.
                    restoringEditor = true;
                    editor.setText(currentContent == null ? "" : currentContent);
                    lastEditorText = editor.getText().toString();
                    restoringEditor = false;
                    // Save the current document before creating/loading the requested document.
                    saveCurrentBeforeSwitch();
                    if (!target.exists()) writeText(target, sample == null ? "" : sample);
                    String targetText = readText(target);
                    currentFile = target;
                    currentUri = null;
                    addOpenTab(target);
                    setEditorText(targetText);
                    updateFileLabel();
                    activeName = target.getName();
                    setIdeStatus("Workspace active: " + activeName);
                    android.util.Log.i("NiceIDE-Language", "[DIAG][SWITCH_SUCCESS] id=" + requestId + ", active=" + currentFile.getAbsolutePath() + ", extension=" + getCurrentExtension() + ", chars=" + targetText.length());
                    setIdeStatus("[DIAG][WORKSPACE_ACTIVE] " + currentFile.getName() + " • " + targetText.length() + " chars");
                    if (ideWebView != null) {
                        String js = "window.onNativeLanguageSwitchResult && window.onNativeLanguageSwitchResult(true,"
                                + org.json.JSONObject.quote(activeName) + ","
                                + org.json.JSONObject.quote(targetText) + ",'')";
                        ideWebView.evaluateJavascript(js, null);
                    }
                } catch (Exception error) {
                    String message = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
                    activeName = currentFile == null ? "Main.java" : currentFile.getName();
                    android.util.Log.e("NiceIDE-Language", "[DIAG][SWITCH_FAILED] id=" + requestId + ", requested=" + language + ", active=" + activeName, error);
                    setIdeStatus("[DIAG][WORKSPACE_FAILED] requested=" + language + " • " + message);
                    setIdeStatus("Workspace switch failed: " + message);
                    if (ideWebView != null) {
                        String js = "window.onNativeLanguageSwitchResult && window.onNativeLanguageSwitchResult(false,"
                                + org.json.JSONObject.quote(activeName) + ",'',"
                                + org.json.JSONObject.quote(message) + ")";
                        ideWebView.evaluateJavascript(js, null);
                    }
                    showConsoleResult(false, "Cannot switch workspace: " + message);
                }
            });
        }
        @android.webkit.JavascriptInterface
        public void setTheme(String mode) {
            boolean dark = "dark".equalsIgnoreCase(mode);
            getSharedPreferences("nicejava_ide", MODE_PRIVATE).edit()
                    .putBoolean("dark_theme", dark).apply();
        }

        @android.webkit.JavascriptInterface
        public void changed(String code) {
            runOnUiThread(() -> {
                if (editor == null) return;
                restoringEditor = true;
                editor.setText(code == null ? "" : code);
                lastEditorText = editor.getText().toString();
                restoringEditor = false;
            });
        }

        @android.webkit.JavascriptInterface
        public void status(String message) {
            runOnUiThread(() -> { if (status != null) status.setText(message == null ? "" : message); });
        }

        @android.webkit.JavascriptInterface
        public void run() {
            // Run handlers save the active source locally themselves. Do not perform
            // a second SAF mirror sync here; that duplicated slow storage operation.
            runOnUiThread(() -> runCurrentProject());
        }

        @android.webkit.JavascriptInterface
        public void save() {
            runOnUiThread(() -> saveFile());
        }

        @android.webkit.JavascriptInterface
        public void open() {
            runOnUiThread(() -> openDocument());
        }

        @android.webkit.JavascriptInterface
        public void saveAs() {
            runOnUiThread(() -> MainActivity.this.saveAs());
        }

        @android.webkit.JavascriptInterface
        public void newFile() {
            runOnUiThread(() -> MainActivity.this.newFile());
        }

        @android.webkit.JavascriptInterface
        public void files() {
            runOnUiThread(() -> showWorkspaceFiles());
        }

        @android.webkit.JavascriptInterface
        public void setupFolders() {
            runOnUiThread(() -> setupJavaStorage());
        }

        @android.webkit.JavascriptInterface
        public void installJdk() {
            runOnUiThread(() -> installBundledJdk());
        }

        @android.webkit.JavascriptInterface
        public void installLibraries() {
            runOnUiThread(() -> installJavaProjectLibraries());
        }

        @android.webkit.JavascriptInterface
        public void tools() {
            runOnUiThread(() -> showToolsDialog());
        }

        @android.webkit.JavascriptInterface
        public void newKotlin() {
            runOnUiThread(() -> promptNewKotlinFile());
        }
    }

    private void setEditorText(String value) {
        final String content = value == null ? "" : value;
        restoringEditor = true;
        editor.setText(content);
        lastEditorText = content;
        undoStack.clear();
        redoStack.clear();
        restoringEditor = false;
        pushEditorTextToCodeMirror(content, 0);
    }

    // File-picker callbacks can arrive while WebView/CodeMirror is still initializing.
    // Confirm the visible editor contains the exact file text before declaring the open successful.
    private void pushEditorTextToCodeMirror(String content, int attempt) {
        if (ideWebView == null || isFinishing()) return;
        final String expected = content == null ? "" : content;
        String safe = org.json.JSONObject.quote(expected);
        String safeName = org.json.JSONObject.quote(currentFile == null ? "Main.java" : currentFile.getName());
        String script = "(function(){try{" +
                "if(typeof window.setEditorCode!=='function'||typeof window.setFileName!=='function')return 'WAIT';" +
                "window.setFileName(" + safeName + ");" +
                "window.setEditorCode(" + safe + ");" +
                "if(window.editorInstance){if(window.refreshEditorLayout)window.refreshEditorLayout();else window.editorInstance.refresh();}" +
                "var actual=window.editorInstance?window.editorInstance.getValue():(document.getElementById('source')?document.getElementById('source').value:null);" +
                "return actual===" + safe + "?'READY:'+actual.length:'MISMATCH:'+(actual===null?'missing':actual.length);" +
                "}catch(e){return 'ERROR:'+e.message}})()";
        ideWebView.evaluateJavascript(script, result -> {
            String ready = result == null ? "" : result.replace("\\", "");
            if (ready.startsWith("\"READY:")) {
                android.util.Log.i("NiceIDE-Files", "[DIAG][EDITOR_FILE_SYNC] file=" +
                        (currentFile == null ? "none" : currentFile.getName()) +
                        ", chars=" + expected.length() + ", attempt=" + attempt);
            } else if (attempt < 50) {
                ideWebView.postDelayed(() -> pushEditorTextToCodeMirror(expected, attempt + 1), 100);
            } else {
                android.util.Log.e("NiceIDE-Files", "[DIAG][EDITOR_FILE_SYNC_FAILED] file=" +
                        (currentFile == null ? "unknown" : currentFile.getName()) +
                        ", expectedChars=" + expected.length() + ", lastResult=" + result);
                if (status != null) status.setText("File content did not reach editor. Please reopen the file.");
            }
        });
    }

    private void undo() {
        if (undoStack.isEmpty()) {
            status.setText("Nothing to undo");
            return;
        }
        String current = editor.getText().toString();
        redoStack.push(current);
        String previous = undoStack.pop();
        restoringEditor = true;
        editor.setText(previous);
        editor.setSelection(editor.length());
        lastEditorText = previous;
        restoringEditor = false;
        status.setText("Undo");
    }

    private void redo() {
        if (redoStack.isEmpty()) {
            status.setText("Nothing to redo");
            return;
        }
        String current = editor.getText().toString();
        undoStack.push(current);
        String next = redoStack.pop();
        restoringEditor = true;
        editor.setText(next);
        editor.setSelection(editor.length());
        lastEditorText = next;
        restoringEditor = false;
        status.setText("Redo");
    }

    private void addMenuButton(LinearLayout bar, String title, int menuId) {
        Button button = new Button(this);
        button.setText(title);
        button.setTextSize(12);
        button.setAllCaps(false);
        button.setTextColor(0xFFF9FAFB);
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFF1F2937));
        button.setMinWidth(dp(48));
        button.setPadding(dp(8), 0, dp(8), 0);
        button.setOnClickListener(view -> showIdeMenu(view, menuId));
        bar.addView(button, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(42)));
    }

    private void showIdeMenu(View anchor, int menuId) {
        PopupMenu popup = new PopupMenu(this, anchor);
        switch (menuId) {
            case 1: // File
                popup.getMenu().add("New File").setOnMenuItemClickListener(item -> { newFile(); return true; });
                popup.getMenu().add("New Kotlin File").setOnMenuItemClickListener(item -> { promptNewKotlinFile(); return true; });
                popup.getMenu().add("Open File…").setOnMenuItemClickListener(item -> { openDocument(); return true; });
                popup.getMenu().add("Workspace Files").setOnMenuItemClickListener(item -> { showWorkspaceFiles(); return true; });
                popup.getMenu().add("Save").setOnMenuItemClickListener(item -> { saveFile(); return true; });
                popup.getMenu().add("Save As…").setOnMenuItemClickListener(item -> { saveAs(); return true; });
                popup.getMenu().add("Setup Folders…").setOnMenuItemClickListener(item -> { setupJavaStorage(); return true; });
                break;
            case 2: // Edit
                popup.getMenu().add("Undo").setOnMenuItemClickListener(item -> { undo(); return true; });
                popup.getMenu().add("Redo").setOnMenuItemClickListener(item -> { redo(); return true; });
                popup.getMenu().add("Find…").setOnMenuItemClickListener(item -> { showFind(); return true; });
                popup.getMenu().add("Replace…").setOnMenuItemClickListener(item -> { showReplace(); return true; });
                popup.getMenu().add("Select All").setOnMenuItemClickListener(item -> { editor.selectAll(); return true; });
                break;
            case 3: // Search
                popup.getMenu().add("Find in Current File…").setOnMenuItemClickListener(item -> { showFind(); return true; });
                popup.getMenu().add("Find and Replace…").setOnMenuItemClickListener(item -> { showReplace(); return true; });
                popup.getMenu().add("Workspace Files").setOnMenuItemClickListener(item -> { showWorkspaceFiles(); return true; });
                break;
            case 4: // View
                popup.getMenu().add("Workspace Explorer").setOnMenuItemClickListener(item -> { showWorkspaceFiles(); return true; });
                popup.getMenu().add("Device / Runtime Info").setOnMenuItemClickListener(item -> { showDeviceInfo(); return true; });
                popup.getMenu().add("Engine Status").setOnMenuItemClickListener(item -> { showEngineStatus(); return true; });
                popup.getMenu().add("JDK Details").setOnMenuItemClickListener(item -> { showJdkDetails(); return true; });
                break;
            case 5: // Tools
                popup.getMenu().add("Install OpenJDK 21").setOnMenuItemClickListener(item -> { installBundledJdk(); return true; });
                popup.getMenu().add("Install Java Project Libraries").setOnMenuItemClickListener(item -> { installJavaProjectLibraries(); return true; });
                popup.getMenu().add("Java: java").setOnMenuItemClickListener(item -> { runJdkTool("java"); return true; });
                popup.getMenu().add("Java Compiler: javac").setOnMenuItemClickListener(item -> { runJdkTool("javac"); return true; });
                popup.getMenu().add("JAR Tool: jar").setOnMenuItemClickListener(item -> { runJdkTool("jar"); return true; });
                popup.getMenu().add("Javadoc").setOnMenuItemClickListener(item -> { runJdkTool("javadoc"); return true; });
                popup.getMenu().add("JShell").setOnMenuItemClickListener(item -> { runJdkTool("jshell"); return true; });
                popup.getMenu().add("Keytool").setOnMenuItemClickListener(item -> { runJdkTool("keytool"); return true; });
                popup.getMenu().add("Kotlin Compiler").setOnMenuItemClickListener(item -> { runJdkTool("kotlinc"); return true; });
                popup.getMenu().add("HTML / CSS / JS Preview").setOnMenuItemClickListener(item -> { previewCurrentHtml(); return true; });
                break;
            case 6: // Run
                popup.getMenu().add("Run Current Project").setOnMenuItemClickListener(item -> { runCurrentProject(); return true; });
                popup.getMenu().add("Preview HTML").setOnMenuItemClickListener(item -> { previewCurrentHtml(); return true; });
                popup.getMenu().add("Stop / Status").setOnMenuItemClickListener(item -> { showEngineStatus(); return true; });
                break;
            case 7: // Help
                popup.getMenu().add("Supported Languages").setOnMenuItemClickListener(item -> {
                    showConsoleResult(true, "Supported editor languages: Java, Kotlin (.kt/.kts), HTML, CSS, JavaScript, JSON, XML, Markdown, Python and plain text.\n\nJava/Kotlin execution requires the bundled OpenJDK 21 runtime and Kotlin compiler. HTML/CSS/JS files can be previewed in the built-in WebView.");
                    return true;
                });
                popup.getMenu().add("Supported JDK Tools").setOnMenuItemClickListener(item -> {
                    showConsoleResult(true, "OpenJDK 21 tools: java, javac, jar, javadoc, jshell, keytool.\nJava project libraries are managed separately for offline projects.");
                    return true;
                });
                popup.getMenu().add("About Nice Java IDE").setOnMenuItemClickListener(item -> {
                    new android.app.AlertDialog.Builder(this).setTitle("Nice Java IDE")
                            .setMessage("Offline Java and Kotlin IDE with HTML/CSS/JavaScript preview, OpenJDK 21 tools, project libraries and syntax highlighting.")
                            .setPositiveButton("OK", null).show();
                    return true;
                });
                break;
        }
        popup.show();
    }

    private void showToolsDialog() {
        final String[] items = {
                "Install OpenJDK 21",
                "Install Java Project Libraries",
                "Java: java",
                "Java Compiler: javac",
                "JAR Tool: jar",
                "Javadoc",
                "JShell",
                "Keytool",
                "Kotlin Compiler",
                "HTML / CSS / JS Preview"
        };
        android.app.AlertDialog toolsDialog = new android.app.AlertDialog.Builder(this)
                .setTitle("🧰  Nice Java Tools")
                // Populate the dialog's ListView before customizing it below.
                // Without setItems(), getListView() is null and Tools crashes.
                .setItems(items, null)
                .setNegativeButton("Close", null)
                .create();
        toolsDialog.setOnShowListener(dialog -> {
            android.graphics.drawable.GradientDrawable popupBg = new android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                    new int[]{0xFF172D50, 0xFF263D68, 0xFF173D49});
            popupBg.setCornerRadius(dp(18));
            popupBg.setStroke(dp(1), 0xFF4D8FEA);
            toolsDialog.getWindow().setBackgroundDrawable(popupBg);
            toolsDialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).setTextColor(0xFF79AEFF);
            int titleId = getResources().getIdentifier("alertTitle", "id", "android");
            TextView title = toolsDialog.findViewById(titleId);
            if (title != null) title.setTextColor(0xFFFFFFFF);

            android.widget.ListView list = toolsDialog.getListView();
            list.setBackgroundColor(android.graphics.Color.TRANSPARENT);
            list.setDivider(new android.graphics.drawable.ColorDrawable(0xFF46658F));
            list.setDividerHeight(dp(1));
            android.widget.ArrayAdapter<String> adapter = new android.widget.ArrayAdapter<String>(
                    MainActivity.this, android.R.layout.simple_list_item_1, items) {
                @Override
                public android.view.View getView(int position, android.view.View convertView,
                                                 android.view.ViewGroup parent) {
                    TextView item = (TextView) super.getView(position, convertView, parent);
                    item.setTextColor(0xFFFFFFFF);
                    item.setTextSize(16);
                    item.setGravity(android.view.Gravity.CENTER_VERTICAL);
                    item.setPadding(dp(22), dp(13), dp(18), dp(13));
                    item.setBackgroundColor(android.graphics.Color.TRANSPARENT);
                    return item;
                }
            };
            list.setAdapter(adapter);
            list.setOnItemClickListener((parent, view, which, id) -> {
                toolsDialog.dismiss();
                switch (which) {
                    case 0: installBundledJdk(); break;
                    case 1: installJavaProjectLibraries(); break;
                    case 2: runJdkTool("java"); break;
                    case 3: runJdkTool("javac"); break;
                    case 4: runJdkTool("jar"); break;
                    case 5: runJdkTool("javadoc"); break;
                    case 6: runJdkTool("jshell"); break;
                    case 7: runJdkTool("keytool"); break;
                    case 8: runJdkTool("kotlinc"); break;
                    case 9: previewCurrentHtml(); break;
                }
            });
        });
        toolsDialog.show();
    }

    private void runJdkTool(String toolName) {
        if (!isJdkInstalled()) {
            new android.app.AlertDialog.Builder(this).setTitle("OpenJDK 21 required")
                    .setMessage("Install the bundled OpenJDK 21 before using " + toolName + ".")
                    .setPositiveButton("Install JDK", (dialog, which) -> installBundledJdk())
                    .setNegativeButton("Cancel", null).show();
            return;
        }
        EditText argsInput = new EditText(this);
        argsInput.setSingleLine(false);
        argsInput.setMinLines(2);
        argsInput.setHint("Optional command arguments, e.g. -version");
        new android.app.AlertDialog.Builder(this).setTitle("Run " + toolName)
                .setMessage("Enter arguments (optional):")
                .setView(argsInput)
                .setPositiveButton("Run", (dialog, which) -> {
                    String raw = argsInput.getText().toString().trim();
                    String[] extra = raw.isEmpty() ? new String[0] : raw.split("\\s+");
                    android.app.ProgressDialog progress = new android.app.ProgressDialog(this);
                    progress.setMessage("Running " + toolName + "…");
                    progress.setCancelable(false);
                    progress.show();
                    // Never execute JDK processes on Android's UI thread. A slow
                    // native launcher or blocked output pipe must not ANR/crash the IDE.
                    new Thread(() -> {
                        boolean ok = false;
                        String output;
                        try {
                            List<String> commandArgs = new ArrayList<>();
                            File javaLauncher = new File(jdkHome, "bin/java");
                            if ("kotlinc".equals(toolName)) {
                                // The offline Kotlin compiler is bundled separately from OpenJDK;
                                // it intentionally does not live in openjdk-21/bin.
                                File compilerHome = ensureKotlinCompilerInstalled();
                                File compilerLib = new File(compilerHome, "lib");
                                commandArgs.add("-Djava.io.tmpdir=" + getCacheDir().getAbsolutePath());
                                // Kotlin's bundled Jansi native binary targets glibc Linux.
                                // Android uses Bionic, so disable native ANSI integration and keep plain console output.
                                commandArgs.add("-Dorg.fusesource.jansi.Ansi.disable=true");
                                commandArgs.add("-Djansi.mode=strip");
                                commandArgs.add("-cp");
                                commandArgs.add(getKotlinCompilerClasspath(compilerLib, false));
                                commandArgs.add("org.jetbrains.kotlin.cli.jvm.K2JVMCompiler");
                                for (String arg : extra) {
                                    commandArgs.add("--version".equals(arg) ? "-version" : arg);
                                }
                                output = runJdkCommand(javaLauncher, 90, commandArgs.toArray(new String[0]));
                            } else if ("jshell".equals(toolName)) {
                                // Keep JShell's Java Preferences inside writable app-private storage.
                                // Android's app data home may not have the usual ~/.java/.userPrefs tree.
                                File prefsRoot = new File(getFilesDir(), "java-prefs/user");
                                if (!prefsRoot.isDirectory() && !prefsRoot.mkdirs()) {
                                    throw new java.io.IOException("Cannot create JShell preferences directory: " + prefsRoot);
                                }
                                commandArgs.add("-Djava.util.prefs.userRoot=" + prefsRoot.getAbsolutePath());
                                // Invoke JShell through its JDK module instead of the shell wrapper,
                                // which is not reliable in Android's app-private runtime.
                                commandArgs.add("-m");
                                commandArgs.add("jdk.jshell/jdk.internal.jshell.tool.JShellToolProvider");
                                java.util.Collections.addAll(commandArgs, extra);
                                output = runJdkCommand(javaLauncher, 60, commandArgs.toArray(new String[0]));
                            } else if ("keytool".equals(toolName)) {
                                // keytool has no --version option; show its supported commands/help.
                                commandArgs.add("-m");
                                commandArgs.add("java.base/sun.security.tools.keytool.Main");
                                for (String arg : extra) {
                                    commandArgs.add("--version".equals(arg) ? "-help" : arg);
                                }
                                output = runJdkCommand(javaLauncher, 60, commandArgs.toArray(new String[0]));
                            } else {
                                if ("jar".equals(toolName)) {
                                    commandArgs.add("-m");
                                    commandArgs.add("jdk.jartool/sun.tools.jar.Main");
                                    java.util.Collections.addAll(commandArgs, extra);
                                    File executable = new File(getApplicationInfo().nativeLibraryDir, "libnicejava.so");
                                    output = runJdkCommand(executable, 60, commandArgs.toArray(new String[0]));
                                } else {
                                    java.util.Collections.addAll(commandArgs, extra);
                                    File executable = new File(new File(jdkHome, "bin"), toolName);
                                    if (!executable.isFile()) {
                                        throw new java.io.IOException(toolName + " is not available: " + executable.getAbsolutePath());
                                    }
                                    output = runJdkCommand(executable, 60, commandArgs.toArray(new String[0]));
                                }
                            }
                            ok = true;
                        } catch (Exception error) {
                            output = toolName + " error: " + error.getClass().getSimpleName() + ": " + error.getMessage();
                            android.util.Log.e("NiceJava-JDK", "[DIAG][JDK][TOOL_FAILED] " + toolName + " " + output, error);
                        }
                        final boolean success = ok;
                        final String result = "$ " + toolName + (raw.isEmpty() ? "" : " " + raw) + "\n" + output;
                        runOnUiThread(() -> {
                            if (progress.isShowing()) progress.dismiss();
                            showConsoleResult(success, result);
                        });
                    }, "NiceJdkTool-" + toolName).start();
                }).setNegativeButton("Cancel", null).show();
    }

    private void addTool(LinearLayout bar, String title, View.OnClickListener action) {
        Button button = new Button(this);
        button.setText(title);
        button.setTextSize(12);
        button.setAllCaps(false);
        button.setOnClickListener(action);
        bar.addView(button);
    }

    private void setupJavaStorage() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        intent.putExtra("android.content.extra.SHOW_ADVANCED", true);
        startActivityForResult(intent, REQUEST_WORKSPACE_TREE);
    }

    private Uri findOrCreateFolder(Uri tree, Uri parent, String name) throws Exception {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent));
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE};
        try (Cursor cursor = getContentResolver().query(children, columns, null, null, null)) {
            if (cursor != null) while (cursor.moveToNext()) {
                if (name.equals(cursor.getString(1))
                        && DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(2))) {
                    return DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0));
                }
            }
        }
        Uri created = DocumentsContract.createDocument(getContentResolver(), parent,
                DocumentsContract.Document.MIME_TYPE_DIR, name);
        if (created == null) throw new java.io.IOException("Cannot create folder: " + name);
        return created;
    }

    private void configureJavaFolders(Uri tree) throws Exception {
        Uri root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        Uri appRoot = findOrCreateFolder(tree, root, "NiceJava");
        Uri javaFolder = findOrCreateFolder(tree, appRoot, "Java");
        Uri webFolder = findOrCreateFolder(tree, appRoot, "HTML_CSS");
        Uri kotlinFolder = findOrCreateFolder(tree, appRoot, "Kotlin");
        Uri kotlinProjectsFolder = findOrCreateFolder(tree, kotlinFolder, "Projects");
        Uri librariesFolder = findOrCreateFolder(tree, appRoot, "Libraries");
        Uri projectsFolder = findOrCreateFolder(tree, javaFolder, "Projects");
        getSharedPreferences(STORAGE_PREFS, MODE_PRIVATE).edit()
                .putString("tree_uri", tree.toString())
                .putString("java_folder", projectsFolder.toString())
                .putString("web_folder", webFolder.toString())
                .putString("kotlin_folder", kotlinProjectsFolder.toString())
                .putString("libraries_folder", librariesFolder.toString())
                .putString("projects_folder", projectsFolder.toString()).apply();
        copySafFolderToLocal(tree, projectsFolder, workspace);
        copySafFolderToLocal(tree, kotlinProjectsFolder, workspace);
        copySafFolderToLocal(tree, webFolder, workspace);
        status.setText("Folders ready: Java, Kotlin, HTML_CSS and Libraries");
        Toast.makeText(this, "NiceJava folders are ready", Toast.LENGTH_LONG).show();
    }

    private void copySafFolderToLocal(Uri tree, Uri folder, File target) throws Exception {
        if (!target.exists() && !target.mkdirs()) throw new java.io.IOException("Cannot create local workspace");
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(folder));
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE};
        try (Cursor cursor = getContentResolver().query(children, columns, null, null, null)) {
            if (cursor == null) return;
            while (cursor.moveToNext()) {
                String name = cursor.getString(1);
                if (name.contains("/") || name.equals(".") || name.equals("..")) continue;
                Uri child = DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0));
                File local = new File(target, name);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(2))) {
                    copySafFolderToLocal(tree, child, local);
                } else {
                    try (InputStream in = getContentResolver().openInputStream(child);
                         OutputStream out = new FileOutputStream(local)) {
                        if (in == null) continue;
                        byte[] buffer = new byte[8192]; int n;
                        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                    }
                }
            }
        }
    }

    private void syncFileToSaf(File file, Uri tree, Uri javaFolder, Uri webFolder) throws Exception {
        String ext = file.getName().toLowerCase(java.util.Locale.ROOT);
        boolean webFile = ext.endsWith(".html") || ext.endsWith(".htm")
                || ext.endsWith(".css") || ext.endsWith(".js") || ext.endsWith(".mjs");
        boolean kotlinFile = ext.endsWith(".kt") || ext.endsWith(".kts");
        Uri parent = webFile ? webFolder : (kotlinFile
                ? Uri.parse(getSharedPreferences(STORAGE_PREFS, MODE_PRIVATE).getString("kotlin_folder", ""))
                : javaFolder);
        if (parent == null || parent.toString().isEmpty()) parent = javaFolder;
        File canonicalWorkspace = workspace.getCanonicalFile();
        File canonicalFile = file.getCanonicalFile();
        String workspacePrefix = canonicalWorkspace.getPath() + File.separator;
        if (!canonicalFile.getPath().startsWith(workspacePrefix)) {
            throw new java.io.IOException("Refusing to create external folders for a file outside the workspace");
        }
        String relative = canonicalWorkspace.toURI().relativize(canonicalFile.toURI()).getPath();
        if (relative.isEmpty() || relative.startsWith("/") || relative.contains("../")) {
            throw new java.io.IOException("Invalid workspace-relative file path");
        }
        String[] parts = relative.split("/");
        for (int i = 0; i < parts.length - 1; i++) {
            if (parts[i].isEmpty() || parts[i].equals(".") || parts[i].equals("..")) {
                throw new java.io.IOException("Invalid workspace folder name");
            }
            parent = findOrCreateFolder(tree, parent, parts[i]);
        }
        String filename = parts[parts.length - 1];
        Uri target = null;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent));
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME};
        try (Cursor cursor = getContentResolver().query(children, columns, null, null, null)) {
            if (cursor != null) while (cursor.moveToNext()) if (filename.equals(cursor.getString(1))) {
                target = DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)); break;
            }
        }
        if (target == null) target = DocumentsContract.createDocument(getContentResolver(), parent,
                "application/octet-stream", filename);
        if (target == null) throw new java.io.IOException("Cannot save " + filename);
        try (InputStream in = new FileInputStream(file);
             OutputStream out = getContentResolver().openOutputStream(target, "wt")) {
            if (out == null) throw new java.io.IOException("Cannot write " + filename);
            byte[] buffer = new byte[8192]; int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        }
    }

    private void copyLocalFolderToSaf(File source, Uri tree, Uri folder) throws Exception {
        File[] children = source.listFiles();
        if (children == null) return;
        for (File file : children) {
            if (file.getName().startsWith(".")) continue;
            if (file.isDirectory()) {
                Uri sub = findOrCreateFolder(tree, folder, file.getName());
                copyLocalFolderToSaf(file, tree, sub);
            } else {
                Uri target = null;
                Uri childList = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(folder));
                String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME};
                try (Cursor cursor = getContentResolver().query(childList, columns, null, null, null)) {
                    if (cursor != null) while (cursor.moveToNext()) if (file.getName().equals(cursor.getString(1))) {
                        target = DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)); break;
                    }
                }
                if (target == null) target = DocumentsContract.createDocument(getContentResolver(), folder,
                        "application/octet-stream", file.getName());
                if (target == null) throw new java.io.IOException("Cannot save " + file.getName());
                try (InputStream in = new FileInputStream(file);
                     OutputStream out = getContentResolver().openOutputStream(target, "wt")) {
                    if (out == null) throw new java.io.IOException("Cannot write " + file.getName());
                    byte[] buffer = new byte[8192]; int n;
                    while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                }
            }
        }
    }

    private void newFile() {
        promptNewWorkspaceFile();
    }

    private void showWorkspaceFiles() {
        java.util.ArrayList<File> files = new java.util.ArrayList<>();
        collectWorkspaceFiles(workspace, files);
        java.util.Collections.sort(files, (a, b) -> a.getAbsolutePath().compareToIgnoreCase(b.getAbsolutePath()));
        String[] names = new String[files.size() + 1];
        names[0] = "+  Create new code file";
        for (int i = 0; i < files.size(); i++) {
            String relative = workspace.toURI().relativize(files.get(i).toURI()).getPath();
            names[i + 1] = relative;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Workspace • Code files")
                .setItems(names, (dialog, which) -> {
                    if (which == 0) promptNewWorkspaceFile();
                    else openWorkspaceFile(files.get(which - 1));
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void collectJavaFiles(File folder, java.util.List<File> output) {
        File[] children = folder.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) collectJavaFiles(child, output);
            else if (child.getName().endsWith(".java")) output.add(child);
        }
    }

    private void collectWorkspaceFiles(File folder, java.util.List<File> output) {
        File[] children = folder.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) collectWorkspaceFiles(child, output);
            else if (isSupportedCodeFile(child)) output.add(child);
        }
    }

    private boolean isSupportedCodeFile(File file) {
        String name = file.getName().toLowerCase(java.util.Locale.ROOT);
        return name.endsWith(".java") || name.endsWith(".html") || name.endsWith(".htm")
                || name.endsWith(".css") || name.endsWith(".js") || name.endsWith(".json")
                || name.endsWith(".xml") || name.endsWith(".md") || name.endsWith(".txt")
                || name.endsWith(".py") || name.endsWith(".kt") || name.endsWith(".kts");
    }

    private String getCurrentExtension() {
        String name = currentFile == null ? "" : currentFile.getName().toLowerCase(java.util.Locale.ROOT);
        // Recover Kotlin files accidentally saved by older editor flows as *.kt.java/*.kts.java.
        if (name.endsWith(".kt.java")) return "kt";
        if (name.endsWith(".kts.java")) return "kts";
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1);
    }

    private File normalizeKotlinFileExtension(File file) throws Exception {
        if (file == null) return null;
        String name = file.getName();
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        String correctedName = null;
        if (lower.endsWith(".kt.java")) correctedName = name.substring(0, name.length() - 5);
        else if (lower.endsWith(".kts.java")) correctedName = name.substring(0, name.length() - 5);
        if (correctedName == null) return file;
        File corrected = new File(file.getParentFile(), correctedName);
        if (corrected.exists()) throw new IllegalStateException("Cannot repair Kotlin filename because " + correctedName + " already exists.");
        if (!file.renameTo(corrected)) throw new IllegalStateException("Could not repair Kotlin filename: " + name);
        android.util.Log.w("NiceIDE-Kotlin", "[DIAG][KOTLIN_FILENAME_REPAIRED] " + name + " -> " + corrected.getName());
        return corrected;
    }

    private void openWorkspaceFile(File file) {
        try {
            saveCurrentBeforeSwitch();
            file = normalizeKotlinFileExtension(file);
            currentFile = file;
            currentUri = null;
            addOpenTab(file);
            setEditorText(readText(file));
            updateFileLabel();
            status.setText("Opened: " + workspace.toURI().relativize(file.toURI()).getPath());
        } catch (Exception e) {
            status.setText("Open error: " + e.getMessage());
        }
    }

    private void promptNewKotlinFile() {
        EditText nameInput = new EditText(this);
        nameInput.setSingleLine(true);
        nameInput.setHint("Main.kt or script.kts");
        new android.app.AlertDialog.Builder(this)
                .setTitle("New Kotlin File")
                .setMessage("Kotlin source files are stored in Downloads/NiceJava/Kotlin/Projects.")
                .setView(nameInput)
                .setPositiveButton("Create", (dialog, which) -> {
                    String name = nameInput.getText().toString().trim();
                    if (name.isEmpty()) name = "Main.kt";
                    if (!name.matches("(?i).+\\.(kt|kts)$")) name += ".kt";
                    if (name.contains("/") || name.contains("\\")) {
                        status.setText("Use a file name without folder separators");
                        return;
                    }
                    File target = new File(workspace, name);
                    try {
                        if (target.exists()) throw new IllegalArgumentException("File already exists");
                        String starter = name.toLowerCase(java.util.Locale.ROOT).endsWith(".kts")
                                ? "println(\"Hello from Kotlin Script!\")\n"
                                : "fun main() {\n    println(\"Hello from Nice Kotlin IDE!\")\n}\n";
                        writeText(target, starter);
                        openWorkspaceFile(target);
                        status.setText("Kotlin file created • compiler integration is being prepared");
                    } catch (Exception e) {
                        status.setText("Kotlin create error: " + e.getMessage());
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void promptNewWorkspaceFile() {
        EditText nameInput = new EditText(this);
        nameInput.setSingleLine(true);
        nameInput.setHint("Main.java, Main.kt, script.kts, index.html");
        new android.app.AlertDialog.Builder(this)
                .setTitle("Create code file")
                .setView(nameInput)
                .setPositiveButton("Create", (dialog, which) -> {
                    String relative = nameInput.getText().toString().trim();
                    if (relative.isEmpty()) return;
                    if (!relative.matches("(?i).+\\.(java|kt|kts|html|htm|css|js|json|xml|md|txt|py)$")) relative += ".java";
                    File target = new File(workspace, relative).getAbsoluteFile();
                    try {
                        String rootPath = workspace.getCanonicalPath() + File.separator;
                        String targetPath = target.getCanonicalPath();
                        if (!targetPath.startsWith(rootPath)) throw new IllegalArgumentException("Invalid file path");
                        if (target.exists()) throw new IllegalArgumentException("File already exists");
                        String lower = target.getName().toLowerCase(java.util.Locale.ROOT);
                        String starter = "";
                        if (lower.endsWith(".html") || lower.endsWith(".htm")) {
                            starter = "<!doctype html>\n<html><head><meta charset=\"UTF-8\"><title>Nice Web Project</title><link rel=\"stylesheet\" href=\"style.css\"></head><body><h1>Hello Web!</h1><script src=\"app.js\"></script></body></html>\n";
                        } else if (lower.endsWith(".css")) {
                            starter = "body {\n  font-family: sans-serif;\n}\n";
                        } else if (lower.endsWith(".js")) {
                            starter = "console.log('Hello JavaScript!');\n";
                        } else if (lower.endsWith(".kt")) {
                            starter = "fun main() {\n    println(\"Hello from Nice Kotlin IDE!\")\n}\n";
                        } else if (lower.endsWith(".kts")) {
                            starter = "println(\"Hello from Kotlin Script!\")\n";
                        } else if (lower.endsWith(".java")) {
                            starter = "public class " + target.getName().substring(0, target.getName().length() - 5) + " {\n    public static void main(String[] args) {\n        System.out.println(\"Hello Java!\");\n    }\n}\n";
                        }
                        writeText(target, starter);
                        openWorkspaceFile(target);
                    } catch (Exception e) {
                        status.setText("Create error: " + e.getMessage());
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void saveCurrentBeforeSwitch() throws Exception {
        if (currentUri != null) {
            writeUri(currentUri, editor.getText().toString());
        } else if (currentFile != null) {
            // The private workspace copy is authoritative. A SAF mirror failure
            // must never block switching the active editor/file extension.
            writeText(currentFile, editor.getText().toString());
            String treeText = getSharedPreferences(STORAGE_PREFS, MODE_PRIVATE).getString("tree_uri", null);
            String javaText = getSharedPreferences(STORAGE_PREFS, MODE_PRIVATE).getString("java_folder", null);
            String webText = getSharedPreferences(STORAGE_PREFS, MODE_PRIVATE).getString("web_folder", null);
            if (treeText != null && javaText != null && webText != null) {
                try {
                    syncFileToSaf(currentFile, Uri.parse(treeText), Uri.parse(javaText), Uri.parse(webText));
                } catch (Exception mirrorError) {
                    android.util.Log.w("NiceIDE-Files", "Workspace file saved locally; external mirror sync failed", mirrorError);
                }
            }
        }
    }

    private void importPickedDocument(Uri uri) throws Exception {
        String displayName = "Untitled.txt";
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (column >= 0) {
                    String value = cursor.getString(column);
                    if (value != null && !value.trim().isEmpty()) displayName = value.trim();
                }
            }
        }
        displayName = displayName.replace('/', '_').replace('\\', '_').replace(':', '_').replace('*', '_').replace('?', '_').replace('"', '_').replace('<', '_').replace('>', '_').replace('|', '_');
        if (!displayName.contains(".")) displayName += ".txt";
        File canonicalWorkspace = workspace.getCanonicalFile();
        File target = new File(canonicalWorkspace, displayName).getCanonicalFile();
        String rootPath = canonicalWorkspace.getPath() + File.separator;
        if (!target.getPath().startsWith(rootPath)) throw new IllegalArgumentException("Invalid file name");
        // Re-opening an existing source updates its single workspace copy instead of
        // creating new.kt (2), new.kt (3), etc. on every import.
        writeText(target, readUri(uri));
        currentUri = null;
        openWorkspaceFile(target);
        status.setText("Opened workspace copy: " + target.getName());
    }

    private void openDocument() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/html", "text/css", "application/javascript", "text/javascript", "text/x-java", "text/plain", "application/json", "application/xml", "application/octet-stream"});
        startActivityForResult(intent, REQUEST_OPEN);
    }

    private void saveAs() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("text/x-java");
        intent.putExtra(Intent.EXTRA_TITLE, currentFile == null ? "Main.java" : currentFile.getName());
        startActivityForResult(intent, REQUEST_SAVE_AS);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (requestCode == REQUEST_WORKSPACE_TREE) {
            try {
                int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                getContentResolver().takePersistableUriPermission(uri, flags);
                configureJavaFolders(uri);
            } catch (Exception e) {
                status.setText("Folder setup error: " + e.getMessage());
            }
            return;
        }
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
            if (requestCode == REQUEST_OPEN) {
                importPickedDocument(uri);
            } else if (requestCode == REQUEST_SAVE_AS) {
                currentUri = uri;
                writeUri(uri, editor.getText().toString());
                status.setText("Saved using Android file picker");
                updateFileLabel();
            }
        } catch (SecurityException ignored) {
            handlePickedUri(requestCode, uri);
        } catch (Exception e) {
            status.setText("File error: " + e.getMessage());
        }
    }

    private void handlePickedUri(int requestCode, Uri uri) {
        try {
            if (requestCode == REQUEST_OPEN) {
                importPickedDocument(uri);
            } else if (requestCode == REQUEST_SAVE_AS) {
                currentUri = uri;
                writeUri(uri, editor.getText().toString());
                status.setText("Saved using Android file picker");
            }
            updateFileLabel();
        } catch (Exception e) {
            status.setText("File error: " + e.getMessage());
        }
    }

    private void loadCurrentFile() {
        try {
            if (!currentFile.exists()) writeText(currentFile, STARTER);
            addOpenTab(currentFile);
            setEditorText(readText(currentFile));
            updateFileLabel();
            status.setText("Opened: " + currentFile.getName());
        } catch (Exception e) {
            status.setText("Open error: " + e.getMessage());
        }
    }

    private void saveFile() {
        try {
            if (currentUri != null) {
                writeUri(currentUri, editor.getText().toString());
                status.setText("Saved external file");
            } else {
                writeText(currentFile, editor.getText().toString());
                String treeText = getSharedPreferences(STORAGE_PREFS, MODE_PRIVATE).getString("tree_uri", null);
                String javaText = getSharedPreferences(STORAGE_PREFS, MODE_PRIVATE).getString("java_folder", null);
                String webText = getSharedPreferences(STORAGE_PREFS, MODE_PRIVATE).getString("web_folder", null);
                if (treeText != null && javaText != null && webText != null) {
                    syncFileToSaf(currentFile, Uri.parse(treeText), Uri.parse(javaText), Uri.parse(webText));
                }
                status.setText("Saved: " + currentFile.getName());
            }
            Toast.makeText(this, "File saved", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            status.setText("Save error: " + e.getMessage());
        }
    }

    private void showFind() {
        EditText query = new EditText(this);
        query.setSingleLine(true);
        query.setHint("Find text");
        new android.app.AlertDialog.Builder(this)
                .setTitle("Find in current file")
                .setView(query)
                .setPositiveButton("Find", (dialog, which) -> {
                    String needle = query.getText().toString();
                    if (needle.isEmpty()) return;
                    String source = editor.getText().toString();
                    int start = Math.max(0, editor.getSelectionStart());
                    int found = source.indexOf(needle, start);
                    if (found < 0) found = source.indexOf(needle);
                    if (found >= 0) {
                        editor.requestFocus();
                        editor.setSelection(found, found + needle.length());
                        status.setText("Found: " + needle);
                    } else {
                        status.setText("Not found: " + needle);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showReplace() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(8), dp(20), 0);

        EditText findInput = new EditText(this);
        findInput.setSingleLine(true);
        findInput.setHint("Text to find");
        panel.addView(findInput);

        EditText replaceInput = new EditText(this);
        replaceInput.setSingleLine(true);
        replaceInput.setHint("Replace with");
        panel.addView(replaceInput);

        new android.app.AlertDialog.Builder(this)
                .setTitle("Find and replace")
                .setView(panel)
                .setPositiveButton("Replace all", (dialog, which) -> {
                    String find = findInput.getText().toString();
                    if (find.isEmpty()) {
                        status.setText("Enter text to find");
                        return;
                    }
                    String source = editor.getText().toString();
                    int count = 0;
                    int from = 0;
                    while ((from = source.indexOf(find, from)) >= 0) {
                        count++;
                        from += find.length();
                    }
                    if (count == 0) {
                        status.setText("No matches found");
                        return;
                    }
                    String updated = source.replace(find, replaceInput.getText().toString());
                    int cursor = Math.max(0, editor.getSelectionStart());
                    editor.setText(updated);
                    editor.setSelection(Math.min(cursor, editor.length()));
                    status.setText("Replaced " + count + " occurrence(s)");
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void logJdkDiagnostics(String stage) {
        File home = jdkHome;
        File java = home == null ? null : new File(home, "bin/java");
        File javac = home == null ? null : new File(home, "bin/javac");
        File modules = home == null ? null : new File(home, "modules");
        File baseModuleJar = home == null ? null : new File(home, "lib/jars/java.base.jar");
        File jvmLibrary = home == null ? null : new File(home, "lib/server/libjvm.so");
        File nativeDir = new File(getApplicationInfo().nativeLibraryDir);
        File javaLauncher = new File(nativeDir, "libnicejava.so");
        File javacLauncher = new File(nativeDir, "libnicejavac.so");
        android.util.Log.i("NiceJava-JDK", "[DIAG][JDK][" + stage + "] home=" +
                (home == null ? "<null>" : home.getAbsolutePath()));
        android.util.Log.i("NiceJava-JDK", "[DIAG][JDK][" + stage + "] java=" +
                (java != null && java.isFile()) + ", executable=" +
                (java != null && java.canExecute()) + ", path=" + java);
        android.util.Log.i("NiceJava-JDK", "[DIAG][JDK][" + stage + "] javac=" +
                (javac != null && javac.isFile()) + ", executable=" +
                (javac != null && javac.canExecute()) + ", path=" + javac);
        android.util.Log.i("NiceJava-JDK", "[DIAG][JDK][" + stage + "] modulesDir=" +
                (modules != null && modules.isDirectory()) + ", path=" + modules);
        android.util.Log.i("NiceJava-JDK", "[DIAG][JDK][" + stage + "] javaBaseJar=" +
                (baseModuleJar != null && baseModuleJar.isFile()) + ", bytes=" +
                (baseModuleJar != null && baseModuleJar.isFile() ? baseModuleJar.length() : 0));
        android.util.Log.i("NiceJava-JDK", "[DIAG][JDK][" + stage + "] libjvm=" +
                (jvmLibrary != null && jvmLibrary.isFile()));
        android.util.Log.i("NiceJava-JDK", "[DIAG][JDK][" + stage + "] nativeLibraryDir=" +
                nativeDir.getAbsolutePath() + ", javaLauncher=" + javaLauncher.isFile() +
                "/" + javaLauncher.canExecute() + ", javacLauncher=" +
                javacLauncher.isFile() + "/" + javacLauncher.canExecute());
        android.util.Log.i("NiceJava-JDK", "[DIAG][JDK][" + stage + "] installed=" +
                (java != null && java.isFile() && javac != null && javac.isFile() &&
                        modules != null && modules.isDirectory() &&
                        baseModuleJar != null && baseModuleJar.isFile() &&
                        jvmLibrary != null && jvmLibrary.isFile()));
    }

    private boolean isJdkInstalled() {
        File java = new File(jdkHome, "bin/java");
        File javac = new File(jdkHome, "bin/javac");
        // MobileStudio's Android/Bionic OpenJDK uses modules/ plus
        // lib/jars/*.jar; it does not ship the desktop lib/modules jimage.
        File modules = new File(jdkHome, "modules");
        File baseModuleJar = new File(jdkHome, "lib/jars/java.base.jar");
        File jvmLibrary = new File(jdkHome, "lib/server/libjvm.so");
        return java.isFile() && javac.isFile() && modules.isDirectory()
                && baseModuleJar.isFile() && jvmLibrary.isFile();
    }

    private File getJavaLibrariesDirectory() {
        return new File(getFilesDir(), "java-libs");
    }

    private String getJavaLibrariesClasspath() throws Exception {
        File[] jars = getJavaLibrariesDirectory().listFiles((dir, name) -> name.endsWith(".jar"));
        if (jars == null || jars.length == 0) {
            throw new IllegalStateException("Offline Java/Kotlin libraries are not installed.");
        }
        StringBuilder classpath = new StringBuilder();
        for (File jar : jars) {
            if (classpath.length() > 0) classpath.append(File.pathSeparator);
            classpath.append(jar.getAbsolutePath());
        }
        return classpath.toString();
    }

    private void installJavaProjectLibraries() {
        status.setText("Installing offline Java libraries…");
        new Thread(() -> {
            String message;
            boolean ok = false;
            try {
                int count = ensureJavaLibrariesInstalled();
                message = count + " offline Java library JAR files are ready.\n\n" +
                        "Use imports such as com.google.gson.Gson, " +
                        "org.apache.commons.lang3.StringUtils, okhttp3.OkHttpClient, " +
                        "org.h2.Driver, and org.slf4j.Logger.";
                ok = true;
            } catch (Exception e) {
                message = "Library installation failed: " + e.getMessage();
            }
            final boolean success = ok;
            final String result = message;
            runOnUiThread(() -> {
                status.setText(success ? "Offline Java libraries installed" : "Java library installation failed");
                new android.app.AlertDialog.Builder(this)
                        .setTitle(success ? "Java Libraries Ready" : "Library Error")
                        .setMessage(result)
                        .setPositiveButton("OK", null).show();
            });
        }, "Java-Library-Installer").start();
    }

    private int ensureJavaLibrariesInstalled() throws Exception {
        String[] assets = getAssets().list("java-libs");
        if (assets == null || assets.length == 0) {
            throw new IllegalStateException("No bundled JAR files found in APK assets. Rebuild the APK after bundleJavaProjectLibraries.");
        }
        java.util.Arrays.sort(assets);
        File destination = getJavaLibrariesDirectory();
        if (!destination.exists() && !destination.mkdirs()) {
            throw new IllegalStateException("Cannot create Java library folder: " + destination);
        }

        // JAR ZIP validation is expensive on every Run. Once the bundled libraries
        // have been fully verified for this installed APK, use a lightweight
        // existence/size check on subsequent Java and Kotlin runs.
        long apkUpdated = getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime;
        String verificationKey = apkUpdated + ":" + java.util.Arrays.toString(assets);
        android.content.SharedPreferences prefs = getSharedPreferences("nicejava_ide", MODE_PRIVATE);
        boolean previouslyVerified = verificationKey.equals(prefs.getString("java_libraries_verified", ""));
        int ready = 0;
        boolean fastPathValid = previouslyVerified;
        if (previouslyVerified) {
            for (String name : assets) {
                if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) continue;
                File target = new File(destination, name);
                if (target.isFile() && target.length() >= 22) ready++;
                else { fastPathValid = false; break; }
            }
            if (fastPathValid && ready > 0) return ready;
            ready = 0;
        }

        byte[] buffer = new byte[32 * 1024];
        for (String name : assets) {
            if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) continue;
            File target = new File(destination, name);
            if (target.isFile() && isValidJar(target)) {
                ready++;
                continue;
            }
            if (target.exists() && !target.delete()) {
                throw new IllegalStateException("Cannot replace damaged library: " + name);
            }
            File temp = new File(destination, name + ".part");
            if (temp.exists()) temp.delete();
            try (InputStream input = getAssets().open("java-libs/" + name);
                 FileOutputStream output = new FileOutputStream(temp)) {
                int read;
                while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
                output.getFD().sync();
            } catch (Exception copyError) {
                temp.delete();
                throw copyError;
            }
            if (!isValidJar(temp)) {
                temp.delete();
                throw new IllegalStateException("Bundled library is not a valid JAR: " + name);
            }
            if (!temp.renameTo(target)) {
                temp.delete();
                throw new IllegalStateException("Cannot activate library: " + name);
            }
            ready++;
        }
        if (ready == 0) {
            throw new IllegalStateException("No .jar files found in APK assets/java-libs. Check Gradle bundleJavaProjectLibraries task.");
        }
        prefs.edit().putString("java_libraries_verified", verificationKey).apply();
        return ready;
    }

    private boolean isValidJar(File file) {
        if (file == null || !file.isFile() || file.length() < 22) return false;
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(file)) {
            return zip.entries().hasMoreElements();
        } catch (Exception invalid) {
            return false;
        }
    }

    private void installBundledJdk() {
        if (isJdkInstalled()) {
            status.setText("OpenJDK 21 is already extracted");
            showJdkDetails();
            return;
        }
        if (!"arm64-v8a".equals(Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "")) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("ARM64 device required")
                    .setMessage("This bundled OpenJDK build targets Android ARM64 (arm64-v8a).")
                    .setPositiveButton("OK", null).show();
            return;
        }
        long free = new StatFs(getFilesDir().getAbsolutePath()).getAvailableBytes();
        if (free < 1200L * 1024L * 1024L) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Storage space is low")
                    .setMessage("Please keep at least 1.2 GB free in internal storage before extracting the full JDK.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Install bundled OpenJDK 21?")
                .setMessage("The full ARM64 JDK archive is already inside this APK. Extraction needs substantial internal storage and may take several minutes. No internet download is required on the phone.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Install", (dialog, which) -> extractBundledJdk())
                .show();
    }

    private void extractBundledJdk() {
        android.app.ProgressDialog progress = new android.app.ProgressDialog(this);
        progress.setTitle("Installing OpenJDK 21");
        progress.setMessage("Extracting full offline toolchain…");
        progress.setIndeterminate(true);
        progress.setCancelable(false);
        progress.show();

        new Thread(() -> {
            File staging = new File(getFilesDir(), "openjdk-21-installing");
            boolean success = false;
            String error = null;
            try {
                android.util.Log.i("NiceJava-JDK", "[DIAG][INSTALL_STAGE] begin staging=" + staging +
                        ", freeBytes=" + new StatFs(getFilesDir().getAbsolutePath()).getAvailableBytes());
                deleteTree(staging);
                if (!staging.mkdirs()) throw new IllegalStateException("Cannot create JDK folder");
                int extractedEntries = 0;
                long extractedBytes = 0L;
                try (InputStream raw = openBundledJdkArchive();
                     java.io.PushbackInputStream probe = new java.io.PushbackInputStream(raw, 2)) {
                    int first = probe.read();
                    int second = probe.read();
                    if (second >= 0) probe.unread(second);
                    if (first >= 0) probe.unread(first);
                    // Depending on Android asset packaging, .tar.gz may be
                    // delivered as a decompressed .tar entry. Detect the bytes,
                    // not just the filename, before choosing the input stream.
                    InputStream payload = (first == 0x1f && second == 0x8b)
                            ? new GzipCompressorInputStream(probe) : probe;
                    android.util.Log.i("NiceJava-JDK", "[DIAG][ARCHIVE_HEADER] firstByte=" + first +
                            ", secondByte=" + second + ", gzip=" + (first == 0x1f && second == 0x8b));
                    try (TarArchiveInputStream tar = new TarArchiveInputStream(payload)) {
                    TarArchiveEntry entry;
                    byte[] buffer = new byte[64 * 1024];
                    while ((entry = tar.getNextTarEntry()) != null) {
                        extractedEntries++;
                        File output = new File(staging, entry.getName()).getCanonicalFile();
                        String base = staging.getCanonicalPath() + File.separator;
                        if (!output.getPath().startsWith(base) && !output.equals(staging)) {
                            throw new SecurityException("Unsafe path in JDK archive");
                        }
                        if (entry.isDirectory()) {
                            if (!output.exists() && !output.mkdirs()) throw new IllegalStateException("Cannot create " + entry.getName());
                        } else if (entry.isSymbolicLink()) {
                            File parent = output.getParentFile();
                            if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IllegalStateException("Cannot create link folder");
                            File resolvedTarget = new File(parent, entry.getLinkName()).getCanonicalFile();
                            if (!resolvedTarget.getPath().startsWith(staging.getCanonicalPath() + File.separator)) throw new SecurityException("Unsafe symlink in JDK archive");
                            android.system.Os.symlink(entry.getLinkName(), output.getAbsolutePath());
                        } else if (entry.isLink()) {
                            File target = new File(staging, entry.getLinkName()).getCanonicalFile();
                            if (!target.getPath().startsWith(staging.getCanonicalPath() + File.separator) || !target.exists()) throw new SecurityException("Unsafe or missing hardlink target");
                            File parent = output.getParentFile();
                            if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IllegalStateException("Cannot create hardlink folder");
                            android.system.Os.link(target.getAbsolutePath(), output.getAbsolutePath());
                        } else if (entry.isFile()) {
                            File parent = output.getParentFile();
                            if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IllegalStateException("Cannot create " + parent);
                            try (FileOutputStream out = new FileOutputStream(output)) {
                                int count;
                                while ((count = tar.read(buffer)) != -1) {
                                    out.write(buffer, 0, count);
                                    extractedBytes += count;
                                }
                            }
                            if ((entry.getMode() & 0111) != 0) output.setExecutable(true, false);
                        }
                    }
                    android.util.Log.i("NiceJava-JDK", "[DIAG][EXTRACTION_COMPLETE] entries=" +
                            extractedEntries + ", fileBytes=" + extractedBytes + ", staging=" + staging);
                    }
                }
                File home = findJdkHome(staging, 0);
                android.util.Log.i("NiceJava-JDK", "[DIAG][JDK_HOME_FOUND] " + home);
                if (home == null) throw new IllegalStateException("JDK bin/java and bin/javac were not found in the archive");
                File destination = jdkHome;
                deleteTree(destination);
                if (!home.equals(staging)) {
                    if (!home.renameTo(destination)) throw new IllegalStateException("Cannot move extracted JDK into place");
                    deleteTree(staging);
                } else if (!staging.renameTo(destination)) {
                    throw new IllegalStateException("Cannot finalize JDK installation");
                }
                jdkHome = destination;
                // Preserve executable permissions even if the extraction filesystem
                // did not retain the TAR mode bits.
                File binDirectory = new File(jdkHome, "bin");
                File[] executables = binDirectory.listFiles();
                if (executables != null) {
                    for (File executable : executables) {
                        if (executable.isFile()) executable.setExecutable(true, false);
                    }
                }
                File javaBinary = new File(jdkHome, "bin/java");
                File javacBinary = new File(jdkHome, "bin/javac");
                File modulesDirectory = new File(jdkHome, "modules");
                File baseModuleJar = new File(jdkHome, "lib/jars/java.base.jar");
                File jvmLibrary = new File(jdkHome, "lib/server/libjvm.so");
                if (javaBinary.isFile()) javaBinary.setExecutable(true, false);
                if (javacBinary.isFile()) javacBinary.setExecutable(true, false);
                if (!javaBinary.isFile() || !javacBinary.isFile() ||
                        !modulesDirectory.isDirectory() || !baseModuleJar.isFile() || !jvmLibrary.isFile()) {
                    throw new IllegalStateException("Extracted Android JDK is incomplete. java=" +
                            javaBinary.isFile() + " (" + javaBinary.getAbsolutePath() + ")" +
                            ", javac=" + javacBinary.isFile() + " (" + javacBinary.getAbsolutePath() + ")" +
                            ", modules directory=" + modulesDirectory.isDirectory() +
                            ", java.base.jar=" + baseModuleJar.isFile() +
                            ", libjvm.so=" + jvmLibrary.isFile() +
                            ". Extracted folder: " + jdkHome.getAbsolutePath());
                }
                if (!javaBinary.canExecute() || !javacBinary.canExecute()) {
                    throw new IllegalStateException("JDK files exist but Android could not mark them executable. java executable=" +
                            javaBinary.canExecute() + ", javac executable=" + javacBinary.canExecute());
                }

                // Do not report a successful install merely because files were extracted.
                // Execute the actual packaged ARM64 launchers, compile a Java program,
                // and run it before marking the toolchain ready.
                File smokeDir = new File(getFilesDir(), "jdk-install-smoke-test");
                deleteTree(smokeDir);
                if (!smokeDir.mkdirs()) throw new IllegalStateException("Cannot create JDK smoke-test folder");
                try {
                    String javaVersion = runJdkCommand(javaBinary, "-version");
                    String javacVersion = runJdkCommand(javacBinary, "-version");
                    File smokeSource = new File(smokeDir, "NiceJdkSmokeTest.java");
                    writeText(smokeSource, "public class NiceJdkSmokeTest { public static void main(String[] args) { System.out.println(21021); } }");
                    runJdkCommand(javacBinary, "-d", smokeDir.getAbsolutePath(), smokeSource.getAbsolutePath());
                    String smokeOutput = runJdkCommand(javaBinary, "-cp", smokeDir.getAbsolutePath(), "NiceJdkSmokeTest");
                    if (!smokeOutput.contains("21021")) {
                        throw new IllegalStateException("JDK compiled program returned unexpected output: " + smokeOutput);
                    }
                    android.util.Log.i("NiceJava-JDK", "[DIAG][JDK][SMOKE_TEST_PASS] " +
                            javaVersion + " | " + javacVersion + " | output=21021");
                } finally {
                    deleteTree(smokeDir);
                }
                success = true;
                logJdkDiagnostics("INSTALL_SUCCESS");
            } catch (Exception e) {
                error = e.getClass().getSimpleName() + ": " + e.getMessage();
                android.util.Log.e("NiceJava-JDK", "[DIAG][JDK][INSTALL_FAILED] " + error, e);
                logJdkDiagnostics("INSTALL_FAILED");
                deleteTree(staging);
                deleteTree(jdkHome);
            }
            final boolean installed = success;
            final String failure = error;
            runOnUiThread(() -> {
                progress.dismiss();
                if (installed) {
                    status.setText("OpenJDK 21 installed • Java compile/run test passed");
                    showJdkDetails();
                } else {
                    status.setText("JDK extraction failed");
                    new android.app.AlertDialog.Builder(this).setTitle("JDK installation failed")
                            .setMessage(failure == null ? "Unknown error" : failure)
                            .setPositiveButton("OK", null).show();
                }
            });
        }, "Jdk21-Extractor").start();
    }

    private InputStream openBundledJdkArchive() throws Exception {
        // Android Gradle may normalize the asset entry name from .tar.gz to .tar.
        // The bytes remain the original gzip-compressed TAR, so extraction still
        // uses GzipCompressorInputStream below for either asset name.
        final String[] candidates = {"jdk21-android.tar.gz", "jdk21-android.tar"};
        java.io.FileNotFoundException lastMissing = null;
        for (String candidate : candidates) {
            try {
                return getAssets().open(candidate);
            } catch (java.io.FileNotFoundException missing) {
                lastMissing = missing;
            }
        }

        String[] rootAssets = getAssets().list("");
        StringBuilder found = new StringBuilder();
        if (rootAssets != null) {
            for (String asset : rootAssets) {
                if (found.length() > 0) found.append(", ");
                found.append(asset);
            }
        }
        java.io.FileNotFoundException error = new java.io.FileNotFoundException(
                "Bundled JDK archive not found. Tried assets/jdk21-android.tar.gz and " +
                "assets/jdk21-android.tar. APK root assets: [" + found + "]");
        if (lastMissing != null) error.initCause(lastMissing);
        throw error;
    }

    private File findJdkHome(File folder, int depth) {
        if (folder == null || depth > 4) return null;
        File java = new File(folder, "bin/java");
        File javac = new File(folder, "bin/javac");
        if (java.isFile() && javac.isFile()) return folder;
        File[] children = folder.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory()) {
                    File found = findJdkHome(child, depth + 1);
                    if (found != null) return found;
                }
            }
        }
        return null;
    }

    private void showJdkDetails() {
        String message = "JDK: OpenJDK 21 ARM64/Bionic" +
                "\\njava: " + new File(jdkHome, "bin/java").isFile() +
                "\\njavac: " + new File(jdkHome, "bin/javac").isFile() +
                "\\nmodules/: " + new File(jdkHome, "modules").isDirectory() +
                "\\njava.base.jar: " + new File(jdkHome, "lib/jars/java.base.jar").isFile() +
                "\\nlibjvm.so: " + new File(jdkHome, "lib/server/libjvm.so").isFile() +
                "\\njar: " + new File(jdkHome, "bin/jar").isFile() +
                "\\njavadoc: " + new File(jdkHome, "bin/javadoc").isFile() +
                "\\njshell: " + new File(jdkHome, "bin/jshell").isFile() +
                "\\n\\nRun Engine Status to execute java -version, javac -version, compile and run tests.";
        new android.app.AlertDialog.Builder(this).setTitle("OpenJDK 21")
                .setMessage(message).setPositiveButton("OK", null).show();
    }

    private void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        file.delete();
    }

    private void showDeviceInfo() {
        String[] abis = Build.SUPPORTED_ABIS;
        StringBuilder abiText = new StringBuilder();
        for (int i = 0; i < abis.length; i++) {
            if (i > 0) abiText.append(", ");
            abiText.append(abis[i]);
        }

        StatFs storage = new StatFs(getFilesDir().getAbsolutePath());
        long freeBytes = storage.getAvailableBytes();
        String freeSpace = android.text.format.Formatter.formatShortFileSize(this, freeBytes);
        boolean arm64 = false;
        for (String abi : abis) {
            if ("arm64-v8a".equals(abi)) arm64 = true;
        }

        String report = "Android API: " + Build.VERSION.SDK_INT +
                "\\nSupported ABIs: " + abiText +
                "\\n64-bit ARM available: " + (arm64 ? "Yes" : "No") +
                "\\nApp internal free space: " + freeSpace +
                "\\n\\nOpenJDK 21 bundle is not installed yet. This check only reports device details; it does not prove that native JDK executables can run.";
        new android.app.AlertDialog.Builder(this)
                .setTitle("Device compatibility")
                .setMessage(report)
                .setPositiveButton("OK", null)
                .show();
    }

    private void previewCurrentHtml() {
        try {
            saveCurrentBeforeSwitch();
            if (currentUri != null || currentFile == null) {
                status.setText("Save the web project inside Workspace before previewing it.");
                return;
            }

            File htmlFile = currentFile;
            String ext = getCurrentExtension();
            if ("css".equals(ext) || "js".equals(ext)) {
                File folder = currentFile.getParentFile();
                File index = new File(folder, "index.html");
                File main = new File(folder, "main.html");
                if (index.isFile()) htmlFile = index;
                else if (main.isFile()) htmlFile = main;
                else {
                    File[] candidates = folder.listFiles((dir, name) ->
                            name.toLowerCase(java.util.Locale.ROOT).endsWith(".html")
                                    || name.toLowerCase(java.util.Locale.ROOT).endsWith(".htm"));
                    if (candidates != null && candidates.length > 0) htmlFile = candidates[0];
                }
            }
            String htmlExt = htmlFile.getName().toLowerCase(java.util.Locale.ROOT);
            if (!htmlExt.endsWith(".html") && !htmlExt.endsWith(".htm")) {
                status.setText("Create index.html in this folder, then Run HTML/CSS/JS.");
                return;
            }

            WebView web = new WebView(this);
            WebSettings settings = web.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setAllowFileAccess(true);
            settings.setAllowContentAccess(true);
            settings.setLoadsImagesAutomatically(true);
            web.setWebViewClient(new android.webkit.WebViewClient());
            web.setWebChromeClient(new android.webkit.WebChromeClient());

            boolean darkTheme = getSharedPreferences("nicejava_ide", MODE_PRIVATE)
                    .getBoolean("dark_theme", false);
            int headerColor = darkTheme ? 0xFF111827 : 0xFFE7EDF6;
            int titleColor = darkTheme ? 0xFFE5E7EB : 0xFF1F2937;
            int pageColor = darkTheme ? 0xFF090E18 : 0xFFF2F5FA;

            android.app.Dialog[] dialogHolder = new android.app.Dialog[1];
            LinearLayout previewRoot = new LinearLayout(this);
            previewRoot.setOrientation(LinearLayout.VERTICAL);
            previewRoot.setBackgroundColor(pageColor);

            // Keep preview controls in their own header, outside the webpage viewport.
            LinearLayout previewHeader = new LinearLayout(this);
            previewHeader.setGravity(Gravity.CENTER_VERTICAL);
            previewHeader.setPadding(dp(12), 0, dp(6), 0);
            previewHeader.setBackgroundColor(headerColor);

            TextView previewTitle = new TextView(this);
            previewTitle.setText("LIVE PREVIEW");
            previewTitle.setTextColor(titleColor);
            previewTitle.setTextSize(13);
            previewTitle.setTypeface(null, android.graphics.Typeface.BOLD);
            previewHeader.addView(previewTitle, new LinearLayout.LayoutParams(0, dp(34), 1f));

            Button closePreview = new Button(this);
            closePreview.setText("✕");
            closePreview.setAllCaps(false);
            closePreview.setTextSize(16);
            closePreview.setMinWidth(dp(34));
            closePreview.setMinHeight(dp(30));
            closePreview.setPadding(0, 0, 0, 0);
            closePreview.setOnClickListener(v -> {
                if (dialogHolder[0] != null) dialogHolder[0].dismiss();
            });
            previewHeader.addView(closePreview, new LinearLayout.LayoutParams(dp(36), dp(30)));
            previewRoot.addView(previewHeader, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(38)));
            previewRoot.addView(web, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

            android.app.Dialog dialog = new android.app.Dialog(this,
                    android.R.style.Theme_Material_NoActionBar_Fullscreen);
            dialogHolder[0] = dialog;
            dialog.setContentView(previewRoot);
            dialog.setOnDismissListener(d -> web.destroy());
            dialog.show();
            if (dialog.getWindow() != null) {
                dialog.getWindow().setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT,
                        android.view.WindowManager.LayoutParams.MATCH_PARENT);
            }

            // Load the saved HTML file directly so relative CSS, JS, images and other
            // workspace assets resolve from the same project directory.
            web.loadUrl(android.net.Uri.fromFile(htmlFile).toString());
            status.setText("Running web project • HTML + linked CSS + JavaScript");
        } catch (Exception e) {
            status.setText("Web preview error: " + e.getMessage());
        }
    }

    private File findKotlinCompilerHome(File folder) {
        if (folder == null || !folder.isDirectory()) return null;
        File lib = new File(folder, "lib");
        File compiler = new File(lib, "kotlin-compiler.jar");
        File stdlib = new File(lib, "kotlin-stdlib.jar");
        if (compiler.isFile() && compiler.length() > 100_000L
                && stdlib.isFile() && stdlib.length() > 100_000L) return folder;
        File[] children = folder.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory()) {
                    File found = findKotlinCompilerHome(child);
                    if (found != null) return found;
                }
            }
        }
        return null;
    }

    private File getKotlinCompilerHome() {
        File root = new File(getFilesDir(), "kotlin-compiler");
        File found = findKotlinCompilerHome(root);
        return found != null ? found : new File(root, "kotlinc");
    }

    // Build an Android-safe compiler classpath. Jansi's bundled native library
    // targets glibc Linux and cannot load on Android/Bionic. Scripting plugins
    // are not needed for ordinary .kt files and can pull in optional script APIs.
    private String getKotlinCompilerClasspath(File compilerLib, boolean includeScripting) throws Exception {
        File[] jars = compilerLib.listFiles((dir, name) ->
                name.toLowerCase(java.util.Locale.ROOT).endsWith(".jar"));
        if (jars == null || jars.length == 0) {
            throw new IllegalStateException("Kotlin compiler JAR files are missing: " + compilerLib);
        }
        java.util.Arrays.sort(jars, (a, b) -> a.getName().compareTo(b.getName()));
        StringBuilder classpath = new StringBuilder();
        for (File jar : jars) {
            String name = jar.getName().toLowerCase(java.util.Locale.ROOT);
            if (name.startsWith("jansi") || name.contains("jansi-native")) continue;
            if (!includeScripting && (name.startsWith("kotlin-scripting-") ||
                    name.startsWith("kotlin-main-kts") || name.startsWith("kotlin-script-runtime"))) continue;
            if (!jar.isFile() || jar.length() < 22) continue;
            if (classpath.length() > 0) classpath.append(File.pathSeparator);
            classpath.append(jar.getAbsolutePath());
        }
        if (classpath.length() == 0) throw new IllegalStateException("No Android-compatible Kotlin compiler JARs found.");
        return classpath.toString();
    }

    private boolean isKotlinCompilerInstalled() {
        return findKotlinCompilerHome(new File(getFilesDir(), "kotlin-compiler")) != null;
    }

    private File ensureKotlinCompilerInstalled() throws Exception {
        if (isKotlinCompilerInstalled()) return getKotlinCompilerHome();
        File destination = new File(getFilesDir(), "kotlin-compiler");
        File staging = new File(getFilesDir(), "kotlin-compiler-installing");
        long free = new StatFs(getFilesDir().getAbsolutePath()).getAvailableBytes();
        if (free < 450L * 1024L * 1024L) {
            throw new IllegalStateException("At least 450 MB free internal storage is required to extract the offline Kotlin compiler.");
        }
        deleteTree(staging);
        if (!staging.mkdirs()) throw new IllegalStateException("Cannot create Kotlin compiler folder.");
        try (InputStream raw = getAssets().open("kotlin-compiler-2.4.21.zip");
             ZipInputStream zip = new ZipInputStream(raw)) {
            ZipEntry entry;
            byte[] buffer = new byte[64 * 1024];
            String base = staging.getCanonicalPath() + File.separator;
            while ((entry = zip.getNextEntry()) != null) {
                File output = new File(staging, entry.getName()).getCanonicalFile();
                if (!output.getPath().startsWith(base)) {
                    throw new SecurityException("Unsafe path in Kotlin compiler archive.");
                }
                if (entry.isDirectory()) {
                    if (!output.exists() && !output.mkdirs()) {
                        throw new IllegalStateException("Cannot create compiler folder: " + entry.getName());
                    }
                } else {
                    File parent = output.getParentFile();
                    if (parent != null && !parent.exists() && !parent.mkdirs()) {
                        throw new IllegalStateException("Cannot create compiler folder.");
                    }
                    try (FileOutputStream fileOut = new FileOutputStream(output)) {
                        int count;
                        while ((count = zip.read(buffer)) != -1) fileOut.write(buffer, 0, count);
                    }
                }
                zip.closeEntry();
            }
        } catch (Exception e) {
            deleteTree(staging);
            throw e;
        }
        File stagedHome = findKotlinCompilerHome(staging);
        if (stagedHome == null) {
            deleteTree(staging);
            throw new IllegalStateException("The bundled Kotlin compiler archive is incomplete. " +
                    "Expected non-empty kotlinc/lib/kotlin-compiler.jar and kotlinc/lib/kotlin-stdlib.jar " +
                    "at any archive root. The ZIP may be truncated or may not contain the command-line compiler.");
        }
        deleteTree(destination);
        if (!staging.renameTo(destination)) {
            deleteTree(staging);
            throw new IllegalStateException("Cannot activate the extracted Kotlin compiler.");
        }
        return getKotlinCompilerHome();
    }

    private void runKotlinProject() {
        try {
            currentFile = normalizeKotlinFileExtension(currentFile);
            updateFileLabel();
        } catch (Exception repairError) {
            status.setText("Kotlin file error: " + repairError.getMessage());
            return;
        }
        if (!isJdkInstalled()) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("OpenJDK 21 is not installed")
                    .setMessage("Install the bundled OpenJDK 21 first. Kotlin/JVM uses this offline runtime to compile and run programs.")
                    .setPositiveButton("Install JDK", (dialog, which) -> installBundledJdk())
                    .setNegativeButton("Cancel", null).show();
            return;
        }
        setIdeStatus("[PREPARE] Saving Kotlin workspace and checking compiler…");
        new Thread(() -> {
            boolean success = false;
            String report;
            try {
                if (currentUri != null || currentFile == null) {
                    throw new IllegalStateException("Save the Kotlin file inside Workspace before running.");
                }
                // Avoid a slow Android SAF query/copy on every Run. The local workspace
                // is authoritative for compilation; normal Save still mirrors externally.
                String editorSource = editor.getText().toString();
                if (!currentFile.isFile() || !editorSource.equals(readText(currentFile))) {
                    writeText(currentFile, editorSource);
                }
                long runPreparationStarted = android.os.SystemClock.elapsedRealtime();
                ensureJavaLibrariesInstalled();
                String projectLibraryClasspath = getJavaLibrariesClasspath();
                android.util.Log.i("NiceJava-Performance", "[KOTLIN][LIBRARIES_READY] elapsedMs=" +
                        (android.os.SystemClock.elapsedRealtime() - runPreparationStarted));
                setIdeStatus("[PREPARE] Checking offline Kotlin compiler…");
                long compilerCheckStarted = android.os.SystemClock.elapsedRealtime();
                File compilerHome = ensureKotlinCompilerInstalled();
                android.util.Log.i("NiceJava-Performance", "[KOTLIN][COMPILER_READY] elapsedMs=" +
                        (android.os.SystemClock.elapsedRealtime() - compilerCheckStarted));
                File compilerLib = new File(compilerHome, "lib");
                String compilerClassPath = getKotlinCompilerClasspath(compilerLib, "kts".equals(getCurrentExtension()));
                String extension = getCurrentExtension();
                if ("kts".equals(extension)) {
                    setIdeStatus("[COMPILE + RUN] Kotlin script engine started…");
                    String output = runJdkCommand(new File(jdkHome, "bin/java"), 120,
                            "-cp", compilerClassPath,
                            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                            "-kotlin-home", compilerHome.getAbsolutePath(),
                            "-classpath", projectLibraryClasspath,
                            "-script", currentFile.getAbsolutePath());
                    success = true;
                    report = "KOTLIN SCRIPT SUCCESSFUL\n\n" +
                            (output.trim().isEmpty() ? "(Script finished with no output)" : cleanProgramOutput(output));
                } else {
                    List<File> sources = new ArrayList<>();
                    collectKotlinFiles(workspace, sources);
                    if (sources.isEmpty()) throw new IllegalStateException("No .kt source files found in Workspace.");
                    File buildDirectory = new File(getFilesDir(), "kotlin-build");
                    if (!buildDirectory.exists() && !buildDirectory.mkdirs()) {
                        throw new IllegalStateException("Cannot create Kotlin build folder.");
                    }
                    File outputJar = new File(buildDirectory, "nice-kotlin-program.jar");
                    File stamp = new File(buildDirectory, "project.sha256");
                    long fingerprintStarted = android.os.SystemClock.elapsedRealtime();
                    String fingerprint = fingerprintKotlinProject(workspace,
                            getJavaLibrariesDirectory(), compilerLib);
                    android.util.Log.i("NiceJava-Performance", "[KOTLIN][FINGERPRINT_READY] elapsedMs=" +
                            (android.os.SystemClock.elapsedRealtime() - fingerprintStarted));
                    boolean needsCompile = !outputJar.isFile() || outputJar.length() == 0 ||
                            !stamp.isFile() || !fingerprint.equals(readText(stamp).trim());
                    if (needsCompile) {
                        if (outputJar.exists() && !outputJar.delete()) {
                            throw new IllegalStateException("Cannot replace previous Kotlin build output.");
                        }
                        List<String> compilerArgs = new ArrayList<>();
                        compilerArgs.add("-kotlin-home");
                        compilerArgs.add(compilerHome.getAbsolutePath());
                        compilerArgs.add("-include-runtime");
                        compilerArgs.add("-classpath");
                        compilerArgs.add(projectLibraryClasspath);
                        compilerArgs.add("-d");
                        compilerArgs.add(outputJar.getAbsolutePath());
                        for (File source : sources) compilerArgs.add(source.getAbsolutePath());
                        List<String> command = new ArrayList<>();
                        command.add("-Djava.io.tmpdir=" + getCacheDir().getAbsolutePath());
                        command.add("-Dorg.fusesource.jansi.Ansi.disable=true");
                        command.add("-Djansi.mode=strip");
                        command.add("-cp");
                        command.add(compilerClassPath);
                        command.add("org.jetbrains.kotlin.cli.jvm.K2JVMCompiler");
                        command.addAll(compilerArgs);
                        setIdeStatus("[COMPILE] Kotlin compiler started • " + sources.size() + " source file(s)");
                        runJdkCommand(new File(jdkHome, "bin/java"), 180, command.toArray(new String[0]));
                        if (!outputJar.isFile() || outputJar.length() == 0) {
                            throw new IllegalStateException("Kotlin compiler exited without creating the output JAR.");
                        }
                        writeText(stamp, fingerprint);
                        setIdeStatus("[COMPILE DONE] Kotlin build successful • output cached");
                    } else {
                        setIdeStatus("[CACHE HIT] Kotlin sources unchanged • compilation skipped");
                    }

                    String sourceText = readText(currentFile);
                    java.util.regex.Matcher packageMatcher = java.util.regex.Pattern
                            .compile("(?m)^\\s*package\\s+([A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*)")
                            .matcher(sourceText);
                    String packageName = packageMatcher.find() ? packageMatcher.group(1) : "";
                    String fileName = currentFile.getName().toLowerCase(java.util.Locale.ROOT);
                    String classBaseName;
                    if (fileName.endsWith(".kt.java")) classBaseName = currentFile.getName().substring(0, currentFile.getName().length() - 8);
                    else classBaseName = currentFile.getName().substring(0, currentFile.getName().length() - 3);
                    // Kotlin's default file-facade class starts with an uppercase
                    // first character, even when the source filename is lowercase.
                    // Keep the remaining characters intact (spaces and "(2)" are valid
                    // in JVM binary names); do not lowercase the derived class name.
                    String className = classBaseName.isEmpty() ? "Kt"
                            : classBaseName.substring(0, 1).toUpperCase(java.util.Locale.ROOT)
                                    + classBaseName.substring(1) + "Kt";
                    String mainClass = packageName.isEmpty() ? className : packageName + "." + className;
                    setIdeStatus("[RUN] Starting Kotlin program • " + mainClass);
                    String output = runJdkCommand(new File(jdkHome, "bin/java"), 60,
                            "-Dfile.encoding=UTF-8",
                            "-Djava.io.tmpdir=" + getCacheDir().getAbsolutePath(), "-cp",
                            outputJar.getAbsolutePath() + File.pathSeparator + projectLibraryClasspath, mainClass);
                    success = true;
                    report = cleanProgramOutput(output);
                }
            } catch (Exception e) {
                report = "KOTLIN BUILD / RUN FAILED\n\n" + e.getMessage();
            }
            final boolean ok = success;
            final String result = report;
            runOnUiThread(() -> {
                setIdeStatus(ok ? "[DONE] Kotlin run completed • success" : "[FAILED] Kotlin run failed • see error output");
                showConsoleResult(ok, result);
            });
        }, "NiceKotlin-CompileRun").start();
    }

    private void collectKotlinFiles(File folder, List<File> output) {
        if (folder == null) return;
        try {
            File canonicalRoot = workspace.getCanonicalFile();
            File canonicalFolder = folder.getCanonicalFile();
            String rootPath = canonicalRoot.getPath() + File.separator;
            if (!canonicalFolder.equals(canonicalRoot)
                    && !canonicalFolder.getPath().startsWith(rootPath)) return;
            // Ignore recovery/import folders created from invalid external paths.
            // They may contain stale Main.kt copies and generate duplicate MainKt classes.
            String folderName = canonicalFolder.getName().toLowerCase(java.util.Locale.ROOT);
            if (folderName.startsWith("(invalid") || folderName.equals("invalid")
                    || folderName.equals(".git") || folderName.equals("build")
                    || folderName.equals(".gradle")) return;
            File[] children = canonicalFolder.listFiles();
            if (children == null) return;
            for (File child : children) {
                if (child.isDirectory()) collectKotlinFiles(child, output);
                else if (child.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".kt")
                        || child.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".kt.java")) {
                    File canonicalChild = child.getCanonicalFile();
                    if (canonicalChild.getPath().startsWith(rootPath)) output.add(canonicalChild);
                }
            }
        } catch (Exception ignored) {
            android.util.Log.w("NiceIDE-Kotlin", "Skipping inaccessible Kotlin source folder: " + folder);
        }
    }

    private String fingerprintKotlinProject(File sourceRoot, File libraryDirectory,
                                             File compilerLibraryDirectory) throws Exception {
        List<File> inputs = new ArrayList<>();
        collectKotlinFiles(sourceRoot, inputs);
        addJarFiles(libraryDirectory, inputs);
        java.util.Collections.sort(inputs, (a, b) ->
                a.getAbsolutePath().compareTo(b.getAbsolutePath()));
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[32768];
        for (File file : inputs) {
            digest.update(file.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
            try (InputStream in = new FileInputStream(file)) {
                int n;
                while ((n = in.read(buffer)) != -1) digest.update(buffer, 0, n);
            }
        }
        // Kotlin compiler archives are immutable after installation. Avoid reading
        // hundreds of MB of compiler JAR data on every Run just to validate cache.
        // Source files and project libraries above are still content-hashed.
        File[] compilerJars = compilerLibraryDirectory == null ? null :
                compilerLibraryDirectory.listFiles((dir, name) ->
                        name.toLowerCase(java.util.Locale.ROOT).endsWith(".jar"));
        if (compilerJars != null) {
            java.util.Arrays.sort(compilerJars, (a, b) -> a.getName().compareTo(b.getName()));
            for (File jar : compilerJars) {
                digest.update(jar.getName().getBytes(StandardCharsets.UTF_8));
                digest.update(Long.toString(jar.length()).getBytes(StandardCharsets.UTF_8));
                digest.update(Long.toString(jar.lastModified()).getBytes(StandardCharsets.UTF_8));
            }
        }
        StringBuilder hex = new StringBuilder();
        for (byte value : digest.digest()) {
            hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
        }
        return hex.toString();
    }

    private void addJarFiles(File directory, List<File> output) {
        File[] jars = directory == null ? null : directory.listFiles((dir, name) ->
                name.toLowerCase(java.util.Locale.ROOT).endsWith(".jar"));
        if (jars != null) java.util.Collections.addAll(output, jars);
    }

    private void runCurrentProject() {
        if ("kt".equals(getCurrentExtension()) || "kts".equals(getCurrentExtension())) {
            runKotlinProject();
            return;
        }
        if (!"java".equals(getCurrentExtension())) {
            String ext = getCurrentExtension();
            if ("kt".equals(ext) || "kts".equals(ext)) { runKotlinProject(); return; }
            if ("html".equals(ext) || "htm".equals(ext) || "css".equals(ext) || "js".equals(ext)) { previewCurrentHtml(); return; }
            status.setText("Run supports Java, Kotlin and HTML/CSS/JavaScript projects."); return;
        }
        if (!isJdkInstalled()) {
            new android.app.AlertDialog.Builder(this).setTitle("OpenJDK 21 is not installed")
                    .setMessage("Tap Install JDK first. The full toolchain is bundled offline in this APK.")
                    .setPositiveButton("Install JDK", (dialog, which) -> installBundledJdk()).setNegativeButton("Cancel", null).show(); return;
        }
        setIdeStatus("Saving Java source…");
        new Thread(() -> {
            String report; boolean success = false;
            File classes = new File(getFilesDir(), "java-build/classes");
            try {
                if (currentUri != null) throw new IllegalStateException("Run a Java file saved inside Workspace. Use Save As into Workspace first.");
                if (currentFile == null) throw new IllegalStateException("Open a Java source file inside Workspace before running.");
                // Save only the local workspace copy before compilation. SAF mirroring
                // is for explicit Save/switch actions, not every Run-button press.
                String editorSource = editor.getText().toString();
                if (!currentFile.isFile() || !editorSource.equals(readText(currentFile))) {
                    writeText(currentFile, editorSource);
                }
                long runPreparationStarted = android.os.SystemClock.elapsedRealtime();
                ensureJavaLibrariesInstalled();
                File libraryDirectory = getJavaLibrariesDirectory();
                android.util.Log.i("NiceJava-Performance", "[JAVA][LIBRARIES_READY] elapsedMs=" +
                        (android.os.SystemClock.elapsedRealtime() - runPreparationStarted));
                String libraryClasspath = new File(libraryDirectory, "*").getAbsolutePath();
                if (currentFile == null || !currentFile.isFile() || !currentFile.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".java"))
                    throw new IllegalStateException("Open a Java source file inside Workspace before running.");
                String sourceText = readText(currentFile);
                java.util.regex.Matcher packageMatcher = java.util.regex.Pattern.compile("(?m)^\\s*package\\s+([A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*)\\s*;").matcher(sourceText);
                String packageName = packageMatcher.find() ? packageMatcher.group(1) : "";
                java.util.regex.Matcher classMatcher = java.util.regex.Pattern.compile("(?m)\\bpublic\\s+(?:(?:abstract|final|sealed|non-sealed)\\s+)*(?:class|interface|enum|record)\\s+([A-Za-z_$][\\w$]*)").matcher(sourceText);
                String className = classMatcher.find() ? classMatcher.group(1) : currentFile.getName().substring(0, currentFile.getName().length() - 5);
                File compileSource = currentFile;
                String expectedSourceName = className + ".java";
                if (!currentFile.getName().equals(expectedSourceName)) {
                    File staging = new File(getFilesDir(), "java-build/staged-source"); deleteTree(staging);
                    if (!staging.mkdirs()) throw new IllegalStateException("Cannot create temporary Java source folder.");
                    compileSource = new File(staging, expectedSourceName); writeText(compileSource, sourceText);
                }
                if (!classes.exists() && !classes.mkdirs()) throw new IllegalStateException("Cannot create build output folder.");
                String compileClasspath = classes.getAbsolutePath() + File.pathSeparator + libraryClasspath;
                long fingerprintStarted = android.os.SystemClock.elapsedRealtime();
                String fingerprint = fingerprintProject(workspace, libraryDirectory);
                android.util.Log.i("NiceJava-Performance", "[JAVA][FINGERPRINT_READY] elapsedMs=" +
                        (android.os.SystemClock.elapsedRealtime() - fingerprintStarted));
                File stamp = new File(getFilesDir(), "java-build/project.sha256");
                File expectedClass = new File(classes, (packageName.isEmpty() ? "" : packageName.replace('.', '/') + "/") + className + ".class");
                boolean needsCompile = !expectedClass.isFile() || !stamp.isFile() || !fingerprint.equals(readText(stamp).trim());
                if (needsCompile) {
                    setIdeStatus("[COMPILE] javac started • Java sources or libraries changed");
                    List<String> args = new ArrayList<>();
                    java.util.Collections.addAll(args, "-encoding", "UTF-8", "-classpath", compileClasspath,
                            "-sourcepath", workspace.getAbsolutePath(), "-d", classes.getAbsolutePath(), compileSource.getAbsolutePath());
                    runJdkCommand(new File(jdkHome, "bin/javac"), args.toArray(new String[0]));
                    writeText(stamp, fingerprint);
                    setIdeStatus("[COMPILE DONE] Java classes updated • starting program…");
                } else setIdeStatus("[CACHE HIT] Java sources unchanged • compilation skipped");
                String mainClass = packageName.isEmpty() ? className : packageName + "." + className;
                setIdeStatus("[RUN] Starting Java main class • " + mainClass);
                String runOutput = runJdkCommand(new File(jdkHome, "bin/java"), "-Dfile.encoding=UTF-8",
                        "-cp", classes.getAbsolutePath() + File.pathSeparator + libraryClasspath, mainClass);
                success = true; report = cleanProgramOutput(runOutput);
            } catch (Exception e) { report = "BUILD / RUN FAILED\\n\\n" + e.getMessage(); }
            final boolean ok = success; final String result = report;
            runOnUiThread(() -> { setIdeStatus(ok ? "[DONE] Java run completed • success" : "[FAILED] Java run failed • see error output"); showConsoleResult(ok, result); });
        }, "NiceJava-CompileRun").start();
    }

    private String fingerprintProject(File sourceRoot, File libraryDirectory) throws Exception {
        List<File> sources = new ArrayList<>();
        collectFilesByExtension(sourceRoot, sources, ".java");
        if (currentFile != null && currentFile.isFile() && !sources.contains(currentFile)) sources.add(currentFile);
        java.util.Collections.sort(sources, (a, b) -> a.getAbsolutePath().compareTo(b.getAbsolutePath()));
        MessageDigest digest = MessageDigest.getInstance("SHA-256"); byte[] buffer = new byte[32768];
        for (File file : sources) {
            digest.update(file.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
            try (InputStream in = new FileInputStream(file)) { int n; while ((n = in.read(buffer)) != -1) digest.update(buffer, 0, n); }
        }
        // Project dependency JARs are immutable between file changes. Validate their
        // identity and metadata without rereading large archives on every Run.
        File[] jars = libraryDirectory == null ? null : libraryDirectory.listFiles((dir, name) ->
                name.toLowerCase(java.util.Locale.ROOT).endsWith(".jar"));
        if (jars != null) {
            java.util.Arrays.sort(jars, (a, b) -> a.getName().compareTo(b.getName()));
            for (File jar : jars) {
                digest.update(jar.getName().getBytes(StandardCharsets.UTF_8));
                digest.update(Long.toString(jar.length()).getBytes(StandardCharsets.UTF_8));
                digest.update(Long.toString(jar.lastModified()).getBytes(StandardCharsets.UTF_8));
            }
        }
        StringBuilder hex = new StringBuilder();
        for (byte value : digest.digest()) hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
        return hex.toString();
    }

    private void collectFilesByExtension(File folder, List<File> output, String extension) {
        File[] children = folder == null ? null : folder.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) collectFilesByExtension(child, output, extension);
            else if (child.getName().toLowerCase(java.util.Locale.ROOT).endsWith(extension)) output.add(child);
        }
    }

    private void setIdeStatus(String message) {
        String timestamp = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT)
                .format(new java.util.Date());
        String visibleMessage = timestamp + "  " + message;
        android.util.Log.i("NiceJava-Process", "[LIVE] " + visibleMessage);
        runOnUiThread(() -> {
            if (status != null) status.setText(visibleMessage);
            if (ideWebView != null) ideWebView.evaluateJavascript("window.setIdeStatus && window.setIdeStatus(" +
                    org.json.JSONObject.quote(visibleMessage) + ")", null);
        });
    }

    private String stripJvmBannerLines(String output) {
        if (output == null || output.isEmpty()) return "";
        StringBuilder cleaned = new StringBuilder();
        for (String line : output.split("\\r?\\n")) {
            if (line.trim().startsWith("Picked up JAVA_TOOL_OPTIONS:")) continue;
            if (cleaned.length() > 0) cleaned.append('\n');
            cleaned.append(line);
        }
        return cleaned.toString().trim();
    }

    private String cleanProgramOutput(String output) {
        if (output == null || output.trim().isEmpty()) return "Program finished with no output.";
        StringBuilder cleaned = new StringBuilder();
        for (String line : stripJvmBannerLines(output).split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("WARNING: linker: Warning:")) continue;
            if (cleaned.length() > 0) cleaned.append('\n');
            cleaned.append(line);
        }
        return cleaned.toString().trim().isEmpty()
                ? "Program finished with no output." : cleaned.toString().trim();
    }

    private void showConsoleResult(boolean success, String output) {
        android.app.Dialog dialog = new android.app.Dialog(this,
                android.R.style.Theme_Material_NoActionBar_Fullscreen);
        boolean darkTheme = getSharedPreferences("nicejava_ide", MODE_PRIVATE)
                .getBoolean("dark_theme", false);
        int pageBackground = darkTheme ? 0xFF090E18 : 0xFFF2F5FA;
        int headerBackground = darkTheme ? 0xFF0D1523 : 0xFFE7EDF6;
        int outputBackground = darkTheme ? 0xFF151B25 : 0xFFFFFFFF;
        int outputForeground = darkTheme ? 0xFFE4EAF4 : 0xFF182235;
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(pageBackground);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.setPadding(dp(18), dp(12), dp(12), dp(12));
        header.setBackgroundColor(headerBackground);
        TextView heading = new TextView(this);
        heading.setText(success ? "OUTPUT" : "ERROR");
        heading.setTextColor(success ? 0xFF65D6A3 : 0xFFFF8585);
        heading.setTextSize(18);
        heading.setTypeface(null, android.graphics.Typeface.BOLD);
        header.addView(heading, new LinearLayout.LayoutParams(0, dp(48), 1f));
        Button close = new Button(this);
        close.setText("CLOSE");
        close.setAllCaps(false);
        close.setOnClickListener(v -> dialog.dismiss());
        header.addView(close);
        page.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(64)));

        TextView console = new TextView(this);
        console.setText(output);
        console.setTextIsSelectable(true);
        console.setTextColor(outputForeground);
        console.setTextSize(15);
        console.setTypeface(android.graphics.Typeface.MONOSPACE);
        console.setPadding(dp(18), dp(18), dp(18), dp(18));
        console.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        // Preserve long output lines and allow independent horizontal scrolling.
        console.setHorizontallyScrolling(true);
        console.setSingleLine(false);

        android.widget.HorizontalScrollView horizontalScroll =
                new android.widget.HorizontalScrollView(this);
        horizontalScroll.setFillViewport(false);
        horizontalScroll.setHorizontalScrollBarEnabled(true);
        horizontalScroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        horizontalScroll.addView(console, new android.widget.HorizontalScrollView.LayoutParams(
                android.widget.HorizontalScrollView.LayoutParams.WRAP_CONTENT,
                android.widget.HorizontalScrollView.LayoutParams.WRAP_CONTENT));

        // Outer ScrollView handles vertical movement; inner HorizontalScrollView
        // handles long lines without wrapping or clipping.
        android.widget.ScrollView verticalScroll = new android.widget.ScrollView(this);
        verticalScroll.setFillViewport(true);
        verticalScroll.setVerticalScrollBarEnabled(true);
        verticalScroll.setBackgroundColor(outputBackground);
        verticalScroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        verticalScroll.addView(horizontalScroll, new android.widget.ScrollView.LayoutParams(
                android.widget.ScrollView.LayoutParams.MATCH_PARENT,
                android.widget.ScrollView.LayoutParams.WRAP_CONTENT));
        page.addView(verticalScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        dialog.setContentView(page);
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(
                    android.view.WindowManager.LayoutParams.MATCH_PARENT,
                    android.view.WindowManager.LayoutParams.MATCH_PARENT);
            dialog.getWindow().setStatusBarColor(pageBackground);
            dialog.getWindow().setNavigationBarColor(pageBackground);
        }
    }

    private void showEngineStatus() {
        if (!isJdkInstalled()) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("OpenJDK 21 is not installed")
                    .setMessage("First tap Install JDK. The bundled toolchain is extracted offline into app storage.")
                    .setPositiveButton("Install JDK", (dialog, which) -> installBundledJdk())
                    .setNegativeButton("Cancel", null).show();
            return;
        }
        status.setText("Testing OpenJDK 21 native execution…");
        new Thread(() -> {
            String report;
            boolean passed = false;
            File testDir = new File(getFilesDir(), "jdk-runtime-test");
            try {
                deleteTree(testDir);
                if (!testDir.mkdirs()) throw new IllegalStateException("Cannot create runtime test folder");
                String javaVersion = runJdkCommand(new File(jdkHome, "bin/java"), "-version");
                String javacVersion = runJdkCommand(new File(jdkHome, "bin/javac"), "-version");
                File source = new File(testDir, "HelloNice.java");
                writeText(source, "public class HelloNice { public static void main(String[] a) { System.out.println(\"NICE_JAVA_RUNTIME_OK\"); } }");
                String compileOutput = runJdkCommand(new File(jdkHome, "bin/javac"), "-d", testDir.getAbsolutePath(), source.getAbsolutePath());
                String runOutput = runJdkCommand(new File(jdkHome, "bin/java"), "-cp", testDir.getAbsolutePath(), "HelloNice");
                if (!runOutput.contains("NICE_JAVA_RUNTIME_OK")) throw new IllegalStateException("Compiled program output did not match expected result: " + runOutput);
                passed = true;
                report = "OpenJDK 21 native test: PASSED\n\n" + javaVersion + "\n" + javacVersion +
                        "\nCompile: successful\nRun output: NICE_JAVA_RUNTIME_OK";
            } catch (Exception e) {
                report = "OpenJDK 21 native test: FAILED\n\n" + e.getClass().getSimpleName() + ": " + e.getMessage();
            } finally {
                deleteTree(testDir);
            }
            final boolean ok = passed;
            final String result = report;
            runOnUiThread(() -> {
                status.setText(ok ? "OpenJDK 21 native runtime test passed" : "OpenJDK 21 runtime test failed");
                new android.app.AlertDialog.Builder(this).setTitle(ok ? "JDK Runtime Ready" : "JDK Runtime Test Failed")
                        .setMessage(result).setPositiveButton("OK", null).show();
            });
        }, "Jdk21-Runtime-Test").start();
    }

    private boolean isPermissionDenied(java.io.IOException error) {
        String message = error.getMessage();
        return message != null && (message.contains("error=13") ||
                message.toLowerCase(java.util.Locale.ROOT).contains("permission denied"));
    }

    private String runJdkCommand(File executable, String... args) throws Exception {
        return runJdkCommand(executable, 120, args);
    }

    private String runJdkCommand(File executable, int timeoutSeconds, String... args) throws Exception {
        if (!executable.isFile() || !executable.canExecute()) {
            throw new IllegalStateException("JDK executable is missing or not executable: " + executable.getAbsolutePath());
        }
        List<String> command = new ArrayList<>();
        // Android app-private files may be mounted noexec. The build packages
        // the actual ARM64 JDK launcher ELFs as native libraries so PackageManager
        // extracts them into nativeLibraryDir, an executable installation path.
        String toolName = executable.getName();
        File nativeDir = new File(getApplicationInfo().nativeLibraryDir);
        File packagedLauncher = null;
        if ("javac".equals(toolName) || "javac.exe".equals(toolName)) {
            packagedLauncher = new File(nativeDir, "libnicejavac.so");
        } else if ("java".equals(toolName) || "java.exe".equals(toolName)) {
            packagedLauncher = new File(nativeDir, "libnicejava.so");
        }
        if (packagedLauncher != null) {
            if (!packagedLauncher.isFile() || !packagedLauncher.canExecute()) {
                throw new IllegalStateException("Android JDK launcher is missing or not executable: " + packagedLauncher);
            }
            command.add(packagedLauncher.getAbsolutePath());
        } else {
            command.add(executable.getAbsolutePath());
        }
        java.util.Collections.addAll(command, args);
        File outputFile = File.createTempFile("nicejava-process-", ".log", getCacheDir());
        long processStartedAt = android.os.SystemClock.elapsedRealtime();
        Process process = null;
        try {
            android.util.Log.i("NiceJava-JDK", "[DIAG][PROCESS_START] tool=" + toolName +
                    ", command=" + command + ", timeoutSeconds=" + timeoutSeconds +
                    ", javaHome=" + jdkHome + ", nativeDir=" + nativeDir +
                    ", abi=" + java.util.Arrays.toString(Build.SUPPORTED_ABIS));
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.directory(getFilesDir());
            builder.redirectErrorStream(true);
            builder.redirectOutput(outputFile);
            java.util.Map<String, String> env = builder.environment();
            env.put("JAVA_HOME", jdkHome.getAbsolutePath());
            // This Android/Bionic OpenJDK build requires both flags on ARM64 devices
            // to avoid Android tagged-pointer/MTE conflicts during JVM startup.
            // The upstream JDK release documents this exact combination:
            // -XX:-UseCompressedOops -Xint. Set it explicitly instead of inheriting
            // device-wide JAVA_TOOL_OPTIONS, which may contain only the first flag.
            env.put("JAVA_TOOL_OPTIONS", "-XX:-UseCompressedOops -Xint");
            env.remove("_JAVA_OPTIONS");
            env.remove("JDK_JAVA_OPTIONS");
            env.put("PATH", new File(jdkHome, "bin").getAbsolutePath() + ":" + env.get("PATH"));
            String lib = new File(jdkHome, "lib").getAbsolutePath();
            String server = new File(jdkHome, "lib/server").getAbsolutePath();
            String existingLdPath = env.get("LD_LIBRARY_PATH");
            env.put("LD_LIBRARY_PATH", server + ":" + lib +
                    (existingLdPath == null || existingLdPath.isEmpty() ? "" : ":" + existingLdPath));
            try {
                process = builder.start();
            } catch (java.io.IOException directError) {
                // Android may deny execve() for binaries extracted into the app's
                // writable files directory (EACCES / noexec policy). In that case,
                // ask Android's system dynamic linker to load the same ARM64 ELF.
                if (!isPermissionDenied(directError)) throw directError;
                File linker = new File("/system/bin/linker64");
                if (!linker.isFile()) throw directError;
                List<String> linkerCommand = new ArrayList<>();
                linkerCommand.add(linker.getAbsolutePath());
                // Android's linker64 on some releases does not accept --library-path
                // here; it interprets it as the ELF path. Pass the library search
                // path only through LD_LIBRARY_PATH in the child environment.
                linkerCommand.addAll(command);
                ProcessBuilder fallback = new ProcessBuilder(linkerCommand);
                fallback.directory(getFilesDir());
                fallback.redirectErrorStream(true);
                fallback.redirectOutput(outputFile);
                fallback.environment().putAll(env);
                process = fallback.start();
            }
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.destroy();
                if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly();
                String partial = outputFile.isFile() ? readText(outputFile) : "";
                android.util.Log.e("NiceJava-JDK", "[DIAG][PROCESS_TIMEOUT] tool=" + toolName +
                        ", seconds=" + timeoutSeconds + ", partialOutput=" + partial);
                throw new IllegalStateException("JDK command timed out after " + timeoutSeconds +
                        " seconds: " + executable.getName() + (partial.isEmpty() ? "" : "\n" + partial));
            }
            String output = outputFile.isFile() ? readText(outputFile) : "";
            output = stripJvmBannerLines(output);
            android.util.Log.i("NiceJava-JDK", "[DIAG][PROCESS_EXIT] tool=" + toolName +
                    ", elapsedMs=" + (android.os.SystemClock.elapsedRealtime() - processStartedAt) +
                    ", exitCode=" + process.exitValue() + ", output=" + output);
            if (process.exitValue() != 0) {
                throw new IllegalStateException(executable.getName() + " exited with code " +
                        process.exitValue() + ": " + output);
            }
            return output.trim();
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            if (outputFile.exists()) outputFile.delete();
        }
    }

    private void addOpenTab(File file) {
        if (file == null) return;
        for (File existing : openTabs) {
            if (existing.equals(file)) {
                refreshTabs();
                return;
            }
        }
        openTabs.add(file);
        refreshTabs();
    }

    private void refreshTabs() {
        if (tabBar == null) return;
        tabBar.removeAllViews();
        for (File file : openTabs) {
            Button tab = new Button(this);
            tab.setText(file.getName());
            tab.setAllCaps(false);
            tab.setTextSize(11);
            tab.setMinHeight(dp(36));
            tab.setPadding(dp(8), 0, dp(8), 0);
            boolean active = currentUri == null && file.equals(currentFile);
            tab.setTextColor(active ? 0xFFFFFFFF : 0xFF9CA3AF);
            tab.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                    active ? 0xFF1D4ED8 : 0xFF1F2937));
            tab.setOnClickListener(v -> openWorkspaceFile(file));
            tabBar.addView(tab);
        }
    }

    private void updateFileLabel() {
        String name = currentUri != null ? "External Java file" :
                (currentFile == null ? "Untitled.java" : currentFile.getName());
        if (fileLabel != null) fileLabel.setText("WORKSPACE  /  " + name);
        if (ideWebView != null) {
            String safe = org.json.JSONObject.quote(name);
            ideWebView.evaluateJavascript("window.setFileName && window.setFileName(" + safe + ")", null);
        }
        refreshTabs();
    }

    private String readUri(Uri uri) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (in == null) throw new IllegalStateException("Cannot open selected file");
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            return out.toString("UTF-8");
        }
    }

    private void writeUri(Uri uri, String value) throws Exception {
        try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
            if (out == null) throw new IllegalStateException("Cannot write selected file");
            out.write(value.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    private String readText(File file) throws Exception {
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            return out.toString("UTF-8");
        }
    }

    private void writeText(File file, String value) throws Exception {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IllegalStateException("Cannot create workspace folder");
        }
        try (FileOutputStream out = new FileOutputStream(file, false)) {
            out.write(value.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
