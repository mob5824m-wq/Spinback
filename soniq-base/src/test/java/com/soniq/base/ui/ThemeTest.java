package com.soniq.base.ui;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

/** Verifies palette overrides, tab display labels, and opaque overlay background blending. */
public class ThemeTest {

    @After
    public void tearDown() {
        Theme.reset();
    }

    @Test
    public void labelsCanBeCustomizedAndReset() {
        Theme.HOME_LABEL = "Listen Now";
        Theme.SEARCH_LABEL = "Explore";
        Theme.LIBRARY_LABEL = "My Music";
        Theme.PODCASTS_LABEL = "Shows";
        Theme.HOME_TITLE = "Listen Now";
        Theme.LIGHT_SYSTEM_BARS = true;
        Theme.BG = 0xFFFFFFFF;
        assertEquals("Listen Now", Tab.HOME.displayLabel());
        assertEquals("Explore", Tab.SEARCH.displayLabel());
        assertEquals("My Music", Tab.LIBRARY.displayLabel());
        assertEquals("Shows", Tab.PODCASTS.displayLabel());
        assertEquals("Settings", Tab.SETTINGS.displayLabel());
        Theme.reset();
        assertEquals("Home", Tab.HOME.displayLabel());
        assertEquals("Search", Tab.SEARCH.displayLabel());
        assertEquals("Library", Tab.LIBRARY.displayLabel());
        assertEquals("Podcasts", Tab.PODCASTS.displayLabel());
        assertEquals(0xFF0B0B0F, Theme.BG);
        assertFalse(Theme.LIGHT_SYSTEM_BARS);
        assertNull(Theme.HOME_TITLE);
    }

    @Test
    public void blendOverBgProducesFullyOpaqueColor() {
        Theme.reset();
        int blended = Theme.blendOverBg(Theme.ACCENT, 0x38);
        Assert.assertEquals(0xFF000000, blended & 0xFF000000);
        // Red channel should sit strictly between BG (0x0B) and ACCENT (0xFF).
        int r = (blended >> 16) & 0xFF;
        Assert.assertTrue(r > 0x0B && r < 0xFF);
    }

    @Test
    public void blendOverBgRespectsZeroAndFullAlphaEndpoints() {
        Theme.reset();
        Assert.assertEquals(Theme.BG, Theme.blendOverBg(Theme.ACCENT, 0));
        Assert.assertEquals(Theme.BG, Theme.blendOverBg(Theme.ACCENT, -10));
        Assert.assertEquals(0xFF000000 | (Theme.ACCENT & 0x00FFFFFF),
                Theme.blendOverBg(Theme.ACCENT, 255));
        Assert.assertEquals(0xFF000000 | (Theme.ACCENT & 0x00FFFFFF),
                Theme.blendOverBg(Theme.ACCENT, 400));
    }
}
