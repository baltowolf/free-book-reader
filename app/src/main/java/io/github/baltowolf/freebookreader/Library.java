package io.github.baltowolf.freebookreader;

import android.content.*;
import android.net.Uri;
import android.util.AtomicFile;
import androidx.documentfile.provider.DocumentFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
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
  final ContentResolver resolver;
  final SharedPreferences prefs;
  final File dir, books;
  final AtomicFile db;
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

  private static Library instance;

  static synchronized Library of(Context c) {
    if (instance == null) instance = new Library(c.getApplicationContext());
    return instance;
  }

  Library(Context c) {
    ctx = c;
    resolver = c.getContentResolver();
    dir = c.getFilesDir();
    prefs = c.getSharedPreferences("access", 0);
    books = new File(dir, "books");
    books.mkdirs();
    db = new AtomicFile(new File(dir, "library.json"));
    try {
      rows =
          db.getBaseFile().exists()
              ? new JSONObject(new String(db.readFully(), StandardCharsets.UTF_8))
              : new JSONObject();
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

  void save() throws Exception {
    FileOutputStream out = db.startWrite();
    try {
      out.write(rows.toString().getBytes(StandardCharsets.UTF_8));
      db.finishWrite(out);
    } catch (Exception e) {
      db.failWrite(out);
      throw e;
    }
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
    StringBuilder id = new StringBuilder();
    for (byte b : md.digest()) id.append(String.format(Locale.ROOT, "%02x", b & 255));
    return id.toString();
  }

  InputStream input(String uri) throws IOException {
    Uri u = Uri.parse(uri);
    if ("file".equals(u.getScheme())
        && !new File(u.getPath()).getCanonicalPath().startsWith(books.getCanonicalPath() + "/"))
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
      nodes.put(uri, doc);
      owners.put(uri, id);
    }
    return id;
  }

  void detach(String uri) throws Exception {
    String owner = owners.remove(uri);
    if (owner == null) return;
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
    int count = 0;
    String uri = d.getUri().toString();
    nodes.put(uri, d);
    JSONObject obj = new JSONObject().put("uri", uri).put("path", path).put("level", depth);
    folders.put(obj);
    for (DocumentFile f : d.listFiles()) {
      if (f.isDirectory()) {
        count += walk(f, path, folders, known, depth + 1);
        continue;
      }
      if (!accepts(f.getName())
          || f.getName().matches("(?i)FreeBookReader( .*)?\\.zip")
          || f.getUri().toString().equals(prefs.getString("cloud", ""))) continue;
      String key = f.getUri().toString();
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

  void scan() throws Exception {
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
    for (String uri : known.keySet()) {
      if (!nodes.containsKey(uri) && android.provider.DocumentsContract.isTreeUri(Uri.parse(uri)))
        detach(uri);
    }
    prefs.edit().putString("folders", folders.toString()).apply();
    save();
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
    DocumentFile dest =
        folder
            ? target.createDirectory(name)
            : target.createFile(
                src.getType() == null ? "application/octet-stream" : src.getType(), name);
    if (dest == null) throw new IOException("Нет прав на создание");
    if (folder) {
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
    switch (action) {
      case "mkdir":
        ok = d.createDirectory(safeName(a.getString("name"))) != null;
        break;
      case "rename":
        String name = safeName(a.getString("name"));
        if (!d.isDirectory() && !accepts(name)) throw new IOException("Сохраните расширение файла");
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
          if (p.getUri().equals(d.getUri()))
            throw new IOException("Папка находится внутри исходной");
        if (action.equals("move") && d.isDirectory()) {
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
        .put("cloud", prefs.contains("cloud"))
        .put("last", prefs.getLong("last", 0))
        .put("error", prefs.getString("error", ""))
        .put("donate", BuildConfig.DONATE.startsWith("https://"))
        .put("fonts", new JSONArray(Arrays.asList(fonts == null ? new String[0] : fonts)));
  }

  synchronized void update(JSONObject data) throws Exception {
    String id = data.getString("id");
    JSONObject prev = rows.optJSONObject(id);
    if (prev != null && prev.has("sources")) data.put("sources", prev.getJSONArray("sources"));
    else data.remove("sources");
    data.put("changed", System.currentTimeMillis());
    rows.put(id, data);
    save();
  }
}
