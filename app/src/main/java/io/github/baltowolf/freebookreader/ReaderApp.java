package io.github.baltowolf.freebookreader;

import android.app.Application;

public final class ReaderApp extends Application {
  private Library library;
  final java.util.Set<Main> visible = new java.util.HashSet<>();

  void notifySync() {
    new android.os.Handler(getMainLooper())
        .post(
            () -> {
              for (Main activity : visible) activity.syncCompleted();
            });
  }

  synchronized Library library() {
    if (library == null) library = new Library(this);
    return library;
  }
}
