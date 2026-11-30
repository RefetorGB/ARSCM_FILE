package com.arscm.explorer;

import java.io.File;

/** Общий выбор просмотрщика для локального файла (проводник, образы дисков). */
public final class Opener {

    private Opener() {
    }

    public static void open(BaseActivity a, File f, String name) {
        if (Utils.isArchive(name)) ArchiveActivity.open(a, f.getAbsolutePath(), name);
        else if (Utils.isArsc(name)) ArscActivity.openFile(a, f.getAbsolutePath(), name);
        else if (Utils.isModel(name)) ModelActivity.open(a, f.getAbsolutePath(), name);
        else if (Utils.isResource(name)) ResourceActivity.open(a, f.getAbsolutePath(), name);
        else if (Utils.isDisk(name)) ImgActivity.open(a, f.getAbsolutePath(), name);
        else if (Utils.isAudio(name)) Viewers.playAudio(a, f, name);
        else auto(a, f, name);
    }

    /** Просмотр по содержимому: картинка / текст / бинарный XML / HEX; ZIP и образы определяются по сигнатуре. */
    public static void auto(final BaseActivity a, final File f, final String name) {
        a.async("Загрузка…", () -> Utils.readHead(f, 32 * 1024 * 1024), data -> {
            if (Utils.isZip(data)) {
                ArchiveActivity.open(a, f.getAbsolutePath(), name);
            } else if (data.length > 1082 && (data[1080] & 0xff) == 0x53 && (data[1081] & 0xff) == 0xEF
                    || data.length > 8 && new String(data, 0, 8, java.nio.charset.StandardCharsets.ISO_8859_1).equals("ANDROID!")
                    || data.length > 4 && (data[0] & 0xff) == 0x3A && (data[1] & 0xff) == 0xFF && (data[2] & 0xff) == 0x26 && (data[3] & 0xff) == 0xED) {
                ImgActivity.open(a, f.getAbsolutePath(), name);
            } else {
                Viewers.openBytes(a, name, data, null);
            }
        });
    }
}
