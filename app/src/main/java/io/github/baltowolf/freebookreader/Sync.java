package io.github.baltowolf.freebookreader;

import android.app.job.*;
import android.content.*;
import android.net.Uri;
import android.os.PersistableBundle;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Future;
import java.util.zip.*;
import org.json.*;

public class Sync extends JobService {
  static final int MAX_INDEX = 64 * 1024 * 1024;
  static final long INTERVAL = 30 * 60 * 1000L, DRIVE_INTERVAL = 15 * 60 * 1000L;
  static final long AFTER_CHANGE = 60_000L;
  static final int PERIODIC = 71, PUSH = 72, RECHECK = 73, RECOVERY = 74, CATCH_UP = 75;
  static final long AFTER_PUBLISH = 12_000L;
  static final String INDEX = "free-reader-v1.json";
  static final String BOOK = "[0-9a-f]{64}";

  static JobInfo plan(Context c, boolean drive, int id) {
    PersistableBundle extras = new PersistableBundle();
    extras.putBoolean("drive", drive);
    JobInfo.Builder job =
        new JobInfo.Builder(id, new ComponentName(c, Sync.class))
            .setPersisted(true)
            .setExtras(extras)
            .setRequiredNetworkType(drive ? JobInfo.NETWORK_TYPE_ANY : JobInfo.NETWORK_TYPE_NONE);
    if (id == PERIODIC) job.setPeriodic(drive ? DRIVE_INTERVAL : INTERVAL);
    else {
      long delay =
          !drive
              ? AFTER_CHANGE
              : id == CATCH_UP
                  ? 120_000L
                  : id == RECOVERY ? 35_000L : id == RECHECK ? AFTER_PUBLISH : 10_000L;
      job.setMinimumLatency(delay);
      // Allow Android to batch network access within a window. An expired
      // deadline can lift the network constraint, so check again in Work.
      if (drive) job.setOverrideDeadline(id == RECOVERY ? 55_000L : delay + 20_000L);
    }
    return job.build();
  }

  static boolean matches(JobInfo saved, JobInfo wanted) {
    return saved != null
        && saved.isPersisted()
        && saved.getService().equals(wanted.getService())
        && saved.getExtras().containsKey("drive")
        && saved.getExtras().getBoolean("drive") == wanted.getExtras().getBoolean("drive")
        && saved.isPeriodic() == wanted.isPeriodic()
        && (wanted.isPeriodic()
            ? saved.getIntervalMillis() == wanted.getIntervalMillis()
            : saved.getMinLatencyMillis() == wanted.getMinLatencyMillis()
                && saved.getMaxExecutionDelayMillis() == wanted.getMaxExecutionDelayMillis());
  }

  static void schedule(Context c) {
    Library l = Library.of(c);
    if (!l.prefs.contains("cloud")) return;
    JobScheduler js = c.getSystemService(JobScheduler.class);
    JobInfo periodic = plan(c, DriveSync.enabled(l), PERIODIC);
    if (!matches(js.getPendingJob(PERIODIC), periodic)) js.schedule(periodic);
    if (l.prefs.getBoolean("pendingSync", false)) changed(l);
  }

  static void changed(Library l) {
    if (!l.prefs.contains("cloud")) return;
    l.pulse.revision++;
    // Keep the first change's timer. After a successful run the next edit needs
    // a new timer even if Android still lists the previous job as finishing.
    boolean pending = l.prefs.getBoolean("pendingSync", false);
    if (!pending) l.prefs.edit().putBoolean("pendingSync", true).apply();
    JobScheduler js = l.ctx.getSystemService(JobScheduler.class);
    JobInfo push = plan(l.ctx, DriveSync.enabled(l), PUSH);
    if (!pending || !matches(js.getPendingJob(PUSH), push)) {
      js.schedule(push);
      // A killed process may leave Android's retry with no deadline. Keep
      // one independent attempt until any exchange commits this batch.
      if (DriveSync.enabled(l)) js.schedule(plan(l.ctx, true, RECOVERY));
    }
  }

