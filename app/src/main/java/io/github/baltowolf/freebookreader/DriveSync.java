package io.github.baltowolf.freebookreader;

import android.accounts.Account;
import com.google.android.gms.auth.api.identity.*;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.CommonStatusCodes;
import com.google.android.gms.common.api.Scope;
import com.google.android.gms.tasks.Tasks;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.json.*;

final class DriveSync {
  static final String SCOPE = "https://www.googleapis.com/auth/drive.appdata";
  static final String TARGET = "drive://appdata";
  static final String LOGIN = "Откройте синхронизацию и подтвердите доступ к Google Диску.";

  static boolean enabled(Library l) {
    return TARGET.equals(l.prefs.getString("cloud", ""));
  }

  static AuthorizationRequest request(Library l, boolean interactive) {
    AuthorizationRequest.Builder b =
        AuthorizationRequest.builder()
            .setRequestedScopes(Collections.singletonList(new Scope(SCOPE)));
    String email = l.prefs.getString("driveEmail", "");
    if (interactive) b.setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT);
    else if (!email.isEmpty()) b.setAccount(new Account(email, "com.google"));
    return b.build();
  }

  static String token(AuthorizationResult result) throws IOException {
    if (result == null
        || result.hasResolution()
        || result.getAccessToken() == null
        || result.getAccessToken().isEmpty()
        || !result.getGrantedScopes().contains(SCOPE)) throw new IOException(LOGIN);
    return result.getAccessToken();
  }

  static IOException authorizationFailure(Exception error) {
    Throwable cause = error instanceof ExecutionException ? error.getCause() : error;
    if (cause instanceof InterruptedException) {
      Thread.currentThread().interrupt();
      return new InterruptedIOException();
    }
    if (cause instanceof TimeoutException
        || cause instanceof ApiException api
            && switch (api.getStatusCode()) {
              case CommonStatusCodes.NETWORK_ERROR,
                  CommonStatusCodes.TIMEOUT,
                  CommonStatusCodes.INTERNAL_ERROR,
                  CommonStatusCodes.API_NOT_CONNECTED ->
                  true;
              default -> false;
            }) return new IOException("Сервисы Google временно недоступны. Повторим обмен позже.");
    return new IOException(LOGIN);
  }

  static String silent(Library l) throws IOException {
    try {
      return token(
          Tasks.await(
              Identity.getAuthorizationClient(l.ctx).authorize(request(l, false)),
              30,
              TimeUnit.SECONDS));
    } catch (Exception e) {
      throw authorizationFailure(e);
    }
  }

  static void run(Library l, String granted) throws Exception {
    l.pulse.invalidate();
    String current = granted == null ? silent(l) : granted;
    for (int attempt = 0; ; attempt++) {
      try {
        exchange(l, new DriveApi(current));
        return;
      } catch (DriveApi.Unauthorized denied) {
        if (attempt != 0) throw denied;
        try {
          Tasks.await(
              Identity.getAuthorizationClient(l.ctx)
                  .clearToken(ClearTokenRequest.builder().setToken(current).build()),
              15,
              TimeUnit.SECONDS);
        } catch (Exception e) {
          throw authorizationFailure(e);
        }
        if (!enabled(l)) throw new IOException(LOGIN);
        current = silent(l);
      } catch (java.net.UnknownHostException
          | java.net.SocketTimeoutException
          | java.net.ConnectException offline) {
        throw new IOException("Нет соединения с Google Диском. Повторите позже.");
      } catch (Exception failure) {
        // Network errors may include a resumable session URL. Never send that to the UI or prefs.
        String reason = failure.getMessage();
        if (failure instanceof IOException
            && reason != null
            && !reason.contains("://")
            && !reason.contains("upload_id")
            && !reason.contains(current)) throw failure;
        throw new IOException(
            "Не удалось обработать данные Google Диска. Повторите синхронизацию.");
      }
    }
  }

  static String device(Library l) {
    String id = l.prefs.getString("device", null);
    if (id == null) {
      id = UUID.randomUUID().toString();
      l.prefs.edit().putString("device", id).apply();
    }
    return id;
  }

  static String hash(byte[] data) throws Exception {
    return Library.digest(new ByteArrayInputStream(data));
  }

  // Local and remote cloud state are bound to an immutable Drive user ID.
  // Never send books to a different Google account after silent authorization.
  static void exchange(Library l, DriveApi drive) throws Exception {
    JSONObject user = drive.user();
    String owner = user.optString("permissionId", "");
    if (owner.isEmpty() || !owner.equals(l.prefs.getString("driveOwner", owner)))
      throw new IOException("Выбран другой аккаунт Google. Сначала отключите прежнее подключение.");
    // A peer may replace its old catalog between files.list and files.get.
    // Retry a fresh listing once, before applying anything to the local library.
    try {
      exchangeSnapshot(l, drive, user);
    } catch (StaleCatalog gone) {
      exchangeSnapshot(l, drive, user);
    }
  }

  static final class StaleCatalog extends IOException {
    StaleCatalog() {
      super("Каталог на другом устройстве изменился. Повторите обмен позже.");
    }
  }

  static final class Snapshot {
    final JSONObject incoming = new JSONObject();
    final Map<String, String> books = new HashMap<>();
    final Map<String, Sync.Payload> fonts = new HashMap<>();
    final Set<String> devices = new HashSet<>();
    final Map<String, String> own = new LinkedHashMap<>();

    Snapshot(String prefix, DriveApi drive, List<JSONObject> files) throws Exception {
      this(prefix, drive, files, Collections.emptySet());
    }

    Snapshot(String prefix, DriveApi drive, List<JSONObject> files, Set<String> seen)
        throws Exception {
      devices.add(prefix);
      for (JSONObject file : files) {
        String name = file.getString("name"), id = file.getString("id");
        String digest = file.optString("sha256Checksum", "");
        if (name.matches("catalog-[a-f0-9-]{36}-[a-f0-9]{64}\\.json")) {
          if (!name.endsWith("-" + digest + ".json") || digest.length() != 64)
            throw new IOException("Повреждён индекс Google Диска");
          devices.add(name.substring(0, prefix.length()));
          if (name.startsWith(prefix)) own.put(id, name);
          if (seen.contains(name)) continue;
          JSONObject index;
          try {
            index = Sync.parse(drive.download(id), digest);
          } catch (DriveApi.MissingFile gone) {
            throw new StaleCatalog();
          }
          for (Iterator<String> it = index.keys(); it.hasNext(); ) {
            String key = it.next();
            incoming.put(
                key, Revisions.merge(incoming.optJSONObject(key), index.getJSONObject(key)));
          }
        } else if (name.matches("[a-f0-9]{64}\\.bin") && name.equals(digest + ".bin")) {
          books.put(digest, id);
        } else if (name.startsWith("font-") && digest.matches(Sync.BOOK)) {
          fonts.put(
              name.substring(5),
              new Sync.Payload() {
                public InputStream open(String k) throws Exception {
                  return drive.download(id);
                }

                public String checksum() {
                  return digest;
                }
              });
        }
      }
    }
  }

  static long latestBookmark(Library l, JSONObject incoming) throws Exception {
    // Local receipt time is recorded only for newly imported bookmarks.
    long created = 0;
    for (Iterator<String> it = incoming.keys(); it.hasNext(); ) {
      String id = it.next();
      if (!id.startsWith("mark-") || l.rows.has(id)) continue;
      JSONObject m = incoming.getJSONObject(id);
      if (!m.optBoolean("deleted") && "Закладка".equals(m.optString("type")))
        created = Math.max(created, m.optLong("at"));
    }
    return created;
  }

  static void recordReceipt(Library l, long created) {
    if (created > 0)
      l.prefs
          .edit()
          .putLong("driveBookmarkCreated", created)
          .putLong("driveBookmarkReceived", System.currentTimeMillis())
          .putBoolean(
              "receiptInteractive",
              l.ctx.getSystemService(android.os.PowerManager.class).isInteractive())
          .apply();
  }

  private static void exchangeSnapshot(Library l, DriveApi drive, JSONObject user)
      throws Exception {
    String owner = user.getString("permissionId");
    String prefix = "catalog-" + device(l) + "-";
    Snapshot snapshot = new Snapshot(prefix, drive, drive.list());
    JSONObject incoming = snapshot.incoming;
    Map<String, String> books = snapshot.books, own = snapshot.own;
    Map<String, Sync.Payload> fonts = snapshot.fonts;
    Set<String> devices = snapshot.devices;
    int[] received = {0};
    int sent = 0;
    long created = latestBookmark(l, incoming);
    Sync.merge(
        l,
        incoming,
        key -> {
          String id = books.get(key);
          if (id == null && incoming.getJSONObject(key).optBoolean("packed"))
            throw new IOException(
                "В Google Диске отсутствует файл книги. Проверьте копию на другом устройстве.");
          if (id == null) return null;
          received[0]++;
          return drive.download(id);
        },
        fonts);
    recordReceipt(l, created);
    JSONObject catalog = Sync.exportIndex(l);
    for (Iterator<String> it = catalog.keys(); it.hasNext(); ) {
      String key = it.next();
      if (!key.matches(Sync.BOOK)) continue;
      JSONObject row = catalog.getJSONObject(key);
      boolean local = l.rows.getJSONObject(key).getJSONArray("sources").length() > 0;
      if (!books.containsKey(key) && local) {
        drive.upload(key + ".bin", l.book(key), row.optLong("size", -1), key);
        sent++;
      }
      row.put("packed", local || books.containsKey(key));
    }
    for (File font : Sync.fonts(l)) {
      if (!fonts.containsKey(font.getName())) {
        String digest = Library.digest(new FileInputStream(font));
        drive.upload("font-" + font.getName(), new FileInputStream(font), font.length(), digest);
      }
    }
    byte[] data = catalog.toString().getBytes(StandardCharsets.UTF_8);
    if (data.length > Sync.MAX_INDEX) throw new IOException("Каталог превышает 64 МиБ");
    String digest = hash(data);
    String next = prefix + digest + ".json";
    boolean published = !own.containsValue(next);
    if (published) drive.uploadCatalog(next, data, digest);
    // Delete only our own superseded manifests after Drive verified the replacement.
    for (Map.Entry<String, String> old : own.entrySet())
      if (!old.getValue().equals(next)) drive.removeIndex(old.getKey());
    l.prefs
        .edit()
        .putInt("driveReceived", received[0])
        .putInt("driveSent", sent)
        .putInt("driveDevices", devices.size())
        .putBoolean("drivePublished", published)
        .putString("driveOwner", owner)
        .putString("driveEmail", user.optString("emailAddress", ""))
        .putString("cloud", TARGET)
        .remove("treeSync")
        .remove("error")
        .putLong("last", System.currentTimeMillis())
        .apply();
  }
}
