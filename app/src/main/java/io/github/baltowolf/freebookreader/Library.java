package io.github.baltowolf.freebookreader;

import android.content.*;
import android.net.Uri;
import androidx.documentfile.provider.DocumentFile;
import java.io.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;
import org.json.*;

final class Library {
  static final ExecutorService queue = Executors.newSingleThreadExecutor();
  static final String formats =
      "fb2|epub|doc|docx|odt|txt|rtf|pdf|djvu|djv|cbz|cbr|mobi|azw3|chm|zip|rar|md|markdown|html|htm";

  static boolean accepts(String name) {
    return name != null && name.matches("(?is).+\\.(" + formats + ")");
  }

  final Context ctx;
  final DrivePulse pulse = new DrivePulse(this);

  boolean allFiles() {
    return prefs.getBoolean("allFiles", false) && Storage.allowed(ctx);
  }

  final ContentResolver resolver;
  final SharedPreferences prefs;
  final File dir, books;
  final Catalog db;
  JSONObject rows;
  final Map<String, DocumentFile> nodes = new ConcurrentHashMap<>();
  final Map<String, String> owners = new HashMap<>();

  void rebuildOwners() throws Exception {
    owners.clear();
    for (Iterator<String> it = rows.keys(); it.hasNext(); ) {
      String id = it.next();
      JSONArray a = rows.getJSONObject(id).optJSONArray("sources");
      if (a != null)
        for (int i = 0; i < a.length(); i++) owners.put(a.getJSONObject(i).getString("uri"), id);
    }
  }

  static Library of(Context c) {
    return ((ReaderApp) c.getApplicationContext()).library();
  }

