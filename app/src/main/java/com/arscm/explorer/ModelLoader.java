package com.arscm.explorer;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.Inflater;

/**
 * Загрузка 3D-моделей: OBJ, STL (binary/ASCII), glTF 2.0 (.glb / .gltf), FBX (binary).
 * Результат — треугольная сетка (позиции + индексы). Чистая Java.
 */
public final class ModelLoader {

    public static final class Mesh {
        public float[] pos = new float[0];
        public int[] idx = new int[0];
        public String format = "";
        public String note = "";
        public int parts;

        public int vertices() { return pos.length / 3; }
        public int triangles() { return idx.length / 3; }
    }

    /** Загрузка внешних файлов (.bin рядом с .gltf). */
    public interface Resolver {
        byte[] get(String uri) throws Exception;
    }

    private ModelLoader() {
    }

    public static boolean isModelName(String n) {
        n = n.toLowerCase(Locale.ROOT);
        return n.endsWith(".obj") || n.endsWith(".stl") || n.endsWith(".glb") || n.endsWith(".gltf") || n.endsWith(".fbx");
    }

    public static Mesh load(String name, byte[] d, Resolver r) throws Exception {
        String n = name.toLowerCase(Locale.ROOT);
        Mesh m;
        if (starts(d, "glTF")) m = glb(d, r);
        else if (starts(d, "Kaydara FBX Binary")) m = fbx(d);
        else if (n.endsWith(".gltf")) m = gltf(new String(d, StandardCharsets.UTF_8), null, r);
        else if (n.endsWith(".fbx")) throw new Exception("Это текстовый (ASCII) FBX. Поддерживается только binary FBX — пересохраните модель в бинарном формате.");
        else if (n.endsWith(".stl") || isBinaryStl(d)) m = stl(d);
        else m = obj(d);
        if (m.triangles() == 0) throw new Exception("В файле не найдено треугольников" + (m.note.isEmpty() ? "" : "\n" + m.note));
        return m;
    }

    private static boolean starts(byte[] d, String s) {
        if (d.length < s.length()) return false;
        for (int i = 0; i < s.length(); i++) if (d[i] != s.charAt(i)) return false;
        return true;
    }

    // ------------------------------------------------------------ буферы

    static final class FloatList {
        float[] a = new float[1024];
        int n;
        void add(float v) { if (n == a.length) a = java.util.Arrays.copyOf(a, n * 2); a[n++] = v; }
        float[] array() { return java.util.Arrays.copyOf(a, n); }
    }

    static final class IntList {
        int[] a = new int[1024];
        int n;
        void add(int v) { if (n == a.length) a = java.util.Arrays.copyOf(a, n * 2); a[n++] = v; }
        int[] array() { return java.util.Arrays.copyOf(a, n); }
    }

    // ------------------------------------------------------------ OBJ

    static Mesh obj(byte[] d) {
        FloatList v = new FloatList();
        IntList f = new IntList();
        int[] poly = new int[64];
        String text = new String(d, StandardCharsets.UTF_8);
        int len = text.length(), i = 0, objects = 0;
        while (i < len) {
            int e = text.indexOf('\n', i);
            if (e < 0) e = len;
            String line = text.substring(i, e).trim();
            i = e + 1;
            if (line.startsWith("v ")) {
                String[] t = line.split("\\s+");
                if (t.length >= 4) {
                    v.add(Float.parseFloat(t[1]));
                    v.add(Float.parseFloat(t[2]));
                    v.add(Float.parseFloat(t[3]));
                }
            } else if (line.startsWith("f ")) {
                String[] t = line.split("\\s+");
                int cnt = 0, nv = v.n / 3;
                for (int k = 1; k < t.length && cnt < poly.length; k++) {
                    String s = t[k];
                    int slash = s.indexOf('/');
                    if (slash >= 0) s = s.substring(0, slash);
                    if (s.isEmpty()) continue;
                    int id = Integer.parseInt(s);
                    poly[cnt++] = id < 0 ? nv + id : id - 1;
                }
                for (int k = 1; k + 1 < cnt; k++) {
                    f.add(poly[0]);
                    f.add(poly[k]);
                    f.add(poly[k + 1]);
                }
            } else if (line.startsWith("o ") || line.startsWith("g ")) {
                objects++;
            }
        }
        Mesh m = new Mesh();
        m.pos = v.array();
        m.idx = clampIdx(f.array(), m.pos.length / 3);
        m.format = "OBJ";
        m.parts = Math.max(1, objects);
        return m;
    }

