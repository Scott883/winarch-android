package io.github.winarch.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** WinArch's player: playlist, transport, YouTube resolving, and the glue
 *  between mpv (decoding) and the PcmPump (sound + visualizer).
 *  Plain Java with no Android classes, so it can be tested on a PC with the
 *  real mpv; the Android app supplies the Mpv, AudioOut and Resolver. */
public final class Player implements PcmPump.Listener {

    // ---------------------------------------------------------- plug-ins
    public interface Mpv {
        void command(String... args);
        void setPropertyString(String name, String value);
        void setPropertyBoolean(String name, boolean value);
        void setListener(MpvListener listener);
    }

    /** mpv event ids and end-file reasons (same numbers as libmpv). */
    public static final int EVENT_START_FILE = 6, EVENT_END_FILE = 7, EVENT_FILE_LOADED = 8,
            EVENT_SEEK = 20, EVENT_PLAYBACK_RESTART = 21;
    public static final int END_EOF = 0, END_STOP = 2, END_QUIT = 3, END_ERROR = 4;

    public interface MpvListener {
        void onEvent(int id);
        void onEndFile(int reason, int error);
        /** value is a String, Long, Double or Boolean. */
        void onProperty(String name, Object value);
    }

    /** A YouTube link turned into a playable audio stream. */
    public static final class Resolved {
        public String streamUrl;
        public String title;
        public double duration;      // seconds, <= 0 if unknown
        public String userAgent;     // HTTP user agent the stream needs, or null
        public int bitrateKbps;
        long time = System.currentTimeMillis();
    }

    public interface Resolver {
        /** Blocking network call; throws with a readable message on failure. */
        Resolved resolve(String youtubeUrl) throws Exception;
    }

    /** Turns a local track uri into something mpv can open (Android: fdclose://N). */
    public interface Opener {
        String open(String uri) throws Exception;
    }

    public interface Listener {
        void onChanged();
        void onError(String message);
    }

    public enum State { STOPPED, LOADING, PLAYING, PAUSED }

    public static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0";

    // -------------------------------------------------------------- state
    public final Playlist playlist = new Playlist();
    public final Dsp dsp = new Dsp(AudioOut.RATE);

    private final Mpv mpv;
    private final AudioOut out;
    private final PcmPump pump;
    private final Resolver resolver;
    private final Opener opener;
    private Listener listener;

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    /** Every mpv call goes through this one thread, in order. libmpv's calls wait
     *  until mpv has done them, which can take a moment while it writes audio. */
    private final ExecutorService mpvThread = Executors.newSingleThreadExecutor();
    private final ExecutorService titles = Executors.newFixedThreadPool(3);
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private final Map<String, Resolved> cache = new ConcurrentHashMap<>();
    private static final long CACHE_MS = 4L * 3600 * 1000;     // YouTube stream links expire

    private volatile State state = State.STOPPED;
    private int loadGen;                 // bumps on every play/stop
    private int pumpGen;                 // pump generation of the current track
    private boolean eofSeen;
    private Double pendingSeek;
    private String loadedTarget, loadedAgent;
    private Double pendingStart;          // waiting for FILE_LOADED: start position
    private int errorStreak;
    private final List<Track> history = new ArrayList<>();
    private final Set<Track> played = Collections.newSetFromMap(new IdentityHashMap<>());

    public volatile boolean shuffle, repeat;
    private volatile double duration = -1;
    public volatile int bitrateKbps, sampleRate, channels;

    public Player(Mpv mpv, AudioOut out, PcmPump.Source pipe, Resolver resolver, Opener opener) {
        this.mpv = mpv;
        this.out = out;
        this.resolver = resolver;
        this.opener = opener;
        this.pump = new PcmPump(pipe, out, dsp, this);
        Thread t = new Thread(pump, "winarch-pcm");
        t.setPriority(Thread.MAX_PRIORITY);
        t.setDaemon(true);
        t.start();
        mpv.setListener(new MpvListener() {
            @Override public void onEvent(int id) { onMpvEvent(id); }
            @Override public void onEndFile(int reason, int error) { onMpvEndFile(reason, error); }
            @Override public void onProperty(String name, Object value) { onMpvProperty(name, value); }
        });
    }

