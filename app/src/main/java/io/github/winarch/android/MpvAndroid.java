package io.github.winarch.android;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.util.Base64;
import java.util.Enumeration;

import dev.jdtech.mpv.MPVLib;
import io.github.winarch.core.AudioOut;
import io.github.winarch.core.Player;

/** libmpv on Android. mpv opens the link or file and decodes it; instead of
 *  playing the sound itself it writes raw PCM into WinArch's pipe (--ao=pcm),
 *  so WinArch's equalizer and visualizer see the audio, exactly as on the PC. */
final class MpvAndroid implements Player.Mpv, MPVLib.EventObserver {
    private static final int FORMAT_STRING = 1, FORMAT_INT64 = 4, FORMAT_DOUBLE = 5;

    private final MPVLib mpv;
    private volatile Player.MpvListener listener;

    // libmpv-android reports END_FILE without its reason, so it is worked out here:
    // a newer "loadfile" or a "stop" means STOP, ending before FILE_LOADED means ERROR,
    // anything else is the natural end of the track (EOF).
    private final Object lock = new Object();
    private long loadsIssued, startsSeen;
    private boolean stopRequested, loaded;

    MpvAndroid(Context ctx, String pipePath) {
        MPVLib lib = MPVLib.create(ctx.getApplicationContext());
        if (lib == null) throw new IllegalStateException("libmpv could not be started");
        mpv = lib;
        String[][] options = {
            {"config", "no"},
            {"vid", "no"},
            {"vo", "null"},
            {"ao", "pcm"},
            {"ao-pcm-file", pipePath},
            {"ao-pcm-waveheader", "no"},
            {"audio-format", "s16"},
            {"audio-samplerate", String.valueOf(AudioOut.RATE)},
            {"audio-channels", "stereo"},
            {"gapless-audio", "no"},
            {"audio-buffer", "0.05"},
            {"idle", "yes"},
            {"keep-open", "no"},
            {"ytdl", "no"},
            {"cache", "yes"},
            {"demuxer-max-bytes", "64MiB"},
            {"demuxer-readahead-secs", "60"},
            {"network-timeout", "30"},
            {"audio-display", "no"},
            {"input-default-bindings", "no"},
            {"save-position-on-quit", "no"},
        };
        for (String[] o : options) mpv.setOptionString(o[0], o[1]);
        // libmpv's network code (libcurl) has no certificate list of its own on
        // Android, so give it the phone's trusted certificates; without this every
        // https link fails with "TLS certificate verification failed".
        String ca = writeCaBundle(ctx);
        if (ca != null) mpv.setOptionString("tls-ca-file", ca);
        mpv.setOptionString("tls-verify", "yes");
        mpv.init();
        mpv.addObserver(this);
        mpv.observeProperty("duration", FORMAT_DOUBLE);
        mpv.observeProperty("audio-params/samplerate", FORMAT_INT64);
        mpv.observeProperty("audio-params/channel-count", FORMAT_INT64);
        mpv.observeProperty("audio-bitrate", FORMAT_DOUBLE);
        mpv.observeProperty("media-title", FORMAT_STRING);
    }

    /** Writes the phone's trusted CA certificates (system and user-added) as one PEM file. */
    private static String writeCaBundle(Context ctx) {
        File out = new File(ctx.getCacheDir(), "cacert.pem");
        File tmp = new File(ctx.getCacheDir(), "cacert.pem.tmp");
        try {
            KeyStore ks = KeyStore.getInstance("AndroidCAStore");
            ks.load(null, null);
            Base64.Encoder b64 = Base64.getMimeEncoder(64, new byte[] {'\n'});
            StringBuilder pem = new StringBuilder(256 * 1024);
            int n = 0;
            for (Enumeration<String> e = ks.aliases(); e.hasMoreElements(); ) {
                Certificate c = ks.getCertificate(e.nextElement());
                if (c == null) continue;
                pem.append("-----BEGIN CERTIFICATE-----\n")
                   .append(b64.encodeToString(c.getEncoded()))
                   .append("\n-----END CERTIFICATE-----\n");
                n++;
            }
            if (n == 0) return null;
            try (FileOutputStream fo = new FileOutputStream(tmp)) {
                fo.write(pem.toString().getBytes(StandardCharsets.US_ASCII));
            }
            if (!tmp.renameTo(out)) return null;
            return out.getAbsolutePath();
        } catch (Exception ex) {
            android.util.Log.w("WinArch", "could not write CA bundle", ex);
            return null;
        }
    }

    @Override public void command(String... args) {
        synchronized (lock) {
            if ("loadfile".equals(args[0])) { loadsIssued++; stopRequested = false; }
            else if ("stop".equals(args[0])) stopRequested = true;
        }
        mpv.command(args);
    }
    @Override public void setPropertyString(String name, String value) { mpv.setPropertyString(name, value); }
    @Override public void setPropertyBoolean(String name, boolean value) { mpv.setPropertyBoolean(name, value); }
    @Override public void setListener(Player.MpvListener l) { listener = l; }

    void destroy() {
        mpv.removeObserver(this);
        mpv.destroy();
    }

    // ------------------------------------------------- MPVLib.EventObserver
    @Override public void event(int eventId) {
        Player.MpvListener l = listener;
        if (eventId == Player.EVENT_END_FILE) {
            int reason;
            synchronized (lock) {
                if (startsSeen < loadsIssued || stopRequested) reason = Player.END_STOP;
                else if (!loaded) reason = Player.END_ERROR;
                else reason = Player.END_EOF;
                loaded = false;
            }
            if (l != null) l.onEndFile(reason, reason == Player.END_ERROR ? -1 : 0);
            return;
        }
        synchronized (lock) {
            if (eventId == Player.EVENT_START_FILE) { startsSeen++; loaded = false; }
            else if (eventId == Player.EVENT_FILE_LOADED) loaded = true;
        }
        if (l != null) l.onEvent(eventId);
    }

    @Override public void eventProperty(String property) { }

    @Override public void eventProperty(String property, long value) { prop(property, value); }

    @Override public void eventProperty(String property, double value) { prop(property, value); }

    @Override public void eventProperty(String property, boolean value) { prop(property, value); }

    @Override public void eventProperty(String property, String value) { prop(property, value); }

    private void prop(String name, Object value) {
        Player.MpvListener l = listener;
        if (l != null) l.onProperty(name, value);
    }
}
