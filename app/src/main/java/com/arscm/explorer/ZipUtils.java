package com.arscm.explorer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class ZipUtils {

    private ZipUtils() {
    }

    public static String norm(String name) {
        name = name.replace('\\', '/');
        while (name.startsWith("/")) name = name.substring(1);
        return name;
    }

    /** Распаковать все записи, начинающиеся с prefix ("" — всё). Защита от zip-slip. */
    public static int extract(ZipFile zip, String prefix, File dest) throws IOException {
        dest.mkdirs();
        String destC = dest.getCanonicalPath() + File.separator;
        int n = 0;
        Enumeration<? extends ZipEntry> en = zip.entries();
        while (en.hasMoreElements()) {
            if (Thread.currentThread().isInterrupted()) break;
            ZipEntry e = en.nextElement();
            String name = norm(e.getName());
            if (name.isEmpty() || !name.startsWith(prefix)) continue;
            File out = new File(dest, name);
            if (!out.getCanonicalPath().startsWith(destC)) continue; // zip-slip
            if (e.isDirectory()) {
                out.mkdirs();
                continue;
            }
            File parent = out.getParentFile();
            if (parent != null) parent.mkdirs();
            try (InputStream in = zip.getInputStream(e); OutputStream o = new FileOutputStream(out)) {
                Utils.copy(in, o);
            }
            n++;
        }
        return n;
    }
}
