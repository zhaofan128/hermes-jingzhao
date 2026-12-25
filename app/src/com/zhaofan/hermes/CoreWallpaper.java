package com.zhaofan.hermes;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Handler;
import android.service.wallpaper.WallpaperService;
import android.view.SurfaceHolder;
import java.util.Random;

/** 动态壁纸：红色粒子莫比乌斯环（与核心同色板 #e8141e/#ff3b2a），桌面常驻呼吸旋转。 */
public class CoreWallpaper extends WallpaperService {
    public Engine onCreateEngine() { return new CoreEngine(); }

    class CoreEngine extends Engine {
        private final Handler h = new Handler();
        private boolean visible = false;
        private float t = 0;
        private final float[][] particles = new float[900][3];
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        CoreEngine() {
            Random r = new Random(42);
            for (int i = 0; i < particles.length; i++) {
                particles[i][0] = r.nextFloat() * (float) (Math.PI * 2); // u
                particles[i][1] = r.nextFloat() * 2 - 1;                  // v across strip
                particles[i][2] = r.nextFloat();                          // jitter/brightness
            }
        }

        private final Runnable frame = new Runnable() {
            public void run() { draw(); if (visible) h.postDelayed(this, 33); }
        };

        public void onVisibilityChanged(boolean v) {
            visible = v;
            if (v) h.post(frame); else h.removeCallbacks(frame);
        }
        public void onDestroy() { h.removeCallbacks(frame); }

        private void draw() {
            SurfaceHolder holder = getSurfaceHolder();
            Canvas c = null;
            try {
                c = holder.lockCanvas();
                if (c == null) return;
                int w = c.getWidth(), ht = c.getHeight();
                c.drawColor(0xFF0D0202);
                float cx = w / 2f, cy = ht * 0.42f;
                float R = Math.min(w, ht) * 0.34f * (1f + 0.04f * (float) Math.sin(t * 1.4));
                float rot = t * 0.35f, tilt = 0.55f;
                // background stars
                paint.setColor(0xFF3A0A0E);
                for (int i = 0; i < 90; i++) {
                    float x = (i * 137.5f) % w, y = (i * 89.3f) % ht;
                    c.drawCircle(x, y, 1.6f, paint);
                }
                for (float[] p : particles) {
                    double u = p[0] + rot, v = p[1] * 0.42;
                    double x = (1 + v * Math.cos(u / 2)) * Math.cos(u);
                    double y = (1 + v * Math.cos(u / 2)) * Math.sin(u);
                    double z = v * Math.sin(u / 2);
                    double y2 = y * Math.cos(tilt) - z * Math.sin(tilt);
                    double z2 = y * Math.sin(tilt) + z * Math.cos(tilt);
                    float scale = (float) (1.0 / (1.6 - z2 * 0.35));
                    float px = cx + (float) x * R * scale;
                    float py = cy + (float) y2 * R * scale;
                    int alpha = (int) (90 + 165 * p[2] * (0.6 + 0.4 * Math.sin(t * 2 + p[0] * 3)));
                    paint.setColor(Color.argb(Math.max(20, Math.min(255, alpha)), 0xFF, 0x2A, 0x1E));
                    c.drawCircle(px, py, 1.4f + p[2] * 2.2f * scale, paint);
                }
                paint.setColor(0xFFE8ECF2);
                paint.setTextSize(44f);
                paint.setTextAlign(Paint.Align.CENTER);
                c.drawText("HERMES", cx, ht * 0.78f, paint);
                paint.setColor(0xFF9AA5B1);
                paint.setTextSize(30f);
                c.drawText("景 兆 · 在 线", cx, ht * 0.78f + 52, paint);
                t += 0.033f;
            } catch (Exception ignored) {
            } finally {
                if (c != null) try { holder.unlockCanvasAndPost(c); } catch (Exception ignored) {}
            }
        }
    }
}
