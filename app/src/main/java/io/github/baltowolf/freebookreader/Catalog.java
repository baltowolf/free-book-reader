package io.github.baltowolf.freebookreader;

import android.database.*;
import android.database.sqlite.*;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

// Keep library.json untouched for recovery after the one-time 0.1.0 import.
// A page turn only changes a single row. Bulk replacements are transactions.
final class Catalog {
  private final SQLiteDatabase db;
  private static final String UPSERT = "INSERT OR REPLACE INTO entries(id,record) VALUES(?,?)";

  Catalog(File directory) throws Exception {
    db = SQLiteDatabase.openOrCreateDatabase(new File(directory, "catalog.db"), null);
    if (db.getVersion() == 0) {
      AtomicFile legacy = new AtomicFile(new File(directory, "library.json"));
      JSONObject rows;
      try {
        rows = new JSONObject(new String(legacy.readFully(), StandardCharsets.UTF_8));
      } catch (FileNotFoundException empty) {
        rows = new JSONObject();
      }
      db.beginTransaction();
      try {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS entries(id TEXT PRIMARY KEY NOT NULL, record TEXT NOT"
                + " NULL)");
        insert(rows);
        db.setVersion(1);
        db.setTransactionSuccessful();
      } finally {
        db.endTransaction();
      }
    }
  }

  JSONObject load() throws Exception {
    JSONObject data = new JSONObject();
    try (Cursor reader = db.rawQuery("SELECT id,record FROM entries ORDER BY rowid", null)) {
      while (reader.moveToNext())
        data.put(reader.getString(0), new JSONObject(reader.getString(1)));
    }
    return data;
  }

  void put(String id, JSONObject row) {
    db.execSQL(UPSERT, new Object[] {id, row.toString()});
  }

  void replace(JSONObject rows) throws Exception {
    db.beginTransaction();
    try {
      db.delete("entries", null, null);
      insert(rows);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
  }

  private void insert(JSONObject rows) throws Exception {
    try (SQLiteStatement write = db.compileStatement(UPSERT)) {
      for (Iterator<String> it = rows.keys(); it.hasNext(); ) {
        String id = it.next();
        write.bindString(1, id);
        write.bindString(2, rows.getJSONObject(id).toString());
        write.executeInsert();
      }
    }
  }
}
