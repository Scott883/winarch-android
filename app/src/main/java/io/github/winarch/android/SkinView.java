package io.github.winarch.android;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import io.github.winarch.core.Dsp;
import io.github.winarch.core.Player;
import io.github.winarch.core.Spectrum;
import io.github.winarch.core.Track;

/** The whole WinArch skin on one view: main window, equalizer and playlist,
 *  stacked like the desktop version and scaled to the screen width.
 *  Layout and drawing follow the desktop panels pixel for pixel. */
final class SkinView extends View {

    interface Host {
        void showMainMenu(float x, float y);
        void showPresetsMenu(float x, float y);
        void showPlaylistMenu(String which, float x, float y);
        void showTrackMenu(Track t, float x, float y);
        void openFiles();
        void showAbout();
        void minimize();
        void quit();
        /** Position the link input row (pixels); textPx = font size. */
        void placeInput(int x, int y, int w, int h, float textPx, boolean visible);
        /** The skin was touched: leave the link input (hide the keyboard). */
        void dropInputFocus();
        void savePrefs();
    }

    private static final float MAIN_H = 116, EQ_H = 116;
    // playlist geometry (skin pixels)
    private static final float ROW_H = 11, LIST_X = 6, LIST_Y = 17, LIST_W = 255, SB_X = 263, SB_W = 7;
    private static final float BOTTOM_H = 30;
    // main window
    private static final float[] LCD = {9, 18, 94, 42}, VIS = {14, 44, 84, 13}, MARQUEE = {108, 18, 158, 14};
    private static final float[] DIGIT_X = {36, 48, 66, 78};
    private static final float DIGIT_Y = 24;
    // equalizer
    private static final float SLIDER_Y = 38, SLIDER_H = 63, PREAMP_X = 21, BAND_X0 = 78, BAND_STEP = 18;
    private static final float[] GRAPH = {86, 17, 113, 19};

    private final Host host;
    private Player player;
    private Prefs prefs;
    private float scale = 1;

    // animation state
    private final float[] vis = new float[Spectrum.BARS], peaks = new float[Spectrum.BARS], hold = new float[Spectrum.BARS];
    private long lastFrame;
    private float marqueeOffset;
    private String marqueeText;
    private String feedback;
    private long feedbackUntil;
    private Double seekPreview;        // seek slider being dragged: preview position

    // playlist scrolling
    private int top;
    private int rows = 10;
    private float plY;                 // top of the playlist panel (skin pixels)

    // touch
    private Ctl grab;
    private int grabPanel;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable longPress;
    private float downX, downY, scrollAccum;
    private boolean listDragging, listTouch, longPressed;
    private long lastTapTime;
    private Ctl lastTapCtl;
    private int[] lastInput = new int[5];

    private final List<Ctl> mainCtl = new ArrayList<>(), eqCtl = new ArrayList<>(), plCtl = new ArrayList<>();
    private Slider seekSlider;

    SkinView(Context ctx, Host host) {
        super(ctx);
        this.host = host;
        buildMain();
        buildEq();
        buildPlaylist();
    }

    void attach(Player p, Prefs prefs) {
        this.player = p;
        this.prefs = prefs;
        Track cur = p.playlist.current();
        if (cur != null) ensureVisible(cur);
        invalidate();
    }

    void feedback(String text, boolean temporary) {
        feedback = text;
        feedbackUntil = SystemClock.uptimeMillis() + (temporary ? 1300 : 4000);
        invalidate();
    }

    // ================================================================ controls
    private abstract static class Ctl {
        float x, y, w, h;
        boolean pressed;

        Ctl(float x, float y, float w, float h) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }

        boolean contains(float px, float py) {
            return px >= x && px < x + w && py >= y && py < y + h;
        }

