package io.github.winarch.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import io.github.winarch.core.Player;
import io.github.winarch.core.Track;

/** Owns the player, so music keeps playing with the screen off or while other
 *  apps are open. Shows the playback notification, answers headset and lock
 *  screen buttons (MediaSession), and handles audio focus (calls, other apps). */
public final class PlayerService extends Service implements Player.Listener {
    static final String ACTION_PLAY_PAUSE = "io.github.winarch.PLAY_PAUSE";
    static final String ACTION_NEXT = "io.github.winarch.NEXT";
    static final String ACTION_PREV = "io.github.winarch.PREV";
    static final String ACTION_STOP = "io.github.winarch.STOP";
    private static final String CHANNEL = "playback";
    private static final int NOTIFICATION_ID = 1;

    Player player;
    Prefs prefs;
    private MpvAndroid mpv;
    private MediaSession session;
    private AudioManager audio;
    private AudioFocusRequest focusRequest;
    private boolean resumeOnFocusGain, foreground, ducked;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Player.Listener> ui = new CopyOnWriteArrayList<>();
    private String lastNotified = "";
    private String startupError;
    private volatile boolean quitting;
    private PowerManager.WakeLock wakeLock;

    final class LocalBinder extends Binder {
        PlayerService service() { return PlayerService.this; }
    }

    private final IBinder binder = new LocalBinder();

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            // headphones unplugged / bluetooth disconnected: pause, like other players
            if (player != null && player.state() == Player.State.PLAYING) player.pause();
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = new Prefs(this);
        try {
            Pipe pipe = new Pipe(getCacheDir());
            mpv = new MpvAndroid(this, pipe.path);
            player = new Player(mpv, new TrackOut(), pipe, new YouTubeResolver(), this::openLocal);
        } catch (Throwable t) {
            startupError = "Could not start the player: " + t;
            return;
        }
        player.setListener(this);
        prefs.apply(player);
        List<Track> saved = prefs.loadPlaylist();
        player.playlist.add(saved);
        int cur = prefs.savedCurrent();
        if (cur >= 0 && cur < saved.size()) player.playlist.setCurrent(saved.get(cur));
        for (Track t : saved) if (t.isYouTube() && (t.title == null || t.title.isEmpty())) player.fetchTitle(t);

        // WinArch processes the audio itself: keep the CPU awake while playing
        wakeLock = ((PowerManager) getSystemService(POWER_SERVICE))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WinArch:playback");
        wakeLock.setReferenceCounted(false);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setOnAudioFocusChangeListener(this::onFocusChange, main)
                .build();

