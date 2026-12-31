package io.github.baltowolf.freebookreader;

import android.content.*;
import android.net.*;
import android.os.PowerManager;
import androidx.core.content.ContextCompat;

// These signals are opportunistic. Android can defer them for cached processes.
// The persisted jobs are independent of this listener.
final class DriveWake extends BroadcastReceiver {
  private final Library library;
  private boolean listening;
  private ConnectivityManager.NetworkCallback callback;

  DriveWake(Library library) {
    this.library = library;
  }

  // Owned by Library.queue. No Activity references and no polling while asleep.
  void observe(boolean enabled) {
    if (!(library.ctx instanceof ReaderApp) || listening == enabled) return;
    Context ctx = library.ctx;
    ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
    if (!enabled) {
      ctx.unregisterReceiver(this);
      if (callback != null) cm.unregisterNetworkCallback(callback);
      callback = null;
      listening = false;
      return;
    }
    IntentFilter filter = new IntentFilter(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
    filter.addAction(Intent.ACTION_SCREEN_ON);
    filter.addAction(Intent.ACTION_USER_PRESENT);
    ContextCompat.registerReceiver(ctx, this, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
    listening = true;
    ConnectivityManager.NetworkCallback watch =
        new ConnectivityManager.NetworkCallback() {
          private Network usable;

          @Override
          public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
              onLost(network);
            } else if (!network.equals(usable)) {
              usable = network;
              signal();
            }
          }

          @Override
          public void onLost(Network network) {
            if (network.equals(usable)) usable = null;
          }
        };
    try {
      cm.registerDefaultNetworkCallback(watch);
      callback = watch;
    } catch (RuntimeException unavailable) {
      // The platform may reject a registration at its per-UID callback limit.
    }
  }

  @Override
  public void onReceive(Context context, Intent intent) {
    signal();
  }

  private void signal() {
    Library.queue.execute(
        () -> {
          if (listening && !library.ctx.getSystemService(PowerManager.class).isDeviceIdleMode())
            library.pulse.available();
        });
  }
}