    private static int[] clampIdx(int[] idx, int nv) {
        IntList out = new IntList();
        for (int t = 0; t + 2 < idx.length; t += 3) {
            int a = idx[t], b = idx[t + 1], c = idx[t + 2];
            if (a < 0 || b < 0 || c < 0 || a >= nv || b >= nv || c >= nv) continue;
            out.add(a);
            out.add(b);
            out.add(c);
        }
        return out.array();
    }

    // ------------------------------------------------------------ STL

    private static boolean isBinaryStl(byte[] d) {
        if (d.length < 84) return false;
        long cnt = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN).getInt(80) & 0xffffffffL;
        return 84 + cnt * 50 == d.length;
    }

    static Mesh stl(byte[] d) {
        Mesh m = new Mesh();
        m.format = "STL";
        m.parts = 1;
        String head = new String(d, 0, Math.min(d.length, 512), StandardCharsets.US_ASCII);
        if (!isBinaryStl(d) && head.trim().startsWith("solid") && head.contains("facet")) {
            FloatList v = new FloatList();
            for (String line : new String(d, StandardCharsets.US_ASCII).split("\n")) {
                line = line.trim();
                if (line.startsWith("vertex")) {
                    String[] t = line.split("\\s+");
                    v.add(Float.parseFloat(t[1]));
                    v.add(Float.parseFloat(t[2]));
                    v.add(Float.parseFloat(t[3]));
                }
            }
            m.pos = v.array();
        } else {
            ByteBuffer b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN);
            int cnt = (int) Math.min(b.getInt(80) & 0xffffffffL, (d.length - 84) / 50);
            m.pos = new float[cnt * 9];
            for (int t = 0; t < cnt; t++) {
                int p = 84 + t * 50 + 12;
                for (int k = 0; k < 9; k++) m.pos[t * 9 + k] = b.getFloat(p + k * 4);
            }
        }
        int nv = m.pos.length / 3 / 3 * 3;
        m.idx = new int[nv];
        for (int k = 0; k < nv; k++) m.idx[k] = k;
        return m;
    }

    // ------------------------------------------------------------ glTF

    static Mesh glb(byte[] d, Resolver r) throws Exception {
        ByteBuffer b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN);
        int total = Math.min(b.getInt(8), d.length);
        int p = 12;
        String json = null;
        byte[] bin = null;
        while (p + 8 <= total) {
            int len = b.getInt(p), type = b.getInt(p + 4);
            if (len < 0 || p + 8 + len > total) break;
            if (type == 0x4E4F534A) json = new String(d, p + 8, len, StandardCharsets.UTF_8);
            else if (type == 0x004E4942) {
                bin = new byte[len];
                System.arraycopy(d, p + 8, bin, 0, len);
            }
            p += 8 + ((len + 3) & ~3);
        }
        if (json == null) throw new Exception("GLB без JSON-чанка");
        Mesh m = gltf(json, bin, r);
        m.format = "glTF (GLB)";
        return m;
    }

    @SuppressWarnings("unchecked")
    static Mesh gltf(String jsonText, byte[] glbBin, Resolver r) throws Exception {
        Map<String, Object> js = (Map<String, Object>) Json.parse(jsonText);
        List<Object> buffers = list(js.get("buffers"));
        byte[][] bufData = new byte[buffers.size()][];
        for (int i = 0; i < buffers.size(); i++) {
            Map<String, Object> bf = (Map<String, Object>) buffers.get(i);
            Object uri = bf.get("uri");
            if (uri == null) bufData[i] = glbBin;
            else {
                String u = (String) uri;
                if (u.startsWith("data:")) bufData[i] = Base64.decode(u.substring(u.indexOf(',') + 1));
                else if (r != null) bufData[i] = r.get(java.net.URLDecoder.decode(u, "UTF-8"));
            }
        }
        Gltf g = new Gltf(js, bufData);
        Mesh m = new Mesh();
        m.format = "glTF";
        List<Object> scenes = list(js.get("scenes"));
        if (!scenes.isEmpty()) {
            int si = js.get("scene") != null ? num(js.get("scene")) : 0;
            Map<String, Object> scene = (Map<String, Object>) scenes.get(Math.min(si, scenes.size() - 1));
            for (Object ni : list(scene.get("nodes"))) g.node(num(ni), identity(), 0);
        } else {
            for (int mi = 0; mi < list(js.get("meshes")).size(); mi++) g.mesh(mi, identity());
        }
        m.pos = g.v.array();
        m.idx = g.f.array();
        m.parts = g.parts;
        m.note = g.note;
        return m;
    }

    @SuppressWarnings("unchecked")
    private static final class Gltf {
        final Map<String, Object> js;
        final byte[][] buf;
        final FloatList v = new FloatList();
        final IntList f = new IntList();
        int parts;
        String note = "";

        Gltf(Map<String, Object> js, byte[][] buf) {
            this.js = js;
            this.buf = buf;
        }

        void node(int ni, float[] parent, int depth) {
            if (depth > 64) return;
            Map<String, Object> node = (Map<String, Object>) list(js.get("nodes")).get(ni);
            float[] local = identity();
            if (node.get("matrix") != null) {
                List<Object> mm = list(node.get("matrix"));
                for (int k = 0; k < 16; k++) local[k] = flt(mm.get(k));
            } else {
                float[] t = vec(node.get("translation"), new float[]{0, 0, 0});
                float[] q = vec(node.get("rotation"), new float[]{0, 0, 0, 1});
                float[] s = vec(node.get("scale"), new float[]{1, 1, 1});
                local = trs(t, q, s);
            }
            float[] world = mul(parent, local);
            if (node.get("mesh") != null) mesh(num(node.get("mesh")), world);
            for (Object c : list(node.get("children"))) node(num(c), world, depth + 1);
        }

        void mesh(int mi, float[] mat) {
            Map<String, Object> mesh = (Map<String, Object>) list(js.get("meshes")).get(mi);
            for (Object po : list(mesh.get("primitives"))) {
                Map<String, Object> prim = (Map<String, Object>) po;
                Map<String, Object> ext = (Map<String, Object>) prim.get("extensions");
                if (ext != null && ext.containsKey("KHR_draco_mesh_compression")) {
                    note = "Часть сеток сжата Draco — не поддерживается.";
                    continue;
                }
                int mode = prim.get("mode") != null ? num(prim.get("mode")) : 4;
                Map<String, Object> attrs = (Map<String, Object>) prim.get("attributes");
                if (attrs == null || attrs.get("POSITION") == null) continue;
                float[] p;
                try {
                    p = accessorFloat(num(attrs.get("POSITION")));
                } catch (Exception e) {
                    note = "Не удалось прочитать часть сеток: " + e.getMessage();
                    continue;
                }
                int base = v.n / 3, cnt = p.length / 3;
                for (int k = 0; k < cnt; k++) {
                    float x = p[k * 3], y = p[k * 3 + 1], z = p[k * 3 + 2];
                    v.add(mat[0] * x + mat[4] * y + mat[8] * z + mat[12]);
                    v.add(mat[1] * x + mat[5] * y + mat[9] * z + mat[13]);
                    v.add(mat[2] * x + mat[6] * y + mat[10] * z + mat[14]);
                }
                int[] ind;
                if (prim.get("indices") != null) {
                    try {
                        ind = accessorInt(num(prim.get("indices")));
                    } catch (Exception e) {
                        note = "Не удалось прочитать индексы: " + e.getMessage();
                        continue;
                    }
                } else {
                    ind = new int[cnt];
                    for (int k = 0; k < cnt; k++) ind[k] = k;
                }
                if (mode == 4) {
                    for (int k = 0; k + 2 < ind.length; k += 3) addTri(base, ind[k], ind[k + 1], ind[k + 2], cnt);
                } else if (mode == 5) {
                    for (int k = 0; k + 2 < ind.length; k++) {
                        if ((k & 1) == 0) addTri(base, ind[k], ind[k + 1], ind[k + 2], cnt);
                        else addTri(base, ind[k + 1], ind[k], ind[k + 2], cnt);
                    }
                } else if (mode == 6) {
                    for (int k = 1; k + 1 < ind.length; k++) addTri(base, ind[0], ind[k], ind[k + 1], cnt);
                }
                parts++;
            }
        }

        void addTri(int base, int a, int b, int c, int cnt) {
            if (a < 0 || b < 0 || c < 0 || a >= cnt || b >= cnt || c >= cnt) return;
            f.add(base + a);
            f.add(base + b);
            f.add(base + c);
        }

        private Object[] view(int ai) throws Exception {
            Map<String, Object> acc = (Map<String, Object>) list(js.get("accessors")).get(ai);
            if (acc.get("bufferView") == null) throw new Exception("accessor без bufferView");
            Map<String, Object> bv = (Map<String, Object>) list(js.get("bufferViews")).get(num(acc.get("bufferView")));
            byte[] data = buf[num(bv.get("buffer"))];
            if (data == null) throw new Exception("нет файла буфера (.bin)");
            int off = (bv.get("byteOffset") != null ? num(bv.get("byteOffset")) : 0)
                    + (acc.get("byteOffset") != null ? num(acc.get("byteOffset")) : 0);
            int ct = num(acc.get("componentType"));
            int comps = compCount((String) acc.get("type"));
            int csize = ct == 5126 || ct == 5125 ? 4 : ct == 5122 || ct == 5123 ? 2 : 1;
            int stride = bv.get("byteStride") != null ? num(bv.get("byteStride")) : comps * csize;
            boolean norm = Boolean.TRUE.equals(acc.get("normalized"));
            return new Object[]{data, off, ct, comps, stride, num(acc.get("count")), norm};
        }

        float[] accessorFloat(int ai) throws Exception {
            Object[] o = view(ai);
            byte[] data = (byte[]) o[0];
            int off = (Integer) o[1], ct = (Integer) o[2], comps = (Integer) o[3], stride = (Integer) o[4], count = (Integer) o[5];
            boolean norm = (Boolean) o[6];
            ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            float[] out = new float[count * 3];
            for (int i = 0; i < count; i++) {
                int p = off + i * stride;
                for (int c = 0; c < 3 && c < comps; c++) out[i * 3 + c] = comp(b, p, c, ct, norm);
            }
            return out;
        }

        int[] accessorInt(int ai) throws Exception {
            Object[] o = view(ai);
            byte[] data = (byte[]) o[0];
            int off = (Integer) o[1], ct = (Integer) o[2], stride = (Integer) o[4], count = (Integer) o[5];
            ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            int[] out = new int[count];
            for (int i = 0; i < count; i++) {
                int p = off + i * stride;
                out[i] = ct == 5125 ? b.getInt(p) : ct == 5123 ? (b.getShort(p) & 0xffff) : (b.get(p) & 0xff);
            }
            return out;
        }

        private float comp(ByteBuffer b, int p, int c, int ct, boolean norm) {
            switch (ct) {
                case 5126: return b.getFloat(p + c * 4);
                case 5123: { int v = b.getShort(p + c * 2) & 0xffff; return norm ? v / 65535f : v; }
                case 5122: { int v = b.getShort(p + c * 2); return norm ? Math.max(v / 32767f, -1f) : v; }
                case 5121: { int v = b.get(p + c) & 0xff; return norm ? v / 255f : v; }
                case 5120: { int v = b.get(p + c); return norm ? Math.max(v / 127f, -1f) : v; }
                case 5125: return b.getInt(p + c * 4) & 0xffffffffL;
                default: return 0;
            }
        }

        private int compCount(String t) {
            if ("SCALAR".equals(t)) return 1;
            if ("VEC2".equals(t)) return 2;
            if ("VEC3".equals(t)) return 3;
            if ("VEC4".equals(t)) return 4;
            if ("MAT4".equals(t)) return 16;
            return 3;
        }
    }

    // матрицы 4x4 column-major
    static float[] identity() {
        return new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
    }

    static float[] mul(float[] a, float[] b) {
        float[] r = new float[16];
        for (int c = 0; c < 4; c++)
            for (int row = 0; row < 4; row++) {
                float s = 0;
                for (int k = 0; k < 4; k++) s += a[k * 4 + row] * b[c * 4 + k];
                r[c * 4 + row] = s;
            }
        return r;
    }

    static float[] trs(float[] t, float[] q, float[] s) {
        float x = q[0], y = q[1], z = q[2], w = q[3];
        float[] m = new float[16];
        m[0] = (1 - 2 * (y * y + z * z)) * s[0];
        m[1] = (2 * (x * y + z * w)) * s[0];
        m[2] = (2 * (x * z - y * w)) * s[0];
        m[4] = (2 * (x * y - z * w)) * s[1];
        m[5] = (1 - 2 * (x * x + z * z)) * s[1];
        m[6] = (2 * (y * z + x * w)) * s[1];
        m[8] = (2 * (x * z + y * w)) * s[2];
        m[9] = (2 * (y * z - x * w)) * s[2];
        m[10] = (1 - 2 * (x * x + y * y)) * s[2];
        m[12] = t[0];
        m[13] = t[1];
        m[14] = t[2];
        m[15] = 1;
        return m;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object o) {
        return o instanceof List ? (List<Object>) o : new ArrayList<Object>();
    }

    private static int num(Object o) {
        return o instanceof Number ? ((Number) o).intValue() : 0;
    }

    private static float flt(Object o) {
        return o instanceof Number ? ((Number) o).floatValue() : 0;
    }

    private static float[] vec(Object o, float[] def) {
        List<Object> l = list(o);
        if (l.size() < def.length) return def;
        float[] r = new float[def.length];
        for (int i = 0; i < r.length; i++) r[i] = flt(l.get(i));
        return r;
    }

    // ------------------------------------------------------------ FBX (binary)

    private static final class FbxCtx {
        final FloatList v = new FloatList();
        final IntList f = new IntList();
        double[] curV;
        int[] curI;
        int parts;
    }

    static Mesh fbx(byte[] d) throws Exception {
        ByteBuffer b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN);
        int ver = b.getInt(23);
        FbxCtx c = new FbxCtx();
        fbxNodes(b, 27, d.length, ver >= 7500, "", c, 0);
        Mesh m = new Mesh();
        m.pos = c.v.array();
        m.idx = c.f.array();
        m.parts = c.parts;
        m.format = "FBX " + ver;
        return m;
    }

    private static void fbxNodes(ByteBuffer b, int pos, int end, boolean wide, String parent, FbxCtx c, int depth) throws Exception {
        int hdr = wide ? 25 : 13;
        while (pos + hdr <= end && depth < 64) {
            long endOff = wide ? b.getLong(pos) : (b.getInt(pos) & 0xffffffffL);
            long propLen = wide ? b.getLong(pos + 16) : (b.getInt(pos + 8) & 0xffffffffL);
            int nameLen = b.get(pos + hdr - 1) & 0xff;
            if (endOff == 0) break; // нулевая запись — конец списка
            if (endOff <= pos || endOff > b.limit()) break;
            String name = new String(b.array(), pos + hdr, nameLen, StandardCharsets.US_ASCII);
            int props = pos + hdr + nameLen;
            int children = (int) (props + propLen);
            if (name.equals("Geometry")) {
                c.curV = null;
                c.curI = null;
            } else if (name.equals("Vertices") && parent.equals("Geometry")) {
                c.curV = fbxDoubles(b, props);
            } else if (name.equals("PolygonVertexIndex") && parent.equals("Geometry")) {
                c.curI = fbxInts(b, props);
            }
            if (children < endOff) fbxNodes(b, children, (int) endOff, wide, name, c, depth + 1);
            if (name.equals("Geometry")) fbxFinish(c);
            pos = (int) endOff;
        }
    }

    private static void fbxFinish(FbxCtx c) {
        if (c.curV == null || c.curI == null) return;
        int base = c.v.n / 3, nv = c.curV.length / 3;
        for (int k = 0; k < nv * 3; k++) c.v.add((float) c.curV[k]);
        int[] poly = new int[256];
        int cnt = 0;
        for (int raw : c.curI) {
            boolean last = raw < 0;
            int id = last ? ~raw : raw;
            if (cnt < poly.length) poly[cnt++] = id;
            if (last) {
                for (int k = 1; k + 1 < cnt; k++) {
                    int a = poly[0], bb = poly[k], cc = poly[k + 1];
                    if (a < nv && bb < nv && cc < nv) {
                        c.f.add(base + a);
                        c.f.add(base + bb);
                        c.f.add(base + cc);
                    }
                }
                cnt = 0;
            }
        }
        c.parts++;
        c.curV = null;
        c.curI = null;
    }

    private static ByteBuffer fbxArray(ByteBuffer b, int p, int elem) throws Exception {
        int count = b.getInt(p + 1), enc = b.getInt(p + 5), clen = b.getInt(p + 9);
        int data = p + 13;
        byte[] out = new byte[count * elem];
        if (enc == 1) {
            Inflater inf = new Inflater();
            inf.setInput(b.array(), data, clen);
            int got = 0;
            while (got < out.length && !inf.finished()) {
                int r = inf.inflate(out, got, out.length - got);
                if (r == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                got += r;
            }
            inf.end();
        } else {
            System.arraycopy(b.array(), data, out, 0, out.length);
        }
        return ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static double[] fbxDoubles(ByteBuffer b, int p) throws Exception {
        char t = (char) b.get(p);
        if (t != 'd' && t != 'f') return null;
        int count = b.getInt(p + 1);
        ByteBuffer a = fbxArray(b, p, t == 'd' ? 8 : 4);
        double[] r = new double[count];
        for (int i = 0; i < count; i++) r[i] = t == 'd' ? a.getDouble(i * 8) : a.getFloat(i * 4);
        return r;
    }

    private static int[] fbxInts(ByteBuffer b, int p) throws Exception {
        char t = (char) b.get(p);
        if (t != 'i' && t != 'l') return null;
        int count = b.getInt(p + 1);
        ByteBuffer a = fbxArray(b, p, t == 'i' ? 4 : 8);
        int[] r = new int[count];
        for (int i = 0; i < count; i++) r[i] = t == 'i' ? a.getInt(i * 4) : (int) a.getLong(i * 8);
        return r;
    }

    // ------------------------------------------------------------ экспорт

    public static byte[] toObj(Mesh m) {
        StringBuilder sb = new StringBuilder(m.pos.length * 12 + m.idx.length * 8);
        sb.append("# exported by ARSCM\n");
        for (int i = 0; i < m.pos.length; i += 3) {
            sb.append("v ").append(m.pos[i]).append(' ').append(m.pos[i + 1]).append(' ').append(m.pos[i + 2]).append('\n');
        }
        for (int i = 0; i + 2 < m.idx.length; i += 3) {
            sb.append("f ").append(m.idx[i] + 1).append(' ').append(m.idx[i + 1] + 1).append(' ').append(m.idx[i + 2] + 1).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------ мини-JSON и Base64

    static final class Json {
        private final String s;
        private int i;

        private Json(String s) {
            this.s = s;
        }

        static Object parse(String s) {
            Json j = new Json(s);
            j.ws();
            return j.value();
        }

        private void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }

        private Object value() {
            ws();
            char c = s.charAt(i);
            if (c == '{') {
                i++;
                Map<String, Object> m = new LinkedHashMap<>();
                ws();
                if (s.charAt(i) == '}') { i++; return m; }
                while (true) {
                    ws();
                    String k = string();
                    ws();
                    i++; // :
                    m.put(k, value());
                    ws();
                    if (s.charAt(i++) == '}') return m;
                }
            }
            if (c == '[') {
                i++;
                List<Object> l = new ArrayList<>();
                ws();
                if (s.charAt(i) == ']') { i++; return l; }
                while (true) {
                    l.add(value());
                    ws();
                    if (s.charAt(i++) == ']') return l;
                }
            }
            if (c == '"') return string();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            int st = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            return Double.parseDouble(s.substring(st, i));
        }

        private String string() {
            i++; // "
            StringBuilder sb = new StringBuilder();
            while (true) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n': sb.append('\n'); break;
                        case 't': sb.append('\t'); break;
                        case 'r': sb.append('\r'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'u': sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; break;
                        default: sb.append(e);
                    }
                } else {
                    sb.append(c);
                }
            }
        }
    }

    static final class Base64 {
        static byte[] decode(String s) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(s.length() * 3 / 4);
            int buf = 0, bits = 0;
            for (int k = 0; k < s.length(); k++) {
                char c = s.charAt(k);
                int v;
                if (c >= 'A' && c <= 'Z') v = c - 'A';
                else if (c >= 'a' && c <= 'z') v = c - 'a' + 26;
                else if (c >= '0' && c <= '9') v = c - '0' + 52;
                else if (c == '+' || c == '-') v = 62;
                else if (c == '/' || c == '_') v = 63;
                else continue;
                buf = (buf << 6) | v;
                bits += 6;
                if (bits >= 8) {
                    bits -= 8;
                    out.write((buf >> bits) & 0xff);
                }
            }
            return out.toByteArray();
        }
    }
}
