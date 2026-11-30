package com.arscm.explorer;

import android.app.Activity;
import android.content.Intent;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** 3D-просмотрщик моделей (OBJ / STL / GLB / glTF / FBX) на OpenGL ES 2.0. */
public class ModelActivity extends BaseActivity {

    public static void open(Activity a, String path, String title) {
        a.startActivity(new Intent(a, ModelActivity.class).putExtra("path", path).putExtra("title", title));
    }

    private static final int MAX_TRIANGLES = 3_000_000;
    private static final float[][] COLORS = {
            {0.78f, 0.80f, 0.86f}, {0.95f, 0.75f, 0.30f}, {0.55f, 0.80f, 0.45f}, {0.45f, 0.70f, 0.95f}, {0.90f, 0.50f, 0.55f}};

    private GLSurfaceView gl;
    private ModelRenderer renderer;
    private TextView info;
    private ModelLoader.Mesh mesh;
    private String path, title;
    private int colorIdx;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        path = getIntent().getStringExtra("path");
        title = getIntent().getStringExtra("title");
        if (title == null) title = Utils.fileName(path);
        setTitle(title);

        FrameLayout root = new FrameLayout(this);
        gl = new GLSurfaceView(this);
        gl.setEGLContextClientVersion(2);
        gl.setEGLConfigChooser(8, 8, 8, 8, 16, 0);
        renderer = new ModelRenderer();
        gl.setRenderer(renderer);
        gl.setRenderMode(GLSurfaceView.RENDERMODE_WHEN_DIRTY);
        root.addView(gl);

        info = new TextView(this);
        float dp = getResources().getDisplayMetrics().density;
        int pad = (int) (10 * dp);
        info.setPadding(pad, pad / 2, pad, pad / 2);
        info.setTextColor(0xFFFFFFFF);
        info.setBackgroundColor(0x88000000);
        info.setTextSize(12);
        info.setText("Загрузка модели…");
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        lp.setMargins(pad, pad, pad, pad);
        root.addView(info, lp);

        TextView hint = new TextView(this);
        hint.setText("1 палец — вращать • 2 пальца — масштаб • двойной тап — сброс");
        hint.setTextColor(0xAAFFFFFF);
        hint.setTextSize(11);
        hint.setPadding(pad, pad, pad, pad);
        root.addView(hint, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        setContentView(root);

        setupTouch();
        load();
    }

    private void load() {
        async("Загрузка модели…", () -> {
            final File f = new File(path);
            byte[] data = Utils.readFile(f);
            ModelLoader.Mesh m = ModelLoader.load(title, data, uri -> {
                File side = new File(f.getParentFile(), uri);
                if (!side.isFile()) throw new java.io.FileNotFoundException("Нет файла " + uri + " рядом с моделью");
                return Utils.readFile(side);
            });
            mesh = m;
            return buildVertexData(m);
        }, vb -> {
            gl.queueEvent(() -> renderer.setData(vb, vb.capacity() / 6));
            gl.requestRender();
            int tris = mesh.triangles();
            info.setText(mesh.format + "\nВершин: " + mesh.vertices() + "\nТреугольников: " + tris
                    + (mesh.parts > 1 ? "\nЧастей: " + mesh.parts : "")
                    + (tris > MAX_TRIANGLES ? "\nПоказано " + MAX_TRIANGLES + " треуг." : "")
                    + (mesh.note.isEmpty() ? "" : "\n⚠ " + mesh.note));
        });
    }

    /** Нормализация (центр + масштаб) и сглаженные нормали; на выходе xyz+normal. */
    private static FloatBuffer buildVertexData(ModelLoader.Mesh m) {
        float[] p = m.pos;
        int nv = p.length / 3;
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int i = 0; i < nv; i++) {
            float x = p[i * 3], y = p[i * 3 + 1], z = p[i * 3 + 2];
            if (Float.isNaN(x) || Float.isNaN(y) || Float.isNaN(z)) continue;
            minX = Math.min(minX, x); maxX = Math.max(maxX, x);
            minY = Math.min(minY, y); maxY = Math.max(maxY, y);
            minZ = Math.min(minZ, z); maxZ = Math.max(maxZ, z);
        }
        float cx = (minX + maxX) / 2, cy = (minY + maxY) / 2, cz = (minZ + maxZ) / 2;
        float size = Math.max(maxX - minX, Math.max(maxY - minY, maxZ - minZ));
        float sc = size > 0 ? 2f / size : 1f;

