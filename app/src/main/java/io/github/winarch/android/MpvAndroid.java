package io.github.winarch.android;

import android.content.Context;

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
        mpv.init();
        mpv.addObserver(this);
        mpv.observeProperty("duration", FORMAT_DOUBLE);
        mpv.observeProperty("audio-params/samplerate", FORMAT_INT64);
        mpv.observeProperty("audio-params/channel-count", FORMAT_INT64);
        mpv.observeProperty("audio-bitrate", FORMAT_DOUBLE);
        mpv.observeProperty("media-title", FORMAT_STRING);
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
