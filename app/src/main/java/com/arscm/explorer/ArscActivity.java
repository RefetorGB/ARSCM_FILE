package com.arscm.explorer;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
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

import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Просмотр .arsc:
 *  1) стандартный resources.arsc — таблица ресурсов, текстуры из APK / из распакованной папки;
 *  2) нестандартный (textures.arsc, files.arsc из игр) — поиск встроенных PNG/JPEG/WEBP;
 *  3) ZIP под расширением .arsc — открывается как архив.
 */
public class ArscActivity extends BaseActivity {

    public static void openApk(Activity a, String apk, String entry, String title) {
        a.startActivity(new Intent(a, ArscActivity.class)
                .putExtra("apk", apk).putExtra("entry", entry).putExtra("title", title));
    }

    public static void openFile(Activity a, String file, String title) {
        a.startActivity(new Intent(a, ArscActivity.class).putExtra("file", file).putExtra("title", title));
    }

    private static final String F_TEXTURES = "\u0000tex", F_ALL = "\u0000all";

    private String apkPath, entryName, filePath, title;
    private ZipFile zip;
    private byte[] raw;
    private ArscParser.Table table;
    private List<TextureScanner.Hit> hits;

    private TextView header, empty;
    private ChipGroup chips;
    private View chipScroll;
    private String selectedKey = F_TEXTURES;
    private EditText search;
    private ListView list;
    private RowAdapter adapter;
    private final List<String> filterKeys = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_list);
        apkPath = getIntent().getStringExtra("apk");
        entryName = getIntent().getStringExtra("entry");
        filePath = getIntent().getStringExtra("file");
        title = getIntent().getStringExtra("title");
        if (title == null) title = "ARSC";
        setTitle(title);

        header = findViewById(R.id.header);
        empty = findViewById(R.id.empty);
        chips = findViewById(R.id.chips);
        chipScroll = findViewById(R.id.chipScroll);
        search = findViewById(R.id.search);
        list = findViewById(R.id.list);
        adapter = new RowAdapter(this);
        adapter.setThumbs(thumbs, this::thumbBytes);
        list.setAdapter(adapter);
        list.setEmptyView(empty);
        empty.setText("Загрузка…");

        list.setOnItemClickListener((p, v, pos, id) -> onClick(adapter.getItem(pos).tag));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            onLongClick(adapter.getItem(pos).tag);
            return true;
        });
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable s) { rebuild(); }
        });
        chips.setOnCheckedStateChangeListener((g, ids) -> {
            if (ids.isEmpty()) return;
            View c = g.findViewById(ids.get(0));
            if (c != null && c.getTag() != null) {
                selectedKey = (String) c.getTag();
                rebuild();
            }
        });

        load();
    }

    private void load() {
        async("Разбор ARSC…", () -> {
            if (apkPath != null) {
                zip = new ZipFile(apkPath);
                ZipEntry e = zip.getEntry(entryName != null ? entryName : "resources.arsc");
                if (e == null) throw new FileNotFoundException("В архиве нет " + entryName);
                raw = Utils.readAll(zip.getInputStream(e));
            } else {
                raw = Utils.readFile(new File(filePath));
            }
            if (Utils.isZip(raw)) return "zip";
            try {
                table = ArscParser.parse(raw);
                if (table.entries.isEmpty()) table = null;
            } catch (Exception ex) {
                table = null;
            }
            if (table == null) return "res";
            return "ok";
        }, r -> {
            if ("zip".equals(r)) {
                askOpenAsZip();
                return;
            }
            if ("res".equals(r)) {
                openAsResource(true);
                return;
            }
            setupFilter();
            rebuild();
        });
    }

    /** Поиск встроенных изображений в произвольном файле. */
    private void scan() {
        hits = TextureScanner.scan(raw, 20000);
        for (TextureScanner.Hit h : hits) {
            int[] wh = Utils.imageSize(raw, h.offset, h.length);
            h.width = wh[0];
            h.height = wh[1];
        }
    }

    /** Нестандартный .arsc → сканер ресурсов (картинки, звук, модели). */
    private void openAsResource(final boolean closeThis) {
        async(null, () -> {
            if (filePath != null) return new File(filePath);
            File f = new File(getCacheDir(), "nested/" + Utils.safeName(Utils.fileName(entryName)));
            Utils.writeFile(f, raw);
            return f;
        }, f -> {
            ResourceActivity.open(this, f.getAbsolutePath(), title);
            if (closeThis) finish();
        });
    }

    private void askOpenAsZip() {
        dialog().setTitle("Это ZIP-архив")
                .setMessage("Файл имеет расширение .arsc, но внутри — ZIP. Открыть как архив?")
                .setPositiveButton("Открыть", (d, w) -> async(null, () -> {
                    File f;
                    if (filePath != null) {
                        f = new File(filePath);
                    } else {
                        f = new File(getCacheDir(), "nested/" + Utils.safeName(Utils.fileName(entryName)) + ".zip");
                        Utils.writeFile(f, raw);
                    }
                    return f;
                }, f -> {
                    ArchiveActivity.open(this, f.getAbsolutePath(), title);
                    finish();
                }))
                .setNegativeButton("Искать ресурсы", (d, w) -> openAsResource(true))
                .setCancelable(false)
                .show();
    }

    private void setupFilter() {
        filterKeys.clear();
        List<String> labels = new ArrayList<>();
        if (table != null) {
            Map<String, Integer> byType = new LinkedHashMap<>();
            int tex = 0;
            for (ArscParser.Entry e : table.entries) {
                Integer c = byType.get(e.type);
                byType.put(e.type, c == null ? 1 : c + 1);
                if (e.isImage()) tex++;
            }
            filterKeys.add(F_TEXTURES);
            labels.add("Текстуры (" + tex + ")");
            filterKeys.add(F_ALL);
            labels.add("Все ресурсы (" + table.entries.size() + ")");
            for (Map.Entry<String, Integer> t : byType.entrySet()) {
                filterKeys.add(t.getKey());
                labels.add(t.getKey() + " (" + t.getValue() + ")");
            }
            chips.removeAllViews();
            selectedKey = F_TEXTURES;
            for (int i = 0; i < labels.size(); i++) {
                Chip c = (Chip) getLayoutInflater().inflate(R.layout.item_chip, chips, false);
                c.setId(View.generateViewId());
                c.setText(labels.get(i));
                c.setTag(filterKeys.get(i));
                chips.addView(c);
                if (i == 0) c.setChecked(true);
            }
            chipScroll.setVisibility(View.VISIBLE);
            header.setText(title + "  •  " + join(table.packages));
        } else {
            chipScroll.setVisibility(View.GONE);
            header.setText(title + "  •  не ResTable, найдено изображений: " + (hits != null ? hits.size() : 0));
        }
        invalidateOptionsMenu();
    }

    private void rebuild() {
        String q = search.getText().toString().trim().toLowerCase();
        List<RowAdapter.Row> rows = new ArrayList<>();
        if (table != null) {
            String key = selectedKey;
            for (ArscParser.Entry e : table.entries) {
                if (F_TEXTURES.equals(key) && !e.isImage()) continue;
                if (!F_TEXTURES.equals(key) && !F_ALL.equals(key) && !key.equals(e.type)) continue;
                if (!q.isEmpty() && !(e.name.toLowerCase().contains(q)
                        || (e.value != null && e.value.toLowerCase().contains(q))
                        || e.idHex().contains(q))) continue;
                String sub = "[" + e.config + "]  " + (e.value != null ? e.value : "") + "  " + e.idHex();
                int icon = e.isImage() ? R.drawable.ic_image : (e.path() != null ? R.drawable.ic_file : R.drawable.ic_arsc);
                RowAdapter.Row r = new RowAdapter.Row(e.type + "/" + e.name, sub, icon, e);
                if (e.isImage()) r.thumb = "p:" + e.path();
                rows.add(r);
            }
            empty.setText(F_TEXTURES.equals(key) && q.isEmpty()
                    ? "Нет ссылок на текстуры. Выберите «Все ресурсы»." : "Ничего не найдено");
        } else if (hits != null) {
            int i = 0;
            for (TextureScanner.Hit h : hits) {
                i++;
                String t = h.kind + " #" + i;
                if (!q.isEmpty() && !t.toLowerCase().contains(q)) continue;
                String sub = (h.width > 0 ? h.width + "×" + h.height + "  •  " : "")
                        + Utils.size(h.length) + "  •  смещение 0x" + Integer.toHexString(h.offset);
                RowAdapter.Row r = new RowAdapter.Row(t, sub, R.drawable.ic_image, h);
                r.thumb = "h:" + h.offset + ":" + h.length;
                rows.add(r);
            }
            empty.setText("Встроенные изображения (PNG/JPEG/WEBP) не найдены.\n"
                    + "Возможно, текстуры сжаты/зашифрованы или в формате ETC/ASTC/DDS.\n\nМеню → HEX для анализа.");
        }
        adapter.set(rows);
    }

    // ------------------------------------------------------------ данные

    private byte[] thumbBytes(String key) throws Exception {
        if (key.startsWith("p:")) return resolve(key.substring(2));
        String[] p = key.split(":");
        int off = Integer.parseInt(p[1]), len = Integer.parseInt(p[2]);
        byte[] b = new byte[len];
        System.arraycopy(raw, off, b, 0, len);
        return b;
    }

    /** Найти файл ресурса (res/...) в APK или рядом с .arsc (распакованная папка APK). */
    private byte[] resolve(String path) throws Exception {
        if (zip != null) {
            ZipEntry e = zip.getEntry(path);
            if (e == null) throw new FileNotFoundException("В APK нет файла " + path);
            return Utils.readAll(zip.getInputStream(e));
        }
        if (filePath != null) {
            File base = new File(filePath).getParentFile();
            for (int up = 0; up < 3 && base != null; up++, base = base.getParentFile()) {
                File f = new File(base, path);
                if (f.isFile()) return Utils.readFile(f);
            }
        }
        throw new FileNotFoundException("Файл " + path + " не найден.\n\n"
                + "Откройте .arsc из APK (через проводник APK) или из распакованной папки APK — "
                + "тогда текстуры подтянутся автоматически.");
    }

    private void onClick(Object tag) {
        if (tag instanceof TextureScanner.Hit) {
            TextureScanner.Hit h = (TextureScanner.Hit) tag;
            Viewers.showImage(this, "texture_0x" + Integer.toHexString(h.offset) + h.ext(), raw, h.offset, h.length);
            return;
        }
        final ArscParser.Entry e = (ArscParser.Entry) tag;
        final String path = e.path();
        if (path != null) {
            async("Загрузка " + Utils.fileName(path) + "…", () -> resolve(path),
                    data -> Viewers.openBytes(this, e.type + "_" + e.name + "_" + Utils.fileName(path), data, table.names));
        } else {
            details(e);
        }
    }

    private void details(final ArscParser.Entry e) {
        String m = "ID: " + e.idHex()
                + "\nПакет: " + e.pkg
                + "\nТип: " + e.type
                + "\nИмя: " + e.name
                + "\nКонфигурация: " + e.config
                + "\n\nЗначение:\n" + resolveRefs(e.value);
        dialog().setTitle(e.ref()).setMessage(m)
                .setPositiveButton("OK", null)
                .setNeutralButton("Копировать", (d, w) -> copy(m))
                .show();
    }

    private String resolveRefs(String v) {
        if (v == null) return "";
        if (v.startsWith("@0x") && table != null) {
            try {
                int id = (int) Long.parseLong(v.substring(3), 16);
                String n = table.names.get(id);
                if (n != null) return n + "  (" + v.substring(1) + ")";
            } catch (Exception ignored) {
            }
        }
        return v;
    }

    private void onLongClick(Object tag) {
        if (tag instanceof TextureScanner.Hit) {
            TextureScanner.Hit h = (TextureScanner.Hit) tag;
            Viewers.saveBytes(this, Utils.baseName(title) + "_0x" + Integer.toHexString(h.offset) + h.ext(),
                    raw, h.offset, h.length);
            return;
        }
        final ArscParser.Entry e = (ArscParser.Entry) tag;
        final String path = e.path();
        List<String> items = new ArrayList<>();
        if (path != null) items.add("Сохранить файл");
        items.add("Копировать " + e.ref());
        items.add("Копировать ID");
        items.add("Подробнее");
        dialog().setTitle(e.ref()).setItems(items.toArray(new String[0]), (d, w) -> {
            int i = path != null ? w : w + 1;
            switch (i) {
                case 0:
                    async("Сохранение…", () -> {
                        File out = new File(Utils.outDir("textures/" + Utils.safeName(Utils.baseName(title))), path);
                        Utils.writeFile(out, resolve(path));
                        return out;
                    }, f -> toast("Сохранено: " + f.getAbsolutePath()));
                    break;
                case 1: copy(e.ref()); break;
                case 2: copy(e.idHex()); break;
                case 3: details(e); break;
            }
        }).show();
    }

    private void copy(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("ARSCM", s));
        toast("Скопировано");
    }

    /** Сохранить все текстуры в /sdcard/ARSCM/textures/<имя>/ */
    private void saveAll() {
        final File dir = Utils.outDir("textures/" + Utils.safeName(Utils.baseName(title)));
        async("Извлечение текстур…", () -> {
            int n = 0;
            if (table != null) {
                Set<String> done = new HashSet<>();
                for (ArscParser.Entry e : table.entries) {
                    if (!e.isImage() || !done.add(e.path())) continue;
                    try {
                        File out = new File(dir, e.path());
                        if (!out.getCanonicalPath().startsWith(dir.getCanonicalPath())) continue;
                        Utils.writeFile(out, resolve(e.path()));
                        n++;
                    } catch (FileNotFoundException ignored) {
                    }
                }
            } else if (hits != null) {
                int i = 0;
                for (TextureScanner.Hit h : hits) {
                    i++;
                    Utils.writeFile(new File(dir, String.format("texture_%04d%s", i, h.ext())), raw, h.offset, h.length);
                    n++;
                }
            }
            return n;
        }, n -> toast(n == 0 ? "Текстуры не найдены (нет доступа к файлам res/)"
                : "Извлечено текстур: " + n + "\n" + dir.getAbsolutePath()));
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, "Извлечь все текстуры").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(0, 2, 1, "Искать встроенные ресурсы");
        menu.add(0, 3, 2, "Строки (глобальный пул)");
        menu.add(0, 4, 3, "HEX");
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        menu.findItem(2).setVisible(table != null);
        menu.findItem(3).setVisible(table != null && table.strings != null);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (raw == null) return true;
        switch (item.getItemId()) {
            case 1: saveAll(); return true;
            case 2: openAsResource(false); return true;
            case 3: {
                StringBuilder sb = new StringBuilder();
                int n = Math.min(table.strings.size(), 20000);
                for (int i = 0; i < n; i++) sb.append(i).append(": ").append(table.strings.get(i)).append('\n');
                Viewers.showText(this, "Строки (" + table.strings.size() + ")", sb.toString());
                return true;
            }
            case 4: Viewers.showHex(this, title, raw); return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private static String join(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (String s : l) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(s);
        }
        return sb.toString();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            if (zip != null) zip.close();
        } catch (Exception ignored) {
        }
    }
}
