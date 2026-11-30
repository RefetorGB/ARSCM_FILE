package com.arscm.explorer;

import java.io.File;

public class FileItem {
    /** Откуда получен файл. */
    public static final int LOCAL = 0, ROOT = 1, SHIZUKU = 2, VDISK = 3;

    public final String name;
    public final String path;
    public final boolean dir;
    public final long size;
    public final long modified;
    public final int src;

    public FileItem(String name, String path, boolean dir, long size, long modified, int src) {
        this.name = name;
        this.path = path;
        this.dir = dir;
        this.size = size;
        this.modified = modified;
        this.src = src;
    }

    public static FileItem of(File f) {
        return new FileItem(f.getName(), f.getAbsolutePath(), f.isDirectory(),
                f.isDirectory() ? 0 : f.length(), f.lastModified(), LOCAL);
    }

    public Shell shell() {
        return src == SHIZUKU ? Shell.SHIZUKU : src == ROOT ? Shell.ROOT : null;
    }
}
