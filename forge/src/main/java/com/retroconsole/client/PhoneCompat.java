package com.retroconsole.client;

import com.retroconsole.phonegames.PhoneGamesModule;
import com.retroconsolemedia.api.forge.RegisterPhoneModulesEvent;
import net.minecraftforge.eventbus.api.IEventBus;

/** Loaded on the client after Pocket Slate is detected. */
public final class PhoneCompat {
    private PhoneCompat() {}

    public static void register(IEventBus modBus) {
        modBus.addListener((RegisterPhoneModulesEvent event) ->
                event.register(PhoneGamesModule.ID, PhoneGamesModule::new));
    }
}
