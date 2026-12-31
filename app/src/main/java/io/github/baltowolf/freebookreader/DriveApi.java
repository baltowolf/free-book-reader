package io.github.baltowolf.freebookreader;

import android.net.Uri;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

// Native-only Drive v3 transport. Never give the WebView a token, upload URL or response body.
final class DriveApi {
  static final String API = "https://www.googleapis.com/drive/v3/";
  static final String UPLOAD = "https://www.googleapis.com/upload/drive/v3/files";
  static final int CHUNK = 4 * 1024 * 1024;

  interface Connector {
    HttpURLConnection connect(URL url) throws IOException;
  }

  private final Connector connector;
  private final String token;

  static final class MissingFile extends IOException {
    MissingFile() {
      super("Файл Google Диска больше не доступен (HTTP 404).");
    }
  }

  static class Unauthorized extends IOException {
    Unauthorized() {
      super("Google отклонил доступ. Повторите вход.");
    }
  }

  DriveApi(String token) {
    this(token, url -> (HttpURLConnection) url.openConnection());
  }

  DriveApi(String token, Connector connector) {
    this.token = token;
    this.connector = connector;
  }

  private HttpURLConnection request(
      String url, String method, byte[] body, int length, String mime, String range, long total)
      throws IOException {
    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    URL dest = URI.create(url).toURL();
    if (!"https".equals(dest.getProtocol())
        || !"www.googleapis.com".equals(dest.getHost())
        || dest.getPort() != -1
        || dest.getUserInfo() != null
        || !(dest.getPath().startsWith("/drive/v3/")
            || dest.getPath().equals("/upload/drive/v3/files"))) {
      throw new IOException("Недопустимый адрес Google Диска");
    }
    HttpURLConnection conn = connector.connect(dest);
    try {
      conn.setInstanceFollowRedirects(false);
      conn.setConnectTimeout(15000);
      conn.setReadTimeout(60000);
      conn.setUseCaches(false);
      conn.setRequestMethod(method);
      conn.setRequestProperty("Authorization", "Bearer " + token);
      conn.setRequestProperty("Accept-Encoding", "identity");
      if (body != null) {
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(length);
        conn.setRequestProperty("Content-Type", mime);
        if (range != null) conn.setRequestProperty("Content-Range", range);
        else if (total >= 0) {
          conn.setRequestProperty("X-Upload-Content-Type", "application/octet-stream");
          conn.setRequestProperty("X-Upload-Content-Length", Long.toString(total));
        }
        try (OutputStream out = conn.getOutputStream()) {
          out.write(body, 0, length);
        }
      }
      int status = conn.getResponseCode();
      if (status == 401) throw new Unauthorized();
      if (status == 404 && "GET".equals(method)) throw new MissingFile();
      if (status == 403)
        throw new IOException(
            "Google Диск отказал в доступе. Проверьте разрешение и свободное место.");
      if (status == 429 || status >= 500)
        throw new IOException("Google Диск временно недоступен. Повторите позже.");
      if (status != 200 && status != 201 && status != 204 && !(status == 308 && range != null))
        throw new IOException("Ошибка Google Диска (HTTP " + status + ")");
      return conn;
    } catch (IOException | RuntimeException e) {
      conn.disconnect();
      throw e;
    }
  }

  private static InputStream stream(HttpURLConnection conn) throws IOException {
    try {
      return new FilterInputStream(conn.getInputStream()) {
        @Override
        public void close() throws IOException {
          try {
            super.close();
          } finally {
            conn.disconnect();
          }
        }
      };
    } catch (IOException e) {
      conn.disconnect();
      throw e;
    }
  }

  private static JSONObject json(HttpURLConnection conn) throws Exception {
    try (InputStream in = stream(conn);
        ByteArrayOutputStream data = new ByteArrayOutputStream()) {
      byte[] buf = new byte[16384];
      int n;
      while ((n = in.read(buf)) != -1) {
        if (data.size() + n > 8 * 1024 * 1024)
          throw new IOException("Слишком большой ответ Google Диска");
        data.write(buf, 0, n);
      }
      return new JSONObject(data.toString("UTF-8"));
    }
  }

  private JSONObject get(String path) throws Exception {
    return json(request(API + path, "GET", null, 0, null, null, 0));
  }

  JSONObject user() throws Exception {
    return get("about?fields=user(permissionId,emailAddress)").getJSONObject("user");
  }

