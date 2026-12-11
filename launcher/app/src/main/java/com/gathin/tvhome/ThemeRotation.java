package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Pattern;

/**
 * Random whole-theme rotation. Themes live outside the APK, one folder per theme under
 * {@code themes/} in the launcher's external files directory (the same {@code config.json},
 * {@code wallpaper.jpg} and {@code wallpapers/} a single theme push uses; see
 * {@code tools/push_themes.py}), so rotating themes costs the APK no wallpaper bytes.
 *
 * There is deliberately no timer, alarm or background work here: {@link #advance} is called only
 * when Home itself comes up (a cold start, or a return to Home), so a playing app is never
 * interrupted and nothing force-stops anything. Intervals missed while the TV was off or another
 * app was in front are not replayed: one due check makes at most one change and restarts the
 * interval from that moment.
 */
final class ThemeRotation {
    private static final String TAG = "TvHome.ThemeRotation";

    static final String OFF = "off";
    static final String EVERY_HOME = "every_home";
    static final String HOURLY = "hourly";
    static final String DAILY = "daily";
    static final String[] MODES = {OFF, EVERY_HOME, HOURLY, DAILY};

    static final String MODE_KEY = "theme_rotation_mode";
    static final String CURRENT_KEY = "theme_rotation_current";
    static final String LAST_CHANGED_KEY = "theme_rotation_last_changed";
    static final String THEMES_DIR = "themes";

    private static final long HOUR_MS = 60L * 60L * 1000L;
    private static final long DAY_MS = 24L * HOUR_MS;
    /** 2025-01-01: a TV without a clock battery boots near the epoch until network time arrives. */
    private static final long TIME_VALID_AFTER_MS = 1_735_689_600_000L;
    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    private ThemeRotation() {}

    /** One theme folder as the pool sees it: its name, its {@code festival_until}, and whether its config parsed. */
    static final class Candidate {
        final String name;
        final String festivalUntil;
        final boolean valid;

        Candidate(String name, String festivalUntil, boolean valid) {
            this.name = name;
            this.festivalUntil = festivalUntil;
            this.valid = valid;
        }
    }

    /** What one Home arrival decided: the theme now current (null for none), and when the interval last restarted. */
    static final class Decision {
        final String name;
        final long lastChanged;

        Decision(String name, long lastChanged) {
            this.name = name;
            this.lastChanged = lastChanged;
        }
    }

    static String mode(String saved) {
        for (String mode : MODES) if (mode.equals(saved)) return mode;
        return OFF;
    }

    static boolean safeName(String name) {
        return name != null && SAFE_NAME.matcher(name).matches() && !name.contains("..");
    }

    /**
     * The pool a rotation may pick from, in name order: folders whose {@code config.json} parsed,
     * without {@code default} (that is the plain launcher, not a look to rotate into) and without a
     * festival theme whose {@code festival_until} has passed or cannot be read. A null
     * {@code today} means the clock is not valid yet, so every festival theme stays out until
     * network time arrives rather than an expired one looking current against an epoch date.
     */
    static List<String> pool(List<Candidate> candidates, LocalDate today) {
        List<String> names = new ArrayList<>();
        for (Candidate c : candidates) {
            if (c == null || !c.valid || !safeName(c.name) || "default".equals(c.name)) continue;
            if (c.festivalUntil != null && !c.festivalUntil.trim().isEmpty()) {
                if (today == null) continue;
                try {
                    if (today.isAfter(LocalDate.parse(c.festivalUntil.trim()))) continue;
                } catch (DateTimeParseException e) {
                    continue;   // a seasonal theme with an unreadable end date stays out of the pool
                }
            }
            if (!names.contains(c.name)) names.add(c.name);
        }
        names.sort(String::compareTo);
        return names;
    }

    /** Whether a timed mode is due, or every-Home (which is due at each Home arrival). */
    static boolean due(String mode, long lastChanged, long now) {
        if (EVERY_HOME.equals(mode)) return true;
        long interval = HOURLY.equals(mode) ? HOUR_MS : DAILY.equals(mode) ? DAY_MS : 0L;
        if (interval == 0L || !clockValid(now)) return false;
        return lastChanged == 0L || now < lastChanged || now - lastChanged >= interval;
    }

    /** A random pool member, never {@code previous} while the pool offers anything else. */
    static String pick(List<String> pool, String previous, Random random) {
        List<String> candidates = new ArrayList<>(pool);
        if (candidates.size() > 1) candidates.remove(previous);
        return candidates.isEmpty() ? null : candidates.get(random.nextInt(candidates.size()));
    }

