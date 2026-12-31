package io.github.baltowolf.freebookreader;

import static io.github.baltowolf.freebookreader.TransferTest.check;

import android.app.job.JobInfo;
import android.content.Context;
import androidx.documentfile.provider.DocumentFile;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.CommonStatusCodes;
import com.google.android.gms.common.api.Status;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import org.json.*;

// Exercise the production Drive transport and merge code without a Google account.
// Replace only HttpURLConnection. All data is generated in isolated test directories.
final class DriveTest {
  static final class Server implements DriveApi.Connector {
    final Map<String, JSONObject> files = new LinkedHashMap<>();
    final Map<String, byte[]> bytes = new HashMap<>();
    String account = "reader-A", name;
    int serial, chunks, pageReads, fail, stale, multipart, downloads;
    boolean badDigest;
    JSONArray earlierListing;
    boolean interrupt, wrongHost;
    long total;
    ByteArrayOutputStream data;

    public HttpURLConnection connect(URL url) {
      return new HttpURLConnection(url) {
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] result;
        String location, range;

        public void connect() {}

        public boolean usingProxy() {
          return false;
        }

        public void disconnect() {}

        public OutputStream getOutputStream() {
          return body;
        }

        public InputStream getInputStream() {
          return new ByteArrayInputStream(result);
        }

        public String getHeaderField(String key) {
          return "Range".equals(key) ? range : location;
        }

        void reply(JSONObject object) {
          result = object.toString().getBytes(StandardCharsets.UTF_8);
        }

        public int getResponseCode() throws IOException {
          if (responseCode != -1) return responseCode;
          try {
            check(
                !getInstanceFollowRedirects()
                    && "Bearer test".equals(getRequestProperty("Authorization")),
                "Drive authorization");
            check(
                url.getHost().equals("www.googleapis.com") && url.getProtocol().equals("https"),
                "Drive origin");
            String path = url.getPath(), query = url.getQuery();
            if (fail != 0) return responseCode = fail;
            if (method.equals("POST") && query.contains("uploadType=multipart")) {
              check(path.equals("/upload/drive/v3/files"), "multipart URL");
              check(
                  getRequestProperty("X-Upload-Content-Length") == null,
                  "resumable headers in multipart");
              String mime = getRequestProperty("Content-Type");
              check(mime.startsWith("multipart/related; boundary="), "multipart MIME");
              String sep = "--" + mime.substring(mime.indexOf('=') + 1);
              String[] sections =
                  body.toString("UTF-8").split(java.util.regex.Pattern.quote(sep), -1);
              check(
                  sections.length == 4 && sections[0].isEmpty() && sections[3].equals("--\r\n"),
                  "multipart closing");
              String first = "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n";
              String second = "\r\nContent-Type: application/octet-stream\r\n\r\n";
              check(
                  sections[1].startsWith(first)
                      && sections[2].startsWith(second)
                      && sections[2].endsWith("\r\n"),
                  "multipart order");
              JSONObject meta = new JSONObject(sections[1].substring(first.length()));
              check(
                  "appDataFolder".equals(meta.getJSONArray("parents").getString(0)),
                  "multipart scope");
              byte[] content =
                  sections[2]
                      .substring(second.length(), sections[2].length() - 2)
                      .getBytes(StandardCharsets.UTF_8);
              String digest = DriveSync.hash(content);
              check(meta.getString("name").endsWith("-" + digest + ".json"), "multipart digest");
              if (interrupt) throw new SocketTimeoutException("simulated");
              String id = "f" + (++serial);
              JSONObject file =
                  new JSONObject()
                      .put("id", id)
                      .put("name", meta.getString("name"))
                      .put("size", String.valueOf(content.length))
                      .put("sha256Checksum", badDigest ? "invalid" : digest);
              if (!badDigest) {
                files.put(id, file);
                bytes.put(id, content);
              }
              multipart++;
              reply(file);
            } else if (method.equals("POST")) {
              check(
                  path.equals("/upload/drive/v3/files") && query.contains("uploadType=resumable"),
                  "resumable");
              JSONObject meta = new JSONObject(body.toString("UTF-8"));
              check(
                  "appDataFolder".equals(meta.getJSONArray("parents").getString(0)),
                  "private space");
              name = meta.getString("name");
              total = Long.parseLong(getRequestProperty("X-Upload-Content-Length"));
              data = new ByteArrayOutputStream();
              location =
                  (wrongHost ? "https://invalid.invalid/" : DriveApi.UPLOAD) + "?upload_id=test";
            } else if (method.equals("PUT")) {
              if (interrupt) throw new SocketTimeoutException("simulated");
              check("upload_id=test".equals(query), "session");
              String expected =
                  "bytes " + data.size() + "-" + (data.size() + body.size() - 1) + "/" + total;
              check(expected.equals(getRequestProperty("Content-Range")), "range");
              chunks++;
              body.writeTo(data);
              if (data.size() < total) {
                range = "bytes=0-" + (data.size() - 1);
                return responseCode = 308;
              }
              check(data.size() == total, "size");
              String id = "f" + (++serial);
              byte[] content = data.toByteArray();
              JSONObject file =
                  new JSONObject()
                      .put("id", id)
                      .put("name", name)
                      .put("size", String.valueOf(total))
                      .put("sha256Checksum", DriveSync.hash(content));
              files.put(id, file);
              bytes.put(id, content);
              reply(file);
            } else if (path.endsWith("/about")) {
              reply(
                  new JSONObject()
                      .put(
                          "user",
                          new JSONObject()
                              .put("permissionId", account)
                              .put("emailAddress", "test@example.invalid")));
            } else if (path.equals("/drive/v3/files")) {
              check(query.contains("spaces=appDataFolder"), "list scope");
              pageReads++;
              if (query.contains("pageToken=")) {
                check(query.contains("next%2Fpage"), "encoded token");
                reply(
                    new JSONObject()
                        .put(
                            "files",
                            earlierListing == null
                                ? new JSONArray(files.values())
                                : earlierListing));
              } else
                reply(
                    new JSONObject()
                        .put("files", new JSONArray())
                        .put("nextPageToken", "next/page"));
            } else {
              String id = path.substring(path.lastIndexOf('/') + 1);
              if (method.equals("DELETE")) {
                check(files.get(id).getString("name").startsWith("catalog-"), "delete only index");
                files.remove(id);
                bytes.remove(id);
                return responseCode = 204;
              }
              if (stale > 0 && files.get(id).getString("name").startsWith("catalog-")) {
                stale--;
                return responseCode = 404;
              }
              if (!bytes.containsKey(id)) return responseCode = 404;
              downloads++;
              check("alt=media".equals(query), "download");
              result = bytes.get(id);
            }
            return responseCode = 200;
          } catch (IOException e) {
            throw e;
          } catch (Exception e) {
            throw new AssertionError(e);
          }
        }
      };
    }
  }

  interface Action {
    void execute() throws Exception;
  }

  static void refused(Action action) throws Exception {
    try {
      action.execute();
      throw new AssertionError("Drive request should fail");
    } catch (IOException expected) {
    }
  }

  static Library library(Context c, File root, String name) {
    TransferTest.Sandbox ctx = new TransferTest.Sandbox(c, root, name);
    ctx.getSharedPreferences("access", 0).edit().clear().putBoolean("sample", true).apply();
    return new Library(ctx);
  }

  static void run(Context c, StringBuilder log) throws Exception {
    Server server = new Server();
    DriveApi api = new DriveApi("test", server);
    File root = new File(c.getCacheDir(), "drive-" + UUID.randomUUID());
    Library a = library(c, root, "driveA"), b = library(c, root, "driveB");
    check(
        DriveSync.request(a, true).getRequestedScopes().size() == 1
            && DriveSync.request(a, true)
                .getRequestedScopes()
                .get(0)
                .getScopeUri()
                .equals("https://www.googleapis.com/auth/drive.appdata"),
        "minimal scope");
    File file = new File(a.books, "large.txt");
    try (OutputStream out = new FileOutputStream(file)) {
      out.write(new byte[DriveApi.CHUNK + 417]);
    }
    String key = a.index(DocumentFile.fromFile(file), "Cases");
    a.update(TransferTest.clone(a.rows.getJSONObject(key)).put("page", 3).put("read", 1));
    DriveSync.exchange(a, api);
    check(
        server.chunks == 2
            && server.multipart == 1
            && server.files.size() == 2
            && server.pageReads == 2,
        "chunking and pagination");
    DriveSync.exchange(b, api);
    check(
        Library.digest(b.book(key)).equals(key) && b.rows.getJSONObject(key).getInt("page") == 3,
        "restored book");
    check(
        a.state().getInt("driveSent") == 1
            && b.state().getInt("driveReceived") == 1
            && b.state().getInt("driveDevices") == 2,
        "transfer counts");
    int count = server.serial;
    DriveSync.exchange(b, api);
    check(count == server.serial, "no unchanged uploads");
    check(
        b.state().getInt("driveReceived") == 0 && b.state().getInt("driveSent") == 0,
        "unchanged counts");
    log.append(" drive-scope+chunks+pagination+restore");
    JSONObject row = b.rows.getJSONObject(key);
    row.put("page", 8).put("read", 2);
    server.interrupt = true;
    refused(() -> DriveSync.exchange(b, api));
    check(server.files.size() == 3 && server.serial == count, "lost old catalog");
    server.interrupt = false;
    DriveSync.exchange(b, api);
    DriveSync.exchange(a, api);
    check(
        a.rows.getJSONObject(key).getInt("page") == 8 && server.files.size() == 3,
        "resume and merge");
    int reads = server.pageReads;
    server.account = "reader-B";
    refused(() -> DriveSync.exchange(a, api));
    check(reads == server.pageReads, "wrong user");
    server.account = "reader-A";
    for (int status : new int[] {401, 403, 429, 503}) {
      server.fail = status;
      refused(() -> DriveSync.exchange(a, api));
    }
    server.fail = 0;
    server.wrongHost = true;
    refused(() -> api.upload("test", new ByteArrayInputStream(new byte[3]), 3, "unused"));
    server.wrongHost = false;
    check(reads == server.pageReads, "unexpected side effect");
    check(!Sync.exportIndex(a).toString().contains("example.invalid"), "account in catalog");
    log.append(" drive-interruption+retry+account+http-errors");
    String manifest =
        server.files.keySet().stream()
            .filter(k -> server.files.get(k).optString("name").endsWith(".json"))
            .findFirst()
            .get();
    byte[] original = server.bytes.put(manifest, "{}".getBytes(StandardCharsets.UTF_8));
    String snapshot = a.rows.toString();
    refused(() -> DriveSync.exchange(a, api));
    check(snapshot.equals(a.rows.toString()), "corrupt remote index applied");
    server.bytes.put(manifest, original);
    check(
        DriveSync.enabled(a)
            && "test@example.invalid".equals(DriveSync.request(a, false).getAccount().name),
        "bound account");
    byte[] font = new byte[] {1, 2, 3, 4};
    api.upload(
        "font-test.woff2", new ByteArrayInputStream(font), font.length, DriveSync.hash(font));
    String fontId =
        server.files.keySet().stream()
            .filter(k -> server.files.get(k).optString("name").equals("font-test.woff2"))
            .findFirst()
            .get();
    server.bytes.put(fontId, new byte[] {4, 3, 2, 1});
    File localFont = new File(a.dir, "fonts/test.woff2");
    refused(() -> DriveSync.exchange(a, api));
    check(!localFont.exists() && snapshot.equals(a.rows.toString()), "corrupt font committed");
    server.bytes.put(fontId, font);
    DriveSync.exchange(a, api);
    check(
        Library.digest(new FileInputStream(localFont)).equals(DriveSync.hash(font)), "font retry");
    log.append(" drive-stats+font-integrity");
    int pages = server.pageReads;
    server.stale = 1;
    DriveSync.exchange(a, api);
    check(server.pageReads == pages + 4, "stale catalog retry");
    pages = server.pageReads;
    String saved = a.rows.toString();
    server.stale = 2;
    refused(() -> DriveSync.exchange(a, api));
    check(
        server.pageReads == pages + 4 && saved.equals(a.rows.toString()),
        "bounded retry / rollback");

    // Simulate overlapping listings: B reads an earlier view without A's new index.
    String deviceA = "catalog-" + DriveSync.device(a) + "-";
    JSONObject markA =
        new JSONObject()
            .put("id", "mark-A")
            .put("book", key)
            .put("at", 100L)
            .put("type", "Закладка");
    JSONObject markB = TransferTest.clone(markA).put("id", "mark-B").put("at", 200L);
    a.update(markA);
    b.update(markB);
    DriveSync.exchange(a, api);
    check(
        Sync.needsRecheck(a, Sync.PUSH)
            && Sync.needsRecheck(a, Sync.RECOVERY)
            && !Sync.needsRecheck(a, Sync.RECHECK)
            && Sync.needsRecheck(a, Sync.PERIODIC),
        "recheck after periodic upload of a pending edit");
    android.app.job.JobScheduler scheduler = c.getSystemService(android.app.job.JobScheduler.class);
    JobInfo recovery = scheduler.getPendingJob(Sync.RECOVERY);
    check(
        recovery != null
            && recovery.getMinLatencyMillis() == 35000
            && recovery.getMaxExecutionDelayMillis() == 55000
            && recovery.isPersisted(),
        "pending recovery");
    Sync.completed(a, 0);
    check(
        scheduler.getPendingJob(Sync.RECOVERY) == null
            && scheduler.getPendingJob(Sync.PUSH) == null,
        "cancel pending attempts after successful exchange");
    check(!Sync.needsRecheck(a, Sync.PERIODIC), "no recheck loop");
    server.earlierListing = new JSONArray();
    for (JSONObject f : server.files.values())
      if (!f.getString("name").startsWith(deviceA)) server.earlierListing.put(f);
    DriveSync.exchange(b, api);
    server.earlierListing = null;
    check(!a.rows.has("mark-B") && !b.rows.has("mark-A"), "independent changes");
    DriveSync.exchange(a, api);
    DriveSync.exchange(b, api);
    check(a.rows.has("mark-B") && b.rows.has("mark-A"), "concurrent bookmarks");
    long received = a.state().getLong("driveBookmarkReceived");
    check(
        received > 0
            && a.state().getLong("driveBookmarkCreated") == 200L
            && b.state().getLong("driveBookmarkCreated") == 100L,
        "new bookmark receipt");
    DriveSync.exchange(a, api);
    check(
        received == a.state().getLong("driveBookmarkReceived") && !Sync.needsRecheck(a, Sync.PUSH),
        "idempotent receipt");
    check(!Sync.exportIndex(a).toString().contains("driveBookmark"), "local time in manifest");
    JobInfo recheck = Sync.plan(c, true, Sync.RECHECK);
    check(
        recheck.getMinLatencyMillis() == 12000
            && recheck.getMaxExecutionDelayMillis() == 32000
            && !recheck.isPeriodic()
            && recheck.isPersisted(),
        "one delayed recheck");
    log.append(" stale-catalog+concurrent-bookmarks+recheck");
    JobInfo periodic = Sync.plan(c, true, Sync.PERIODIC);
    JobInfo push = Sync.plan(c, true, Sync.PUSH);
    JobInfo local = Sync.plan(c, false, Sync.PERIODIC);
    check(
        periodic.isPeriodic()
            && periodic.getIntervalMillis() == 900000
            && periodic.isPersisted()
            && Sync.matches(periodic, Sync.plan(c, true, Sync.PERIODIC)),
        "drive job schedule");
    check(
        local.getIntervalMillis() == 1800000
            && !Sync.matches(local, periodic)
            && !Sync.matches(push, periodic),
        "schedule migration");
    check(
        !push.isPeriodic()
            && push.isPersisted()
            && push.getMinLatencyMillis() == 10000
            && push.getMaxExecutionDelayMillis() == 30000
            && Sync.plan(c, false, Sync.PUSH).getMaxExecutionDelayMillis() == 0,
        "change scheduling");
    if (android.os.Build.VERSION.SDK_INT >= 28)
      check(
          push.getRequiredNetwork() != null
              && periodic.getRequiredNetwork() != null
              && local.getRequiredNetwork() == null,
          "network constraints");
    check(
        !DriveSync.LOGIN.equals(
            DriveSync.authorizationFailure(new TimeoutException()).getMessage()),
        "timeout must retry");
    check(
        !DriveSync.LOGIN.equals(
            DriveSync.authorizationFailure(
                    new ExecutionException(
                        new ApiException(new Status(CommonStatusCodes.NETWORK_ERROR))))
                .getMessage()),
        "temporary network failure");
    check(
        DriveSync.LOGIN.equals(
            DriveSync.authorizationFailure(
                    new ExecutionException(
                        new ApiException(new Status(CommonStatusCodes.SIGN_IN_REQUIRED))))
                .getMessage()),
        "interactive sign-in required");
    a.prefs.edit().putBoolean("pendingSync", true).apply();
    Sync.completed(a, Sync.PUSH);
    long first = a.state().getLong("lastPush");
    check(
        !a.state().getBoolean("pendingSync") && first > 0 && a.state().getLong("lastPeriodic") == 0,
        "push success");
    Sync.completed(a, Sync.PERIODIC);
    long last = a.state().getLong("lastPeriodic");
    Sync.completed(a, 0);
    check(
        a.state().getLong("lastPush") == first
            && last > 0
            && a.state().getLong("lastPeriodic") == last,
        "separate status");
    Sync.changed(a);
    Sync.completed(a, Sync.RECOVERY);
    check(
        scheduler.getPendingJob(Sync.PUSH) == null
            && !a.state().getBoolean("pendingSync")
            && a.state().getLong("lastPush") >= first,
        "recovered queue");
    log.append(" drive-schedule+retry+recovery+timestamps");
    // Real metadata path with two independent libraries, no Google account.
    Sync.completed(b, 0);
    a.update(TransferTest.clone(markA).put("id", "mark-quick").put("at", 500L));
    int serialBefore = server.serial;
    a.pulse.exchange(api, 0, "different-account");
    server.account = "different-account";
    a.pulse.exchange(api, 0, "reader-A");
    check(
        server.serial == serialBefore && a.state().getBoolean("pendingSync"),
        "quick account guard");
    server.account = "reader-A";
    server.interrupt = true;
    refused(() -> a.pulse.exchange(api, 0, "reader-A"));
    check(a.state().getBoolean("pendingSync"), "interrupted quick upload");
    server.interrupt = false;
    server.badDigest = true;
    int manifestsBefore = server.files.size();
    refused(() -> a.pulse.exchange(api, 0, "reader-A"));
    check(
        server.files.size() == manifestsBefore && a.state().getBoolean("pendingSync"),
        "unverified manifest");
    server.badDigest = false;
    server.stale = 1;
    a.pulse.exchange(api, 0, "reader-A");
    check(
        !a.state().getBoolean("pendingSync")
            && a.state().getLong("lastQuickPush") > 0
            && scheduler.getPendingJob(Sync.RECHECK) != null,
        "verified quick upload");
    b.pulse.exchange(api, 0, "reader-A");
    check(
        b.rows.has("mark-quick") && b.state().getLong("driveBookmarkCreated") == 500L,
        "quick receiving");
    long firstReceipt = b.state().getLong("driveBookmarkReceived");
    int uploaded = server.serial, beforeDownload = server.downloads;
    b.pulse.exchange(api, 0, "reader-A");
    check(
        server.serial == uploaded
            && b.state().getLong("driveBookmarkReceived") == firstReceipt
            && server.downloads == beforeDownload
            && server.multipart > 0,
        "unchanged quick check");
    b.update(TransferTest.clone(markB).put("id", "mark-newer").put("at", 700L));
    DrivePulse.Batch earlier =
        b.pulse.prepare(
            new DriveSync.Snapshot("catalog-" + DriveSync.device(b) + "-", api, api.list()));
    b.update(TransferTest.clone(markB).put("id", "mark-later").put("at", 800L));
    b.pulse.finish(earlier, Collections.emptySet(), 2);
    check(b.state().getBoolean("pendingSync"), "edit during upload stays pending");
    b.pulse.exchange(api, 0, "reader-A");
    a.pulse.exchange(api, 0, "reader-A");
    check(a.rows.has("mark-later") && a.rows.has("mark-newer"), "quick reverse delivery");
    DriveSync.Snapshot missing =
        new DriveSync.Snapshot("catalog-" + DriveSync.device(a) + "-", api, api.list());
    missing.books.clear();
    check(a.pulse.prepare(missing) == null, "never pretend missing payloads were transferred");
    a.pulse.invalidate();
    int pagesBefore = server.pageReads;
    a.pulse.exchange(api, 0, "reader-A");
    check(server.pageReads == pagesBefore, "obsolete session");
    log.append(" multipart+quick-sync+concurrent-edit+stale-session");
    JobInfo wake = Sync.plan(c, true, Sync.CATCH_UP);
    check(
        wake.isPersisted()
            && !wake.isPeriodic()
            && wake.getMinLatencyMillis() == 120000
            && wake.getMaxExecutionDelayMillis() == 140000
            && Sync.retryable(Sync.CATCH_UP)
            && Sync.retryable(Sync.RECHECK)
            && !Sync.retryable(Sync.PERIODIC),
        "deferred wake job and retry");
    a.prefs.edit().putInt("driveDevices", 1).apply();
    Sync.catchUp(a);
    check(scheduler.getPendingJob(Sync.CATCH_UP) == null, "skip single-device wake job");
    a.prefs.edit().putInt("driveDevices", 2).apply();
    Sync.catchUp(a);
    check(Sync.matches(scheduler.getPendingJob(Sync.CATCH_UP), wake), "wake job scheduled");
    a.pulse.afterFullSync();
    long now = android.os.SystemClock.elapsedRealtime();
    check(a.pulse.fresh(now) && !a.pulse.fresh(now + 15000), "wake coalescing");
    check(
        a.state().has("receiptInteractive")
            && !Sync.exportIndex(a).toString().contains("receiptInteractive"),
        "local receipt screen state");
    log.append(" wake-schedule+coalescing+receipt");
    Sync.disconnect(a);
    check(
        !a.pulse.fresh(now)
            && scheduler.getPendingJob(Sync.CATCH_UP) == null
            && !a.state().has("receiptInteractive"),
        "disconnect removes wake job");
    check(
        a.state().getLong("lastPush") == 0 && a.state().getLong("lastPeriodic") == 0,
        "stale sync status");
    check(
        a.state().getInt("driveDevices") == 0
            && a.state().getInt("driveSent") == 0
            && a.state().getInt("driveReceived") == 0,
        "stale counters");
    check(
        !a.prefs.contains("driveEmail") && !a.prefs.contains("driveOwner") && !DriveSync.enabled(a),
        "disconnect");
    check(
        a.state().getLong("driveBookmarkReceived") == 0
            && a.state().getLong("lastRecheck") == 0
            && a.state().getLong("lastQuickPush") == 0
            && a.state().getLong("lastQuickCheck") == 0,
        "clear receipt");
    log.append(" drive-checksum+disconnect");
  }
}
