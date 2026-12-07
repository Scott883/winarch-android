package io.github.winarch.android;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;

/** The default "Arch" skin: palette and drawing primitives, ported from the
 *  desktop version. Everything is drawn in skin pixels (the main window is
 *  275 x 116) on a canvas scaled to the screen width. */
final class Skin {
    private Skin() {}

    static final int ARCH = Color.rgb(0x17, 0x93, 0xD1);        // Arch Linux logo blue
    static final int ARCH_LIGHT = Color.rgb(0x5E, 0xC0, 0xF0);
    static final int ARCH_PALE = Color.rgb(0xC4, 0xEA, 0xFC);
    static final int ARCH_DARK = Color.rgb(0x0E, 0x65, 0x97);
    static final int ARCH_DEEP = Color.rgb(0x08, 0x40, 0x5F);
    static final int BODY_TOP = Color.rgb(0x35, 0x3C, 0x46);
    static final int BODY_BOTTOM = Color.rgb(0x22, 0x27, 0x2E);
    static final int HILITE = Color.rgb(0x56, 0x61, 0x6E);
    static final int SHADOW = Color.rgb(0x0E, 0x11, 0x14);
    static final int EDGE = Color.rgb(0x07, 0x09, 0x0B);
    static final int FACE = Color.rgb(0x3C, 0x45, 0x50);
    static final int FACE_DOWN = Color.rgb(0x26, 0x2C, 0x33);
    static final int THUMB = Color.rgb(0x4C, 0x57, 0x64);
    static final int GROOVE = Color.rgb(0x14, 0x18, 0x1C);
    static final int ICON = Color.rgb(0xD3, 0xDC, 0xE5);
    static final int LABEL = Color.rgb(0x8A, 0x9C, 0xAE);
    static final int LED_OFF = Color.rgb(0x1C, 0x2A, 0x35);
    static final int LCD_BG = Color.rgb(0x03, 0x07, 0x0A);
    static final int LCD_GHOST = Color.rgb(0x0B, 0x22, 0x32);
    static final int LCD_TEXT = Color.rgb(0x2F, 0xA6, 0xE0);
    static final int LCD_HI = Color.rgb(0xEA, 0xF7, 0xFF);
    static final int SEL_BG = Color.rgb(0x0C, 0x4B, 0x6E);
    static final int WHITE = Color.WHITE;

    static final float WIDTH = 275f;
    static final int LEFT = 0, CENTER = 1, RIGHT = 2;

