package com.arscm.explorer;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Игровые ресурсы: Unity .resource / .resS / .assets / .bundle, .pak, нестандартные .arsc и любые бинарники.
 * Ищет внутри картинки, звук (в т.ч. банки FSB5) и 3D-модели; есть «сырой» просмотр текстур.
 */
public class ResourceActivity extends BaseActivity {

    public static void open(Activity a, String path, String title) {
        a.startActivity(new Intent(a, ResourceActivity.class).putExtra("path", path).putExtra("title", title));
    }

    private static final String[] CATS = {"Все", "Изображения", "Звук", "Модели", "Прочее"};

    private String path, title;
    private RandomAccessFile raf;
    private MappedByteBuffer buf;
    private long fileLen;
    private List<ResScanner.Hit> hits = new ArrayList<>();
    private int category = -1; // -1 = все

    private TextView header, empty;
    private EditText search;
    private ChipGroup chips;
    private ListView list;
    private RowAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_list);
        path = getIntent().getStringExtra("path");
        title = getIntent().getStringExtra("title");
        if (title == null) title = Utils.fileName(path);
        setTitle(title);

        header = findViewById(R.id.header);
        empty = findViewById(R.id.empty);
        search = findViewById(R.id.search);
        chips = findViewById(R.id.chips);
        list = findViewById(R.id.list);
        adapter = new RowAdapter(this);
        adapter.setThumbs(thumbs, key -> bytes(hits.get(Integer.parseInt(key.substring(2)))));
        list.setAdapter(adapter);
        list.setEmptyView(empty);
        empty.setText("Сканирование…");

        list.setOnItemClickListener((p, v, pos, id) -> onClick((ResScanner.Hit) adapter.getItem(pos).tag));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            save((ResScanner.Hit) adapter.getItem(pos).tag);
            return true;
        });
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable s) { rebuild(); }
        });
        scan();
    }

    private void scan() {
        async("Поиск ресурсов…", () -> {
            raf = new RandomAccessFile(path, "r");
            fileLen = raf.length();
            long mapLen = Math.min(fileLen, Integer.MAX_VALUE - 64);
            buf = raf.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, mapLen);
            buf.order(ByteOrder.LITTLE_ENDIAN);
            List<ResScanner.Hit> r = ResScanner.scan(buf, 50000, null);
            for (ResScanner.Hit h : r) {
                if (h.viewable() && (h.width <= 0 || h.height <= 0)) {
                    try {
                        byte[] b = bytes(h);
                        int[] wh = Utils.imageSize(b, 0, b.length);
                        h.width = wh[0];
                        h.height = wh[1];
                    } catch (Throwable ignored) {
                    }
                }
            }
            return r;
        }, r -> {
            hits = r;
            setupChips();
            rebuild();
            if (fileLen > 4 && buf.get(0) == 'P' && buf.get(1) == 'K' && buf.get(2) == 3 && buf.get(3) == 4) {
                dialog().setTitle("Это ZIP-архив")
                        .setMessage("Внутри файла — ZIP. Открыть как архив?")
                        .setPositiveButton("Открыть", (d, w) -> ArchiveActivity.open(this, path, title))
                        .setNegativeButton("Нет", null).show();
            }
        });
    }

    private void setupChips() {
        int[] cnt = new int[4];
        for (ResScanner.Hit h : hits) cnt[h.category]++;
        chips.removeAllViews();
        for (int i = 0; i < CATS.length; i++) {
            int n = i == 0 ? hits.size() : cnt[i - 1];
            if (i > 0 && n == 0) continue;
            Chip c = (Chip) getLayoutInflater().inflate(R.layout.item_chip, chips, false);
            c.setId(View.generateViewId());
            c.setText(CATS[i] + " (" + n + ")");
            final int cat = i - 1;
            c.setOnClickListener(v -> {
                category = cat;
                rebuild();
            });
            chips.addView(c);
            if (i == 0) c.setChecked(true);
        }
        findViewById(R.id.chipScroll).setVisibility(View.VISIBLE);
        header.setText(title + "  •  " + Utils.size(fileLen) + "  •  найдено: " + hits.size()
                + (fileLen > Integer.MAX_VALUE ? "  (просканированы первые 2 ГБ)" : ""));
    }

    private int iconFor(ResScanner.Hit h) {
        switch (h.category) {
            case ResScanner.IMAGE: return R.drawable.ic_image;
            case ResScanner.AUDIO: return R.drawable.ic_audio;
            case ResScanner.MODEL: return R.drawable.ic_model;
            default: return R.drawable.ic_resource;
        }
    }

    private void rebuild() {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<RowAdapter.Row> rows = new ArrayList<>();
        for (int i = 0; i < hits.size(); i++) {
            ResScanner.Hit h = hits.get(i);
            if (category >= 0 && h.category != category) continue;
            String t = h.kind + " #" + (i + 1);
            String sub = (h.width > 0 ? h.width + "×" + h.height + "  •  " : "")
                    + Utils.size(h.length) + "  •  0x" + Integer.toHexString(h.offset)
                    + (h.info.isEmpty() ? "" : "  •  " + h.info);
            if (!q.isEmpty() && !(t + " " + sub).toLowerCase(Locale.ROOT).contains(q)) continue;
            RowAdapter.Row r = new RowAdapter.Row(t, sub, iconFor(h), h);
            if (h.viewable() && h.length < 16 * 1024 * 1024) r.thumb = "h:" + i;
            rows.add(r);
        }
        adapter.set(rows);
        empty.setText(hits.isEmpty()
                ? "Известные форматы не найдены.\n\nВ Unity-файлах .resS текстуры часто лежат «сырыми» (без заголовка): "
                + "попробуйте меню → «Сырой просмотр текстуры». Сжатые/зашифрованные данные показать нельзя."
                : "Ничего не найдено");
    }

    private byte[] bytes(ResScanner.Hit h) {
        byte[] out = new byte[h.length];
        ByteBuffer d = buf.duplicate();
        d.position(h.offset);
        d.get(out);
        return out;
    }

    private String fileNameFor(ResScanner.Hit h) {
        return Utils.safeName(Utils.baseName(title)) + "_" + h.kind.toLowerCase(Locale.ROOT)
                + "_0x" + Integer.toHexString(h.offset) + h.ext;
    }

    private File toCache(ResScanner.Hit h) throws Exception {
        File f = new File(getCacheDir(), "res/" + fileNameFor(h));
        Utils.writeFile(f, bytes(h));
        return f;
    }

    // ------------------------------------------------------------ действия

    private void onClick(final ResScanner.Hit h) {
        switch (h.kind) {
            case "PNG":
            case "JPEG":
            case "WEBP":
                async("Загрузка…", () -> bytes(h), b -> Viewers.showImage(this, fileNameFor(h), b, 0, b.length));
                break;
            case "OGG":
            case "WAV":
            case "MP3":
                async(null, () -> toCache(h), f -> Viewers.playAudio(this, f, fileNameFor(h)));
                break;
            case "FSB5":
                async("Разбор FSB5…", () -> {
                    VorbisHeaders.load(this);
                    return bytes(h);
                }, this::showFsb);
                break;
            case "GLB":
            case "FBX":
                async(null, () -> toCache(h), f -> ModelActivity.open(this, f.getAbsolutePath(), f.getName()));
                break;
            default:
                dialog().setTitle(h.kind)
                        .setMessage("Формат " + h.kind + (h.info.isEmpty() ? "" : " (" + h.info + ")")
                                + " нельзя показать на телефоне.\nСохранить файл для просмотра на ПК?")
                        .setPositiveButton("Сохранить", (d, w) -> save(h))
                        .setNegativeButton("Отмена", null).show();
        }
    }

    private File outDir() {
        return Utils.outDir("resources/" + Utils.safeName(Utils.baseName(title)));
    }

    private void save(final ResScanner.Hit h) {
        async("Сохранение…", () -> {
            File out = new File(outDir(), fileNameFor(h));
            Utils.writeFile(out, bytes(h));
            return out;
        }, f -> toast("Сохранено: " + f.getAbsolutePath()));
    }

    private void showFsb(final byte[] data) {
        final FsbParser.Bank bank;
        try {
            bank = FsbParser.parse(data);
        } catch (Exception e) {
            error(e);
            return;
        }
        String[] items = new String[bank.samples.size()];
        for (int i = 0; i < items.length; i++) {
            FsbParser.Sample s = bank.samples.get(i);
            items[i] = s.name + "  —  " + String.format(Locale.ROOT, "%.1f c", s.seconds())
                    + ", " + s.frequency + " Гц, " + s.channels + " кан.";
        }
        String codec = FsbParser.codecName(bank.codec);
        dialog().setTitle("FSB5 • " + codec + " • " + items.length + " звук.")
                .setItems(items, (d, w) -> {
                    final FsbParser.Sample s = bank.samples.get(w);
                    if (bank.playable()) {
                        async(null, () -> {
                            File f = new File(getCacheDir(), "res/" + Utils.safeName(s.name) + bank.ext());
                            Utils.writeFile(f, FsbParser.export(data, bank, s));
                            return f;
                        }, f -> Viewers.playAudio(this, f, s.name));
                    } else if (bank.codec == FsbParser.VORBIS) {
                        vorbisSetup(() -> showFsb(data));
                    } else {
                        dialog().setTitle(s.name)
                                .setMessage("Кодек " + codec + " нельзя воспроизвести напрямую.\n"
                                        + "Сохраните весь банк .fsb и сконвертируйте на ПК (vgmstream, fsb5 tools).")
                                .setPositiveButton("OK", null).show();
                    }
                })
                .setPositiveButton("Извлечь все", (d, w) -> async("Извлечение…", () -> {
                    File dir = new File(outDir(), "fsb_" + Integer.toHexString(data.length));
                    int n = 0;
                    if (!bank.playable()) {
                        Utils.writeFile(new File(dir, "bank.fsb"), data);
                        n++;
                    }
                    for (FsbParser.Sample s : bank.samples) {
                        try {
                            Utils.writeFile(new File(dir, Utils.safeName(s.name) + bank.ext()), FsbParser.export(data, bank, s));
                        } catch (IllegalStateException e) {
                            Utils.writeFile(new File(dir, Utils.safeName(s.name) + ".vorbis"), FsbParser.data(data, bank, s));
                        }
                        n++;
                    }
                    return dir.getAbsolutePath() + " (" + n + " файл.)";
                }, p -> toast("Извлечено: " + p)))
                .setNegativeButton("Закрыть", null)
                .show();
    }

    /** Таблицы setup-заголовков FMOD Vorbis: скачать или указать файл. */
    private void vorbisSetup(final Runnable done) {
        dialog().setTitle("Vorbis (FMOD)")
                .setMessage("FMOD не хранит в банке setup-заголовок Vorbis — он берётся из общей таблицы "
                        + "(python-fsb5 / vgmstream, ~1 МБ). Скачать её один раз из GitHub или указать файл "
                        + "vorbis_headers.py / fsb_vorbis_data.h вручную?")
                .setPositiveButton("Скачать", (d, w) -> async("Загрузка таблиц Vorbis…",
                        () -> VorbisHeaders.download(this), n -> {
                            toast("Таблицы Vorbis загружены: " + n);
                            done.run();
                        }))
                .setNeutralButton("Указать файл", (d, w) -> {
                    float dp = getResources().getDisplayMetrics().density;
                    LinearLayout l = new LinearLayout(this);
                    l.setOrientation(LinearLayout.VERTICAL);
                    l.setPadding((int) (20 * dp), (int) (10 * dp), (int) (20 * dp), 0);
                    final EditText path = field(l, "Путь к файлу", "/sdcard/Download/vorbis_headers.py");
                    dialog().setTitle("Файл таблиц Vorbis").setView(l)
                            .setPositiveButton("Импорт", (d2, w2) -> async("Импорт…",
                                    () -> VorbisHeaders.importFile(this, new File(path.getText().toString().trim())), n -> {
                                        toast("Таблицы Vorbis импортированы: " + n);
                                        done.run();
                                    }))
                            .setNegativeButton("Отмена", null).show();
                })
                .setNegativeButton("Отмена", null).show();
    }

    private void extractAll() {
        async("Извлечение…", () -> {
            int n = 0;
            for (ResScanner.Hit h : hits) {
                Utils.writeFile(new File(outDir(), fileNameFor(h)), bytes(h));
                n++;
            }
            return n;
        }, n -> toast("Извлечено файлов: " + n + "\n" + outDir().getAbsolutePath()));
    }

    // ------------------------------------------------------------ сырой просмотр

    private static final String[] RAW_FORMATS = {"RGBA32", "ARGB32", "BGRA32", "RGB24", "RGB565", "RGBA4444", "ARGB4444", "Alpha8 / R8"};
    private static final int[] RAW_BPP = {4, 4, 4, 3, 2, 2, 2, 1};

    private void rawDialog() {
        float dp = getResources().getDisplayMetrics().density;
        int pad = (int) (20 * dp);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(pad, pad / 2, pad, 0);
        final EditText off = field(l, "Смещение (0x… или число)", "0");
        final EditText w = field(l, "Ширина", "512");
        final EditText h = field(l, "Высота", "512");
        final RadioGroup rg = new RadioGroup(this);
        for (int i = 0; i < RAW_FORMATS.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setText(RAW_FORMATS[i]);
            rb.setId(1000 + i);
            rg.addView(rb);
        }
        rg.check(1000);
        l.addView(rg);
        final CheckBox flip = new CheckBox(this);
        flip.setText("Перевернуть по вертикали (Unity)");
        flip.setChecked(true);
        l.addView(flip);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(l);
        dialog().setTitle("Сырой просмотр текстуры").setView(sv)
                .setPositiveButton("Показать", (d, x) -> {
                    try {
                        String o = off.getText().toString().trim();
                        long offset = o.startsWith("0x") ? Long.parseLong(o.substring(2), 16) : Long.parseLong(o);
                        int width = Integer.parseInt(w.getText().toString().trim());
                        int height = Integer.parseInt(h.getText().toString().trim());
                        int fmt = rg.getCheckedRadioButtonId() - 1000;
                        rawShow(offset, width, height, fmt, flip.isChecked());
                    } catch (NumberFormatException e) {
                        toast("Проверьте числа");
                    }
                })
                .setNegativeButton("Отмена", null).show();
    }

    private EditText field(LinearLayout parent, String hint, String value) {
        com.google.android.material.textfield.TextInputLayout til = new com.google.android.material.textfield.TextInputLayout(this);
        til.setHint(hint);
        com.google.android.material.textfield.TextInputEditText et =
                new com.google.android.material.textfield.TextInputEditText(til.getContext());
        et.setSingleLine();
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setText(value);
        til.addView(et);
        parent.addView(til);
        return et;
    }

    private void rawShow(final long offset, final int w, final int h, final int fmt, final boolean flip) {
        if (w <= 0 || h <= 0 || w > 8192 || h > 8192) {
            toast("Размер от 1 до 8192");
            return;
        }
        final long need = (long) w * h * RAW_BPP[fmt];
        if (offset < 0 || offset + need > buf.limit()) {
            toast("Выход за пределы файла: нужно " + Utils.size(need) + " с 0x" + Long.toHexString(offset));
            return;
        }
        async("Декодирование…", () -> {
            int[] px = new int[w * h];
            ByteBuffer d = buf.duplicate();
            int p = (int) offset;
            for (int i = 0; i < w * h; i++) {
                int c;
                switch (fmt) {
                    case 0: c = argb(d.get(p + 3), d.get(p), d.get(p + 1), d.get(p + 2)); p += 4; break;
                    case 1: c = argb(d.get(p), d.get(p + 1), d.get(p + 2), d.get(p + 3)); p += 4; break;
                    case 2: c = argb(d.get(p + 3), d.get(p + 2), d.get(p + 1), d.get(p)); p += 4; break;
                    case 3: c = argb((byte) 255, d.get(p), d.get(p + 1), d.get(p + 2)); p += 3; break;
                    case 4: {
                        int v = (d.get(p) & 0xff) | ((d.get(p + 1) & 0xff) << 8);
                        c = 0xFF000000 | (((v >> 11) & 31) * 255 / 31) << 16 | (((v >> 5) & 63) * 255 / 63) << 8 | ((v & 31) * 255 / 31);
                        p += 2;
                        break;
                    }
                    case 5: case 6: {
                        int v = (d.get(p) & 0xff) | ((d.get(p + 1) & 0xff) << 8);
                        int n0 = (v >> 12) & 15, n1 = (v >> 8) & 15, n2 = (v >> 4) & 15, n3 = v & 15;
                        c = fmt == 5 ? (n3 * 17) << 24 | (n0 * 17) << 16 | (n1 * 17) << 8 | (n2 * 17)
                                : (n0 * 17) << 24 | (n1 * 17) << 16 | (n2 * 17) << 8 | (n3 * 17);
                        p += 2;
                        break;
                    }
                    default: {
                        int v = d.get(p) & 0xff;
                        c = 0xFF000000 | v << 16 | v << 8 | v;
                        p += 1;
                    }
                }
                int x = i % w, y = i / w;
                px[(flip ? h - 1 - y : y) * w + x] = c;
            }
            Bitmap bm = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            bm.compress(Bitmap.CompressFormat.PNG, 100, bo);
            bm.recycle();
            return bo.toByteArray();
        }, png -> Viewers.showImage(this, String.format(Locale.ROOT, "raw_0x%x_%dx%d_%s.png",
                offset, w, h, RAW_FORMATS[fmt].replace(" / ", "_")), png, 0, png.length));
    }

    private static int argb(byte a, byte r, byte g, byte b) {
        return (a & 0xff) << 24 | (r & 0xff) << 16 | (g & 0xff) << 8 | (b & 0xff);
    }

    // ------------------------------------------------------------ меню

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, "Извлечь всё").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(0, 2, 1, "Сырой просмотр текстуры");
        menu.add(0, 3, 2, "HEX (начало файла)");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (buf == null) return true;
        switch (item.getItemId()) {
            case 1: extractAll(); return true;
            case 2: rawDialog(); return true;
            case 3: {
                byte[] head = new byte[(int) Math.min(buf.limit(), 64 * 1024)];
                buf.duplicate().get(head);
                Viewers.showHex(this, title, head);
                return true;
            }
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            if (raf != null) raf.close();
        } catch (Exception ignored) {
        }
    }
}
