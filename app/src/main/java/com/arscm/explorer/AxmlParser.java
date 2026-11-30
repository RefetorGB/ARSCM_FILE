package com.arscm.explorer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Декодер бинарного Android XML (AndroidManifest.xml, res/layout/*.xml, res/drawable/*.xml внутри APK).
 */
public final class AxmlParser {

    private static final Map<Integer, String> ANDROID_ATTRS = new HashMap<>();

    static {
        ANDROID_ATTRS.put(0x01010000, "theme");
        ANDROID_ATTRS.put(0x01010001, "label");
        ANDROID_ATTRS.put(0x01010002, "icon");
        ANDROID_ATTRS.put(0x01010003, "name");
        ANDROID_ATTRS.put(0x01010006, "permission");
        ANDROID_ATTRS.put(0x01010010, "exported");
        ANDROID_ATTRS.put(0x0101020c, "minSdkVersion");
        ANDROID_ATTRS.put(0x0101021b, "versionCode");
        ANDROID_ATTRS.put(0x0101021c, "versionName");
        ANDROID_ATTRS.put(0x01010270, "targetSdkVersion");
    }

    public static boolean isBinaryXml(byte[] d) {
        return d != null && d.length > 8 && d[0] == 0x03 && d[1] == 0x00 && d[2] == 0x08 && d[3] == 0x00;
    }

    public static String decode(byte[] data, Map<Integer, String> names) {
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if (!isBinaryXml(data)) throw new IllegalArgumentException("Это не бинарный Android XML");
        int size = (int) Math.min(ArscParser.u32(b, 4), data.length);
        int pos = ArscParser.u16(b, 2);

        ArscParser.StringPool sp = null;
        int[] resIds = new int[0];
        Map<String, String> uriToPrefix = new HashMap<>();
        List<String[]> pendingNs = new ArrayList<>();
        StringBuilder out = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
        int depth = 0;
        boolean tagOpen = false;

        while (pos + 8 <= size) {
            int ct = ArscParser.u16(b, pos);
            int hs = ArscParser.u16(b, pos + 2);
            int cs = b.getInt(pos + 4);
            if (cs < 8 || pos + cs > data.length) break;
            int ext = pos + hs;

            switch (ct) {
                case 0x0001:
                    sp = new ArscParser.StringPool(b, pos);
                    break;
                case 0x0180: {
                    int n = (cs - hs) / 4;
                    resIds = new int[n];
                    for (int i = 0; i < n; i++) resIds[i] = b.getInt(ext + i * 4);
                    break;
                }
                case 0x0100: {
                    String prefix = str(sp, b.getInt(ext));
                    String uri = str(sp, b.getInt(ext + 4));
                    uriToPrefix.put(uri, prefix);
                    pendingNs.add(new String[]{prefix, uri});
                    break;
                }
                case 0x0102: {
                    if (tagOpen) out.append(">\n");
                    int nsIdx = b.getInt(ext);
                    int nameIdx = b.getInt(ext + 4);
                    int attrStart = ArscParser.u16(b, ext + 8);
                    int attrSize = ArscParser.u16(b, ext + 10);
                    int attrCount = ArscParser.u16(b, ext + 12);
                    indent(out, depth);
                    out.append('<').append(qname(sp, uriToPrefix, nsIdx, str(sp, nameIdx)));
                    for (String[] ns : pendingNs) {
                        out.append('\n');
                        indent(out, depth + 1);
                        out.append("xmlns:").append(ns[0]).append("=\"").append(escape(ns[1])).append('"');
                    }
                    pendingNs.clear();
                    for (int i = 0; i < attrCount; i++) {
                        int a = ext + attrStart + i * attrSize;
                        int ans = b.getInt(a);
                        int an = b.getInt(a + 4);
                        int raw = b.getInt(a + 8);
                        int dt = b.get(a + 15) & 0xff;
                        int dv = b.getInt(a + 16);
                        String aname = str(sp, an);
                        if (aname.isEmpty() && an >= 0 && an < resIds.length) {
                            String known = ANDROID_ATTRS.get(resIds[an]);
                            if (known == null && names != null) {
                                String n = names.get(resIds[an]);
                                if (n != null) known = n.substring(n.indexOf('/') + 1);
                            }
                            aname = known != null ? known : String.format("attr_0x%08x", resIds[an]);
                        }
                        String val = raw != -1 ? str(sp, raw) : ArscParser.formatValue(dt, dv, sp, names);
                        out.append('\n');
                        indent(out, depth + 1);
                        out.append(qname(sp, uriToPrefix, ans, aname)).append("=\"")
                                .append(escape(val)).append('"');
                    }
                    tagOpen = true;
                    depth++;
                    break;
                }
                case 0x0103: {
                    depth = Math.max(0, depth - 1);
                    if (tagOpen) {
                        out.append(" />\n");
                        tagOpen = false;
                    } else {
                        indent(out, depth);
                        out.append("</").append(qname(sp, uriToPrefix, b.getInt(ext), str(sp, b.getInt(ext + 4))))
                                .append(">\n");
                    }
                    break;
                }
                case 0x0104: {
                    if (tagOpen) {
                        out.append(">\n");
                        tagOpen = false;
                    }
                    indent(out, depth);
                    out.append(escape(str(sp, b.getInt(ext)))).append('\n');
                    break;
                }
                default:
                    break;
            }
            pos += cs;
        }
        return out.toString();
    }

    private static String str(ArscParser.StringPool sp, int idx) {
        return sp == null || idx < 0 ? "" : sp.get(idx);
    }

    private static String qname(ArscParser.StringPool sp, Map<String, String> uriToPrefix, int nsIdx, String name) {
        if (nsIdx == -1) return name;
        String prefix = uriToPrefix.get(str(sp, nsIdx));
        if (prefix == null || prefix.isEmpty()) return name;
        return prefix + ":" + name;
    }

    private static void indent(StringBuilder sb, int depth) {
        for (int i = 0; i < depth; i++) sb.append("    ");
    }

    private static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '&': sb.append("&amp;"); break;
                case '"': sb.append("&quot;"); break;
                case '\n': sb.append("\\n"); break;
                default: sb.append(c);
            }
        }
        return sb.toString();
    }
}
