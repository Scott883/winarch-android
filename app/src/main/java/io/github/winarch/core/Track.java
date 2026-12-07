package io.github.winarch.core;

/** One playlist entry: a YouTube link or a local audio file (content:// or file path). */
public final class Track {
    public final String uri;
    public volatile String title;        // null until known
    public volatile double duration;     // seconds, <= 0 when unknown
    public volatile boolean loading;     // YouTube title lookup in progress

    public Track(String uri, String title, double duration) {
        this.uri = uri;
        this.title = title;
        this.duration = duration;
    }

    public boolean isYouTube() {
        return Links.isYouTube(uri);
    }

    /** What the playlist shows. */
    public String name() {
        if (title != null && !title.isEmpty()) return title;
        String id = Links.videoId(uri);
        if (id != null) return loading ? "Loading title... [" + id + "]" : "YouTube video [" + id + "]";
        String s = uri;
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf("%2F"));
        if (slash >= 0) s = s.substring(slash + (s.startsWith("%2F", slash) ? 3 : 1));
        try {
            s = java.net.URLDecoder.decode(s, "UTF-8");
        } catch (Exception ignored) {
            // keep it as it is
        }
        int dot = s.lastIndexOf('.');
        return dot > 0 ? s.substring(0, dot) : s;
    }
}
