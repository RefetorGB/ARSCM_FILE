package com.arscm.explorer;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Пересборка FMOD FSB5 Vorbis в обычный Ogg Vorbis.
 * В FSB хранятся только аудиопакеты (u16 длина + пакет), без заголовков:
 * identification и comment собираем сами, setup берём из таблицы по CRC32.
 */
public final class FsbVorbis {

    private FsbVorbis() {
    }

    private static final int BLOCK0 = 256, BLOCK1 = 2048; // FMOD всегда 2^8 / 2^11

    public static byte[] toOgg(byte[] raw, byte[] setup, int channels, int rate, long totalSamples) {
        byte[] id = identHeader(channels, rate);
        byte[] comment = commentHeader();
        boolean[] modes = modeBlockFlags(setup);
        int modeBits = ilog(modes.length - 1);

        OggWriter w = new OggWriter(0x41525343); // "ARSC"
        w.add(id, 0);
        w.flush(false);
        w.add(comment, 0);
        w.add(setup, 0);
        w.flush(false);

        // аудиопакеты
        List<byte[]> packets = new ArrayList<>();
        int p = 0;
        while (p + 2 <= raw.length) {
            int len = (raw[p] & 0xff) | ((raw[p + 1] & 0xff) << 8);
            p += 2;
            if (len == 0 || len == 0xFFFF || p + len > raw.length) break;
            byte[] pk = new byte[len];
            System.arraycopy(raw, p, pk, 0, len);
            packets.add(pk);
            p += len;
        }
        if (packets.isEmpty()) throw new IllegalStateException("В звуке нет пакетов Vorbis");

        long granule = 0;
        int prev = -1;
        for (int i = 0; i < packets.size(); i++) {
            byte[] pk = packets.get(i);
            int cur = BLOCK0;
            if (pk.length > 0 && (pk[0] & 1) == 0) {
                int mode = modeBits == 0 ? 0 : ((pk[0] & 0xff) >>> 1) & ((1 << modeBits) - 1);
                if (mode < modes.length && modes[mode]) cur = BLOCK1;
            }
            if (prev >= 0) granule += prev / 4 + cur / 4;
            prev = cur;
            boolean last = i == packets.size() - 1;
            long g = granule;
            if (last && totalSamples > 0 && totalSamples < g) g = totalSamples; // обрезка хвоста
            w.add(pk, g);
            if (last) w.flush(true);
            else if (w.pending() >= 4096) w.flush(false);
        }
        return w.out.toByteArray();
    }

