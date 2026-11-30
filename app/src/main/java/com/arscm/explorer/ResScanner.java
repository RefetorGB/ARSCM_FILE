package com.arscm.explorer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Поиск встроенных ресурсов в любом бинарном файле (Unity .resource/.resS/.assets, игровые .pak, .arsc и т.п.):
 * изображения (PNG/JPEG/WEBP/KTX/ASTC/DDS), звук (OGG/WAV/MP3/FSB5),
 * 3D-модели (glTF-GLB, FBX), контейнеры (UnityFS).
 * Работает с ByteBuffer — можно передать MappedByteBuffer для больших файлов.
 */
public final class ResScanner {

    public static final int IMAGE = 0, AUDIO = 1, MODEL = 2, OTHER = 3;

    public static final class Hit {
        public final String kind;
        public final String ext;
        public final int category;
        public final int offset;
        public final int length;
        public int width = -1, height = -1;
        public String info = "";

        Hit(String kind, String ext, int category, int offset, int length) {
            this.kind = kind;
            this.ext = ext;
            this.category = category;
            this.offset = offset;
            this.length = length;
        }

        /** Можно ли показать стандартными средствами Android. */
        public boolean viewable() {
            return kind.equals("PNG") || kind.equals("JPEG") || kind.equals("WEBP");
        }
    }

    public interface Progress {
        void on(int percent);
    }

    private ResScanner() {
    }

    public static List<Hit> scan(ByteBuffer src, int max, Progress progress) {
        ByteBuffer b = src.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int n = b.limit();
        List<Hit> r = new ArrayList<>();
        int step = Math.max(1, n / 100);
        int nextReport = step;
        int i = 0;
        while (i < n - 16 && r.size() < max) {
            if (progress != null && i >= nextReport) {
                progress.on((int) (100L * i / n));
                nextReport = i + step;
            }
            if (Thread.currentThread().isInterrupted()) break;
            int c = b.get(i) & 0xff;
            Hit h = null;
            try {
                switch (c) {
                    case 0x89: h = png(b, i, n); break;
                    case 0xFF: h = jpeg(b, i, n); break;
                    case 'R': h = riff(b, i, n); break;
                    case 'O': h = ogg(b, i, n); break;
                    case 'F': h = fsb5(b, i, n); break;
                    case 'g': h = glb(b, i, n); break;
                    case 'K': h = fbx(b, i, n); break;
                    case 0xAB: h = ktx(b, i, n); break;
                    case 0x13: h = astc(b, i, n); break;
                    case 'U': h = unityfs(b, i, n); break;
                    case 'D': h = dds(b, i, n); break;
                    case 'I': h = id3(b, i, n); break;
                    default: break;
                }
            } catch (RuntimeException ignored) {
                h = null;
            }
            if (h != null && h.length > 0 && (long) h.offset + h.length <= n) {
                r.add(h);
                i = h.offset + h.length;
            } else {
                i++;
            }
        }
        if (progress != null) progress.on(100);
        return r;
    }

    // ------------------------------------------------------------ helpers

    private static boolean ascii(ByteBuffer b, int p, String s) {
        if (p + s.length() > b.limit()) return false;
        for (int k = 0; k < s.length(); k++) if ((b.get(p + k) & 0xff) != s.charAt(k)) return false;
        return true;
    }

    private static int be32(ByteBuffer b, int p) {
        return ((b.get(p) & 0xff) << 24) | ((b.get(p + 1) & 0xff) << 16) | ((b.get(p + 2) & 0xff) << 8) | (b.get(p + 3) & 0xff);
    }

    private static int u8(ByteBuffer b, int p) {
        return b.get(p) & 0xff;
    }

    private static long le32(ByteBuffer b, int p) {
        return b.getInt(p) & 0xffffffffL;
    }

    // ------------------------------------------------------------ images

    private static Hit png(ByteBuffer b, int s, int n) {
        if (!(u8(b, s + 1) == 'P' && u8(b, s + 2) == 'N' && u8(b, s + 3) == 'G'
                && u8(b, s + 4) == 0x0D && u8(b, s + 5) == 0x0A && u8(b, s + 6) == 0x1A && u8(b, s + 7) == 0x0A)) return null;
        int p = s + 8;
        while (p + 12 <= n) {
            int len = be32(b, p);
            if (len < 0 || (long) p + 12 + len > n) return null;
            boolean iend = ascii(b, p + 4, "IEND");
            p += 12 + len;
            if (iend) {
                Hit h = new Hit("PNG", ".png", IMAGE, s, p - s);
                if (ascii(b, s + 12, "IHDR")) {
                    h.width = be32(b, s + 16);
                    h.height = be32(b, s + 20);
                }
                return h;
            }
        }
        return null;
    }