  // One check after leaving a multi-device library. This job is not rearmed by
  // a successful check. Doze defers it to a permitted maintenance window or wake.
  static void catchUp(Library l) {
    if (!DriveSync.enabled(l) || l.prefs.getInt("driveDevices", 0) < 2) return;
    JobScheduler js = l.ctx.getSystemService(JobScheduler.class);
    JobInfo check = plan(l.ctx, true, CATCH_UP);
    if (!matches(js.getPendingJob(CATCH_UP), check)) js.schedule(check);
  }

  static void disconnect(Library l) {
    l.pulse.disconnect();
    JobScheduler js = l.ctx.getSystemService(JobScheduler.class);
    js.cancel(PERIODIC);
    js.cancel(PUSH);
    js.cancel(RECHECK);
    js.cancel(RECOVERY);
    js.cancel(CATCH_UP);
    l.prefs
        .edit()
        .remove("cloud")
        .remove("pendingSync")
        .remove("lastQuickPush")
        .remove("lastQuickCheck")
        .remove("lastPush")
        .remove("lastRecheck")
        .remove("driveBookmarkCreated")
        .remove("driveBookmarkReceived")
        .remove("receiptInteractive")
        .remove("drivePublished")
        .remove("lastPeriodic")
        .remove("driveReceived")
        .remove("driveSent")
        .remove("driveDevices")
        .remove("driveOwner")
        .remove("driveEmail")
        .remove("last")
        .remove("error")
        .remove("treeSync")
        .apply();
  }

  static void completed(Library l, int job) {
    long now = System.currentTimeMillis();
    SharedPreferences.Editor change =
        l.prefs.edit().putLong("last", now).remove("error").remove("pendingSync");
    if (job == PERIODIC) change.putLong("lastPeriodic", now);
    if (job == PUSH || job == RECOVERY) change.putLong("lastPush", now);
    if (job == RECHECK || job == CATCH_UP) change.putLong("lastRecheck", now);
    change.apply();
    JobScheduler js = l.ctx.getSystemService(JobScheduler.class);
    if (DriveSync.enabled(l)) {
      if (job != PUSH) js.cancel(PUSH);
      if (job != RECOVERY) js.cancel(RECOVERY);
      l.pulse.afterFullSync();
    }
  }

  static void run(Library l) throws Exception {
    run(l, 0);
  }

  static boolean needsRecheck(Library l, int job) {
    return (job == PUSH
            || job == RECOVERY
            || ((job == PERIODIC || job == CATCH_UP) && l.prefs.getBoolean("pendingSync", false)))
        && DriveSync.enabled(l)
        && l.prefs.getInt("driveDevices", 0) > 1
        && l.prefs.getBoolean("drivePublished", false);
  }

  private static void run(Library l, int job) throws Exception {
    if (!l.prefs.contains("cloud")) return;
    if (job == CATCH_UP
        && (!DriveSync.enabled(l)
            || (!l.prefs.getBoolean("pendingSync", false)
                && l.pulse.fresh(android.os.SystemClock.elapsedRealtime())))) return;
    if (job == RECOVERY && (!DriveSync.enabled(l) || !l.prefs.getBoolean("pendingSync", false)))
      return;
    if (job == RECHECK && (!DriveSync.enabled(l) || l.prefs.getBoolean("pendingSync", false)))
      return;
    try {
      l.scan(false);
      Uri target = Uri.parse(l.prefs.getString("cloud", ""));
      if (DriveSync.enabled(l)) DriveSync.run(l, null);
      else if (l.prefs.getBoolean("treeSync", false)) FolderSync.run(l, target);
      else sync(l, target, true, true);
      boolean recheck = needsRecheck(l, job);
      completed(l, job);
      // Both devices can finish listing before either publishes. One delayed
      // check after the last write picks up the peer's changes without polling.
      if (recheck) {
        JobScheduler js = l.ctx.getSystemService(JobScheduler.class);
        js.schedule(plan(l.ctx, true, RECHECK));
        l.pulse.followUp();
      }
    } catch (Exception e) {
      if (Thread.currentThread().isInterrupted()) throw e;
      if (job != RECOVERY && DriveSync.LOGIN.equals(e.getMessage()))
        l.ctx.getSystemService(JobScheduler.class).cancel(RECOVERY);
      l.prefs
          .edit()
          .putString("error", e.getMessage() == null ? "Проверьте доступ к облаку" : e.getMessage())
          .apply();
      throw e;
    }
  }