    private static byte[] identHeader(int ch, int rate) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(1);
        o.write("vorbis".getBytes(StandardCharsets.US_ASCII), 0, 6);
        le32(o, 0);
        o.write(ch);
        le32(o, rate);
        le32(o, 0);
        le32(o, 0);
        le32(o, 0);
        o.write((11 << 4) | 8);
        o.write(1);
        return o.toByteArray();
    }

    private static byte[] commentHeader() {
        byte[] vendor = "ARSCM FSB5 rebuild".getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(3);
        o.write("vorbis".getBytes(StandardCharsets.US_ASCII), 0, 6);
        le32(o, vendor.length);
        o.write(vendor, 0, vendor.length);
        le32(o, 0);
        o.write(1);
        return o.toByteArray();
    }

    /**
     * Флаги длинного блока для каждого mode. Режимы лежат в самом конце setup-заголовка,
     * поэтому читаем биты с конца (тот же приём, что в ffmpeg vorbis_parser).
     */
    static boolean[] modeBlockFlags(byte[] setup) {
        int n = setup.length;
        byte[] rev = new byte[n];
        for (int i = 0; i < n; i++) rev[i] = setup[n - 1 - i];
        BitsBE g = new BitsBE(rev);
        int framing = -1;
        while (g.left() > 97) {
            if (g.bit() == 1) {
                framing = g.pos;
                break;
            }
        }
        if (framing < 0) return new boolean[]{false, true};
        int modeCount = 0, lastValid = 0;
        while (g.left() >= 97) {
            if (g.bits(8) > 63 || g.bits(16) != 0 || g.bits(16) != 0) break;
            g.bits(1);
            modeCount++;
            if (modeCount > 64) break;
            int save = g.pos;
            if (g.bits(6) + 1 == modeCount) lastValid = modeCount;
            g.pos = save;
        }
        if (lastValid == 0) return new boolean[]{false, true};
        boolean[] flags = new boolean[lastValid];
        g.pos = framing;
        for (int i = lastValid - 1; i >= 0; i--) {
            g.bits(40);
            flags[i] = g.bit() == 1;
        }
        return flags;
    }

    static int ilog(int v) {
        int r = 0;
        while (v > 0) {
            r++;
            v >>>= 1;
        }
        return r;
    }

    private static void le32(ByteArrayOutputStream o, int v) {
        o.write(v);
        o.write(v >>> 8);
        o.write(v >>> 16);
        o.write(v >>> 24);
    }

    private static final class BitsBE {
        final byte[] b;
        int pos;

        BitsBE(byte[] b) {
            this.b = b;
        }

        int left() {
            return b.length * 8 - pos;
        }

        int bit() {
            if (pos >= b.length * 8) return 0;
            int v = (b[pos >>> 3] >>> (7 - (pos & 7))) & 1;
            pos++;
            return v;
        }

        int bits(int n) {
            int v = 0;
            for (int i = 0; i < n; i++) v = (v << 1) | bit();
            return v;
        }
    }

    // ------------------------------------------------------------------ Ogg

    private static final int[] CRC = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            int r = i << 24;
            for (int k = 0; k < 8; k++) r = (r & 0x80000000) != 0 ? (r << 1) ^ 0x04c11db7 : r << 1;
            CRC[i] = r;
        }
    }

    static final class OggWriter {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final int serial;
        int seq;
        boolean started;
        long granule = -1;
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        final ByteArrayOutputStream lacing = new ByteArrayOutputStream();

        OggWriter(int serial) {
            this.serial = serial;
        }

        int pending() {
            return body.size();
        }

        void add(byte[] pk, long g) {
            int segs = pk.length / 255 + 1;
            if (lacing.size() + segs > 255) flush(false);
            int left = pk.length;
            while (left >= 255) {
                lacing.write(255);
                left -= 255;
            }
            lacing.write(left);
            body.write(pk, 0, pk.length);
            granule = g;
        }

        void flush(boolean eos) {
            if (lacing.size() == 0 && !eos) return;
            byte[] lace = lacing.toByteArray();
            byte[] data = body.toByteArray();
            byte[] h = new byte[27 + lace.length];
            h[0] = 'O';
            h[1] = 'g';
            h[2] = 'g';
            h[3] = 'S';
            h[5] = (byte) ((started ? 0 : 2) | (eos ? 4 : 0));
            long g = granule < 0 ? 0 : granule;
            for (int i = 0; i < 8; i++) h[6 + i] = (byte) (g >>> (8 * i));
            for (int i = 0; i < 4; i++) h[14 + i] = (byte) (serial >>> (8 * i));
            for (int i = 0; i < 4; i++) h[18 + i] = (byte) (seq >>> (8 * i));
            h[26] = (byte) lace.length;
            System.arraycopy(lace, 0, h, 27, lace.length);
            int crc = 0;
            for (byte x : h) crc = (crc << 8) ^ CRC[((crc >>> 24) ^ x) & 0xff];
            for (byte x : data) crc = (crc << 8) ^ CRC[((crc >>> 24) ^ x) & 0xff];
            for (int i = 0; i < 4; i++) h[22 + i] = (byte) (crc >>> (8 * i));
            out.write(h, 0, h.length);
            out.write(data, 0, data.length);
            started = true;
            seq++;
            lacing.reset();
            body.reset();
        }
    }
}
