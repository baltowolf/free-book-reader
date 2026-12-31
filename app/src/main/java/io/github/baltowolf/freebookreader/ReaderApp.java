package io.github.baltowolf.freebookreader;

import android.app.Application;

public final class ReaderApp extends Application {
  private Library library;
  private boolean affectedProvider;

  // Call only after a WebView exists. Background jobs must not load Chromium.
  void readerCreated() {
    if (android.os.Build.VERSION.SDK_INT != 37
        || !"x86_64".equals(android.os.Build.SUPPORTED_ABIS[0])) return;
    android.content.pm.PackageInfo provider = android.webkit.WebView.getCurrentWebViewPackage();
    affectedProvider =
        provider != null
            && "com.google.android.webview".equals(provider.packageName)
            && "149.0.7827.5".equals(provider.versionName);
  }

  @Override
  public void onTrimMemory(int level) {
    // This provider crashes in its application callback at BACKGROUND even
    // after WebView.destroy(). Keep the UI-hidden notification and explicitly
    // release idle views in Main. Do not change trim levels on other builds.
    super.onTrimMemory(
        affectedProvider && level >= TRIM_MEMORY_BACKGROUND ? TRIM_MEMORY_UI_HIDDEN : level);
  }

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
