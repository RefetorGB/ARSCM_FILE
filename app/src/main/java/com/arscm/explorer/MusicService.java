package com.arscm.explorer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Фоновое воспроизведение музыки: плейлист, перемешивание, повтор,
 * уведомление с кнопками, экран блокировки и кнопки наушников (MediaSession).
 */
@SuppressWarnings("deprecation")
public class MusicService extends Service implements MediaPlayer.OnCompletionListener,
        AudioManager.OnAudioFocusChangeListener {

    public static final String A_PLAY = "com.arscm.explorer.PLAY";
    public static final String A_TOGGLE = "com.arscm.explorer.TOGGLE";
    public static final String A_NEXT = "com.arscm.explorer.NEXT";
    public static final String A_PREV = "com.arscm.explorer.PREV";
    public static final String A_STOP = "com.arscm.explorer.STOP";

    public static final int REPEAT_OFF = 0, REPEAT_ALL = 1, REPEAT_ONE = 2;

    private static final String CHANNEL = "music";
    private static final int NOTIF_ID = 42;

    public interface Listener {
        void onMusicState();
    }

    private static MusicService instance;

    public static MusicService get() {
        return instance;
    }

    /** Запустить плейлист с позиции index. */
    public static void start(Context c, ArrayList<String> list, int index) {
        Intent i = new Intent(c, MusicService.class).setAction(A_PLAY)
                .putStringArrayListExtra("list", list).putExtra("index", index);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    public final List<String> playlist = new ArrayList<>();
    public int index = -1;
    public boolean shuffle;
    public int repeat = REPEAT_ALL;
    public String title = "", artist = "", album = "";
    public Bitmap art;

    private final List<Listener> listeners = new ArrayList<>();
    private final Random rnd = new Random();
    private MediaPlayer mp;
    private AudioManager am;
    private MediaSession session;
    private boolean resumeOnFocus, noisyRegistered, foreground;

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction())) pause(); // наушники отключены
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Музыка", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
        session = new MediaSession(this, "ARSCM");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { resume(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { next(true); }
            @Override public void onSkipToPrevious() { prev(); }
            @Override public void onStop() { stopAll(); }
            @Override public void onSeekTo(long pos) { seekTo((int) pos); }
        });
        session.setActive(true);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent != null ? intent.getAction() : null;
        if (A_PLAY.equals(a)) {
            ArrayList<String> list = intent.getStringArrayListExtra("list");
            if (list != null && !list.isEmpty()) {
                playlist.clear();
                playlist.addAll(list);
                // для startForegroundService нужно сразу показать уведомление
                title = Utils.fileName(list.get(Math.max(0, Math.min(intent.getIntExtra("index", 0), list.size() - 1))));
                updateNotification(true);
                play(intent.getIntExtra("index", 0));
            }
        } else if (A_TOGGLE.equals(a)) {
            toggle();
        } else if (A_NEXT.equals(a)) {
            next(true);
        } else if (A_PREV.equals(a)) {
            prev();
        } else if (A_STOP.equals(a)) {
            stopAll();
        } else if (playlist.isEmpty()) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ------------------------------------------------------------ слушатели

    public void addListener(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void changed() {
        for (Listener l : new ArrayList<>(listeners)) l.onMusicState();
        updateSession();
        updateNotification(false);
    }

    // ------------------------------------------------------------ воспроизведение

    public void play(int i) {
        if (playlist.isEmpty()) return;
        if (i < 0 || i >= playlist.size()) i = 0;
        index = i;
        release();
        String path = playlist.get(i);
        loadMeta(path);
        try {
            mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK); // играть с выключенным экраном
            mp.setDataSource(path);
            mp.setOnCompletionListener(this);
            mp.prepare();
        } catch (Exception e) {
            release();
            Toast.makeText(this, "Не удалось воспроизвести: " + Utils.fileName(path), Toast.LENGTH_SHORT).show();
            changed();
            return;
        }
        resume();
    }

    public void resume() {
        if (mp == null) {
            if (index >= 0) play(index);
            return;
        }
        if (am.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
                != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return;
        mp.setVolume(1f, 1f);
        mp.start();
        if (!noisyRegistered) {
            registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
            noisyRegistered = true;
        }
        changed();
    }

    public void pause() {
        if (mp != null && mp.isPlaying()) mp.pause();
        changed();
    }

    public void toggle() {
        if (isPlaying()) pause();
        else resume();
    }

    public void next(boolean user) {
        if (playlist.isEmpty()) return;
        int n;
        if (shuffle && playlist.size() > 1) {
            do n = rnd.nextInt(playlist.size()); while (n == index);
        } else {
            n = index + 1;
            if (n >= playlist.size()) {
                if (repeat == REPEAT_OFF && !user) {
                    pause();
                    if (mp != null) mp.seekTo(0);
                    return;
                }
                n = 0;
            }
        }
        play(n);
    }

    public void prev() {
        if (playlist.isEmpty()) return;
        if (position() > 3000) {
            seekTo(0);
            return;
        }
        int n = index - 1;
        if (n < 0) n = playlist.size() - 1;
        play(n);
    }

    public void seekTo(int ms) {
        if (mp != null) mp.seekTo(ms);
        changed();
    }

    public boolean isPlaying() {
        try {
            return mp != null && mp.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    public int position() {
        try {
            return mp != null ? mp.getCurrentPosition() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    public int duration() {
        try {
            return mp != null ? mp.getDuration() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    public void cycleRepeat() {
        repeat = (repeat + 1) % 3;
        changed();
    }

    public void toggleShuffle() {
        shuffle = !shuffle;
        changed();
    }

    @Override
    public void onCompletion(MediaPlayer p) {
        if (repeat == REPEAT_ONE) {
            p.seekTo(0);
            p.start();
        } else {
            next(false);
        }
    }

    @Override
    public void onAudioFocusChange(int change) {
        switch (change) {
            case AudioManager.AUDIOFOCUS_LOSS:
                resumeOnFocus = false;
                pause();
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT: // звонок и т.п.
                resumeOnFocus = isPlaying();
                pause();
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                if (mp != null) mp.setVolume(0.3f, 0.3f);
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                if (mp != null) mp.setVolume(1f, 1f);
                if (resumeOnFocus) {
                    resumeOnFocus = false;
                    resume();
                }
                break;
        }
    }

    private void loadMeta(String path) {
        title = Utils.baseName(path);
        artist = "Неизвестный исполнитель";
        album = "";
        art = null;
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(path);
            String t = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
            String ar = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
            String al = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
            if (t != null && !t.trim().isEmpty()) title = t.trim();
            if (ar != null && !ar.trim().isEmpty()) artist = ar.trim();
            if (al != null) album = al.trim();
            byte[] pic = r.getEmbeddedPicture();
            if (pic != null) art = Utils.decodeSampled(pic, 512);
        } catch (Throwable ignored) {
        } finally {
            try {
                r.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private void release() {
        if (mp != null) {
            try {
                mp.release();
            } catch (Exception ignored) {
            }
            mp = null;
        }
    }

    public void stopAll() {
        release();
        am.abandonAudioFocus(this);
        if (noisyRegistered) {
            try {
                unregisterReceiver(noisy);
            } catch (Exception ignored) {
            }
            noisyRegistered = false;
        }
        playlist.clear();
        index = -1;
        for (Listener l : new ArrayList<>(listeners)) l.onMusicState();
        stopForeground(true);
        foreground = false;
        stopSelf();
    }

    @Override
    public void onDestroy() {
        release();
        if (noisyRegistered) {
            try {
                unregisterReceiver(noisy);
            } catch (Exception ignored) {
            }
        }
        am.abandonAudioFocus(this);
        session.release();
        instance = null;
        super.onDestroy();
    }

    // ------------------------------------------------------------ MediaSession / уведомление

    private void updateSession() {
        MediaMetadata.Builder mb = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, duration());
        if (art != null) mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
        session.setMetadata(mb.build());
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                        | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP)
                .setState(isPlaying() ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, position(), 1f)
                .build());
    }

    private PendingIntent action(String a, int code) {
        return PendingIntent.getService(this, code, new Intent(this, MusicService.class).setAction(a),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void updateNotification(boolean force) {
        if (playlist.isEmpty() && !force) return;
        boolean playing = isPlaying();
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MusicActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        b.setSmallIcon(R.drawable.ic_stat_music)
                .setContentTitle(title)
                .setContentText(artist)
                .setContentIntent(open)
                .setDeleteIntent(action(A_STOP, 4))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(playing)
                .setShowWhen(false)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_n_prev), "Назад", action(A_PREV, 1)).build())
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, playing ? R.drawable.ic_n_pause : R.drawable.ic_n_play),
                        playing ? "Пауза" : "Играть", action(A_TOGGLE, 2)).build())
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_n_next), "Вперёд", action(A_NEXT, 3)).build())
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        if (art != null) b.setLargeIcon(art);
        Notification n = b.build();
        try {
            if (playing || force) {
                startForeground(NOTIF_ID, n);
                foreground = true;
            } else {
                if (foreground) {
                    stopForeground(false); // на паузе уведомление можно смахнуть
                    foreground = false;
                }
                ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTIF_ID, n);
            }
        } catch (Exception e) {
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTIF_ID, n);
        }
    }
}
