package com.retroconsole.emu;

import com.retroconsole.platform.PlayerPaths;
import com.retroconsole.platform.SaveFiles;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/** Gives a phone session exclusive use of a save while preserving existing TV-to-TV behavior. */
public final class SaveAccess {
    private static final ThreadLocal<Boolean> OPENING_PHONE = new ThreadLocal<>();
    private static final Map<String, Integer> TV_SESSIONS = new HashMap<>();
    private static final Map<LibretroRuntime, Reservation> ACTIVE = new IdentityHashMap<>();
    private static String phoneSave;

    private SaveAccess() {}

    public static LibretroRuntime openPhone(Supplier<LibretroRuntime> load) {
        OPENING_PHONE.set(true);
        try {
            return load.get();
        } finally {
            OPENING_PHONE.remove();
        }
    }

    public static LibretroRuntime open(Path rom, PlayerPaths paths, Supplier<LibretroRuntime> load) {
        String key = SaveFiles.batterySavePath(paths, rom).toAbsolutePath().normalize().toString()
                .toLowerCase(Locale.ROOT);
        boolean phone = Boolean.TRUE.equals(OPENING_PHONE.get());
        synchronized (SaveAccess.class) {
            if (phone ? phoneSave != null || TV_SESSIONS.containsKey(key) : key.equals(phoneSave)) {
                if (phone) throw new Busy();
                return null;
            }
            if (phone) phoneSave = key;
            else TV_SESSIONS.merge(key, 1, Integer::sum);
        }

        Reservation reservation = new Reservation(key, phone);
        LibretroRuntime runtime = null;
        try {
            runtime = load.get();
            return runtime;
        } finally {
            synchronized (SaveAccess.class) {
                if (runtime == null) release(reservation);
                else ACTIVE.put(runtime, reservation);
            }
        }
    }

    public static synchronized void closed(LibretroRuntime runtime) {
        var reservation = ACTIVE.remove(runtime);
        if (reservation != null) release(reservation);
    }

    private static void release(Reservation reservation) {
        if (reservation.phone()) phoneSave = null;
        else TV_SESSIONS.computeIfPresent(reservation.key(), (key, count) -> count == 1 ? null : count - 1);
    }

    private record Reservation(String key, boolean phone) {}

    public static final class Busy extends RuntimeException {}
}
