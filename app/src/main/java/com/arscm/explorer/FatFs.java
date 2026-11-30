package com.arscm.explorer;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * FAT32 с записью — «виртуальная SD-карта» в файле-образе.
 * Поддерживает длинные имена (LFN), папки, чтение/запись/удаление/переименование/перемещение.
 * Образ совместим со стандартом: его можно записать на настоящую карту (dd, Rufus, Win32DiskImager).
 */
public final class FatFs implements Closeable {

    public static final long MAX_FILE = 0xFFFFFFFFL;
    private static final int EOC = 0x0FFFFFFF;

    public static final class Entry {
        public String name;
        public boolean dir;
        public long size;
        public long mtime;
        int cluster;
        // расположение в родительской папке
        int dirCluster;
        int slot;      // индекс короткой записи
        int slots;     // всего записей (LFN + короткая)
        String shortName;
    }

    public interface Progress {
        void on(long done, long total);
    }

    private final RandomAccessFile raf;
    public final File file;
    private final int bps, spc, clusterSize, reserved, nFats;
    private final long fatSectors, totalSectors;
    private final long fatOff, dataOff;
    private final int rootCluster, clusterCount;
    private final int[] fat;
    private final BitSet dirtyFat = new BitSet();
    private int nextFree = 2;
    public String label;

    // ================================================================== форматирование

    /**
     * Создать образ FAT32 размером size байт. fill=true — сразу записать нули (место реально занимается).
     */
    public static void format(File f, long size, String label, boolean fill, Progress p) throws IOException {
        if (size < 64L * 1024 * 1024) throw new IOException("Минимальный размер — 64 МБ");
        long total = size / 512;
        int spc;
        if (size <= 260L << 20) spc = 1;
        else if (size <= 8L << 30) spc = 8;
        else if (size <= 16L << 30) spc = 16;
        else if (size <= 32L << 30) spc = 32;
        else spc = 64;
        int reserved = 32, nf = 2;
        long tmp1 = total - reserved;
        long tmp2 = (256L * spc + nf) / 2;
        long fatsz = (tmp1 + tmp2 - 1) / tmp2;
        long clusters = (total - reserved - nf * fatsz) / spc;
        if (clusters < 65525) throw new IOException("Слишком маленький размер для FAT32");
        if (clusters > 0x0FFFFFF5) throw new IOException("Слишком большой размер");

        f.getParentFile().mkdirs();
        try (RandomAccessFile w = new RandomAccessFile(f, "rw")) {
            w.setLength(0);
            if (fill) {
                byte[] z = new byte[4 << 20];
                long left = total * 512;
                long done = 0;
                while (left > 0) {
                    int n = (int) Math.min(z.length, left);
                    w.write(z, 0, n);
                    left -= n;
                    done += n;
                    if (p != null) p.on(done, total * 512);
                }
            } else {
                w.setLength(total * 512);
            }
            byte[] bs = new byte[512];
            bs[0] = (byte) 0xEB;
            bs[1] = 0x58;
            bs[2] = (byte) 0x90;
            System.arraycopy("MSWIN4.1".getBytes(StandardCharsets.US_ASCII), 0, bs, 3, 8);
            le16(bs, 11, 512);
            bs[13] = (byte) spc;
            le16(bs, 14, reserved);
            bs[16] = (byte) nf;
            bs[21] = (byte) 0xF8;
            le16(bs, 24, 63);
            le16(bs, 26, 255);
            le32(bs, 32, total);
            le32(bs, 36, fatsz);
            le32(bs, 44, 2);
            le16(bs, 48, 1);
            le16(bs, 50, 6);
            bs[64] = (byte) 0x80;
            bs[66] = 0x29;
            le32(bs, 67, (int) (System.currentTimeMillis() / 1000));
            byte[] lab = pad11(label);
            System.arraycopy(lab, 0, bs, 71, 11);
            System.arraycopy("FAT32   ".getBytes(StandardCharsets.US_ASCII), 0, bs, 82, 8);
            bs[510] = 0x55;
            bs[511] = (byte) 0xAA;
            byte[] fsi = new byte[512];
            le32(fsi, 0, 0x41615252);
            le32(fsi, 484, 0x61417272);
            le32(fsi, 488, clusters - 1);
            le32(fsi, 492, 3);
            le32(fsi, 508, 0xAA550000L);
            w.seek(0);
            w.write(bs);
            w.write(fsi);
            w.seek(6 * 512);
            w.write(bs);
            w.write(fsi);
            // FAT: обнуляем и ставим служебные записи
            byte[] zero = new byte[1 << 20];
            for (int i = 0; i < nf; i++) {
                long off = (long) (reserved + i * fatsz) * 512;
                long left = fatsz * 512;
                w.seek(off);
                while (left > 0) {
                    int n = (int) Math.min(zero.length, left);
                    w.write(zero, 0, n);
                    left -= n;
                }
                byte[] head = new byte[12];
                le32(head, 0, 0x0FFFFFF8);
                le32(head, 4, 0x0FFFFFFF);
                le32(head, 8, 0x0FFFFFFF);
                w.seek(off);
                w.write(head);
            }
            // корневая папка (кластер 2) + метка тома
            long dataOff = (long) (reserved + nf * fatsz) * 512;
            byte[] root = new byte[spc * 512];
            System.arraycopy(lab, 0, root, 0, 11);
            root[11] = 0x08;
            stamp(root, 0);
            w.seek(dataOff);
            w.write(root);
        }
    }

