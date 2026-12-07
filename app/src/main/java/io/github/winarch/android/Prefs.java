package io.github.winarch.android;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import io.github.winarch.core.Player;
import io.github.winarch.core.Track;

/** Settings and the saved playlist, kept between runs. */
final class Prefs {
    float volume = 0.75f, balance = 0f, preamp = 0f;
    boolean eqOn = true, showEq = true, showPl = true, timeRemaining = false, visOn = true;
    boolean shuffle, repeat;
    String eqPreset = "Flat";
    final double[] bands = new double[10];
    /** name -> [preamp, 10 bands] */
    JSONObject customPresets = new JSONObject();

    private final SharedPreferences sp;
    private final File playlistFile;

    Prefs(Context ctx) {
        sp = ctx.getSharedPreferences("winarch", Context.MODE_PRIVATE);
        playlistFile = new File(ctx.getFilesDir(), "playlist.json");
        volume = sp.getFloat("volume", volume);
        balance = sp.getFloat("balance", balance);
        preamp = sp.getFloat("preamp", preamp);
        eqOn = sp.getBoolean("eqOn", eqOn);
        showEq = sp.getBoolean("showEq", showEq);
        showPl = sp.getBoolean("showPl", showPl);
        timeRemaining = sp.getBoolean("timeRemaining", timeRemaining);
        visOn = sp.getBoolean("visOn", visOn);
        shuffle = sp.getBoolean("shuffle", false);
        repeat = sp.getBoolean("repeat", false);
        eqPreset = sp.getString("eqPreset", eqPreset);
        String[] b = sp.getString("bands", "0,0,0,0,0,0,0,0,0,0").split(",");
        for (int i = 0; i < 10 && i < b.length; i++) {
            try {
                bands[i] = Double.parseDouble(b[i]);
            } catch (NumberFormatException ignored) {
                bands[i] = 0;
            }
        }
        try {
            customPresets = new JSONObject(sp.getString("customPresets", "{}"));
        } catch (Exception e) {
            customPresets = new JSONObject();
        }
    }

    void apply(Player p) {
        p.setVolume(volume);
        p.setBalance(balance);
        p.setEq(eqOn, preamp, bands);
        p.shuffle = shuffle;
        p.repeat = repeat;
    }

    void save(Player p) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 10; i++) b.append(i > 0 ? "," : "").append(bands[i]);
        sp.edit()
                .putFloat("volume", volume).putFloat("balance", balance).putFloat("preamp", preamp)
                .putBoolean("eqOn", eqOn).putBoolean("showEq", showEq).putBoolean("showPl", showPl)
                .putBoolean("timeRemaining", timeRemaining).putBoolean("visOn", visOn)
                .putBoolean("shuffle", p.shuffle).putBoolean("repeat", p.repeat)
                .putString("eqPreset", eqPreset).putString("bands", b.toString())
                .putString("customPresets", customPresets.toString())
                .putInt("current", p.playlist.indexOf(p.playlist.current()))
                .apply();
        savePlaylist(p.playlist.snapshot());
    }

    private void savePlaylist(List<Track> tracks) {
        try {
            JSONArray arr = new JSONArray();
            for (Track t : tracks) {
                JSONObject o = new JSONObject();
                o.put("uri", t.uri);
                if (t.title != null) o.put("title", t.title);
                o.put("duration", t.duration);
                arr.put(o);
            }
            File tmp = new File(playlistFile.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(playlistFile);
        } catch (Exception ignored) {
            // best effort
        }
    }

    List<Track> loadPlaylist() {
        List<Track> list = new ArrayList<>();
        if (!playlistFile.exists()) return list;
        try (FileInputStream in = new FileInputStream(playlistFile)) {
            byte[] data = new byte[(int) playlistFile.length()];
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) break;
                off += n;
            }
            JSONArray arr = new JSONArray(new String(data, 0, off, StandardCharsets.UTF_8));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                list.add(new Track(o.getString("uri"), o.optString("title", null), o.optDouble("duration", -1)));
            }
        } catch (Exception ignored) {
            // start with an empty list
        }
        return list;
    }

    int savedCurrent() {
        return sp.getInt("current", -1);
    }
}
