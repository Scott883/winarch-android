package io.github.winarch.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/** Ordered list of tracks. The current track and the selection are kept by
 *  object identity, so they survive sorting, removing and reordering.
 *  All methods are synchronized: the UI and the player thread share it. */
public final class Playlist {
    private final List<Track> tracks = new ArrayList<>();
    private final Set<Track> selected = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private Track current;
    private final Random random = new Random();

    public synchronized int size() { return tracks.size(); }
    public synchronized Track get(int i) { return i >= 0 && i < tracks.size() ? tracks.get(i) : null; }
    public synchronized List<Track> snapshot() { return new ArrayList<>(tracks); }
    public synchronized Track current() { return current; }
    public synchronized void setCurrent(Track t) { current = t; }

    public synchronized int indexOf(Track t) {
        for (int i = 0; i < tracks.size(); i++) if (tracks.get(i) == t) return i;
        return -1;
    }

    public synchronized void add(List<Track> list) { tracks.addAll(list); }

    public synchronized boolean isSelected(Track t) { return selected.contains(t); }
    public synchronized int selectedCount() { return selected.size(); }
    public synchronized void select(Track t, boolean on) { if (on) selected.add(t); else selected.remove(t); }
    public synchronized void selectOnly(Track t) { selected.clear(); if (t != null) selected.add(t); }
    public synchronized void selectAll() { selected.addAll(tracks); }
    public synchronized void selectNone() { selected.clear(); }
    public synchronized void invertSelection() {
        Set<Track> inv = new HashSet<>();
        for (Track t : tracks) if (!selected.contains(t)) inv.add(t);
        selected.clear();
        selected.addAll(inv);
    }

    public synchronized void remove(Track t) {
        tracks.remove(t);
        selected.remove(t);
        if (current == t) current = null;
    }

    public synchronized void removeSelected() {
        tracks.removeIf(selected::contains);
        if (selected.contains(current)) current = null;
        selected.clear();
    }

    public synchronized void crop() {
        tracks.removeIf(t -> !selected.contains(t));
        if (current != null && !tracks.contains(current)) current = null;
    }

    public synchronized void clear() {
        tracks.clear();
        selected.clear();
        current = null;
    }

    /** Move one track up (-1) or down (+1). */
    public synchronized void move(Track t, int delta) {
        int i = indexOf(t);
        int j = i + delta;
        if (i < 0 || j < 0 || j >= tracks.size()) return;
        tracks.remove(i);
        tracks.add(j, t);
    }

    public synchronized void sortByTitle() {
        tracks.sort(Comparator.comparing(t -> t.name().toLowerCase(Locale.ROOT)));
    }

    public synchronized void reverse() { Collections.reverse(tracks); }
    public synchronized void shuffleOrder() { Collections.shuffle(tracks, random); }

    public synchronized double totalDuration() {
        double s = 0;
        for (Track t : tracks) if (t.duration > 0) s += t.duration;
        return s;
    }

    public synchronized boolean anyUnknownDuration() {
        for (Track t : tracks) if (t.duration <= 0) return true;
        return false;
    }

    /** Next track, or null at the end (when not repeating). */
    public synchronized Track next(boolean shuffle, boolean repeat, Set<Track> played, boolean auto) {
        if (tracks.isEmpty()) return null;
        if (shuffle) {
            List<Track> left = new ArrayList<>();
            for (Track t : tracks) if (!played.contains(t) && t != current) left.add(t);
            if (left.isEmpty()) {
                if (auto && !repeat) return null;
                played.clear();
                for (Track t : tracks) if (t != current) left.add(t);
                if (left.isEmpty()) left.addAll(tracks);
            }
            return left.get(random.nextInt(left.size()));
        }
        int i = indexOf(current);
        if (i + 1 < tracks.size()) return tracks.get(i + 1);
        return (repeat || !auto) ? tracks.get(0) : null;
    }

    public synchronized Track previous() {
        if (tracks.isEmpty()) return null;
        int i = indexOf(current);
        return i > 0 ? tracks.get(i - 1) : tracks.get(tracks.size() - 1);
    }
}
