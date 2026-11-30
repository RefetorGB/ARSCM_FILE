package com.arscm.explorer;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Просмотр содержимого APK / ZIP / JAR / AAR / APKS / XAPK. */
public class ArchiveActivity extends BaseActivity {

    private static final String T_MANIFEST = "#manifest";
    private static final String T_ARSC = "#arsc";

    public static void open(Activity a, String path, String title) {
        a.startActivity(new Intent(a, ArchiveActivity.class).putExtra("path", path).putExtra("title", title));
    }

    private ZipFile zip;
    private String zipPath, title;
    private String cwd = "";
    private final Map<String, TreeSet<String>> dirs = new HashMap<>();
    private final Map<String, ZipEntry> files = new HashMap<>();
    private Map<Integer, String> resNames;
    private boolean resNamesLoaded;

    private TextView header, empty;
    private EditText search;
    private ListView list;
    private RowAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_list);
        zipPath = getIntent().getStringExtra("path");
        title = getIntent().getStringExtra("title");
        if (title == null) title = Utils.fileName(zipPath);
        setTitle(title);

        header = findViewById(R.id.header);
        empty = findViewById(R.id.empty);
        search = findViewById(R.id.search);
        list = findViewById(R.id.list);
        adapter = new RowAdapter(this);
        adapter.setThumbs(thumbs, key -> readEntry(key));
        list.setAdapter(adapter);
        list.setEmptyView(empty);
        empty.setText("Загрузка…");

        list.setOnItemClickListener((p, v, pos, id) -> onClick((String) adapter.getItem(pos).tag));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            onLongClick((String) adapter.getItem(pos).tag);
            return true;
        });
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable s) { show(cwd); }
        });

        async("Чтение архива…", () -> {
            zip = new ZipFile(zipPath);
            index();
            return true;
        }, ok -> show(""));
    }

    private static final java.util.Comparator<String> ORDER = (a, b) -> {
        boolean da = a.endsWith("/"), db = b.endsWith("/");
        if (da != db) return da ? -1 : 1;
        int c = a.compareToIgnoreCase(b);
        return c != 0 ? c : a.compareTo(b);
    };

    private TreeSet<String> dir(String d) {
        TreeSet<String> s = dirs.get(d);
        if (s == null) {
            s = new TreeSet<>(ORDER);
            dirs.put(d, s);
        }
        return s;
    }

    private void index() {
        dir("");
        Enumeration<? extends ZipEntry> en = zip.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            String name = ZipUtils.norm(e.getName());
            if (name.isEmpty()) continue;
            boolean isDir = e.isDirectory() || name.endsWith("/");
            if (!isDir) files.put(name, e);
            // цепочка родительских папок
            String path = isDir ? (name.endsWith("/") ? name : name + "/") : name;
            String parent = "";
            int start = 0;
            while (true) {
                int slash = path.indexOf('/', start);
                if (slash < 0 || slash == path.length() - 1) {
                    dir(parent).add(path.substring(start));
                    if (slash == path.length() - 1) dir(path);
                    break;
                }
                String child = path.substring(start, slash + 1);
                dir(parent).add(child);
                parent = parent + child;
                dir(parent);
                start = slash + 1;
            }
        }
    }

    private boolean isApk() {
        return files.containsKey("AndroidManifest.xml");
    }

    private void show(String d) {
        cwd = d;
        String q = search.getText().toString().trim().toLowerCase();
        List<RowAdapter.Row> rows = new ArrayList<>();

        if (!q.isEmpty()) {
            // поиск по всему архиву
            for (String name : new TreeSet<>(files.keySet())) {
                if (name.toLowerCase().contains(q)) rows.add(fileRow(name, name));
                if (rows.size() > 5000) break;
            }
            header.setText(title + "  •  найдено: " + rows.size());
        } else {
            if (d.isEmpty() && isApk()) {
                rows.add(new RowAdapter.Row("AndroidManifest.xml → декодировать", "Манифест APK в читаемом XML",
                        R.drawable.ic_apk, T_MANIFEST));
                if (files.containsKey("resources.arsc")) {
                    rows.add(new RowAdapter.Row("resources.arsc → ресурсы и текстуры",
                            "Таблица ресурсов, превью drawable/mipmap", R.drawable.ic_arsc, T_ARSC));
                }
            }
            TreeSet<String> ch = dirs.get(d);
            if (ch != null) {
                for (String c : ch) {
                    String full = d + c;
                    if (c.endsWith("/")) {
                        TreeSet<String> sub = dirs.get(full);
                        rows.add(new RowAdapter.Row(c.substring(0, c.length() - 1),
                                (sub != null ? sub.size() : 0) + " элем.", R.drawable.ic_folder, full));
                    } else {
                        rows.add(fileRow(c, full));
                    }
                }
            }
            header.setText(title + " : /" + d);
        }
        adapter.set(rows);
        empty.setText(q.isEmpty() ? "Пусто" : "Ничего не найдено");
        list.setSelection(0);
    }

    private RowAdapter.Row fileRow(String label, String full) {
        ZipEntry e = files.get(full);
        long size = e != null ? e.getSize() : -1;
        long csize = e != null ? e.getCompressedSize() : -1;
        String sub = Utils.size(size) + (csize >= 0 && csize != size ? "  (сжато " + Utils.size(csize) + ")" : "");
        RowAdapter.Row r = new RowAdapter.Row(label, sub, Utils.iconFor(full, false), full);
        if (Utils.isImage(full) && size >= 0 && size < 16 * 1024 * 1024) r.thumb = full;
        return r;
    }

    private byte[] readEntry(String name) throws Exception {
        ZipEntry e = files.get(name);
        if (e == null) throw new java.io.FileNotFoundException(name);
        if (e.getSize() > 128L * 1024 * 1024) throw new Exception("Файл слишком большой для просмотра — извлеките его");
        return Utils.readAll(zip.getInputStream(e));
    }

    private synchronized Map<Integer, String> names() {
        if (!resNamesLoaded) {
            resNamesLoaded = true;
            try {
                if (files.containsKey("resources.arsc")) {
                    resNames = ArscParser.parse(readEntry("resources.arsc")).names;
                }
            } catch (Throwable ignored) {
            }
        }
        return resNames;
    }

    private void onClick(final String tag) {
        if (zip == null) return;
        if (T_MANIFEST.equals(tag)) {
            async("Декодирование манифеста…",
                    () -> AxmlParser.decode(readEntry("AndroidManifest.xml"), names()),
                    xml -> Viewers.showText(this, "AndroidManifest.xml", xml));
            return;
        }
        if (T_ARSC.equals(tag)) {
            ArscActivity.openApk(this, zipPath, "resources.arsc", title);
            return;
        }
        if (tag.endsWith("/")) {
            show(tag);
            return;
        }
        final String name = Utils.fileName(tag);
        if (Utils.isArsc(name)) {
            ArscActivity.openApk(this, zipPath, tag, title + " › " + name);
        } else if (Utils.isModel(name) || Utils.isResource(name) || Utils.isAudio(name)) {
            // модели/ресурсы/звук — во временный файл; для .gltf рядом кладём .bin из той же папки
            async("Распаковка…", () -> {
                File dir = new File(getCacheDir(), "entry/" + Integer.toHexString((zipPath + tag).hashCode()));
                File out = new File(dir, name);
                dir.mkdirs();
                try (InputStream in = zip.getInputStream(files.get(tag)); OutputStream o = new FileOutputStream(out)) {
                    Utils.copy(in, o); // потоком: игровые ресурсы бывают по сотням МБ
                }
                if (Utils.lower(name).endsWith(".gltf")) {
                    String parent = tag.contains("/") ? tag.substring(0, tag.lastIndexOf('/') + 1) : "";
                    for (String k : files.keySet()) {
                        if (k.startsWith(parent) && k.indexOf('/', parent.length()) < 0 && Utils.lower(k).endsWith(".bin")) {
                            Utils.writeFile(new File(dir, Utils.fileName(k)), readEntry(k));
                        }
                    }
                }
                return out;
            }, f -> {
                if (Utils.isModel(name)) ModelActivity.open(this, f.getAbsolutePath(), name);
                else if (Utils.isAudio(name)) Viewers.playAudio(this, f, name);
                else ResourceActivity.open(this, f.getAbsolutePath(), title + " › " + name);
            });
        } else if (Utils.isArchive(name)) {
            // вложенный архив (split APK в .apks/.xapk, jar внутри aar и т.п.)
            async("Распаковка вложенного архива…", () -> {
                File out = new File(getCacheDir(), "nested/" + Integer.toHexString((zipPath + tag).hashCode()) + "_" + name);
                out.getParentFile().mkdirs();
                try (InputStream in = zip.getInputStream(files.get(tag)); OutputStream o = new FileOutputStream(out)) {
                    Utils.copy(in, o);
                }
                return out;
            }, f -> open(this, f.getAbsolutePath(), title + " › " + name));
        } else {
            async("Загрузка…", () -> {
                byte[] d = readEntry(tag);
                if (AxmlParser.isBinaryXml(d)) names();
                return d;
            }, data -> Viewers.openBytes(this, name, data, resNames));
        }
    }

    private void onLongClick(final String tag) {
        if (tag.startsWith("#")) return;
        final boolean isDir = tag.endsWith("/");
        String[] items = isDir ? new String[]{"Извлечь папку"}
                : new String[]{"Извлечь", "Показать HEX", "Информация"};
        dialog().setTitle(tag).setItems(items, (d, w) -> {
            if (w == 0) extract(tag);
            else if (w == 1) async("Загрузка…", () -> readEntry(tag), data -> Viewers.showHex(this, tag, data));
            else info(tag);
        }).show();
    }

    private void info(String tag) {
        ZipEntry e = files.get(tag);
        if (e == null) return;
        String m = "Путь: " + tag
                + "\nРазмер: " + Utils.size(e.getSize())
                + "\nСжато: " + Utils.size(e.getCompressedSize())
                + "\nМетод: " + (e.getMethod() == ZipEntry.STORED ? "STORED (без сжатия)" : "DEFLATED")
                + "\nCRC32: " + String.format("%08X", e.getCrc())
                + "\nДата: " + Utils.date(e.getTime());
        dialog().setTitle(Utils.fileName(tag)).setMessage(m).setPositiveButton("OK", null).show();
    }

    private void extract(final String prefix) {
        final File dest = Utils.outDir("extracted/" + Utils.safeName(Utils.baseName(title)));
        async("Извлечение…", () -> {
            if (prefix.endsWith("/") || prefix.isEmpty()) return ZipUtils.extract(zip, prefix, dest);
            File out = new File(dest, prefix);
            if (!out.getCanonicalPath().startsWith(dest.getCanonicalPath() + File.separator)) {
                throw new SecurityException("Небезопасный путь в архиве");
            }
            out.getParentFile().mkdirs();
            try (InputStream in = zip.getInputStream(files.get(prefix)); OutputStream o = new FileOutputStream(out)) {
                Utils.copy(in, o);
            }
            return 1;
        }, n -> toast("Извлечено файлов: " + n + "\n" + dest.getAbsolutePath()));
    }

    @Override
    public void onBackPressed() {
        if (search.getText().length() > 0) {
            search.setText("");
        } else if (!cwd.isEmpty()) {
            String p = cwd.substring(0, cwd.length() - 1);
            int i = p.lastIndexOf('/');
            show(i >= 0 ? p.substring(0, i + 1) : "");
        } else {
            super.onBackPressed();
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, "Извлечь всё").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(0, 2, 1, "Извлечь текущую папку");
        menu.add(0, 3, 2, "Ресурсы (resources.arsc)");
        menu.add(0, 4, 3, "Манифест");
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        menu.findItem(3).setVisible(files.containsKey("resources.arsc"));
        menu.findItem(4).setVisible(isApk());
        menu.findItem(2).setVisible(!cwd.isEmpty());
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (zip == null) return true;
        switch (item.getItemId()) {
            case 1: extract(""); return true;
            case 2: extract(cwd); return true;
            case 3: onClick(T_ARSC); return true;
            case 4: onClick(T_MANIFEST); return true;
        }
        return super.onOptionsItemSelected(item);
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