  static boolean retryable(int id) {
    return id == PUSH || id == RECHECK || id == CATCH_UP;
  }

  // Android can run multiple jobs on one service. Only the main looper owns this map.
  private final Map<Integer, Work> running = new HashMap<>();

  private final class Work implements Runnable {
    final JobParameters params;
    final long started = android.os.SystemClock.elapsedRealtime();
    Future<?> task;

    Work(JobParameters params) {
      this.params = params;
    }

    @Override
    public void run() {
      int id = params.getJobId();
      boolean retry = false;
      try {
        Library library = Library.of(Sync.this);
        // A bookmark upload can overlap a timer that was armed when
        // the book opened. Give it time to commit without blocking local
        // edits or invalidating an already verified transfer.
        if (DriveSync.enabled(library)
            && library.pulse.running()
            && android.os.SystemClock.elapsedRealtime() - started < 12000) {
          new android.os.Handler(getMainLooper())
              .postDelayed(
                  () -> {
                    if (running.get(id) == this) task = Library.queue.submit(this);
                  },
                  350);
          return;
        }
        if (params.isOverrideDeadlineExpired()
            && DriveSync.enabled(library)
            && getSystemService(android.net.ConnectivityManager.class).getActiveNetwork() == null) {
          retry = retryable(id);
        } else Sync.run(library, id);
      } catch (Exception failure) {
        retry = retryable(id) && !DriveSync.LOGIN.equals(failure.getMessage());
      }
      boolean again = retry;
      new android.os.Handler(getMainLooper())
          .post(
              () -> {
                if (!running.remove(id, this)) return;
                jobFinished(params, again);
                ((ReaderApp) getApplication()).notifySync();
              });
    }
  }

  @Override
  public boolean onStartJob(JobParameters p) {
    Work work = new Work(p);
    Work previous = running.put(p.getJobId(), work);
    if (previous != null) previous.task.cancel(true);
    work.task = Library.queue.submit(work);
    return true;
  }

  @Override
  public boolean onStopJob(JobParameters p) {
    Work work = running.remove(p.getJobId());
    if (work != null) work.task.cancel(true);
    return retryable(p.getJobId());
  }

  static JSONObject exportIndex(Library l) throws Exception {
    JSONObject manifest = new JSONObject(l.rows.toString());
    for (Iterator<String> it = manifest.keys(); it.hasNext(); ) {
      String id = it.next();
      JSONObject row = manifest.getJSONObject(id);
      // Normalize legacy and locally stamped clocks before hashing a device catalog.
      row = Revisions.merge(row, row);
      manifest.put(id, row);
      row.remove("packed");
      row.remove("sources");
      row.remove("indexed");
      row.remove("inspected");
      row.remove("hasCover");
    }
    return manifest;
  }

  static JSONObject parse(InputStream input) throws Exception {
    return parse(input, null);
  }

  static JSONObject parse(InputStream input, String expected) throws Exception {
    try (InputStream in = input;
        ByteArrayOutputStream data = new ByteArrayOutputStream()) {
      byte[] buf = new byte[32768];
      int n;
      while ((n = in.read(buf)) != -1) {
        if (data.size() + n > MAX_INDEX) throw new IOException("Слишком большой каталог");
        data.write(buf, 0, n);
      }
      if (expected != null && !DriveSync.hash(data.toByteArray()).equals(expected))
        throw new IOException("Повреждён индекс синхронизации");
      JSONObject parsed = new JSONObject(data.toString("UTF-8"));
      for (Iterator<String> it = parsed.keys(); it.hasNext(); ) {
        String id = it.next();
        JSONObject row = parsed.getJSONObject(id);
        if (!id.equals(row.getString("id")) || !id.matches(BOOK + "|settings|mark-[a-zA-Z0-9-]+"))
          throw new IOException("Неизвестный тип записи");
        row.remove("sources");
        row.remove("indexed");
        row.remove("inspected");
        row.remove("hasCover");
        if (id.matches(BOOK)) {
          if (!Library.accepts(Library.safeName(row.getString("name")))
              || !(row.get("title") instanceof String))
            throw new IOException("Некорректное описание книги");
        } else if (id.startsWith("mark-")) {
          if (!row.getString("book").matches(BOOK) || !(row.get("type") instanceof String))
            throw new IOException("Неизвестная запись");
        }
        if (row.has("collections")) {
          JSONArray a = row.getJSONArray("collections");
          for (int i = 0; i < a.length(); i++)
            if (!(a.get(i) instanceof String)) throw new IOException("Неверная коллекция");
        }
        if (row.has("clocks")) row.getJSONObject("clocks");
      }
      return parsed;
    }
  }