        abstract void draw(Canvas c);
        void down(float px, float py) { pressed = true; }
        void move(float px, float py) { }
        void up(float px, float py) { pressed = false; }
        void doubleTap() { }
    }

    private interface IntGetter { int get(); }

    private class Button extends Ctl {
        final String icon, label;
        final IntGetter lit;
        final float labelSize;
        final Runnable click;
        final boolean titleButton;

        Button(float x, float y, float w, float h, String icon, String label, IntGetter lit,
               float labelSize, boolean titleButton, Runnable click) {
            super(x, y, w, h);
            this.icon = icon;
            this.label = label;
            this.lit = lit;
            this.labelSize = labelSize;
            this.titleButton = titleButton;
            this.click = click;
        }

        @Override void draw(Canvas c) {
            if (titleButton) Skin.titleButton(c, x, y, w, h, pressed, icon);
            else Skin.button(c, x, y, w, h, pressed, icon, label, lit == null ? -1 : lit.get(), labelSize);
        }

        @Override void up(float px, float py) {
            boolean was = pressed;
            pressed = false;
            if (was && contains(px, py)) click.run();
        }

        @Override boolean contains(float px, float py) {
            // a little more room for fingers around small buttons
            float m = titleButton ? 3 : 1.5f;
            return px >= x - m && px < x + w + m && py >= y - m && py < y + h + m;
        }
    }

    private class Area extends Ctl {
        final Runnable click;

        Area(float x, float y, float w, float h, Runnable click) {
            super(x, y, w, h);
            this.click = click;
        }

        @Override void draw(Canvas c) { }

        @Override void up(float px, float py) {
            boolean was = pressed;
            pressed = false;
            if (was && contains(px, py)) click.run();
        }
    }

    private interface DoubleGetter { double get(); }
    private interface ValueSetter { void set(double v, boolean fin); }
    private interface SliderPainter { void paint(Canvas c, Slider s, float tx, float ty); }
    private interface Enabled { boolean get(); }

    private class Slider extends Ctl {
        final DoubleGetter get;
        final ValueSetter set;
        final SliderPainter painter;
        final float tw, th;
        final boolean vertical;
        final Runnable onDouble;
        final Enabled enabled;
        float grabOff;
        Double dragValue;

        Slider(float x, float y, float w, float h, DoubleGetter get, ValueSetter set, SliderPainter painter,
               float tw, float th, boolean vertical, Runnable onDouble, Enabled enabled) {
            super(x, y, w, h);
            this.get = get;
            this.set = set;
            this.painter = painter;
            this.tw = tw;
            this.th = th;
            this.vertical = vertical;
            this.onDouble = onDouble;
            this.enabled = enabled;
        }

        double value() {
            return dragValue != null ? dragValue : clamp01(get.get());
        }

        float[] thumbPos(double v) {
            if (vertical) return new float[] {x + (w - tw) / 2, (float) (y + (1 - v) * (h - th))};
            return new float[] {(float) (x + v * (w - tw)), y + (h - th) / 2};
        }

        double valueAt(float px, float py) {
            if (vertical) return clamp01(1 - (py - grabOff - y) / (h - th));
            return clamp01((px - grabOff - x) / (w - tw));
        }

        @Override boolean contains(float px, float py) {
            float m = vertical ? 2 : 3;          // easier to hit with a finger
            return px >= x - m && px < x + w + m && py >= y - m && py < y + h + m;
        }

        @Override void down(float px, float py) {
            if (enabled != null && !enabled.get()) return;
            float[] t = thumbPos(value());
            if (vertical) grabOff = (py >= t[1] && py < t[1] + th) ? py - t[1] : th / 2;
            else grabOff = (px >= t[0] && px < t[0] + tw) ? px - t[0] : tw / 2;
            pressed = true;
            dragValue = valueAt(px, py);
            set.set(dragValue, false);
        }

        @Override void move(float px, float py) {
            if (!pressed) return;
            dragValue = valueAt(px, py);
            set.set(dragValue, false);
        }

        @Override void up(float px, float py) {
            if (!pressed) return;
            pressed = false;
            double v = dragValue != null ? dragValue : value();
            dragValue = null;
            set.set(v, true);
        }

        @Override void doubleTap() {
            if (onDouble != null) onDouble.run();
        }

        @Override void draw(Canvas c) {
            float[] t = thumbPos(value());
            painter.paint(c, this, t[0], t[1]);
        }
    }

    static double clamp01(double v) {
        return v < 0 ? 0 : (v > 1 ? 1 : v);
    }

    // ------------------------------------------------------------ main
    private void buildMain() {
        List<Ctl> m = mainCtl;
        m.add(new Button(6, 3, 9, 9, "menu", null, null, 0, true, () -> host.showMainMenu(sx(10), sy(0, 12))));
        m.add(new Button(254, 3, 9, 9, "min", null, null, 0, true, host::minimize));
        m.add(new Button(264, 3, 9, 9, "close", null, null, 0, true, host::quit));
        m.add(new Area(12, 20, 88, 21, () -> {
            prefs.timeRemaining = !prefs.timeRemaining;
            host.savePrefs();
        }));
        m.add(new Area(VIS[0], VIS[1], VIS[2], VIS[3], () -> {
            prefs.visOn = !prefs.visOn;
            feedback("VISUALIZER: " + (prefs.visOn ? "ON" : "OFF"), true);
            host.savePrefs();
        }));
        m.add(new Slider(108, 49, 68, 11, () -> prefs.volume, (v, fin) -> {
            prefs.volume = (float) v;
            player.setVolume(v);
            feedback(String.format(Locale.ROOT, "VOLUME: %d%%", Math.round(v * 100)), true);
            if (fin) host.savePrefs();
        }, this::paintVolume, 14, 11, false, null, null));
        m.add(new Slider(179, 49, 38, 11, () -> (prefs.balance + 1) / 2, (v, fin) -> setBalance(v * 2 - 1, fin),
                this::paintBalance, 14, 11, false, () -> setBalance(0, true), null));
        m.add(new Button(221, 49, 22, 11, null, "EQ", () -> prefs.showEq ? 1 : 0, 5.2f, false, this::toggleEq));
        m.add(new Button(245, 49, 22, 11, null, "PL", () -> prefs.showPl ? 1 : 0, 5.2f, false, this::togglePl));
        seekSlider = new Slider(16, 70, 243, 10, () -> {
            double d = player.duration();
            if (d <= 0) return 0;
            return (seekPreview != null ? seekPreview : player.position()) / d;
        }, (v, fin) -> {
            double d = player.duration();
            if (d <= 0) return;
            if (fin) {
                seekPreview = null;
                feedback = null;
                player.seek(v * d);
            } else {
                seekPreview = v * d;
                feedback(String.format(Locale.ROOT, "SEEK TO: %s/%s (%d%%)", fmt(v * d), fmt(d), Math.round(v * 100)), false);
            }
        }, this::paintSeek, 24, 10, false, null, () -> player != null && player.canSeek());
        m.add(seekSlider);
        m.add(new Button(16, 87, 23, 18, "prev", null, null, 0, false, () -> player.previous()));
        m.add(new Button(39, 87, 23, 18, "play", null, null, 0, false, () -> {
            if (player.playlist.size() == 0) host.openFiles(); else player.play();
        }));
        m.add(new Button(62, 87, 23, 18, "pause", null, null, 0, false, () -> player.pause()));
        m.add(new Button(85, 87, 23, 18, "stop", null, null, 0, false, () -> player.stop()));
        m.add(new Button(108, 87, 22, 18, "next", null, null, 0, false, () -> player.next(false)));
        m.add(new Button(136, 88, 22, 16, "eject", null, null, 0, false, host::openFiles));
        m.add(new Button(164, 89, 44, 15, null, "SHUFFLE", () -> player.shuffle ? 1 : 0, 5.0f, false, () -> {
            player.shuffle = !player.shuffle;
            feedback("SHUFFLE: " + (player.shuffle ? "ON" : "OFF"), true);
            host.savePrefs();
        }));
        m.add(new Button(210, 89, 34, 15, null, "REPEAT", () -> player.repeat ? 1 : 0, 5.0f, false, () -> {
            player.repeat = !player.repeat;
            feedback("REPEAT: " + (player.repeat ? "ON" : "OFF"), true);
            host.savePrefs();
        }));
        m.add(new Area(247, 87, 20, 18, host::showAbout) {
            @Override void draw(Canvas c) { Skin.logo(c, x, y, w, h); }
        });
    }

    private void setBalance(double b, boolean fin) {
        if (Math.abs(b) < 0.08) b = 0;
        prefs.balance = (float) b;
        player.setBalance(b);
        feedback(b == 0 ? "BALANCE: CENTER" : String.format(Locale.ROOT, "BALANCE: %d%% %s",
                Math.round(Math.abs(b) * 100), b < 0 ? "LEFT" : "RIGHT"), true);
        if (fin) host.savePrefs();
    }

    void toggleEq() {
        prefs.showEq = !prefs.showEq;
        host.savePrefs();
        requestLayoutChange();
    }

    void togglePl() {
        prefs.showPl = !prefs.showPl;
        host.savePrefs();
        requestLayoutChange();
    }

    private void requestLayoutChange() {
        computeLayout();
        invalidate();
    }

    // ------------------------------------------------------------- equalizer
    private void buildEq() {
        List<Ctl> e = eqCtl;
        e.add(new Button(264, 3, 9, 9, "close", null, null, 0, true, this::toggleEq));
        e.add(new Button(14, 18, 28, 12, null, "ON", () -> prefs.eqOn ? 1 : 0, 5.6f, false, () -> {
            prefs.eqOn = !prefs.eqOn;
            applyEq();
            feedback("EQUALIZER: " + (prefs.eqOn ? "ON" : "OFF"), true);
            host.savePrefs();
        }));
        e.add(new Button(217, 18, 44, 12, null, "PRESETS", null, 5.6f, false,
                () -> host.showPresetsMenu(sx(217), sy(EQ_PANEL, 30))));
        e.add(new Slider(PREAMP_X, SLIDER_Y, 14, SLIDER_H, () -> dbToV(prefs.preamp), (v, fin) -> {
            prefs.preamp = (float) vToDb(v);
            applyEq();
            feedback(String.format(Locale.ROOT, "EQ: PREAMP  %+.1f DB", prefs.preamp), true);
            if (fin) host.savePrefs();
        }, this::paintEqSlider, 11, 9, true, () -> {
            prefs.preamp = 0;
            applyEq();
            host.savePrefs();
        }, null));
        for (int i = 0; i < 10; i++) {
            final int b = i;
            e.add(new Slider(BAND_X0 + i * BAND_STEP, SLIDER_Y, 14, SLIDER_H, () -> dbToV(prefs.bands[b]), (v, fin) -> {
                prefs.bands[b] = vToDb(v);
                applyEq();
                feedback(String.format(Locale.ROOT, "EQ: %s HZ  %+.1f DB", freqLabel(Dsp.BAND_FREQS[b]), prefs.bands[b]), true);
                if (fin) host.savePrefs();
            }, this::paintEqSlider, 11, 9, true, () -> {
                prefs.bands[b] = 0;
                applyEq();
                host.savePrefs();
            }, null));
        }
    }

    void applyEq() {
        if (player != null) player.setEq(prefs.eqOn, prefs.preamp, prefs.bands);
        invalidate();
    }

    void loadPreset(String name, double preamp, double[] bands) {
        prefs.preamp = (float) preamp;
        System.arraycopy(bands, 0, prefs.bands, 0, 10);
        prefs.eqPreset = name;
        prefs.eqOn = true;
        applyEq();
        feedback("EQ PRESET: " + name.toUpperCase(Locale.ROOT), true);
        host.savePrefs();
    }

    private static double dbToV(double db) { return (db + Dsp.EQ_RANGE_DB) / (2 * Dsp.EQ_RANGE_DB); }
    private static double vToDb(double v) { return Math.round((v * 2 * Dsp.EQ_RANGE_DB - Dsp.EQ_RANGE_DB) * 10) / 10.0; }

    static String freqLabel(int f) {
        if (f >= 1000) {
            double k = f / 1000.0;
            return k == Math.floor(k) ? ((int) k) + "K" : String.format(Locale.ROOT, "%.1fK", k);
        }
        return String.valueOf(f);
    }

    // -------------------------------------------------------------- playlist
    private void buildPlaylist() {
        List<Ctl> p = plCtl;
        p.add(new Button(264, 3, 9, 9, "close", null, null, 0, true, this::togglePl));
        String[][] buttons = {{"6", "28", "ADD", "add"}, {"36", "28", "REM", "rem"}, {"66", "28", "SEL", "sel"},
                {"96", "30", "MISC", "misc"}, {"234", "27", "LIST", "list"}};
        for (String[] b : buttons) {
            final String which = b[3];
            final float bx = Float.parseFloat(b[0]);
            p.add(new Button(bx, 0, Float.parseFloat(b[1]), 16, null, b[2], null, 5.6f, false,
                    () -> host.showPlaylistMenu(which, sx(bx), sy(PL_PANEL, bottomY()))));
        }
    }

    private static final int MAIN_PANEL = 0, EQ_PANEL = 1, PL_PANEL = 2;

    private float panelTop(int panel) {
        if (panel == MAIN_PANEL) return 0;
        if (panel == EQ_PANEL) return MAIN_H;
        return plY;
    }

    private float sx(float x) { return x * scale; }
    private float sy(int panel, float y) { return (panelTop(panel) + y) * scale; }

    private float bottomY() { return LIST_Y + rows * ROW_H + 2; }
    private int trackRows() { return Math.max(1, rows - 1); }      // last row: the link input

    private void computeLayout() {
        if (getWidth() == 0) return;
        scale = getWidth() / Skin.WIDTH;
        plY = MAIN_H + (prefs != null && prefs.showEq ? EQ_H : 0);
        float avail = getHeight() / scale - plY;
        rows = Math.max(3, (int) ((avail - LIST_Y - 2 - BOTTOM_H) / ROW_H));
        float by = bottomY() + 7;
        for (Ctl c : plCtl) if (!(c instanceof Button && ((Button) c).titleButton)) c.y = by;
        scrollTo(top);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        computeLayout();
    }

    void scrollTo(int t) {
        int n = player == null ? 0 : player.playlist.size();
        top = Math.max(0, Math.min(t, n - trackRows()));
        invalidate();
    }

    /** Re-check the scroll position after the playlist changed. */
    void refreshScroll() {
        scrollTo(top);
    }

    void ensureVisible(Track t) {
        int i = player.playlist.indexOf(t);
        if (i < 0) return;
        if (i < top) scrollTo(i);
        else if (i >= top + trackRows()) scrollTo(i - trackRows() + 1);
    }

    /** Put the link input right after the last track (or in the bottom row). */
    private void placeInput() {
        boolean visible = prefs != null && prefs.showPl && player != null;
        int n = player == null ? 0 : player.playlist.size();
        int slot = Math.max(0, Math.min(n - top, trackRows()));
        float y0 = plY + LIST_Y + 1 + slot * ROW_H;
        int[] g = {Math.round((LIST_X + 1) * scale), Math.round(y0 * scale), Math.round((LIST_W - 2) * scale),
                Math.round(ROW_H * scale), visible ? 1 : 0};
        if (java.util.Arrays.equals(g, lastInput)) return;
        lastInput = g;
        handler.post(() -> host.placeInput(g[0], g[1], g[2], g[3], 7.4f * scale, g[4] == 1));
    }

    // ================================================================ drawing
    @Override
    protected void onDraw(Canvas canvas) {
        if (player == null) {
            canvas.drawColor(Skin.BODY_BOTTOM);
            return;
        }
        if (scale <= 0 || plY == 0) computeLayout();
        long now = SystemClock.uptimeMillis();
        float dt = lastFrame == 0 ? 0.04f : Math.min(0.25f, (now - lastFrame) / 1000f);
        lastFrame = now;
        if (feedback != null && now > feedbackUntil) feedback = null;
        advance(dt);

        canvas.drawColor(Skin.BODY_BOTTOM);
        canvas.save();
        canvas.scale(scale, scale);
        drawMain(canvas);
        for (Ctl c : mainCtl) c.draw(canvas);
        if (prefs.showEq) {
            canvas.save();
            canvas.translate(0, MAIN_H);
            drawEq(canvas);
            for (Ctl c : eqCtl) c.draw(canvas);
            canvas.restore();
        }
        if (prefs.showPl) {
            canvas.save();
            canvas.translate(0, plY);
            drawPlaylist(canvas);
            for (Ctl c : plCtl) c.draw(canvas);
            canvas.restore();
        }
        canvas.restore();
        placeInput();

        Player.State st = player.state();
        boolean animating = st == Player.State.PLAYING || st == Player.State.LOADING || st == Player.State.PAUSED
                || feedback != null || barsVisible() || marqueeScrolls;
        if (animating) postInvalidateDelayed(st == Player.State.PLAYING && prefs.visOn ? 40 : 100);
    }

    private boolean barsVisible() {
        for (int i = 0; i < Spectrum.BARS; i++) if (vis[i] > 0 || peaks[i] > 0) return true;
        return false;
    }

    private void advance(float dt) {
        float k = dt / 0.033f;
        float[] spec = prefs.visOn ? player.spectrum() : null;
        for (int i = 0; i < Spectrum.BARS; i++) {
            float target = spec != null ? spec[i] : 0f;
            float v = vis[i];
            v = target > v ? target : Math.max(target, v - 0.055f * k);
            vis[i] = v;
            if (v >= peaks[i]) {
                peaks[i] = v;
                hold[i] = 0.45f;
            } else if (hold[i] > 0) {
                hold[i] -= dt;
            } else {
                peaks[i] = Math.max(0, peaks[i] - 0.022f * k);
            }
        }
        marqueeOffset += 0.55f * k;
    }

    static String fmt(double secs) {
        if (secs < 0) return "-:--";
        int s = (int) secs;
        if (s >= 3600) return String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
        return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    // ------------------------------------------------------------ main window
    private boolean marqueeScrolls;

    private String marqueeContent() {
        if (feedback != null) return feedback;
        Track t = player.playlist.current();
        if (t == null) return "WinArch - paste a YouTube link below, or tap eject to add MP3 files";
        int idx = player.playlist.indexOf(t) + 1;
        double d = player.duration();
        if (d <= 0) d = t.duration;
        String prefix = idx > 0 ? idx + ". " : "";
        if (player.state() == Player.State.LOADING && t.isYouTube()) return prefix + t.name() + "  (connecting to YouTube...)";
        return prefix + t.name() + " (" + fmt(d) + ")";
    }

    private void drawMain(Canvas c) {
        Skin.body(c, Skin.WIDTH, MAIN_H);
        Skin.titlebar(c, Skin.WIDTH, "WINARCH", 19, 249);
        Skin.lcd(c, LCD[0], LCD[1], LCD[2], LCD[3]);
        Player.State st = player.state();
        boolean blinkOff = st == Player.State.PAUSED && (SystemClock.uptimeMillis() / 555) % 2 == 1;
        if (st == Player.State.PLAYING) Skin.icon(c, "play", 18.5f, 31, Skin.ARCH_LIGHT, 0.9f);
        else if (st == Player.State.PAUSED) Skin.icon(c, "pause", 18.5f, 31, Skin.LCD_TEXT, 0.9f);
        else if (st == Player.State.LOADING) Skin.icon(c, "play", 18.5f, 31, Skin.LCD_GHOST, 0.9f);
        else Skin.icon(c, "stop", 18.5f, 31, Skin.LCD_GHOST, 0.9f);

        // time
        for (float x : DIGIT_X) Skin.sevenSeg(c, ' ', x, DIGIT_Y, Skin.LCD_TEXT, Skin.LCD_GHOST);
        Skin.fill(c, 61, DIGIT_Y + 3, 2, 2, Skin.LCD_GHOST);
        Skin.fill(c, 61, DIGIT_Y + 8, 2, 2, Skin.LCD_GHOST);
        if (st != Player.State.STOPPED && !blinkOff) {
            double pos = seekPreview != null ? seekPreview : player.position();
            double dur = player.duration();
            boolean remaining = prefs.timeRemaining && dur > 0;
            int secs = (int) Math.max(0, remaining ? dur - pos : pos);
            String digits = String.format(Locale.ROOT, "%02d%02d", Math.min(secs / 60, 99), secs % 60);
            for (int i = 0; i < 4; i++) Skin.sevenSeg(c, digits.charAt(i), DIGIT_X[i], DIGIT_Y, Skin.LCD_TEXT, 0);
            Skin.fill(c, 61, DIGIT_Y + 3, 2, 2, Skin.LCD_TEXT);
            Skin.fill(c, 61, DIGIT_Y + 8, 2, 2, Skin.LCD_TEXT);
            if (remaining) Skin.fill(c, 26, DIGIT_Y + 5.65f, 7, 1.7f, Skin.LCD_TEXT);
        }
        drawVis(c);
        drawMarquee(c);

        // stream info
        boolean stopped = st == Player.State.STOPPED;
        Skin.lcd(c, 108, 35, 22, 11);
        if (!stopped && player.bitrateKbps > 0) {
            Skin.text(c, String.valueOf(Math.min(player.bitrateKbps, 9999)), 128.5f, 35, 7, Skin.LCD_TEXT, false, true, Skin.RIGHT, 11);
        }
        Skin.text(c, "kbps", 132, 35, 5.6f, Skin.LABEL, true, false, Skin.LEFT, 11);
        Skin.lcd(c, 155, 35, 16, 11);
        if (!stopped && player.sampleRate > 0) {
            Skin.text(c, String.valueOf(Math.round(player.sampleRate / 1000f)), 169.5f, 35, 7, Skin.LCD_TEXT, false, true, Skin.RIGHT, 11);
        }
        Skin.text(c, "kHz", 173, 35, 5.6f, Skin.LABEL, true, false, Skin.LEFT, 11);
        int ch = stopped ? 0 : player.channels;
        Skin.text(c, "MONO", 199, 35, 5.6f, ch == 1 ? Skin.ARCH_LIGHT : Skin.LCD_GHOST, true, false, Skin.LEFT, 11);
        Skin.text(c, "STEREO", 228, 35, 5.6f, ch >= 2 ? Skin.ARCH_LIGHT : Skin.LCD_GHOST, true, false, Skin.LEFT, 11);
        Skin.fill(c, 16, 84, 243, 1, Skin.SHADOW, 0.6f);
        Skin.fill(c, 16, 85, 243, 1, Skin.HILITE, 0.25f);
    }

    private final Paint barPaint = new Paint();
    private LinearGradient barShader;

    private void drawVis(Canvas c) {
        float x = VIS[0], y = VIS[1], hh = VIS[3];
        for (int i = 0; i < Spectrum.BARS; i++) {
            for (int yy = 1; yy < hh; yy += 2) Skin.fill(c, x + i * 4 + 1, y + yy, 1, 1, Skin.LCD_GHOST, 0.55f);
        }
        if (barShader == null) {
            barShader = new LinearGradient(0, y + hh, 0, y,
                    new int[] {Skin.ARCH_DEEP, Skin.ARCH, Skin.ARCH_LIGHT, Skin.ARCH_PALE},
                    new float[] {0, 0.45f, 0.8f, 1}, Shader.TileMode.CLAMP);
            barPaint.setShader(barShader);
        }
        for (int i = 0; i < Spectrum.BARS; i++) {
            int bh = Math.round(vis[i] * hh);
            if (bh > 0) c.drawRect(x + i * 4, y + hh - bh, x + i * 4 + 3, y + hh, barPaint);
        }
        for (int i = 0; i < Spectrum.BARS; i++) {
            int ph = Math.round(peaks[i] * hh);
            if (ph > 0) Skin.fill(c, x + i * 4, y + hh - ph - 1, 3, 1, Skin.ARCH_PALE, 0.9f);
        }
    }

    private void drawMarquee(Canvas c) {
        float x = MARQUEE[0], y = MARQUEE[1], ww = MARQUEE[2], hh = MARQUEE[3];
        Skin.lcd(c, x, y, ww, hh);
        String text = marqueeContent();
        if (!text.equals(marqueeText)) {
            marqueeText = text;
            marqueeOffset = 0;
        }
        float size = 7.2f;
        float tw = Skin.textWidth(text, size, true, true, 0);
        c.save();
        c.clipRect(x + 2, y + 1, x + ww - 2, y + hh - 1);
        marqueeScrolls = feedback == null && tw > ww - 6;
        if (!marqueeScrolls) {
            Skin.text(c, text, x + 3, y, size, Skin.LCD_TEXT, true, true, Skin.LEFT, hh);
        } else {
            String gap = "  ***  ";
            float period = tw + Skin.textWidth(gap, size, true, true, 0);
            float off = Math.max(0, marqueeOffset - 30) % (period + 30);
            off = Math.min(off, period);
            Skin.text(c, text + gap, x + 3 - off, y, size, Skin.LCD_TEXT, true, true, Skin.LEFT, hh);
            Skin.text(c, text + gap, x + 3 - off + period, y, size, Skin.LCD_TEXT, true, true, Skin.LEFT, hh);
        }
        c.restore();
    }

    private void paintVolume(Canvas c, Slider s, float tx, float ty) {
        Skin.groove(c, s.x, s.y + 3, s.w, s.h - 6);
        float fw = (float) ((s.w - 2) * s.value());
        if (fw > 0) {
            Skin.hgradient(c, s.x + 1, s.y + 4, fw, s.h - 8, new int[] {Skin.ARCH_DEEP, Skin.ARCH, Skin.ARCH_PALE},
                    new float[] {0, 0.6f, 1});
        }
        Skin.thumb(c, tx, ty, s.tw, s.th, s.pressed, true, false);
    }

    private void paintBalance(Canvas c, Slider s, float tx, float ty) {
        Skin.groove(c, s.x, s.y + 3, s.w, s.h - 6);
        float mid = s.x + s.w / 2, cx = tx + s.tw / 2;
        double a = Math.abs(s.value() - 0.5) * 2;
        Skin.fill(c, Math.min(mid, cx), s.y + 4, Math.abs(cx - mid), s.h - 8, a < 0.6 ? Skin.ARCH : Skin.ARCH_LIGHT);
        Skin.fill(c, mid - 0.5f, s.y + 2, 1, s.h - 4, Skin.LABEL, 0.6f);
        Skin.thumb(c, tx, ty, s.tw, s.th, s.pressed, true, false);
    }

    private void paintSeek(Canvas c, Slider s, float tx, float ty) {
        Skin.groove(c, s.x, s.y + 1, s.w, s.h - 2);
        if (!s.enabled.get()) return;
        float cx = tx + s.tw / 2;
        Skin.fill(c, s.x + 1, s.y + 3, cx - s.x - 1, s.h - 6, Skin.ARCH_DARK);
        Skin.thumb(c, tx, ty, s.tw, s.th, s.pressed, false, false);
        Skin.fill(c, tx + 4, ty + 4, s.tw - 8, 2, s.pressed ? Skin.LCD_HI : Skin.ARCH_LIGHT, 0.8f);
    }

    // -------------------------------------------------------------- equalizer
    private final Paint curvePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path curve = new Path();

    private void drawEq(Canvas c) {
        Skin.body(c, Skin.WIDTH, EQ_H);
        Skin.titlebar(c, Skin.WIDTH, "WINARCH EQUALIZER", 6, 258);
        float gx = GRAPH[0], gy = GRAPH[1], gw = GRAPH[2], gh = GRAPH[3];
        Skin.lcd(c, gx, gy, gw, gh);
        float mid = gy + gh / 2;
        Skin.fill(c, gx + 2, mid - 0.5f, gw - 4, 1, Skin.LCD_GHOST);
        if (prefs.eqOn) {
            float span = gh / 2 - 2.5f;
            float preY = (float) (mid - prefs.preamp / Dsp.EQ_RANGE_DB * span);
            Skin.fill(c, gx + 2, preY - 0.5f, gw - 4, 1, Skin.ARCH_DEEP);
            float[][] pts = new float[10][2];
            for (int i = 0; i < 10; i++) {
                pts[i][0] = gx + 3 + i * (gw - 6) / 9f;
                pts[i][1] = (float) (mid - prefs.bands[i] / Dsp.EQ_RANGE_DB * span);
            }
            catmullRom(pts);
            c.save();
            c.clipRect(gx + 1, gy + 1, gx + gw - 1, gy + gh - 1);
            curvePaint.setStyle(Paint.Style.STROKE);
            curvePaint.setStrokeWidth(1.1f);
            curvePaint.setShader(new LinearGradient(0, gy, 0, gy + gh, new int[] {Skin.ARCH_PALE, Skin.ARCH_LIGHT, Skin.ARCH},
                    new float[] {0, 0.5f, 1}, Shader.TileMode.CLAMP));
            c.drawPath(curve, curvePaint);
            c.restore();
        }
        Skin.text(c, "+12 dB", 72, SLIDER_Y - 1, 5.4f, Skin.LABEL, true, false, Skin.RIGHT, 9);
        Skin.text(c, "0 dB", 72, SLIDER_Y + SLIDER_H / 2 - 4.5f, 5.4f, Skin.LABEL, true, false, Skin.RIGHT, 9);
        Skin.text(c, "-12 dB", 72, SLIDER_Y + SLIDER_H - 8, 5.4f, Skin.LABEL, true, false, Skin.RIGHT, 9);
        Skin.fill(c, 74, SLIDER_Y + SLIDER_H / 2 - 0.5f, 182, 1, Skin.SHADOW, 0.7f);
        Skin.text(c, "PREAMP", PREAMP_X + 7, 103, 5.2f, Skin.LABEL, true, false, Skin.CENTER, 9);
        for (int i = 0; i < 10; i++) {
            Skin.text(c, freqLabel(Dsp.BAND_FREQS[i]), BAND_X0 + i * BAND_STEP + 7, 103, 5.2f, Skin.LABEL, true, false, Skin.CENTER, 9);
        }
    }

    private void catmullRom(float[][] p) {
        curve.reset();
        curve.moveTo(p[0][0], p[0][1]);
        int n = p.length;
        for (int i = 0; i < n - 1; i++) {
            float[] p0 = p[Math.max(0, i - 1)], p1 = p[i], p2 = p[i + 1], p3 = p[Math.min(n - 1, i + 2)];
            for (int k = 1; k <= 6; k++) {
                float t = k / 6f, t2 = t * t, t3 = t2 * t;
                float x = 0.5f * (2 * p1[0] + (-p0[0] + p2[0]) * t + (2 * p0[0] - 5 * p1[0] + 4 * p2[0] - p3[0]) * t2
                        + (-p0[0] + 3 * p1[0] - 3 * p2[0] + p3[0]) * t3);
                float y = 0.5f * (2 * p1[1] + (-p0[1] + p2[1]) * t + (2 * p0[1] - 5 * p1[1] + 4 * p2[1] - p3[1]) * t2
                        + (-p0[1] + 3 * p1[1] - 3 * p2[1] + p3[1]) * t3);
                curve.lineTo(x, y);
            }
        }
    }

    private void paintEqSlider(Canvas c, Slider s, float tx, float ty) {
        float cx = s.x + s.w / 2;
        Skin.groove(c, cx - 2, s.y, 4, s.h);
        float mid = s.y + s.h / 2, tyc = ty + s.th / 2;
        if (prefs.eqOn && Math.abs(tyc - mid) > 0.5f) {
            double v = Math.abs(s.value() - 0.5) * 2;
            int col = v < 0.5 ? Skin.ARCH : (v < 0.85 ? Skin.ARCH_LIGHT : Skin.ARCH_PALE);
            Skin.fill(c, cx - 1, Math.min(mid, tyc), 2, Math.abs(tyc - mid), col);
        }
        Skin.thumb(c, tx, ty, s.tw, s.th, s.pressed, prefs.eqOn, true);
    }

    // --------------------------------------------------------------- playlist
    private void drawPlaylist(Canvas c) {
        float h = getHeight() / scale - plY;
        Skin.body(c, Skin.WIDTH, h);
        Skin.titlebar(c, Skin.WIDTH, "WINARCH PLAYLIST", 6, 258);
        float listH = rows * ROW_H + 2;
        Skin.lcd(c, LIST_X, LIST_Y, LIST_W, listH);
        List<Track> tracks = player.playlist.snapshot();
        Track cur = player.playlist.current();
        int vis = trackRows();
        c.save();
        c.clipRect(LIST_X + 1, LIST_Y + 1, LIST_X + LIST_W - 1, LIST_Y + listH - 1);
        for (int i = 0; i < vis; i++) {
            int idx = top + i;
            if (idx >= tracks.size()) break;
            Track t = tracks.get(idx);
            float y = LIST_Y + 1 + i * ROW_H;
            float rx = LIST_X + 1, rw = LIST_W - 2;
            if (player.playlist.isSelected(t)) Skin.fill(c, rx, y, rw, ROW_H, Skin.SEL_BG);
            int color = t == cur ? Skin.LCD_HI : Skin.LCD_TEXT;
            float dw = 0;
            if (t.duration > 0) dw = Skin.text(c, fmt(t.duration), rx + rw - 3, y, 7.0f, color, false, true, Skin.RIGHT, ROW_H);
            Skin.text(c, (idx + 1) + ". " + t.name(), rx + 3, y, 7.4f, color, t == cur, false, Skin.LEFT, rw - dw - 10, 0, ROW_H);
        }
        if (tracks.isEmpty()) {
            Skin.text(c, "Paste a YouTube link above, or ADD MP3 files", LIST_X + LIST_W / 2, LIST_Y + 1 + ROW_H * 1.5f,
                    7, Skin.LABEL, false, false, Skin.CENTER, 12);
        }
        c.restore();

        // scrollbar
        Skin.groove(c, SB_X, LIST_Y, SB_W, listH);
        int n = tracks.size();
        if (n > vis) {
            float th = Math.max(8, listH * vis / (float) n);
            float ty = LIST_Y + (listH - th) * top / (float) (n - vis);
            Skin.bevel(c, SB_X + 1, ty, SB_W - 2, th, Skin.FACE, false);
            Skin.fill(c, SB_X + 2.5f, ty + th / 2 - 0.5f, SB_W - 5, 1, Skin.ARCH);
        }

        // info display
        float by = bottomY() + 7;
        Skin.lcd(c, 130, by, 100, 16);
        double total = player.playlist.totalDuration();
        int sel = player.playlist.selectedCount();
        String line;
        if (sel > 1) line = sel + "/" + n + " SEL  " + fmt(total);
        else line = n + " TRACK" + (n == 1 ? "" : "S") + "  " + (n > 0 ? fmt(total) : "0:00")
                + (n > 0 && player.playlist.anyUnknownDuration() ? "+" : "");
        Skin.text(c, line, 180, by, 6.4f, Skin.LCD_TEXT, true, true, Skin.CENTER, 16);
    }

    // ================================================================= touch
    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (player == null) return true;
        float x = e.getX() / scale, y = e.getY() / scale;
        int panel;
        float py;
        if (y < MAIN_H) {
            panel = MAIN_PANEL;
            py = y;
        } else if (prefs.showEq && y < MAIN_H + EQ_H) {
            panel = EQ_PANEL;
            py = y - MAIN_H;
        } else {
            panel = PL_PANEL;
            py = y - plY;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                host.dropInputFocus();
                downX = e.getX();
                downY = e.getY();
                grab = null;
                listTouch = false;
                listDragging = false;
                longPressed = false;
                if (panel == PL_PANEL && !prefs.showPl) return true;
                for (Ctl c : controls(panel)) {
                    if (c.contains(x, py)) {
                        grab = c;
                        grabPanel = panel;
                        long now = SystemClock.uptimeMillis();
                        if (c instanceof Slider && c == lastTapCtl && now - lastTapTime < 300) {
                            c.doubleTap();
                            lastTapCtl = null;
                            invalidate();
                            grab = null;
                            return true;
                        }
                        lastTapCtl = c;
                        lastTapTime = now;
                        c.down(x, py);
                        invalidate();
                        return true;
                    }
                }
                if (py < 15) return true;                    // title bars
                if (panel == PL_PANEL && x >= LIST_X && x < SB_X + SB_W && py >= LIST_Y && py < LIST_Y + rows * ROW_H + 2) {
                    listTouch = true;
                    scrollAccum = 0;
                    final float fx = e.getX(), fy = e.getY();
                    final int row = (int) ((py - LIST_Y - 1) / ROW_H);
                    longPress = () -> {
                        if (!listTouch || listDragging) return;
                        Track t = trackAtRow(row);
                        if (t != null) {
                            longPressed = true;
                            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                            host.showTrackMenu(t, fx, fy);
                        }
                    };
                    handler.postDelayed(longPress, 500);
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (grab != null) {
                    grab.move(x, py(grabPanel, y));
                    invalidate();
                } else if (listTouch) {
                    float dy = e.getY() - downY;
                    if (!listDragging && Math.abs(dy) > ROW_H * scale * 0.5f) {
                        listDragging = true;
                        handler.removeCallbacks(longPress);
                    }
                    if (listDragging) {
                        float rowPx = ROW_H * scale;
                        int steps = (int) ((dy - scrollAccum) / rowPx);
                        if (steps != 0) {
                            scrollAccum += steps * rowPx;
                            scrollTo(top - steps);
                        }
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
                handler.removeCallbacks(longPress);
                if (grab != null) {
                    grab.up(x, py(grabPanel, y));
                    grab = null;
                    invalidate();
                } else if (listTouch && !listDragging && !longPressed) {
                    int row = (int) ((py - LIST_Y - 1) / ROW_H);
                    if (x >= SB_X) {
                        scrollTo(top + (row < rows / 2 ? -trackRows() : trackRows()));
                    } else {
                        Track t = trackAtRow(row);
                        if (t != null) {
                            player.playlist.selectOnly(t);
                            player.play(t);
                        }
                    }
                }
                listTouch = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(longPress);
                if (grab != null) {
                    grab.pressed = false;
                    if (grab instanceof Slider) ((Slider) grab).dragValue = null;
                    seekPreview = null;
                    grab = null;
                }
                listTouch = false;
                invalidate();
                return true;
            default:
                return true;
        }
    }

    private float py(int panel, float y) {
        return y - panelTop(panel);
    }

    private List<Ctl> controls(int panel) {
        return panel == MAIN_PANEL ? mainCtl : (panel == EQ_PANEL ? eqCtl : plCtl);
    }

    private Track trackAtRow(int row) {
        if (row < 0 || row >= trackRows()) return null;
        return player.playlist.get(top + row);
    }
}
