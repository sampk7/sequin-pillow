package com.mermaidsequin.pillow;

import android.content.Context;
import android.graphics.Rect;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.opengl.GLES30;
import android.opengl.GLSurfaceView;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.MotionEvent;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** Draws the sequins with OpenGL ES 3 and turns finger strokes into flips + vibration. */
final class PillowView extends GLSurfaceView implements GLSurfaceView.Renderer, SensorEventListener {

    /** Real-world sequin size. Mermaid / flip-sequin pillows use about 5 mm sequins. */
    private static final float SEQUIN_MM = 5.0f;
    /** Half the width of a fingertip brushing the pillow. */
    private static final float FINGER_RADIUS_MM = 4.0f;

    private static final int MAX_POINTERS = 10;

    private final Object lock = new Object();
    private final Haptics haptics;
    private final SensorManager sensors;
    private final float pxPerMm;

    // ---- shared state (guarded by lock)
    private SequinField field;
    private final float[] rot = new float[9];
    private final float[] rotDrawn = new float[9];

    // ---- touch state (UI thread)
    private final float[] lastX = new float[MAX_POINTERS];
    private final float[] lastY = new float[MAX_POINTERS];
    private final int[] lastCell = new int[MAX_POINTERS];
    private final boolean[] down = new boolean[MAX_POINTERS];

    // ---- sensor state (sensor thread = UI thread)
    private final float[] tmpRot = new float[9];
    private final float[] gravity = new float[3];
    private boolean haveGravity;
    private boolean usingRotationVector;

    // ---- GL state (GL thread)
    private int program, vbo, tex;
    private int uRes, uDiam, uPitch, uOrigin, uGrid, uState, uRot;
    private ByteBuffer stateBuf;
    private boolean texReady;
    private int texCols, texRows;
    private long lastFrameNs;
    private final float[] frameRot = new float[9];

    PillowView(Context ctx) {
        super(ctx);
        setEGLContextClientVersion(3);
        setEGLConfigChooser(8, 8, 8, 8, 0, 0);
        setPreserveEGLContextOnPause(true);
        setRenderer(this);
        setRenderMode(RENDERMODE_WHEN_DIRTY);

        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        float dpi = (dm.xdpi + dm.ydpi) * 0.5f;
        if (!(dpi > dm.densityDpi * 0.6f && dpi < dm.densityDpi * 1.6f)) {
            dpi = dm.densityDpi;   // some phones report a bogus physical dpi
        }
        pxPerMm = dpi / 25.4f;

        haptics = new Haptics(ctx);
        sensors = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);

