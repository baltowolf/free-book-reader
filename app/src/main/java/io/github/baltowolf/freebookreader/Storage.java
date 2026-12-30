package io.github.baltowolf.freebookreader;

import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.*;
import android.os.storage.*;
import android.provider.Settings;
import java.io.*;
import java.util.*;

final class Storage {
  static boolean allowed(Context c) {
    if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
    return c.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
        == PackageManager.PERMISSION_GRANTED;
  }

  static void request(Activity a) {
    if (Build.VERSION.SDK_INT >= 30) {
      Intent i =
          new Intent(
              Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
              Uri.parse("package:" + a.getPackageName()));
      try {
        a.startActivity(i);
      } catch (ActivityNotFoundException e) {
        a.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
      }
    } else
      a.requestPermissions(
          new String[] {
            android.Manifest.permission.READ_EXTERNAL_STORAGE,
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE
          },
          91);
  }

  static Set<File> volumes(Context c) {
    Set<File> roots = new LinkedHashSet<>();
    if (!allowed(c)) return roots;
    if (Build.VERSION.SDK_INT >= 30) {
      for (StorageVolume volume : c.getSystemService(StorageManager.class).getStorageVolumes()) {
        File root = volume.getDirectory();
        if (root != null && root.canRead()) roots.add(root);
      }
    } else roots.add(Environment.getExternalStorageDirectory());
    return roots;
  }

  static boolean shared(Context c, File f) throws IOException {
    String path = f.getCanonicalPath();
    for (File root : volumes(c)) {
      String base = root.getCanonicalPath() + "/";
      if (path.startsWith(base) && !path.startsWith(base + "Android/")) return true;
    }
    return false;
  }

  static boolean skip(File f, File parent) throws IOException {
    return f.isHidden()
        || f.getName().equalsIgnoreCase("Android")
        || !f.getCanonicalFile().getParentFile().equals(parent.getCanonicalFile());
  }

  // A provider URI and a direct path may refer to exactly the same document.
  static String identity(String uri) {
    Uri u = Uri.parse(uri);
    if ("file".equals(u.getScheme())) return u.getPath();
    if ("com.android.externalstorage.documents".equals(u.getAuthority())) {
      String id = u.getLastPathSegment();
      if (id != null && id.contains(":")) {
        String[] parts = id.split(":", 2);
        return ("primary".equalsIgnoreCase(parts[0])
                ? Environment.getExternalStorageDirectory().getPath()
                : "/storage/" + parts[0])
            + "/"
            + parts[1];
      }
    }
    return uri;
  }
}
