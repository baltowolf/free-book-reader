package io.github.baltowolf.freebookreader;

import android.app.Application;

public final class ReaderApp extends Application {
  private Library library;

  synchronized Library library() {
    if (library == null) library = new Library(this);
    return library;
  }
}