    private static Hit jpeg(ByteBuffer b, int s, int n) {
        if (u8(b, s + 1) != 0xD8 || u8(b, s + 2) != 0xFF) return null;
        int p = s + 2;
        int w = -1, h = -1;
        while (p + 4 <= n) {
            if (u8(b, p) != 0xFF) return null;
            int m = u8(b, p + 1);
            if (m == 0xFF) { p++; continue; }
            if (m == 0xD9) {
                if (p + 2 - s < 128) return null;
                Hit hit = new Hit("JPEG", ".jpg", IMAGE, s, p + 2 - s);
                hit.width = w;
                hit.height = h;
                return hit;
            }
            if (m == 0xD8) return null;
            if (m == 0x01 || (m >= 0xD0 && m <= 0xD7)) { p += 2; continue; }
            int len = ((u8(b, p + 2)) << 8) | u8(b, p + 3);
            if (len < 2) return null;
            if ((m == 0xC0 || m == 0xC1 || m == 0xC2) && p + 9 <= n) {
                h = (u8(b, p + 5) << 8) | u8(b, p + 6);
                w = (u8(b, p + 7) << 8) | u8(b, p + 8);
            }
            p += 2 + len;
            if (m == 0xDA) {
                while (p + 1 < n) {
                    if (u8(b, p) == 0xFF) {
                        int m2 = u8(b, p + 1);
                        if (m2 == 0x00 || (m2 >= 0xD0 && m2 <= 0xD7)) { p += 2; continue; }
                        if (m2 == 0xFF) { p++; continue; }
                        break;
                    }
                    p++;
                }
            }
        }
        return null;
    }

    private static Hit riff(ByteBuffer b, int s, int n) {
        if (!ascii(b, s, "RIFF")) return null;
        long len = le32(b, s + 4) + 8;
        if (len < 16 || s + len > n) return null;
        if (ascii(b, s + 8, "WEBP")) return new Hit("WEBP", ".webp", IMAGE, s, (int) len);
        if (ascii(b, s + 8, "WAVE")) {
            Hit h = new Hit("WAV", ".wav", AUDIO, s, (int) len);
            if (ascii(b, s + 12, "fmt ")) {
                h.info = (b.getShort(s + 22) & 0xffff) + " кан. • " + b.getInt(s + 24) + " Гц";
            }
            return h;
        }
        return null;
    }

    private static Hit ktx(ByteBuffer b, int s, int n) {
        // «KTX 11»\r\n\x1A\n
        if (!(u8(b, s + 1) == 'K' && u8(b, s + 2) == 'T' && u8(b, s + 3) == 'X' && u8(b, s + 4) == ' '
                && u8(b, s + 5) == '1' && u8(b, s + 6) == '1' && u8(b, s + 7) == 0xBB)) return null;
        if (b.getInt(s + 12) != 0x04030201) return null; // только little-endian
        int w = b.getInt(s + 36), h = b.getInt(s + 40);
        int faces = Math.max(1, b.getInt(s + 52));
        int mips = Math.max(1, b.getInt(s + 56));
        int kv = b.getInt(s + 60);
        long p = s + 64L + kv;
        for (int m = 0; m < mips; m++) {
            if (p + 4 > n) return null;
            long sz = le32(b, (int) p);
            long faceSz = (sz + 3) & ~3L;
            p += 4 + faceSz * (faces == 6 ? 6 : 1);
        }
        if (p > n) return null;
        Hit hit = new Hit("KTX", ".ktx", IMAGE, s, (int) (p - s));
        hit.width = w;
        hit.height = h;
        hit.info = String.format("glFormat 0x%04x", b.getInt(s + 28));
        return hit;
    }

