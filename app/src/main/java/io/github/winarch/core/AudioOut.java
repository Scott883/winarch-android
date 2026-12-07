package io.github.winarch.core;

/** Where the processed audio goes: Android's AudioTrack in the app, a
 *  simulated real-time output in tests. 48 kHz, stereo, 16-bit. */
public interface AudioOut {
    int RATE = 48000;

    /** Write interleaved stereo frames; blocks while the output buffer is full. */
    void write(short[] buf, int frames);

    void play();

    void pause();

    /** Throw away everything queued but not yet heard; keeps the paused/playing state. */
    void flush();

    /** Frames actually played since the last flush. */
    long playedFrames();

    void release();
}
