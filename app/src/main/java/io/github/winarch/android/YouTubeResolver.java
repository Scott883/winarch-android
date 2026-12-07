package io.github.winarch.android;

import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.StreamInfo;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.winarch.core.Player;

/** Turns a YouTube link into a direct audio stream for mpv, using NewPipe's
 *  extractor (the library behind the NewPipe app). On the PC, mpv does this
 *  itself with yt-dlp; on Android there is no yt-dlp, so this replaces it. */
final class YouTubeResolver implements Player.Resolver {
    static final String BROWSER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0";

    private static boolean initialized;

    YouTubeResolver() {
        synchronized (YouTubeResolver.class) {
            if (!initialized) {
                NewPipe.init(new HttpDownloader());
                initialized = true;
            }
        }
    }

    @Override
    public Player.Resolved resolve(String url) throws Exception {
        StreamInfo info;
        try {
            info = StreamInfo.getInfo(ServiceList.YouTube, url);
        } catch (Exception e) {
            String m = e.getMessage();
            throw new Exception(m != null && !m.isEmpty() ? m : e.getClass().getSimpleName());
        }
        Player.Resolved r = new Player.Resolved();
        r.title = info.getName();
        r.duration = info.getDuration();

        AudioStream best = null;
        List<AudioStream> streams = info.getAudioStreams();
        if (streams != null) {
            for (AudioStream s : streams) {
                if (!s.isUrl() || s.getDeliveryMethod() != DeliveryMethod.PROGRESSIVE_HTTP) continue;
                if (best == null || rate(s) > rate(best)) best = s;
            }
        }
        if (best != null) {
            r.streamUrl = best.getContent();
            r.bitrateKbps = rate(best);
        } else if (info.getHlsUrl() != null && !info.getHlsUrl().isEmpty()) {
            r.streamUrl = info.getHlsUrl();                     // live streams
        } else {
            throw new Exception("no playable audio stream found");
        }
        r.userAgent = userAgentFor(r.streamUrl);
        return r;
    }

    private static int rate(AudioStream s) {
        int k = s.getAverageBitrate();
        if (k <= 0) k = s.getBitrate() / 1000;
        return Math.max(k, 0);
    }

    /** Stream links made for YouTube's Android/iOS apps only work with that
     *  app's user agent. NewPipe knows them; looked up by name so that a
     *  change in NewPipe's helper class cannot break the build. */
    private static String userAgentFor(String streamUrl) {
        try {
            Class<?> h = Class.forName("org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper");
            String[][] pairs = {{"isAndroidStreamingUrl", "getAndroidUserAgent"}, {"isIosStreamingUrl", "getIosUserAgent"}};
            for (String[] p : pairs) {
                Method is = h.getMethod(p[0], String.class);
                if (Boolean.TRUE.equals(is.invoke(null, streamUrl))) {
                    Method ua = h.getMethod(p[1], Localization.class);
                    Object v = ua.invoke(null, (Object) null);
                    if (v instanceof String) return (String) v;
                }
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return BROWSER_UA;
    }

    /** NewPipe's network access, with plain HttpURLConnection. */
    static final class HttpDownloader extends Downloader {
        @Override
        public Response execute(Request request) throws IOException, ReCaptchaException {
            HttpURLConnection c = (HttpURLConnection) new URL(request.url()).openConnection();
            c.setConnectTimeout(30000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(true);
            c.setRequestMethod(request.httpMethod());
            boolean hasUa = false;
            Map<String, List<String>> headers = request.headers();
            if (headers != null) {
                for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    if (e.getKey().equalsIgnoreCase("User-Agent")) hasUa = true;
                    for (String v : e.getValue()) c.addRequestProperty(e.getKey(), v);
                }
            }
            if (!hasUa) c.setRequestProperty("User-Agent", BROWSER_UA);
            byte[] data = request.dataToSend();
            if (data != null) {
                c.setDoOutput(true);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(data);
                }
            }
            int code = c.getResponseCode();
            if (code == 429) {
                c.disconnect();
                throw new ReCaptchaException("YouTube asks for a captcha (too many requests)", request.url());
            }
            String body = "";
            if (!"HEAD".equalsIgnoreCase(request.httpMethod())) {
                InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
                if (in != null) {
                    try (InputStream s = in) {
                        ByteArrayOutputStream buf = new ByteArrayOutputStream();
                        byte[] b = new byte[16384];
                        int n;
                        while ((n = s.read(b)) > 0) buf.write(b, 0, n);
                        body = new String(buf.toByteArray(), StandardCharsets.UTF_8);
                    }
                }
            }
            Map<String, List<String>> out = new HashMap<>();
            for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
                if (e.getKey() != null) out.put(e.getKey(), e.getValue());
            }
            String latest = c.getURL().toString();
            String message = c.getResponseMessage();
            c.disconnect();
            return new Response(code, message, out, body, latest);
        }
    }
}
