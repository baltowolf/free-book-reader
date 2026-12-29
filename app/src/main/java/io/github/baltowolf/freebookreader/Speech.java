package io.github.baltowolf.freebookreader;

import android.app.*;
import android.content.*;
import android.media.AudioAttributes;
import android.os.*;
import android.speech.tts.*;
import android.widget.Toast;
import java.util.*;

public class Speech extends Service {
  static volatile String content;
  private TextToSpeech engine;
  private final Handler h = new Handler(Looper.getMainLooper());
  private String text, title, token;
  private int start, end;
  private boolean paused, loaded;
  private PowerManager.WakeLock wake;
  private Intent options;

  @Override
  public IBinder onBind(Intent i) {
    return null;
  }

  @Override
  public void onCreate() {
    getSystemService(NotificationManager.class)
        .createNotificationChannel(
            new NotificationChannel("listen", "Чтение вслух", NotificationManager.IMPORTANCE_LOW));
    wake =
        getSystemService(PowerManager.class)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "reader:speech");
    wake.acquire(6 * 3600000L);
    engine =
        new TextToSpeech(
            this,
            status -> {
              if (status != TextToSpeech.SUCCESS) {
                error();
                return;
              }
              loaded = true;
              engine.setAudioAttributes(
                  new AudioAttributes.Builder()
                      .setUsage(AudioAttributes.USAGE_MEDIA)
                      .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                      .build());
              engine.setOnUtteranceProgressListener(
                  new UtteranceProgressListener() {
                    public void onStart(String id) {}

                    public void onError(String id) {
                      h.post(
                          () -> {
                            if (id.equals(token)) error();
                          });
                    }

                    public void onDone(String id) {
                      h.post(
                          () -> {
                            if (id.equals(token) && !paused) {
                              start = end;
                              next();
                            }
                          });
                    }
                  });
              if (options != null) begin();
            });
  }

  void error() {
    Toast.makeText(this, "Проверьте синтезатор речи и установленный язык", Toast.LENGTH_LONG)
        .show();
    stopSelf();
  }

  PendingIntent button(String action) {
    return PendingIntent.getService(
        this, 0, new Intent(this, Speech.class).setAction(action), PendingIntent.FLAG_IMMUTABLE);
  }

  void show() {
    startForeground(
        23,
        new Notification.Builder(this, "listen")
            .setSmallIcon(R.drawable.play)
            .setContentTitle(title)
            .setContentText(paused ? "На паузе" : "Чтение вслух")
            .setOngoing(true)
            .addAction(
                new Notification.Action.Builder(
                        null, paused ? "Продолжить" : "Пауза", button("toggle"))
                    .build())
            .addAction(new Notification.Action.Builder(null, "Завершить", button("stop")).build())
            .setStyle(new Notification.MediaStyle().setShowActionsInCompactView(0, 1))
            .build());
  }

  @Override
  public int onStartCommand(Intent i, int flags, int id) {
    if ("stop".equals(i.getAction())) stopSelf();
    else if ("toggle".equals(i.getAction())) {
      paused = !paused;
      if (paused) {
        token = null;
        engine.stop();
      } else next();
      show();
    } else {
      options = i;
      text = content;
      content = null;
      title = i.getStringExtra("title");
      paused = false;
      start = 0;
      show();
      h.removeCallbacksAndMessages(null);
      int timer = i.getIntExtra("timer", 0);
      if (timer > 0) h.postDelayed(this::stopSelf, timer * 60000L);
      if (loaded) begin();
    }
    return START_NOT_STICKY;
  }

  void begin() {
    String lang = options.getStringExtra("lang");
    if (lang != null && !lang.isEmpty() && engine.setLanguage(Locale.forLanguageTag(lang)) < 0) {
      error();
      return;
    }
    Set<Voice> voices = engine.getVoices();
    if (voices != null && lang != null) {
      Locale locale = Locale.forLanguageTag(lang);
      Voice offline = null;
      for (Voice candidate : voices) {
        if (!candidate.getLocale().getLanguage().equals(locale.getLanguage())
            || candidate.isNetworkConnectionRequired()
            || candidate.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))
          continue;
        if (offline == null || candidate.getQuality() > offline.getQuality()) offline = candidate;
      }
      if (offline != null) engine.setVoice(offline);
    }
    engine.setSpeechRate(options.getFloatExtra("rate", 1));
    next();
  }

  void next() {
    if (text == null || start >= text.length()) {
      stopSelf();
      return;
    }
    end = Math.min(start + 480, text.length());
    if (end < text.length()) {
      int pos = Math.max(text.lastIndexOf(". ", end - 1), text.lastIndexOf('\n', end - 1));
      if (pos <= start) pos = text.lastIndexOf(' ', end - 1);
      if (pos > start) end = pos + 1;
    }
    token = UUID.randomUUID().toString();
    if (engine.speak(text.substring(start, end), TextToSpeech.QUEUE_FLUSH, null, token)
        == TextToSpeech.ERROR) error();
  }

  @Override
  public void onDestroy() {
    token = null;
    h.removeCallbacksAndMessages(null);
    if (engine != null) {
      engine.stop();
      engine.shutdown();
    }
    if (wake.isHeld()) wake.release();
    super.onDestroy();
  }
}