    /**
     * One Home arrival. Off or an empty pool means no rotated theme (the launcher keeps its
     * single-theme behaviour). A current theme that left the pool - removed, broken, or a festival
     * that ended - is replaced at once rather than shown broken. A due change picks without an
     * immediate repeat and restarts the interval from {@code now}, however many intervals were
     * missed, so missed time never replays as a burst of changes.
     */
    static Decision resolve(List<String> pool, String current, String mode, long lastChanged,
                            long now, Random random) {
        if (OFF.equals(mode(mode)) || pool == null || pool.isEmpty()) return new Decision(null, lastChanged);
        if (current == null || !pool.contains(current)) {
            return new Decision(pick(pool, current, random), now);
        }
        if (!due(mode, lastChanged, now)) return new Decision(current, lastChanged);
        return new Decision(pick(pool, current, random), now);
    }

    /**
     * Device-local overrides over a theme, key by key: a key the device sets always wins, and keys
     * only the theme sets keep the theme's value. This is what keeps a device's
     * {@code stock_home_redirect} (and any dock or other local key it carries) in force whichever
     * theme the rotation lands on.
     */
    static Map<String, Object> merged(Map<String, Object> theme, Map<String, Object> local) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (theme != null) out.putAll(theme);
        if (local != null) out.putAll(local);
        return out;
    }

    /** Whether the clock has reached network time, rather than an epoch-era boot value. */
    static boolean clockValid(long now) {
        return now >= TIME_VALID_AFTER_MS;
    }

    /**
     * Whether the theme folders can be judged at all. Home can start before external storage
     * mounts (see {@code Config}), and an unmounted or missing root looks exactly like every
     * theme having been removed, so that arrival must keep the saved state untouched instead
     * of clearing the current theme and picking again once storage appears.
     */
    static boolean storageReady(boolean mounted, File root) {
        return mounted && root != null;
    }

    static String savedMode(Context ctx) {
        return mode(prefs(ctx).getString(MODE_KEY, OFF));
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE);
    }

    /** The theme folders on this TV, read but not judged; {@link #pool} judges them. */
    static List<Candidate> candidates(File root) {
        List<Candidate> out = new ArrayList<>();
        File[] folders = root == null ? null : new File(root, THEMES_DIR).listFiles();
        if (folders == null) return out;
        Arrays.sort(folders, Comparator.comparing(File::getName));
        for (File folder : folders) {
            if (!folder.isDirectory() || !safeName(folder.getName())) continue;
            JSONObject json = Config.readJson(new File(folder, Config.FILE_NAME));
            Object until = json == null ? null : json.opt("festival_until");
            out.add(new Candidate(folder.getName(), until instanceof String ? (String) until : null,
                    json != null));
        }
        return out;
    }

    /**
     * The folder of the theme the rotation currently holds, or null while rotation is off, nothing
     * was picked yet, or that theme's config no longer parses - the caller then falls back to the
     * single pushed theme instead of a blank or crashing Home. Reading only: services that load
     * the config in the background never rotate anything.
     */
    static File activeDir(Context ctx, File root) {
        if (root == null || OFF.equals(savedMode(ctx))) return null;
        String current = prefs(ctx).getString(CURRENT_KEY, null);
        if (!safeName(current)) return null;
        File dir = new File(new File(root, THEMES_DIR), current);
        return Config.readJson(new File(dir, Config.FILE_NAME)) == null ? null : dir;
    }

    /**
     * One Home arrival: decide, save the state so it survives a restart, and say whether the theme
     * in force changed (Home rebuilds itself then, and only then).
     */
    static boolean advance(Context ctx) {
        SharedPreferences prefs = prefs(ctx);
        String mode = mode(prefs.getString(MODE_KEY, OFF));
        if (OFF.equals(mode)) return false;
        File root = Config.dir(ctx);
        if (!storageReady(Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState()), root)) {
            return false;   // storage not mounted yet: keep the saved theme and interval as they are
        }
        long now = System.currentTimeMillis();
        List<String> pool = pool(candidates(root), clockValid(now) ? LocalDate.now() : null);
        String current = prefs.getString(CURRENT_KEY, null);
        Decision decision = resolve(pool, current, mode,
                prefs.getLong(LAST_CHANGED_KEY, 0L), now, new Random());
        SharedPreferences.Editor editor = prefs.edit().putLong(LAST_CHANGED_KEY, decision.lastChanged);
        if (decision.name == null) editor.remove(CURRENT_KEY);
        else editor.putString(CURRENT_KEY, decision.name);
        editor.commit();
        boolean changed = decision.name == null ? current != null : !decision.name.equals(current);
        if (changed) Log.i(TAG, "theme rotation (" + mode + "): " + current + " -> " + decision.name
                + ", pool " + pool);
        return changed;
    }
}