        // until the sensors report: phone held at a comfortable 55 degree tilt
        float c = (float) Math.cos(Math.toRadians(55)), s = (float) Math.sin(Math.toRadians(55));
        float[] r = {1, 0, 0, 0, c, -s, 0, s, c};
        System.arraycopy(r, 0, rot, 0, 9);
        for (int i = 0; i < MAX_POINTERS; i++) lastCell[i] = -1;
    }

    // ------------------------------------------------------------ lifecycle

    @Override
    public void onResume() {
        super.onResume();
        if (sensors == null) return;
        Sensor rv = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
        usingRotationVector = rv != null;
        if (rv != null) {
            sensors.registerListener(this, rv, SensorManager.SENSOR_DELAY_GAME);
        } else {
            Sensor acc = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if (acc != null) sensors.registerListener(this, acc, SensorManager.SENSOR_DELAY_GAME);
        }
        requestRender();
    }

    @Override
    public void onPause() {
        if (sensors != null) sensors.unregisterListener(this);
        super.onPause();
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (Build.VERSION.SDK_INT >= 29) {
            // keep side swipes for the pillow instead of the "back" gesture where allowed
            int h = b - t, w = r - l;
            float dp = getResources().getDisplayMetrics().density;
            int band = (int) (190 * dp), edge = (int) (40 * dp);
            List<Rect> rects = new ArrayList<>();
            int top = Math.max(0, h / 2 - band / 2);
            rects.add(new Rect(0, top, edge, top + band));
            rects.add(new Rect(w - edge, top, w, top + band));
            setSystemGestureExclusionRects(rects);
        }
    }

    // ------------------------------------------------------------ sensors

    @Override
    public void onSensorChanged(SensorEvent e) {
        boolean good;
        if (e.sensor.getType() == Sensor.TYPE_GAME_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(tmpRot, e.values);
            good = true;
        } else {
            float a = haveGravity ? 0.15f : 1f;
            for (int i = 0; i < 3; i++) gravity[i] += (e.values[i] - gravity[i]) * a;
            haveGravity = true;
            float[] fakeNorth = {0f, 1f, -1f};
            good = SensorManager.getRotationMatrix(tmpRot, null, gravity, fakeNorth);
        }
        if (!good) return;
        float change = 0f;
        synchronized (lock) {
            float k = usingRotationVector ? 0.6f : 0.35f;   // a touch of smoothing
            for (int i = 0; i < 9; i++) {
                rot[i] += (tmpRot[i] - rot[i]) * k;
                change = Math.max(change, Math.abs(rot[i] - rotDrawn[i]));
            }
        }
        if (change > 0.0006f) requestRender();
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    // ------------------------------------------------------------ touch

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int idx = ev.getActionIndex();
                int id = ev.getPointerId(idx);
                if (id < MAX_POINTERS) {
                    down[id] = true;
                    lastX[id] = ev.getX(idx);
                    lastY[id] = ev.getY(idx);
                    synchronized (lock) {
                        lastCell[id] = field != null ? field.nearest(lastX[id], lastY[id]) : -1;
                    }
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                int hist = ev.getHistorySize();
                for (int p = 0; p < ev.getPointerCount(); p++) {
                    int id = ev.getPointerId(p);
                    if (id >= MAX_POINTERS || !down[id]) continue;
                    for (int h = 0; h < hist; h++) {
                        stroke(id, ev.getHistoricalX(p, h), ev.getHistoricalY(p, h));
                    }
                    stroke(id, ev.getX(p), ev.getY(p));
                }
                break;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                int id = ev.getPointerId(ev.getActionIndex());
                if (id < MAX_POINTERS) down[id] = false;
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                for (int i = 0; i < MAX_POINTERS; i++) down[i] = false;
                break;
            default:
                break;
        }
        return true;
    }

    private void stroke(int id, float x, float y) {
        float x0 = lastX[id], y0 = lastY[id];
        float dx = x - x0, dy = y - y0;
        if (dx * dx + dy * dy < 0.25f) return;
        int flipped = 0, crossings = 0;
        synchronized (lock) {
            SequinField f = field;
            if (f != null) {
                flipped = f.brush(x0, y0, x, y, FINGER_RADIUS_MM * pxPerMm);
                // count sequins the fingertip slid over, for the vibration rhythm
                float len = (float) Math.sqrt(dx * dx + dy * dy);
                int n = Math.max(1, (int) Math.ceil(len / (f.diam * 0.2f)));
                int cell = lastCell[id];
                for (int k = 1; k <= n; k++) {
                    float t = (float) k / n;
                    int c = f.nearest(x0 + dx * t, y0 + dy * t);
                    if (c != cell) {
                        crossings++;
                        cell = c;
                    }
                }
                lastCell[id] = cell;
            }
        }
        lastX[id] = x;
        lastY[id] = y;
        haptics.stroke(dx, dy, crossings, flipped > 0);
        requestRender();
    }

    // ------------------------------------------------------------ GL

    @Override
    public void onSurfaceCreated(GL10 unused, EGLConfig config) {
        String vert = "#version 300 es\n"
                + "layout(location = 0) in vec2 pos;\n"
                + "void main() { gl_Position = vec4(pos, 0.0, 1.0); }\n";
        String frag = "#version 300 es\n"
                + "precision highp float;\n"
                + "precision highp int;\n"
                + "precision mediump sampler2D;\n"
                + readAsset("sequins.frag");
        program = link(compile(GLES30.GL_VERTEX_SHADER, vert), compile(GLES30.GL_FRAGMENT_SHADER, frag));
        uRes = GLES30.glGetUniformLocation(program, "uRes");
        uDiam = GLES30.glGetUniformLocation(program, "uDiam");
        uPitch = GLES30.glGetUniformLocation(program, "uPitch");
        uOrigin = GLES30.glGetUniformLocation(program, "uOrigin");
        uGrid = GLES30.glGetUniformLocation(program, "uGrid");
        uState = GLES30.glGetUniformLocation(program, "uState");
        uRot = GLES30.glGetUniformLocation(program, "uRot");

        float[] tri = {-1f, -1f, 3f, -1f, -1f, 3f};
        FloatBuffer fb = ByteBuffer.allocateDirect(tri.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        fb.put(tri).position(0);
        int[] ids = new int[1];
        GLES30.glGenBuffers(1, ids, 0);
        vbo = ids[0];
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo);
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, tri.length * 4, fb, GLES30.GL_STATIC_DRAW);

        GLES30.glGenTextures(1, ids, 0);
        tex = ids[0];
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1);
        texReady = false;
        GLES30.glDisable(GLES30.GL_DEPTH_TEST);
        GLES30.glDisable(GLES30.GL_BLEND);
    }

    @Override
    public void onSurfaceChanged(GL10 unused, int width, int height) {
        GLES30.glViewport(0, 0, width, height);
        synchronized (lock) {
            if (field == null || field.width != width || field.height != height) {
                field = new SequinField(width, height, SEQUIN_MM * pxPerMm);
                stateBuf = ByteBuffer.allocateDirect(field.cols * field.rows * 2)
                        .order(ByteOrder.nativeOrder());
                for (int i = 0; i < MAX_POINTERS; i++) lastCell[i] = -1;
            }
        }
        texReady = false;
        lastFrameNs = 0;
    }

    @Override
    public void onDrawFrame(GL10 unused) {
        long now = System.nanoTime();
        float dt = lastFrameNs == 0 ? 1f / 60f : (now - lastFrameNs) / 1e9f;
        dt = Math.max(1f / 480f, Math.min(dt, 1f / 30f));
        lastFrameNs = now;

        SequinField f;
        boolean moving;
        float[] m = frameRot;
        synchronized (lock) {
            f = field;
            if (f == null) return;
            moving = f.step(dt);
            f.fill(stateBuf);
            System.arraycopy(rot, 0, m, 0, 9);
            System.arraycopy(rot, 0, rotDrawn, 0, 9);
        }

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex);
        if (!texReady || texCols != f.cols || texRows != f.rows) {
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RG8, f.cols, f.rows, 0,
                    GLES30.GL_RG, GLES30.GL_UNSIGNED_BYTE, stateBuf);
            texReady = true;
            texCols = f.cols;
            texRows = f.rows;
        } else {
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, f.cols, f.rows,
                    GLES30.GL_RG, GLES30.GL_UNSIGNED_BYTE, stateBuf);
        }

        GLES30.glUseProgram(program);
        GLES30.glUniform2f(uRes, f.width, f.height);
        GLES30.glUniform1f(uDiam, f.diam);
        GLES30.glUniform2f(uPitch, f.sx, f.rh);
        GLES30.glUniform2f(uOrigin, f.ox, f.oy);
        GLES30.glUniform2i(uGrid, f.cols, f.rows);
        GLES30.glUniform1i(uState, 0);
        GLES30.glUniformMatrix3fv(uRot, 1, true, m, 0);   // Android matrices are row-major

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo);
        GLES30.glEnableVertexAttribArray(0);
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3);

        if (moving) requestRender();
    }

    // ------------------------------------------------------------ helpers

    private String readAsset(String name) {
        try (InputStream in = getContext().getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (IOException e) {
            throw new RuntimeException("Missing shader " + name, e);
        }
    }

    private static int compile(int type, String src) {
        int s = GLES30.glCreateShader(type);
        GLES30.glShaderSource(s, src);
        GLES30.glCompileShader(s);
        int[] okArr = new int[1];
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, okArr, 0);
        if (okArr[0] == 0) {
            String log = GLES30.glGetShaderInfoLog(s);
            GLES30.glDeleteShader(s);
            throw new RuntimeException("Shader compile failed: " + log);
        }
        return s;
    }

    private static int link(int vs, int fs) {
        int p = GLES30.glCreateProgram();
        GLES30.glAttachShader(p, vs);
        GLES30.glAttachShader(p, fs);
        GLES30.glLinkProgram(p);
        int[] okArr = new int[1];
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, okArr, 0);
        if (okArr[0] == 0) {
            throw new RuntimeException("Shader link failed: " + GLES30.glGetProgramInfoLog(p));
        }
        return p;
    }
}