        int tris = Math.min(m.triangles(), MAX_TRIANGLES);
        float[] nrm = new float[nv * 3];
        int[] idx = m.idx;
        for (int t = 0; t < tris; t++) {
            int a = idx[t * 3], b = idx[t * 3 + 1], c = idx[t * 3 + 2];
            float ux = p[b * 3] - p[a * 3], uy = p[b * 3 + 1] - p[a * 3 + 1], uz = p[b * 3 + 2] - p[a * 3 + 2];
            float vx = p[c * 3] - p[a * 3], vy = p[c * 3 + 1] - p[a * 3 + 1], vz = p[c * 3 + 2] - p[a * 3 + 2];
            float nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
            for (int v : new int[]{a, b, c}) {
                nrm[v * 3] += nx;
                nrm[v * 3 + 1] += ny;
                nrm[v * 3 + 2] += nz;
            }
        }
        FloatBuffer fb = ByteBuffer.allocateDirect(tris * 3 * 6 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        for (int t = 0; t < tris * 3; t++) {
            int v = idx[t];
            float nx = nrm[v * 3], ny = nrm[v * 3 + 1], nz = nrm[v * 3 + 2];
            float l = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (l > 0) { nx /= l; ny /= l; nz /= l; } else { nz = 1; }
            fb.put((p[v * 3] - cx) * sc).put((p[v * 3 + 1] - cy) * sc).put((p[v * 3 + 2] - cz) * sc);
            fb.put(nx).put(ny).put(nz);
        }
        fb.position(0);
        return fb;
    }

    // ------------------------------------------------------------ жесты

    private float lastX, lastY;

