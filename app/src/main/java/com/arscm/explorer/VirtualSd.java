package com.arscm.explorer;

import android.content.SharedPreferences;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Виртуальные SD-карты: файлы-образы FAT32 в /sdcard/ARSCM/disks (и подключённые вручную).
 * В проводнике видны по путям вида "/vsd:имя/папка/файл".
 */
public final class VirtualSd {

    public static final String PREFIX = "/vsd:";
    private static final Map<String, FatFs> opened = new HashMap<>();

    private VirtualSd() {
    }

    public static File dir() {
        return Utils.outDir("disks");
    }

    /** имя → файл образа. */
    public static synchronized LinkedHashMap<String, File> disks(SharedPreferences prefs) {
        LinkedHashMap<String, File> r = new LinkedHashMap<>();
        File[] fs = dir().listFiles();
        if (fs != null) {
            java.util.Arrays.sort(fs);
            for (File f : fs) {
                if (f.isFile() && Utils.lower(f.getName()).endsWith(".img") && FatFs.isFat32(f)) put(r, f);
            }
        }
        for (String p : prefs.getString("vsd_extra", "").split("\n")) {
            if (p.trim().isEmpty()) continue;
            File f = new File(p);
            if (f.isFile() && !r.containsValue(f)) put(r, f);
        }
        return r;
    }

    private static void put(Map<String, File> r, File f) {
        String base = Utils.baseName(f.getName()).replace('/', '_').replace(':', '_');
        String n = base;
        for (int i = 2; r.containsKey(n); i++) n = base + "_" + i;
        r.put(n, f);
    }

    public static void attach(SharedPreferences prefs, File f) {
        List<String> l = extra(prefs);
        if (!l.contains(f.getAbsolutePath())) l.add(f.getAbsolutePath());
        saveExtra(prefs, l);
    }

    public static synchronized void detach(SharedPreferences prefs, File f) {
        close(f);
        List<String> l = extra(prefs);
        l.remove(f.getAbsolutePath());
        saveExtra(prefs, l);
    }

    private static List<String> extra(SharedPreferences prefs) {
        List<String> l = new ArrayList<>();
        for (String p : prefs.getString("vsd_extra", "").split("\n")) if (!p.trim().isEmpty()) l.add(p);
        return l;
    }

    private static void saveExtra(SharedPreferences prefs, List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (String s : l) sb.append(s).append('\n');
        prefs.edit().putString("vsd_extra", sb.toString()).apply();
    }

    public static boolean isVsd(String path) {
        return path != null && path.startsWith(PREFIX);
    }

    public static String diskName(String path) {
        String s = path.substring(PREFIX.length());
        int i = s.indexOf('/');
        return i < 0 ? s : s.substring(0, i);
    }

    /** Путь внутри образа ("" = корень). */
    public static String inner(String path) {
        String s = path.substring(PREFIX.length());
        int i = s.indexOf('/');
        return i < 0 ? "" : s.substring(i);
    }

    public static String path(String disk, String inner) {
        return PREFIX + disk + (inner.isEmpty() || inner.startsWith("/") ? inner : "/" + inner);
    }

    public static boolean isRoot(String path) {
        return isVsd(path) && inner(path).replace("/", "").isEmpty();
    }

    public static synchronized FatFs fs(SharedPreferences prefs, String path) throws IOException {
        String name = diskName(path);
        FatFs fs = opened.get(name);
        if (fs != null) return fs;
        File f = disks(prefs).get(name);
        if (f == null) throw new IOException("Виртуальная SD-карта «" + name + "» не найдена");
        fs = new FatFs(f, f.canWrite());
        opened.put(name, fs);
        return fs;
    }

    public static synchronized boolean writable(SharedPreferences prefs, String path) {
        File f = disks(prefs).get(diskName(path));
        return f != null && f.canWrite();
    }

    public static synchronized void close(File f) {
        for (Map.Entry<String, FatFs> e : new ArrayList<>(opened.entrySet())) {
            if (e.getValue().file.getAbsolutePath().equals(f.getAbsolutePath())) {
                try {
                    e.getValue().close();
                } catch (Exception ignored) {
                }
                opened.remove(e.getKey());
            }
        }
    }

    public static synchronized void closeAll() {
        for (FatFs f : opened.values()) {
            try {
                f.close();
            } catch (Exception ignored) {
            }
        }
        opened.clear();
    }
}
