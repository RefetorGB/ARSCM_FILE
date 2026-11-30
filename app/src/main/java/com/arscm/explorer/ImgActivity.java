package com.arscm.explorer;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/** Просмотр образов дисков: ext4, sparse, boot/recovery/vendor_boot, super, FAT, ISO (только чтение). */
public class ImgActivity extends BaseActivity {

    public static void open(Activity a, String path, String title) {
        a.startActivity(new Intent(a, ImgActivity.class).putExtra("path", path).putExtra("title", title));
    }

    private DiskImage img;
    private String title;
    private final List<DiskImage.Node> stack = new ArrayList<>();
    private final List<String> names = new ArrayList<>();

    private TextView header, empty;
    private EditText search;
    private ListView list;
    private RowAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_list);
        final String path = getIntent().getStringExtra("path");
        title = getIntent().getStringExtra("title");
        if (title == null) title = Utils.fileName(path);
        setTitle(title);

        header = findViewById(R.id.header);
        empty = findViewById(R.id.empty);
        search = findViewById(R.id.search);
        list = findViewById(R.id.list);
        View chips = findViewById(R.id.chipScroll);
        if (chips != null) chips.setVisibility(View.GONE);
        adapter = new RowAdapter(this);
        adapter.setThumbs(thumbs, key -> {
            DiskImage.Node n = find(key);
            return n == null ? new byte[0] : Utils.readAll(n.open());
        });
        list.setAdapter(adapter);
        list.setEmptyView(empty);
        empty.setText("Чтение образа…");
        search.setHint("Фильтр в папке");
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable s) { show(); }
        });
        list.setOnItemClickListener((p, v, pos, id) -> click((DiskImage.Node) adapter.getItem(pos).tag));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            longClick((DiskImage.Node) adapter.getItem(pos).tag);
            return true;
        });

        final AlertProgress pr = new AlertProgress();
        async("Открытие образа…", () -> {
            File cache = new File(getCacheDir(), "img");
            cache.mkdirs();
            DiskImage d = DiskImage.open(new File(path), cache, pr);
            if (d.imageExt == null) d.root.children();
            return d;
        }, d -> {
            img = d;
            if (d.imageExt != null) {
                // это просто картинка с расширением .img
                async("Загрузка…", () -> Utils.readFile(d.file), data -> {
                    Viewers.showImage(this, title, data, 0, data.length);
                });
                empty.setText("Это изображение (" + d.imageExt + "), а не образ диска");
                header.setText(title + "  •  " + d.format);
                return;
            }
            stack.add(d.root);
            names.add("");
            show();
        });
    }

    /** sparse распаковывается до показа диалога — сообщаем в лог, индикатор уже крутится. */
    private static final class AlertProgress implements DiskImage.Progress {
        @Override
        public void on(String msg) {
        }
    }

    private String curPath() {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < names.size(); i++) sb.append('/').append(names.get(i));
        return sb.length() == 0 ? "/" : sb.toString();
    }

    private DiskImage.Node find(String key) {
        for (RowAdapter.Row r : currentRows) if (key.equals(r.thumb)) return (DiskImage.Node) r.tag;
        return null;
    }

    private List<RowAdapter.Row> currentRows = new ArrayList<>();

    private void show() {
        if (stack.isEmpty()) return;
        final DiskImage.Node cur = stack.get(stack.size() - 1);
        async(null, cur::children, kids -> {
            String q = Utils.lower(search.getText().toString().trim());
            List<RowAdapter.Row> rows = new ArrayList<>();
            for (DiskImage.Node n : kids) {
                if (!q.isEmpty() && !Utils.lower(n.name).contains(q)) continue;
                String sub = n.dir ? (n.info.isEmpty() ? "папка" : n.info)
                        : Utils.size(n.size) + (n.mtime > 0 ? "  •  " + Utils.date(n.mtime) : "") + (n.info.isEmpty() ? "" : "  •  " + n.info);
                RowAdapter.Row r = new RowAdapter.Row(n.name, sub, Utils.iconFor(n.name, n.dir), n);
                if (!n.dir && Utils.isImage(n.name) && n.size < 16 << 20) r.thumb = curPath() + "/" + n.name;
                rows.add(r);
            }
            currentRows = rows;
            adapter.set(rows);
            header.setText(title + "  •  " + img.format + "\n" + curPath());
            header.setSingleLine(false);
            empty.setText(q.isEmpty() ? "Пусто" : "Ничего не найдено");
            list.setSelection(0);
        });
    }

    private File cacheFile(DiskImage.Node n) {
        File dir = new File(getCacheDir(), "img/entry/" + Integer.toHexString((img.file + curPath()).hashCode()));
        return new File(dir, n.name.replace('/', '_'));
    }

    private void click(final DiskImage.Node n) {
        if (n.dir) {
            stack.add(n);
            names.add(n.name);
            search.setText("");
            show();
            return;
        }
        if (n.info.startsWith("→ ")) {
            dialog().setTitle(n.name).setMessage("Символьная ссылка " + n.info).setPositiveButton("OK", null).show();
            return;
        }
        async("Извлечение…", () -> {
            File out = cacheFile(n);
            out.getParentFile().mkdirs();
            try (InputStream in = n.open(); OutputStream o = new FileOutputStream(out)) {
                Utils.copy(in, o);
            }
            return out;
        }, f -> Opener.open(this, f, n.name));
    }

    private void longClick(final DiskImage.Node n) {
        String[] items = n.dir ? new String[]{"Извлечь папку"} : new String[]{"Извлечь", "HEX", "Открыть как…", "Свойства"};
        dialog().setTitle(n.name).setItems(items, (d, w) -> {
            if (w == 0) extract(n);
            else if (w == 1) async("Загрузка…", () -> {
                byte[] b = new byte[64 * 1024];
                int len;
                try (InputStream in = n.open()) {
                    len = Math.max(0, in.read(b));
                }
                return java.util.Arrays.copyOf(b, len);
            }, data -> Viewers.showHex(this, n.name, data));
            else if (w == 2) async("Извлечение…", () -> {
                File out = cacheFile(n);
                DiskImage.extract(n, out);
                return out;
            }, f -> {
                String[] as = {"Авто", "Как архив", "Как образ диска", "Как игровой ресурс", "Как аудио"};
                dialog().setTitle(n.name).setItems(as, (d2, k) -> {
                    if (k == 0) Opener.auto(this, f, n.name);
                    else if (k == 1) ArchiveActivity.open(this, f.getAbsolutePath(), n.name);
                    else if (k == 2) open(this, f.getAbsolutePath(), n.name);
                    else if (k == 3) ResourceActivity.open(this, f.getAbsolutePath(), n.name);
                    else Viewers.playAudio(this, f, n.name);
                }).show();
            });
            else dialog().setTitle(n.name).setMessage("Путь: " + curPath() + "/" + n.name
                        + "\nРазмер: " + Utils.size(n.size) + " (" + n.size + " Б)"
                        + (n.mtime > 0 ? "\nИзменён: " + Utils.date(n.mtime) : "")
                        + (n.info.isEmpty() ? "" : "\n" + n.info))
                        .setPositiveButton("OK", null).show();
        }).show();
    }

    private void extract(final DiskImage.Node n) {
        final File dest = new File(Utils.outDir("extracted/" + Utils.safeName(Utils.baseName(title))),
                (curPath() + "/" + n.name).replaceFirst("^/+", ""));
        async("Извлечение…", () -> DiskImage.extract(n, dest),
                c -> toast("Извлечено файлов: " + c + "\n" + dest.getAbsolutePath()));
    }

    @Override
    public void onBackPressed() {
        if (search.getText().length() > 0) {
            search.setText("");
        } else if (stack.size() > 1) {
            stack.remove(stack.size() - 1);
            names.remove(names.size() - 1);
            show();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, "Извлечь папку").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(0, 2, 1, "Об образе");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (img == null || stack.isEmpty()) return true;
        if (item.getItemId() == 1) {
            final DiskImage.Node cur = stack.get(stack.size() - 1);
            final File dest = new File(Utils.outDir("extracted/" + Utils.safeName(Utils.baseName(title))),
                    curPath().replaceFirst("^/+", ""));
            async("Извлечение…", () -> DiskImage.extract(cur, dest),
                    c -> toast("Извлечено файлов: " + c + "\n" + dest.getAbsolutePath()));
            return true;
        }
        if (item.getItemId() == 2) {
            dialog().setTitle(title).setMessage("Формат: " + img.format + "\nРазмер: " + Utils.size(img.length)
                    + "\n\nОбраз открыт только для чтения. Файлы можно открыть, извлечь в /sdcard/ARSCM/extracted.")
                    .setPositiveButton("OK", null).show();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            if (img != null) img.close();
        } catch (Exception ignored) {
        }
    }
}