    private void setupTouch() {
        final ScaleGestureDetector scale = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                renderer.distance = Math.max(0.5f, Math.min(30f, renderer.distance / d.getScaleFactor()));
                gl.requestRender();
                return true;
            }
        });
        final GestureDetector taps = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                renderer.reset();
                gl.requestRender();
                return true;
            }
        });
        gl.setOnTouchListener((v, e) -> {
            scale.onTouchEvent(e);
            taps.onTouchEvent(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    lastX = e.getX();
                    lastY = e.getY();
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (e.getPointerCount() == 1 && !scale.isInProgress()) {
                        renderer.yaw += (e.getX() - lastX) * 0.4f;
                        renderer.pitch = Math.max(-89f, Math.min(89f, renderer.pitch + (e.getY() - lastY) * 0.4f));
                        gl.requestRender();
                    }
                    lastX = e.getX();
                    lastY = e.getY();
                    break;
                case MotionEvent.ACTION_POINTER_UP:
                    lastX = e.getX(0);
                    lastY = e.getY(0);
                    break;
            }
            return true;
        });
    }

    // ------------------------------------------------------------ меню

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, "Цвет модели");
        menu.add(0, 2, 1, "Сбросить вид");
        menu.add(0, 3, 2, "Экспорт в OBJ");
        menu.add(0, 4, 3, "Сохранить исходный файл");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case 1:
                colorIdx = (colorIdx + 1) % COLORS.length;
                renderer.color = COLORS[colorIdx];
                gl.requestRender();
                return true;
            case 2:
                renderer.reset();
                gl.requestRender();
                return true;
            case 3:
                if (mesh == null) return true;
                async("Экспорт…", () -> {
                    File out = new File(Utils.outDir("models"), Utils.safeName(Utils.baseName(title)) + ".obj");
                    Utils.writeFile(out, ModelLoader.toObj(mesh));
                    return out;
                }, f -> toast("Сохранено: " + f.getAbsolutePath()));
                return true;
            case 4:
                async("Сохранение…", () -> {
                    File out = new File(Utils.outDir("models"), Utils.safeName(Utils.fileName(title)));
                    Utils.writeFile(out, Utils.readFile(new File(path)));
                    return out;
                }, f -> toast("Сохранено: " + f.getAbsolutePath()));
                return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onPause() {
        super.onPause();
        gl.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        gl.onResume();
    }

    // ------------------------------------------------------------ рендер

    static final class ModelRenderer implements GLSurfaceView.Renderer {
        private static final String VS =
                "uniform mat4 uMVP; uniform mat4 uMV;\n"
                        + "attribute vec3 aPos; attribute vec3 aNor;\n"
                        + "varying vec3 vN; varying vec3 vP;\n"
                        + "void main(){ vN=(uMV*vec4(aNor,0.0)).xyz; vP=(uMV*vec4(aPos,1.0)).xyz; gl_Position=uMVP*vec4(aPos,1.0); }";
        private static final String FS =
                "precision mediump float;\n"
                        + "varying vec3 vN; varying vec3 vP; uniform vec3 uColor;\n"
                        + "void main(){ vec3 n=normalize(vN); vec3 l=normalize(vec3(0.4,0.7,1.0));\n"
                        + " float d=abs(dot(n,l)); vec3 v=normalize(-vP); vec3 h=normalize(l+v);\n"
                        + " float s=pow(abs(dot(n,h)),40.0)*0.35; float rim=pow(1.0-abs(dot(n,v)),3.0)*0.25;\n"
                        + " gl_FragColor=vec4(uColor*(0.22+0.78*d)+vec3(s+rim),1.0); }";

        volatile float yaw = 30f, pitch = 20f, distance = 3.2f;
        volatile float[] color = COLORS[0];

        private FloatBuffer data;
        private int count, vbo, prog, aPos, aNor, uMVP, uMV, uColor;
        private boolean dirty;
        private float aspect = 1f;
        private final float[] proj = new float[16], view = new float[16], model = new float[16],
                mv = new float[16], mvp = new float[16];

        void reset() {
            yaw = 30f;
            pitch = 20f;
            distance = 3.2f;
        }

        void setData(FloatBuffer fb, int vertexCount) {
            data = fb;
            count = vertexCount;
            dirty = true;
        }

        @Override
        public void onSurfaceCreated(GL10 unused, EGLConfig config) {
            GLES20.glClearColor(0.10f, 0.11f, 0.13f, 1f);
            GLES20.glEnable(GLES20.GL_DEPTH_TEST);
            prog = GLES20.glCreateProgram();
            GLES20.glAttachShader(prog, shader(GLES20.GL_VERTEX_SHADER, VS));
            GLES20.glAttachShader(prog, shader(GLES20.GL_FRAGMENT_SHADER, FS));
            GLES20.glLinkProgram(prog);
            aPos = GLES20.glGetAttribLocation(prog, "aPos");
            aNor = GLES20.glGetAttribLocation(prog, "aNor");
            uMVP = GLES20.glGetUniformLocation(prog, "uMVP");
            uMV = GLES20.glGetUniformLocation(prog, "uMV");
            uColor = GLES20.glGetUniformLocation(prog, "uColor");
            vbo = 0;
            dirty = data != null; // после потери контекста загружаем буфер заново
        }

        private static int shader(int type, String src) {
            int s = GLES20.glCreateShader(type);
            GLES20.glShaderSource(s, src);
            GLES20.glCompileShader(s);
            return s;
        }

        @Override
        public void onSurfaceChanged(GL10 unused, int w, int h) {
            GLES20.glViewport(0, 0, w, h);
            aspect = h > 0 ? (float) w / h : 1f;
        }

        @Override
        public void onDrawFrame(GL10 unused) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
            if (data == null) return;
            if (dirty) {
                int[] ids = new int[1];
                if (vbo != 0) {
                    ids[0] = vbo;
                    GLES20.glDeleteBuffers(1, ids, 0);
                }
                GLES20.glGenBuffers(1, ids, 0);
                vbo = ids[0];
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo);
                data.position(0);
                GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, data.capacity() * 4, data, GLES20.GL_STATIC_DRAW);
                dirty = false;
            }
            Matrix.perspectiveM(proj, 0, 45f, aspect, 0.01f, 200f);
            Matrix.setLookAtM(view, 0, 0, 0, distance, 0, 0, 0, 0, 1, 0);
            Matrix.setIdentityM(model, 0);
            Matrix.rotateM(model, 0, pitch, 1, 0, 0);
            Matrix.rotateM(model, 0, yaw, 0, 1, 0);
            Matrix.multiplyMM(mv, 0, view, 0, model, 0);
            Matrix.multiplyMM(mvp, 0, proj, 0, mv, 0);

            GLES20.glUseProgram(prog);
            GLES20.glUniformMatrix4fv(uMVP, 1, false, mvp, 0);
            GLES20.glUniformMatrix4fv(uMV, 1, false, mv, 0);
            float[] c = color;
            GLES20.glUniform3f(uColor, c[0], c[1], c[2]);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo);
            GLES20.glEnableVertexAttribArray(aPos);
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 24, 0);
            GLES20.glEnableVertexAttribArray(aNor);
            GLES20.glVertexAttribPointer(aNor, 3, GLES20.GL_FLOAT, false, 24, 12);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, count);
        }
    }
}
