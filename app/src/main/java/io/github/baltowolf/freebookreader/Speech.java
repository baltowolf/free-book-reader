package io.github.baltowolf.freebookreader;

import android.app.*;
import android.content.*;
import android.media.*;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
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
  private MediaSession media;
  private AudioManager manager;
  private AudioFocusRequest focus;
  private boolean resumeOnGain;
  private final BroadcastReceiver unplug =
      new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
          pause(false);
        }
      };

  private void pause(boolean temporary) {
    if (options == null || paused) return;
    paused = true;
    resumeOnGain = temporary;
    token = null;
    engine.stop();
    show();
    if (wake.isHeld()) wake.release();
    if (!temporary) manager.abandonAudioFocusRequest(focus);
  }

  private void resume() {
    if (!paused || options == null) return;
    if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return;
    resumeOnGain = false;
    paused = false;
    if (!wake.isHeld()) wake.acquire(6 * 3600000L);
    if (loaded) next();
    show();
  }

  private void skip(int direction) {
    if (text == null || text.isEmpty()) return;
    if (direction > 0) start = Math.max(end, Math.min(text.length(), start + 1));
    else start = Math.max(0, text.lastIndexOf(". ", Math.max(0, start - 4)) + 1);
    if (start > 0 && text.charAt(start - 1) == '.' && start < text.length()) start++;
    end = start;
    token = null;
    engine.stop();
    if (!paused && loaded) next();
  }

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
    manager = getSystemService(AudioManager.class);
    focus =
        new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(
                change -> {
                  if (change == AudioManager.AUDIOFOCUS_GAIN) {
                    if (resumeOnGain) resume();
                  } else pause(change != AudioManager.AUDIOFOCUS_LOSS);
                })
            .build();
    media = new MediaSession(this, "Free Book Reader");
    media.setCallback(
        new MediaSession.Callback() {
          @Override
          public void onPause() {
            pause(false);
          }

          @Override
          public void onPlay() {
            resume();
          }

          @Override
          public void onStop() {
            stopSelf();
          }

          @Override
          public void onSkipToNext() {
            skip(1);
          }

          @Override
          public void onSkipToPrevious() {
            skip(-1);
          }
        });
    media.setActive(true);
    androidx.core.content.ContextCompat.registerReceiver(
        this,
        unplug,
        new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
        androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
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

                    // Required abstract callback on UtteranceProgressListener.
                    @Deprecated
                    public void onError(String id) {
                      onError(id, TextToSpeech.ERROR);
                    }

                    @Override
                    public void onError(String id, int code) {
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
    media.setMetadata(
        new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).build());
    media.setPlaybackState(
        new PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PAUSE
                    | PlaybackState.ACTION_PLAY
                    | PlaybackState.ACTION_PLAY_PAUSE
                    | PlaybackState.ACTION_STOP
                    | PlaybackState.ACTION_SKIP_TO_NEXT
                    | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            .setState(
                paused ? PlaybackState.STATE_PAUSED : PlaybackState.STATE_PLAYING,
                PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                paused ? 0 : 1)
            .build());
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
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    new Intent(this, Main.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE))
            .setStyle(
                new Notification.MediaStyle()
                    .setMediaSession(media.getSessionToken())
                    .setShowActionsInCompactView(0, 1))
            .build());
  }

  @Override
  public int onStartCommand(Intent i, int flags, int id) {
    if ("stop".equals(i.getAction())) stopSelf();
    else if ("toggle".equals(i.getAction())) {
      if (paused) resume();
      else pause(false);
    } else {
      options = i;
      text = content;
      content = null;
      title = i.getStringExtra("title");
      paused = false;
      token = null;
      engine.stop();
      resumeOnGain = false;
      start = 0;
      end = 0;
      if (!wake.isHeld()) wake.acquire(6 * 3600000L);
      show();
      if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
        pause(false);
        return START_NOT_STICKY;
      }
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
    if (paused) return;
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
    media.setActive(false);
    media.release();
    manager.abandonAudioFocusRequest(focus);
    unregisterReceiver(unplug);
    if (wake.isHeld()) wake.release();
    super.onDestroy();
  }
}
