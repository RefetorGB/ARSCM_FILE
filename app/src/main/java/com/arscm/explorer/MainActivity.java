package com.arscm.explorer;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.WindowManager;
import android.webkit.MimeTypeMap;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.FileProvider;

import com.google.android.material.chip.Chip;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import rikka.shizuku.Shizuku;

/**
 * Проводник.
 *  • Без root: «/» и системные папки — только просмотр.
 *  • С root: чтение и запись везде (копирование, перемещение, удаление, права, перемонтирование).
 *  • Shizuku: Android/data и obb.
 */
@SuppressWarnings("deprecation")
public class MainActivity extends BaseActivity {

    private static final int REQ_PERM = 1, REQ_SHIZUKU = 77;
    private static final int G_NORMAL = 0, G_SEL = 1;
    private static final int M_UP = 1, M_ROOTDIR = 2, M_STORAGE = 3, M_ROOT = 4, M_HIDDEN = 5,
            M_MKDIR = 6, M_REFRESH = 8, M_GOTO = 9, M_ABOUT = 10, M_ARSCM = 11,
            M_SHIZUKU = 12, M_ADATA = 13, M_CLEARCLIP = 14, M_MUSIC = 15, M_NEWFILE = 16,
            M_SEARCH = 17, M_SORT = 18, M_BOOKMARKS = 19, M_STORAGES = 20, M_REMOUNT = 21, M_SELECTALL = 22, M_VSD = 23,
            S_COPY = 101, S_CUT = 102, S_DELETE = 103, S_ZIP = 104, S_SHARE = 105, S_ALL = 106, S_NONE = 107;

    private static final String[] SORTS = {"Имя (А→Я)", "Имя (Я→А)", "Размер (большие)", "Размер (маленькие)",
            "Дата (новые)", "Дата (старые)", "Тип (расширение)"};

    private ListView list;
    private TextView pathView, emptyView;
    private Chip statusChip;
    private ExtendedFloatingActionButton fab;
    private RowAdapter adapter;

    private File current;
    private int currentSrc = FileItem.LOCAL;
    private boolean rootMode, showHidden, shizukuMode;
    private int sortMode;
    private final List<FileItem> clip = new ArrayList<>();
    private boolean clipCut;
    private final LinkedHashMap<String, FileItem> selected = new LinkedHashMap<>();
    private String searchQuery; // != null — показаны результаты поиска
    private final Map<String, Integer> scroll = new HashMap<>();
    private SharedPreferences prefs;
    private File storage;

    private final Shizuku.OnRequestPermissionResultListener shizukuListener = (code, result) ->
            ui.post(() -> {
                if (code != REQ_SHIZUKU) return;
                if (result == PackageManager.PERMISSION_GRANTED) setShizuku(true);
                else toast("Shizuku: доступ отклонён");
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences("arscm", MODE_PRIVATE);
        rootMode = prefs.getBoolean("root", false);
        showHidden = prefs.getBoolean("hidden", false);
        shizukuMode = prefs.getBoolean("shizuku", false);
        sortMode = prefs.getInt("sort", 0);
        storage = Environment.getExternalStorageDirectory();

        pathView = findViewById(R.id.path);
        statusChip = findViewById(R.id.status);
        emptyView = findViewById(R.id.empty);
        fab = findViewById(R.id.fab);
        list = findViewById(R.id.list);
        adapter = new RowAdapter(this);
        adapter.setThumbs(thumbs, key -> Utils.readFile(new File(key)));
        list.setAdapter(adapter);
        list.setEmptyView(emptyView);

        list.setOnItemClickListener((p, v, pos, id) -> {
            RowAdapter.Row row = adapter.getItem(pos);
            FileItem it = (FileItem) row.tag;
            if (!selected.isEmpty()) {
                toggleSelect(row);
                return;
            }
            if (it.dir) {
                searchQuery = null;
                navigate(new File(it.path));
            } else {
                openFile(it);
            }
        });
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            RowAdapter.Row row = adapter.getItem(pos);
            if (!selected.isEmpty()) toggleSelect(row);
            else itemMenu(row);
            return true;
        });
        findViewById(R.id.pathCard).setOnClickListener(v -> gotoDialog());
        fab.setOnClickListener(v -> paste());

        try {
            Shizuku.addRequestPermissionResultListener(shizukuListener);
        } catch (Throwable ignored) {
        }

