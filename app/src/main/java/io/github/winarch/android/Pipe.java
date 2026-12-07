package io.github.winarch.android;

import android.system.ErrnoException;
import android.system.Os;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

import io.github.winarch.core.PcmPump;

/** The named pipe mpv writes its decoded audio into. */
final class Pipe implements PcmPump.Source {
    final String path;

    Pipe(File dir) throws ErrnoException {
        File f = new File(dir, "winarch-pcm.fifo");
        //noinspection ResultOfMethodCallIgnored
        f.delete();
        Os.mkfifo(f.getPath(), 0600);
        path = f.getPath();
    }

    @Override
    public InputStream open() throws IOException {
        return new FileInputStream(path);      // waits until mpv opens it
    }

    @Override
    public void unblock() {
        new Thread(() -> {
            try {
                new FileOutputStream(path).close();
            } catch (IOException ignored) {
                // nobody was waiting
            }
        }).start();
    }
}