  interface Payload {
    InputStream open(String id) throws Exception;

    default String checksum() {
      return null;
    }
  }

  // Catalog changes become visible together, only after every required payload passed verification.
  static void merge(Library l, JSONObject incoming, Payload payload, Map<String, Payload> fonts)
      throws Exception {
    JSONObject staged = new JSONObject(l.rows.toString());
    Map<File, File> pending = new LinkedHashMap<>();
    List<File> created = new ArrayList<>();
    boolean committed = false;
    try {
      for (Iterator<String> it = incoming.keys(); it.hasNext(); ) {
        String id = it.next();
        JSONObject row = Revisions.merge(staged.optJSONObject(id), incoming.getJSONObject(id));
        if (id.matches(BOOK)) {
          if (!row.has("sources")) row.put("sources", new JSONArray());
          boolean missing = true;
          try (InputStream local = l.book(id)) {
            missing = false;
          } catch (Exception ignored) {
          }
          if (missing) {
            String name = Library.safeName(row.getString("name"));
            File dest = new File(l.books, id + "." + name.substring(name.lastIndexOf('.') + 1));
            if (!dest.isFile() || !Library.digest(new FileInputStream(dest)).equals(id)) {
              InputStream in = payload.open(id);
              if (in == null) {
                staged.put(id, row);
                continue;
              }
              if (dest.exists()) dest = new File(l.books, UUID.randomUUID() + "-" + dest.getName());
              File tmp = File.createTempFile("book", ".part", l.dir);
              pending.put(tmp, dest);
              try (OutputStream out = new FileOutputStream(tmp)) {
                Library.copy(in, out);
              }
              if (!Library.digest(new FileInputStream(tmp)).equals(id))
                throw new IOException("Повреждён файл " + name);
            }
            row.put(
                "sources",
                new JSONArray()
                    .put(
                        new JSONObject()
                            .put("uri", Uri.fromFile(dest).toString())
                            .put("folder", "Из архива")
                            .put("name", name)));
          }
        }
        staged.put(id, row);
      }
      for (String name : fonts.keySet()) {
        if (!Library.safeName(name).matches("(?i).+\\.(ttf|otf|woff2?)"))
          throw new IOException("Неизвестный шрифт");
        File folder = new File(l.dir, "fonts");
        folder.mkdirs();
        File dest = new File(folder, name);
        if (dest.exists()) continue;
        File tmp = File.createTempFile("font", ".part", l.dir);
        pending.put(tmp, dest);
        try (OutputStream out = new FileOutputStream(tmp)) {
          Library.copy(fonts.get(name).open(name), out);
        }
        if (tmp.length() == 0) throw new IOException("Пустой шрифт");
        String expected = fonts.get(name).checksum();
        if (expected != null && !expected.equals(Library.digest(new FileInputStream(tmp))))
          throw new IOException("Повреждён шрифт Google Диска");
      }
      for (Map.Entry<File, File> move : pending.entrySet()) {
        if (move.getValue().exists() || !move.getKey().renameTo(move.getValue()))
          throw new IOException("Не удалось сохранить копию");
        created.add(move.getValue());
      }
      commit(l, staged);
      committed = true;
    } finally {
      for (File tmp : pending.keySet()) tmp.delete();
      if (!committed) for (File file : created) file.delete();
    }
  }

