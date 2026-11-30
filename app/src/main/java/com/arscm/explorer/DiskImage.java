package com.arscm.explorer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * Образы дисков и разделов (*.img) — только чтение.
 * Поддержка: Android sparse, ext2/3/4, boot/recovery/vendor_boot (+ ramdisk cpio, gzip/lz4),
 * FAT12/16/32 (в т.ч. внутри MBR), ISO9660. Обычные картинки с расширением .img тоже распознаются.
 */
public final class DiskImage implements Closeable {

    // ================================================================== узлы

    public abstract static class Node {
        public String name;
        public boolean dir;
        public long size;
        public long mtime;
        public String info = "";
        private List<Node> kids;

        protected List<Node> load() throws IOException {
            return new ArrayList<>();
        }

        public synchronized List<Node> children() throws IOException {
            if (kids == null) {
                List<Node> k = load();
                Collections.sort(k, (a, b) -> a.dir != b.dir ? (a.dir ? -1 : 1) : a.name.compareToIgnoreCase(b.name));
                kids = k;
            }
            return kids;
        }

        public InputStream open() throws IOException {
            return new ByteArrayInputStream(new byte[0]);
        }
    }

    static final class MemNode extends Node {
        final byte[] data;
        final List<Node> list = new ArrayList<>();

        MemNode(String name, byte[] data, boolean dir) {
            this.name = name;
            this.data = data;
            this.dir = dir;
            this.size = data == null ? 0 : data.length;
        }

        @Override
        protected List<Node> load() {
            return new ArrayList<>(list);
        }

        @Override
        public InputStream open() {
            return new ByteArrayInputStream(data == null ? new byte[0] : data);
        }
    }

    /** Кусок исходного файла (ядро, ramdisk, раздел и т.п.). */
    final class SliceNode extends Node {
        final long off;

        SliceNode(String name, long off, long len) {
            this.name = name;
            this.off = off;
            this.size = len;
        }

        @Override
        public InputStream open() {
            return new SliceStream(off, size);
        }
    }

    // ================================================================== доступ к файлу

    private final RandomAccessFile raf;
    public final File file;
    public final long length;
    public String format = "?";
    public Node root;
    /** Если файл на самом деле картинка — её расширение. */
    public String imageExt;

    private DiskImage(File f) throws IOException {
        file = f;
        raf = new RandomAccessFile(f, "r");
        length = raf.length();
    }

    synchronized void read(long off, byte[] b, int o, int len) throws IOException {
        raf.seek(off);
        raf.readFully(b, o, len);
    }

    byte[] read(long off, int len) throws IOException {
        byte[] b = new byte[len];
        read(off, b, 0, len);
        return b;
    }

    @Override
    public void close() throws IOException {
        raf.close();
    }

    final class SliceStream extends InputStream {
        long pos, end;

        SliceStream(long off, long len) {
            pos = off;
            end = Math.min(off + len, length);
        }

        @Override
        public int read() throws IOException {
            byte[] b = new byte[1];
            return read(b, 0, 1) < 0 ? -1 : b[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int o, int l) throws IOException {
            if (pos >= end) return -1;
            int n = (int) Math.min(l, end - pos);
            DiskImage.this.read(pos, b, o, n);
            pos += n;
            return n;
        }
    }

    static int u16(byte[] b, int o) {
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8);
    }

    static long u32(byte[] b, int o) {
        return (b[o] & 0xffL) | ((b[o + 1] & 0xffL) << 8) | ((b[o + 2] & 0xffL) << 16) | ((b[o + 3] & 0xffL) << 24);
    }

    static long u64(byte[] b, int o) {
        return u32(b, o) | (u32(b, o + 4) << 32);
    }

    static String str(byte[] b, int o, int max) {
        int e = o;
        while (e < o + max && e < b.length && b[e] != 0) e++;
        return new String(b, o, e - o, StandardCharsets.UTF_8).trim();
    }

    // ================================================================== открытие

    public interface Progress {
        void on(String msg);
    }

