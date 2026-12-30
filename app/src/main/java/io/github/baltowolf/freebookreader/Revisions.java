package io.github.baltowolf.freebookreader;

import java.util.*;
import org.json.*;

// Per-field timestamps keep progress independent of catalog edits made on another device.
final class Revisions {
  private static final Set<String> LOCAL =
      new HashSet<>(
          Arrays.asList(
              "sources",
              "id",
              "changed",
              "clocks",
              "name",
              "size",
              "modified",
              "indexed",
              "hasCover",
              "inspected",
              "packed",
              "sample"));
  static final Set<String> POSITION =
      new HashSet<>(
          Arrays.asList(
              "page",
              "read",
              "offset",
              "percent",
              "history",
              "member",
              "positions",
              "verticalOffset",
              "zoom",
              "crop",
              "modeText"));

  static long time(JSONObject row, String field) {
    if (row == null || !row.has(field)) return 0;
    JSONObject stamps = row.optJSONObject("clocks");
    if (stamps != null && stamps.has(field)) return stamps.optLong(field);
    if (POSITION.contains(field)) return row.optLong("read", row.optLong("changed"));
    return row.optLong("changed");
  }

  static void stamp(JSONObject before, JSONObject next) throws Exception {
    long now =
        Math.max(System.currentTimeMillis(), before == null ? 1 : before.optLong("changed") + 1);
    JSONObject stamps = new JSONObject();
    for (Iterator<String> it = next.keys(); it.hasNext(); ) {
      String key = it.next();
      if (LOCAL.contains(key)) continue;
      boolean same =
          before != null
              && before.has(key)
              && String.valueOf(before.opt(key)).equals(String.valueOf(next.opt(key)));
      stamps.put(key, same ? time(before, key) : now);
    }
    next.put("clocks", stamps).put("changed", now);
  }

  static JSONObject merge(JSONObject local, JSONObject remote) throws Exception {
    if (local == null) return remote;
    JSONObject result = new JSONObject(local.toString());
    if (remote.optString("id").startsWith("mark-")) {
      long delta = Long.compare(remote.optLong("changed"), local.optLong("changed"));
      if (delta != 0) return delta > 0 ? remote : result;
      // Concurrent removal must win even if both devices wrote in the same millisecond.
      if (remote.optBoolean("deleted") != local.optBoolean("deleted"))
        return remote.optBoolean("deleted") ? remote : result;
      return remote.toString().compareTo(local.toString()) > 0 ? remote : result;
    }
    JSONObject clocks = new JSONObject();
    Set<String> keys = new TreeSet<>();
    for (Iterator<String> it = local.keys(); it.hasNext(); ) keys.add(it.next());
    for (Iterator<String> it = remote.keys(); it.hasNext(); ) keys.add(it.next());
    for (String key : keys) {
      if (LOCAL.contains(key)) continue;
      long a = time(local, key), b = time(remote, key);
      boolean win =
          !local.has(key)
              || b > a
              || (a == b
                  && remote.has(key)
                  && String.valueOf(remote.opt(key)).compareTo(String.valueOf(local.opt(key))) > 0);
      if (POSITION.contains(key))
        win =
            remote.optLong("read") > local.optLong("read")
                || remote.optLong("read") == local.optLong("read") && win;
      if (Arrays.asList("title", "author", "series", "description", "lang").contains(key)
          && local.optBoolean("edited") != remote.optBoolean("edited"))
        win = remote.optBoolean("edited");
      if (win && remote.has(key)) result.put(key, remote.get(key));
      clocks.put(key, win ? b : a);
    }
    return result
        .put("clocks", clocks)
        .put("changed", Math.max(local.optLong("changed"), remote.optLong("changed")));
  }
}
