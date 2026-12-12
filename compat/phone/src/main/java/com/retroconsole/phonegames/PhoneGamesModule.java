package com.retroconsole.phonegames;

import com.retroconsolemedia.api.client.PhoneApp;
import com.retroconsolemedia.api.client.PhoneAppRegistrar;
import com.retroconsolemedia.api.client.PhoneHeldApp;
import com.retroconsolemedia.api.client.PhoneModule;
import com.retroconsolemedia.api.client.PhoneOrientation;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.Set;

public final class PhoneGamesModule implements PhoneModule {
    public static final String ID = "retroconsole_phone_games";
    private final PortableGames games = new PortableGames();

    @Override
    public void registerApps(PhoneAppRegistrar apps) {
        apps.register(new PhoneApp(id("library"), text("title"), id("textures/gui/games.png"),
                Set.of(PhoneOrientation.PORTRAIT, PhoneOrientation.LANDSCAPE), games::library));
    }

    @Override
    public void registerHeldApps(java.util.function.Consumer<PhoneHeldApp> registrar) {
        registrar.accept(games);
    }

    static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(ID, path);
    }

    static Component text(String key, Object... args) {
        return Component.translatable(ID + "." + key, args);
    }
}
