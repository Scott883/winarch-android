package io.github.winarch.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.PopupMenu;
import android.widget.Toast;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

import io.github.winarch.core.Dsp;
import io.github.winarch.core.Links;
import io.github.winarch.core.Player;
import io.github.winarch.core.Track;

/** The WinArch window: the skin, the link input row, menus and file picking.
 *  Playback itself lives in PlayerService, so it continues in the background. */
public final class MainActivity extends Activity implements SkinView.Host, Player.Listener {
    private static final int REQ_FILES = 1;

    private FrameLayout root;
    private SkinView skin;
    private EditText input;
    private View anchor;
    private PlayerService service;
    private String pendingLinks;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder b) {
            service = ((PlayerService.LocalBinder) b).service();
            if (service.startupError() != null) {
                new AlertDialog.Builder(MainActivity.this).setTitle("WinArch")
                        .setMessage(service.startupError()).setPositiveButton("OK", null).show();
                return;
            }
            service.addUi(MainActivity.this);
            skin.attach(service.player, service.prefs);
            if (pendingLinks != null) {
                addLinks(pendingLinks, true);
                pendingLinks = null;
            }
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            service = null;
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        root = new FrameLayout(this);
        root.setBackgroundColor(Skin.BODY_BOTTOM);
        skin = new SkinView(this, this);
        root.addView(skin, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        input = new EditText(this);
        GradientDrawable box = new GradientDrawable();
        box.setColor(Skin.LCD_BG);
        box.setStroke(2, Skin.ARCH_DARK);
        input.setBackground(box);
        input.setTextColor(Skin.LCD_HI);
        input.setHintTextColor(Skin.LABEL);
        input.setHint("Paste a YouTube link and press Enter");
        input.setSingleLine(true);
        input.setTypeface(Typeface.SANS_SERIF);
        input.setIncludeFontPadding(false);
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setImeOptions(EditorInfo.IME_ACTION_GO);
        input.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN);
            if (!enter) return false;
            submitInput();
            return true;
        });
        input.setOnFocusChangeListener((v, has) -> box.setStroke(2, has ? Skin.ARCH : Skin.ARCH_DARK));
        input.setVisibility(View.INVISIBLE);
        root.addView(input, new FrameLayout.LayoutParams(1, 1));

        anchor = new View(this);
        root.addView(anchor, new FrameLayout.LayoutParams(1, 1));

        // draw below the status bar and above the navigation bar / keyboard
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int l, t, r, bt;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets in = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                l = in.left; t = in.top; r = in.right; bt = in.bottom;
            } else {
                l = insets.getSystemWindowInsetLeft(); t = insets.getSystemWindowInsetTop();
                r = insets.getSystemWindowInsetRight(); bt = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(l, t, r, bt);
            return insets;
        });
        setContentView(root);

        Intent svc = new Intent(this, PlayerService.class);
        startService(svc);
        bindService(svc, connection, Context.BIND_AUTO_CREATE);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {"android.permission.POST_NOTIFICATIONS"}, 2);
        }
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    /** "Share" from the YouTube app (or a browser) to WinArch adds and plays the link. */
    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String text = null;
        if (Intent.ACTION_SEND.equals(intent.getAction())) text = intent.getStringExtra(Intent.EXTRA_TEXT);
        else if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) text = intent.getData().toString();
        if (text == null) return;
        if (service != null && service.player != null) addLinks(text, true);
        else pendingLinks = text;
    }

    private boolean addLinks(String text, boolean play) {
        Player p = service.player;
        int n = p.addLinks(text, play);
        if (n == 0) {
            skin.feedback("ONLY YOUTUBE LINKS CAN BE ADDED HERE", true);
            return false;
        }
        Track last = p.playlist.get(p.playlist.size() - 1);
        skin.ensureVisible(last);
        skin.invalidate();
        service.save();
        return true;
    }

    private void submitInput() {
        if (service == null || service.player == null) return;
        String text = input.getText().toString();
        if (text.trim().isEmpty()) return;
        if (addLinks(text, true)) {
            input.setText("");
        } else {
            input.selectAll();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (service != null) service.save();
    }

    @Override
    protected void onDestroy() {
        if (service != null) service.removeUi(this);
        unbindService(connection);
        super.onDestroy();
    }

    // ------------------------------------------------------ Player.Listener
    @Override public void onChanged() { skin.postInvalidate(); }

    @Override public void onError(String message) {
        runOnUiThread(() -> skin.feedback("ERROR: " + message, false));
    }

    // ------------------------------------------------------- SkinView.Host
    @Override
    public void placeInput(int x, int y, int w, int h, float textPx, boolean visible) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) input.getLayoutParams();
        lp.leftMargin = x;
        lp.topMargin = y;
        lp.width = w;
        lp.height = h;
        input.setLayoutParams(lp);
        input.setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx);
        int pad = Math.max(2, Math.round(textPx * 0.3f));
        input.setPadding(pad, 0, pad, 0);
        input.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
    }

    @Override
    public void dropInputFocus() {
        if (!input.hasFocus()) return;
        input.clearFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
    }

    @Override
    public void savePrefs() {
        if (service != null) service.save();
    }

    private PopupMenu menuAt(float x, float y) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) anchor.getLayoutParams();
        lp.leftMargin = Math.round(x);
        lp.topMargin = Math.round(y);
        anchor.setLayoutParams(lp);
        return new PopupMenu(this, anchor);
    }

    private void show(PopupMenu m) {
        anchor.post(m::show);           // after the anchor moved
    }

    private static void check(Menu m, int id, String title, boolean on) {
        m.add(0, id, Menu.NONE, title).setCheckable(true).setChecked(on);
    }

    @Override
    public void showMainMenu(float x, float y) {
        if (service == null) return;
        Prefs pr = service.prefs;
        Player p = service.player;
        PopupMenu pm = menuAt(x, y);
        Menu m = pm.getMenu();
        m.add(0, 1, 0, "Add MP3 / WAV files...");
        m.add(0, 2, 0, "Paste YouTube link");
        check(m, 3, "Equalizer", pr.showEq);
        check(m, 4, "Playlist", pr.showPl);
        check(m, 5, "Visualizer", pr.visOn);
        check(m, 6, "Time remaining", pr.timeRemaining);
        check(m, 7, "Shuffle", p.shuffle);
        check(m, 8, "Repeat", p.repeat);
        m.add(0, 9, 0, "About WinArch");
        m.add(0, 10, 0, "Quit");
        pm.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: openFiles(); break;
                case 2: pasteLink(); break;
                case 3: skin.toggleEq(); break;
                case 4: skin.togglePl(); break;
                case 5: pr.visOn = !pr.visOn; break;
                case 6: pr.timeRemaining = !pr.timeRemaining; break;
                case 7: p.shuffle = !p.shuffle; break;
                case 8: p.repeat = !p.repeat; break;
                case 9: showAbout(); break;
                case 10: quit(); break;
                default: break;
            }
            savePrefs();
            skin.invalidate();
            return true;
        });
        show(pm);
    }

    private void pasteLink() {
        ClipboardManager cb = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        ClipData clip = cb.getPrimaryClip();
        String text = clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getText() != null
                ? clip.getItemAt(0).getText().toString() : "";
        if (!service.prefs.showPl) skin.togglePl();
        input.setText(text.trim());
        input.requestFocus();
        input.setSelection(input.getText().length());
        if (!text.isEmpty() && !Links.extract(text).isEmpty()) submitInput();
        else skin.feedback("THE CLIPBOARD HAS NO YOUTUBE LINK", true);
    }

    @Override
    public void showPresetsMenu(float x, float y) {
        if (service == null) return;
        Prefs pr = service.prefs;
        PopupMenu pm = menuAt(x, y);
        Menu m = pm.getMenu();
        for (int i = 0; i < Dsp.PRESET_NAMES.length; i++) m.add(1, 100 + i, 0, Dsp.PRESET_NAMES[i]);
        List<String> custom = new ArrayList<>();
        Iterator<String> keys = pr.customPresets.keys();
        while (keys.hasNext()) custom.add(keys.next());
        java.util.Collections.sort(custom);
        for (int i = 0; i < custom.size(); i++) m.add(2, 200 + i, 0, custom.get(i));
        m.add(3, 1, 0, "Save current as preset...");
        if (!custom.isEmpty()) m.add(3, 2, 0, "Delete a preset...");
        m.add(3, 3, 0, "Reset to flat");
        pm.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id >= 100 && id < 200) {
                int i = id - 100;
                skin.loadPreset(Dsp.PRESET_NAMES[i], Dsp.PRESET_PREAMP[i], Dsp.PRESET_BANDS[i]);
            } else if (id >= 200) {
                String name = custom.get(id - 200);
                JSONArray a = pr.customPresets.optJSONArray(name);
                if (a != null && a.length() >= 11) {
                    double[] b = new double[10];
                    for (int k = 0; k < 10; k++) b[k] = a.optDouble(k + 1, 0);
                    skin.loadPreset(name, a.optDouble(0, 0), b);
                }
            } else if (id == 1) {
                savePreset();
            } else if (id == 2) {
                deletePreset(custom);
            } else if (id == 3) {
                skin.loadPreset("Flat", 0, new double[10]);
            }
            return true;
        });
        show(pm);
    }

    private void savePreset() {
        Prefs pr = service.prefs;
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setText(pr.eqPreset);
        new AlertDialog.Builder(this).setTitle("Save preset").setView(name)
                .setPositiveButton("Save", (d, w) -> {
                    String n = name.getText().toString().trim();
                    if (n.isEmpty()) return;
                    try {
                        JSONArray a = new JSONArray();
                        a.put((double) pr.preamp);
                        for (double b : pr.bands) a.put(b);
                        pr.customPresets.put(n, a);
                        pr.eqPreset = n;
                        savePrefs();
                        skin.feedback("EQ PRESET SAVED: " + n.toUpperCase(Locale.ROOT), true);
                    } catch (Exception ignored) {
                        // not saved
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void deletePreset(List<String> custom) {
        String[] names = custom.toArray(new String[0]);
        new AlertDialog.Builder(this).setTitle("Delete preset")
                .setItems(names, (d, which) -> {
                    service.prefs.customPresets.remove(names[which]);
                    savePrefs();
                })
                .setNegativeButton("Cancel", null).show();
    }

    @Override
    public void showPlaylistMenu(String which, float x, float y) {
        if (service == null) return;
        Player p = service.player;
        PopupMenu pm = menuAt(x, y);
        Menu m = pm.getMenu();
        switch (which) {
            case "add":
                m.add(0, 1, 0, "Paste YouTube link");
                m.add(0, 2, 0, "Add MP3 / WAV files...");
                break;
            case "rem":
                m.add(0, 10, 0, "Remove selected");
                m.add(0, 11, 0, "Crop (keep selected)");
                m.add(0, 12, 0, "Remove all");
                break;
            case "sel":
                m.add(0, 20, 0, "Select all");
                m.add(0, 21, 0, "Select none");
                m.add(0, 22, 0, "Invert selection");
                break;
            case "misc":
                m.add(0, 30, 0, "Sort by title");
                m.add(0, 31, 0, "Reverse list");
                m.add(0, 32, 0, "Randomize list");
                break;
            default:
                m.add(0, 40, 0, "Show current track");
                m.add(0, 41, 0, "New (clear) playlist");
                break;
        }
        pm.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: pasteLink(); break;
                case 2: openFiles(); break;
                case 10: p.playlist.removeSelected(); break;
                case 11: p.playlist.crop(); break;
                case 12: confirm("Remove all tracks from the playlist?", () -> { p.stop(); p.playlist.clear(); }); break;
                case 20: p.playlist.selectAll(); break;
                case 21: p.playlist.selectNone(); break;
                case 22: p.playlist.invertSelection(); break;
                case 30: p.playlist.sortByTitle(); break;
                case 31: p.playlist.reverse(); break;
                case 32: p.playlist.shuffleOrder(); break;
                case 40: if (p.playlist.current() != null) skin.ensureVisible(p.playlist.current()); break;
                case 41: confirm("Start a new, empty playlist?", () -> { p.stop(); p.playlist.clear(); }); break;
                default: break;
            }
            skin.refreshScroll();
            savePrefs();
            return true;
        });
        show(pm);
    }

    private void confirm(String question, Runnable yes) {
        new AlertDialog.Builder(this).setMessage(question)
                .setPositiveButton("Yes", (d, w) -> {
                    yes.run();
                    skin.scrollTo(0);
                    savePrefs();
                })
                .setNegativeButton("No", null).show();
    }

    @Override
    public void showTrackMenu(Track t, float x, float y) {
        if (service == null) return;
        Player p = service.player;
        PopupMenu pm = menuAt(x, y);
        Menu m = pm.getMenu();
        m.add(0, 1, 0, "Play");
        m.add(0, 2, 0, p.playlist.isSelected(t) ? "Unselect" : "Select");
        m.add(0, 3, 0, "Move up");
        m.add(0, 4, 0, "Move down");
        m.add(0, 5, 0, "Remove");
        if (t.isYouTube()) m.add(0, 6, 0, "Copy link");
        pm.setOnMenuItemClickListener((MenuItem item) -> {
            switch (item.getItemId()) {
                case 1: p.play(t); break;
                case 2: p.playlist.select(t, !p.playlist.isSelected(t)); break;
                case 3: p.playlist.move(t, -1); break;
                case 4: p.playlist.move(t, 1); break;
                case 5:
                    if (p.playlist.current() == t) p.stop();
                    p.playlist.remove(t);
                    break;
                case 6:
                    ClipboardManager cb = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cb.setPrimaryClip(ClipData.newPlainText("YouTube link", t.uri));
                    Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show();
                    break;
                default: break;
            }
            skin.invalidate();
            savePrefs();
            return true;
        });
        show(pm);
    }

    @Override
    public void openFiles() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("audio/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"audio/mpeg", "audio/mp3", "audio/wav", "audio/x-wav", "audio/*"});
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, REQ_FILES);
        } catch (Exception e) {
            Toast.makeText(this, "No file picker available", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != REQ_FILES || result != RESULT_OK || data == null || service == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        List<Track> tracks = new ArrayList<>();
        for (Uri u : uris) {
            try {
                // keep access after a restart, so the playlist still works tomorrow
                getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException ignored) {
                // some pickers do not allow it; works until the phone restarts
            }
            tracks.add(new Track(u.toString(), displayName(u), -1));
        }
        Player p = service.player;
        boolean play = p.state() == Player.State.STOPPED;
        p.addLocal(tracks, play);
        if (!tracks.isEmpty()) skin.ensureVisible(tracks.get(tracks.size() - 1));
        savePrefs();
    }

    private String displayName(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null) {
                    int dot = n.lastIndexOf('.');
                    return dot > 0 ? n.substring(0, dot) : n;
                }
            }
        } catch (Exception ignored) {
            // fall back to the uri
        }
        return null;
    }

    @Override
    public void showAbout() {
        new AlertDialog.Builder(this).setTitle("WinArch")
                .setMessage("A classic-style music player in Arch blue.\n\n"
                        + "Plays YouTube links (through mpv) and MP3 / WAV files, with a 10-band "
                        + "equalizer, spectrum visualizer and playlist.\n\n"
                        + "Tip: in the YouTube app, tap Share and choose WinArch to add a song.\n\n"
                        + "Uses libmpv, FFmpeg and NewPipe Extractor (GPL).")
                .setPositiveButton("OK", null).show();
    }

    @Override
    public void minimize() {
        moveTaskToBack(true);
    }

    @Override
    public void quit() {
        if (service != null) service.quit();
        finishAndRemoveTask();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && input.hasFocus()) {
            dropInputFocus();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}
