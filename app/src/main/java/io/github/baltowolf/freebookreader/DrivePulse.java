package io.github.baltowolf.freebookreader;

import android.app.job.JobScheduler;
import android.net.ConnectivityManager;
import android.os.SystemClock;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

// Short in-process transfers for books already present on both sides.
// The durable Sync jobs remain armed until Drive verifies the upload.
// Network calls never occupy Library.queue. All row changes do.
final class DrivePulse {
  private static final ScheduledExecutorService network =
      Executors.newSingleThreadScheduledExecutor();
  private final Library l;
  private ScheduledFuture<?> timer;
  private long due, lastCheck;
  private boolean visible;
  private final DriveWake wake;
  private int retries;
  private int followUps;
  private volatile int session;
  long revision;
  private volatile boolean transferring;

  boolean running() {
    return transferring;
  }

  private volatile Set<String> seen = Collections.emptySet();

  DrivePulse(Library library) {
    l = library;
    wake = new DriveWake(library);
  }

  void invalidate() {
    session++;
    retries = 0;
    if (timer != null) timer.cancel(false);
    timer = null;
    seen = Collections.emptySet();
    lastCheck = 0;
    followUps = 0;
  }

  private boolean pending() {
    return l.prefs.getBoolean("pendingSync", false);
  }

  void disconnect() {
    invalidate();
    wake.observe(false);
  }

  boolean fresh(long now) {
    return lastCheck > 0 && now >= lastCheck && now - lastCheck < 15000;
  }

  void available() {
    if (transferring || !DriveSync.enabled(l)) return;
    if (pending() || !fresh(SystemClock.elapsedRealtime())) request(0);
  }

  void edited(boolean mark) {
    retries = 0;
    request(mark ? 250 : visible ? 12000 : 400);
  }

  void visibility(boolean shown) {
    visible = shown;
    wake.observe(DriveSync.enabled(l));
    if (shown) available();
    else {
      if (pending()) request(150);
      Sync.catchUp(l);
    }
  }

  void afterFullSync() {
    wake.observe(DriveSync.enabled(l));
    retries = 0;
    lastCheck = SystemClock.elapsedRealtime();
    if (visible && l.prefs.getInt("driveDevices", 0) > 1) request(45000);
  }

  void followUp() {
    followUps = 2;
    request(350);
  }

  void failed(int epoch) {
    if (epoch != session || !DriveSync.enabled(l)) return;
    // A failed future used to end all visible checks until the next lifecycle event.
    if (retries < 2) request(++retries == 1 ? 2500 : 12000);
    else if (visible) request(60000);
  }

  private void request(long delay) {
    if (!(l.ctx instanceof ReaderApp) || !DriveSync.enabled(l) || !l.prefs.contains("driveOwner"))
      return;
    long next = SystemClock.elapsedRealtime() + delay;
    if (timer != null && !timer.isDone() && due > SystemClock.elapsedRealtime() && due <= next)
      return;
    if (timer != null) timer.cancel(false);
    due = next;
    int epoch = session;
    timer =
        network.schedule(
            () -> {
              try {
                if (epoch != session
                    || l.ctx.getSystemService(android.os.PowerManager.class).isDeviceIdleMode())
                  return;
                if (l.ctx.getSystemService(ConnectivityManager.class).getActiveNetwork() == null) {
                  Library.queue.execute(() -> failed(epoch));
                  return;
                }
                String owner = l.prefs.getString("driveOwner", "");
                if (owner.isEmpty()) return;
                transferring = true;
                DriveApi api = new DriveApi(DriveSync.silent(l));
                exchange(api, epoch, owner);
              } catch (Exception failure) {
                // No credentials, account names or network exceptions in logs.
                // On interruption the persisted jobs retry via the full sync path.
                if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                else if (!DriveSync.LOGIN.equals(failure.getMessage()))
                  Library.queue.execute(() -> failed(epoch));
              } finally {
                transferring = false;
              }
            },
            delay,
            TimeUnit.MILLISECONDS);
  }

  private boolean current(int epoch, String owner) {
    return epoch == session
        && DriveSync.enabled(l)
        && !owner.isEmpty()
        && owner.equals(l.prefs.getString("driveOwner", ""));
  }

  // The files of a snapshot have immutable names with SHA-256 digests.
  static Set<String> names(List<JSONObject> files) throws Exception {
    Set<String> result = new HashSet<>();
    for (JSONObject file : files) {
      String name = file.getString("name");
      if (name.startsWith("catalog-")) {
        String hash = file.optString("sha256Checksum", "");
        if (!hash.matches(Sync.BOOK) || !name.endsWith("-" + hash + ".json"))
          throw new IOException("Повреждён индекс Google Диска");
        result.add(name);
      }
    }
    return result;
  }