        checkPermissions();
        String last = savedInstanceState != null ? savedInstanceState.getString("path") : null;
        navigate(last != null ? new File(last) : storage);
    }

    @Override
    protected void onDestroy() {
        if (isFinishing()) VirtualSd.closeAll();
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuListener);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (current != null) out.putString("path", current.getAbsolutePath());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (current != null && searchQuery == null) refresh();
    }

    // ------------------------------------------------------------ разрешения

    private void checkPermissions() {
        if (Build.VERSION.SDK_INT >= 30) {
            if (!Environment.isExternalStorageManager()) {
                dialog().setTitle("Доступ ко всем файлам")
                        .setMessage("ARSCM — файловый менеджер. Разрешите доступ ко всем файлам, чтобы просматривать память устройства.")
                        .setPositiveButton("Разрешить", (d, w) -> {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                        Uri.parse("package:" + getPackageName())));
                            } catch (Exception e) {
                                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                            }
                        })
                        .setNegativeButton("Позже", null)
                        .show();
            }
        } else if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERM);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refresh();
    }

    // ------------------------------------------------------------ Shizuku / root

    private void toggleShizuku() {
        if (shizukuMode) {
            setShizuku(false);
            return;
        }
        if (Build.VERSION.SDK_INT < 30) {
            toast("На Android 10 и ниже Android/data доступна и без Shizuku");
        }
        if (!Shell.ShizukuHelper.running()) {
            dialog().setTitle("Shizuku не запущен")
                    .setMessage("Установите приложение Shizuku и запустите его (через беспроводную отладку или root), затем включите эту опцию снова.")
                    .setPositiveButton("Открыть сайт Shizuku", (d, w) -> {
                        try {
                            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/")));
                        } catch (Exception ignored) {
                        }
                    })
                    .setNegativeButton("Закрыть", null).show();
            return;
        }
        if (Shell.ShizukuHelper.granted()) setShizuku(true);
        else Shell.ShizukuHelper.request(REQ_SHIZUKU);
    }

    private void setShizuku(boolean on) {
        shizukuMode = on;
        prefs.edit().putBoolean("shizuku", on).apply();
        if (on) toast("Shizuku подключён: доступ к Android/data и Android/obb");
        refresh();
    }

    private void toggleRoot() {
        if (rootMode) {
            rootMode = false;
            prefs.edit().putBoolean("root", false).apply();
            toast("Root выключен: системные папки снова только для просмотра");
            refresh();
            return;
        }
        dialog().setTitle("Включить root?")
                .setMessage("С root ARSCM сможет читать и ИЗМЕНЯТЬ любые файлы: /system, /data, /vendor и т.д.\n\n"
                        + "Удаление или правка системных файлов может сломать прошивку. Делайте резервные копии.")
                .setPositiveButton("Включить", (d, w) -> {
                    Shell.ROOT.reset();
                    async("Запрос root…", Shell.ROOT::isReady, ok -> {
                        if (ok) {
                            rootMode = true;
                            prefs.edit().putBoolean("root", true).apply();
                            toast("Root включён: чтение и запись");
                            refresh();
                        } else {
                            toast("Root недоступен: нет su или доступ отклонён");
                        }
                    });
                })
                .setNegativeButton("Отмена", null).show();
    }

    // ------------------------------------------------------------ пути и бэкенды

    private String norm(String p) {
        String s = storage.getAbsolutePath();
        if (p.startsWith("/sdcard")) p = s + p.substring(7);
        else if (p.startsWith("/storage/self/primary")) p = s + p.substring(21);
        return p;
    }

    private boolean inStorage(File f) {
        String p = norm(f.getAbsolutePath());
        String s = storage.getAbsolutePath();
        return p.equals(s) || p.startsWith(s + "/") || p.startsWith("/storage/");
    }

    /** /sdcard/Android/data и /obb закрыты для приложений на Android 11+. */
    private boolean isRestricted(File f) {
        if (Build.VERSION.SDK_INT < 30) return false;
        String p = norm(f.getAbsolutePath());
        String s = storage.getAbsolutePath() + "/Android/";
        return p.equals(s + "data") || p.startsWith(s + "data/") || p.equals(s + "obb") || p.startsWith(s + "obb/");
    }

    private int srcFor(File dir) {
        if (VirtualSd.isVsd(dir.getAbsolutePath())) return FileItem.VDISK;
        if (isRestricted(dir)) return !shizukuMode && rootMode ? FileItem.ROOT : FileItem.SHIZUKU;
        if (rootMode && !inStorage(dir)) return FileItem.ROOT;
        return FileItem.LOCAL;
    }

    /** Можно ли писать в папку. Без root система — только просмотр. */
    private boolean writable(File dir, int src) {
        if (src == FileItem.VDISK) return VirtualSd.writable(prefs, dir.getAbsolutePath());
        if (src == FileItem.SHIZUKU) return shizukuMode;
        if (src == FileItem.ROOT) return rootMode;
        return dir.canWrite();
    }

    private boolean canModify(FileItem it) {
        if (it.src == FileItem.VDISK) return !VirtualSd.isRoot(it.path) && VirtualSd.writable(prefs, it.path);
        File parent = new File(it.path).getParentFile();
        return parent != null && writable(parent, it.src);
    }

    private static Shell shellFor(int src) {
        return src == FileItem.ROOT ? Shell.ROOT : src == FileItem.SHIZUKU ? Shell.SHIZUKU : null;
    }

    private static Shell ready(Shell sh) throws Exception {
        if (!sh.isReady()) throw new Exception(sh.name + " недоступен");
        return sh;
    }

    // ------------------------------------------------------------ навигация

    private void navigate(final File dir) {
        if (current != null && searchQuery == null) scroll.put(current.getAbsolutePath(), list.getFirstVisiblePosition());
        searchQuery = null;
        selected.clear();
        exec.execute(() -> {
            List<FileItem> items = null;
            String err = null;
            int src = srcFor(dir);
            try {
                items = listDir(dir, src);
            } catch (Exception e) {
                err = e.getMessage();
            }
            final List<FileItem> fi = items;
            final String fe = err;
            ui.post(() -> showDir(dir, src, fi, fe));
        });
    }

    /** Родитель с учётом виртуальных SD (из корня карты — во внутреннюю память). */
    private File parentOf(File f) {
        if (VirtualSd.isRoot(f.getAbsolutePath())) return storage;
        return f.getParentFile();
    }

    private FatFs vfs(String path) throws Exception {
        return VirtualSd.fs(prefs, path);
    }

    private void refresh() {
        if (current != null) navigate(current);
    }

    private List<FileItem> listDir(File dir, int src) throws Exception {
        List<FileItem> r = new ArrayList<>();
        if (src == FileItem.VDISK) {
            String base = dir.getAbsolutePath();
            FatFs fs = vfs(base);
            for (FatFs.Entry e : fs.list(VirtualSd.inner(base))) {
                r.add(new FileItem(e.name, base + "/" + e.name, e.dir, e.size, e.mtime, FileItem.VDISK));
            }
        } else if (src == FileItem.SHIZUKU) {
            if (!shizukuMode) {
                throw new SecurityException("Android 11+ закрывает папки Android/data и Android/obb.\n\n"
                        + "Включите «Shizuku (Android/data)» или «Root» в меню ⋮.");
            }
            if (!Shell.SHIZUKU.isReady()) throw new SecurityException("Shizuku не запущен или нет разрешения.\nЗапустите Shizuku и включите опцию в меню заново.");
            r = Shell.SHIZUKU.list(dir.getAbsolutePath(), FileItem.SHIZUKU);
        } else if (src == FileItem.ROOT) {
            if (!Shell.ROOT.isReady()) throw new SecurityException("Root недоступен или доступ отклонён");
            r = Shell.ROOT.list(dir.getAbsolutePath(), FileItem.ROOT);
        } else {
            File[] fs = dir.listFiles();
            if (fs != null) {
                for (File f : fs) r.add(FileItem.of(f));
            } else {
                throw new SecurityException("Нет доступа к папке.\n\nБез root системные папки можно только просматривать "
                        + "(и не все). Включите «Root» в меню ⋮ для полного доступа и записи.");
            }
        }
        if (!showHidden) {
            List<FileItem> v = new ArrayList<>();
            for (FileItem f : r) if (!f.name.startsWith(".")) v.add(f);
            r = v;
        }
        Collections.sort(r, comparator());
        return r;
    }

    private Comparator<FileItem> comparator() {
        final int m = sortMode;
        return (a, b) -> {
            if (a.dir != b.dir) return a.dir ? -1 : 1;
            int c;
            switch (m) {
                case 1: c = b.name.compareToIgnoreCase(a.name); break;
                case 2: c = Long.compare(b.size, a.size); break;
                case 3: c = Long.compare(a.size, b.size); break;
                case 4: c = Long.compare(b.modified, a.modified); break;
                case 5: c = Long.compare(a.modified, b.modified); break;
                case 6: c = ext(a.name).compareToIgnoreCase(ext(b.name)); break;
                default: c = 0;
            }
            return c != 0 ? c : a.name.compareToIgnoreCase(b.name);
        };
    }

    private static String ext(String n) {
        int i = n.lastIndexOf('.');
        return i > 0 ? n.substring(i + 1) : "";
    }

    private RowAdapter.Row rowFor(FileItem it, boolean showParent) {
        String sub = it.dir ? Utils.date(it.modified) : Utils.size(it.size) + "  •  " + Utils.date(it.modified);
        if (showParent) sub = new File(it.path).getParent() + "  •  " + sub;
        RowAdapter.Row row = new RowAdapter.Row(it.name, sub, Utils.iconFor(it.name, it.dir), it);
        if (!it.dir && it.src == FileItem.LOCAL && Utils.isImage(it.name) && it.size < 20 * 1024 * 1024) {
            row.thumb = it.path;
        }
        row.checked = selected.containsKey(it.path);
        return row;
    }

    private void showDir(File dir, int src, List<FileItem> items, String err) {
        current = dir;
        currentSrc = src;
        pathView.setText(dir.getAbsolutePath());
        boolean w = writable(dir, src);
        statusChip.setVisibility(View.VISIBLE);
        if (src == FileItem.VDISK) {
            String txt = "Вирт. SD «" + VirtualSd.diskName(dir.getAbsolutePath()) + "»";
            try {
                FatFs fs = vfs(dir.getAbsolutePath());
                txt += " • свободно " + Utils.size(fs.freeBytes()) + " из " + Utils.size(fs.totalBytes());
            } catch (Exception ignored) {
            }
            statusChip.setText(txt);
        } else if (src == FileItem.SHIZUKU && shizukuMode) statusChip.setText("Shizuku • чтение и запись");
        else if (src == FileItem.ROOT) statusChip.setText("ROOT • чтение и запись");
        else if (!w) statusChip.setText(inStorage(dir) ? "Только чтение" : "Только просмотр • root даст запись");
        else statusChip.setVisibility(View.GONE);
        if (items != null && w && src == FileItem.LOCAL && inStorage(dir)) {
            try {
                StatFs st = new StatFs(dir.getAbsolutePath());
                statusChip.setVisibility(View.VISIBLE);
                statusChip.setText("Свободно " + Utils.size(st.getAvailableBytes()) + " из " + Utils.size(st.getTotalBytes())
                        + "  •  " + items.size() + " элем.");
            } catch (Exception ignored) {
            }
        }
        List<RowAdapter.Row> rows = new ArrayList<>();
        if (items != null) for (FileItem it : items) rows.add(rowFor(it, false));
        adapter.set(rows);
        emptyView.setText(err != null ? err : "Папка пуста");
        Integer pos = scroll.get(dir.getAbsolutePath());
        list.setSelection(pos != null ? pos : 0);
        updateSelectionUi();
    }

    private void updateFab() {
        boolean show = !clip.isEmpty() && current != null && searchQuery == null && selected.isEmpty()
                && writable(current, currentSrc);
        if (show) {
            String what = clip.size() == 1 ? "«" + clip.get(0).name + "»" : clip.size() + " объект.";
            fab.setText((clipCut ? "Переместить " : "Вставить ") + what);
            fab.setVisibility(View.VISIBLE);
            fab.extend();
        } else {
            fab.setVisibility(View.GONE);
        }
    }

    @Override
    public void onBackPressed() {
        if (!selected.isEmpty()) {
            clearSelection();
        } else if (searchQuery != null) {
            refresh();
        } else if (current != null && parentOf(current) != null
                && !current.getAbsolutePath().equals(storage.getAbsolutePath())) {
            navigate(parentOf(current));
        } else {
            super.onBackPressed();
        }
    }

    private EditText inputField(TextInputLayout[] holder, String hint, String text) {
        TextInputLayout til = new TextInputLayout(this);
        til.setHint(hint);
        TextInputEditText et = new TextInputEditText(til.getContext());
        et.setSingleLine();
        if (text != null) et.setText(text);
        til.addView(et);
        int p = (int) (20 * getResources().getDisplayMetrics().density);
        til.setPadding(p, p / 2, p, 0);
        holder[0] = til;
        return et;
    }

    private void gotoDialog() {
        TextInputLayout[] h = new TextInputLayout[1];
        final EditText et = inputField(h, "Путь", current != null ? current.getAbsolutePath() : "/");
        dialog().setTitle("Перейти к пути").setView(h[0])
                .setPositiveButton("Перейти", (d, w) -> navigate(new File(et.getText().toString().trim())))
                .setNegativeButton("Отмена", null).show();
    }

    // ------------------------------------------------------------ выделение

    private void toggleSelect(RowAdapter.Row row) {
        FileItem it = (FileItem) row.tag;
        if (selected.remove(it.path) == null) selected.put(it.path, it);
        row.checked = selected.containsKey(it.path);
        adapter.notifyDataSetChanged();
        updateSelectionUi();
    }

    private void selectAll() {
        for (RowAdapter.Row r : adapter.rows()) {
            FileItem it = (FileItem) r.tag;
            selected.put(it.path, it);
            r.checked = true;
        }
        adapter.notifyDataSetChanged();
        updateSelectionUi();
    }

    private void clearSelection() {
        selected.clear();
        for (RowAdapter.Row r : adapter.rows()) r.checked = false;
        adapter.notifyDataSetChanged();
        updateSelectionUi();
    }

    private void updateSelectionUi() {
        if (selected.isEmpty()) setTitle(searchQuery != null ? "Поиск: " + searchQuery : "ARSCM");
        else setTitle("Выбрано: " + selected.size());
        updateFab();
        invalidateOptionsMenu();
    }

    private List<FileItem> selection() {
        return new ArrayList<>(selected.values());
    }

    // ------------------------------------------------------------ открытие файлов

    /** Получить читаемую локальную копию (через su/Shizuku при необходимости). */
    private void withLocal(final FileItem it, final Utils.Callback<File> cb) {
        if (it.src == FileItem.VDISK) {
            async("Чтение с виртуальной SD…", () -> {
                File out = new File(getCacheDir(), "vsd/" + Integer.toHexString(it.path.hashCode()) + "_" + it.name);
                vfs(it.path).exportTo(VirtualSd.inner(it.path), out);
                return out;
            }, cb);
            return;
        }
        File f = new File(it.path);
        if (it.src == FileItem.LOCAL && f.canRead()) {
            cb.on(f);
            return;
        }
        Shell sh = it.shell();
        if (sh == null && rootMode) sh = Shell.ROOT;
        if (sh == null) {
            toast("Нет доступа к файлу. Включите Root в меню.");
            return;
        }
        final Shell fsh = sh;
        async("Чтение через " + fsh.name + "…",
                () -> fsh.copyToCache(it.path, new File(getCacheDir(), "priv")), cb);
    }

    private void openFile(final FileItem it) {
        final String n = it.name;
        if (Utils.isText(n) && it.size < 4 * 1024 * 1024) {
            editText(it);
            return;
        }
        withLocal(it, f -> {
            if (n.equals("vorbis_headers.py") || n.equals("fsb_vorbis_data.h")) {
                dialog().setTitle("Таблицы Vorbis")
                        .setMessage("Импортировать setup-заголовки FMOD Vorbis из этого файла? "
                                + "После этого звуки Vorbis в .resource/.fsb будут проигрываться.")
                        .setPositiveButton("Импорт", (d, w) -> async("Импорт…",
                                () -> VorbisHeaders.importFile(this, f), c -> toast("Импортировано заголовков: " + c)))
                        .setNeutralButton("Открыть как текст", (d, w) -> editText(it))
                        .setNegativeButton("Отмена", null).show();
            } else if (Utils.isDisk(n) && it.src == FileItem.LOCAL && f.canWrite() && FatFs.isFat32(f)) {
                dialog().setTitle(n)
                        .setMessage("Это образ FAT32. Подключить его как SD-карту (с записью) или открыть только для чтения?")
                        .setPositiveButton("Подключить как SD", (d, w) -> {
                            if (!f.getParentFile().getAbsolutePath().equals(VirtualSd.dir().getAbsolutePath())) VirtualSd.attach(prefs, f);
                            for (Map.Entry<String, File> e : VirtualSd.disks(prefs).entrySet()) {
                                if (e.getValue().getAbsolutePath().equals(f.getAbsolutePath())) {
                                    navigate(new File(VirtualSd.path(e.getKey(), "")));
                                    return;
                                }
                            }
                        })
                        .setNeutralButton("Только чтение", (d, w) -> Opener.open(this, f, n))
                        .setNegativeButton("Отмена", null).show();
            } else if (Utils.isAudio(n)) {
                playMusic(it, f);
            } else if (Utils.isArchive(n) || Utils.isArsc(n) || Utils.isModel(n) || Utils.isResource(n)
                    || Utils.isDisk(n) || Utils.isImage(n)) {
                Opener.open(this, f, n);
            } else if (Utils.isText(n)) {
                Opener.auto(this, f, n);
            } else {
                openAsDialog(it, f);
            }
        });
    }

    /** Плейлист = все аудиофайлы текущей папки (по порядку списка), старт с выбранного. */
    private void playMusic(FileItem it, File f) {
        ArrayList<String> pl = new ArrayList<>();
        int start = 0;
        if (it.src == FileItem.LOCAL && f.getAbsolutePath().equals(it.path)) {
            for (int i = 0; i < adapter.getCount(); i++) {
                FileItem fi = (FileItem) adapter.getItem(i).tag;
                if (!fi.dir && fi.src == FileItem.LOCAL && Utils.isAudio(fi.name)) {
                    if (fi.path.equals(it.path)) start = pl.size();
                    pl.add(fi.path);
                }
            }
        }
        if (pl.isEmpty()) pl.add(f.getAbsolutePath()); // файл через root/Shizuku — уже в кэше
        MusicActivity.open(this, pl, start);
    }

    private void openAsDialog(final FileItem it, final File f) {
        String[] items = {"Просмотр (авто)", "Текстовый редактор", "HEX", "Как архив (ZIP/APK)",
                "Как ARSC", "Как игровой ресурс (картинки, звук, модели)", "Как 3D-модель",
                "Как аудио", "Как образ диска (.img)", "Открыть в другом приложении"};
        dialog().setTitle(it.name).setItems(items, (d, w) -> {
            switch (w) {
                case 0: Opener.auto(this, f, it.name); break;
                case 1: editText(it); break;
                case 2:
                    async("Загрузка…", () -> Utils.readHead(f, 64 * 1024),
                            data -> Viewers.showHex(this, it.name, data));
                    break;
                case 3: ArchiveActivity.open(this, f.getAbsolutePath(), it.name); break;
                case 4: ArscActivity.openFile(this, f.getAbsolutePath(), it.name); break;
                case 5: ResourceActivity.open(this, f.getAbsolutePath(), it.name); break;
                case 6: ModelActivity.open(this, f.getAbsolutePath(), it.name); break;
                case 7: playMusic(it, f); break;
                case 8: ImgActivity.open(this, f.getAbsolutePath(), it.name); break;
                case 9: openExternal(f); break;
            }
        }).show();
    }

    private Uri uriFor(File f) {
        return FileProvider.getUriForFile(this, "com.arscm.explorer.files", f);
    }

    private static String mimeOf(String name) {
        String e = Utils.lower(ext(name));
        String m = e.isEmpty() ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(e);
        return m != null ? m : "*/*";
    }

    private void openExternal(File f) {
        Uri uri;
        try {
            uri = uriFor(f);
        } catch (Exception e) {
            toast("Этот файл нельзя передать другому приложению");
            return;
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, mimeOf(f.getName()));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(i, "Открыть с помощью"));
        } catch (Exception e) {
            toast("Нет подходящего приложения");
        }
    }

    // ------------------------------------------------------------ текстовый редактор

    private void editText(final FileItem it) {
        withLocal(it, f -> async("Загрузка…", () -> {
            if (f.length() > 4 * 1024 * 1024) throw new Exception("Файл больше 4 МБ — откройте как HEX");
            return Utils.readFile(f);
        }, data -> showEditor(it, new String(data, StandardCharsets.UTF_8))));
    }

    private void showEditor(final FileItem it, final String text) {
        final boolean canSave = canModify(it) || (new File(it.path).canWrite());
        float dp = getResources().getDisplayMetrics().density;
        final EditText et = new EditText(this);
        et.setText(text);
        et.setTypeface(Typeface.MONOSPACE);
        et.setTextSize(13);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setHorizontallyScrolling(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setBackground(null);
        int pad = (int) (12 * dp);
        et.setPadding(pad, pad, pad, pad);
        if (!canSave) et.setKeyListener(null);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.addView(et);
        ScrollView sv = new ScrollView(this);
        sv.addView(hs);
        sv.setLayoutParams(new LinearLayout.LayoutParams(-1, (int) (getResources().getDisplayMetrics().heightPixels * 0.65)));
        LinearLayout box = new LinearLayout(this);
        box.addView(sv);
        AlertDialog dlg = dialog().setTitle(it.name + (canSave ? "" : "  (только чтение)"))
                .setView(box)
                .setNegativeButton("Закрыть", null)
                .setNeutralButton("Копировать всё", (d, w) -> copyText(et.getText().toString()))
                .setPositiveButton(canSave ? "Сохранить" : "OK", canSave ? saver(it, et) : null)
                .show();
        if (canSave && dlg.getWindow() != null) {
            dlg.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        }
    }

    private android.content.DialogInterface.OnClickListener saver(final FileItem it, final EditText et) {
        return (d, w) -> {
            final byte[] data = et.getText().toString().getBytes(StandardCharsets.UTF_8);
            async("Сохранение…", () -> {
                writeFile(new File(it.path), it.src, data);
                return true;
            }, ok -> {
                toast("Сохранено");
                refresh();
            });
        };
    }

    private void copyText(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("ARSCM", s));
        toast("Скопировано в буфер обмена");
    }

    // ------------------------------------------------------------ файловые операции (фон)

    private void writeFile(File f, int src, byte[] data) throws Exception {
        if (src == FileItem.VDISK) {
            vfs(f.getAbsolutePath()).writeBytes(VirtualSd.inner(f.getAbsolutePath()), data);
            return;
        }
        Shell sh = shellFor(src);
        if (sh == null) {
            Utils.writeFile(f, data);
        } else {
            ready(sh).write(f.getAbsolutePath(), data);
        }
    }

    private boolean exists(File f, Shell sh) throws Exception {
        if (VirtualSd.isVsd(f.getAbsolutePath())) return vfs(f.getAbsolutePath()).exists(VirtualSd.inner(f.getAbsolutePath()));
        return sh == null ? f.exists() : sh.exists(f.getAbsolutePath());
    }

    /** «имя (1).ext» если такое уже есть. */
    private File unique(File dir, String name, Shell sh) throws Exception {
        File f = new File(dir, name);
        if (!exists(f, sh)) return f;
        String base = name, ex = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            base = name.substring(0, dot);
            ex = name.substring(dot);
        }
        for (int i = 1; i < 10000; i++) {
            f = new File(dir, base + " (" + i + ")" + ex);
            if (!exists(f, sh)) return f;
        }
        throw new Exception("Не удалось подобрать имя");
    }

    private void opDelete(FileItem it) throws Exception {
        if (it.src == FileItem.VDISK) {
            vfs(it.path).delete(VirtualSd.inner(it.path));
            return;
        }
        if (Utils.isDisk(it.name)) VirtualSd.close(new File(it.path));
        Shell sh = shellFor(it.src);
        if (sh != null) {
            ready(sh).run("rm -rf " + Shell.q(it.path));
        } else if (!Utils.deleteRecursive(new File(it.path)) && new File(it.path).exists()) {
            throw new Exception("Не удалось удалить: " + it.name);
        }
    }

    /** Копирование/перемещение одного объекта в папку назначения. */
    private void opTransfer(FileItem src, File dstDir, int dstSrc, boolean cut) throws Exception {
        String sp = src.path;
        if (cut && new File(sp).getParentFile() != null && new File(sp).getParentFile().getAbsolutePath().equals(dstDir.getAbsolutePath())) {
            return; // перемещение в ту же папку — ничего не делаем
        }
        if (src.dir && (dstDir.getAbsolutePath() + "/").startsWith(sp + "/")) {
            throw new Exception("Нельзя копировать папку внутрь самой себя: " + src.name);
        }
        if (src.src == FileItem.VDISK || dstSrc == FileItem.VDISK) {
            transferVsd(src, dstDir, dstSrc, cut);
            return;
        }
        Shell sh = null;
        if (src.src == FileItem.ROOT || dstSrc == FileItem.ROOT) sh = ready(Shell.ROOT);
        else if (src.src == FileItem.SHIZUKU || dstSrc == FileItem.SHIZUKU) sh = ready(Shell.SHIZUKU);
        File dst = unique(dstDir, src.name, sh);
        if (sh == null) {
            File s = new File(sp);
            if (cut && s.renameTo(dst)) return;
            Utils.copyRecursive(s, dst);
            if (cut) Utils.deleteRecursive(s);
        } else {
            sh.run((cut ? "mv " : "cp -r ") + Shell.q(sp) + " " + Shell.q(dst.getAbsolutePath()));
        }
    }

    /** Копирование/перемещение, где участвует виртуальная SD-карта. */
    private void transferVsd(FileItem src, File dstDir, int dstSrc, boolean cut) throws Exception {
        boolean sV = src.src == FileItem.VDISK, dV = dstSrc == FileItem.VDISK;
        Shell dsh = dV ? null : shellFor(dstSrc);
        File dst = unique(dstDir, src.name, dsh == null ? null : ready(dsh));
        if (sV && dV) {
            FatFs a = vfs(src.path), b = vfs(dst.getAbsolutePath());
            String si = VirtualSd.inner(src.path), di = VirtualSd.inner(dst.getAbsolutePath());
            if (cut && a == b) {
                a.move(si, di);
                return;
            }
            FatFs.copy(a, si, b, di);
            if (cut) a.delete(si);
            return;
        }
        File tmpRoot = Utils.outDir(".tmp");
        if (dV) {
            FatFs b = vfs(dst.getAbsolutePath());
            String di = VirtualSd.inner(dst.getAbsolutePath());
            File local = new File(src.path);
            File tmp = null;
            if (src.src != FileItem.LOCAL || !local.canRead()) {
                Shell sh = ready(src.shell() != null ? src.shell() : Shell.ROOT);
                if (src.dir) {
                    tmp = new File(tmpRoot, "in_" + System.currentTimeMillis());
                    sh.run("mkdir -p " + Shell.q(tmp.getAbsolutePath()) + " && cp -r " + Shell.q(src.path) + " " + Shell.q(tmp.getAbsolutePath() + "/"));
                    local = new File(tmp, src.name);
                } else {
                    local = sh.copyToCache(src.path, new File(getCacheDir(), "xfer"));
                    tmp = local;
                }
            }
            try {
                b.importFrom(local, di, null);
            } finally {
                if (tmp != null) Utils.deleteRecursive(tmp);
            }
            if (cut) opDelete(src);
            return;
        }
        // с виртуальной SD наружу
        FatFs a = vfs(src.path);
        String si = VirtualSd.inner(src.path);
        if (dsh == null) {
            a.exportTo(si, dst);
        } else {
            File tmp = new File(tmpRoot, "out_" + System.currentTimeMillis());
            try {
                a.exportTo(si, new File(tmp, src.name));
                dsh.run("cp -r " + Shell.q(new File(tmp, src.name).getAbsolutePath()) + " " + Shell.q(dst.getAbsolutePath()));
            } finally {
                Utils.deleteRecursive(tmp);
            }
        }
        if (cut) a.delete(si);
    }

    // ------------------------------------------------------------ меню элемента

    private void itemMenu(final RowAdapter.Row row) {
        final FileItem it = (FileItem) row.tag;
        final File f = new File(it.path);
        final boolean modify = canModify(it);
        final List<String> labels = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();

        if (!it.dir) {
            labels.add("Открыть как…");
            acts.add(() -> withLocal(it, lf -> openAsDialog(it, lf)));
            if (it.size < 4 * 1024 * 1024) {
                labels.add(modify ? "Редактировать" : "Открыть в редакторе");
                acts.add(() -> editText(it));
            }
        }
        labels.add("Выбрать (несколько)");
        acts.add(() -> toggleSelect(row));
        if (!it.dir && Utils.isArchive(it.name)) {
            if (modify && it.src == FileItem.LOCAL) {
                labels.add("Распаковать сюда");
                acts.add(() -> extractArchive(it, new File(f.getParentFile(), Utils.baseName(it.name))));
            }
            labels.add("Распаковать в ARSCM/extracted");
            acts.add(() -> extractArchive(it, Utils.outDir("extracted/" + Utils.baseName(it.name))));
        }
        if (!it.dir && Utils.isDisk(it.name) && it.src == FileItem.LOCAL) {
            labels.add("Подключить как SD-карту (FAT32)");
            acts.add(() -> attachImage(f));
        }
        labels.add("Копировать");
        acts.add(() -> setClip(Collections.singletonList(it), false));
        if (modify) {
            labels.add("Вырезать");
            acts.add(() -> setClip(Collections.singletonList(it), true));
            labels.add("Переименовать");
            acts.add(() -> rename(it));
            labels.add("Дублировать");
            acts.add(() -> async("Копирование…", () -> {
                opTransfer(it, f.getParentFile(), it.src, false);
                return true;
            }, ok -> refresh()));
            labels.add("Удалить");
            acts.add(() -> delete(Collections.singletonList(it)));
        }
        labels.add("Сжать в ZIP");
        acts.add(() -> zip(Collections.singletonList(it)));
        if (!it.dir) {
            labels.add("Поделиться");
            acts.add(() -> share(Collections.singletonList(it)));
            labels.add("Открыть в другом приложении");
            acts.add(() -> withLocal(it, this::openExternal));
            labels.add("Контрольные суммы (MD5/SHA)");
            acts.add(() -> checksums(it));
        } else {
            labels.add("Добавить в закладки");
            acts.add(() -> addBookmark(it.path));
        }
        if ((it.src == FileItem.ROOT || it.src == FileItem.SHIZUKU) && modify) {
            labels.add("Права доступа (chmod)");
            acts.add(() -> chmod(it));
        }
        labels.add("Копировать путь");
        acts.add(() -> copyText(it.path));
        labels.add("Свойства");
        acts.add(() -> properties(it));

        dialog().setTitle(it.name)
                .setItems(labels.toArray(new String[0]), (d, w) -> acts.get(w).run())
                .show();
    }

    private void setClip(List<FileItem> items, boolean cut) {
        clip.clear();
        clip.addAll(items);
        clipCut = cut;
        String what = items.size() == 1 ? items.get(0).name : items.size() + " объект.";
        toast((cut ? "Вырезано: " : "Скопировано: ") + what + "\nОткройте папку назначения и нажмите «Вставить»");
        if (!selected.isEmpty()) clearSelection();
        else updateSelectionUi();
    }

    private void extractArchive(final FileItem it, final File dest) {
        withLocal(it, f -> async("Распаковка " + it.name + "…", () -> {
            try (ZipFile z = new ZipFile(f)) {
                return ZipUtils.extract(z, "", dest);
            }
        }, n -> {
            toast("Распаковано файлов: " + n + "\n" + dest.getAbsolutePath());
            refresh();
        }));
    }

    private void rename(final FileItem it) {
        TextInputLayout[] h = new TextInputLayout[1];
        final EditText et = inputField(h, "Новое имя", it.name);
        dialog().setTitle("Переименовать").setView(h[0])
                .setPositiveButton("OK", (d, w) -> {
                    final String n = et.getText().toString().trim();
                    if (n.isEmpty() || n.contains("/") || n.equals(it.name)) return;
                    final File src = new File(it.path);
                    final File dst = new File(src.getParentFile(), n);
                    async("Переименование…", () -> {
                        if (it.src == FileItem.VDISK) {
                            String in = VirtualSd.inner(it.path);
                            vfs(it.path).move(in, FatFs.parent(in) + "/" + n);
                            return true;
                        }
                        Shell sh = shellFor(it.src);
                        if (exists(dst, sh)) throw new Exception("Уже существует: " + n);
                        if (sh != null) {
                            ready(sh).run("mv " + Shell.q(src.getAbsolutePath()) + " " + Shell.q(dst.getAbsolutePath()));
                        } else if (!src.renameTo(dst)) {
                            throw new Exception("Не удалось переименовать");
                        }
                        return true;
                    }, ok -> refresh());
                })
                .setNegativeButton("Отмена", null).show();
        // выделить имя без расширения
        int dot = it.dir ? -1 : it.name.lastIndexOf('.');
        et.setSelection(0, dot > 0 ? dot : it.name.length());
    }

    private void delete(final List<FileItem> items) {
        String msg = items.size() == 1 ? items.get(0).path : items.size() + " объект(ов) будут удалены без возможности восстановления";
        boolean system = false;
        for (FileItem i : items) if (i.src == FileItem.ROOT) system = true;
        dialog().setTitle("Удалить?").setMessage(msg + (system ? "\n\n⚠ Это системные файлы (root)." : ""))
                .setPositiveButton("Удалить", (d, w) -> async("Удаление…", () -> {
                    StringBuilder err = new StringBuilder();
                    for (FileItem it : items) {
                        try {
                            opDelete(it);
                        } catch (Exception e) {
                            err.append(e.getMessage()).append('\n');
                        }
                    }
                    if (err.length() > 0) throw new Exception(err.toString().trim());
                    return true;
                }, ok -> {
                    clip.removeAll(items);
                    refresh();
                }))
                .setNegativeButton("Отмена", null).show();
    }

    /**
     * Вставка: память ↔ Android/data (Shizuku) ↔ система (root). С root — в любую сторону.
     * При совпадении имён создаётся «имя (1)».
     */
    private void paste() {
        if (clip.isEmpty() || current == null) return;
        final List<FileItem> items = new ArrayList<>(clip);
        final boolean cut = clipCut;
        final int dstSrc = currentSrc;
        final File dstDir = current;
        async(cut ? "Перемещение…" : "Копирование…", () -> {
            StringBuilder err = new StringBuilder();
            for (FileItem it : items) {
                try {
                    opTransfer(it, dstDir, dstSrc, cut);
                } catch (Exception e) {
                    err.append(it.name).append(": ").append(e.getMessage()).append('\n');
                }
            }
            if (err.length() > 0) throw new Exception(err.toString().trim());
            return true;
        }, ok -> {
            if (cut) clip.clear();
            toast(cut ? "Перемещено" : "Скопировано");
            refresh();
        });
    }

    private void mkdir() {
        TextInputLayout[] h = new TextInputLayout[1];
        final EditText et = inputField(h, "Имя папки", null);
        dialog().setTitle("Новая папка").setView(h[0])
                .setPositiveButton("Создать", (d, w) -> {
                    final String n = et.getText().toString().trim();
                    if (n.isEmpty()) return;
                    final File nd = new File(current, n);
                    final int src = currentSrc;
                    async(null, () -> {
                        if (src == FileItem.VDISK) {
                            vfs(nd.getAbsolutePath()).mkdirs(VirtualSd.inner(nd.getAbsolutePath()));
                            return true;
                        }
                        Shell sh = shellFor(src);
                        if (sh != null) ready(sh).run("mkdir -p " + Shell.q(nd.getAbsolutePath()));
                        else if (!nd.mkdirs()) throw new Exception("Не удалось создать папку");
                        return true;
                    }, ok -> refresh());
                })
                .setNegativeButton("Отмена", null).show();
    }

    private void newFile() {
        TextInputLayout[] h = new TextInputLayout[1];
        final EditText et = inputField(h, "Имя файла", "новый.txt");
        dialog().setTitle("Новый файл").setView(h[0])
                .setPositiveButton("Создать", (d, w) -> {
                    final String n = et.getText().toString().trim();
                    if (n.isEmpty() || n.contains("/")) return;
                    final File nf = new File(current, n);
                    final int src = currentSrc;
                    async(null, () -> {
                        Shell sh = shellFor(src);
                        if (exists(nf, sh)) throw new Exception("Уже существует: " + n);
                        if (src == FileItem.VDISK) writeFile(nf, src, new byte[0]);
                        else if (sh != null) ready(sh).run("touch " + Shell.q(nf.getAbsolutePath()));
                        else if (!nf.createNewFile()) throw new Exception("Не удалось создать файл");
                        return new FileItem(n, nf.getAbsolutePath(), false, 0, System.currentTimeMillis(), src);
                    }, item -> {
                        refresh();
                        showEditor(item, "");
                    });
                })
                .setNegativeButton("Отмена", null).show();
    }

    private void chmod(final FileItem it) {
        final Shell sh = shellFor(it.src);
        if (sh == null) return;
        async(null, () -> ready(sh).exec("stat -c '%a %A %U:%G' " + Shell.q(it.path)).trim(), cur -> {
            LinearLayout l = new LinearLayout(this);
            l.setOrientation(LinearLayout.VERTICAL);
            TextInputLayout[] h = new TextInputLayout[1];
            String mode = cur.contains(" ") ? cur.substring(0, cur.indexOf(' ')) : "644";
            final EditText et = inputField(h, "Права (восьмеричные, напр. 644, 755)", mode);
            et.setInputType(InputType.TYPE_CLASS_NUMBER);
            l.addView(h[0]);
            final CheckBox rec = new CheckBox(this);
            rec.setText("Рекурсивно (для папок)");
            rec.setVisibility(it.dir ? View.VISIBLE : View.GONE);
            int p = (int) (20 * getResources().getDisplayMetrics().density);
            rec.setPadding(p / 2, 0, 0, 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.leftMargin = p;
            l.addView(rec, lp);
            dialog().setTitle("Права: " + it.name).setMessage("Сейчас: " + cur).setView(l)
                    .setPositiveButton("Применить", (d, w) -> {
                        final String m = et.getText().toString().trim();
                        if (!m.matches("[0-7]{3,4}")) {
                            toast("Неверный формат прав");
                            return;
                        }
                        async(null, () -> sh.run("chmod " + (rec.isChecked() ? "-R " : "") + m + " " + Shell.q(it.path)),
                                o -> {
                                    toast("Права изменены: " + m);
                                    refresh();
                                });
                    })
                    .setNegativeButton("Отмена", null).show();
        });
    }

    private void remount() {
        final String p = current != null ? current.getAbsolutePath() : "/";
        dialog().setTitle("Перемонтировать в RW?")
                .setMessage("Попробовать перемонтировать раздел с " + p + " для записи (mount -o rw,remount).\n\n"
                        + "На многих новых прошивках (system-as-root, EROFS, dm-verity) это невозможно без модулей Magisk/KernelSU.")
                .setPositiveButton("Перемонтировать", (d, w) -> async("mount…", () -> {
                    String q = Shell.q(p);
                    return ready(Shell.ROOT).run("mp=$(df " + q + " 2>/dev/null | tail -n 1 | awk '{print $NF}'); "
                            + "[ -z \"$mp\" ] && mp=/; mount -o rw,remount \"$mp\" 2>&1 || mount -o rw,remount / 2>&1; "
                            + "echo \"Точка монтирования: $mp\"; grep \" $mp \" /proc/mounts | head -n 1");
                }, out -> dialog().setTitle("Готово").setMessage(out).setPositiveButton("OK", null).show()))
                .setNegativeButton("Отмена", null).show();
    }

    // ------------------------------------------------------------ ZIP / поделиться / суммы

    private void zip(final List<FileItem> items) {
        for (FileItem it : items) {
            if (it.src != FileItem.LOCAL || !new File(it.path).canRead()) {
                toast("Сжатие доступно только для файлов в обычной памяти");
                return;
            }
        }
        final File dir = current != null && writable(current, currentSrc) && currentSrc == FileItem.LOCAL && searchQuery == null
                ? current : Utils.outDir("zips");
        String def = items.size() == 1 ? Utils.baseName(items.get(0).name) : "архив";
        TextInputLayout[] h = new TextInputLayout[1];
        final EditText et = inputField(h, "Имя архива", def + ".zip");
        dialog().setTitle("Сжать в ZIP").setMessage("Папка: " + dir.getAbsolutePath()).setView(h[0])
                .setPositiveButton("Сжать", (d, w) -> {
                    String n = et.getText().toString().trim();
                    if (n.isEmpty()) return;
                    if (!Utils.lower(n).endsWith(".zip")) n += ".zip";
                    final String name = n;
                    async("Сжатие…", () -> {
                        File out = unique(dir, name, null);
                        int[] count = {0};
                        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(out))) {
                            for (FileItem it : items) zipAdd(z, new File(it.path), it.name, count);
                        }
                        return out.getAbsolutePath() + "\n(" + count[0] + " файл.)";
                    }, p -> {
                        toast("Создан архив: " + p);
                        if (!selected.isEmpty()) clearSelection();
                        refresh();
                    });
                })
                .setNegativeButton("Отмена", null).show();
    }

    private static void zipAdd(ZipOutputStream z, File f, String name, int[] count) throws Exception {
        if (f.isDirectory()) {
            z.putNextEntry(new ZipEntry(name + "/"));
            z.closeEntry();
            File[] ch = f.listFiles();
            if (ch != null) for (File c : ch) zipAdd(z, c, name + "/" + c.getName(), count);
            return;
        }
        ZipEntry e = new ZipEntry(name);
        e.setTime(f.lastModified());
        z.putNextEntry(e);
        try (InputStream in = new FileInputStream(f)) {
            Utils.copy(in, z);
        }
        z.closeEntry();
        count[0]++;
    }

    private void share(final List<FileItem> items) {
        async("Подготовка…", () -> {
            ArrayList<Uri> uris = new ArrayList<>();
            File cache = new File(getCacheDir(), "share");
            for (FileItem it : items) {
                if (it.dir) continue;
                File f = new File(it.path);
                if (it.src == FileItem.VDISK) {
                    f = new File(cache, it.name);
                    vfs(it.path).exportTo(VirtualSd.inner(it.path), f);
                } else if (it.src != FileItem.LOCAL || !f.canRead()) {
                    Shell sh = it.shell() != null ? it.shell() : Shell.ROOT;
                    f = ready(sh).copyToCache(it.path, cache);
                } else if (!inStorage(f)) {
                    File c = new File(cache, f.getName());
                    Utils.copyRecursive(f, c);
                    f = c;
                }
                uris.add(uriFor(f));
            }
            if (uris.isEmpty()) throw new Exception("Папки отправить нельзя — сожмите их в ZIP");
            return uris;
        }, uris -> {
            Intent i;
            if (uris.size() == 1) {
                i = new Intent(Intent.ACTION_SEND);
                i.putExtra(Intent.EXTRA_STREAM, uris.get(0));
                i.setType(mimeOf(items.get(0).name));
            } else {
                i = new Intent(Intent.ACTION_SEND_MULTIPLE);
                i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                i.setType("*/*");
            }
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                startActivity(Intent.createChooser(i, "Поделиться"));
            } catch (Exception e) {
                toast("Нет приложений для отправки");
            }
        });
    }

    private void checksums(final FileItem it) {
        withLocal(it, f -> async("Подсчёт сумм…", () -> {
            MessageDigest md5 = MessageDigest.getInstance("MD5");
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            try (InputStream in = new FileInputStream(f)) {
                int r;
                while ((r = in.read(buf)) > 0) {
                    md5.update(buf, 0, r);
                    sha1.update(buf, 0, r);
                    sha256.update(buf, 0, r);
                }
            }
            return "MD5:\n" + hex(md5.digest()) + "\n\nSHA-1:\n" + hex(sha1.digest()) + "\n\nSHA-256:\n" + hex(sha256.digest());
        }, s -> dialog().setTitle(it.name).setMessage(s)
                .setPositiveButton("OK", null)
                .setNeutralButton("Копировать", (d, w) -> copyText(s)).show()));
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    // ------------------------------------------------------------ свойства

    private void properties(final FileItem it) {
        async("Свойства…", () -> {
            StringBuilder sb = new StringBuilder();
            sb.append("Путь: ").append(it.path).append('\n');
            sb.append("Тип: ").append(it.dir ? "папка" : "файл").append('\n');
            File f = new File(it.path);
            Shell sh = shellFor(it.src);
            if (it.dir) {
                long[] r = {0, 0, 0};
                if (it.src == FileItem.VDISK) {
                    r = vfs(it.path).du(VirtualSd.inner(it.path));
                } else if (sh != null) {
                    String q = Shell.q(it.path);
                    String out = ready(sh).exec("du -sk " + q + " 2>/dev/null | cut -f1; find " + q + " -type f 2>/dev/null | wc -l; find "
                            + q + " -mindepth 1 -type d 2>/dev/null | wc -l");
                    String[] p = out.trim().split("\\s+");
                    try {
                        r[0] = Long.parseLong(p[0]) * 1024;
                        r[1] = Long.parseLong(p[1]);
                        r[2] = Long.parseLong(p[2]);
                    } catch (Exception ignored) {
                    }
                } else {
                    dirSize(f, r);
                }
                sb.append("Размер: ").append(Utils.size(r[0])).append(" (").append(r[0]).append(" Б)\n");
                sb.append("Содержит: ").append(r[1]).append(" файл., ").append(r[2]).append(" папок\n");
            } else {
                sb.append("Размер: ").append(Utils.size(it.size)).append(" (").append(it.size).append(" Б)\n");
                sb.append("MIME: ").append(mimeOf(it.name)).append('\n');
            }
            sb.append("Изменён: ").append(Utils.date(it.modified)).append('\n');
            if (sh != null && sh.isReady()) {
                String st = sh.exec("stat -c '%A (%a)  %U:%G' " + Shell.q(it.path) + " 2>/dev/null").trim();
                if (!st.isEmpty()) sb.append("Права: ").append(st).append('\n');
                String ctx = sh.exec("ls -Zd " + Shell.q(it.path) + " 2>/dev/null").trim();
                if (ctx.contains("u:object_r")) sb.append("SELinux: ").append(ctx.split("\\s+")[0]).append('\n');
            } else {
                sb.append("Права: ").append(f.canRead() ? "r" : "-").append(f.canWrite() ? "w" : "-")
                        .append(f.canExecute() ? "x" : "-").append(" (для ARSCM)\n");
            }
            String access;
            if (it.src == FileItem.VDISK) access = "виртуальная SD-карта (FAT32)";
            else if (it.src == FileItem.ROOT) access = "через root (чтение и запись)";
            else if (it.src == FileItem.SHIZUKU) access = "через Shizuku (чтение и запись)";
            else access = canModify(it) ? "чтение и запись" : "только чтение";
            sb.append("Доступ: ").append(access).append('\n');
            if (Utils.isApk(it.name) && it.src == FileItem.LOCAL) {
                try {
                    PackageInfo pi = getPackageManager().getPackageArchiveInfo(it.path, 0);
                    if (pi != null) {
                        sb.append("\nПакет: ").append(pi.packageName).append('\n');
                        sb.append("Версия: ").append(pi.versionName).append(" (").append(pi.versionCode).append(")\n");
                    }
                } catch (Exception ignored) {
                }
            }
            return sb.toString();
        }, s -> dialog().setTitle(it.name).setMessage(s).setPositiveButton("OK", null)
                .setNeutralButton("Копировать путь", (d, w) -> copyText(it.path)).show());
    }

    private static void dirSize(File f, long[] r) {
        ArrayDeque<File> q = new ArrayDeque<>();
        q.add(f);
        while (!q.isEmpty()) {
            File[] ch = q.poll().listFiles();
            if (ch == null) continue;
            for (File c : ch) {
                if (c.isDirectory()) {
                    r[2]++;
                    q.add(c);
                } else {
                    r[0] += c.length();
                    r[1]++;
                }
            }
        }
    }

    // ------------------------------------------------------------ поиск

    private void searchDialog() {
        if (current == null) return;
        TextInputLayout[] h = new TextInputLayout[1];
        final EditText et = inputField(h, "Часть имени файла", null);
        dialog().setTitle("Поиск в " + current.getAbsolutePath()).setView(h[0])
                .setPositiveButton("Искать", (d, w) -> {
                    String q = et.getText().toString().trim();
                    if (!q.isEmpty()) search(q);
                })
                .setNegativeButton("Отмена", null).show();
    }

    private void search(final String q) {
        final File base = current;
        final int src = currentSrc;
        async("Поиск «" + q + "»…", () -> {
            List<FileItem> res = new ArrayList<>();
            Shell sh = shellFor(src);
            if (src == FileItem.VDISK) {
                vsdSearch(vfs(base.getAbsolutePath()), base.getAbsolutePath(), Utils.lower(q), res);
            } else if (sh != null) {
                String out = ready(sh).exec("find " + Shell.q(base.getAbsolutePath()) + " -mindepth 1 -iname "
                        + Shell.q("*" + q + "*") + " 2>/dev/null | head -n 2000 | while IFS= read -r f; do "
                        + "if [ -d \"$f\" ]; then t=d; else t=f; fi; echo \"$t|$(stat -c '%s|%Y' \"$f\" 2>/dev/null)|$f\"; done");
                for (String line : out.split("\n")) {
                    String[] p = line.split("\\|", 4);
                    if (p.length < 4 || p[3].isEmpty()) continue;
                    long size = 0, mod = 0;
                    try {
                        size = Long.parseLong(p[1].trim());
                        mod = Long.parseLong(p[2].trim()) * 1000;
                    } catch (Exception ignored) {
                    }
                    res.add(new FileItem(Utils.fileName(p[3]), p[3], "d".equals(p[0]), size, mod, src));
                }
            } else {
                String lq = Utils.lower(q);
                ArrayDeque<File> queue = new ArrayDeque<>();
                queue.add(base);
                while (!queue.isEmpty() && res.size() < 2000) {
                    File[] ch = queue.poll().listFiles();
                    if (ch == null) continue;
                    for (File c : ch) {
                        if (!showHidden && c.getName().startsWith(".")) continue;
                        if (Utils.lower(c.getName()).contains(lq)) res.add(FileItem.of(c));
                        if (c.isDirectory()) queue.add(c);
                    }
                }
            }
            Collections.sort(res, comparator());
            return res;
        }, res -> {
            searchQuery = q;
            selected.clear();
            List<RowAdapter.Row> rows = new ArrayList<>();
            for (FileItem it : res) rows.add(rowFor(it, true));
            adapter.set(rows);
            pathView.setText("Поиск «" + q + "» в " + base.getAbsolutePath());
            statusChip.setVisibility(View.VISIBLE);
            statusChip.setText("Найдено: " + res.size() + (res.size() >= 2000 ? "+" : "") + "  •  «Назад» — к папке");
            emptyView.setText("Ничего не найдено");
            list.setSelection(0);
            updateSelectionUi();
        });
    }

    private void vsdSearch(FatFs fs, String dirPath, String lq, List<FileItem> res) throws Exception {
        for (FatFs.Entry e : fs.list(VirtualSd.inner(dirPath))) {
            if (res.size() >= 2000) return;
            String p = dirPath + "/" + e.name;
            if (Utils.lower(e.name).contains(lq)) res.add(new FileItem(e.name, p, e.dir, e.size, e.mtime, FileItem.VDISK));
            if (e.dir) vsdSearch(fs, p, lq, res);
        }
    }

    // ------------------------------------------------------------ виртуальные SD-карты

    private void vsdDialog() {
        async(null, () -> {
            LinkedHashMap<String, File> d = VirtualSd.disks(prefs);
            List<String> info = new ArrayList<>();
            for (Map.Entry<String, File> e : d.entrySet()) {
                String s = e.getKey() + "\n" + Utils.size(e.getValue().length());
                try {
                    FatFs fs = VirtualSd.fs(prefs, VirtualSd.path(e.getKey(), ""));
                    s += " • свободно " + Utils.size(fs.freeBytes());
                } catch (Exception ex) {
                    s += " • ошибка: " + ex.getMessage();
                }
                info.add(s);
            }
            return new Object[]{d, info};
        }, res -> {
            @SuppressWarnings("unchecked") final LinkedHashMap<String, File> d = (LinkedHashMap<String, File>) res[0];
            @SuppressWarnings("unchecked") final List<String> info = (List<String>) res[1];
            final List<String> names = new ArrayList<>(d.keySet());
            AlertDialog dlg = dialog().setTitle("Виртуальные SD-карты")
                    .setItems(info.toArray(new String[0]), (di, w) -> navigate(new File(VirtualSd.path(names.get(w), ""))))
                    .setMessage(d.isEmpty() ? "Здесь можно «отрезать» кусок памяти (в ГБ) под отдельный раздел FAT32. "
                            + "В ARSCM он виден как SD-карта: копируйте, перемещайте и удаляйте файлы как обычно.\n\n"
                            + "Долгое нажатие на карте — удалить или отключить." : null)
                    .setPositiveButton("Создать…", (di, w) -> createVsdDialog())
                    .setNegativeButton("Закрыть", null)
                    .show();
            ListView lv = dlg.getListView();
            if (lv != null) lv.setOnItemLongClickListener((p, v, pos, id) -> {
                dlg.dismiss();
                vsdItemMenu(names.get(pos), d.get(names.get(pos)));
                return true;
            });
        });
    }

    private void vsdItemMenu(final String name, final File img) {
        final boolean inDisks = img.getParentFile() != null && img.getParentFile().getAbsolutePath().equals(VirtualSd.dir().getAbsolutePath());
        String[] items = inDisks ? new String[]{"Открыть", "Показать файл образа", "Удалить карту (все файлы на ней)"}
                : new String[]{"Открыть", "Показать файл образа", "Отключить (файл образа останется)"};
        dialog().setTitle(name).setItems(items, (d, w) -> {
            if (w == 0) navigate(new File(VirtualSd.path(name, "")));
            else if (w == 1) navigate(img.getParentFile());
            else if (!inDisks) {
                VirtualSd.detach(prefs, img);
                toast("Отключено: " + name);
            } else {
                dialog().setTitle("Удалить «" + name + "»?")
                        .setMessage("Будет удалён файл образа " + img.getAbsolutePath() + " (" + Utils.size(img.length())
                                + ") вместе со ВСЕМИ файлами на этой карте. Место вернётся в память телефона.")
                        .setPositiveButton("Удалить", (d2, w2) -> async("Удаление…", () -> {
                            VirtualSd.close(img);
                            if (!img.delete()) throw new Exception("Не удалось удалить образ");
                            return true;
                        }, ok -> {
                            toast("Карта удалена");
                            if (current != null && VirtualSd.isVsd(current.getAbsolutePath())) navigate(storage);
                        }))
                        .setNegativeButton("Отмена", null).show();
            }
        }).show();
    }

    private void createVsdDialog() {
        float dp = getResources().getDisplayMetrics().density;
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        TextInputLayout[] h1 = new TextInputLayout[1], h2 = new TextInputLayout[1];
        int n = 1;
        while (new File(VirtualSd.dir(), "sdcard" + n + ".img").exists()) n++;
        final EditText name = inputField(h1, "Имя", "sdcard" + n);
        final EditText size = inputField(h2, "Размер, ГБ (например 2 или 0.5)", "1");
        size.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        l.addView(h1[0]);
        l.addView(h2[0]);
        final CheckBox fill = new CheckBox(this);
        fill.setText("Сразу занять место (надёжнее, создаётся дольше)");
        fill.setChecked(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = (int) (16 * dp);
        lp.topMargin = (int) (8 * dp);
        l.addView(fill, lp);
        long free = 0;
        try {
            free = new StatFs(storage.getAbsolutePath()).getAvailableBytes();
        } catch (Exception ignored) {
        }
        final long freeB = free;
        dialog().setTitle("Новая виртуальная SD-карта")
                .setMessage("Свободно в памяти: " + Utils.size(free) + "\nФайловая система: FAT32 (файлы до 4 ГБ).\n"
                        + "Образ: /sdcard/ARSCM/disks/<имя>.img")
                .setView(l)
                .setPositiveButton("Создать", (d, w) -> {
                    final String nm = name.getText().toString().trim().replaceAll("[^\\w\\-а-яА-ЯёЁ ]", "_");
                    double gb;
                    try {
                        gb = Double.parseDouble(size.getText().toString().trim().replace(',', '.'));
                    } catch (Exception e) {
                        toast("Неверный размер");
                        return;
                    }
                    final long bytes = (long) (gb * 1024 * 1024 * 1024) / (1 << 20) * (1 << 20);
                    final File img = new File(VirtualSd.dir(), nm + ".img");
                    if (nm.isEmpty() || img.exists()) {
                        toast("Такое имя уже занято");
                        return;
                    }
                    if (bytes < 64L << 20) {
                        toast("Минимум 64 МБ (0.07 ГБ)");
                        return;
                    }
                    if (bytes > freeB - (256L << 20)) {
                        toast("Недостаточно места: свободно " + Utils.size(freeB) + " (нужен запас 256 МБ)");
                        return;
                    }
                    final boolean doFill = fill.isChecked();
                    asyncProgress("Создание «" + nm + "»", sink -> {
                        sink.update(doFill ? "Резервирование места…" : "Форматирование…", doFill ? 0 : -1);
                        try {
                            FatFs.format(img, bytes, nm, doFill, (done, total) ->
                                    sink.update("Резервирование: " + Utils.size(done) + " из " + Utils.size(total),
                                            (int) (done * 100 / Math.max(1, total))));
                        } catch (Exception e) {
                            img.delete();
                            throw e;
                        }
                        return img;
                    }, f -> {
                        toast("Создана SD-карта «" + nm + "» на " + Utils.size(bytes));
                        navigate(new File(VirtualSd.path(Utils.baseName(f.getName()), "")));
                    });
                })
                .setNegativeButton("Отмена", null).show();
    }

    private void attachImage(final File f) {
        async("Проверка образа…", () -> FatFs.isFat32(f), ok -> {
            if (!ok) {
                toast("Подключить как SD можно только образ FAT32. Другие образы открываются для просмотра.");
                return;
            }
            if (!f.getParentFile().getAbsolutePath().equals(VirtualSd.dir().getAbsolutePath())) VirtualSd.attach(prefs, f);
            for (Map.Entry<String, File> e : VirtualSd.disks(prefs).entrySet()) {
                if (e.getValue().getAbsolutePath().equals(f.getAbsolutePath())) {
                    navigate(new File(VirtualSd.path(e.getKey(), "")));
                    return;
                }
            }
        });
    }

    // ------------------------------------------------------------ закладки и хранилища

    private List<String> bookmarks() {
        String s = prefs.getString("bookmarks", "");
        List<String> r = new ArrayList<>();
        for (String p : s.split("\n")) if (!p.trim().isEmpty()) r.add(p);
        return r;
    }

    private void saveBookmarks(List<String> b) {
        StringBuilder sb = new StringBuilder();
        for (String p : b) sb.append(p).append('\n');
        prefs.edit().putString("bookmarks", sb.toString()).apply();
    }

    private void addBookmark(String path) {
        List<String> b = bookmarks();
        if (!b.contains(path)) b.add(path);
        saveBookmarks(b);
        toast("Добавлено в закладки: " + path);
    }

    private void bookmarksDialog() {
        final List<String> b = bookmarks();
        String[] items = new String[b.size()];
        for (int i = 0; i < items.length; i++) items[i] = Utils.fileName(b.get(i)) + "\n" + b.get(i);
        AlertDialog dlg = dialog().setTitle("Закладки")
                .setItems(items, (d, w) -> navigate(new File(b.get(w))))
                .setMessage(b.isEmpty() ? "Закладок пока нет. Долгое нажатие на закладке — удалить." : null)
                .setPositiveButton("Добавить текущую", (d, w) -> {
                    if (current != null) addBookmark(current.getAbsolutePath());
                })
                .setNegativeButton("Закрыть", null)
                .show();
        ListView lv = dlg.getListView();
        if (lv != null) {
            lv.setOnItemLongClickListener((p, v, pos, id) -> {
                final String path = b.get(pos);
                dialog().setTitle("Удалить закладку?").setMessage(path)
                        .setPositiveButton("Удалить", (d2, w2) -> {
                            List<String> nb = bookmarks();
                            nb.remove(path);
                            saveBookmarks(nb);
                            dlg.dismiss();
                            bookmarksDialog();
                        })
                        .setNegativeButton("Отмена", null).show();
                return true;
            });
        }
    }

    private void storagesDialog() {
        final List<File> roots = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        roots.add(storage);
        labels.add("Внутренняя память" + space(storage));
        File[] ext = getExternalFilesDirs(null);
        for (int i = 1; ext != null && i < ext.length; i++) {
            if (ext[i] == null) continue;
            String p = ext[i].getAbsolutePath();
            int k = p.indexOf("/Android/data");
            File r = new File(k > 0 ? p.substring(0, k) : p);
            roots.add(r);
            labels.add("SD-карта / USB (" + r.getName() + ")" + space(r));
        }
        for (Map.Entry<String, File> e : VirtualSd.disks(prefs).entrySet()) {
            roots.add(new File(VirtualSd.path(e.getKey(), "")));
            labels.add("Вирт. SD «" + e.getKey() + "» • " + Utils.size(e.getValue().length()));
        }
        String[][] sys = {{"/", "Корень /"}, {"/system", "/system"}, {"/vendor", "/vendor"}, {"/data", "/data (нужен root)"},
                {"/data/app", "/data/app — установленные APK"}, {"/data/data", "/data/data — данные приложений"}};
        for (String[] s : sys) {
            roots.add(new File(s[0]));
            labels.add(s[1] + (rootMode ? "  • запись" : "  • просмотр"));
        }
        dialog().setTitle("Хранилища")
                .setItems(labels.toArray(new String[0]), (d, w) -> navigate(roots.get(w)))
                .setNegativeButton("Закрыть", null).show();
    }

    private static String space(File f) {
        try {
            StatFs st = new StatFs(f.getAbsolutePath());
            return "\nСвободно " + Utils.size(st.getAvailableBytes()) + " из " + Utils.size(st.getTotalBytes());
        } catch (Exception e) {
            return "";
        }
    }

    private void sortDialog() {
        dialog().setTitle("Сортировка")
                .setSingleChoiceItems(SORTS, sortMode, (d, w) -> {
                    sortMode = w;
                    prefs.edit().putInt("sort", w).apply();
                    d.dismiss();
                    refresh();
                })
                .setNegativeButton("Отмена", null).show();
    }

    // ------------------------------------------------------------ главное меню

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(G_NORMAL, M_UP, 0, "Вверх").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(G_NORMAL, M_SEARCH, 0, "Поиск").setIcon(R.drawable.ic_search).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(G_NORMAL, M_MUSIC, 1, "Сейчас играет ♪");
        menu.add(G_NORMAL, M_STORAGES, 2, "Хранилища…");
        menu.add(G_NORMAL, M_BOOKMARKS, 3, "Закладки…");
        menu.add(G_NORMAL, M_VSD, 3, "Виртуальные SD-карты…");
        menu.add(G_NORMAL, M_ROOTDIR, 4, "Корень /");
        menu.add(G_NORMAL, M_STORAGE, 5, "Внутренняя память");
        menu.add(G_NORMAL, M_ADATA, 6, "Android/data");
        menu.add(G_NORMAL, M_ARSCM, 7, "Папка ARSCM (извлечённое)");
        menu.add(G_NORMAL, M_GOTO, 8, "Перейти к пути…");
        menu.add(G_NORMAL, M_NEWFILE, 9, "Новый файл");
        menu.add(G_NORMAL, M_MKDIR, 10, "Новая папка");
        menu.add(G_NORMAL, M_SELECTALL, 11, "Выбрать все");
        menu.add(G_NORMAL, M_SORT, 12, "Сортировка…");
        menu.add(G_NORMAL, M_HIDDEN, 13, "Скрытые файлы").setCheckable(true);
        menu.add(G_NORMAL, M_ROOT, 14, "Root (чтение и запись)").setCheckable(true);
        menu.add(G_NORMAL, M_SHIZUKU, 15, "Shizuku (Android/data)").setCheckable(true);
        menu.add(G_NORMAL, M_REMOUNT, 16, "Перемонтировать раздел в RW");
        menu.add(G_NORMAL, M_CLEARCLIP, 17, "Очистить буфер");
        menu.add(G_NORMAL, M_REFRESH, 18, "Обновить");
        menu.add(G_NORMAL, M_ABOUT, 19, "О программе");

        menu.add(G_SEL, S_COPY, 0, "Копировать");
        menu.add(G_SEL, S_CUT, 1, "Вырезать");
        menu.add(G_SEL, S_DELETE, 2, "Удалить");
        menu.add(G_SEL, S_ZIP, 3, "Сжать в ZIP");
        menu.add(G_SEL, S_SHARE, 4, "Поделиться");
        menu.add(G_SEL, S_ALL, 5, "Выбрать все");
        menu.add(G_SEL, S_NONE, 6, "Снять выделение").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        boolean sel = !selected.isEmpty();
        menu.setGroupVisible(G_NORMAL, !sel);
        menu.setGroupVisible(G_SEL, sel);
        if (sel) {
            boolean modify = true;
            for (FileItem it : selected.values()) if (!canModify(it)) modify = false;
            menu.findItem(S_CUT).setVisible(modify);
            menu.findItem(S_DELETE).setVisible(modify);
            return true;
        }
        boolean w = current != null && searchQuery == null && writable(current, currentSrc);
        menu.findItem(M_ROOT).setChecked(rootMode);
        menu.findItem(M_SHIZUKU).setChecked(shizukuMode);
        menu.findItem(M_HIDDEN).setChecked(showHidden);
        menu.findItem(M_MKDIR).setVisible(w);
        menu.findItem(M_NEWFILE).setVisible(w);
        menu.findItem(M_REMOUNT).setVisible(rootMode && currentSrc == FileItem.ROOT && searchQuery == null);
        menu.findItem(M_CLEARCLIP).setVisible(!clip.isEmpty());
        MusicService ms = MusicService.get();
        menu.findItem(M_MUSIC).setVisible(ms != null && !ms.playlist.isEmpty());
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case M_UP:
                if (searchQuery != null) refresh();
                else if (current != null && parentOf(current) != null) navigate(parentOf(current));
                return true;
            case M_SEARCH: searchDialog(); return true;
            case M_STORAGES: storagesDialog(); return true;
            case M_BOOKMARKS: bookmarksDialog(); return true;
            case M_VSD: vsdDialog(); return true;
            case M_ROOTDIR: navigate(new File("/")); return true;
            case M_STORAGE: navigate(storage); return true;
            case M_ADATA: navigate(new File(storage, "Android/data")); return true;
            case M_ARSCM: navigate(Utils.outDir("")); return true;
            case M_GOTO: gotoDialog(); return true;
            case M_MUSIC: MusicActivity.open(this, null, 0); return true;
            case M_MKDIR: mkdir(); return true;
            case M_NEWFILE: newFile(); return true;
            case M_SELECTALL: case S_ALL: selectAll(); return true;
            case M_SORT: sortDialog(); return true;
            case M_REFRESH: refresh(); return true;
            case M_SHIZUKU: toggleShizuku(); return true;
            case M_ROOT: toggleRoot(); return true;
            case M_REMOUNT: remount(); return true;
            case M_CLEARCLIP:
                clip.clear();
                updateSelectionUi();
                return true;
            case M_HIDDEN:
                showHidden = !showHidden;
                prefs.edit().putBoolean("hidden", showHidden).apply();
                refresh();
                return true;
            case S_COPY: setClip(selection(), false); return true;
            case S_CUT: setClip(selection(), true); return true;
            case S_DELETE: delete(selection()); clearSelection(); return true;
            case S_ZIP: zip(selection()); return true;
            case S_SHARE: share(selection()); return true;
            case S_NONE: clearSelection(); return true;
            case M_ABOUT:
                dialog().setTitle("ARSCM 2.6")
                        .setMessage("Проводник с просмотром APK/ZIP, образов дисков (.img), ресурсов игр, 3D-моделей и музыки.\n\n"
                                + "• Без root: «/» и система — только просмотр\n"
                                + "• С root: чтение и запись везде, chmod, перемонтирование\n"
                                + "• Android/data и obb — через Shizuku или root\n"
                                + "• Виртуальные SD-карты: отдельный раздел FAT32 нужного размера в ГБ\n"
                                + "• Выделение нескольких файлов, поиск, сортировка, закладки, редактор текста, ZIP, MD5/SHA\n\n"
                                + "Извлечённые файлы: /sdcard/ARSCM/")
                        .setPositiveButton("OK", null).show();
                return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
