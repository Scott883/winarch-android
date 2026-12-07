package io.github.winarch.core;

/** The sound chain applied to every block of audio before it is played:
 *  preamp, 10-band equalizer, balance and volume. Same bands and band
 *  widths as the desktop version (GStreamer's equalizer-10bands).
 *  Settings may be changed from any thread; process() runs on the audio thread. */
public final class Dsp {
    public static final int[] BAND_FREQS = {60, 170, 310, 600, 1000, 3000, 6000, 12000, 14000, 16000};
    public static final double EQ_RANGE_DB = 12.0;

    public static final String[] PRESET_NAMES = {
        "Flat", "Rock", "Pop", "Dance", "Electronic", "Classical", "Jazz", "Vocal", "Live",
        "Party", "Soft", "Full Bass", "Full Treble", "Bass & Treble", "Headphones", "Small Speakers"};
    public static final double[] PRESET_PREAMP = {0, -1, 0, -1, -1, 0, 0, 0, 0, -1, 0, -4, -4, -3, -2, -2};
    public static final double[][] PRESET_BANDS = {
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
        {5, 3, -2, -4, -2, 2, 5, 6, 6, 6},
        {-1, 2, 4, 5, 3, 0, -1, -1, -1, -1},
        {6, 5, 2, 0, 0, -3, -4, -4, 0, 0},
        {5, 4, 1, 0, -2, 2, 1, 2, 5, 6},
        {0, 0, 0, 0, 0, 0, -4, -4, -4, -6},
        {3, 2, 1, 2, -1, -1, 0, 1, 2, 3},
        {-2, -3, -3, 1, 4, 4, 3, 1, 0, -2},
        {-3, 0, 2, 3, 3, 3, 2, 1, 1, 1},
        {5, 5, 0, 0, 0, 0, 0, 0, 5, 5},
        {2, 1, 0, -1, 0, 2, 4, 5, 6, 6},
        {7, 7, 6, 4, 1, -2, -4, -5, -5, -5},
        {-6, -6, -6, -2, 1, 6, 9, 9, 9, 10},
        {5, 4, 0, -4, -3, 1, 5, 7, 7, 7},
        {3, 6, 3, -2, -1, 1, 3, 6, 8, 9},
        {-6, -3, 2, 4, 3, 2, 3, 4, 4, 3}};

    private final int rate;

    /** Immutable settings snapshot; replaced whole when anything changes. */
    private static final class Settings {
        final double gainL, gainR, preamp;
        final double[][] coef;      // per band: b0 b1 b2 a1 a2 (normalised), null = band off
        final boolean eqActive;

        Settings(double gainL, double gainR, double preamp, double[][] coef) {
            this.gainL = gainL;
            this.gainR = gainR;
            this.preamp = preamp;
            this.coef = coef;
            boolean any = false;
            for (double[] c : coef) if (c != null) any = true;
            this.eqActive = any;
        }
    }

    private volatile Settings settings;
    private double volume = 0.75, balance = 0, preampDb = 0;
    private boolean eqOn = true;
    private final double[] bandsDb = new double[10];
    // filter memory: [band][channel][x1 x2 y1 y2]
    private final double[][][] state = new double[10][2][4];

    public Dsp(int rate) {
        this.rate = rate;
        rebuild();
    }

    public synchronized void setVolume(double v) { volume = clamp(v, 0, 1); rebuild(); }
    public synchronized void setBalance(double b) { balance = clamp(b, -1, 1); rebuild(); }

    public synchronized void setEq(boolean on, double preamp, double[] bands) {
        eqOn = on;
        preampDb = preamp;
        System.arraycopy(bands, 0, bandsDb, 0, 10);
        rebuild();
    }

    private void rebuild() {
        double vol = volume * volume * volume;            // natural-sounding curve, as on desktop
        double l = vol * (balance > 0 ? 1 - balance : 1);
        double r = vol * (balance < 0 ? 1 + balance : 1);
        double[][] coef = new double[10][];
        double pre = 1.0;
        if (eqOn) {
            pre = Math.pow(10, preampDb / 20.0);
            for (int i = 0; i < 10; i++) {
                if (Math.abs(bandsDb[i]) >= 0.05 && BAND_FREQS[i] < rate / 2.0) {
                    coef[i] = peaking(BAND_FREQS[i], bandwidth(i), bandsDb[i]);
                }
            }
        }
        settings = new Settings(l, r, pre, coef);
    }

    private static double bandwidth(int i) {
        double f = BAND_FREQS[i];
        double lo = i > 0 ? BAND_FREQS[i - 1] : f / 2.0;
        double hi = i < 9 ? BAND_FREQS[i + 1] : f * 1.25;
        return (hi - lo) / 2.0;
    }

    /** RBJ cookbook peaking filter. */
    private double[] peaking(double f0, double bw, double gainDb) {
        double a = Math.pow(10, gainDb / 40.0);
        double w0 = 2 * Math.PI * f0 / rate;
        double q = f0 / bw;
        double alpha = Math.sin(w0) / (2 * q);
        double cos = Math.cos(w0);
        double a0 = 1 + alpha / a;
        return new double[] {
            (1 + alpha * a) / a0, (-2 * cos) / a0, (1 - alpha * a) / a0,
            (-2 * cos) / a0, (1 - alpha / a) / a0};
    }

    /** Preamp + equalizer, in place, on interleaved stereo 16-bit samples.
     *  (The visualizer looks at the result; volume and balance come after.) */
    public void processEq(short[] buf, int frames) {
        Settings s = settings;
        if (!s.eqActive && s.preamp == 1.0) return;
        double pre = s.preamp;
        for (int n = 0; n < frames; n++) {
            for (int ch = 0; ch < 2; ch++) {
                int k = 2 * n + ch;
                double x = buf[k] / 32768.0 * pre;
                if (s.eqActive) {
                    for (int b = 0; b < 10; b++) {
                        double[] c = s.coef[b];
                        if (c == null) continue;
                        double[] z = state[b][ch];
                        double y = c[0] * x + c[1] * z[0] + c[2] * z[1] - c[3] * z[2] - c[4] * z[3];
                        z[1] = z[0]; z[0] = x;
                        z[3] = z[2]; z[2] = y;
                        x = y;
                    }
                }
                buf[k] = toShort(x);
            }
        }
    }

    /** Balance and volume, in place. */
    public void applyGain(short[] buf, int frames) {
        Settings s = settings;
        if (s.gainL == 1.0 && s.gainR == 1.0) return;
        for (int n = 0; n < frames; n++) {
            buf[2 * n] = toShort(buf[2 * n] / 32768.0 * s.gainL);
            buf[2 * n + 1] = toShort(buf[2 * n + 1] / 32768.0 * s.gainR);
        }
    }

    private static short toShort(double x) {
        int v = (int) Math.round(x * 32768.0);
        return (short) (v > 32767 ? 32767 : (v < -32768 ? -32768 : v));
    }

    /** Forget filter memory (after a seek or a new track). */
    public void reset() {
        for (double[][] b : state) for (double[] z : b) java.util.Arrays.fill(z, 0);
    }

    static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