    public void setListener(Listener l) { listener = l; }

    private void mpvCall(Runnable r) {
        try {
            mpvThread.execute(r);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // shutting down
        }
    }

    private void changed() {
        Listener l = listener;
        if (l != null) l.onChanged();
    }

    private void error(String msg) {
        Listener l = listener;
        if (l != null) l.onError(msg);
    }

    // ------------------------------------------------------------ queries
    public State state() { return state; }

    public double position() {
        if (state == State.STOPPED) return 0;
        double p = Math.max(0, pump.position());
        double d = duration();
        return d > 0 ? Math.min(p, d) : p;
    }

    public double duration() {
        if (state == State.STOPPED) return -1;
        if (duration > 0) return duration;
        Track t = playlist.current();
        return t != null ? t.duration : -1;
    }

    public boolean canSeek() {
        return (state == State.PLAYING || state == State.PAUSED) && duration() > 0;
    }

    public float[] spectrum() {
        return state == State.PLAYING || state == State.PAUSED ? pump.spectrumNow() : null;
    }

    // ------------------------------------------------------------ playlist
    /** Add every YouTube link found in text. Returns how many (0 = no link). */
    public int addLinks(String text, boolean play) {
        List<String> links = Links.extract(text);
        if (links.isEmpty()) return 0;
        List<Track> list = new ArrayList<>();
        for (String u : links) {
            Track t = new Track(u, null, -1);
            t.loading = true;
            list.add(t);
        }
        playlist.add(list);
        for (Track t : list) fetchTitle(t);
        if (play) play(list.get(0));
        changed();
        return list.size();
    }

    public void addLocal(List<Track> list, boolean play) {
        if (list.isEmpty()) return;
        playlist.add(list);
        if (play) play(list.get(0));
        changed();
    }

    /** Look up title and duration of a YouTube track in the background. */
    public void fetchTitle(final Track t) {
        t.loading = true;
        titles.submit(() -> {
            try {
                Resolved r = resolveCached(t.uri);
                if (r.title != null && !r.title.isEmpty()) t.title = r.title;
                if (r.duration > 0) t.duration = r.duration;
            } catch (Exception e) {
                // keep "YouTube video [id]"; playing it will show the error
            } finally {
                t.loading = false;
                changed();
            }
        });
    }

    private Resolved resolveCached(String url) throws Exception {
        Resolved r = cache.get(url);
        if (r != null && System.currentTimeMillis() - r.time < CACHE_MS) return r;
        r = resolver.resolve(url);
        cache.put(url, r);
        return r;
    }

    // ----------------------------------------------------------- transport
    public synchronized void play(final Track t) {
        if (t == null) return;
        final int gen = ++loadGen;
        playlist.setCurrent(t);
        if (history.isEmpty() || history.get(history.size() - 1) != t) history.add(t);
        if (history.size() > 500) history.remove(0);
        played.add(t);
        state = State.LOADING;
        duration = -1;
        bitrateKbps = sampleRate = channels = 0;
        eofSeen = false;
        pendingSeek = null;
        pendingStart = 0.0;
        pumpGen = pump.newTrack(0);
        out.play();
        changed();
        loader.submit(() -> {
            String target;
            String agent = DEFAULT_USER_AGENT;
            try {
                if (t.isYouTube()) {
                    Resolved r = resolveCached(t.uri);
                    if (r.title != null && !r.title.isEmpty()) t.title = r.title;
                    if (r.duration > 0) t.duration = r.duration;
                    if (r.bitrateKbps > 0) bitrateKbps = r.bitrateKbps;
                    target = r.streamUrl;
                    if (r.userAgent != null && !r.userAgent.isEmpty()) agent = r.userAgent;
                } else {
                    target = opener.open(t.uri);
                }
            } catch (Exception e) {
                cache.remove(t.uri);
                failed(gen, t, e.getMessage() != null ? e.getMessage() : e.toString());
                return;
            }
            synchronized (Player.this) {
                if (gen != loadGen) return;          // something else was chosen meanwhile
                loadedTarget = target;
                loadedAgent = agent;
                final String ua = agent;
                mpvCall(() -> {
                    mpv.setPropertyString("user-agent", ua);
                    mpv.setPropertyString("start", "none");
                    mpv.setPropertyBoolean("pause", false);
                    mpv.command("loadfile", target, "replace");
                });
            }
        });
    }