    private static byte[] pad11(String label) {
        String l = (label == null ? "" : label).toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9 _-]", "_");
        if (l.trim().isEmpty()) l = "NO NAME";
        byte[] b = new byte[11];
        for (int i = 0; i < 11; i++) b[i] = (byte) (i < l.length() ? l.charAt(i) : ' ');
        return b;
    }

    // ================================================================== открытие

    public FatFs(File f, boolean writable) throws IOException {
        file = f;
        raf = new RandomAccessFile(f, writable ? "rw" : "r");
        byte[] b = new byte[512];
        raf.seek(0);
        raf.readFully(b);
        if ((b[510] & 0xff) != 0x55 || (b[511] & 0xff) != 0xAA) {
            raf.close();
            throw new IOException("Это не образ FAT");
        }
        bps = u16(b, 11);
        spc = b[13] & 0xff;
        reserved = u16(b, 14);
        nFats = b[16] & 0xff;
        long fatsz = u16(b, 22) != 0 ? u16(b, 22) : u32(b, 36);
        totalSectors = u16(b, 19) != 0 ? u16(b, 19) : u32(b, 32);
        int rootEntries = u16(b, 17);
        if (u16(b, 22) != 0 || rootEntries != 0 || bps == 0 || spc == 0) {
            raf.close();
            throw new IOException("Запись поддерживается только для FAT32 (это FAT12/16)");
        }
        fatSectors = fatsz;
        clusterSize = bps * spc;
        fatOff = (long) reserved * bps;
        dataOff = fatOff + nFats * fatsz * bps;
        rootCluster = (int) u32(b, 44);
        clusterCount = (int) Math.min((totalSectors - reserved - nFats * fatsz) / spc, (fatsz * bps / 4) - 2);
        label = new String(b, 71, 11, StandardCharsets.US_ASCII).trim();
        // FAT целиком в память
        fat = new int[clusterCount + 2];
        byte[] buf = new byte[(int) Math.min(fatsz * bps, (long) fat.length * 4 + 4)];
        raf.seek(fatOff);
        raf.readFully(buf, 0, Math.min(buf.length, fat.length * 4));
        for (int i = 0; i < fat.length && i * 4 + 3 < buf.length; i++) fat[i] = (int) (u32(buf, i * 4) & 0x0FFFFFFF);
        // метка тома из корня
        try {
            for (Entry e : rawList(rootCluster, true)) {
                if (e.shortName != null && e.name == null) label = e.shortName.trim();
            }
        } catch (Exception ignored) {
        }
    }

    public static boolean isFat32(File f) {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            byte[] b = new byte[512];
            r.readFully(b);
            return (b[510] & 0xff) == 0x55 && (b[511] & 0xff) == 0xAA && u16(b, 22) == 0 && u16(b, 17) == 0
                    && u16(b, 11) >= 512 && (b[13] & 0xff) > 0 && new String(b, 82, 5, StandardCharsets.US_ASCII).equals("FAT32");
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public synchronized void close() throws IOException {
        try {
            flush();
        } finally {
            raf.close();
        }
    }

    // ================================================================== кластеры

    private long off(int c) {
        return dataOff + (long) (c - 2) * clusterSize;
    }

    private boolean end(int c) {
        return c < 2 || c >= 0x0FFFFFF8;
    }

    private void set(int c, int v) {
        fat[c] = v;
        dirtyFat.set(c * 4 / bps);
    }

    private List<Integer> chain(int start) throws IOException {
        List<Integer> r = new ArrayList<>();
        int c = start;
        while (!end(c) && c < fat.length) {
            r.add(c);
            if (r.size() > fat.length) throw new IOException("FAT повреждена (цикл)");
            c = fat[c];
        }
        return r;
    }

    private int alloc() throws IOException {
        for (int pass = 0; pass < 2; pass++) {
            for (int c = pass == 0 ? nextFree : 2; c < fat.length; c++) {
                if (fat[c] == 0) {
                    set(c, EOC);
                    nextFree = c + 1;
                    return c;
                }
            }
        }
        throw new IOException("На виртуальной SD-карте нет места");
    }

    private void freeChain(int start) throws IOException {
        for (int c : chain(start)) {
            set(c, 0);
            if (c < nextFree) nextFree = c;
        }
    }

    public synchronized long freeBytes() {
        long n = 0;
        for (int c = 2; c < fat.length; c++) if (fat[c] == 0) n++;
        return n * clusterSize;
    }

    public long totalBytes() {
        return (long) clusterCount * clusterSize;
    }

    /** Записать изменённые сектора FAT во все копии + FSInfo. */
    public synchronized void flush() throws IOException {
        if (dirtyFat.isEmpty()) return;
        byte[] sec = new byte[bps];
        for (int s = dirtyFat.nextSetBit(0); s >= 0; s = dirtyFat.nextSetBit(s + 1)) {
            int first = s * bps / 4;
            for (int i = 0; i < bps / 4; i++) {
                int c = first + i;
                int v = c < fat.length ? fat[c] : 0;
                if (c == 0) v = 0x0FFFFFF8;
                else if (c == 1) v = 0x0FFFFFFF;
                le32(sec, i * 4, v);
            }
            for (int k = 0; k < nFats; k++) {
                raf.seek(fatOff + (long) k * fatSectors * bps + (long) s * bps);
                raf.write(sec);
            }
        }
        dirtyFat.clear();
        byte[] fsi = new byte[512];
        raf.seek(bps);
        raf.readFully(fsi);
        if (u32(fsi, 0) == 0x41615252L) {
            le32(fsi, 488, freeBytes() / clusterSize);
            le32(fsi, 492, nextFree);
            raf.seek(bps);
            raf.write(fsi);
        }
    }

    // ================================================================== папки

    private byte[] readChain(int start) throws IOException {
        List<Integer> ch = chain(start);
        byte[] d = new byte[ch.size() * clusterSize];
        for (int i = 0; i < ch.size(); i++) {
            raf.seek(off(ch.get(i)));
            raf.readFully(d, i * clusterSize, clusterSize);
        }
        return d;
    }

    /** Все записи папки (в т.ч. метку тома при withLabel). */
    private List<Entry> rawList(int dirCluster, boolean withLabel) throws IOException {
        byte[] d = readChain(dirCluster);
        List<Entry> r = new ArrayList<>();
        StringBuilder lfn = new StringBuilder();
        int lfnStart = -1;
        for (int i = 0; i * 32 < d.length; i++) {
            int p = i * 32;
            int first = d[p] & 0xff;
            if (first == 0) break;
            int attr = d[p + 11] & 0xff;
            if (first == 0xE5) {
                lfn.setLength(0);
                lfnStart = -1;
                continue;
            }
            if (attr == 0x0F) {
                if ((first & 0x40) != 0) {
                    lfn.setLength(0);
                    lfnStart = i;
                }
                StringBuilder part = new StringBuilder();
                int[] offs = {1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30};
                for (int o : offs) {
                    int ch = u16(d, p + o);
                    if (ch == 0 || ch == 0xFFFF) break;
                    part.append((char) ch);
                }
                lfn.insert(0, part);
                continue;
            }
            String sn = shortToString(d, p);
            if ((attr & 0x08) != 0) {
                if (withLabel) {
                    Entry e = new Entry();
                    e.shortName = new String(d, p, 11, StandardCharsets.ISO_8859_1);
                    r.add(e);
                }
                lfn.setLength(0);
                lfnStart = -1;
                continue;
            }
            Entry e = new Entry();
            e.name = lfn.length() > 0 ? lfn.toString() : sn;
            e.shortName = new String(d, p, 11, StandardCharsets.ISO_8859_1);
            e.dir = (attr & 0x10) != 0;
            e.size = e.dir ? 0 : u32(d, p + 28);
            e.cluster = u16(d, p + 26) | (u16(d, p + 20) << 16);
            e.mtime = dosTime(u16(d, p + 24), u16(d, p + 22));
            e.dirCluster = dirCluster;
            e.slot = i;
            e.slots = lfnStart >= 0 && lfn.length() > 0 ? i - lfnStart + 1 : 1;
            lfn.setLength(0);
            lfnStart = -1;
            if (e.name.equals(".") || e.name.equals("..")) continue;
            r.add(e);
        }
        return r;
    }

    private static String shortToString(byte[] d, int p) {
        String b = new String(d, p, 8, StandardCharsets.ISO_8859_1).trim();
        String e = new String(d, p + 8, 3, StandardCharsets.ISO_8859_1).trim();
        if ((d[p + 12] & 0x08) != 0) b = b.toLowerCase(Locale.ROOT);
        if ((d[p + 12] & 0x10) != 0) e = e.toLowerCase(Locale.ROOT);
        if (!b.isEmpty() && (b.charAt(0) & 0xff) == 0x05) b = (char) 0xE5 + b.substring(1);
        return e.isEmpty() ? b : b + "." + e;
    }

    private static String[] split(String path) {
        List<String> r = new ArrayList<>();
        for (String s : path.split("/")) if (!s.isEmpty() && !s.equals(".")) r.add(s);
        return r.toArray(new String[0]);
    }

    private Entry find(int dirCluster, String name) throws IOException {
        for (Entry e : rawList(dirCluster, false)) if (e.name.equalsIgnoreCase(name)) return e;
        return null;
    }

    /** Кластер папки по пути ("" = корень). */
    private int dirCluster(String path) throws IOException {
        int c = rootCluster;
        for (String s : split(path)) {
            Entry e = find(c, s);
            if (e == null || !e.dir) throw new FileNotFoundException("Нет папки: " + s);
            c = e.cluster == 0 ? rootCluster : e.cluster;
        }
        return c;
    }

    public synchronized Entry stat(String path) throws IOException {
        String[] p = split(path);
        if (p.length == 0) {
            Entry e = new Entry();
            e.name = "";
            e.dir = true;
            e.cluster = rootCluster;
            return e;
        }
        return find(dirCluster(parent(path)), p[p.length - 1]);
    }

    public synchronized boolean exists(String path) throws IOException {
        try {
            return stat(path) != null;
        } catch (FileNotFoundException e) {
            return false;
        }
    }

    public synchronized List<Entry> list(String path) throws IOException {
        return rawList(dirCluster(path), false);
    }

    static String parent(String path) {
        String[] p = split(path);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < p.length - 1; i++) sb.append('/').append(p[i]);
        return sb.toString();
    }

    static String baseName(String path) {
        String[] p = split(path);
        return p.length == 0 ? "" : p[p.length - 1];
    }

    // ================================================================== запись записей папки

    /** Позиция слота: {кластер, смещение}; расширяет папку при необходимости. */
    private long slotOffset(int dirCluster, int slot, boolean grow) throws IOException {
        int per = clusterSize / 32;
        List<Integer> ch = chain(dirCluster);
        int idx = slot / per;
        while (idx >= ch.size()) {
            if (!grow) throw new IOException("слот вне папки");
            int n = alloc();
            set(ch.get(ch.size() - 1), n);
            raf.seek(off(n));
            raf.write(new byte[clusterSize]);
            ch.add(n);
        }
        return off(ch.get(idx)) + (long) (slot % per) * 32;
    }

    private int findFreeSlots(int dirCluster, int need) throws IOException {
        byte[] d = readChain(dirCluster);
        int run = 0;
        int total = d.length / 32;
        for (int i = 0; i < total; i++) {
            int first = d[i * 32] & 0xff;
            if (first == 0) {
                // всё дальше свободно; при нехватке папку расширит slotOffset
                return i - run;
            }
            if (first == 0xE5) {
                if (++run == need) return i - need + 1;
            } else {
                run = 0;
            }
        }
        return total - run;
    }

    private void writeEntries(int dirCluster, int slot, byte[] ents) throws IOException {
        for (int i = 0; i < ents.length / 32; i++) {
            raf.seek(slotOffset(dirCluster, slot + i, true));
            raf.write(ents, i * 32, 32);
        }
    }

    private void markDeleted(Entry e) throws IOException {
        for (int i = e.slot - e.slots + 1; i <= e.slot; i++) {
            raf.seek(slotOffset(e.dirCluster, i, false));
            raf.write(0xE5);
        }
    }

    private static boolean validShortChar(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || "$%'-_@~`!(){}^#&".indexOf(c) >= 0;
    }

    /** Короткое имя 8.3 (11 байт) и флаг «нужно LFN». */
    private byte[] makeShort(int dirCluster, String name, boolean[] needLfn) throws IOException {
        String up = name.toUpperCase(Locale.ROOT);
        int dot = up.lastIndexOf('.');
        String b = dot > 0 ? up.substring(0, dot) : up;
        String e = dot > 0 ? up.substring(dot + 1) : "";
        boolean fits = b.length() <= 8 && e.length() <= 3 && !b.isEmpty() && name.equals(up);
        StringBuilder bb = new StringBuilder(), eb = new StringBuilder();
        for (char c : b.toCharArray()) if (validShortChar(c)) bb.append(c); else if (c != ' ' && c != '.') { bb.append('_'); fits = false; } else fits = false;
        for (char c : e.toCharArray()) if (validShortChar(c)) eb.append(c); else { eb.append('_'); fits = false; }
        if (bb.length() == 0) bb.append('_');
        needLfn[0] = !fits;
        String base = bb.toString(), ext = eb.length() > 3 ? eb.substring(0, 3) : eb.toString();
        List<String> used = new ArrayList<>();
        for (Entry x : rawList(dirCluster, true)) if (x.shortName != null) used.add(x.shortName);
        String cand;
        if (fits) {
            cand = pad(base, 8) + pad(ext, 3);
            if (!used.contains(cand)) return cand.getBytes(StandardCharsets.ISO_8859_1);
            needLfn[0] = true;
        }
        for (int n = 1; n < 1000000; n++) {
            String tail = "~" + n;
            String bn = base.length() + tail.length() > 8 ? base.substring(0, 8 - tail.length()) : base;
            cand = pad(bn + tail, 8) + pad(ext, 3);
            if (!used.contains(cand)) return cand.getBytes(StandardCharsets.ISO_8859_1);
        }
        throw new IOException("Слишком много похожих имён");
    }

    private static String pad(String s, int n) {
        StringBuilder sb = new StringBuilder(s);
        while (sb.length() < n) sb.append(' ');
        return sb.substring(0, n);
    }

    private static int checksum(byte[] sn) {
        int s = 0;
        for (int i = 0; i < 11; i++) s = (((s & 1) << 7) + ((s & 0xff) >> 1) + (sn[i] & 0xff)) & 0xff;
        return s;
    }

    private byte[] buildEntries(int dirCluster, String name, int attr, int cluster, long size) throws IOException {
        if (name.isEmpty() || name.length() > 255 || name.matches(".*[\\\\/:*?\"<>|\\x00-\\x1f].*") || name.equals(".") || name.equals("..")) {
            throw new IOException("Недопустимое имя для FAT: " + name);
        }
        boolean[] need = new boolean[1];
        byte[] sn = makeShort(dirCluster, name, need);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        if (need[0]) {
            int ck = checksum(sn);
            int n = (name.length() + 12) / 13;
            int[] offs = {1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30};
            for (int seq = n; seq >= 1; seq--) {
                byte[] e = new byte[32];
                e[0] = (byte) (seq | (seq == n ? 0x40 : 0));
                e[11] = 0x0F;
                e[13] = (byte) ck;
                for (int k = 0; k < 13; k++) {
                    int idx = (seq - 1) * 13 + k;
                    int ch = idx < name.length() ? name.charAt(idx) : idx == name.length() ? 0 : 0xFFFF;
                    le16(e, offs[k], ch);
                }
                o.write(e, 0, 32);
            }
        }
        byte[] s = new byte[32];
        System.arraycopy(sn, 0, s, 0, 11);
        s[11] = (byte) attr;
        stamp(s, 0);
        le16(s, 20, cluster >>> 16);
        le16(s, 26, cluster & 0xFFFF);
        le32(s, 28, size);
        o.write(s, 0, 32);
        return o.toByteArray();
    }

    private Entry addEntry(int dirCluster, String name, int attr, int cluster, long size) throws IOException {
        if (find(dirCluster, name) != null) throw new IOException("Уже существует: " + name);
        byte[] ents = buildEntries(dirCluster, name, attr, cluster, size);
        int slot = findFreeSlots(dirCluster, ents.length / 32);
        writeEntries(dirCluster, slot, ents);
        return find(dirCluster, name);
    }

    // ================================================================== операции

    public synchronized void mkdirs(String path) throws IOException {
        int c = rootCluster;
        for (String s : split(path)) {
            Entry e = find(c, s);
            if (e == null) {
                int nc = alloc();
                byte[] z = new byte[clusterSize];
                // "." и ".."
                System.arraycopy(".          ".getBytes(StandardCharsets.US_ASCII), 0, z, 0, 11);
                z[11] = 0x10;
                stamp(z, 0);
                le16(z, 20, nc >>> 16);
                le16(z, 26, nc & 0xFFFF);
                System.arraycopy("..         ".getBytes(StandardCharsets.US_ASCII), 0, z, 32, 11);
                z[43] = 0x10;
                stamp(z, 32);
                int pc = c == rootCluster ? 0 : c;
                le16(z, 52, pc >>> 16);
                le16(z, 58, pc & 0xFFFF);
                raf.seek(off(nc));
                raf.write(z);
                try {
                    addEntry(c, s, 0x10, nc, 0);
                } catch (IOException ex) {
                    freeChain(nc);
                    flush();
                    throw ex;
                }
                c = nc;
            } else if (!e.dir) {
                throw new IOException("Это файл: " + s);
            } else {
                c = e.cluster;
            }
        }
        flush();
    }

    /** Записать файл (замена, если существует). */
    public synchronized void writeFile(String path, InputStream in, long length, Progress p) throws IOException {
        if (length > MAX_FILE) throw new IOException("FAT32 не хранит файлы больше 4 ГБ");
        int dc = dirCluster(parent(path));
        String name = baseName(path);
        Entry old = find(dc, name);
        if (old != null) {
            if (old.dir) throw new IOException("Это папка: " + name);
            delete(old);
        }
        int first = 0, prev = 0;
        long written = 0;
        byte[] buf = new byte[Math.max(clusterSize, 1 << 20) / clusterSize * clusterSize];
        try {
            while (true) {
                int n = 0;
                while (n < buf.length) {
                    int r = in.read(buf, n, buf.length - n);
                    if (r < 0) break;
                    n += r;
                }
                if (n == 0) break;
                if (written + n > MAX_FILE) throw new IOException("FAT32 не хранит файлы больше 4 ГБ");
                int need = (n + clusterSize - 1) / clusterSize;
                // выделяем кластеры и пишем непрерывными отрезками
                int runStart = -1, runLen = 0, bufPos = 0;
                for (int i = 0; i < need; i++) {
                    int c = alloc();
                    if (prev != 0) set(prev, c);
                    else first = c;
                    prev = c;
                    if (runStart >= 0 && c == runStart + runLen) {
                        runLen++;
                    } else {
                        if (runStart >= 0) {
                            int bytes = Math.min(runLen * clusterSize, n - bufPos);
                            raf.seek(off(runStart));
                            raf.write(buf, bufPos, bytes);
                            bufPos += bytes;
                        }
                        runStart = c;
                        runLen = 1;
                    }
                }
                if (runStart >= 0) {
                    raf.seek(off(runStart));
                    raf.write(buf, bufPos, n - bufPos);
                }
                written += n;
                if (p != null) p.on(written, length);
                if (n < buf.length) break;
            }
        } catch (IOException e) {
            if (first != 0) freeChain(first);
            flush();
            throw e;
        }
        try {
            addEntry(dc, name, 0x20, first, written);
        } catch (IOException ex) {
            if (first != 0) freeChain(first);
            flush();
            throw ex;
        }
        flush();
    }

    public void writeBytes(String path, byte[] data) throws IOException {
        writeFile(path, new java.io.ByteArrayInputStream(data), data.length, null);
    }

    public synchronized InputStream open(String path) throws IOException {
        final Entry e = stat(path);
        if (e == null) throw new FileNotFoundException(path);
        if (e.dir) throw new IOException("Это папка");
        final List<Integer> ch = chain(e.cluster);
        return new InputStream() {
            long pos;

            @Override
            public int read() throws IOException {
                byte[] b = new byte[1];
                return read(b, 0, 1) < 0 ? -1 : b[0] & 0xff;
            }

            @Override
            public int read(byte[] b, int o, int l) throws IOException {
                if (pos >= e.size) return -1;
                int ci = (int) (pos / clusterSize);
                if (ci >= ch.size()) return -1;
                int inC = (int) (pos % clusterSize);
                // склеиваем подряд идущие кластеры
                int run = 1;
                while (ci + run < ch.size() && ch.get(ci + run) == ch.get(ci) + run && (long) run * clusterSize < l + inC) run++;
                int n = (int) Math.min(Math.min(l, (long) run * clusterSize - inC), e.size - pos);
                synchronized (FatFs.this) {
                    raf.seek(off(ch.get(ci)) + inC);
                    raf.readFully(b, o, n);
                }
                pos += n;
                return n;
            }
        };
    }

    private void delete(Entry e) throws IOException {
        if (e.dir) {
            for (Entry k : rawList(e.cluster, false)) delete(k);
        }
        if (e.cluster >= 2) freeChain(e.cluster);
        markDeleted(e);
    }

    public synchronized void delete(String path) throws IOException {
        Entry e = stat(path);
        if (e == null) throw new FileNotFoundException(path);
        if (split(path).length == 0) throw new IOException("Нельзя удалить корень");
        delete(e);
        flush();
    }

    /** Переименовать и/или переместить (внутри этого образа). */
    public synchronized void move(String from, String to) throws IOException {
        Entry e = stat(from);
        if (e == null) throw new FileNotFoundException(from);
        if (e.dir && (norm(to) + "/").toLowerCase(Locale.ROOT).startsWith(norm(from).toLowerCase(Locale.ROOT) + "/")) {
            throw new IOException("Нельзя переместить папку внутрь самой себя");
        }
        int dc = dirCluster(parent(to));
        String name = baseName(to);
        if (find(dc, name) != null && !(dc == e.dirCluster && name.equalsIgnoreCase(e.name) && !name.equals(e.name))) {
            throw new IOException("Уже существует: " + name);
        }
        markDeleted(e);
        addEntry(dc, name, e.dir ? 0x10 : 0x20, e.cluster, e.size);
        if (e.dir && dc != e.dirCluster) {
            // обновить ".." в перемещённой папке
            int pc = dc == rootCluster ? 0 : dc;
            byte[] two = new byte[64];
            raf.seek(off(e.cluster));
            raf.readFully(two);
            le16(two, 52, pc >>> 16);
            le16(two, 58, pc & 0xFFFF);
            raf.seek(off(e.cluster));
            raf.write(two);
        }
        flush();
    }

    private static String norm(String p) {
        StringBuilder sb = new StringBuilder();
        for (String s : split(p)) sb.append('/').append(s);
        return sb.toString();
    }

    /** Размер и число файлов/папок. */
    public synchronized long[] du(String path) throws IOException {
        long[] r = {0, 0, 0};
        Entry e = stat(path);
        if (e == null) return r;
        if (!e.dir) {
            r[0] = e.size;
            r[1] = 1;
            return r;
        }
        du(e.cluster, r);
        return r;
    }

    private void du(int c, long[] r) throws IOException {
        for (Entry k : rawList(c, false)) {
            if (k.dir) {
                r[2]++;
                du(k.cluster, r);
            } else {
                r[0] += k.size;
                r[1]++;
            }
        }
    }

    // ================================================================== импорт / экспорт

    /** Скопировать файл или папку с телефона внутрь образа. */
    public void importFrom(File src, String dst, Progress p) throws IOException {
        if (src.isDirectory()) {
            mkdirs(dst);
            File[] ch = src.listFiles();
            if (ch != null) for (File c : ch) importFrom(c, dst + "/" + c.getName(), p);
        } else {
            try (InputStream in = new java.io.FileInputStream(src)) {
                writeFile(dst, in, src.length(), p);
            }
        }
    }

    /** Скопировать из образа на телефон. */
    public void exportTo(String src, File dst) throws IOException {
        Entry e = stat(src);
        if (e == null) throw new FileNotFoundException(src);
        if (e.dir) {
            dst.mkdirs();
            for (Entry k : list(src)) exportTo(src + "/" + k.name, new File(dst, k.name));
        } else {
            dst.getParentFile().mkdirs();
            try (InputStream in = open(src); OutputStream o = new java.io.FileOutputStream(dst)) {
                byte[] b = new byte[1 << 16];
                int r;
                while ((r = in.read(b)) > 0) o.write(b, 0, r);
            }
        }
    }

    /** Копия внутри образа или между образами. */
    public static void copy(FatFs from, String src, FatFs to, String dst) throws IOException {
        Entry e = from.stat(src);
        if (e == null) throw new FileNotFoundException(src);
        if (e.dir) {
            to.mkdirs(dst);
            for (Entry k : from.list(src)) copy(from, src + "/" + k.name, to, dst + "/" + k.name);
        } else {
            if (from == to) {
                // читаем в память порциями через временный файл, чтобы не держать два синхронных доступа
                File tmp = File.createTempFile("fatcp", null);
                try {
                    from.exportTo(src, tmp);
                    try (InputStream in = new java.io.FileInputStream(tmp)) {
                        to.writeFile(dst, in, tmp.length(), null);
                    }
                } finally {
                    tmp.delete();
                }
            } else {
                try (InputStream in = from.open(src)) {
                    to.writeFile(dst, in, e.size, null);
                }
            }
        }
    }

    // ================================================================== утилиты

    private static void stamp(byte[] b, int p) {
        Calendar c = Calendar.getInstance();
        int time = (c.get(Calendar.HOUR_OF_DAY) << 11) | (c.get(Calendar.MINUTE) << 5) | (c.get(Calendar.SECOND) / 2);
        int date = ((c.get(Calendar.YEAR) - 1980) << 9) | ((c.get(Calendar.MONTH) + 1) << 5) | c.get(Calendar.DAY_OF_MONTH);
        le16(b, p + 14, time);
        le16(b, p + 16, date);
        le16(b, p + 18, date);
        le16(b, p + 22, time);
        le16(b, p + 24, date);
    }

    private static long dosTime(int date, int time) {
        if (date == 0) return 0;
        Calendar c = Calendar.getInstance();
        c.set(1980 + (date >> 9), ((date >> 5) & 15) - 1, Math.max(1, date & 31), time >> 11, (time >> 5) & 63, (time & 31) * 2);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    static int u16(byte[] b, int o) {
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8);
    }

    static long u32(byte[] b, int o) {
        return (b[o] & 0xffL) | ((b[o + 1] & 0xffL) << 8) | ((b[o + 2] & 0xffL) << 16) | ((b[o + 3] & 0xffL) << 24);
    }

    static void le16(byte[] b, int o, int v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >>> 8);
    }

    static void le32(byte[] b, int o, long v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >>> 8);
        b[o + 2] = (byte) (v >>> 16);
        b[o + 3] = (byte) (v >>> 24);
    }
}
