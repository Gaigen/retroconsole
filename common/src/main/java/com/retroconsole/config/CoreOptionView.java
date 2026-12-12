package com.retroconsole.config;

import java.util.List;
import java.util.Locale;

public record CoreOptionView(String key, String description, Value running, Value next,
                             boolean hasOverride, List<Choice> choices) {
    public static final int PAGE_SIZE = 8;
    public static final int MAX_KEY = 256;
    public static final int MAX_TEXT = 512;

    public enum Source { CORE_DEFAULT, PRESET, RETROARCH, RETROCONSOLE }

    public enum Filter {
        ALL, VIDEO, AUDIO, INPUT, CHANGED;

        public String id() { return name().toLowerCase(Locale.ROOT); }

        public static Filter fromId(String id) {
            for (Filter filter : values()) if (filter.id().equals(id)) return filter;
            return ALL;
        }
    }

    public record Value(String text, String label, Source source) {
        public Value(String text, Source source) { this(text, text, source); }
    }

    public record Choice(String value, String label) {}

    public record Page(List<CoreOptionView> options, boolean hasMore) {}
}