    private void failed(int gen, Track t, String message) {
        synchronized (this) {
            if (gen != loadGen) return;
            state = State.STOPPED;
            pump.newTrack(0);
            errorStreak++;
        }
        error(t.name() + ": " + message);
        changed();
        if (errorStreak < playlist.size()) {
            timer.schedule(() -> {
                synchronized (Player.this) {
                    if (gen != loadGen || state != State.STOPPED) return;
                }
                next(true);
            }, 2, TimeUnit.SECONDS);
        } else {
            errorStreak = 0;
        }
    }

    /** Play button: resume, or start the current / selected / first track. */
    public void play() {
        if (state == State.PAUSED) {
            resume();
            return;
        }
        Track t = playlist.current();
        if (t == null || playlist.indexOf(t) < 0) t = playlist.get(0);
        if (t != null) play(t);
    }

    public synchronized void pause() {
        if (state == State.PLAYING) {
            out.pause();
            mpvCall(() -> mpv.setPropertyBoolean("pause", true));
            state = State.PAUSED;
            changed();
        } else if (state == State.PAUSED) {
            resume();
        }
    }

    private synchronized void resume() {
        if (state != State.PAUSED) return;
        out.play();
        if (pendingSeek == null) mpvCall(() -> mpv.setPropertyBoolean("pause", false));
        state = State.PLAYING;
        changed();
    }

    public synchronized void stop() {
        loadGen++;
        pendingSeek = null;
        mpvCall(() -> mpv.command("stop"));
        pump.newTrack(0);
        state = State.STOPPED;
        changed();
    }

    public synchronized void seek(double seconds) {
        if (!canSeek()) return;
        double target = Math.max(0, Math.min(seconds, duration() - 0.5));
        pendingSeek = target;
        pump.beginSeek(target);           // starts emptying the pipe, so mpv is not stuck writing
        final String pos = String.format(java.util.Locale.ROOT, "%.3f", target);
        // mpv is paused while seeking, so it cannot race on to the end of the file;
        // it is resumed when it reports the seek (onMpvEvent)
        mpvCall(() -> {
            mpv.setPropertyBoolean("pause", true);
            mpv.command("seek", pos, "absolute+exact");
        });
        changed();
    }

    public void seekRelative(double delta) {
        if (canSeek()) seek(position() + delta);
    }

    public boolean next(boolean auto) {
        Track t = playlist.next(shuffle, repeat, played, auto);
        if (t != null) {
            play(t);
            return true;
        }
        if (auto) stop();
        return false;
    }

    public void previous() {
        if (shuffle) {
            synchronized (this) {
                if (history.size() >= 2) {
                    history.remove(history.size() - 1);
                    Track t = history.remove(history.size() - 1);
                    if (playlist.indexOf(t) >= 0) {
                        play(t);
                        return;
                    }
                }
            }
        }
        play(playlist.previous());
    }

    // -------------------------------------------------------- mpv events
    private void onMpvEvent(int id) {
        synchronized (this) {
            if (id == EVENT_FILE_LOADED && pendingStart != null) {
                pump.trackStart(pendingStart);
                pendingStart = null;
            }
            if (id == EVENT_SEEK && pendingSeek != null) {
                pump.seekBoundary(pendingSeek);
                pendingSeek = null;
                if (state == State.PLAYING || state == State.LOADING) {
                    mpvCall(() -> mpv.setPropertyBoolean("pause", false));
                }
            }
        }
    }

