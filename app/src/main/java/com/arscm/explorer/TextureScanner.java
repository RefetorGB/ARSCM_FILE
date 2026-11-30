package com.arscm.explorer;

import java.util.ArrayList;
import java.util.List;

/**
 * Поиск встроенных изображений (PNG / JPEG / WEBP) внутри любого бинарного файла.
 * Используется для нестандартных контейнеров вроде textures.arsc / files.arsc из игр.
 */
public final class TextureScanner {

    public static final class Hit {
        public final String kind;
        public final int offset;
        public final int length;
        public int width = -1;
        public int height = -1;

        Hit(String kind, int offset, int length) {
            this.kind = kind;
            this.offset = offset;
            this.length = length;
        }

        public String ext() {
            return kind.equals("JPEG") ? ".jpg" : "." + kind.toLowerCase();
        }
    }

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

    public static List<Hit> scan(byte[] d, int max) {
        List<Hit> r = new ArrayList<>();
        int n = d.length;
        int i = 0;
        while (i < n - 12 && r.size() < max) {
            int b0 = d[i] & 0xff;
            if (b0 == 0x89 && match(d, i, PNG)) {
                int end = pngEnd(d, i);
                if (end > 0) {
                    r.add(new Hit("PNG", i, end - i));
                    i = end;
                    continue;
                }
            } else if (b0 == 0xFF && (d[i + 1] & 0xff) == 0xD8 && (d[i + 2] & 0xff) == 0xFF) {
                int end = jpegEnd(d, i);
                if (end > 0 && end - i > 128) {
                    r.add(new Hit("JPEG", i, end - i));
                    i = end;
                    continue;
                }
            } else if (b0 == 'R' && d[i + 1] == 'I' && d[i + 2] == 'F' && d[i + 3] == 'F'
                    && d[i + 8] == 'W' && d[i + 9] == 'E' && d[i + 10] == 'B' && d[i + 11] == 'P') {
                long len = (le32(d, i + 4) & 0xffffffffL) + 8;
                if (len > 12 && i + len <= n) {
                    r.add(new Hit("WEBP", i, (int) len));
                    i += (int) len;
                    continue;
                }
            }
            i++;
        }
        return r;
    }

    private static boolean match(byte[] d, int p, byte[] sig) {
        if (p + sig.length > d.length) return false;
        for (int k = 0; k < sig.length; k++) if (d[p + k] != sig[k]) return false;
        return true;
    }

    private static int pngEnd(byte[] d, int start) {
        int n = d.length;
        int p = start + 8;
        while (p + 12 <= n) {
            int len = be32(d, p);
            if (len < 0 || (long) p + 12 + len > n) return -1;
            boolean iend = d[p + 4] == 'I' && d[p + 5] == 'E' && d[p + 6] == 'N' && d[p + 7] == 'D';
            p += 12 + len;
            if (iend) return p;
        }
        return -1;
    }

    private static int jpegEnd(byte[] d, int start) {
        int n = d.length;
        int p = start + 2;
        while (p + 4 <= n) {
            if ((d[p] & 0xff) != 0xFF) return -1;
            int m = d[p + 1] & 0xff;
            if (m == 0xFF) { p++; continue; }
            if (m == 0xD9) return p + 2;
            if (m == 0xD8) return -1;
            if (m == 0x01 || (m >= 0xD0 && m <= 0xD7)) { p += 2; continue; }
            int len = ((d[p + 2] & 0xff) << 8) | (d[p + 3] & 0xff);
            if (len < 2) return -1;
            p += 2 + len;
            if (m == 0xDA) {
                while (p + 1 < n) {
                    if ((d[p] & 0xff) == 0xFF) {
                        int m2 = d[p + 1] & 0xff;
                        if (m2 == 0x00 || (m2 >= 0xD0 && m2 <= 0xD7)) { p += 2; continue; }
                        if (m2 == 0xFF) { p++; continue; }
                        break;
                    }
                    p++;
                }
            }
        }
        return -1;
    }

    private static int be32(byte[] d, int p) {
        return ((d[p] & 0xff) << 24) | ((d[p + 1] & 0xff) << 16) | ((d[p + 2] & 0xff) << 8) | (d[p + 3] & 0xff);
    }

    private static int le32(byte[] d, int p) {
        return (d[p] & 0xff) | ((d[p + 1] & 0xff) << 8) | ((d[p + 2] & 0xff) << 16) | ((d[p + 3] & 0xff) << 24);
    }
}
