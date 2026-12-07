package io.github.winarch.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** YouTube links: recognising them and reducing them to one plain form.
 *  Only YouTube video links are accepted; extra parameters (playlists,
 *  time stamps, tracking) are dropped so only that one video is played. */
public final class Links {
    private Links() {}

    private static final Pattern LINK = Pattern.compile(
            "(?:https?://)?(?:www\\.|m\\.|music\\.)?"
            + "(?:youtube\\.com/(?:watch\\?(?:[^\\s#]*?&)?v=|shorts/|live/|embed/|v/)"
            + "|youtube-nocookie\\.com/embed/|youtu\\.be/)"
            + "([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])",
            Pattern.CASE_INSENSITIVE);

    public static final String CANONICAL = "https://www.youtube.com/watch?v=";

    /** The 11-character video id in the text, or null. */
    public static String videoId(String text) {
        if (text == null) return null;
        Matcher m = LINK.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    public static boolean isYouTube(String uri) {
        return videoId(uri) != null;
    }

    /** All YouTube video links in the text, canonical form, in order, no repeats. */
    public static List<String> extract(String text) {
        Set<String> ids = new LinkedHashSet<>();
        if (text != null) {
            Matcher m = LINK.matcher(text);
            while (m.find()) ids.add(m.group(1));
        }
        List<String> out = new ArrayList<>();
        for (String id : ids) out.add(CANONICAL + id);
        return out;
    }
}