  void exchange(DriveApi api, int epoch, String owner) throws Exception {
    if (!current(epoch, owner) || !owner.equals(api.user().optString("permissionId"))) return;
    String prefix = "catalog-" + DriveSync.device(l) + "-";
    for (int attempt = 0; attempt < 2; attempt++) {
      if (!current(epoch, owner)) return;
      List<JSONObject> files = api.list();
      Set<String> remote = names(files);
      if (Library.queue
          .submit(
              () -> {
                if (!current(epoch, owner)) return true;
                if (!pending() && !remote.isEmpty() && seen.equals(remote)) {
                  checked();
                  return true;
                }
                return false;
              })
          .get()) return;
      DriveSync.Snapshot snapshot;
      try {
        snapshot = new DriveSync.Snapshot(prefix, api, files, seen);
      } catch (DriveSync.StaleCatalog changed) {
        if (attempt == 0) continue;
        throw changed;
      }
      Batch batch =
          Library.queue.submit(() -> current(epoch, owner) ? prepare(snapshot) : null).get();
      if (batch == null) {
        Library.queue
            .submit(
                () -> {
                  if (current(epoch, owner) && !pending()) Sync.changed(l);
                })
            .get();
        return;
      }
      if (!current(epoch, owner)) return;
      if (batch.data != null) {
        String digest = DriveSync.hash(batch.data);
        String next = prefix + digest + ".json";
        if (!snapshot.own.containsValue(next)) {
          api.uploadCatalog(next, batch.data, digest);
        }
        for (Map.Entry<String, String> old : snapshot.own.entrySet()) {
          if (!current(epoch, owner)) return;
          if (!old.getValue().equals(next)) api.removeIndex(old.getKey());
        }
        remote.removeAll(snapshot.own.values());
        remote.add(next);
      }
      Library.queue
          .submit(
              () -> {
                if (current(epoch, owner)) finish(batch, remote, snapshot.devices.size());
              })
          .get();
      return;
    }
  }

  static final class Batch {
    final byte[] data;
    final long revision;

    Batch(byte[] data, long revision) {
      this.data = data;
      this.revision = revision;
    }
  }

  // Never claim a book or font has arrived from its metadata alone.
  Batch prepare(DriveSync.Snapshot snapshot) throws Exception {
    JSONObject incoming = snapshot.incoming;
    for (Iterator<String> it = incoming.keys(); it.hasNext(); ) {
      String id = it.next();
      if (id.matches(Sync.BOOK) && !l.rows.has(id)) return null;
    }
    for (File font : Sync.fonts(l)) if (!snapshot.fonts.containsKey(font.getName())) return null;
    for (String name : snapshot.fonts.keySet())
      if (!Library.safeName(name).equals(name)
          || !new File(new File(l.dir, "fonts"), name).isFile()) return null;
    JSONObject staged = new JSONObject(l.rows.toString());
    for (Iterator<String> it = staged.keys(); it.hasNext(); ) {
      String key = it.next();
      if (!key.matches(Sync.BOOK)) continue;
      JSONArray sources = staged.getJSONObject(key).optJSONArray("sources");
      if (sources == null || sources.length() == 0 || !snapshot.books.containsKey(key)) return null;
    }
    long created = DriveSync.latestBookmark(l, incoming);
    for (Iterator<String> it = incoming.keys(); it.hasNext(); ) {
      String id = it.next();
      staged.put(id, Revisions.merge(staged.optJSONObject(id), incoming.getJSONObject(id)));
    }
    if (!l.rows.toString().equals(staged.toString())) {
      Sync.commit(l, staged);
      DriveSync.recordReceipt(l, created);
      notifyReader();
    }
    if (!pending()) return new Batch(null, revision);
    JSONObject catalog = Sync.exportIndex(l);
    for (Iterator<String> it = catalog.keys(); it.hasNext(); ) {
      String id = it.next();
      if (id.matches(Sync.BOOK)) catalog.getJSONObject(id).put("packed", true);
    }
    byte[] data = catalog.toString().getBytes(StandardCharsets.UTF_8);
    if (data.length > Sync.MAX_INDEX) return null;
    return new Batch(data, revision);
  }

  private void notifyReader() {
    if (l.ctx instanceof ReaderApp app) app.notifySync();
  }

  private void checked() {
    retries = 0;
    lastCheck = SystemClock.elapsedRealtime();
    l.prefs.edit().putLong("lastQuickCheck", System.currentTimeMillis()).apply();
    if (followUps > 0) {
      request(followUps == 2 ? 5500 : 18000);
      followUps--;
    } else if (visible && l.prefs.getInt("driveDevices", 0) > 1) request(45000);
  }

  void finish(Batch batch, Set<String> remote, int devices) {
    seen = remote;
    if (batch.revision != revision) {
      request(250);
      return;
    }
    if (batch.data != null) {
      l.prefs
          .edit()
          .putInt("driveSent", 0)
          .putInt("driveReceived", 0)
          .putInt("driveDevices", devices)
          .putLong("lastQuickPush", System.currentTimeMillis())
          .apply();
      Sync.completed(l, 0);
      if (devices > 1) {
        l.ctx.getSystemService(JobScheduler.class).schedule(Sync.plan(l.ctx, true, Sync.RECHECK));
        followUp();
      }
    }
    if (batch.data == null) {
      if (l.prefs.getInt("driveDevices", 0) != devices)
        l.prefs.edit().putInt("driveDevices", devices).apply();
      checked();
    } else if (devices <= 1) lastCheck = SystemClock.elapsedRealtime();
    notifyReader();
  }
}
