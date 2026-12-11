package com.gathin.tvhome;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.Test;

public class ThemeRotationTest {
    private static final long HOUR = 60L * 60L * 1000L;
    private static final long DAY = 24L * HOUR;
    /** A plausible TV clock (2026-12-11), well after the valid-time floor. */
    private static final long NOW = 1_796_000_000_000L;
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 11);
    private static final List<String> POOL = Arrays.asList("aurora", "glass", "retro");

    private static ThemeRotation.Candidate theme(String name, String until, boolean valid) {
        return new ThemeRotation.Candidate(name, until, valid);
    }

    @Test
    public void poolSkipsDefaultBrokenExpiredAndUnsafe() {
        List<String> pool = ThemeRotation.pool(Arrays.asList(
                theme("retro", null, true),
                theme("default", null, true),
                theme("broken", null, false),
                theme("halloween", "2026-11-01", true),
                theme("christmas", "2026-12-26", true),
                theme("bad-date", "soon", true),
                theme("../escape", null, true),
                theme("aurora", "", true)), TODAY);
        assertEquals(Arrays.asList("aurora", "christmas", "retro"), pool);
    }

    @Test
    public void festivalThemeStaysInPoolOnItsLastDay() {
        assertEquals(Collections.singletonList("christmas"),
                ThemeRotation.pool(Collections.singletonList(theme("christmas", "2026-12-11", true)), TODAY));
    }

    @Test
    public void dueByMode() {
        assertFalse(ThemeRotation.due(ThemeRotation.OFF, 0, NOW));
        assertTrue(ThemeRotation.due(ThemeRotation.EVERY_HOME, NOW, NOW));
        assertFalse(ThemeRotation.due(ThemeRotation.HOURLY, NOW - HOUR + 1, NOW));
        assertTrue(ThemeRotation.due(ThemeRotation.HOURLY, NOW - HOUR, NOW));
        assertFalse(ThemeRotation.due(ThemeRotation.DAILY, NOW - DAY + 1, NOW));
        assertTrue(ThemeRotation.due(ThemeRotation.DAILY, NOW - DAY, NOW));
        assertTrue(ThemeRotation.due(ThemeRotation.DAILY, 0, NOW));
    }

    @Test
    public void timedModesWaitForAValidClock() {
        assertFalse(ThemeRotation.due(ThemeRotation.DAILY, 0, 1_000L));
        assertFalse(ThemeRotation.due(ThemeRotation.HOURLY, 0, 1_000L));
    }

    @Test
    public void unknownModeIsOff() {
        assertEquals(ThemeRotation.OFF, ThemeRotation.mode("weekly"));
        assertEquals(ThemeRotation.OFF, ThemeRotation.mode(null));
        assertNull(ThemeRotation.resolve(POOL, "glass", "weekly", 0, NOW, new Random(1)).name);
    }

    @Test
    public void offAndEmptyPoolKeepTheSingleTheme() {
        assertNull(ThemeRotation.resolve(POOL, "glass", ThemeRotation.OFF, 0, NOW, new Random(1)).name);
        assertNull(ThemeRotation.resolve(Collections.emptyList(), "glass", ThemeRotation.DAILY, 0, NOW,
                new Random(1)).name);
        assertNull(ThemeRotation.resolve(null, null, ThemeRotation.DAILY, 0, NOW, new Random(1)).name);
    }

    @Test
    public void firstPickAndSingleThemePool() {
        ThemeRotation.Decision first = ThemeRotation.resolve(POOL, null, ThemeRotation.DAILY, 0, NOW,
                new Random(7));
        assertTrue(POOL.contains(first.name));
        assertEquals(NOW, first.lastChanged);
        List<String> single = Collections.singletonList("glass");
        assertEquals("glass", ThemeRotation.resolve(single, "glass", ThemeRotation.EVERY_HOME, 0, NOW,
                new Random(7)).name);
    }

    @Test
    public void noImmediateRepeat() {
        for (long seed = 0; seed < 50; seed++) {
            String next = ThemeRotation.resolve(POOL, "glass", ThemeRotation.EVERY_HOME, NOW, NOW,
                    new Random(seed)).name;
            assertNotEquals("glass", next);
            assertTrue(POOL.contains(next));
        }
    }

    @Test
    public void notDueKeepsCurrentAndInterval() {
        ThemeRotation.Decision d = ThemeRotation.resolve(POOL, "glass", ThemeRotation.DAILY,
                NOW - HOUR, NOW, new Random(3));
        assertEquals("glass", d.name);
        assertEquals(NOW - HOUR, d.lastChanged);
    }

    @Test
    public void missedIntervalsDoNotReplay() {
        // Ten days away: one change, and the interval restarts from now, not from the missed days.
        ThemeRotation.Decision d = ThemeRotation.resolve(POOL, "glass", ThemeRotation.DAILY,
                NOW - 10 * DAY, NOW, new Random(3));
        assertNotEquals("glass", d.name);
        assertEquals(NOW, d.lastChanged);
        ThemeRotation.Decision again = ThemeRotation.resolve(POOL, d.name, ThemeRotation.DAILY,
                d.lastChanged, NOW + HOUR, new Random(4));
        assertEquals(d.name, again.name);
    }

    @Test
    public void brokenOrExpiredCurrentFallsBackToThePoolAtOnce() {
        // Current left the pool (removed, unparsable, or its festival ended): replaced even mid-interval.
        ThemeRotation.Decision d = ThemeRotation.resolve(POOL, "halloween", ThemeRotation.DAILY,
                NOW - HOUR, NOW, new Random(5));
        assertTrue(POOL.contains(d.name));
        assertEquals(NOW, d.lastChanged);
    }

    @Test
    public void unmountedOrMissingStorageIsNeverJudged() {
        // Regression: a boot before external storage mounted saw an empty pool, cleared the
        // saved current theme, and picked again once storage appeared, interval or not.
        // advance() returns before touching prefs unless this is true.
        assertFalse(ThemeRotation.storageReady(false, new File("/themes-root")));
        assertFalse(ThemeRotation.storageReady(true, null));
        assertFalse(ThemeRotation.storageReady(false, null));
        assertTrue(ThemeRotation.storageReady(true, new File("/themes-root")));
    }

    @Test
    public void festivalThemesStayOutUntilTheClockIsValid() {
        assertFalse(ThemeRotation.clockValid(1_000L));
        assertTrue(ThemeRotation.clockValid(NOW));
        assertEquals(Collections.singletonList("aurora"), ThemeRotation.pool(Arrays.asList(
                theme("aurora", null, true),
                theme("halloween", "2026-11-01", true),
                theme("christmas", "2026-12-26", true)), null));
    }

    @Test
    public void localOverridesWinKeyByKey() {
        Map<String, Object> theme = new LinkedHashMap<>();
        theme.put("stock_home_redirect", "com.example.other");
        theme.put("dock_apps", Arrays.asList("com.example.a"));
        theme.put("columns", 6);
        theme.put("background_color", "#101010");
        Map<String, Object> local = new LinkedHashMap<>();
        local.put("stock_home_redirect", "com.example.stock");
        local.put("dock_apps", Arrays.asList("com.example.local"));
        Map<String, Object> merged = ThemeRotation.merged(theme, local);
        assertEquals("com.example.stock", merged.get("stock_home_redirect"));
        assertEquals(Arrays.asList("com.example.local"), merged.get("dock_apps"));
        assertEquals(6, merged.get("columns"));
        assertEquals("#101010", merged.get("background_color"));
        assertEquals(theme, ThemeRotation.merged(theme, null));
        assertEquals(local, ThemeRotation.merged(null, local));
    }
}
