package com.arscm.explorer;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

/**
 * Таблица setup-заголовков FMOD Vorbis (CRC32 → setup-пакет).
 * FMOD не кладёт setup в FSB, а ссылается на один из ~100 заранее известных.
 * Таблицу можно скачать (python-fsb5 / vgmstream) или указать файл вручную:
 * поддерживаются vorbis_headers.py (байтовые литералы b'...') и fsb_vorbis_data.h (массивы 0x..).
 */
public final class VorbisHeaders {

    private VorbisHeaders() {
    }

    public static final String[] URLS = {
            "https://raw.githubusercontent.com/HearthSim/python-fsb5/master/fsb5/vorbis_headers.py",
            "https://raw.githubusercontent.com/vgmstream/vgmstream/master/src/coding/libs/fsb_vorbis_data.h",
            "https://raw.githubusercontent.com/vgmstream/vgmstream/master/src/coding/fsb_vorbis_data.h",
    };

    private static final String CACHE = "fsb_vorbis_headers.bin";
    private static volatile Map<Long, byte[]> table;

    public static boolean ready() {
        return table != null && !table.isEmpty();
    }

    public static int size() {
        return table == null ? 0 : table.size();
    }

    public static byte[] get(long crc) {
        Map<Long, byte[]> t = table;
        return t == null ? null : t.get(crc);
    }

    /** Загрузить сохранённую ранее таблицу (вызывать в фоне). */
    public static synchronized void load(Context c) {
        if (table != null) return;
        File f = new File(c.getFilesDir(), CACHE);
        if (!f.isFile()) return;
        try (DataInputStream in = new DataInputStream(new FileInputStream(f))) {
            int n = in.readInt();
            Map<Long, byte[]> m = new HashMap<>();
            for (int i = 0; i < n; i++) {
                long k = in.readInt() & 0xFFFFFFFFL;
                byte[] v = new byte[in.readInt()];
                in.readFully(v);
                m.put(k, v);
            }
            table = m;
        } catch (Exception ignored) {
        }
    }

    /** Скачать таблицу из интернета. Возвращает число заголовков. */
    public static int download(Context c) throws Exception {
        Exception last = null;
        for (String u : URLS) {
            try {
                String text = fetch(u);
                Map<Long, byte[]> m = parse(text);
                if (m.size() > 0) {
                    save(c, m);
                    return m.size();
                }
            } catch (Exception e) {
                last = e;
            }
        }
        throw new Exception("Не удалось скачать таблицы Vorbis"
                + (last != null ? ": " + last.getMessage() : "") + "\nМожно указать файл вручную.");
    }

    /** Импорт из локального файла (vorbis_headers.py / fsb_vorbis_data.h). */
    public static int importFile(Context c, File f) throws Exception {
        String text = new String(Utils.readFile(f), StandardCharsets.ISO_8859_1);
        Map<Long, byte[]> m = parse(text);
        if (m.isEmpty()) throw new Exception("В файле не найдено setup-заголовков Vorbis");
        save(c, m);
        return m.size();
    }

    private static void save(Context c, Map<Long, byte[]> m) throws Exception {
        File f = new File(c.getFilesDir(), CACHE);
        try (DataOutputStream o = new DataOutputStream(new FileOutputStream(f))) {
            o.writeInt(m.size());
            for (Map.Entry<Long, byte[]> e : m.entrySet()) {
                o.writeInt((int) (long) e.getKey());
                o.writeInt(e.getValue().length);
                o.write(e.getValue());
            }
        }
        table = m;
    }