  Library(Context c) {
    ctx = c;
    resolver = c.getContentResolver();
    dir = c.getFilesDir();
    prefs = c.getSharedPreferences("access", 0);
    books = new File(dir, "books");
    books.mkdirs();
    try {
      db = new Catalog(dir);
      rows = db.load();
      // Thumbnail files are disposable. A restore or interrupted write can leave a stale flag.
      File coverDir = new File(dir, "covers");
      for (Iterator<String> it = rows.keys(); it.hasNext(); ) {
        String id = it.next();
        JSONObject row = rows.getJSONObject(id);
        if (row.optBoolean("hasCover") && new File(coverDir, id + ".jpg").length() < 8) {
          row.remove("hasCover");
          row.remove("inspected");
          db.put(id, row);
        }
      }
      rebuildOwners();
      if (!prefs.getBoolean("sample", false)) {
        File sample = new File(books, "Часы прилива.md");
        try (OutputStream out = new FileOutputStream(sample)) {
          copy(c.getAssets().open("tide.md"), out);
        }
        String id = index(DocumentFile.fromFile(sample), "На устройстве");
        rows.getJSONObject(id).put("author", "Free Book Reader").put("sample", true);
        save();
        prefs.edit().putBoolean("sample", true).apply();
      }
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private boolean pendingScan;

  void save() throws Exception {
    db.replace(rows);
    pendingScan = false;
  }

  static void copy(InputStream input, OutputStream out) throws IOException {
    if (input == null || out == null) throw new IOException("Нет доступа к файлу");
    try (InputStream in = input) {
      byte[] buf = new byte[65536];
      int n;
      while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
    }
  }

  static String digest(InputStream in) throws Exception {
    MessageDigest md = MessageDigest.getInstance("SHA-256");
    try (DigestInputStream s = new DigestInputStream(in, md)) {
      byte[] buf = new byte[65536];
      while (s.read(buf) != -1) {}
    }
    return hex(md.digest());
  }

  static String hex(byte[] bytes) {
    StringBuilder id = new StringBuilder();
    for (byte b : bytes) id.append(String.format(Locale.ROOT, "%02x", b & 255));
    return id.toString();
  }

  InputStream input(String uri) throws IOException {
    Uri u = Uri.parse(uri);
    if ("file".equals(u.getScheme())
        && !new File(u.getPath()).getCanonicalPath().startsWith(books.getCanonicalPath() + "/")
        && !(allFiles() && Storage.shared(ctx, new File(u.getPath()))))
      throw new IOException("Недоступный путь");
    return resolver.openInputStream(u);
  }

  synchronized InputStream book(String id) throws Exception {
    JSONArray sources = rows.getJSONObject(id).getJSONArray("sources");
    for (int i = 0; i < sources.length(); i++)
      try {
        InputStream stream = input(sources.getJSONObject(i).getString("uri"));
        if (stream != null) return stream;
      } catch (Exception ignored) {
      }
    throw new IOException("Выберите файл заново");
  }

  String index(DocumentFile doc, String folder) throws Exception {
    String name = doc.getName(), uri = doc.getUri().toString();
    if (!accepts(name)) throw new IOException("Неизвестный формат " + name);
    long size = doc.length(), modified = doc.lastModified();
    String id = digest(input(uri));
    synchronized (this) {
      detach(uri);
      JSONObject b = rows.optJSONObject(id);
      if (b == null) {
        b =
            new JSONObject()
                .put("id", id)
                .put("title", name.substring(0, name.lastIndexOf('.')))
                .put("name", name)
                .put("size", size)
                .put("modified", modified)
                .put("changed", System.currentTimeMillis())
                .put("sources", new JSONArray());
        rows.put(id, b);
      }
      if (b.getJSONArray("sources").length() == 0) b.put("name", name).put("modified", modified);
      b.getJSONArray("sources")
          .put(
              new JSONObject()
                  .put("uri", uri)
                  .put("folder", folder)
                  .put("name", name)
                  .put("size", size)
                  .put("modified", modified));
      pendingScan = true;
      nodes.put(uri, doc);
      owners.put(uri, id);
    }
    return id;
  }

  void detach(String uri) throws Exception {
    String owner = owners.remove(uri);
    if (owner == null) return;
    pendingScan = true;
    JSONArray a = rows.getJSONObject(owner).getJSONArray("sources");
    for (int i = a.length() - 1; i >= 0; i--)
      if (uri.equals(a.getJSONObject(i).optString("uri"))) a.remove(i);
    if (a.length() > 0) rows.getJSONObject(owner).put("name", a.getJSONObject(0).getString("name"));
  }

  static String safeName(String name) throws Exception {
    if (name.trim().isEmpty()
        || name.equals(".")
        || name.equals("..")
        || name.matches("(?s).*[\\\\/\\x00].*")) throw new IOException("Недопустимое имя");
    return name;
  }

  String single(Uri u, boolean persist) throws Exception {
    if (!"content".equals(u.getScheme()))
      throw new IOException("Нужен файл из системного проводника");
    DocumentFile d = DocumentFile.fromSingleUri(ctx, u);
    if (persist)
      try {
        resolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return index(d, "Открытые файлы");
      } catch (SecurityException ignored) {
      }
    File dest = new File(books, safeName(Objects.requireNonNull(d.getName())));
    if (dest.exists()) dest = new File(books, System.currentTimeMillis() + "-" + dest.getName());
    try (OutputStream out = new FileOutputStream(dest)) {
      copy(input(u.toString()), out);
    }
    return index(DocumentFile.fromFile(dest), "На устройстве");
  }

  Set<String> roots() {
    return new HashSet<>(prefs.getStringSet("roots", Collections.emptySet()));
  }

  void root(Uri u, boolean add) {
    Set<String> r = roots();
    if (add) r.add(u.toString());
    else r.remove(u.toString());
    prefs.edit().putStringSet("roots", r).apply();
  }

  int walk(DocumentFile d, String parent, JSONArray folders, Map<String, String> known, int depth)
      throws Exception {
    if (depth > 60) return 0;
    String path = parent.isEmpty() ? d.getName() : parent + "/" + d.getName();
    if (parent.isEmpty() && "file".equals(d.getUri().getScheme()) && "0".equals(path))
      path = "Устройство";
    int count = 0;
    String uri = d.getUri().toString();
    nodes.put(uri, d);
    JSONObject obj = new JSONObject().put("uri", uri).put("path", path).put("level", depth);
    folders.put(obj);
    boolean raw = "file".equals(d.getUri().getScheme());
    if (raw) obj.put("device", true);
    for (DocumentFile f : d.listFiles()) {
      if (raw) {
        File file = new File(f.getUri().getPath());
        try {
          if (Storage.skip(file, new File(d.getUri().getPath()))) continue;
        } catch (IOException e) {
          continue;
        }
      }
      if (f.isDirectory()) {
        if (FolderSync.DIR.equals(f.getName())) continue;
        count += walk(f, path, folders, known, depth + 1);
        continue;
      }
      if (!accepts(f.getName())
          || f.getName().matches("(?i)FreeBookReader( .*)?\\.zip")
          || Storage.identity(f.getUri().toString())
              .equals(Storage.identity(prefs.getString("cloud", "")))) continue;
      String key = f.getUri().toString();
      if (raw && scannedPaths.contains(Storage.identity(key))) continue;
      scannedPaths.add(Storage.identity(key));
      nodes.put(key, f);
      if (!(f.lastModified() + ":" + f.length() + ":" + path).equals(known.get(key))) {
        try {
          index(f, path);
        } catch (Exception e) {
          obj.put("errors", obj.optInt("errors") + 1);
          continue;
        }
      }
      count++;
    }
    obj.put("count", count);
    return count;
  }

  final Set<String> scannedPaths = new HashSet<>();

  void scan() throws Exception {
    scan(true);
  }

  void scan(boolean enqueueChanges) throws Exception {
    scannedPaths.clear();
    nodes.clear();
    Map<String, String> known = new HashMap<>();
    for (Iterator<String> it = rows.keys(); it.hasNext(); ) {
      JSONArray a = rows.getJSONObject(it.next()).optJSONArray("sources");
      if (a != null)
        for (int i = 0; i < a.length(); i++) {
          JSONObject s = a.getJSONObject(i);
          known.put(
              s.getString("uri"),
              s.optLong("modified") + ":" + s.optLong("size") + ":" + s.optString("folder"));
        }
    }
    JSONArray folders = new JSONArray();
    for (String u : roots()) {
      DocumentFile tree = DocumentFile.fromTreeUri(ctx, Uri.parse(u));
      if (tree != null && tree.canRead()) walk(tree, "", folders, known, 0);
      else folders.put(new JSONObject().put("path", "Нет доступа").put("root", u).put("level", 0));
      for (int i = 0; i < folders.length(); i++)
        if (!folders.getJSONObject(i).has("root")) folders.getJSONObject(i).put("root", u);
    }
    if (allFiles()) {
      for (File root : Storage.volumes(ctx))
        walk(DocumentFile.fromFile(root), "", folders, known, 0);
    }
    for (String uri : known.keySet()) {
      if (nodes.containsKey(uri)) continue;
      Uri parsed = Uri.parse(uri);
      if (android.provider.DocumentsContract.isTreeUri(parsed)
          || ("file".equals(parsed.getScheme())
              && !parsed.getPath().startsWith(books.getPath() + "/"))) detach(uri);
    }
    prefs.edit().putString("folders", folders.toString()).apply();
    if (pendingScan) {
      save();
      if (enqueueChanges) Sync.changed(this);
    }
  }

  DocumentFile node(String uri) throws Exception {
    if (nodes.containsKey(uri)) return nodes.get(uri);
    for (Iterator<String> it = rows.keys(); it.hasNext(); ) {
      JSONArray a = rows.getJSONObject(it.next()).optJSONArray("sources");
      if (a != null)
        for (int i = 0; i < a.length(); i++)
          if (a.getJSONObject(i).getString("uri").equals(uri)) {
            Uri u = Uri.parse(uri);
            if ("file".equals(u.getScheme())) return DocumentFile.fromFile(new File(u.getPath()));
            return DocumentFile.fromSingleUri(ctx, u);
          }
    }
    throw new IOException("Обновите список папок");
  }

  void duplicate(DocumentFile src, DocumentFile target, int depth) throws Exception {
    String name = safeName(src.getName());
    if (depth > 60 || target.findFile(name) != null)
      throw new IOException("Имя уже занято или слишком много вложенных папок");
    boolean folder = src.isDirectory();
    DocumentFile dest;
    if ("file".equals(target.getUri().getScheme())) {
      File newFile = new File(target.getUri().getPath(), name);
      if (!(folder ? newFile.mkdir() : newFile.createNewFile()))
        throw new IOException("Не удалось создать файл");
      dest = DocumentFile.fromFile(newFile);
    } else
      dest =
          folder
              ? target.createDirectory(name)
              : target.createFile(
                  src.getType() == null ? "application/octet-stream" : src.getType(), name);
    if (dest == null) throw new IOException("Нет прав на создание");
    if (folder) {
      if (!src.canRead()) throw new IOException("Папка недоступна");
      for (DocumentFile child : src.listFiles()) duplicate(child, dest, depth + 1);
    } else {
      try (OutputStream out = resolver.openOutputStream(dest.getUri(), "wt")) {
        copy(input(src.getUri().toString()), out);
      }
      if (!digest(input(src.getUri().toString())).equals(digest(input(dest.getUri().toString()))))
        throw new IOException("Копия не совпала с оригиналом");
    }
  }

  void manage(JSONObject a) throws Exception {
    String uri = a.getString("uri"), action = a.getString("action");
    DocumentFile d = node(uri);
    boolean ok;
    if (d.isDirectory()
        && d.getParentFile() == null
        && Arrays.asList("move", "rename", "delete").contains(action))
      throw new IOException("Подключите родительскую папку");
    switch (action) {
      case "mkdir":
        ok = d.createDirectory(safeName(a.getString("name"))) != null;
        break;
      case "rename":
        String name = safeName(a.getString("name"));
        if (!d.isDirectory() && !accepts(name)) throw new IOException("Сохраните расширение файла");
        if ("file".equals(d.getUri().getScheme())
            && new File(new File(d.getUri().getPath()).getParentFile(), name).exists())
          throw new IOException("Имя занято");
        if (d.getParentFile() != null && d.getParentFile().findFile(name) != null)
          throw new IOException("Имя занято");
        boolean tree = android.provider.DocumentsContract.isTreeUri(d.getUri());
        if (!tree && "content".equals(d.getUri().getScheme())) {
          Uri renamed =
              android.provider.DocumentsContract.renameDocument(resolver, d.getUri(), name);
          ok = renamed != null;
          if (ok) d = DocumentFile.fromSingleUri(ctx, renamed);
        } else ok = d.renameTo(name);
        if (ok && !d.isDirectory()) {
          detach(uri);
          index(d, "Открытые файлы");
        }
        break;
      case "delete":
        ok = d.delete();
        if (ok) detach(uri);
        break;
      case "move":
      case "copy":
        DocumentFile dest = node(a.getString("to"));
        for (DocumentFile p = dest; p != null; p = p.getParentFile())
          if (Storage.identity(p.getUri().toString()).equals(Storage.identity(uri)))
            throw new IOException("Папка находится внутри исходной");
        String from = Storage.identity(uri), to = Storage.identity(dest.getUri().toString());
        if (to.equals(from) || to.startsWith(from + "/"))
          throw new IOException("Выберите другую папку");
        if (action.equals("move")
            && d.isDirectory()
            && "file".equals(d.getUri().getScheme())
            && "file".equals(dest.getUri().getScheme())) {
          File next = new File(dest.getUri().getPath(), safeName(d.getName()));
          ok = !next.exists() && new File(d.getUri().getPath()).renameTo(next);
        } else if (action.equals("move") && d.isDirectory()) {
          if (d.getParentFile() == null) throw new IOException("Подключите родительскую папку");
          ok =
              android.provider.DocumentsContract.moveDocument(
                      resolver, d.getUri(), d.getParentFile().getUri(), dest.getUri())
                  != null;
        } else {
          duplicate(d, dest, 0);
          ok = action.equals("copy") || d.delete();
        }
        if (ok && action.equals("move")) detach(uri);
        break;
      default:
        throw new IOException("Неизвестная операция");
    }
    if (!ok) throw new IOException("Провайдер не разрешил операцию");
    scan();
  }

  JSONObject state() throws Exception {
    String[] fonts = new File(dir, "fonts").list();
    return new JSONObject()
        .put("rows", rows)
        .put("folders", new JSONArray(prefs.getString("folders", "[]")))
        .put("kids", new JSONArray(prefs.getString("kids", "[]")))
        .put("allFiles", allFiles())
        .put("drive", DriveSync.enabled(this))
        .put("driveReceived", prefs.getInt("driveReceived", 0))
        .put("driveSent", prefs.getInt("driveSent", 0))
        .put("driveDevices", prefs.getInt("driveDevices", 0))
        .put("driveEmail", prefs.getString("driveEmail", ""))
        .put("treeSync", prefs.getBoolean("treeSync", false))
        .put("cloud", prefs.contains("cloud"))
        .put("last", prefs.getLong("last", 0))
        .put("pendingSync", prefs.getBoolean("pendingSync", false))
        .put("lastPush", prefs.getLong("lastPush", 0))
        .put("lastQuickPush", prefs.getLong("lastQuickPush", 0))
        .put("lastQuickCheck", prefs.getLong("lastQuickCheck", 0))
        .put("lastRecheck", prefs.getLong("lastRecheck", 0))
        .put("driveBookmarkCreated", prefs.getLong("driveBookmarkCreated", 0))
        .put("driveBookmarkReceived", prefs.getLong("driveBookmarkReceived", 0))
        .put(
            "receiptInteractive",
            prefs.contains("receiptInteractive")
                ? prefs.getBoolean("receiptInteractive", false)
                : null)
        .put("lastPeriodic", prefs.getLong("lastPeriodic", 0))
        .put("error", prefs.getString("error", ""))
        .put("donate", BuildConfig.DONATE.startsWith("https://"))
        .put("fonts", new JSONArray(Arrays.asList(fonts == null ? new String[0] : fonts)));
  }

  synchronized void update(JSONObject data) throws Exception {
    String id = data.getString("id");
    JSONObject prev = rows.optJSONObject(id);
    if (prev != null && prev.has("sources")) data.put("sources", prev.getJSONArray("sources"));
    else data.remove("sources");
    if (data.has("fields")
        && prev != null
        && prev.optBoolean("edited")
        && data.getJSONArray("fields").toString().contains("indexed")) return;
    if (prev != null && data.has("fields")) {
      JSONArray fields = data.getJSONArray("fields");
      JSONObject patched = new JSONObject(prev.toString());
      for (int i = 0; i < fields.length(); i++) {
        String key = fields.getString(i);
        if (!Arrays.asList("id", "sources", "changed", "clocks", "fields").contains(key)
            && data.has(key)) patched.put(key, data.get(key));
      }
      data = patched;
    }
    data.remove("fields");
    Revisions.stamp(prev, data);
    db.put(id, data);
    rows.put(id, data);
    Sync.changed(this);
    pulse.edited(id.startsWith("mark-"));
  }
}
