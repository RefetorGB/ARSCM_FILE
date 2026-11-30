package com.arscm.explorer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Звуковые банки FMOD FSB5 (часто лежат в Unity resources.resource / *.resource).
 * PCM → WAV, MPEG → MP3, Vorbis → Ogg (нужны таблицы setup-заголовков, см. VorbisHeaders).
 */
public final class FsbParser {

    public static final int PCM8 = 1, PCM16 = 2, MPEG = 11, VORBIS = 15;

    public static final class Sample {
        public String name;
        public int frequency = 44100;
        public int channels = 1;
        public long samples;
        public int dataOffset;
        public int dataLength;
        /** CRC32 внешнего setup-заголовка Vorbis (чанк VORBISDATA), -1 если нет. */
        public long vorbisCrc = -1;

        public double seconds() {
            return frequency > 0 ? (double) samples / frequency : 0;
        }
    }

    public static final class Bank {
        public int version;
        public int codec;
        public int dataStart;
        public final List<Sample> samples = new ArrayList<>();

        public boolean playable() {
            return codec == PCM8 || codec == PCM16 || codec == MPEG || (codec == VORBIS && VorbisHeaders.ready());
        }

        public String ext() {
            return codec == MPEG ? ".mp3" : (codec == PCM8 || codec == PCM16) ? ".wav"
                    : codec == VORBIS ? (VorbisHeaders.ready() ? ".ogg" : ".vorbis") : ".raw";
        }
    }

    private static final int[] FREQ = {0, 8000, 11000, 11025, 16000, 22050, 24000, 32000, 44100, 48000};

    private FsbParser() {
    }

    public static String codecName(int c) {
        switch (c) {
            case 1: return "PCM8";
            case 2: return "PCM16";
            case 3: return "PCM24";
            case 4: return "PCM32";
            case 5: return "PCM float";
            case 6: return "GC ADPCM";
            case 7: return "IMA ADPCM";
            case 8: return "VAG";
            case 9: return "HEVAG";
            case 10: return "XMA";
            case 11: return "MPEG";
            case 12: return "CELT";
            case 13: return "ATRAC9";
            case 14: return "XWMA";
            case 15: return "Vorbis";
            case 16: return "FADPCM";
            case 17: return "Opus";
            default: return "кодек " + c;
        }
    }

    public static Bank parse(byte[] d) {
        ByteBuffer b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN);
        if (d.length < 64 || d[0] != 'F' || d[1] != 'S' || d[2] != 'B' || d[3] != '5') {
            throw new IllegalArgumentException("Это не FSB5");
        }
        Bank bank = new Bank();
        bank.version = b.getInt(4);
        int num = b.getInt(8);
        int shs = b.getInt(12);
        int nts = b.getInt(16);
        int dataSize = b.getInt(20);
        bank.codec = b.getInt(24);
        int header = bank.version == 0 ? 64 : 60;
        bank.dataStart = header + shs + nts;

        int p = header;
        for (int i = 0; i < num; i++) {
            long raw = b.getLong(p);
            p += 8;
            Sample s = new Sample();
            boolean next = (raw & 1) != 0;
            int fi = (int) ((raw >>> 1) & 0xF);
            s.frequency = fi < FREQ.length ? FREQ[fi] : 44100;
            s.channels = (int) ((raw >>> 5) & 1) + 1;
            s.dataOffset = (int) (((raw >>> 6) & 0x0FFFFFFFL) * 16);
            s.samples = (raw >>> 34) & 0x3FFFFFFFL;
            while (next) {
                int c = b.getInt(p);
                p += 4;
                next = (c & 1) != 0;
                int size = (c >>> 1) & 0xFFFFFF;
                int type = (c >>> 25) & 0x7F;
                if (type == 1 && size >= 1) s.channels = d[p] & 0xff;
                if (type == 2 && size >= 4) s.frequency = b.getInt(p);
                if (type == 11 && size >= 4) s.vorbisCrc = b.getInt(p) & 0xFFFFFFFFL;
                p += size;
            }
            s.name = "sound_" + i;
            bank.samples.add(s);
        }
        // имена
        if (nts > 0) {
            int nt = header + shs;
            for (int i = 0; i < num; i++) {
                int off = b.getInt(nt + i * 4);
                int st = nt + off, e = st;
                while (e < d.length && d[e] != 0) e++;
                if (e > st) bank.samples.get(i).name = new String(d, st, e - st, StandardCharsets.UTF_8);
            }
        }
        for (int i = 0; i < num; i++) {
            Sample s = bank.samples.get(i);
            int end = i + 1 < num ? bank.samples.get(i + 1).dataOffset : dataSize;
            s.dataLength = Math.max(0, Math.min(end, dataSize) - s.dataOffset);
        }
        return bank;
    }

    public static byte[] data(byte[] d, Bank bank, Sample s) {
        int st = bank.dataStart + s.dataOffset;
        int len = Math.max(0, Math.min(s.dataLength, d.length - st));
        byte[] out = new byte[len];
        System.arraycopy(d, st, out, 0, len);
        return out;
    }

    /** Готовый к прослушиванию файл (WAV для PCM, MP3 для MPEG, OGG для Vorbis), иначе сырые данные. */
    public static byte[] export(byte[] d, Bank bank, Sample s) {
        byte[] pcm = data(d, bank, s);
        if (bank.codec == VORBIS && VorbisHeaders.ready()) {
            byte[] setup = VorbisHeaders.get(s.vorbisCrc);
            if (setup == null) {
                throw new IllegalStateException("Нет setup-заголовка Vorbis для CRC 0x"
                        + Long.toHexString(s.vorbisCrc) + " в таблицах");
            }
            return FsbVorbis.toOgg(pcm, setup, s.channels, s.frequency, s.samples);
        }
        if (bank.codec != PCM16 && bank.codec != PCM8) return pcm;
        int bits = bank.codec == PCM16 ? 16 : 8;
        ByteBuffer w = ByteBuffer.allocate(44 + pcm.length).order(ByteOrder.LITTLE_ENDIAN);
        int blockAlign = s.channels * bits / 8;
        w.put(new byte[]{'R', 'I', 'F', 'F'}).putInt(36 + pcm.length).put(new byte[]{'W', 'A', 'V', 'E'});
        w.put(new byte[]{'f', 'm', 't', ' '}).putInt(16).putShort((short) 1).putShort((short) s.channels)
                .putInt(s.frequency).putInt(s.frequency * blockAlign).putShort((short) blockAlign).putShort((short) bits);
        w.put(new byte[]{'d', 'a', 't', 'a'}).putInt(pcm.length).put(pcm);
        return w.array();
    }
}
