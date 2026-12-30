package io.github.baltowolf.freebookreader;

import android.content.*;
import android.net.Uri;
import androidx.documentfile.provider.DocumentFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.json.*;

// Two application sandboxes with independent preferences, libraries and book storage.
final class TransferTest {
  static class Sandbox extends ContextWrapper {
    final File files;

    Sandbox(Context c, File root, String name) {
      super(c);
      files = new File(root, name);
      files.mkdirs();
    }

    @Override
    public File getFilesDir() {
      return files;
    }

    @Override
    public SharedPreferences getSharedPreferences(String name, int mode) {
      return getBaseContext().getSharedPreferences(files.getName() + "-test-" + name, mode);
    }
  }

  static void check(boolean ok, String name) {
    if (!ok) throw new AssertionError(name);
  }

  static JSONObject clone(JSONObject r) throws Exception {
    return new JSONObject(r.toString());
  }

  static void run(Context c, StringBuilder log) throws Exception {
    File root = new File(c.getCacheDir(), "isolation-" + UUID.randomUUID());
    Sandbox left = new Sandbox(c, root, "left"), right = new Sandbox(c, root, "right");
    for (Sandbox s : Arrays.asList(left, right))
      s.getSharedPreferences("access", 0).edit().clear().putBoolean("sample", true).commit();
    Library a = new Library(left), b = new Library(right);
    File novel = new File(a.books, "other.txt");
    try (OutputStream out = new FileOutputStream(novel)) {
      out.write("Text".getBytes(StandardCharsets.UTF_8));
    }
    String key = a.index(DocumentFile.fromFile(novel), "Test");
    JSONObject base =
        clone(a.rows.getJSONObject(key)).put("page", 0).put("offset", 0).put("read", 1);
    a.update(base.put("inspected", 2).put("hasCover", true));
    File fonts = new File(a.dir, "fonts");
    fonts.mkdirs();
    try (OutputStream out = new FileOutputStream(new File(fonts, "custom.woff2"))) {
      Library.copy(c.getAssets().open("lora-latin-400-normal.woff2"), out);
    }
    File backup = new File(root, "shared.zip");
    Uri uri = Uri.fromFile(backup);
    Sync.sync(a, uri, false, true);
    Sync.sync(b, uri, true, false);
    check(new File(b.dir, "fonts/custom.woff2").length() > 1000, "font transfer");
    check(Library.digest(b.book(key)).equals(key), "restored content");
    check(
        !b.rows.getJSONObject(key).has("inspected") && !b.rows.getJSONObject(key).has("hasCover"),
        "stale cover cache");
    check(!b.rows.toString().contains(left.files.getPath()), "external device path");
    a.update(clone(a.rows.getJSONObject(key)).put("title", "New title").put("edited", true));
    b.update(clone(b.rows.getJSONObject(key)).put("page", 24).put("offset", 4381).put("read", 99));
    b.update(
        new JSONObject()
            .put("id", "mark-123")
            .put("type", "Цитата")
            .put("quote", "Text")
            .put("book", key));
    Sync.sync(a, uri, true, true);
    Sync.sync(b, uri, true, true);
    Sync.sync(a, uri, true, false);
    for (Library l : Arrays.asList(a, b)) {
      JSONObject row = l.rows.getJSONObject(key);
      check(
          row.getInt("page") == 24
              && row.getInt("offset") == 4381
              && row.getString("title").equals("New title"),
          "field-level conflict");
      check(l.rows.has("mark-123"), "annotation");
    }
    JSONObject mark = clone(a.rows.getJSONObject("mark-123"));
    JSONObject removed = clone(mark).put("deleted", true);
    check(
        Revisions.merge(mark, removed).optBoolean("deleted")
            && Revisions.merge(removed, mark).optBoolean("deleted"),
        "equal-time deletion");
    JSONObject edit = clone(mark).put("quote", "Other text");
    check(
        Revisions.merge(mark, edit).toString().equals(Revisions.merge(edit, mark).toString()),
        "equal-time edits");
    log.append(" zip-merge+fonts+clock-ties");
    File bad = new File(root, "invalid.zip");
    String fake = String.join("", Collections.nCopies(64, "a"));
    JSONObject wrong =
        new JSONObject()
            .put("settings", new JSONObject().put("id", "settings").put("size", 39))
            .put(
                fake,
                new JSONObject()
                    .put("id", fake)
                    .put("name", "file.txt")
                    .put("title", "Bad")
                    .put("packed", true));
    try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(bad))) {
      zip.putNextEntry(new ZipEntry(Sync.INDEX));
      zip.write(wrong.toString().getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
      zip.putNextEntry(new ZipEntry("books/" + fake));
      zip.write(42);
      zip.closeEntry();
    }
    String snapshot = b.rows.toString();
    try {
      Sync.restore(b, bad);
      throw new AssertionError("corruption accepted");
    } catch (IOException expected) {
    }
    check(b.rows.toString().equals(snapshot), "partial restore");
    check(new Library(right).rows.toString().equals(snapshot), "corrupt data persisted");
    log.append(" restore-rollback");
    File shared = new File(root, "folder");
    shared.mkdirs();
    Uri tree = Uri.fromFile(shared);
    FolderSync.run(a, tree);
    File stored = new File(new File(shared, FolderSync.DIR), key + ".bin");
    long version = stored.lastModified();
    check(stored.exists(), "upload");
    b.update(clone(b.rows.getJSONObject("mark-123")).put("deleted", true));
    check(novel.delete(), "remove fixture");
    FolderSync.run(b, tree);
    FolderSync.run(a, tree);
    check(Library.digest(a.book(key)).equals(key), "recover deleted book");
    check(a.rows.getJSONObject("mark-123").getBoolean("deleted"), "deleted annotation resurrected");
    check(stored.lastModified() == version, "unchanged book uploaded");
    check(
        new File(shared, FolderSync.DIR).listFiles(f -> f.getName().endsWith(".json")).length == 2,
        "per-device catalogs");
    log.append(" folder-sync+deletions");
    // All operations below use only the throwaway sandbox.
    File dir = new File(b.books, "work");
    dir.mkdir();
    DocumentFile d = DocumentFile.fromFile(dir);
    b.nodes.put(d.getUri().toString(), d);
    b.manage(
        new JSONObject()
            .put("action", "mkdir")
            .put("uri", d.getUri().toString())
            .put("name", "shelf"));
    File shelf = new File(dir, "shelf");
    check(shelf.isDirectory(), "create directory");
    String src =
        b.rows.getJSONObject(key).getJSONArray("sources").getJSONObject(0).getString("uri");
    String dest = Uri.fromFile(shelf).toString();
    b.nodes.put(dest, DocumentFile.fromFile(shelf));
    b.manage(new JSONObject().put("action", "copy").put("uri", src).put("to", dest));
    File copy = shelf.listFiles()[0];
    check(Library.digest(new FileInputStream(copy)).equals(key), "copy");
    b.index(DocumentFile.fromFile(copy), "work");
    File existing = new File(shelf, "occupied.txt");
    check(existing.createNewFile(), "collision fixture");
    try {
      b.manage(
          new JSONObject()
              .put("action", "rename")
              .put("uri", Uri.fromFile(copy).toString())
              .put("name", existing.getName()));
      throw new AssertionError("rename collision");
    } catch (IOException expected) {
    }
    check(existing.length() == 0 && copy.isFile(), "overwritten destination");
    log.append(" rename-conflict");
    b.manage(
        new JSONObject()
            .put("action", "rename")
            .put("uri", Uri.fromFile(copy).toString())
            .put("name", "changed.txt"));
    File renamed = new File(shelf, "changed.txt");
    check(renamed.exists(), "rename");
    b.nodes.put(d.getUri().toString(), d);
    b.manage(
        new JSONObject()
            .put("action", "move")
            .put("uri", Uri.fromFile(renamed).toString())
            .put("to", d.getUri().toString()));
    File moved = new File(dir, "changed.txt");
    check(moved.isFile() && !renamed.exists(), "move");
    b.index(DocumentFile.fromFile(moved), "work");
    b.manage(new JSONObject().put("action", "delete").put("uri", Uri.fromFile(moved).toString()));
    check(!moved.exists() && b.rows.getJSONObject(key).getInt("page") == 24, "delete");
    log.append(" file-operations");
  }
}
