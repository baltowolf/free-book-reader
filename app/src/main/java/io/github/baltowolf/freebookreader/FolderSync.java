package io.github.baltowolf.freebookreader;

import android.net.Uri;
import androidx.documentfile.provider.DocumentFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

// Each device owns its catalog. Book payloads are immutable and shared across catalogs.
final class FolderSync {
  static final String DIR = "FreeBookReader.sync";

  static void run(Library l, Uri tree) throws Exception {
    DocumentFile root =
        "file".equals(tree.getScheme())
            ? DocumentFile.fromFile(new File(tree.getPath()))
            : DocumentFile.fromTreeUri(l.ctx, tree);
    if (root == null || !root.canWrite())
      throw new IOException("Нет доступа к папке синхронизации");
    DocumentFile folder = root.findFile(DIR);
    if (folder == null) folder = root.createDirectory(DIR);
    if (folder == null || !folder.isDirectory())
      throw new IOException("Не удалось создать каталог");
    String device = l.prefs.getString("device", null);
    if (device == null) {
      device = UUID.randomUUID().toString();
      l.prefs.edit().putString("device", device).commit();
    }
    String prefix = "catalog-" + device + "-";
    List<DocumentFile> old = new ArrayList<>();
    Map<String, DocumentFile> files = new HashMap<>();
    Map<String, Sync.Payload> fonts = new HashMap<>();
    JSONObject remote = new JSONObject();
    for (DocumentFile file : folder.listFiles()) {
      String name = file.getName();
      if (name == null) continue;
      if (name.matches("catalog-[a-f0-9-]+\\.json")) {
        JSONObject index;
        try {
          index = Sync.parse(l.resolver.openInputStream(file.getUri()));
        } catch (Exception e) {
          throw new IOException("Недоступен облачный каталог " + name, e);
        }
        for (Iterator<String> it = index.keys(); it.hasNext(); ) {
          String id = it.next();
          remote.put(id, Revisions.merge(remote.optJSONObject(id), index.getJSONObject(id)));
        }
        if (name.startsWith(prefix)) old.add(file);
      }
      if (name.startsWith("font-"))
        fonts.put(name.substring(5), key -> l.resolver.openInputStream(file.getUri()));
      files.put(name, file);
    }
    Sync.merge(
        l,
        remote,
        id -> {
          DocumentFile file = files.get(id + ".bin");
          if (file == null) return null;
          return l.resolver.openInputStream(file.getUri());
        },
        fonts);
    JSONObject catalog = Sync.exportIndex(l);
    for (Iterator<String> it = catalog.keys(); it.hasNext(); ) {
      String id = it.next();
      if (!id.matches(Sync.BOOK)
          || files.containsKey(id + ".bin")
          || l.rows.getJSONObject(id).getJSONArray("sources").length() == 0) continue;
      put(l, folder, id + ".bin", l.book(id), id);
    }
    for (File font : Sync.fonts(l)) {
      if (!fonts.containsKey(font.getName()))
        put(
            l,
            folder,
            "font-" + font.getName(),
            new FileInputStream(font),
            Library.digest(new FileInputStream(font)));
    }
    String version =
        Library.digest(
            new ByteArrayInputStream(catalog.toString().getBytes(StandardCharsets.UTF_8)));
    String name = prefix + version + ".json";
    if (!files.containsKey(name))
      put(
          l,
          folder,
          name,
          new ByteArrayInputStream(catalog.toString().getBytes(StandardCharsets.UTF_8)),
          version);
    for (DocumentFile f : old) if (!name.equals(f.getName())) f.delete();
  }

  static void put(Library l, DocumentFile dir, String name, InputStream input, String expected)
      throws Exception {
    DocumentFile temp = null;
    try (InputStream in = input) {
      String part = UUID.randomUUID() + ".partial";
      if ("file".equals(dir.getUri().getScheme())) {
        File f = new File(dir.getUri().getPath(), part);
        if (f.createNewFile()) temp = DocumentFile.fromFile(f);
      } else temp = dir.createFile("application/octet-stream", part);
      if (temp == null) throw new IOException("Запись в облако недоступна");
      try (OutputStream out = l.resolver.openOutputStream(temp.getUri(), "wt")) {
        Library.copy(in, out);
      }
      if (!Library.digest(l.resolver.openInputStream(temp.getUri())).equals(expected))
        throw new IOException("Облако вернуло неполный файл");
      if (!temp.renameTo(name))
        throw new IOException(
            "Провайдер не поддерживает переименование. Выберите синхронизацию через ZIP.");
      temp = null;
    } finally {
      if (temp != null) temp.delete();
    }
  }
}