  List<JSONObject> list() throws Exception {
    List<JSONObject> result = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    String page = "";
    do {
      if (!seen.add(page)) throw new IOException("Не удалось прочитать все страницы каталога");
      JSONObject batch =
          get(
              "files?spaces=appDataFolder&pageSize=1000&q=trashed%3Dfalse&fields=nextPageToken,incompleteSearch,files(id,name,size,sha256Checksum)"
                  + (page.isEmpty() ? "" : "&pageToken=" + Uri.encode(page)));
      if (batch.optBoolean("incompleteSearch"))
        throw new IOException("Неполный список Google Диска");
      JSONArray files = batch.getJSONArray("files");
      for (int i = 0; i < files.length(); i++) result.add(files.getJSONObject(i));
      page = batch.optString("nextPageToken", "");
    } while (!page.isEmpty());
    return result;
  }

  private static String path(String id) throws IOException {
    if (!id.matches("[A-Za-z0-9_-]+")) throw new IOException("Неверный ID файла");
    return API + "files/" + id;
  }

  InputStream download(String id) throws IOException {
    return stream(request(path(id) + "?alt=media", "GET", null, 0, null, null, 0));
  }

  void removeIndex(String id) throws IOException {
    request(path(id), "DELETE", null, 0, null, null, 0).disconnect();
  }

  // One round trip for small immutable indexes. Large payloads retain
  // resumable chunking. Do not remove any previous index before verification.
  void uploadCatalog(String name, byte[] content, String hash) throws Exception {
    if (content.length > 1024 * 1024) {
      upload(name, new ByteArrayInputStream(content), content.length, hash);
      return;
    }
    String boundary = "fbr_" + UUID.randomUUID();
    String metadata =
        new JSONObject()
            .put("name", name)
            .put("parents", new JSONArray().put("appDataFolder"))
            .toString();
    ByteArrayOutputStream body = new ByteArrayOutputStream(content.length + 512);
    body.write(
        ("--"
                + boundary
                + "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n"
                + metadata
                + "\r\n--"
                + boundary
                + "\r\nContent-Type: application/octet-stream\r\n\r\n")
            .getBytes(StandardCharsets.UTF_8));
    body.write(content);
    body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
    JSONObject result =
        json(
            request(
                UPLOAD + "?uploadType=multipart&fields=id,sha256Checksum,size",
                "POST",
                body.toByteArray(),
                body.size(),
                "multipart/related; boundary=" + boundary,
                null,
                -1));
    if (result.optString("id").isEmpty()
        || result.optLong("size", -1) != content.length
        || !hash.equalsIgnoreCase(result.optString("sha256Checksum")))
      throw new IOException("Не удалось подтвердить загрузку каталога");
  }

  // Session URI stays in memory. An interrupted job retries missing files on the next run.
  void upload(String name, InputStream source, long size, String hash) throws Exception {
    try (InputStream input = source) {
      if (size < 0) throw new IOException("Неизвестный размер файла");
      byte[] meta =
          new JSONObject()
              .put("name", name)
              .put("parents", new JSONArray().put("appDataFolder"))
              .toString()
              .getBytes(StandardCharsets.UTF_8);
      HttpURLConnection init =
          request(
              UPLOAD + "?uploadType=resumable&fields=id,sha256Checksum,size",
              "POST",
              meta,
              meta.length,
              "application/json; charset=UTF-8",
              null,
              size);
      String session = init.getHeaderField("Location");
      init.disconnect();
      if (session == null || !session.startsWith(UPLOAD + "?"))
        throw new IOException("Google Диск не открыл загрузку");
      byte[] buf = new byte[(int) Math.min(size, CHUNK)];
      DataInputStream reader = new DataInputStream(input);
      long offset = 0;
      do {
        int n = (int) Math.min(size - offset, buf.length);
        reader.readFully(buf, 0, n);
        long end = offset + n;
        if (end == size && input.read() != -1)
          throw new IOException("Размер книги изменился. Обновите библиотеку.");
        HttpURLConnection conn =
            request(
                session,
                "PUT",
                buf,
                n,
                "application/octet-stream",
                size == 0 ? "bytes */0" : "bytes " + offset + "-" + (end - 1) + "/" + size,
                size);
        if (conn.getResponseCode() == 308) {
          String acknowledged = conn.getHeaderField("Range");
          conn.disconnect();
          if (end == size || !("bytes=0-" + (end - 1)).equals(acknowledged))
            throw new IOException("Передан неполный фрагмент. Повторите синхронизацию.");
        } else {
          JSONObject uploaded = json(conn);
          if (end != size
              || uploaded.optLong("size", -1) != size
              || !hash.equalsIgnoreCase(uploaded.optString("sha256Checksum")))
            throw new IOException(
                "Контрольная сумма на Google Диске не совпала. Обновите библиотеку.");
          return;
        }
        offset = end;
      } while (offset < size);
    }
  }
}