    private static final Paint FILL = new Paint();
    private static final Paint TEXT = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private static final Paint STROKE = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Path PATH = new Path();
    private static final Typeface SANS = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL);
    private static final Typeface SANS_BOLD = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);
    private static final Typeface MONO = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL);
    private static final Typeface MONO_BOLD = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);
    private static final Paint.FontMetrics FM = new Paint.FontMetrics();

    static {
        FILL.setStyle(Paint.Style.FILL);
        STROKE.setStyle(Paint.Style.STROKE);
        STROKE.setStrokeCap(Paint.Cap.ROUND);
    }

    static int alpha(int color, float a) {
        return Color.argb(Math.round(a * 255), Color.red(color), Color.green(color), Color.blue(color));
    }

    // ------------------------------------------------------------- shapes
    static void fill(Canvas c, float x, float y, float w, float h, int color) {
        FILL.setShader(null);
        FILL.setColor(color);
        c.drawRect(x, y, x + w, y + h, FILL);
    }

    static void fill(Canvas c, float x, float y, float w, float h, int color, float a) {
        fill(c, x, y, w, h, alpha(color, a));
    }

    static void vgradient(Canvas c, float x, float y, float w, float h, int[] colors, float[] stops) {
        FILL.setShader(new LinearGradient(0, y, 0, y + h, colors, stops, Shader.TileMode.CLAMP));
        c.drawRect(x, y, x + w, y + h, FILL);
        FILL.setShader(null);
    }

    static void hgradient(Canvas c, float x, float y, float w, float h, int[] colors, float[] stops) {
        FILL.setShader(new LinearGradient(x, 0, x + w, 0, colors, stops, Shader.TileMode.CLAMP));
        c.drawRect(x, y, x + w, y + h, FILL);
        FILL.setShader(null);
    }

    static void bevel(Canvas c, float x, float y, float w, float h, int face, boolean sunken) {
        fill(c, x, y, w, h, face);
        int tl = sunken ? SHADOW : HILITE, br = sunken ? HILITE : SHADOW;
        fill(c, x, y, w, 1, tl);
        fill(c, x, y, 1, h, tl);
        fill(c, x, y + h - 1, w, 1, br);
        fill(c, x + w - 1, y, 1, h, br);
    }

    static void groove(Canvas c, float x, float y, float w, float h) {
        bevel(c, x, y, w, h, GROOVE, true);
    }

    /** A sunken black display. */
    static void lcd(Canvas c, float x, float y, float w, float h) {
        fill(c, x, y, w, h, SHADOW);
        fill(c, x + 1, y + h - 1, w - 1, 1, HILITE);
        fill(c, x + w - 1, y + 1, 1, h - 1, HILITE);
        fill(c, x + 1, y + 1, w - 2, h - 2, LCD_BG);
    }

    /** Brushed dark-metal panel with a 1px frame. */
    static void body(Canvas c, float w, float h) {
        vgradient(c, 0, 0, w, h, new int[] {BODY_TOP, BODY_BOTTOM}, null);
        FILL.setColor(alpha(WHITE, 0.022f));
        for (int yy = 0; yy < (int) h; yy += 2) c.drawRect(0, yy, w, yy + 1, FILL);
        fill(c, 0, 0, w, 1, HILITE);
        fill(c, 0, 0, 1, h, HILITE);
        fill(c, 0, h - 1, w, 1, EDGE);
        fill(c, w - 1, 0, 1, h, EDGE);
    }

    static void titlebar(Canvas c, float w, String title, float ridgeFrom, float ridgeTo) {
        float h = 14;
        vgradient(c, 1, 1, w - 2, h - 1, new int[] {ARCH, ARCH_DARK, ARCH_DEEP}, new float[] {0, 0.5f, 1});
        fill(c, 1, h, w - 2, 1, SHADOW);
        float tw = textWidth(title, 6.5f, true, false, 1.2f);
        float cx = w / 2f;
        float[][] gaps = {{ridgeFrom, cx - tw / 2 - 5}, {cx + tw / 2 + 5, ridgeTo}};
        for (float[] g : gaps) {
            if (g[1] - g[0] < 4) continue;
            for (int yy : new int[] {4, 7, 10}) {
                fill(c, g[0], yy, g[1] - g[0], 1, ARCH_LIGHT, 0.55f);
                fill(c, g[0], yy + 1, g[1] - g[0], 1, ARCH_DEEP, 0.8f);
            }
        }
        text(c, title, cx, 0, 6.5f, WHITE, true, false, CENTER, -1, 1.2f, h);
    }

    // --------------------------------------------------------------- text
    private static void setFont(float size, boolean bold, boolean mono, float spacing) {
        TEXT.setTypeface(mono ? (bold ? MONO_BOLD : MONO) : (bold ? SANS_BOLD : SANS));
        TEXT.setTextSize(size);
        TEXT.setLetterSpacing(spacing != 0 ? spacing / size : 0f);
    }

    static float textWidth(String s, float size, boolean bold, boolean mono, float spacing) {
        setFont(size, bold, mono, spacing);
        return TEXT.measureText(s);
    }

    /** Draw text; returns its width. vbox > 0 centres it vertically in a box of
     *  that height starting at y. width > 0 cuts long text with "...". */
    static float text(Canvas c, String s, float x, float y, float size, int color, boolean bold,
                      boolean mono, int align, float width, float spacing, float vbox) {
        setFont(size, bold, mono, spacing);
        if (width > 0 && TEXT.measureText(s) > width) s = ellipsize(s, width);
        float tw = TEXT.measureText(s);
        if (align == CENTER) x -= tw / 2;
        else if (align == RIGHT) x -= tw;
        TEXT.getFontMetrics(FM);
        float th = FM.descent - FM.ascent;
        float top = vbox > 0 ? y + (vbox - th) / 2 : y;
        TEXT.setColor(color);
        c.drawText(s, x, top - FM.ascent, TEXT);
        return tw;
    }

    static float text(Canvas c, String s, float x, float y, float size, int color, boolean bold,
                      boolean mono, int align, float vbox) {
        return text(c, s, x, y, size, color, bold, mono, align, -1, 0, vbox);
    }

    private static String ellipsize(String s, float width) {
        float dots = TEXT.measureText("…");
        int lo = 0, hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (TEXT.measureText(s, 0, mid) + dots <= width) lo = mid; else hi = mid - 1;
        }
        return s.substring(0, lo) + "…";
    }

    // ---------------------------------------------- seven segment digits
    private static final String[] SEGMENTS = {
        "abcdef", "bc", "abged", "abgcd", "fgbc", "afgcd", "afgedc", "abc", "abcdefg", "abcdfg"};

    static void sevenSeg(Canvas c, char ch, float x, float y, int on, int ghost) {
        String lit = ch >= '0' && ch <= '9' ? SEGMENTS[ch - '0'] : (ch == '-' ? "g" : "");
        float w = 9, h = 13, t = 1.7f, gap = 0.35f;
        float mid = y + h / 2, vlen = h / 2 - t - 2 * gap;
        char[] names = {'a', 'g', 'd', 'f', 'b', 'e', 'c'};
        float[][] r = {
            {x + t * 0.6f, y, w - 1.2f * t, t},
            {x + t * 0.6f, mid - t / 2, w - 1.2f * t, t},
            {x + t * 0.6f, y + h - t, w - 1.2f * t, t},
            {x, y + t / 2 + gap + t / 2, t, vlen},
            {x + w - t, y + t + gap, t, vlen},
            {x, mid + t / 2 + gap, t, vlen},
            {x + w - t, mid + t / 2 + gap, t, vlen}};
        for (int i = 0; i < 7; i++) {
            if (lit.indexOf(names[i]) >= 0) fill(c, r[i][0], r[i][1], r[i][2], r[i][3], on);
            else if (ghost != 0) fill(c, r[i][0], r[i][1], r[i][2], r[i][3], ghost);
        }
    }

    // -------------------------------------------------------------- icons
    private static void poly(float... pts) {
        PATH.moveTo(pts[0], pts[1]);
        for (int i = 2; i < pts.length; i += 2) PATH.lineTo(pts[i], pts[i + 1]);
        PATH.close();
    }

    static void icon(Canvas c, String name, float cx, float cy, int color, float s) {
        FILL.setShader(null);
        FILL.setColor(color);
        FILL.setAntiAlias(true);
        PATH.reset();
        switch (name) {
            case "play":
                poly(cx - 3 * s, cy - 4 * s, cx + 4 * s, cy, cx - 3 * s, cy + 4 * s);
                c.drawPath(PATH, FILL);
                break;
            case "pause":
                c.drawRect(cx - 3.5f * s, cy - 4 * s, cx - 0.9f * s, cy + 4 * s, FILL);
                c.drawRect(cx + 0.9f * s, cy - 4 * s, cx + 3.5f * s, cy + 4 * s, FILL);
                break;
            case "stop":
                c.drawRect(cx - 3.5f * s, cy - 3.5f * s, cx + 3.5f * s, cy + 3.5f * s, FILL);
                break;
            case "prev":
            case "next": {
                int d = name.equals("prev") ? -1 : 1;
                poly(cx - 4.5f * d, cy - 4, cx - 0.5f * d, cy, cx - 4.5f * d, cy + 4);
                poly(cx - 0.5f * d, cy - 4, cx + 3.5f * d, cy, cx - 0.5f * d, cy + 4);
                c.drawPath(PATH, FILL);
                float bx = d > 0 ? cx + 3.5f : cx - 5f;
                c.drawRect(bx, cy - 4, bx + 1.5f, cy + 4, FILL);
                break;
            }
            case "eject":
                poly(cx - 4, cy + 0.5f, cx, cy - 4, cx + 4, cy + 0.5f);
                c.drawPath(PATH, FILL);
                c.drawRect(cx - 4, cy + 2, cx + 4, cy + 3.6f, FILL);
                break;
            case "close":
                STROKE.setColor(color);
                STROKE.setStrokeWidth(1.3f);
                c.drawLine(cx - 2.5f, cy - 2.5f, cx + 2.5f, cy + 2.5f, STROKE);
                c.drawLine(cx + 2.5f, cy - 2.5f, cx - 2.5f, cy + 2.5f, STROKE);
                break;
            case "min":
                c.drawRect(cx - 2.5f, cy + 1.5f, cx + 2.5f, cy + 2.9f, FILL);
                break;
            case "menu":
                for (float dy : new float[] {-2.5f, -0.3f, 1.9f}) c.drawRect(cx - 2.5f, cy + dy, cx + 2.5f, cy + dy + 1, FILL);
                break;
            default:
                break;
        }
        FILL.setAntiAlias(false);
    }

    /** WinArch mark: three rising equalizer bars on a dark tile. */
    static void logo(Canvas c, float x, float y, float w, float h) {
        fill(c, x, y, w, h, SHADOW);
        vgradient(c, x + 1, y + 1, w - 2, h - 2, new int[] {Color.rgb(0x1B, 0x21, 0x29), Color.rgb(0x0B, 0x0E, 0x12)}, null);
        float bw = (w - 8) / 3f;
        float[] fr = {0.45f, 0.7f, 1f};
        for (int i = 0; i < 3; i++) {
            float bh = (h - 6) * fr[i], bx = x + 3 + i * (bw + 1);
            vgradient(c, bx, y + h - 3 - bh, bw, bh, new int[] {ARCH_PALE, ARCH, ARCH_DEEP}, new float[] {0, 0.35f, 1});
        }
    }

    // ------------------------------------------------- composite controls
    /** lit: -1 no LED, 0 off, 1 on. */
    static void button(Canvas c, float x, float y, float w, float h, boolean pressed, String icon,
                       String label, int lit, float labelSize) {
        bevel(c, x, y, w, h, pressed ? FACE_DOWN : FACE, pressed);
        if (!pressed) fill(c, x + 1, y + 1, w - 2, (h - 2) / 2, WHITE, 0.045f);
        float off = pressed ? 0.6f : 0f;
        int fg = ICON;
        float lx = x, lw = w;
        if (lit >= 0) {
            fill(c, x + 3 + off, y + (h - 3) / 2 + off, 3, 3, lit == 1 ? ARCH_LIGHT : LED_OFF);
            if (lit == 1) fill(c, x + 2 + off, y + (h - 5) / 2 + off, 5, 5, ARCH, 0.35f);
            lx = x + 6;
            lw = w - 6;
            fg = lit == 1 ? ARCH_PALE : LABEL;
        }
        if (icon != null) icon(c, icon, x + w / 2 + off, y + h / 2 + off, fg, 1f);
        if (label != null) text(c, label, lx + lw / 2 + off, y + off, labelSize, fg, true, false, CENTER, -1, 0.3f, h);
    }

    static void titleButton(Canvas c, float x, float y, float w, float h, boolean pressed, String name) {
        bevel(c, x, y, w, h, pressed ? FACE_DOWN : ARCH_DEEP, pressed);
        icon(c, name, x + w / 2, y + h / 2, ICON, 1f);
    }

    static void thumb(Canvas c, float x, float y, float w, float h, boolean pressed, boolean accent, boolean vertical) {
        bevel(c, x, y, w, h, pressed ? FACE_DOWN : THUMB, false);
        fill(c, x + 1, y + 1, w - 2, 1, WHITE, 0.12f);
        if (accent) {
            int col = pressed ? ARCH_LIGHT : ARCH;
            if (vertical) fill(c, x + 2, y + h / 2 - 0.75f, w - 4, 1.5f, col);
            else fill(c, x + w / 2 - 0.75f, y + 2, 1.5f, h - 4, col);
        }
    }
}
