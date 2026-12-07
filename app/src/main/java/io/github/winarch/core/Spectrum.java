package io.github.winarch.core;

/** 21-bar spectrum analyzer, matching the desktop visualizer: 1024-point
 *  FFT with a Hann window, log-spaced bars from 60 Hz to 16 kHz, levels in
 *  dB mapped from -72 dB (empty) to -12 dB (full), slight treble tilt. */
public final class Spectrum {
    public static final int BARS = 21;
    public static final int N = 1024;
    private static final double FLOOR_DB = -72.0, CEIL_DB = -12.0, SILENT_DB = -79.0;

    private final double[] window = new double[N];
    private final double[] re = new double[N], im = new double[N];
    private final double[] mags = new double[N / 2];
    // bar plan: interp ? (bin, frac) : (lo, hi)
    private final boolean[] interp = new boolean[BARS];
    private final int[] a = new int[BARS];
    private final double[] b = new double[BARS];

    public Spectrum(int rate) {
        for (int i = 0; i < N; i++) window[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (N - 1));
        double nyquist = rate / 2.0, binW = nyquist / (N / 2);
        double lo = 60.0, hi = Math.min(16000.0, nyquist * 0.95);
        for (int i = 0; i < BARS; i++) {
            double e0 = lo * Math.pow(hi / lo, i / (double) BARS);
            double e1 = lo * Math.pow(hi / lo, (i + 1) / (double) BARS);
            if ((e1 - e0) / binW < 2.0) {
                // narrow (bass) bar: interpolate between the two nearest bins
                double pos = Math.max(0, Math.sqrt(e0 * e1) / binW);
                int i0 = Math.min(N / 2 - 2, (int) pos);
                interp[i] = true;
                a[i] = i0;
                b[i] = pos - i0;
            } else {
                int l = Math.min(N / 2 - 1, (int) Math.round(e0 / binW));
                int h = Math.min(N / 2, Math.max(l + 1, (int) Math.round(e1 / binW) + 1));
                interp[i] = false;
                a[i] = l;
                b[i] = h;
            }
        }
    }

    /** Bars (0..1) for N interleaved stereo frames starting at off. */
    public float[] analyze(short[] buf, int offFrames) {
        for (int i = 0; i < N; i++) {
            int k = 2 * (offFrames + i);
            re[i] = (buf[k] + buf[k + 1]) / 65536.0 * window[i];
            im[i] = 0;
        }
        fft(re, im);
        // amplitude of a full-scale sine = 0 dB (Hann window gain 0.5)
        double norm = 4.0 / N;
        for (int k = 0; k < N / 2; k++) {
            double m = Math.hypot(re[k], im[k]) * norm;
            mags[k] = m > 1e-9 ? 20 * Math.log10(m) : -180;
        }
        float[] bars = new float[BARS];
        double span = CEIL_DB - FLOOR_DB;
        for (int i = 0; i < BARS; i++) {
            double db;
            if (interp[i]) {
                db = mags[a[i]] + (mags[a[i] + 1] - mags[a[i]]) * b[i];
            } else {
                db = -180;
                for (int k = a[i]; k < (int) b[i]; k++) db = Math.max(db, mags[k]);
            }
            if (db <= SILENT_DB) continue;
            db += i * 0.9;
            bars[i] = (float) Dsp.clamp((db - FLOOR_DB) / span, 0, 1);
        }
        return bars;
    }

    /** In-place iterative radix-2 FFT. */
    private static void fft(double[] re, double[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                double t = re[i]; re[i] = re[j]; re[j] = t;
                t = im[i]; im[i] = im[j]; im[j] = t;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = -2 * Math.PI / len;
            double wr = Math.cos(ang), wi = Math.sin(ang);
            for (int i = 0; i < n; i += len) {
                double cr = 1, ci = 0;
                for (int k = 0; k < len / 2; k++) {
                    int u = i + k, v = i + k + len / 2;
                    double xr = re[v] * cr - im[v] * ci;
                    double xi = re[v] * ci + im[v] * cr;
                    re[v] = re[u] - xr; im[v] = im[u] - xi;
                    re[u] += xr; im[u] += xi;
                    double t = cr * wr - ci * wi;
                    ci = cr * wi + ci * wr;
                    cr = t;
                }
            }
        }
    }
}
