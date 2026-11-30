package com.arscm.explorer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Парсер resources.arsc (бинарный формат ResTable из Android).
 * Чистая Java, без зависимостей от Android — можно тестировать на ПК.
 */
public final class ArscParser {

    public static final int TYPE_NULL = 0x00;
    public static final int TYPE_REFERENCE = 0x01;
    public static final int TYPE_ATTRIBUTE = 0x02;
    public static final int TYPE_STRING = 0x03;
    public static final int TYPE_FLOAT = 0x04;
    public static final int TYPE_DIMENSION = 0x05;
    public static final int TYPE_FRACTION = 0x06;
    public static final int TYPE_DYNAMIC_REFERENCE = 0x07;
    public static final int TYPE_DYNAMIC_ATTRIBUTE = 0x08;
    public static final int TYPE_INT_DEC = 0x10;
    public static final int TYPE_INT_HEX = 0x11;
    public static final int TYPE_INT_BOOLEAN = 0x12;

    private static final String[] IMAGE_EXT = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp"};
    private static final String[] FILE_EXT = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp",
            ".xml", ".ttf", ".otf", ".json", ".mp3", ".ogg", ".wav", ".txt", ".html", ".bin"};

    /** Одна запись ресурса (тип/имя/конфигурация/значение). */
    public static final class Entry {
        public int id;
        public String pkg;
        public String type;
        public String name;
        public String config;
        public String value;
        public int dataType = -1;
        public boolean complex;

        /** Путь к файлу внутри APK (res/drawable-hdpi/icon.png), если значение — файл. */
        public String path() {
            if (dataType != TYPE_STRING || value == null || value.indexOf('/') < 0) return null;
            String l = value.toLowerCase(Locale.ROOT);
            for (String e : FILE_EXT) if (l.endsWith(e)) return value;
            return null;
        }

        public boolean isImage() {
            String p = path();
            if (p == null) return false;
            String l = p.toLowerCase(Locale.ROOT);
            for (String e : IMAGE_EXT) if (l.endsWith(e)) return true;
            return false;
        }

        public String ref() {
            return "@" + type + "/" + name;
        }

        public String idHex() {
            return String.format("0x%08x", id);
        }
    }

    public static final class Table {
        public final List<Entry> entries = new ArrayList<>();
        public final Map<Integer, String> names = new HashMap<>();
        public final List<String> packages = new ArrayList<>();
        public StringPool strings;
    }

    // ---------------------------------------------------------------------

    public static Table parse(byte[] data) {
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if (data.length < 12) throw new IllegalArgumentException("Файл слишком мал для ARSC");
        int type = u16(b, 0);
        if (type != 0x0002) {
            throw new IllegalArgumentException(String.format(
                    "Это не ARSC (ResTable): тип чанка 0x%04x, ожидался 0x0002", type));
        }
        int hsize = u16(b, 2);
        long declared = u32(b, 4);
        int size = (int) Math.min(declared, data.length);
        Table t = new Table();
        int pos = hsize;
        while (pos + 8 <= size) {
            int ct = u16(b, pos);
            int cs = b.getInt(pos + 4);
            if (cs < 8 || pos + cs > data.length) break;
            if (ct == 0x0001) {
                t.strings = new StringPool(b, pos);
            } else if (ct == 0x0200) {
                parsePackage(b, pos, cs, t);
            }
            pos += cs;
        }
        return t;
    }

    private static void parsePackage(ByteBuffer b, int p, int size, Table t) {
        int hsize = u16(b, p + 2);
        int pkgId = b.getInt(p + 8);
        String pkgName = readFixedUtf16(b, p + 12, 128);
        t.packages.add(pkgName + String.format(" (0x%02x)", pkgId));
        int typeStrOff = b.getInt(p + 268);
        int keyStrOff = b.getInt(p + 276);
        StringPool types = typeStrOff > 0 && typeStrOff < size ? new StringPool(b, p + typeStrOff) : null;
        StringPool keys = keyStrOff > 0 && keyStrOff < size ? new StringPool(b, p + keyStrOff) : null;

        int pos = p + hsize;
        int end = p + size;
        while (pos + 8 <= end) {
            int ct = u16(b, pos);
            int cs = b.getInt(pos + 4);
            if (cs < 8 || pos + cs > end) break;
            if (ct == 0x0201) {
                try {
                    parseType(b, pos, cs, pkgId, pkgName, types, keys, t);
                } catch (RuntimeException ignored) {
                    // повреждённый/обфусцированный чанк — пропускаем
                }
            }
            pos += cs;
        }
    }

    private static void parseType(ByteBuffer b, int p, int size, int pkgId, String pkgName,
                                  StringPool types, StringPool keys, Table t) {
        int hsize = u16(b, p + 2);
        int typeId = b.get(p + 8) & 0xff;
        int flags = b.get(p + 9) & 0xff;
        int count = b.getInt(p + 12);
        int entriesStart = b.getInt(p + 16);
        String cfg = config(b, p + 20);
        String typeName = types != null ? types.get(typeId - 1) : ("type" + typeId);
        if (typeName.isEmpty()) typeName = "type" + typeId;

        int offsBase = p + hsize;
        int dataBase = p + entriesStart;
        int chunkEnd = p + size;
        boolean sparse = (flags & 0x01) != 0;
        boolean off16 = (flags & 0x02) != 0;

        for (int i = 0; i < count; i++) {
            int idx;
            int off;
            if (sparse) {
                idx = u16(b, offsBase + i * 4);
                off = u16(b, offsBase + i * 4 + 2) * 4;
            } else if (off16) {
                idx = i;
                int v = u16(b, offsBase + i * 2);
                if (v == 0xffff) continue;
                off = v * 4;
            } else {
                idx = i;
                int v = b.getInt(offsBase + i * 4);
                if (v == -1) continue;
                off = v;
            }
            int e = dataBase + off;
            if (off < 0 || e + 8 > chunkEnd) continue;

            int esize = u16(b, e);
            int eflags = u16(b, e + 2);
            Entry en = new Entry();
            en.id = (pkgId << 24) | (typeId << 16) | idx;
            en.pkg = pkgName;
            en.type = typeName;
            en.config = cfg;

            if ((eflags & 0x0008) != 0) {
                // компактная запись (Android 14+): key=u16, dataType в старшем байте flags
                en.name = keyName(keys, esize);
                en.dataType = (eflags >> 8) & 0xff;
                en.value = formatValue(en.dataType, b.getInt(e + 4), t.strings, null);
            } else {
                en.name = keyName(keys, b.getInt(e + 4));
                if ((eflags & 0x0001) != 0) {
                    en.complex = true;
                    int n = b.getInt(e + 12);
                    StringBuilder sb = new StringBuilder();
                    sb.append("{").append(n).append(" элем.");
                    int mp = e + esize;
                    for (int j = 0; j < n && j < 40; j++, mp += 12) {
                        if (mp + 12 > chunkEnd) break;
                        int nameRef = b.getInt(mp);
                        int dt = b.get(mp + 7) & 0xff;
                        int dv = b.getInt(mp + 8);
                        sb.append(j == 0 ? ": " : ", ")
                                .append(String.format("0x%08x", nameRef)).append('=')
                                .append(formatValue(dt, dv, t.strings, null));
                    }
                    if (n > 40) sb.append(", …");
                    sb.append("}");
                    en.value = sb.toString();
                } else {
                    int v = e + esize;
                    if (v + 8 > chunkEnd) continue;
                    en.dataType = b.get(v + 3) & 0xff;
                    en.value = formatValue(en.dataType, b.getInt(v + 4), t.strings, null);
                }
            }
            t.entries.add(en);
            if (!t.names.containsKey(en.id)) t.names.put(en.id, en.ref());
        }
    }

    private static String keyName(StringPool keys, int idx) {
        if (keys == null) return String.format("key_%d", idx);
        String s = keys.get(idx);
        return s.isEmpty() ? String.format("key_%d", idx) : s;
    }

    // ---------------------------------------------------------------------

    private static final String[] DIM_UNITS = {"px", "dp", "sp", "pt", "in", "mm"};
    private static final float[] RADIX_MULTS = {
            1.0f / (1 << 8), 1.0f / (1 << 15), 1.0f / (1 << 23), 1.0f / (1L << 31)};

    private static float complexToFloat(int c) {
        return (c & 0xffffff00) * RADIX_MULTS[(c >> 4) & 3];
    }

    /** Форматирует Res_value в читаемую строку. names — для разрешения ссылок (может быть null). */
    public static String formatValue(int type, int data, StringPool sp, Map<Integer, String> names) {
        switch (type) {
            case TYPE_NULL:
                return data == 1 ? "@empty" : "@null";
            case TYPE_REFERENCE:
            case TYPE_DYNAMIC_REFERENCE:
                if (data == 0) return "@null";
                if (names != null && names.containsKey(data)) return names.get(data);
                if ((data >>> 24) == 0x01) return String.format("@android:0x%08x", data);
                return String.format("@0x%08x", data);
            case TYPE_ATTRIBUTE:
            case TYPE_DYNAMIC_ATTRIBUTE:
                if (names != null && names.containsKey(data)) return "?" + names.get(data).substring(1);
                return String.format("?0x%08x", data);
            case TYPE_STRING:
                return sp != null ? sp.get(data) : ("str#" + data);
            case TYPE_FLOAT:
                return Float.toString(Float.intBitsToFloat(data));
            case TYPE_DIMENSION: {
                int u = data & 0xf;
                return trimFloat(complexToFloat(data)) + (u < DIM_UNITS.length ? DIM_UNITS[u] : "?");
            }
            case TYPE_FRACTION:
                return trimFloat(complexToFloat(data) * 100) + ((data & 0xf) == 0 ? "%" : "%p");
            case TYPE_INT_DEC:
                return Integer.toString(data);
            case TYPE_INT_HEX:
                return "0x" + Integer.toHexString(data);
            case TYPE_INT_BOOLEAN:
                return data != 0 ? "true" : "false";
            default:
                if (type >= 0x1c && type <= 0x1f) return String.format("#%08x", data);
                return String.format("(0x%02x)0x%08x", type, data);
        }
    }

    private static String trimFloat(float f) {
        if (f == (long) f) return Long.toString((long) f);
        return Float.toString(f);
    }

    // ---------------------------------------------------------------------

    private static String config(ByteBuffer b, int c) {
        try {
            int size = b.getInt(c);
            if (size < 28 || c + size > b.capacity()) return "default";
            List<String> q = new ArrayList<>();
            int mcc = u16(b, c + 4), mnc = u16(b, c + 6);
            if (mcc != 0) q.add("mcc" + mcc);
            if (mnc != 0) q.add("mnc" + mnc);
            String lang = unpackLocale(b.get(c + 8), b.get(c + 9), 'a');
            String region = unpackLocale(b.get(c + 10), b.get(c + 11), '0');
            if (!lang.isEmpty()) q.add(lang);
            if (!region.isEmpty()) q.add("r" + region.toUpperCase(Locale.ROOT));
            int screenLayout = size >= 32 ? b.get(c + 28) & 0xff : 0;
            int uiMode = size >= 32 ? b.get(c + 29) & 0xff : 0;
            if ((screenLayout & 0xC0) == 0x40) q.add("ldltr");
            if ((screenLayout & 0xC0) == 0x80) q.add("ldrtl");
            if (size >= 32) {
                int sw = u16(b, c + 30);
                if (sw != 0) q.add("sw" + sw + "dp");
            }
            if (size >= 36) {
                int w = u16(b, c + 32), h = u16(b, c + 34);
                if (w != 0) q.add("w" + w + "dp");
                if (h != 0) q.add("h" + h + "dp");
            }
            switch (screenLayout & 0x0f) {
                case 1: q.add("small"); break;
                case 2: q.add("normal"); break;
                case 3: q.add("large"); break;
                case 4: q.add("xlarge"); break;
            }
            int orient = b.get(c + 12) & 0xff;
            if (orient == 1) q.add("port");
            if (orient == 2) q.add("land");
            switch (uiMode & 0x0f) {
                case 2: q.add("desk"); break;
                case 3: q.add("car"); break;
                case 4: q.add("television"); break;
                case 5: q.add("appliance"); break;
                case 6: q.add("watch"); break;
                case 7: q.add("vrheadset"); break;
            }
            if ((uiMode & 0x30) == 0x20) q.add("night");
            if ((uiMode & 0x30) == 0x10) q.add("notnight");
            int density = u16(b, c + 14);
            switch (density) {
                case 0: break;
                case 120: q.add("ldpi"); break;
                case 160: q.add("mdpi"); break;
                case 213: q.add("tvdpi"); break;
                case 240: q.add("hdpi"); break;
                case 320: q.add("xhdpi"); break;
                case 480: q.add("xxhdpi"); break;
                case 640: q.add("xxxhdpi"); break;
                case 0xfffe: q.add("anydpi"); break;
                case 0xffff: q.add("nodpi"); break;
                default: q.add(density + "dpi");
            }
            int sdk = u16(b, c + 24);
            if (sdk != 0) q.add("v" + sdk);
            if (q.isEmpty()) return "default";
            StringBuilder sb = new StringBuilder();
            for (String s : q) {
                if (sb.length() > 0) sb.append('-');
                sb.append(s);
            }
            return sb.toString();
        } catch (RuntimeException e) {
            return "?";
        }
    }

    private static String unpackLocale(byte b0, byte b1, char base) {
        if (b0 == 0) return "";
        if ((b0 & 0x80) == 0) {
            return new String(new char[]{(char) b0, (char) b1}).trim();
        }
        int first = b1 & 0x1f;
        int second = ((b1 & 0xe0) >> 5) + ((b0 & 0x03) << 3);
        int third = (b0 & 0x7c) >> 2;
        return new String(new char[]{(char) (base + first), (char) (base + second), (char) (base + third)});
    }

    // ---------------------------------------------------------------------

    static int u16(ByteBuffer b, int p) {
        return b.getShort(p) & 0xffff;
    }

    static long u32(ByteBuffer b, int p) {
        return b.getInt(p) & 0xffffffffL;
    }

    private static String readFixedUtf16(ByteBuffer b, int p, int maxChars) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < maxChars; i++) {
            char ch = (char) u16(b, p + i * 2);
            if (ch == 0) break;
            sb.append(ch);
        }
        return sb.toString();
    }

    /** Пул строк ResStringPool (UTF-8 или UTF-16), строки декодируются лениво. */
    public static final class StringPool {
        private final ByteBuffer b;
        private final int count;
        private final int stringsStart;
        private final int offsets;
        private final boolean utf8;
        private final String[] cache;

        public StringPool(ByteBuffer b, int p) {
            this.b = b;
            int hsize = u16(b, p + 2);
            this.count = Math.max(0, b.getInt(p + 8));
            int flags = b.getInt(p + 16);
            this.stringsStart = p + b.getInt(p + 20);
            this.utf8 = (flags & 0x100) != 0;
            this.offsets = p + hsize;
            this.cache = new String[Math.min(count, 2_000_000)];
        }

        public int size() {
            return cache.length;
        }

        public String get(int i) {
            if (i < 0 || i >= cache.length) return "";
            String s = cache[i];
            if (s != null) return s;
            try {
                int o = stringsStart + b.getInt(offsets + i * 4);
                s = utf8 ? readUtf8(o) : readUtf16(o);
            } catch (RuntimeException e) {
                s = "";
            }
            cache[i] = s;
            return s;
        }

        private String readUtf8(int o) {
            int n = b.get(o) & 0xff;
            o += (n & 0x80) != 0 ? 2 : 1;
            int len = b.get(o) & 0xff;
            if ((len & 0x80) != 0) {
                len = ((len & 0x7f) << 8) | (b.get(o + 1) & 0xff);
                o += 2;
            } else {
                o += 1;
            }
            byte[] arr = new byte[len];
            ByteBuffer d = b.duplicate();
            d.position(o);
            d.get(arr);
            return new String(arr, StandardCharsets.UTF_8);
        }

        private String readUtf16(int o) {
            int len = u16(b, o);
            o += 2;
            if ((len & 0x8000) != 0) {
                len = ((len & 0x7fff) << 16) | u16(b, o);
                o += 2;
            }
            char[] c = new char[len];
            for (int k = 0; k < len; k++) c[k] = (char) u16(b, o + k * 2);
            return new String(c);
        }
    }
}
