package io.github.winarch.core;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;

/** Moves audio from mpv to the speaker, on its own thread.
 *
 *  mpv decodes a track and writes raw PCM into a named pipe (--ao=pcm).
 *  The pump reads the pipe, applies the equalizer etc. (Dsp), computes the
 *  visualizer bars (Spectrum) and writes the sound to the AudioOut.
 *
 *  Time shown = the song time of the audio actually being heard:
 *  offset + frames played since the last flush. At a track start the offset
 *  is the start position; on a seek the queued audio is flushed, the pipe is
 *  emptied (that audio is being skipped, and emptying it unblocks mpv), and
 *  when mpv reports the seek (its SEEK event) the offset becomes the target.
 *  Until the new audio is heard, the display holds the target.
 *
 *  Track boundaries come from mpv's events, not from the pipe: after
 *  newTrack() everything is dropped until trackStart() (mpv's FILE_LOADED),
 *  whether or not mpv reopens the pipe between files. */
public final class PcmPump implements Runnable {
    public interface Source {
        /** Open the pipe for reading; blocks until mpv opens it for writing. */
        InputStream open() throws IOException;
        /** Release a thread blocked in open(). */
        void unblock();
    }

    public interface Listener {
        /** Audio of track generation gen reached the speaker. */
        void onAudioStarted(int gen);
    }

    private static final int CHUNK_FRAMES = 2048;

    private final Source source;
    private final AudioOut out;
    private final Dsp dsp;
    private final Spectrum spectrum = new Spectrum(AudioOut.RATE);
    private final Listener listener;
    private volatile boolean running = true;

    private volatile int gen;               // track generation, bumped by newTrack()
    private volatile boolean discard;       // drop incoming audio (before a seek lands)
    private volatile boolean flushRequested;
    private volatile Double boundary;       // seek target reported by mpv, to apply
    private volatile Double hold;           // display this until the new audio is heard
    private volatile double offset;         // song time of played frame 0
    private volatile long written;          // frames written since the last flush
    private volatile boolean announced;     // audio of this generation was written
    private volatile long lastWrite;        // System.nanoTime() of the last write

    private final ArrayDeque<long[]> specTimes = new ArrayDeque<>();
    private final ArrayDeque<float[]> specBars = new ArrayDeque<>();
    private float[] specCurrent;

    public PcmPump(Source source, AudioOut out, Dsp dsp, Listener listener) {
        this.source = source;
        this.out = out;
        this.dsp = dsp;
        this.listener = listener;
    }

    // ------------------------------------------------------------ control
    /** A new track (or stop): forget everything queued. Returns its generation. */
    public synchronized int newTrack(double startSeconds) {
        gen++;
        announced = false;
        offset = startSeconds;
        hold = startSeconds;
        boundary = null;
        discard = true;          // until trackStart(): drop what is left of the old track
        flushRequested = true;
        return gen;
    }

    /** mpv loaded the new file: what it writes from now on is that track, from start. */
    public synchronized void trackStart(double startSeconds) {
        boundary = startSeconds;
        discard = false;
    }

    public int generation() { return gen; }

    public synchronized void beginSeek(double target) {
        hold = target;
        discard = true;
        flushRequested = true;
    }

    /** mpv reports that it seeked: what it writes from now on starts at target. */
    public synchronized void seekBoundary(double target) {
        boundary = target;
        discard = false;
    }

    public double position() {
        Double h = hold;
        if (h != null) return h;
        return offset + out.playedFrames() / (double) AudioOut.RATE;
    }

    public boolean hasAudio() { return announced; }

    /** Frames written but not heard yet. */
    public long queuedFrames() { return Math.max(0, written - out.playedFrames()); }

    /** Milliseconds since audio was last written. */
    public long idleMillis() { return (System.nanoTime() - lastWrite) / 1_000_000L; }

    /** Bars (0..1) matching what is heard now, or null when there is nothing. */
    public float[] spectrumNow() {
        long played = out.playedFrames();
        synchronized (specTimes) {
            while (!specTimes.isEmpty() && specTimes.peekFirst()[0] <= played) {
                specTimes.pollFirst();
                specCurrent = specBars.pollFirst();
            }
            return specCurrent;
        }
    }

    public void shutdown() {
        running = false;
        source.unblock();
    }

    private void clearSpectrum() {
        synchronized (specTimes) {
            specTimes.clear();
            specBars.clear();
            specCurrent = null;
        }
    }

    // ------------------------------------------------------------- thread
    @Override
    public void run() {
        byte[] raw = new byte[CHUNK_FRAMES * 4];
        short[] pcm = new short[CHUNK_FRAMES * 2];
        while (running) {
            InputStream in;
            try {
                in = source.open();
            } catch (IOException e) {
                sleep(200);
                continue;
            }
            if (!running) break;
            int have = 0;
            try {
                while (running) {
                    int n = in.read(raw, have, raw.length - have);
                    if (n < 0) break;
                    have += n;
                    if (flushRequested) applyFlush();
                    Double b = boundary;
                    if (b != null) {
                        offset = b;
                        boundary = null;
                        hold = null;
                    }
                    if (discard) {
                        have = 0;
                        continue;
                    }
                    int frames = have / 4;
                    if (frames < CHUNK_FRAMES / 2) continue;      // collect a bit more
                    for (int i = 0; i < frames * 2; i++) {
                        pcm[i] = (short) ((raw[2 * i] & 0xff) | (raw[2 * i + 1] << 8));
                    }
                    int rest = have - frames * 4;
                    System.arraycopy(raw, frames * 4, raw, 0, rest);
                    have = rest;

                    dsp.processEq(pcm, frames);
                    analyze(pcm, frames);
                    dsp.applyGain(pcm, frames);
                    if (hold != null && boundary == null && !discard) hold = null;
                    out.write(pcm, frames);
                    written += frames;
                    lastWrite = System.nanoTime();
                    if (!announced) {
                        announced = true;
                        listener.onAudioStarted(gen);
                    }
                }
            } catch (IOException ignored) {
                // pipe closed
            } finally {
                try {
                    in.close();
                } catch (IOException ignored) {
                    // nothing to do
                }
            }
            // mpv closed the pipe; it opens it again for the next file
        }
    }

    private void applyFlush() {
        flushRequested = false;
        out.flush();
        written = 0;
        dsp.reset();
        clearSpectrum();
    }

    private void analyze(short[] pcm, int frames) {
        for (int off = 0; off + Spectrum.N <= frames; off += Spectrum.N) {
            float[] bars = spectrum.analyze(pcm, off);
            synchronized (specTimes) {
                specTimes.addLast(new long[] {written + off + Spectrum.N / 2});
                specBars.addLast(bars);
                while (specTimes.size() > 400) {
                    specTimes.pollFirst();
                    specBars.pollFirst();
                }
            }
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