  static void commit(Library l, JSONObject staged) throws Exception {
    synchronized (l) {
      JSONObject original = l.rows;
      try {
        l.rows = staged;
        l.rebuildOwners();
        l.save();
      } catch (Exception e) {
        l.rows = original;
        l.rebuildOwners();
        throw e;
      }
    }
  }

  static void restore(Library l, File archive) throws Exception {
    try (ZipFile zip = new ZipFile(archive)) {
      ZipEntry catalog = zip.getEntry(INDEX);
      if (catalog == null) throw new IOException("Выберите архив Free Book Reader");
      JSONObject incoming = parse(zip.getInputStream(catalog));
      Map<String, Payload> fonts = new HashMap<>();
      Enumeration<? extends ZipEntry> files = zip.entries();
      while (files.hasMoreElements()) {
        ZipEntry entry = files.nextElement();
        if (entry.getName().startsWith("fonts/") && !entry.isDirectory())
          fonts.put(entry.getName().substring(6), k -> zip.getInputStream(entry));
      }
      merge(
          l,
          incoming,
          id -> {
            ZipEntry book = zip.getEntry("books/" + id);
            if (book == null && incoming.getJSONObject(id).optBoolean("packed"))
              throw new IOException("Архив неполон");
            return book == null ? null : zip.getInputStream(book);
          },
          fonts);
    }
  }

  static File[] fonts(Library l) {
    File[] a =
        new File(l.dir, "fonts")
            .listFiles(f -> f.isFile() && f.getName().matches("(?i).+\\.(ttf|otf|woff2?)"));
    return a == null ? new File[0] : a;
  }

  static void backup(Library l, File output) throws Exception {
    JSONObject manifest = exportIndex(l);
    try (ZipOutputStream zip =
        new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(output)))) {
      zip.setLevel(1);
      for (Iterator<String> it = manifest.keys(); it.hasNext(); ) {
        String id = it.next();
        if (!id.matches(BOOK)) continue;
        JSONObject row = manifest.getJSONObject(id);
        row.remove("packed");
        if (l.rows.getJSONObject(id).getJSONArray("sources").length() == 0) continue;
        try (InputStream in = l.book(id)) {
          zip.putNextEntry(new ZipEntry("books/" + id));
          java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
          Library.copy(new java.security.DigestInputStream(in, digest), zip);
          zip.closeEntry();
          if (!Library.hex(digest.digest()).equals(id))
            throw new IOException("Книга изменилась. Обновите папки: " + row.getString("name"));
          row.put("packed", true);
        }
      }
      for (File font : fonts(l)) {
        zip.putNextEntry(new ZipEntry("fonts/" + font.getName()));
        Library.copy(new FileInputStream(font), zip);
        zip.closeEntry();
      }
      zip.putNextEntry(new ZipEntry(INDEX));
      zip.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    }
  }

  static void sync(Library l, Uri target, boolean read, boolean write) throws Exception {
    File prior = File.createTempFile("incoming", ".zip", l.ctx.getCacheDir());
    File next = File.createTempFile("export", ".zip", l.ctx.getCacheDir());
    try {
      if (read) {
        try (OutputStream out = new FileOutputStream(prior)) {
          Library.copy(l.resolver.openInputStream(target), out);
        }
        restore(l, prior);
      }
      if (write) {
        backup(l, next);
        if (read
            && !Library.digest(new FileInputStream(prior))
                .equals(Library.digest(l.resolver.openInputStream(target))))
          throw new IOException("Архив изменился на другом устройстве. Повторите синхронизацию.");
        try (OutputStream out = l.resolver.openOutputStream(target, "wt")) {
          Library.copy(new FileInputStream(next), out);
        } catch (Exception e) {
          if (read)
            try (OutputStream out = l.resolver.openOutputStream(target, "wt")) {
              Library.copy(new FileInputStream(prior), out);
            } catch (Exception ignored) {
            }
          throw e;
        }
      }
    } finally {
      prior.delete();
      next.delete();
    }
  }
}
