package com.rdelbene.nivelhdr;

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

    private static final int CELDA = 16, BLANCO = 250, NEGRO = 6;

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

    private static final int SENTIDOS = 6, MIN_BORDES = 60, CUANTOS = 20;

    private static float en(float[] g, int w, float x, float y) {
        int x0 = (int) x, y0 = (int) y, i = y0 * w + x0;
        float a = x - x0, b = y - y0;
        return (g[i] * (1 - a) + g[i + 1] * a) * (1 - b) + (g[i + w] * (1 - a) + g[i + w + 1] * a) * b;
    }

    /**
     * Mira qué tan angosto es cada borde, separados en 6 sentidos. Al moverse, la foto ensancha TODOS los bordes que
     * cruzan el movimiento: si en algún sentido no queda ni un puñado de bordes finos, está movida. Un fondo desenfocado
     * no molesta, porque alcanza con que el objeto enfocado tenga bordes finos.
     * Devuelve cuánto del salto ocurre en un píxel (1 = borde perfecto) en el peor sentido; -1 = sin bordes para juzgar.
     */
    public static float nitidez(int[] raw, int w, int h) {
        if (w < 60 || h < 60) return -1f;
        float[] g = suave(raw, w, h);
        int[][] hist = new int[SENTIDOS][1001];
        int[] total = new int[SENTIDOS];
        for (int y = 9; y < h - 9; y++) for (int x = 9; x < w - 9; x++) {
            int i = y * w + x;
            float gx = (g[i - w + 1] + 2 * g[i + 1] + g[i + w + 1] - g[i - w - 1] - 2 * g[i - 1] - g[i + w - 1]) / 8;
            float gy = (g[i + w - 1] + 2 * g[i + w] + g[i + w + 1] - g[i - w - 1] - 2 * g[i - w] - g[i - w + 1]) / 8;
            float m2 = gx * gx + gy * gy;
            if (m2 <= 9) continue;
            float m = (float) Math.sqrt(m2), nx = gx / m, ny = gy / m;
            float salto = en(g, w, x + 4 * nx, y + 4 * ny) - en(g, w, x - 4 * nx, y - 4 * ny);
            if (salto < 20) continue;
            float a = en(g, w, x + .5f * nx, y + .5f * ny), b = en(g, w, x - .5f * nx, y - .5f * ny), paso = a - b;
            if (paso <= 0) continue; // textura muy fina: el salto grande no es de este borde
            // solo el centro de cada borde
            if (paso < en(g, w, x + 1.5f * nx, y + 1.5f * ny) - a || paso < b - en(g, w, x - 1.5f * nx, y - 1.5f * ny)) continue;
            double ang = Math.toDegrees(Math.atan2(ny, nx));
            int q = (int) (((ang + 360) % 180 + 90.0 / SENTIDOS) / (180.0 / SENTIDOS)) % SENTIDOS;
            hist[q][Math.min(1000, Math.round(1000 * paso / salto))]++;
            total[q]++;
        }
        int con = 0;
        float peor = 1;
        for (int q = 0; q < SENTIDOS; q++) {
            if (total[q] < MIN_BORDES) continue;
            con++;
            int n = 0, v = 1000;
            for (; v > 0; v--) { n += hist[q][v]; if (n > CUANTOS) break; }
            peor = Math.min(peor, v / 1000f);
        }
        return con < 2 ? -1f : peor;
    }
}
