package io.github.baltowolf.freebookreader;

import android.app.job.*;
import android.content.*;
import android.net.Uri;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.json.*;

public class Sync extends JobService {
  static void schedule(Context c) {
    JobScheduler js = c.getSystemService(JobScheduler.class);
    js.schedule(
        new JobInfo.Builder(71, new ComponentName(c, Sync.class))
            .setPeriodic(30 * 60 * 1000L)
            .build());
  }

  @Override
  public boolean onStartJob(JobParameters p) {
    Library.queue.execute(
        () -> {
          Library lib = Library.of(this);
          try {
            if (lib.prefs.contains("cloud"))
              sync(lib, Uri.parse(lib.prefs.getString("cloud", "")), true, true);
          } catch (Exception e) {
            lib.prefs.edit().putString("error", e.toString()).apply();
          }
          jobFinished(p, false);
        });
    return true;
  }

  @Override
  public boolean onStopJob(JobParameters p) {
    return false;
  }

  static void sync(Library l, Uri target, boolean read, boolean write) throws Exception {
    File tmp = new File(l.ctx.getCacheDir(), "snapshot.zip");
    if (read) {
      try (OutputStream out = new FileOutputStream(tmp)) {
        Library.copy(l.resolver.openInputStream(target), out);
      }
      try (ZipFile zip = new ZipFile(tmp)) {
        ZipEntry index = zip.getEntry("free-reader-v1.json");
        if (index == null || index.getSize() > 64000000) throw new IOException("Неизвестный архив");
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        Library.copy(zip.getInputStream(index), data);
        JSONObject incoming = new JSONObject(data.toString("UTF-8"));
        for (Iterator<String> it = incoming.keys(); it.hasNext(); ) {
          String id = it.next();
          if (!id.matches("[0-9a-f]{64}|settings|mark-[a-zA-Z0-9-]+")) continue;
          JSONObject remote = incoming.getJSONObject(id), local = l.rows.optJSONObject(id);
          remote.remove("sources");
          remote.put("id", id);
          if (id.length() == 64) {
            JSONArray sources = local == null ? new JSONArray() : local.getJSONArray("sources");
            remote.put("sources", sources);
            ZipEntry file = zip.getEntry("books/" + id);
            boolean missing = true;
            try (InputStream ignored = l.book(id)) {
              missing = false;
            } catch (Exception ignored) {
            }
            if (missing && file != null) {
              sources = new JSONArray();
              remote.put("sources", sources);
              if (local != null) local.put("sources", sources);
              String name = Library.safeName(remote.getString("name"));
              if (!Library.accepts(name) || file.getSize() > l.dir.getUsableSpace() / 2)
                throw new IOException("Нельзя восстановить " + name);
              File dest = new File(l.books, id.substring(0, 12) + "-" + name);
              File staged = new File(l.dir, "incoming");
              try (OutputStream out = new FileOutputStream(staged)) {
                Library.copy(zip.getInputStream(file), out);
              }
              if (!Library.digest(new FileInputStream(staged)).equals(id) || !staged.renameTo(dest))
                throw new IOException("Повреждён файл " + name);
              sources.put(
                  new JSONObject()
                      .put("uri", Uri.fromFile(dest).toString())
                      .put("folder", "Из архива")
                      .put("name", name));
            }
          }
          if (local == null || remote.optLong("changed") > local.optLong("changed"))
            l.rows.put(id, remote);
        }
        l.rebuildOwners();
        l.save();
      }
    }
    if (write) {
      JSONObject manifest = new JSONObject(l.rows.toString());
      try (ZipOutputStream zip =
          new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)))) {
        zip.setLevel(1);
        for (Iterator<String> it = manifest.keys(); it.hasNext(); ) {
          String id = it.next();
          JSONObject r = manifest.getJSONObject(id);
          if (r.remove("sources") != null) {
            InputStream in;
            try {
              in = l.book(id);
            } catch (Exception unavailable) {
              continue;
            }
            zip.putNextEntry(new ZipEntry("books/" + id));
            Library.copy(in, zip);
            zip.closeEntry();
          }
        }
        zip.putNextEntry(new ZipEntry("free-reader-v1.json"));
        zip.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
      }
      try (OutputStream out = l.resolver.openOutputStream(target, "wt")) {
        Library.copy(new FileInputStream(tmp), out);
      }
    }
    tmp.delete();
    if (target.toString().equals(l.prefs.getString("cloud", "")))
      l.prefs.edit().putLong("last", System.currentTimeMillis()).remove("error").apply();
  }
}
