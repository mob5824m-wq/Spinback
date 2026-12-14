package com.soniq.base.ui;

import com.soniq.base.R;

/** Bottom navigation destinations. */
public enum Tab {
    HOME("Home", R.drawable.soniq_ic_home),
    SEARCH("Search", R.drawable.soniq_ic_search),
    LIBRARY("Library", R.drawable.soniq_ic_library),
    PODCASTS("Podcasts", R.drawable.soniq_ic_podcast),
    SETTINGS("Settings", R.drawable.soniq_ic_settings);

    public final String label;
    public final int icon;

    public String displayLabel() {
        switch (this) {
            case HOME: return Theme.HOME_LABEL;
            case SEARCH: return Theme.SEARCH_LABEL;
            case LIBRARY: return Theme.LIBRARY_LABEL;
            case PODCASTS: return Theme.PODCASTS_LABEL;
            default: return label;
        }
    }

    Tab(String label, int icon) {
        this.label = label;
        this.icon = icon;
    }
}