    private void onMpvEndFile(int reason, int error) {
        boolean advance = false;
        String err = null;
        int gen;
        Track t;
        synchronized (this) {
            gen = loadGen;
            t = playlist.current();
            if (state == State.STOPPED) return;
            if (reason == END_EOF && pendingSeek != null && loadedTarget != null) {
                // mpv reached the end before it got to the seek: open again at the target
                final double at = pendingSeek;
                final String target = loadedTarget, ua = loadedAgent;
                pendingSeek = null;
                pendingStart = at;
                pumpGen = pump.newTrack(at);
                mpvCall(() -> {
                    mpv.setPropertyString("user-agent", ua == null ? DEFAULT_USER_AGENT : ua);
                    mpv.setPropertyString("start", String.format(java.util.Locale.ROOT, "%.3f", at));
                    mpv.setPropertyBoolean("pause", state == State.PAUSED);
                    mpv.command("loadfile", target, "replace");
                });
                return;
            }
            if (reason == END_EOF) {
                eofSeen = true;
                if (!pump.hasAudio() || pump.generation() != pumpGen) {
                    advance = true;               // no audio at all: nothing to wait for
                } else {
                    watchDrain(gen);              // move on once the rest has been heard
                }
            } else if (reason == END_ERROR) {
                err = "could not play (mpv error " + error + ")";
            }
        }
        if (err != null && t != null) {
            cache.remove(t.uri);
            failed(gen, t, err);
        } else if (advance) {
            errorStreak = 0;
            next(true);
        }
    }

    private void onMpvProperty(String name, Object value) {
        if ("duration".equals(name) && value instanceof Double) {
            double d = (Double) value;
            duration = d;
            Track t = playlist.current();
            if (t != null && d > 0) t.duration = d;
        } else if ("audio-params/samplerate".equals(name) && value instanceof Long) {
            sampleRate = (int) (long) (Long) value;
        } else if ("audio-params/channel-count".equals(name) && value instanceof Long) {
            channels = (int) (long) (Long) value;
        } else if ("audio-bitrate".equals(name) && value instanceof Double) {
            int k = (int) Math.round((Double) value / 1000.0);
            if (k > 0) bitrateKbps = k;
        } else if ("media-title".equals(name) && value instanceof String) {
            Track t = playlist.current();
            String s = (String) value;
            String base = t == null ? "" : t.uri.substring(t.uri.lastIndexOf('/') + 1);
            if (t != null && !t.isYouTube() && !s.isEmpty() && !s.contains("://")
                    && !s.startsWith("fdclose") && !s.matches("\\d+") && !s.equals(base)
                    && !s.equals(t.name()) && !s.equals(base.replaceFirst("\\.[^.]*$", ""))) {
                t.title = s;                 // local file: tag title
            }
        } else {
            return;
        }
        changed();
    }

    /** After the end of a file: wait until everything written has been heard. */
    private void watchDrain(final int gen) {
        timer.schedule(new Runnable() {
            @Override public void run() {
                synchronized (Player.this) {
                    if (gen != loadGen || !eofSeen || state == State.STOPPED) return;
                    if (state == State.PAUSED || pump.queuedFrames() > 0 || pump.idleMillis() < 200) {
                        timer.schedule(this, 50, TimeUnit.MILLISECONDS);
                        return;
                    }
                }
                errorStreak = 0;
                next(true);
            }
        }, 50, TimeUnit.MILLISECONDS);
    }

    // ------------------------------------------------------- pump events
    @Override
    public void onAudioStarted(int gen) {
        synchronized (this) {
            if (gen != pumpGen || state != State.LOADING) return;
            state = State.PLAYING;
            errorStreak = 0;
        }
        changed();
    }


    // ----------------------------------------------------------- settings
    public void setVolume(double v) { dsp.setVolume(v); }
    public void setBalance(double b) { dsp.setBalance(b); }
    public void setEq(boolean on, double preamp, double[] bands) { dsp.setEq(on, preamp, bands); }

    public void shutdown() {
        stop();
        pump.shutdown();
        loader.shutdownNow();
        mpvThread.shutdown();
        titles.shutdownNow();
        timer.shutdownNow();
        out.release();
    }
}
