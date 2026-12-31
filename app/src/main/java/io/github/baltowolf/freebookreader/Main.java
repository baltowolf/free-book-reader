package io.github.baltowolf.freebookreader;

import android.app.*;
import android.content.*;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import androidx.core.content.FileProvider;
import androidx.core.view.*;
import androidx.documentfile.provider.DocumentFile;
import com.google.android.gms.auth.api.identity.*;
import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.common.api.ApiException;
import java.io.*;
import java.util.*;
import org.json.*;

public class Main extends Activity {
  private static final String HOME = "https://reader.invalid/";
  private WebView web;
  private boolean resumed, initialised, released;
  private int visibilityVersion;
  private long lastRecovery;
  private volatile Library lib;
  private boolean ready;
  private int picker;
  private boolean pendingAuthorization;
  private long refreshed;
  private FrameLayout frame;
  private static final int BOOK = 10,
      FOLDER = 11,
      FONT = 12,
      EXPORT = 13,
      RESTORE = 14,
      CLOUD = 15,
      JOIN = 16,
      TREE = 17,
      GOOGLE = 18;
  private boolean storageRequested;

  private void updateStorage() {
    boolean enable = Storage.allowed(this);
    storageRequested = false;
    lib.prefs.edit().putBoolean("allFiles", enable).apply();
    if (!enable) message("Поиск по устройству выключен. Можно подключать отдельные папки.");
    refresh(true);
  }