    private static Hit astc(ByteBuffer b, int s, int n) {
        if (!(u8(b, s + 1) == 0xAB && u8(b, s + 2) == 0xA1 && u8(b, s + 3) == 0x5C)) return null;
        int bx = u8(b, s + 4), by = u8(b, s + 5), bz = u8(b, s + 6);
        if (bx < 4 || bx > 12 || by < 4 || by > 12 || bz < 1) return null;
        int x = u8(b, s + 7) | (u8(b, s + 8) << 8) | (u8(b, s + 9) << 16);
        int y = u8(b, s + 10) | (u8(b, s + 11) << 8) | (u8(b, s + 12) << 16);
        int z = u8(b, s + 13) | (u8(b, s + 14) << 8) | (u8(b, s + 15) << 16);
        if (x <= 0 || y <= 0 || z <= 0) return null;
        long len = 16L + (long) ((x + bx - 1) / bx) * ((y + by - 1) / by) * ((z + bz - 1) / bz) * 16;
        if (s + len > n) return null;
        Hit h = new Hit("ASTC", ".astc", IMAGE, s, (int) len);
        h.width = x;
        h.height = y;
        h.info = "блок " + bx + "×" + by;
        return h;
    }

    private static Hit dds(ByteBuffer b, int s, int n) {
        if (!ascii(b, s, "DDS ") || b.getInt(s + 4) != 124) return null;
        int h = b.getInt(s + 12), w = b.getInt(s + 16);
        int mips = Math.max(1, b.getInt(s + 28));
        if (w <= 0 || h <= 0 || w > 16384 || h > 16384) return null;
        int pfFlags = b.getInt(s + 80);
        String four = "";
        for (int k = 0; k < 4; k++) four += (char) u8(b, s + 84 + k);
        int block = 0, bpp = 0;
        if ((pfFlags & 0x4) != 0) {
            if (four.equals("DXT1")) block = 8;
            else if (four.equals("DXT3") || four.equals("DXT5")) block = 16;
            else return null;
        } else {
            bpp = b.getInt(s + 88);
            if (bpp <= 0 || bpp > 32) return null;
        }
        long len = 128;
        int mw = w, mh = h;
        for (int m = 0; m < mips; m++) {
            len += block > 0 ? (long) Math.max(1, (mw + 3) / 4) * Math.max(1, (mh + 3) / 4) * block
                    : (long) mw * mh * bpp / 8;
            mw = Math.max(1, mw / 2);
            mh = Math.max(1, mh / 2);
        }
        if (s + len > n) return null;
        Hit hit = new Hit("DDS", ".dds", IMAGE, s, (int) len);
        hit.width = w;
        hit.height = h;
        hit.info = block > 0 ? four : bpp + " бит";
        return hit;
    }

    // ------------------------------------------------------------ audio

    private static Hit ogg(ByteBuffer b, int s, int n) {
        if (!ascii(b, s, "OggS") || u8(b, s + 4) != 0 || (u8(b, s + 5) & 0x02) == 0) return null;
        int serial = b.getInt(s + 14);
        int p = s;
        int end = -1;
        while (p + 27 <= n && ascii(b, p, "OggS")) {
            int segs = u8(b, p + 26);
            if (p + 27 + segs > n) break;
            int body = 0;
            for (int k = 0; k < segs; k++) body += u8(b, p + 27 + k);
            int type = u8(b, p + 5);
            int ps = b.getInt(p + 14);
            p += 27 + segs + body;
            if (p > n) break;
            end = p;
            if ((type & 0x04) != 0 && ps == serial) break;
        }
        if (end <= s) return null;
        Hit h = new Hit("OGG", ".ogg", AUDIO, s, end - s);
        int firstBody = s + 27 + u8(b, s + 26);
        if (ascii(b, firstBody + 1, "vorbis")) {
            h.info = "Vorbis • " + u8(b, firstBody + 11) + " кан. • " + b.getInt(firstBody + 12) + " Гц";
        } else if (ascii(b, firstBody, "OpusHead")) {
            h.info = "Opus";
        }
        return h;
    }

    private static Hit fsb5(ByteBuffer b, int s, int n) {
        if (!ascii(b, s, "FSB5")) return null;
        int ver = b.getInt(s + 4);
        if (ver != 0 && ver != 1) return null;
        int num = b.getInt(s + 8);
        long shs = le32(b, s + 12), nts = le32(b, s + 16), ds = le32(b, s + 20);
        int mode = b.getInt(s + 24);
        if (num <= 0 || num > 100000) return null;
        long len = (ver == 0 ? 64 : 60) + shs + nts + ds;
        if (s + len > n) return null;
        Hit h = new Hit("FSB5", ".fsb", AUDIO, s, (int) len);
        h.info = num + " звук. • " + FsbParser.codecName(mode);
        return h;
    }

    private static final int[][] MP3_BITRATE = {
            {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0},   // MPEG1 L3
            {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0}};       // MPEG2/2.5 L3
    private static final int[][] MP3_RATE = {{44100, 48000, 32000}, {22050, 24000, 16000}, {11025, 12000, 8000}};