        session = new MediaSession(this, "WinArch");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { player.play(); }
            @Override public void onPause() { player.pause(); }
            @Override public void onSkipToNext() { player.next(false); }
            @Override public void onSkipToPrevious() { player.previous(); }
            @Override public void onStop() { player.stop(); }
            @Override public void onSeekTo(long pos) { player.seek(pos / 1000.0); }
        });
        session.setActive(true);

        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);

        IntentFilter f = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(noisy, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(noisy, f);
    }

    String startupError() { return startupError; }

    /** Local files: mpv cannot open content:// links, so it gets an open file descriptor. */
    private String openLocal(String uri) throws Exception {
        if (!uri.startsWith("content:")) return uri;
        ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(Uri.parse(uri), "r");
        if (pfd == null) throw new Exception("cannot open the file");
        return "fdclose://" + pfd.detachFd();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null && player != null) {
            switch (intent.getAction()) {
                case ACTION_PLAY_PAUSE:
                    if (player.state() == Player.State.PLAYING) player.pause(); else player.play();
                    break;
                case ACTION_NEXT: player.next(false); break;
                case ACTION_PREV: player.previous(); break;
                case ACTION_STOP: player.stop(); break;
                default: break;
            }
        }
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return binder; }

    void addUi(Player.Listener l) { ui.add(l); }
    void removeUi(Player.Listener l) { ui.remove(l); }

    void save() {
        if (player != null) prefs.save(player);
    }

    void quit() {
        quitting = true;
        if (player != null) {
            player.stop();
            save();
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        getSystemService(NotificationManager.class).cancel(NOTIFICATION_ID);
        foreground = false;
        stopSelf();
    }

    // ---------------------------------------------------- Player.Listener
    @Override
    public void onChanged() {
        main.post(this::update);
        for (Player.Listener l : ui) l.onChanged();
    }

    @Override
    public void onError(String message) {
        for (Player.Listener l : ui) l.onError(message);
    }

    private void update() {
        if (quitting) return;
        Player.State st = player.state();
        if (st == Player.State.PLAYING || st == Player.State.LOADING) {
            requestFocus();
            if (!wakeLock.isHeld()) wakeLock.acquire(6 * 3600 * 1000L);
        } else if (wakeLock.isHeld()) {
            wakeLock.release();
        }
        Track t = player.playlist.current();
        String title = t == null ? "WinArch" : t.name();
        int pbState;
        switch (st) {
            case PLAYING: pbState = PlaybackState.STATE_PLAYING; break;
            case PAUSED: pbState = PlaybackState.STATE_PAUSED; break;
            case LOADING: pbState = PlaybackState.STATE_BUFFERING; break;
            default: pbState = PlaybackState.STATE_STOPPED; break;
        }
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                        | PlaybackState.ACTION_STOP | PlaybackState.ACTION_SEEK_TO)
                .setState(pbState, (long) (player.position() * 1000), st == Player.State.PLAYING ? 1f : 0f)
                .build());
        String key = st + "|" + title + "|" + (long) player.duration();
        if (key.equals(lastNotified)) return;
        lastNotified = key;
        session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, t != null && t.isYouTube() ? "YouTube" : "WinArch")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, (long) (Math.max(0, player.duration()) * 1000))
                .build());

        if (st == Player.State.STOPPED) {
            if (foreground) {
                stopForeground(STOP_FOREGROUND_DETACH);
                foreground = false;
            }
            getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, notification(title, st));
            return;
        }
        Notification n = notification(title, st);
        if (!foreground) {
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                } else {
                    startForeground(NOTIFICATION_ID, n);
                }
                foreground = true;
            } catch (RuntimeException e) {
                // Android may refuse while the app is in the background; the notification still shows
                getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, n);
            }
        } else {
            getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, n);
        }
    }

    private PendingIntent action(String a) {
        Intent i = new Intent(this, PlayerService.class).setAction(a);
        return PendingIntent.getService(this, a.hashCode(), i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification notification(String title, Player.State st) {
        boolean playing = st == Player.State.PLAYING || st == Player.State.LOADING;
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String text = st == Player.State.LOADING ? "Loading..." : (st == Player.State.PAUSED ? "Paused"
                : (st == Player.State.STOPPED ? "Stopped" : "Playing"));
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(playing)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_prev), "Previous", action(ACTION_PREV)).build())
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, playing ? R.drawable.ic_pause : R.drawable.ic_play),
                        playing ? "Pause" : "Play", action(ACTION_PLAY_PAUSE)).build())
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_next), "Next", action(ACTION_NEXT)).build())
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stop), "Stop", action(ACTION_STOP)).build())
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2))
                .build();
    }

    // -------------------------------------------------------- audio focus
    private void requestFocus() {
        if (audio != null) audio.requestAudioFocus(focusRequest);
    }

    private void onFocusChange(int change) {
        switch (change) {
            case AudioManager.AUDIOFOCUS_LOSS:
                resumeOnFocusGain = false;
                if (player.state() == Player.State.PLAYING) player.pause();
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:          // a call, a voice message
                resumeOnFocusGain = player.state() == Player.State.PLAYING;
                if (resumeOnFocusGain) player.pause();
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK: // navigation voice etc.
                ducked = true;
                player.setVolume(prefs.volume * 0.4);
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                if (ducked) {
                    ducked = false;
                    player.setVolume(prefs.volume);
                }
                if (resumeOnFocusGain && player.state() == Player.State.PAUSED) player.pause();   // resumes
                resumeOnFocusGain = false;
                break;
            default:
                break;
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        save();
        if (player == null || player.state() != Player.State.PLAYING) quit();
    }

    @Override
    public void onDestroy() {
        save();
        try {
            unregisterReceiver(noisy);
        } catch (IllegalArgumentException ignored) {
            // was not registered
        }
        if (audio != null) audio.abandonAudioFocusRequest(focusRequest);
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (session != null) session.release();
        if (player != null) player.shutdown();
        if (mpv != null) mpv.destroy();
        getSystemService(NotificationManager.class).cancel(NOTIFICATION_ID);
        super.onDestroy();
    }
}