  @Override
  public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
    super.onRequestPermissionsResult(code, permissions, results);
    if (code == 91) updateStorage();
  }

  @Override
  public void onCreate(Bundle b) {
    super.onCreate(b);
    if (b != null) picker = b.getInt("picker");
    Library.queue.execute(() -> lib = Library.of(this));
    frame = new FrameLayout(this);
    setContentView(frame);
    WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
    ViewCompat.setOnApplyWindowInsetsListener(
        frame,
        (v, i) -> {
          androidx.core.graphics.Insets s =
              i.getInsets(
                  WindowInsetsCompat.Type.systemBars()
                      | WindowInsetsCompat.Type.displayCutout()
                      | WindowInsetsCompat.Type.ime());
          v.setPadding(s.left, s.top, s.right, s.bottom);
          return WindowInsetsCompat.CONSUMED;
        });
    createReader();
    if (Build.VERSION.SDK_INT >= 33)
      getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0, this::back);
  }

  private void createReader() {
    if (web != null || isFinishing() || isDestroyed()) return;
    released = false;
    frame.removeAllViews();
    web = new WebView(this);
    ((ReaderApp) getApplication()).readerCreated();
    frame.addView(web);
    theme("#f8f5ed", true);
    WebSettings s = web.getSettings();
    enableReaderScripts(s);
    s.setAllowFileAccess(false);
    s.setAllowContentAccess(false);
    s.setBlockNetworkLoads(true);
    s.setCacheMode(WebSettings.LOAD_NO_CACHE);
    web.addJavascriptInterface(new Bridge(), "Device");
    if (BuildConfig.DEBUG) {
      WebView.setWebContentsDebuggingEnabled(true);
      web.setWebChromeClient(
          new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage msg) {
              android.util.Log.d("FreeReader", msg.message() + " @ " + msg.lineNumber());
              return true;
            }
          });
    }
    web.setWebViewClient(
        new WebViewClient() {
          @Override
          public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (view != web) return true;
            ready = false;
            web = null;
            frame.removeView(view);
            view.destroy();
            // Never reopen a failed page in a crash loop. Defer background recovery
            // until the user returns, so sync can finish without a renderer.
            Button retry = new Button(Main.this);
            retry.setText(R.string.reopen_library);
            retry.setOnClickListener(v -> createReader());
            frame.addView(
                retry,
                new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER));
            frame.post(Main.this::recoverReader);
            return true;
          }

          @Override
          public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            return true;
          }

          @Override
          public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
            String url = req.getUrl().toString();
            if (url.startsWith(HOME))
              try {
                String path = req.getUrl().getPath().substring(1);
                if (path.contains("..")) throw new IOException();
                InputStream in;
                String type = "application/octet-stream";
                if (path.matches("cover/[a-f0-9]{64}")) {
                  in =
                      new FileInputStream(
                          new File(getFilesDir(), "covers/" + path.substring(6) + ".jpg"));
                  type = "image/jpeg";
                } else if (path.matches("book/[a-f0-9]{64}")) in = lib.book(path.substring(5));
                else if (path.startsWith("font/")) {
                  in =
                      new FileInputStream(
                          new File(lib.dir, "fonts/" + Library.safeName(path.substring(5))));
                  type = "font/ttf";
                } else {
                  if (path.endsWith(".html")) type = "text/html";
                  else if (path.endsWith(".css")) type = "text/css";
                  else if (path.endsWith(".js") || path.endsWith(".mjs")) type = "text/javascript";
                  else if (path.endsWith(".woff2")) type = "font/woff2";
                  else if (path.endsWith(".wasm")) type = "application/wasm";
                  in = getAssets().open(path);
                }
                return new WebResourceResponse(
                    type,
                    type.startsWith("text/") ? "UTF-8" : null,
                    200,
                    "OK",
                    Collections.singletonMap("Cache-Control", "no-store"),
                    in);
              } catch (Exception ignored) {
              }
            return new WebResourceResponse(
                "text/plain", "utf-8", 404, "Unavailable", Collections.emptyMap(), null);
          }
        });
    web.loadUrl(HOME + "index.html");
  }

  private void recoverReader() {
    long now = SystemClock.elapsedRealtime();
    if (web == null && resumed && (lastRecovery == 0 || now - lastRecovery > 60000)) {
      lastRecovery = now;
      createReader();
    }
  }

  // Scripts are bundled assets. Block network, file/content URLs and all navigation.
  // Never expose authorization results or bearer tokens through the JS bridge.
  @android.annotation.SuppressLint("SetJavaScriptEnabled")
  private static void enableReaderScripts(WebSettings settings) {
    settings.setJavaScriptEnabled(true);
  }

  void theme(String color, boolean light) {
    frame.setBackgroundColor(Color.parseColor(color));
    WindowInsetsControllerCompat ctl = WindowCompat.getInsetsController(getWindow(), frame);
    ctl.setAppearanceLightStatusBars(light);
    ctl.setAppearanceLightNavigationBars(light);
  }

  void back() {
    if (ready) js("back()");
    else finish();
  }

  // Devices before API 33 use this entry point. The gesture dispatcher is registered in onCreate.
  @android.annotation.SuppressLint("GestureBackNavigation")
  @Deprecated
  @Override
  public void onBackPressed() {
    back();
  }

  @Override
  protected void onStart() {
    super.onStart();
    visibilityVersion++;
    ReaderApp app = (ReaderApp) getApplication();
    if (app.visible.add(this) && app.visible.size() == 1)
      Library.queue.execute(() -> app.library().pulse.visibility(true));
  }

  @Override
  protected void onStop() {
    ReaderApp app = (ReaderApp) getApplication();
    if (app.visible.remove(this) && app.visible.isEmpty())
      Library.queue.execute(() -> app.library().pulse.visibility(false));
    super.onStop();
    releaseIdleLibrary();
  }

  // On small devices, a hidden WebView can be reclaimed before the next
  // memory trim. Never discard an open book, an editor, a picker or a search.
  void releaseIdleLibrary() {
    WebView previous = web;
    if (previous == null
        || !ready
        || resumed
        || picker != 0
        || pendingAuthorization
        || isFinishing()
        || isDestroyed()) return;
    ActivityManager memory = getSystemService(ActivityManager.class);
    ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
    memory.getMemoryInfo(info);
    if (!memory.isLowRamDevice() && info.totalMem > 3L * 1024 * 1024 * 1024 && !info.lowMemory)
      return;
    int version = visibilityVersion;
    previous.evaluateJavascript(
        "window.reader?.canRelease()",
        safe -> {
          if (!"true".equals(safe)
              || version != visibilityVersion
              || resumed
              || web != previous
              || picker != 0
              || pendingAuthorization
              || isDestroyed()) return;
          released = true;
          disposeReader();
        });
  }

  private void disposeReader() {
    ready = false;
    WebView previous = web;
    web = null;
    if (previous != null) {
      frame.removeView(previous);
      previous.removeJavascriptInterface("Device");
      previous.destroy();
    }
  }

  void syncCompleted() {
    if (ready && lib != null && picker == 0)
      job(() -> js("background(" + JSONObject.quote(lib.state().toString()) + ")"));
  }

  @Override
  protected void onPause() {
    resumed = false;
    if (web != null) web.onPause();
    super.onPause();
  }

  @Override
  protected void onResume() {
    super.onResume();
    resumed = true;
    if (released) createReader();
    else recoverReader();
    if (web != null) web.onResume();
    if (lib == null) return;
    if (storageRequested && Build.VERSION.SDK_INT >= 30) updateStorage();
    else if (ready && picker == 0) refresh(false);
  }

  @Override
  protected void onDestroy() {
    disposeReader();
    super.onDestroy();
  }

  void js(String script) {
    runOnUiThread(
        () -> {
          if (!isDestroyed() && web != null)
            web.evaluateJavascript("window.reader?." + script, null);
        });
  }

  void message(String msg) {
    js("message(" + JSONObject.quote(msg) + ")");
  }

  interface Task {
    void run() throws Exception;
  }

  void job(Task t) {
    Library.queue.execute(
        () -> {
          try {
            t.run();
          } catch (Exception e) {
            if (BuildConfig.DEBUG) android.util.Log.w("FreeReader", "operation", e);
            js("busy(false)");
            message(e.getMessage() == null ? "Операция недоступна" : e.getMessage());
          }
        });
  }

  void publish(String id) throws Exception {
    js("receive(" + JSONObject.quote(lib.state().toString()) + "," + JSONObject.quote(id) + ")");
  }

  void refresh(boolean force) {
    job(
        () -> {
          if (force || System.currentTimeMillis() - refreshed > 60000) {
            lib.scan();
            refreshed = System.currentTimeMillis();
          }
          publish("");
        });
  }

  void begin() {
    if (web == null) return;
    ready = true;
    boolean first = !initialised;
    initialised = true;
    job(
        () -> {
          lib = Library.of(this);
          Intent i = getIntent();
          String id = "";
          if (this instanceof Window) id = i.getStringExtra("book");
          else if (first
              && "[]".equals(lib.prefs.getString("kids", "[]"))
              && Intent.ACTION_VIEW.equals(i.getAction())
              && i.getData() != null) {
            publish("");
            id = lib.single(i.getData(), true);
            lib.save();
            Sync.changed(lib);
          }
          publish(id);
          if (!lib.roots().isEmpty() || lib.prefs.getBoolean("allFiles", false)) refresh(true);
          if (lib.prefs.contains("cloud")) Sync.schedule(this);
        });
  }

  void persist(Uri uri, int flags) {
    if ((flags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0)
      lib.resolver.takePersistableUriPermission(
          uri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
    else lib.resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
  }

  @Override
  protected void onSaveInstanceState(Bundle state) {
    state.putInt("picker", pendingAuthorization ? 0 : picker);
    super.onSaveInstanceState(state);
  }

  private void driveFailure(Exception error) {
    pendingAuthorization = false;
    if (isDestroyed()) return;
    picker = 0;
    js("busy(false)");
    String msg = "Не удалось подключить Google Диск. Проверьте сеть и аккаунт Google.";
    if (error instanceof ApiException e) {
      int code = e.getStatusCode();
      msg =
          switch (code) {
            case 10, 12500 ->
                "Google не распознал подпись приложения. Нужна регистрация Android OAuth в Google"
                    + " Cloud.";
            case 16, 12501 -> "Вход в Google отменён";
            default -> msg + " Код " + code;
          };
    }
    String reason = msg;
    if (error instanceof ApiException ex
        && (ex.getStatusCode() == 16 || ex.getStatusCode() == 12501)) message(reason);
    else
      job(
          () -> {
            lib = Library.of(this);
            lib.prefs.edit().putString("error", reason).apply();
            publish("");
            message(reason);
          });
  }

  private void driveAuthorization(AuthorizationResult result) {
    pendingAuthorization = false;
    if (isDestroyed()) return;
    try {
      if (result.hasResolution()) {
        picker = GOOGLE;
        startIntentSenderForResult(
            Objects.requireNonNull(result.getPendingIntent()).getIntentSender(),
            GOOGLE,
            null,
            0,
            0,
            0);
        return;
      }
      String grant = DriveSync.token(result);
      picker = 0;
      job(
          () -> {
            lib = Library.of(this);
            try {
              lib.scan(false);
              DriveSync.run(lib, grant);
              Sync.completed(lib, 0);
              Sync.schedule(this);
            } catch (Exception failure) {
              lib.prefs
                  .edit()
                  .putString(
                      "error",
                      failure.getMessage() == null
                          ? "Ошибка подключения к Google Диску"
                          : failure.getMessage())
                  .apply();
              throw failure;
            } finally {
              publish("");
            }
            message("Синхронизация с Google Диском включена");
          });
    } catch (Exception e) {
      driveFailure(e);
    }
  }

  private void connectDrive() {
    if (picker != 0) return;
    if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this)
        != ConnectionResult.SUCCESS) {
      message("Для Google Диска обновите сервисы Google Play или выберите общую папку.");
      return;
    }
    picker = GOOGLE;
    pendingAuthorization = true;
    js("busy(true)");
    try {
      Identity.getAuthorizationClient(this)
          .authorize(DriveSync.request(lib, true))
          .addOnSuccessListener(this::driveAuthorization)
          .addOnFailureListener(this::driveFailure);
    } catch (Exception e) {
      driveFailure(e);
    }
  }

  void pick(int kind) {
    boolean create = kind == EXPORT || kind == CLOUD;
    Intent i =
        new Intent(
            (kind == FOLDER || kind == TREE)
                ? Intent.ACTION_OPEN_DOCUMENT_TREE
                : create ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT);
    if (kind != FOLDER && kind != TREE)
      i.addCategory(Intent.CATEGORY_OPENABLE).setType(create ? "application/zip" : "*/*");
    if (create) i.putExtra(Intent.EXTRA_TITLE, "FreeBookReader.zip");
    if (kind == BOOK) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
    i.addFlags(
        Intent.FLAG_GRANT_READ_URI_PERMISSION
            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
    startActivityForResult(i, kind);
    picker = kind;
  }

  @Override
  protected void onActivityResult(int kind, int result, Intent data) {
    super.onActivityResult(kind, result, data);
    picker = 0;
    if (kind == GOOGLE) {
      if (result != RESULT_OK || data == null) {
        js("busy(false)");
        message("Вход в Google отменён");
        return;
      }
      js("busy(true)");
      try {
        driveAuthorization(
            Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data));
      } catch (ApiException e) {
        driveFailure(e);
      }
      return;
    }
    if (result != RESULT_OK || data == null) return;
    js("busy(true)");
    job(
        () -> {
          Uri u = data.getData();
          String open = "";
          int flags =
              data.getFlags()
                  & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                      | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
          if (kind == FOLDER || kind == CLOUD || kind == JOIN || kind == TREE) persist(u, flags);
          switch (kind) {
            case BOOK:
              if (data.getClipData() != null) {
                int errors = 0;
                for (int n = 0; n < data.getClipData().getItemCount(); n++)
                  try {
                    lib.single(data.getClipData().getItemAt(n).getUri(), true);
                  } catch (Exception e) {
                    errors++;
                  }
                if (errors > 0) message("Пропущено файлов: " + errors);
              } else {
                if ((flags & 2) != 0)
                  try {
                    persist(u, flags);
                  } catch (Exception ignored) {
                  }
                open = lib.single(u, true);
              }
              lib.save();
              break;
            case FOLDER:
              lib.root(u, true);
              lib.scan();
              break;
            case FONT:
              String name = Library.safeName(DocumentFile.fromSingleUri(this, u).getName());
              if (!name.matches("(?i).+\\.(ttf|otf|woff2?)"))
                throw new IOException("Выберите TTF, OTF или WOFF");
              File fonts = new File(lib.dir, "fonts");
              fonts.mkdirs();
              try (OutputStream out = new FileOutputStream(new File(fonts, name))) {
                Library.copy(lib.resolver.openInputStream(u), out);
              }
              message("Шрифт добавлен");
              break;
            case TREE:
              if ((flags & 3) != 3) throw new IOException("Нужны права на чтение и запись");
              FolderSync.run(lib, u);
              lib.prefs
                  .edit()
                  .putString("cloud", u.toString())
                  .putBoolean("treeSync", true)
                  .putLong("last", System.currentTimeMillis())
                  .remove("error")
                  .apply();
              Sync.schedule(this);
              message("Синхронизация папки включена");
              break;
            case EXPORT:
            case RESTORE:
            case CLOUD:
            case JOIN:
              boolean cloud = kind == CLOUD || kind == JOIN;
              if (cloud && (flags & 3) != 3)
                throw new IOException("Для синхронизации нужен доступ к записи и чтению");
              Sync.sync(lib, u, kind == RESTORE || kind == JOIN, kind != RESTORE);
              if (cloud) {
                lib.prefs
                    .edit()
                    .putString("cloud", u.toString())
                    .remove("treeSync")
                    .putLong("last", System.currentTimeMillis())
                    .remove("error")
                    .apply();
                Sync.schedule(this);
              }
              message("Архив обработан");
              break;
          }
          if (kind == BOOK || kind == FOLDER || kind == FONT || kind == RESTORE) Sync.changed(lib);
          publish(open);
        });
  }

  class Bridge {
    @JavascriptInterface
    public void post(String op, String json) {
      try {
        JSONObject a = new JSONObject(json);
        switch (op) {
          case "load":
            runOnUiThread(Main.this::begin);
            break;
          case "cover":
            job(
                () -> {
                  String id = a.getString("id");
                  if (!id.matches("[0-9a-f]{64}")) return;
                  File dir = new File(lib.dir, "covers");
                  dir.mkdirs();
                  byte[] jpeg =
                      android.util.Base64.decode(a.getString("data"), android.util.Base64.DEFAULT);
                  if (jpeg.length > 300000 || jpeg.length < 8) return;
                  try (OutputStream out = new FileOutputStream(new File(dir, id + ".jpg"))) {
                    out.write(jpeg);
                  }
                  JSONObject row = lib.rows.optJSONObject(id);
                  if (row != null) {
                    row.put("hasCover", true);
                    lib.db.put(id, row);
                  }
                  js("cover(" + JSONObject.quote(id) + ")");
                });
            break;
          case "kids":
            lib.prefs.edit().putString("kids", a.getJSONArray("ids").toString()).apply();
            break;
          case "save":
            job(() -> lib.update(a));
            break;
          case "scan":
            refresh(true);
            break;
          case "manage":
            job(
                () -> {
                  lib.manage(a);
                  publish("");
                });
            break;
          case "detach":
            job(
                () -> {
                  lib.root(Uri.parse(a.getString("uri")), false);
                  lib.scan();
                  publish("");
                });
            break;
          case "sync":
            job(
                () -> {
                  try {
                    Sync.run(lib);
                  } finally {
                    if (lib.prefs.contains("error")) publish("");
                  }
                  publish("");
                  message("Данные обновлены");
                });
            break;
          case "disconnect":
            job(
                () -> {
                  Sync.disconnect(lib);
                  publish("");
                });
            break;
          default:
            runOnUiThread(
                () -> {
                  try {
                    ui(op, a);
                  } catch (Exception e) {
                    message("Действие недоступно: " + e.getMessage());
                  }
                });
        }
      } catch (Exception e) {
        message("Ошибка данных");
      }
    }
  }

  void ui(String op, JSONObject a) throws Exception {
    String text = a.optString("text");
    switch (op) {
      case "drive":
        connectDrive();
        break;
      case "storage":
        if (lib.allFiles()) {
          lib.prefs.edit().putBoolean("allFiles", false).apply();
          refresh(true);
        } else if (Storage.allowed(this)) updateStorage();
        else {
          storageRequested = true;
          Storage.request(this);
        }
        break;
      case "pick":
        pick(a.getInt("kind"));
        break;
      case "exit":
        finish();
        break;
      case "window":
        if (!"[]".equals(lib.prefs.getString("kids", "[]"))) return;
        startActivity(
            new Intent(this, Window.class)
                .putExtra("book", a.getString("id"))
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_DOCUMENT
                        | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        | Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT
                        | Intent.FLAG_ACTIVITY_NEW_TASK));
        break;
      case "display":
        theme(a.getString("bg"), a.getBoolean("light"));
        WindowManager.LayoutParams p = getWindow().getAttributes();
        p.screenBrightness = (float) a.optDouble("brightness", -1);
        getWindow().setAttributes(p);
        int o = a.optInt("orientation");
        setRequestedOrientation(
            o == 1
                ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                : o == 2
                    ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        if (web != null) web.setKeepScreenOn(a.optBoolean("awake"));
        break;
      case "copy":
        getSystemService(ClipboardManager.class)
            .setPrimaryClip(ClipData.newPlainText("Текст", text));
        break;
      case "text":
        startActivity(
            Intent.createChooser(
                new Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, text),
                null));
        break;
      case "translate":
        startActivity(
            Intent.createChooser(
                new Intent(Intent.ACTION_PROCESS_TEXT)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_PROCESS_TEXT, text)
                    .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true),
                "Перевод и словари"));
        break;
      case "share":
        Uri u =
            a.has("staged")
                ? Uri.fromFile(
                    new File(getCacheDir(), "share/" + Library.safeName(a.getString("staged"))))
                : lib.node(a.getString("uri")).getUri();
        if ("file".equals(u.getScheme())
            && !a.has("staged")
            && !new File(u.getPath())
                .getCanonicalPath()
                .startsWith(lib.books.getCanonicalPath() + "/")) {
          final Uri source = u;
          job(
              () -> {
                File folder = new File(getCacheDir(), "share");
                folder.mkdirs();
                File dest = new File(folder, Library.safeName(source.getLastPathSegment()));
                try (OutputStream out = new FileOutputStream(dest)) {
                  Library.copy(lib.input(source.toString()), out);
                }
                new Bridge()
                    .post("share", new JSONObject().put("staged", dest.getName()).toString());
              });
          return;
        }
        if ("file".equals(u.getScheme()))
          u = FileProvider.getUriForFile(this, getPackageName() + ".files", new File(u.getPath()));
        startActivity(
            Intent.createChooser(
                new Intent(Intent.ACTION_SEND)
                    .setType("*/*")
                    .putExtra(Intent.EXTRA_STREAM, u)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                null));
        break;
      case "site":
        startActivity(
            new Intent(
                Intent.ACTION_VIEW, Uri.parse("https://github.com/baltowolf/free-book-reader")));
        break;
      case "donate":
        if (BuildConfig.DONATE.startsWith("https://"))
          startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.DONATE)));
        break;
      case "voices":
        startActivity(new Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA));
        break;
      case "stop":
        stopService(new Intent(this, Speech.class));
        break;
      case "speak":
        if (Build.VERSION.SDK_INT >= 33
            && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != android.content.pm.PackageManager.PERMISSION_GRANTED)
          requestPermissions(new String[] {"android.permission.POST_NOTIFICATIONS"}, 88);
        Speech.content = text;
        startForegroundService(
            new Intent(this, Speech.class)
                .putExtra("title", a.getString("title"))
                .putExtra("rate", (float) a.optDouble("rate", 1))
                .putExtra("lang", a.optString("lang"))
                .putExtra("timer", a.optInt("timer")));
        break;
    }
  }
}
