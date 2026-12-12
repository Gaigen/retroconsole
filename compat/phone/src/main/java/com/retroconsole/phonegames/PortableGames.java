package com.retroconsole.phonegames;

import com.retroconsole.client.library.PlayStats;
import com.retroconsole.client.library.SoundPrefs;
import com.retroconsole.library.RomLibrary;
import com.retroconsole.platform.PlayerPaths;
import com.retroconsolemedia.PhoneItem;
import com.retroconsolemedia.api.client.PhoneAppContext;
import com.retroconsolemedia.api.client.PhoneHeldApp;
import com.retroconsolemedia.client.PhoneOverlayScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.ItemStack;

import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Supplier;

import static com.retroconsole.phonegames.PhoneGamesModule.text;

/** Owns the player's one active session independently of any open screen. */
final class PortableGames implements PhoneHeldApp {
    private ActiveGame active;

    Screen library(PhoneAppContext context) {
        return new LibraryScreen(context, this);
    }

    Component start(Minecraft minecraft, PhoneAppContext context, LibraryScreen library, Path corePath, String coreId,
                    RomLibrary.Rom game, boolean resume) {
        if (active != null) return text("already_playing");
        var player = minecraft.player;
        if (player == null) return text("hold_phone");
        var handset = player.getItemInHand(context.hand());
        if (!(handset.getItem() instanceof PhoneItem)) return text("hold_phone");

        var session = new LocalGameSession(corePath, game, PlayerPaths.forPlayer(player.getUUID()), resume);
        active = new ActiveGame(player, handset, PhoneItem.handsetId(handset), coreId, game, session, new GameTexture());
        PlayStats.onLaunch(game.id());
        minecraft.setScreen(screen(minecraft, context, () -> library));
        return null;
    }

    @Override
    public Screen resume(Minecraft minecraft, PhoneAppContext context) {
        if (minecraft.player == null || !ownsDisplay(minecraft, minecraft.player.getItemInHand(context.hand()))) return null;
        return screen(minecraft, context, () -> new LibraryScreen(context, this));
    }

    private Screen screen(Minecraft minecraft, PhoneAppContext context, Supplier<LibraryScreen> library) {
        return new GameScreen(context, active.coreId(), active.game(), active.session(), active.texture(),
                context.handheld() && active.canPlayInHand(minecraft), active::canPlayInHand, active::matches, library);
    }

    @Override
    public void tick(Minecraft minecraft) {
        if (active == null) return;
        var current = active;
        var visible = minecraft.screen instanceof GameScreen screen && screen.uses(current.session());
        var status = current.session().status();
        if (current.running() && !current.holding(minecraft)) {
            current.session().close(true);
            if (visible) minecraft.setScreen(null);
            return;
        }
        if (status == LocalGameSession.Status.PLAYING) {
            current.session().setVolume(SoundPrefs.volume() * minecraft.options.getSoundSourceVolume(SoundSource.MASTER));
        } else if (status != LocalGameSession.Status.LOADING && status != LocalGameSession.Status.CLOSING) {
            active = null;
            current.texture().close(minecraft);
            if (!visible && minecraft.player == current.owner()) {
                var message = warning(status);
                if (message != null) minecraft.player.displayClientMessage(message, true);
            }
        }
    }

    @Override
    public boolean ownsDisplay(Minecraft minecraft, ItemStack handset) {
        return active != null && active.holding(minecraft) && active.matches(handset);
    }

    @Override
    public Frame frame(Minecraft minecraft, ItemStack handset) {
        if (!ownsDisplay(minecraft, handset)) return null;
        if (active.session().status() == LocalGameSession.Status.CLOSING) return Frame.waiting(text("saving"));
        active.texture().update(minecraft, active.session().frame());
        var texture = active.texture().id();
        return texture == null ? Frame.waiting(text("loading")) : new Frame(texture, active.texture().aspect());
    }

    @Override
    public void close(Minecraft minecraft) {
        if (active == null) return;
        active.session().close(true);
        active.session().awaitClose();
        active.texture().close(minecraft);
        active = null;
    }

    static Component warning(LocalGameSession.Status status) {
        return switch (status) {
            case BUSY -> text("busy");
            case OPEN_FAILED, GAME_FAILED -> text("open_failed");
            case RESUME_FAILED -> text("resume_failed");
            case SAVE_FAILED -> text("save_failed");
            default -> null;
        };
    }

    private record ActiveGame(LocalPlayer owner, ItemStack handset, UUID handsetId, String coreId,
                              RomLibrary.Rom game, LocalGameSession session, GameTexture texture) {
        boolean matches(ItemStack stack) {
            return stack.getItem() instanceof PhoneItem
                    && (stack == handset || handsetId != null && handsetId.equals(PhoneItem.handsetId(stack)));
        }

        boolean canPlayInHand(Minecraft minecraft) {
            return minecraft.player == owner && PhoneOverlayScreen.canInteractWithHeldPhone(minecraft)
                    && matches(owner.getMainHandItem());
        }

        boolean holding(Minecraft minecraft) {
            return minecraft.player == owner && owner.isAlive() && !owner.isSpectator()
                    && (matches(owner.getMainHandItem()) || matches(owner.getOffhandItem()));
        }

        boolean running() {
            return switch (session.status()) {
                case LOADING, PLAYING -> true;
                default -> false;
            };
        }
    }
}