    /** MP3 с тегом ID3v2: проходим по MPEG-кадрам до конца потока. */
    private static Hit id3(ByteBuffer b, int s, int n) {
        if (!ascii(b, s, "ID3")) return null;
        int major = u8(b, s + 3);
        if (major < 2 || major > 4) return null;
        int size = (u8(b, s + 6) & 0x7f) << 21 | (u8(b, s + 7) & 0x7f) << 14 | (u8(b, s + 8) & 0x7f) << 7 | (u8(b, s + 9) & 0x7f);
        int p = s + 10 + size;
        int frames = 0;
        while (p + 4 <= n) {
            int h = be32(b, p);
            if ((h & 0xFFE00000) != 0xFFE00000) break;
            int ver = (h >> 19) & 3;      // 3=MPEG1, 2=MPEG2, 0=MPEG2.5
            int layer = (h >> 17) & 3;    // 1=Layer III
            int brIdx = (h >> 12) & 0xF;
            int srIdx = (h >> 10) & 3;
            int pad = (h >> 9) & 1;
            if (ver == 1 || layer != 1 || brIdx == 0 || brIdx == 15 || srIdx == 3) break;
            int br = MP3_BITRATE[ver == 3 ? 0 : 1][brIdx] * 1000;
            int sr = MP3_RATE[ver == 3 ? 0 : ver == 2 ? 1 : 2][srIdx];
            int flen = (ver == 3 ? 144 : 72) * br / sr + pad;
            if (flen < 4) break;
            p += flen;
            frames++;
        }
        if (frames < 2 || p > n) return null;
        Hit hit = new Hit("MP3", ".mp3", AUDIO, s, p - s);
        hit.info = frames + " кадров";
        return hit;
    }

    // ------------------------------------------------------------ models / containers

    private static Hit glb(ByteBuffer b, int s, int n) {
        if (!ascii(b, s, "glTF") || b.getInt(s + 4) != 2) return null;
        long len = le32(b, s + 8);
        if (len < 28 || s + len > n || b.getInt(s + 16) != 0x4E4F534A) return null; // JSON
        return new Hit("GLB", ".glb", MODEL, s, (int) len);
    }

    private static Hit fbx(ByteBuffer b, int s, int n) {
        if (!ascii(b, s, "Kaydara FBX Binary  ")) return null;
        int ver = b.getInt(s + 23);
        boolean wide = ver >= 7500;
        int p = s + 27;
        while (p + 13 <= n) {
            long end = wide ? b.getLong(p) : le32(b, p);
            if (end == 0) {
                p += wide ? 25 : 13;
                break;
            }
            // смещения в FBX абсолютные относительно начала файла FBX
            long absEnd = s + end;
            if (absEnd <= p || absEnd > n) return null;
            p = (int) absEnd;
        }
        // футер FBX заканчивается 16-байтной подписью F8 5A 8C 6A DE F5 D9 7E EC E9 0C E3 75 8F 29 0B
        int foot = p;
        int lim = Math.min(n - 16, p + 320);
        for (int q = p; q <= lim; q++) {
            if (u8(b, q) == 0xF8 && u8(b, q + 1) == 0x5A && u8(b, q + 2) == 0x8C && u8(b, q + 3) == 0x6A
                    && u8(b, q + 12) == 0x75 && u8(b, q + 13) == 0x8F && u8(b, q + 14) == 0x29 && u8(b, q + 15) == 0x0B) {
                foot = q + 16;
                break;
            }
        }
        Hit h = new Hit("FBX", ".fbx", MODEL, s, foot - s);
        h.info = "версия " + ver;
        return h;
    }

    private static Hit unityfs(ByteBuffer b, int s, int n) {
        if (!ascii(b, s, "UnityFS\0")) return null;
        int p = s + 8 + 4; // + format version (BE)
        for (int k = 0; k < 2; k++) { // unity version, revision (C-строки)
            while (p < n && b.get(p) != 0) p++;
            p++;
        }
        if (p + 8 > n) return null;
        long size = ((long) be32(b, p) << 32) | (be32(b, p + 4) & 0xffffffffL);
        if (size < 32 || s + size > n) return null;
        Hit h = new Hit("UnityFS", ".bundle", OTHER, s, (int) size);
        h.info = "AssetBundle — откройте в AssetStudio";
        return h;
    }
}
