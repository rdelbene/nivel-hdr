package com.rdelbene.nivelhdr;

import java.util.ArrayList;
import java.util.Collections;

/**
 * Mide una foto ya achicada a 1024 px del lado largo. Sin nada de Android, así se puede probar en una computadora.
 */
public final class Medida {
    /** Porcentaje de la foto en blanco total, contando solo manchas (los brillos chicos no cuentan). */
    public final float quemado;
    /** Más alto = más nítida (lo normal es 0,30 o más); -1 = sin detalle para juzgar. */
    public final float nitidez;

    /** Porcentaje de la foto en negro total, contando solo manchas. */
    public final float negro;

    private Medida(float q, float o, float n) { quemado = q; negro = o; nitidez = n; }

    /** La misma medida con la nitidez calculada aparte (fotos con mucho zoom). */
    public Medida conNitidez(float n) { return new Medida(quemado, negro, n); }

    private static final int CELDA = 16, BLANCO = 250, NEGRO = 6, TILES = 8;

    public static Medida de(int[] px, int w, int h) {
        byte[] z = zonas(px, w, h);
        return new Medida(pct(z, 1), pct(z, 2), nitidez(gris(px), w, h));
    }

    /**
     * Marca cada píxel: 1 = blanco total, 2 = negro total, 0 = el resto. Solo cuentan las manchas: en cada celda de
     * 16 px, si al menos la mitad está perdida. Lo usan el porcentaje y las rayas que se dibujan sobre la foto.
     */
    public static byte[] zonas(int[] px, int w, int h) {
        byte[] z = new byte[w * h];
        for (int cy = 0; cy < h; cy += CELDA) for (int cx = 0; cx < w; cx += CELDA) {
            int x1 = Math.min(w, cx + CELDA), y1 = Math.min(h, cy + CELDA), b = 0, n = 0;
            for (int y = cy; y < y1; y++) for (int x = cx; x < x1; x++) {
                int t = tipo(px[y * w + x]);
                if (t == 1) b++; else if (t == 2) n++;
            }
            int mitad = (x1 - cx) * (y1 - cy);
            byte marca = b * 2 >= mitad ? (byte) 1 : n * 2 >= mitad ? (byte) 2 : 0;
            if (marca == 0) continue;
            for (int y = cy; y < y1; y++) for (int x = cx; x < x1; x++)
                if (tipo(px[y * w + x]) == marca) z[y * w + x] = marca;
        }
        return z;
    }

    private static int tipo(int c) {
        int r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
        return r >= BLANCO && g >= BLANCO && b >= BLANCO ? 1 : r <= NEGRO && g <= NEGRO && b <= NEGRO ? 2 : 0;
    }

    private static float pct(byte[] z, int cual) {
        long n = 0;
        for (byte b : z) if (b == cual) n++;
        return 100f * n / Math.max(1, z.length);
    }

    public static int[] gris(int[] px) {
        int[] g = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            g[i] = ((c >> 16 & 255) * 77 + (c >> 8 & 255) * 150 + (c & 255) * 29) >> 8;
        }
        return g;
    }

    /** Suavizado leve contra el grano, igual a un gaussiano de 0,7. */
    private static float[] suave(int[] g, int w, int h) {
        final float a = 0.2095f, b = 0.5811f;
        float[] t = new float[g.length], o = new float[g.length];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int i = y * w + x;
            t[i] = b * g[i] + a * (g[x > 0 ? i - 1 : i] + g[x < w - 1 ? i + 1 : i]);
        }
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int i = y * w + x;
            o[i] = b * t[i] + a * (t[y > 0 ? i - w : i] + t[y < h - 1 ? i + w : i]);
        }
        return o;
    }

    private static final int[][] DIR = {{1, 0, 4}, {0, 1, 4}, {1, 1, 3}, {1, -1, 3}};

    /**
     * Una foto movida pierde los bordes en la dirección del movimiento. En cada zona (8x8) y en 4 direcciones se compara
     * la energía del cambio entre píxeles vecinos con la del cambio a 4 píxeles: un borde angosto da alto y uno ancho,
     * bajo. Las zonas con líneas en un solo sentido (persianas, rejas) no se miran: ahí no se puede distinguir un dibujo
     * de rayas de un movimiento. Se usan las zonas más nítidas, así un fondo desenfocado no cuenta. -1 = sin detalle.
     */
    public static float nitidez(int[] raw, int w, int h) {
        if (w < 160 || h < 160) return -1f;
        float[] g = suave(raw, w, h);
        ArrayList<Float> zonas = new ArrayList<>();
        for (int ty = 0; ty < TILES; ty++) for (int tx = 0; tx < TILES; tx++) {
            int x0 = Math.max(8, tx * w / TILES), x1 = Math.min(w - 8, (tx + 1) * w / TILES);
            int y0 = Math.max(8, ty * h / TILES), y1 = Math.min(h - 8, (ty + 1) * h / TILES);
            int n = (x1 - x0) * (y1 - y0);
            if (n <= 0) continue;
            double s = 0, s2 = 0, xx = 0, yy = 0, xy = 0;
            for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) {
                int i = y * w + x;
                double c = g[i], dx = g[i + 1] - c, dy = g[i + w] - c;
                s += c; s2 += c * c; xx += dx * dx; yy += dy * dy; xy += dx * dy;
            }
            if (Math.sqrt(Math.max(0, s2 / n - (s / n) * (s / n))) < 9) continue; // zona lisa: no dice nada
            if (Math.sqrt((xx - yy) * (xx - yy) + 4 * xy * xy) > 0.9 * (xx + yy)) continue; // líneas en un solo sentido
            double peor = 1;
            for (int[] d : DIR) {
                int uno = d[1] * w + d[0], lejos = uno * d[2];
                double a = 0, b = 0;
                for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) {
                    int i = y * w + x;
                    double p = g[i] - g[i + uno], q = g[i] - g[i + lejos];
                    a += p * p; b += q * q;
                }
                if (d[0] != 0 && d[1] != 0) a *= 0.7; // el vecino en diagonal está más lejos
                peor = Math.min(peor, Math.sqrt((a / n) / Math.max(b / n, 4.0)));
            }
            zonas.add((float) peor);
        }
        if (zonas.size() < 5) return -1f;
        Collections.sort(zonas);
        return zonas.get(zonas.size() - 3); // con tres zonas nítidas alcanza: el resto puede ser fondo desenfocado
    }
}