    private static String fetch(String u) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(u).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(30000);
        try {
            if (con.getResponseCode() != 200) throw new Exception("HTTP " + con.getResponseCode());
            try (InputStream in = con.getInputStream()) {
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int r;
                while ((r = in.read(buf)) > 0) o.write(buf, 0, r);
                return new String(o.toByteArray(), StandardCharsets.ISO_8859_1);
            }
        } finally {
            con.disconnect();
        }
    }

    // ------------------------------------------------------------------ разбор

    private static final Pattern KEY = Pattern.compile("(0[xX][0-9a-fA-F]+|\\d{4,})[uUlL]*\\s*:");
    private static final Pattern C_ARRAY = Pattern.compile("([A-Za-z_]\\w*)\\s*\\[\\s*\\w*\\s*\\]\\s*=\\s*\\{");
    private static final Pattern C_ROW = Pattern.compile("\\{\\s*(0[xX][0-9a-fA-F]+|\\d+)[uUlL]*\\s*,\\s*([A-Za-z_]\\w*)");
    private static final Pattern HEX8 = Pattern.compile("([0-9a-fA-F]{8})");

    static Map<Long, byte[]> parse(String t) {
        Map<Long, byte[]> m = new HashMap<>();
        parsePython(t, m);
        parseC(t, m);
        return m;
    }

    private static void parsePython(String t, Map<Long, byte[]> m) {
        int n = t.length(), i = 0;
        int blobStart = -1, lastEnd = -1;
        ByteArrayOutputStream blob = null;
        while (i < n - 1) {
            char ch = t.charAt(i);
            boolean lit = (ch == 'b' || ch == 'B') && (t.charAt(i + 1) == '\'' || t.charAt(i + 1) == '"')
                    && (i == 0 || !Character.isLetterOrDigit(t.charAt(i - 1)) && t.charAt(i - 1) != '_');
            if (!lit) {
                i++;
                continue;
            }
            char q = t.charAt(i + 1);
            int j = i + 2;
            ByteArrayOutputStream part = new ByteArrayOutputStream();
            while (j < n && t.charAt(j) != q) {
                char c = t.charAt(j);
                if (c == '\\' && j + 1 < n) {
                    char e = t.charAt(j + 1);
                    j += 2;
                    switch (e) {
                        case 'x':
                            part.write(Integer.parseInt(t.substring(j, j + 2), 16));
                            j += 2;
                            break;
                        case 'n': part.write('\n'); break;
                        case 'r': part.write('\r'); break;
                        case 't': part.write('\t'); break;
                        case '0': part.write(0); break;
                        case 'a': part.write(7); break;
                        case 'b': part.write(8); break;
                        case 'f': part.write(12); break;
                        case 'v': part.write(11); break;
                        case '\n': break;
                        default: part.write(e);
                    }
                } else {
                    part.write(c);
                    j++;
                }
            }
            boolean continues = blob != null && t.substring(lastEnd, i).replaceAll("[\\s()\\\\+]", "").isEmpty();
            if (!continues) {
                if (blob != null) put(m, keyBefore(t, blobStart), blob.toByteArray());
                blob = new ByteArrayOutputStream();
                blobStart = i;
            }
            byte[] pb = part.toByteArray();
            blob.write(pb, 0, pb.length);
            lastEnd = j + 1;
            i = j + 1;
        }
        if (blob != null) put(m, keyBefore(t, blobStart), blob.toByteArray());
    }

    private static long keyBefore(String t, int pos) {
        int from = Math.max(0, pos - 300);
        Matcher k = KEY.matcher(t.substring(from, pos));
        long key = -1;
        while (k.find()) key = num(k.group(1));
        return key;
    }

    private static void parseC(String t, Map<Long, byte[]> m) {
        Map<String, byte[]> arrays = new HashMap<>();
        Matcher a = C_ARRAY.matcher(t);
        while (a.find()) {
            int end = t.indexOf('}', a.end());
            if (end < 0) break;
            String body = t.substring(a.end(), end);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            for (String tok : body.split("[,\\s]+")) {
                tok = tok.trim();
                if (tok.isEmpty()) continue;
                try {
                    o.write((int) num(tok));
                } catch (Exception e) {
                    o.reset();
                    break;
                }
            }
            if (o.size() >= 32) arrays.put(a.group(1), o.toByteArray());
        }
        if (arrays.isEmpty()) return;
        Matcher r = C_ROW.matcher(t);
        while (r.find()) {
            byte[] v = arrays.get(r.group(2));
            if (v != null) put(m, num(r.group(1)), v);
        }
        for (Map.Entry<String, byte[]> e : arrays.entrySet()) {
            Matcher h = HEX8.matcher(e.getKey());
            put(m, h.find() ? Long.parseLong(h.group(1), 16) : -1, e.getValue());
        }
    }

    private static long num(String s) {
        s = s.replaceAll("[uUlL]+$", "");
        if (s.startsWith("0x") || s.startsWith("0X")) return Long.parseLong(s.substring(2), 16);
        return Long.parseLong(s);
    }

    /** Нормализует пакет (добавляет "\5vorbis" при отсутствии) и кладёт по ключу + по своему CRC32. */
    private static void put(Map<Long, byte[]> m, long key, byte[] v) {
        byte[] setup;
        if (v.length > 7 && v[0] == 5 && new String(v, 1, 6, StandardCharsets.ISO_8859_1).equals("vorbis")) {
            setup = v;
        } else if (v.length > 4 && v[1] == 'B' && v[2] == 'C' && v[3] == 'V') {
            setup = new byte[v.length + 7];
            setup[0] = 5;
            System.arraycopy("vorbis".getBytes(StandardCharsets.ISO_8859_1), 0, setup, 1, 6);
            System.arraycopy(v, 0, setup, 7, v.length);
        } else {
            return;
        }
        if (key >= 0) m.put(key & 0xFFFFFFFFL, setup);
        CRC32 c = new CRC32();
        c.update(setup);
        if (!m.containsKey(c.getValue())) m.put(c.getValue(), setup);
        c.reset();
        c.update(setup, 7, setup.length - 7);
        if (!m.containsKey(c.getValue())) m.put(c.getValue(), setup);
    }
}
