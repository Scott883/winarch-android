package io.github.winarch.android;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

import io.github.winarch.core.AudioOut;

/** The speaker: an AudioTrack in streaming mode, 48 kHz stereo 16-bit. */
final class TrackOut implements AudioOut {
    private final AudioTrack track;
    private volatile boolean playing;
    private volatile long base;          // head position right after the last flush

    TrackOut() {
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        int size = Math.max(min * 2, RATE * 4 / 5);           // ~200 ms
        track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build())
                .setBufferSizeInBytes(size)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
    }

    @Override
    public void write(short[] buf, int frames) {
        int off = 0, len = frames * 2;
        while (off < len) {
            int n = track.write(buf, off, len - off);       // blocks while the buffer is full
            if (n <= 0) return;                              // flushed or released
            off += n;
        }
    }

    @Override
    public synchronized void play() {
        playing = true;
        track.play();
    }

    @Override
    public synchronized void pause() {
        playing = false;
        track.pause();
    }

    @Override
    public synchronized void flush() {
        track.pause();
        track.flush();
        base = head();
        if (playing) track.play();
    }

    private long head() {
        return track.getPlaybackHeadPosition() & 0xffffffffL;
    }

    @Override
    public long playedFrames() {
        return Math.max(0, head() - base);
    }

    @Override
    public synchronized void release() {
        playing = false;
        track.release();
    }
}