    /**
     * Открыть образ. Android sparse сначала разворачивается в cacheDir.
     */
    public static DiskImage open(File f, File cacheDir, Progress p) throws IOException {
        byte[] head = new byte[64];
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            r.readFully(head, 0, (int) Math.min(64, r.length()));
        }
        if (u32(head, 0) == 0xED26FF3AL) {
            if (p != null) p.on("Распаковка sparse-образа…");
            File raw = new File(cacheDir, "unsparse_" + Integer.toHexString(f.getAbsolutePath().hashCode()) + ".img");
            if (!raw.isFile() || raw.lastModified() < f.lastModified()) unsparse(f, raw);
            DiskImage d = open(raw, cacheDir, p);
            d.format = "Android sparse → " + d.format;
            return d;
        }
        DiskImage d = new DiskImage(f);
        try {
            d.detect();
        } catch (IOException | RuntimeException e) {
            d.close();
            throw e;
        }
        return d;
    }

    private void detect() throws IOException {
        byte[] h = read(0, (int) Math.min(length, 0x9000));
        imageExt = Utils.imageExt(h);
        if (imageExt != null) {
            format = "Изображение " + imageExt;
            return;
        }
        if (h.length >= 8 && new String(h, 0, 8, StandardCharsets.US_ASCII).equals("ANDROID!")) {
            parseBoot(h);
            return;
        }
        if (h.length >= 8 && new String(h, 0, 8, StandardCharsets.US_ASCII).equals("VNDRBOOT")) {
            parseVendorBoot(h);
            return;
        }
        if (h.length > 1082 && u16(h, 1080) == 0xEF53) {
            root = new Ext4(0).rootNode();
            return;
        }
        if (h.length > 1028 && u32(h, 1024) == 0xE0F5E1E2L) {
            throw new IOException("EROFS — сжатая read-only ФС Android 11+. Её чтение пока не поддерживается.\n"
                    + "Извлеките на ПК: extract.erofs / 7-Zip 23+.");
        }
        if (h.length >= 0x8006 && h[0x8000] == 1 && new String(h, 0x8001, 5, StandardCharsets.US_ASCII).equals("CD001")) {
            root = new Iso().rootNode();
            return;
        }
        if (h.length >= 512 && (h[510] & 0xff) == 0x55 && (h[511] & 0xff) == 0xAA) {
            if (fatValid(h, 0)) {
                root = new Fat(0).rootNode();
                return;
            }
            // MBR: ищем FAT-раздел
            for (int i = 0; i < 4; i++) {
                int e = 446 + i * 16;
                int type = h[e + 4] & 0xff;
                long lba = u32(h, e + 8);
                if (type == 0 || lba == 0) continue;
                long off = lba * 512;
                if (off + 512 > length) continue;
                byte[] bs = read(off, 512);
                if (fatValid(bs, 0)) {
                    root = new Fat(off).rootNode();
                    format = format + " (MBR, раздел " + (i + 1) + ")";
                    return;
                }
            }
        }
        if (length > 4096 + 8 && u32(read(4096, 4), 0) == 0x616C4467L) {
            parseSuper();
            return;
        }
        throw new IOException("Неизвестный формат образа.\nПоддерживаются: ext4, Android sparse, boot/recovery/vendor_boot, "
                + "super (динамические разделы), FAT, ISO9660.");
    }

    // ================================================================== Android sparse

    static void unsparse(File in, File out) throws IOException {
        try (RandomAccessFile r = new RandomAccessFile(in, "r"); RandomAccessFile w = new RandomAccessFile(out, "rw")) {
            byte[] hdr = new byte[28];
            r.readFully(hdr);
            int fileHdr = u16(hdr, 8), chunkHdr = u16(hdr, 10);
            long blk = u32(hdr, 12), total = u32(hdr, 16), chunks = u32(hdr, 20);
            r.seek(fileHdr);
            w.setLength(0);
            long pos = 0;
            byte[] buf = new byte[1 << 20];
            byte[] ch = new byte[chunkHdr];
            for (long c = 0; c < chunks; c++) {
                r.readFully(ch);
                int type = u16(ch, 0);
                long blocks = u32(ch, 4), tot = u32(ch, 8);
                long bytes = blocks * blk;
                long dataLen = tot - chunkHdr;
                switch (type) {
                    case 0xCAC1: { // raw
                        w.seek(pos);
                        long left = bytes;
                        while (left > 0) {
                            int n = (int) Math.min(buf.length, left);
                            r.readFully(buf, 0, n);
                            w.write(buf, 0, n);
                            left -= n;
                        }
                        break;
                    }
                    case 0xCAC2: { // fill
                        byte[] v = new byte[4];
                        r.readFully(v);
                        boolean zero = v[0] == 0 && v[1] == 0 && v[2] == 0 && v[3] == 0;
                        if (!zero) {
                            byte[] fill = new byte[(int) Math.min(buf.length, bytes)];
                            for (int i = 0; i < fill.length; i++) fill[i] = v[i & 3];
                            w.seek(pos);
                            long left = bytes;
                            while (left > 0) {
                                int n = (int) Math.min(fill.length, left);
                                w.write(fill, 0, n);
                                left -= n;
                            }
                        }
                        break;
                    }
                    case 0xCAC3: // don't care
                        break;
                    case 0xCAC4: // crc
                        r.skipBytes((int) dataLen);
                        break;
                    default:
                        throw new IOException("sparse: неизвестный чанк 0x" + Integer.toHexString(type));
                }
                pos += bytes;
            }
            w.setLength(Math.max(pos, total * blk));
        }
    }

    // ================================================================== boot.img

    private static long pages(long size, long page) {
        return (size + page - 1) / page * page;
    }

    private void parseBoot(byte[] h) throws IOException {
        int ver = (int) u32(h, 40);
        MemNode r = new MemNode("/", null, true);
        long kernel, ramdisk, page;
        StringBuilder inf = new StringBuilder();
        if (ver >= 3) {
            page = 4096;
            kernel = u32(h, 8);
            ramdisk = u32(h, 12);
            long off = page;
            addSlice(r, "kernel", off, kernel);
            off += pages(kernel, page);
            addRamdisk(r, "ramdisk", off, ramdisk);
            off += pages(ramdisk, page);
            if (ver >= 4) {
                long sig = u32(h, 1580);
                if (sig > 0) addSlice(r, "boot_signature", off, sig);
            }
            inf.append("cmdline: ").append(str(h, 44, 1536));
        } else {
            page = u32(h, 36);
            if (page == 0) page = 2048;
            kernel = u32(h, 8);
            ramdisk = u32(h, 16);
            long second = u32(h, 24);
            long off = page;
            addSlice(r, "kernel", off, kernel);
            off += pages(kernel, page);
            addRamdisk(r, "ramdisk", off, ramdisk);
            off += pages(ramdisk, page);
            if (second > 0) addSlice(r, "second", off, second);
            off += pages(second, page);
            if (ver >= 1) {
                long dtbo = u32(h, 1632);
                if (dtbo > 0) addSlice(r, "recovery_dtbo", off, dtbo);
                off += pages(dtbo, page);
            }
            if (ver >= 2) {
                long dtb = u32(h, 1648);
                if (dtb > 0) addSlice(r, "dtb", off, dtb);
            }
            String name = str(h, 48, 16);
            if (!name.isEmpty()) inf.append("name: ").append(name).append('\n');
            inf.append("cmdline: ").append(str(h, 64, 512)).append(str(h, 608, 1024));
        }
        r.list.add(new MemNode("header.txt", ("Android boot image, header v" + ver + "\npage size: " + page
                + "\nkernel: " + kernel + " B\nramdisk: " + ramdisk + " B\n" + inf).getBytes(StandardCharsets.UTF_8), false));
        format = "Android boot image v" + ver;
        root = r;
    }

    private void parseVendorBoot(byte[] h) throws IOException {
        int ver = (int) u32(h, 8);
        long page = u32(h, 12);
        long rd = u32(h, 24);
        long hdrSize = u32(h, 2096);
        long dtb = u32(h, 2100);
        MemNode r = new MemNode("/", null, true);
        long off = pages(hdrSize, page);
        addRamdisk(r, "vendor_ramdisk", off, rd);
        off += pages(rd, page);
        if (dtb > 0) addSlice(r, "dtb", off, dtb);
        r.list.add(new MemNode("header.txt", ("Android vendor_boot, header v" + ver + "\npage size: " + page
                + "\nname: " + str(h, 2080, 16) + "\ncmdline: " + str(h, 28, 2048)).getBytes(StandardCharsets.UTF_8), false));
        format = "Android vendor_boot v" + ver;
        root = r;
    }

    private void addSlice(MemNode r, String name, long off, long len) {
        if (len <= 0 || off >= length) return;
        r.list.add(new SliceNode(name, off, Math.min(len, length - off)));
    }

    private void addRamdisk(MemNode r, String name, long off, long len) {
        if (len <= 0 || off >= length) return;
        final long l = Math.min(len, length - off);
        final SliceNode raw = new SliceNode(name + ".raw", off, l);
        r.list.add(raw);
        Node tree = new Node() {
            @Override
            protected List<Node> load() throws IOException {
                byte[] packed = Utils.readAll(raw.open());
                byte[] cpio = decompress(packed);
                return Cpio.parse(cpio).list;
            }
        };
        tree.name = name;
        tree.dir = true;
        tree.info = "ramdisk (cpio)";
        r.list.add(tree);
    }

    /** gzip / lz4 legacy / lz4 frame / без сжатия. */
    static byte[] decompress(byte[] d) throws IOException {
        if (d.length > 2 && (d[0] & 0xff) == 0x1f && (d[1] & 0xff) == 0x8b) {
            return Utils.readAll(new GZIPInputStream(new ByteArrayInputStream(d)));
        }
        if (d.length > 4 && u32(d, 0) == 0x184C2102L) return Lz4.legacy(d);
        if (d.length > 4 && u32(d, 0) == 0x184D2204L) return Lz4.frame(d);
        if (d.length > 6 && new String(d, 0, 6, StandardCharsets.US_ASCII).equals("070701")) return d;
        if (d.length > 6 && (d[0] & 0xff) == 0xFD && d[1] == '7' && d[2] == 'z') {
            throw new IOException("ramdisk сжат XZ — не поддерживается. Используйте ramdisk.raw");
        }
        if (d.length > 3 && (d[0] & 0xff) == 0x5D && d[1] == 0) {
            throw new IOException("ramdisk сжат LZMA — не поддерживается. Используйте ramdisk.raw");
        }
        throw new IOException("Неизвестное сжатие ramdisk. Используйте ramdisk.raw");
    }

    // ================================================================== super.img (динамические разделы)

    private void parseSuper() throws IOException {
        // geometry @4096, metadata (primary) @ 4096*3 = 12288
        byte[] geo = read(4096, 52);
        long maxMeta = u32(geo, 40);
        long metaOff = 4096 + 4096 * 2; // primary metadata slot 0
        byte[] mh = read(metaOff, 256);
        if (u32(mh, 0) != 0x414C5030L) throw new IOException("super: нет заголовка метаданных");
        int headerSize = (int) u32(mh, 8);
        long tablesSize = u32(mh, 44);
        byte[] t = read(metaOff + headerSize, (int) Math.min(tablesSize, maxMeta));
        // дескрипторы таблиц: partitions @80, extents @92 (offset,num,entry_size)
        int pOff = (int) u32(mh, 80), pNum = (int) u32(mh, 84), pSz = (int) u32(mh, 88);
        int eOff = (int) u32(mh, 92), eNum = (int) u32(mh, 96), eSz = (int) u32(mh, 100);
        MemNode r = new MemNode("/", null, true);
        for (int i = 0; i < pNum; i++) {
            int p = pOff + i * pSz;
            String name = str(t, p, 36);
            int firstExt = (int) u32(t, p + 40), numExt = (int) u32(t, p + 44);
            if (numExt == 0) continue;
            final List<long[]> runs = new ArrayList<>(); // {targetOffsetBytes, lenBytes}
            long total = 0;
            for (int e = firstExt; e < firstExt + numExt && e < eNum; e++) {
                int x = eOff + e * eSz;
                long sectors = u64(t, x);
                int type = (int) u32(t, x + 8);
                long data = u64(t, x + 12);
                runs.add(new long[]{type == 0 ? data * 512 : -1, sectors * 512});
                total += sectors * 512;
            }
            final long sz = total;
            Node n = new Node() {
                @Override
                public InputStream open() {
                    return new RunsStream(runs, sz);
                }
            };
            n.name = name + ".img";
            n.size = total;
            n.info = "раздел";
            r.list.add(n);
        }
        format = "Android super (динамические разделы)";
        root = r;
    }

    final class RunsStream extends InputStream {
        final List<long[]> runs;
        int idx;
        long inRun;

        RunsStream(List<long[]> runs, long total) {
            this.runs = runs;
        }

        @Override
        public int read() throws IOException {
            byte[] b = new byte[1];
            return read(b, 0, 1) < 0 ? -1 : b[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int o, int l) throws IOException {
            while (idx < runs.size() && inRun >= runs.get(idx)[1]) {
                idx++;
                inRun = 0;
            }
            if (idx >= runs.size()) return -1;
            long[] r = runs.get(idx);
            int n = (int) Math.min(l, r[1] - inRun);
            if (r[0] < 0) java.util.Arrays.fill(b, o, o + n, (byte) 0);
            else DiskImage.this.read(r[0] + inRun, b, o, n);
            inRun += n;
            return n;
        }
    }

    // ================================================================== cpio newc

    static final class Cpio {
        static MemNode parse(byte[] d) throws IOException {
            MemNode root = new MemNode("/", null, true);
            Map<String, MemNode> dirs = new HashMap<>();
            dirs.put("", root);
            int p = 0;
            while (p + 110 <= d.length) {
                // пропуск выравнивания между склеенными архивами
                if (d[p] == 0) {
                    p++;
                    continue;
                }
                String magic = new String(d, p, 6, StandardCharsets.US_ASCII);
                if (!magic.equals("070701") && !magic.equals("070702")) break;
                long mode = hex(d, p + 14);
                long mtime = hex(d, p + 46);
                int fsize = (int) hex(d, p + 54);
                int nsize = (int) hex(d, p + 94);
                String name = new String(d, p + 110, Math.max(0, nsize - 1), StandardCharsets.UTF_8);
                int dataStart = align4(p + 110 + nsize);
                if (dataStart + fsize > d.length) throw new EOFException("cpio обрезан");
                p = align4(dataStart + fsize);
                if (name.equals("TRAILER!!!")) continue;
                while (name.startsWith("./")) name = name.substring(2);
                if (name.equals(".") || name.isEmpty()) continue;
                int type = (int) (mode & 0170000);
                boolean isDir = type == 0040000;
                byte[] data = null;
                if (!isDir) {
                    data = new byte[fsize];
                    System.arraycopy(d, dataStart, data, 0, fsize);
                }
                String parent = name.contains("/") ? name.substring(0, name.lastIndexOf('/')) : "";
                String base = name.substring(name.lastIndexOf('/') + 1);
                MemNode pd = mkdirs(dirs, parent);
                if (isDir) {
                    MemNode n = mkdirs(dirs, name);
                    n.mtime = mtime * 1000;
                } else {
                    MemNode n = new MemNode(base, data, false);
                    n.mtime = mtime * 1000;
                    if (type == 0120000) n.info = "→ " + new String(data, StandardCharsets.UTF_8);
                    n.info = (n.info.isEmpty() ? "" : n.info + "  ") + String.format("%o", mode & 07777);
                    pd.list.add(n);
                }
            }
            return root;
        }

        private static MemNode mkdirs(Map<String, MemNode> dirs, String path) {
            MemNode n = dirs.get(path);
            if (n != null) return n;
            String parent = path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "";
            MemNode pd = mkdirs(dirs, parent);
            n = new MemNode(path.substring(path.lastIndexOf('/') + 1), null, true);
            pd.list.add(n);
            dirs.put(path, n);
            return n;
        }

        private static int align4(int v) {
            return (v + 3) & ~3;
        }

        private static long hex(byte[] d, int o) {
            return Long.parseLong(new String(d, o, 8, StandardCharsets.US_ASCII), 16);
        }
    }

    // ================================================================== LZ4

    static final class Lz4 {
        static byte[] legacy(byte[] d) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int p = 4;
            byte[] buf = new byte[8 << 20];
            while (p + 4 <= d.length) {
                long sz = u32(d, p);
                if (sz == 0x184C2102L) { // следующий фрейм (склеенные)
                    p += 4;
                    continue;
                }
                p += 4;
                if (sz == 0 || p + sz > d.length) break;
                int n = block(d, p, (int) sz, buf);
                out.write(buf, 0, n);
                p += (int) sz;
            }
            return out.toByteArray();
        }

        static byte[] frame(byte[] d) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int p = 4;
            int flg = d[p] & 0xff;
            int bd = d[p + 1] & 0xff;
            p += 2;
            if ((flg & 0x08) != 0) p += 8;
            if ((flg & 0x01) != 0) p += 4;
            p += 1; // HC
            boolean blockSum = (flg & 0x10) != 0;
            int maxBlock = 1 << (8 + 2 * ((bd >> 4) & 7));
            byte[] buf = new byte[Math.max(maxBlock, 4 << 20)];
            while (p + 4 <= d.length) {
                long sz = u32(d, p);
                p += 4;
                if (sz == 0) break;
                boolean raw = (sz & 0x80000000L) != 0;
                int len = (int) (sz & 0x7FFFFFFF);
                if (raw) out.write(d, p, len);
                else out.write(buf, 0, block(d, p, len, buf));
                p += len + (blockSum ? 4 : 0);
            }
            return out.toByteArray();
        }

        static int block(byte[] s, int sp, int slen, byte[] dst) throws IOException {
            int send = sp + slen, dp = 0;
            while (sp < send) {
                int token = s[sp++] & 0xff;
                int lit = token >>> 4;
                if (lit == 15) {
                    int b;
                    do {
                        b = s[sp++] & 0xff;
                        lit += b;
                    } while (b == 255);
                }
                if (dp + lit > dst.length) throw new IOException("lz4: переполнение");
                System.arraycopy(s, sp, dst, dp, lit);
                sp += lit;
                dp += lit;
                if (sp >= send) break;
                int off = (s[sp] & 0xff) | ((s[sp + 1] & 0xff) << 8);
                sp += 2;
                int ml = token & 15;
                if (ml == 15) {
                    int b;
                    do {
                        b = s[sp++] & 0xff;
                        ml += b;
                    } while (b == 255);
                }
                ml += 4;
                int from = dp - off;
                if (off == 0 || from < 0) throw new IOException("lz4: неверное смещение");
                if (dp + ml > dst.length) throw new IOException("lz4: переполнение");
                for (int i = 0; i < ml; i++) dst[dp++] = dst[from + i];
            }
            return dp;
        }
    }

    // ================================================================== ext2/3/4

    final class Ext4 {
        final long base;
        final int bs, inodeSize, ipg, descSize;
        final boolean is64;
        final long gdtOff;

        Ext4(long base) throws IOException {
            this.base = base;
            byte[] sb = read(base + 1024, 1024);
            bs = 1024 << u32(sb, 24);
            ipg = (int) u32(sb, 40);
            int rev = (int) u32(sb, 76);
            inodeSize = rev >= 1 ? u16(sb, 88) : 128;
            long incompat = u32(sb, 96);
            is64 = (incompat & 0x80) != 0;
            descSize = is64 && u16(sb, 254) >= 64 ? u16(sb, 254) : 32;
            long firstData = u32(sb, 20);
            gdtOff = base + (firstData + 1) * bs;
            String label = str(sb, 120, 16);
            format = "ext4" + (label.isEmpty() ? "" : " «" + label + "»") + ", блок " + bs;
        }

        byte[] inode(long n) throws IOException {
            long g = (n - 1) / ipg, idx = (n - 1) % ipg;
            byte[] gd = read(gdtOff + g * descSize, descSize);
            long table = u32(gd, 8);
            if (is64 && descSize >= 64) table |= u32(gd, 0x28) << 32;
            return read(base + table * bs + idx * inodeSize, Math.min(inodeSize, 256));
        }

        long size(byte[] in) {
            return u32(in, 4) | (u32(in, 108) << 32);
        }

        /** Список отрезков: {логический блок, физический блок (-1 = дыра), число блоков}. */
        List<long[]> extents(byte[] in) throws IOException {
            List<long[]> r = new ArrayList<>();
            long flags = u32(in, 32);
            byte[] ib = new byte[60];
            System.arraycopy(in, 40, ib, 0, 60);
            if ((flags & 0x80000) != 0) {
                walkExtents(ib, r);
            } else {
                long[] blocks = new long[15];
                for (int i = 0; i < 15; i++) blocks[i] = u32(ib, i * 4);
                long[] lb = {0};
                for (int i = 0; i < 12; i++) addBlock(r, lb, blocks[i]);
                indirect(r, lb, blocks[12], 1);
                indirect(r, lb, blocks[13], 2);
                indirect(r, lb, blocks[14], 3);
            }
            return r;
        }

        private void addBlock(List<long[]> r, long[] lb, long phys) {
            long p = phys == 0 ? -1 : phys;
            if (!r.isEmpty()) {
                long[] last = r.get(r.size() - 1);
                if (last[0] + last[2] == lb[0] && ((p < 0 && last[1] < 0) || (p >= 0 && last[1] >= 0 && last[1] + last[2] == p))) {
                    last[2]++;
                    lb[0]++;
                    return;
                }
            }
            r.add(new long[]{lb[0], p, 1});
            lb[0]++;
        }

        private void indirect(List<long[]> r, long[] lb, long blk, int depth) throws IOException {
            if (blk == 0) return; // дальше блоков нет (или разреженный хвост)
            byte[] b = read(base + blk * bs, bs);
            for (int i = 0; i < bs / 4; i++) {
                long v = u32(b, i * 4);
                if (depth == 1) addBlock(r, lb, v);
                else if (v == 0) {
                    long skip = 1;
                    for (int k = 1; k < depth; k++) skip *= bs / 4;
                    lb[0] += skip;
                } else indirect(r, lb, v, depth - 1);
            }
        }

        private void walkExtents(byte[] node, List<long[]> r) throws IOException {
            if (u16(node, 0) != 0xF30A) throw new IOException("ext4: повреждено дерево экстентов");
            int entries = u16(node, 2), depth = u16(node, 6);
            for (int i = 0; i < entries; i++) {
                int e = 12 + i * 12;
                if (depth == 0) {
                    long lblk = u32(node, e);
                    int len = u16(node, e + 4);
                    boolean uninit = len > 32768;
                    if (uninit) len -= 32768;
                    long start = ((long) u16(node, e + 6) << 32) | u32(node, e + 8);
                    r.add(new long[]{lblk, uninit ? -1 : start, len});
                } else {
                    long leaf = u32(node, e + 4) | ((long) u16(node, e + 8) << 32);
                    walkExtents(read(base + leaf * bs, bs), r);
                }
            }
        }

        InputStream stream(final byte[] in) throws IOException {
            final long size = size(in);
            long flags = u32(in, 32);
            if ((flags & 0x10000000) != 0 || ((u16(in, 0) & 0xF000) == 0xA000 && size < 60 && (flags & 0x80000) == 0)) {
                byte[] d = new byte[(int) Math.min(size, 60)];
                System.arraycopy(in, 40, d, 0, d.length);
                return new ByteArrayInputStream(d);
            }
            final List<long[]> ex = extents(in);
            return new InputStream() {
                long pos;

                @Override
                public int read() throws IOException {
                    byte[] b = new byte[1];
                    return read(b, 0, 1) < 0 ? -1 : b[0] & 0xff;
                }

                @Override
                public int read(byte[] b, int o, int l) throws IOException {
                    if (pos >= size) return -1;
                    long lblk = pos / bs;
                    int inBlk = (int) (pos % bs);
                    long[] run = null;
                    for (long[] e : ex) {
                        if (lblk >= e[0] && lblk < e[0] + e[2]) {
                            run = e;
                            break;
                        }
                    }
                    long runLeft = run != null ? (run[0] + run[2] - lblk) * bs - inBlk : bs - inBlk;
                    int n = (int) Math.min(Math.min(l, size - pos), runLeft);
                    if (run == null || run[1] < 0) java.util.Arrays.fill(b, o, o + n, (byte) 0);
                    else DiskImage.this.read(base + (run[1] + lblk - run[0]) * bs + inBlk, b, o, n);
                    pos += n;
                    return n;
                }
            };
        }

        Node node(final long ino, String name) throws IOException {
            final byte[] in = inode(ino);
            int mode = u16(in, 0);
            final int type = mode & 0xF000;
            Node n = new Node() {
                @Override
                protected List<Node> load() throws IOException {
                    return dir(in);
                }

                @Override
                public InputStream open() throws IOException {
                    return stream(in);
                }
            };
            n.name = name;
            n.dir = type == 0x4000;
            n.size = n.dir ? 0 : size(in);
            n.mtime = u32(in, 16) * 1000;
            String perm = String.format("%o", mode & 07777);
            if (type == 0xA000) {
                n.info = "→ " + new String(Utils.readAll(stream(in)), StandardCharsets.UTF_8) + "  " + perm;
            } else {
                n.info = perm + "  uid " + u16(in, 2) + "  inode " + ino;
            }
            return n;
        }

        List<Node> dir(byte[] in) throws IOException {
            byte[] d = Utils.readAll(stream(in));
            List<Node> r = new ArrayList<>();
            int p = 0;
            while (p + 8 <= d.length) {
                long ino = u32(d, p);
                int rec = u16(d, p + 4);
                int nl = d[p + 6] & 0xff;
                if (rec < 8) break;
                if (ino != 0 && nl > 0 && p + 8 + nl <= d.length) {
                    String name = new String(d, p + 8, nl, StandardCharsets.UTF_8);
                    if (!name.equals(".") && !name.equals("..")) {
                        try {
                            r.add(node(ino, name));
                        } catch (Exception ignored) {
                        }
                    }
                }
                p += rec;
            }
            return r;
        }

        Node rootNode() throws IOException {
            return node(2, "/");
        }
    }

    // ================================================================== FAT

    static boolean fatValid(byte[] b, int o) {
        int bps = u16(b, o + 11), spc = b[o + 13] & 0xff, nf = b[o + 16] & 0xff, res = u16(b, o + 14);
        boolean pow = bps == 512 || bps == 1024 || bps == 2048 || bps == 4096;
        boolean spcOk = spc > 0 && (spc & (spc - 1)) == 0;
        return pow && spcOk && res > 0 && (nf == 1 || nf == 2) && ((b[o] & 0xff) == 0xEB || (b[o] & 0xff) == 0xE9);
    }

    final class Fat {
        final long base;
        final int bps, spc, fatType;
        final long fatOff, rootOff, dataOff;
        final int rootEntries;
        final long rootCluster;

        Fat(long base) throws IOException {
            this.base = base;
            byte[] b = read(base, 512);
            bps = u16(b, 11);
            spc = b[13] & 0xff;
            int res = u16(b, 14), nf = b[16] & 0xff;
            rootEntries = u16(b, 17);
            long total = u16(b, 19) != 0 ? u16(b, 19) : u32(b, 32);
            long spf = u16(b, 22) != 0 ? u16(b, 22) : u32(b, 36);
            long rootSecs = (rootEntries * 32L + bps - 1) / bps;
            long dataSecs = total - (res + nf * spf + rootSecs);
            long clusters = dataSecs / spc;
            fatType = clusters < 4085 ? 12 : clusters < 65525 ? 16 : 32;
            fatOff = base + (long) res * bps;
            rootOff = fatOff + nf * spf * bps;
            dataOff = rootOff + rootSecs * bps;
            rootCluster = fatType == 32 ? u32(b, 44) : 0;
            String label = fatType == 32 ? str(b, 71, 11) : str(b, 43, 11);
            format = "FAT" + fatType + (label.isEmpty() || label.equals("NO NAME") ? "" : " «" + label + "»");
        }

        long next(long c) throws IOException {
            if (fatType == 32) return u32(read(fatOff + c * 4, 4), 0) & 0x0FFFFFFF;
            if (fatType == 16) return u16(read(fatOff + c * 2, 2), 0);
            byte[] b = read(fatOff + c * 3 / 2, 2);
            int v = u16(b, 0);
            return (c & 1) != 0 ? v >> 4 : v & 0xFFF;
        }

        boolean end(long c) {
            return c < 2 || (fatType == 12 ? c >= 0xFF8 : fatType == 16 ? c >= 0xFFF8 : c >= 0x0FFFFFF8);
        }

        long clusterOff(long c) {
            return dataOff + (c - 2) * spc * bps;
        }

        byte[] chain(long start, long max) throws IOException {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            int cs = spc * bps;
            long c = start;
            int guard = 0;
            while (!end(c) && o.size() < max && guard++ < 4_000_000) {
                o.write(read(clusterOff(c), cs), 0, cs);
                c = next(c);
            }
            return o.toByteArray();
        }

        InputStream file(final long start, final long size) {
            return new InputStream() {
                long c = start, pos;
                int inC;
                final int cs = spc * bps;

                @Override
                public int read() throws IOException {
                    byte[] b = new byte[1];
                    return read(b, 0, 1) < 0 ? -1 : b[0] & 0xff;
                }

                @Override
                public int read(byte[] b, int o, int l) throws IOException {
                    if (pos >= size || end(c)) return -1;
                    if (inC >= cs) {
                        c = next(c);
                        inC = 0;
                        if (end(c)) return -1;
                    }
                    int n = (int) Math.min(Math.min(l, cs - inC), size - pos);
                    DiskImage.this.read(clusterOff(c) + inC, b, o, n);
                    inC += n;
                    pos += n;
                    return n;
                }
            };
        }

        List<Node> parse(byte[] d) {
            List<Node> r = new ArrayList<>();
            StringBuilder lfn = new StringBuilder();
            for (int p = 0; p + 32 <= d.length; p += 32) {
                int first = d[p] & 0xff;
                if (first == 0) break;
                int attr = d[p + 11] & 0xff;
                if (first == 0xE5) {
                    lfn.setLength(0);
                    continue;
                }
                if (attr == 0x0F) {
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
                if ((attr & 0x08) != 0) {
                    lfn.setLength(0);
                    continue;
                }
                String name;
                if (lfn.length() > 0) {
                    name = lfn.toString();
                } else {
                    String b = new String(d, p, 8, StandardCharsets.ISO_8859_1).trim();
                    String e = new String(d, p + 8, 3, StandardCharsets.ISO_8859_1).trim();
                    if ((d[p + 12] & 0x08) != 0) b = b.toLowerCase();
                    if ((d[p + 12] & 0x10) != 0) e = e.toLowerCase();
                    name = e.isEmpty() ? b : b + "." + e;
                }
                lfn.setLength(0);
                if (name.equals(".") || name.equals("..")) continue;
                final long cl = u16(d, p + 26) | ((long) u16(d, p + 20) << 16);
                final long fsize = u32(d, p + 28);
                final boolean isDir = (attr & 0x10) != 0;
                Node n = new Node() {
                    @Override
                    protected List<Node> load() throws IOException {
                        return parse(chain(cl, 64L << 20));
                    }

                    @Override
                    public InputStream open() {
                        return file(cl, fsize);
                    }
                };
                n.name = name;
                n.dir = isDir;
                n.size = isDir ? 0 : fsize;
                int date = u16(d, p + 24), time = u16(d, p + 22);
                java.util.Calendar cal = java.util.Calendar.getInstance();
                cal.set(1980 + (date >> 9), ((date >> 5) & 15) - 1, date & 31, time >> 11, (time >> 5) & 63, (time & 31) * 2);
                n.mtime = cal.getTimeInMillis();
                r.add(n);
            }
            return r;
        }

        Node rootNode() {
            Node n = new Node() {
                @Override
                protected List<Node> load() throws IOException {
                    if (fatType == 32) return parse(chain(rootCluster, 64L << 20));
                    return parse(read(rootOff, rootEntries * 32));
                }
            };
            n.name = "/";
            n.dir = true;
            return n;
        }
    }

    // ================================================================== ISO9660

    final class Iso {
        final int bs;
        final byte[] rootRec;

        Iso() throws IOException {
            byte[] pvd = read(0x8000, 2048);
            bs = u16(pvd, 128);
            rootRec = new byte[34];
            System.arraycopy(pvd, 156, rootRec, 0, 34);
            format = "ISO9660 «" + str(pvd, 40, 32) + "»";
        }

        Node fromRecord(byte[] d, int p) {
            final long lba = u32(d, p + 2);
            final long extLen = u32(d, p + 10);
            boolean isDir = (d[p + 25] & 2) != 0;
            int nl = d[p + 32] & 0xff;
            String name = new String(d, p + 33, nl, StandardCharsets.ISO_8859_1);
            int semi = name.indexOf(';');
            if (semi >= 0) name = name.substring(0, semi);
            if (name.endsWith(".")) name = name.substring(0, name.length() - 1);
            Node n = new Node() {
                @Override
                protected List<Node> load() throws IOException {
                    byte[] b = read(lba * bs, (int) Math.min(extLen, 16 << 20));
                    List<Node> r = new ArrayList<>();
                    int q = 0;
                    while (q < b.length) {
                        int len = b[q] & 0xff;
                        if (len == 0) {
                            q = (q / bs + 1) * bs;
                            continue;
                        }
                        int fnl = b[q + 32] & 0xff;
                        boolean self = fnl == 1 && (b[q + 33] == 0 || b[q + 33] == 1);
                        if (!self) r.add(fromRecord(b, q));
                        q += len;
                    }
                    return r;
                }

                @Override
                public InputStream open() {
                    return new SliceStream(lba * bs, extLen);
                }
            };
            n.name = name;
            n.dir = isDir;
            n.size = isDir ? 0 : extLen;
            java.util.Calendar cal = java.util.Calendar.getInstance();
            cal.set(1900 + (d[p + 18] & 0xff), (d[p + 19] & 0xff) - 1, d[p + 20] & 0xff, d[p + 21] & 0xff, d[p + 22] & 0xff, d[p + 23] & 0xff);
            n.mtime = cal.getTimeInMillis();
            return n;
        }

        Node rootNode() {
            Node n = fromRecord(rootRec, 0);
            n.name = "/";
            return n;
        }
    }

    // ================================================================== извлечение

    public static int extract(Node n, File dest) throws IOException {
        if (!n.dir) {
            dest.getParentFile().mkdirs();
            try (InputStream in = n.open(); OutputStream o = new FileOutputStream(dest)) {
                Utils.copy(in, o);
            }
            return 1;
        }
        dest.mkdirs();
        int c = 0;
        for (Node k : n.children()) {
            String safe = k.name.replace("/", "_");
            if (safe.equals("..") || safe.equals(".")) continue;
            c += extract(k, new File(dest, safe));
        }
        return c;
    }
}
