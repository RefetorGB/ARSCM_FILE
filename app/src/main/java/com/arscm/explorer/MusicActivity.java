package com.arscm.explorer;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;

import com.google.android.material.floatingactionbutton.FloatingActionButton;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Экран музыкального плеера. Само воспроизведение — в MusicService (играет в фоне). */
public class MusicActivity extends BaseActivity implements MusicService.Listener {

    /** list == null — просто открыть текущее воспроизведение. */
    public static void open(Activity a, ArrayList<String> list, int index) {
        if (list != null && !list.isEmpty()) MusicService.start(a, list, index);
        a.startActivity(new Intent(a, MusicActivity.class));
    }

    private ImageView art;
    private TextView title, artist, pos, dur;
    private SeekBar seek;
    private FloatingActionButton play;
    private ImageButton shuffle, repeat;
    private RowAdapter adapter;
    private ListView playlist;
    private MusicService bound;
    private boolean dragging;
    private int shownIndex = -2, shownSize = -1;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            MusicService s = MusicService.get();
            if (s != bound) {
                if (bound != null) bound.removeListener(MusicActivity.this);
                bound = s;
                if (s != null) s.addListener(MusicActivity.this);
                onMusicState();
            }
            if (s != null && !dragging) {
                int d = s.duration();
                seek.setMax(Math.max(1, d));
                seek.setProgress(s.position());
                pos.setText(fmt(s.position()));
                dur.setText(fmt(d));
            }
            ui.postDelayed(this, 300);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_music);
        setTitle("Музыка");
        art = findViewById(R.id.art);
        title = findViewById(R.id.title);
        artist = findViewById(R.id.artist);
        pos = findViewById(R.id.pos);
        dur = findViewById(R.id.dur);
        seek = findViewById(R.id.seek);
        play = findViewById(R.id.play);
        shuffle = findViewById(R.id.shuffle);
        repeat = findViewById(R.id.repeat);
        playlist = findViewById(R.id.playlist);
        title.setSelected(true); // бегущая строка
        adapter = new RowAdapter(this);
        playlist.setAdapter(adapter);

        play.setOnClickListener(v -> { MusicService s = MusicService.get(); if (s != null) s.toggle(); });
        findViewById(R.id.next).setOnClickListener(v -> { MusicService s = MusicService.get(); if (s != null) s.next(true); });
        findViewById(R.id.prev).setOnClickListener(v -> { MusicService s = MusicService.get(); if (s != null) s.prev(); });
        shuffle.setOnClickListener(v -> { MusicService s = MusicService.get(); if (s != null) s.toggleShuffle(); });
        repeat.setOnClickListener(v -> { MusicService s = MusicService.get(); if (s != null) s.cycleRepeat(); });
        playlist.setOnItemClickListener((p, v, position, id) -> {
            MusicService s = MusicService.get();
            if (s != null) s.play(position);
        });
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int v, boolean user) { if (user) pos.setText(fmt(v)); }
            public void onStartTrackingTouch(SeekBar sb) { dragging = true; }
            public void onStopTrackingTouch(SeekBar sb) {
                dragging = false;
                MusicService s = MusicService.get();
                if (s != null) s.seekTo(sb.getProgress());
            }
        });

        // Android 13+: разрешение на уведомление с кнопками плеера
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 5);
        }
        onMusicState();
    }

    @Override
    protected void onStart() {
        super.onStart();
        ui.post(tick);
    }

    @Override
    protected void onStop() {
        super.onStop();
        ui.removeCallbacks(tick);
        if (bound != null) bound.removeListener(this);
        bound = null;
    }

    @Override
    public void onMusicState() {
        MusicService s = MusicService.get();
        if (s == null || s.playlist.isEmpty()) {
            title.setText("Ничего не играет");
            artist.setText("Откройте MP3 / OGG / FLAC / WAV в проводнике");
            art.setImageResource(R.drawable.ic_audio);
            art.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            play.setImageResource(R.drawable.ic_n_play);
            adapter.set(new ArrayList<RowAdapter.Row>());
            shownIndex = -2;
            return;
        }
        title.setText(s.title);
        artist.setText(s.album.isEmpty() ? s.artist : s.artist + " • " + s.album);
        if (s.art != null) {
            art.setImageBitmap(s.art);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        } else {
            art.setImageResource(R.drawable.ic_audio);
            art.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        }
        play.setImageResource(s.isPlaying() ? R.drawable.ic_n_pause : R.drawable.ic_n_play);
        shuffle.setAlpha(s.shuffle ? 1f : 0.35f);
        repeat.setImageResource(s.repeat == MusicService.REPEAT_ONE ? R.drawable.ic_repeat_one : R.drawable.ic_repeat);
        repeat.setAlpha(s.repeat == MusicService.REPEAT_OFF ? 0.35f : 1f);

        if (s.index != shownIndex || s.playlist.size() != shownSize) {
            List<RowAdapter.Row> rows = new ArrayList<>();
            for (int i = 0; i < s.playlist.size(); i++) {
                String p = s.playlist.get(i);
                File f = new File(p);
                boolean cur = i == s.index;
                rows.add(new RowAdapter.Row((cur ? "▶  " : "") + Utils.baseName(p),
                        Utils.size(f.length()) + "  •  " + Utils.lower(p.substring(p.lastIndexOf('.') + 1)),
                        cur ? R.drawable.ic_n_play_tinted : R.drawable.ic_audio, p));
            }
            adapter.set(rows);
            shownIndex = s.index;
            shownSize = s.playlist.size();
            if (s.index >= 0) playlist.setSelection(Math.max(0, s.index - 2));
        }
    }

    private static String fmt(int ms) {
        int sec = Math.max(0, ms / 1000);
        if (sec >= 3600) return String.format(Locale.ROOT, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60);
        return String.format(Locale.ROOT, "%d:%02d", sec / 60, sec % 60);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, "Остановить и закрыть");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == 1) {
            MusicService s = MusicService.get();
            if (s != null) s.stopAll();
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
