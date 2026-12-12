package com.retroconsole.client;

import com.retroconsole.library.GameSystem;
import com.retroconsole.block.ConsoleAccess;
import com.retroconsole.block.RetroConsoleBlockEntity;
import com.retroconsole.block.ScreenBlockEntity;
import com.retroconsole.client.library.ClientPlayerData;
import com.retroconsole.client.library.PlayStats;
import com.retroconsole.library.RomLibrary;
import com.retroconsole.client.library.SaveStates;
import com.retroconsole.config.ConfigAccess;
import com.retroconsole.network.NetAccess;
import com.retroconsole.network.RetroCoreSelectPacket;
import com.retroconsole.network.RetroLibraryPacket;
import com.retroconsole.network.payload.RetroPayloads;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

public class CoreSelectScreen extends TrackedWidgetScreen {

    protected static final org.slf4j.Logger CONTROL_LOG = org.slf4j.LoggerFactory.getLogger("RetroConsole-Control");

    protected enum View { CARDS, LIST, MANUAL }

    protected static final int ITEM_H = 16;
    private static final int CARD_ART_H = 62;
    protected static final int CARD_H = CARD_ART_H + 32;

    // System tab strip of the list view. It scrolls sideways instead of wrapping
    // because a library with a dozen systems would otherwise eat the list height.
    protected static final int TAB_TOP = 48;
    protected int tabTop() { return TAB_TOP; }
    protected static final int TAB_H = 18;
    protected static final int TAB_EDGE = 10;
    protected static final int TAB_ARROW = 12;

    protected static final int COL_PANEL   = 0xFF101318;
    protected static final int COL_PANEL_2 = 0xFF14161C;
    protected static final int COL_EDGE    = 0xFF2A2F3A;
    protected static final int COL_ROW_A   = 0xFF12151C;
    protected static final int COL_ROW_B   = 0xFF14171F;
    protected static final int COL_HOVER   = 0xFF1B1F29;
    protected static final int COL_SEL     = 0xFF232B45;

    protected final BlockPos consolePos;
    protected final RomLibrary lib = new RomLibrary();

    protected View view = View.CARDS;
    protected final List<GameSystem> tabs = new ArrayList<>();
    protected GameSystem activeTab = null;

    protected List<RomLibrary.Rom> shown = new ArrayList<>();
    protected RomLibrary.Rom selectedRom, heroRom;
    protected RomLibrary.Core selectedCore;
    protected final Map<String, String> overrides = new HashMap<>();       // romId -> coreId
    protected final Map<String, String> systemOverrides = new HashMap<>(); // systemId -> coreId

    protected double scrollRoms, targetRoms, scrollCores, targetCores, scrollCards, targetCards;
    protected int pickerScroll;
    protected int tabScroll;

    protected EditBox searchBox;
    protected Button startBtn, pickCoreBtn, backBtn, modeBtn, folderBtn, settingsBtn, helpBtn, appearanceBtn;
    private LibraryButton manageBtn;
    private Button accessBtn;
    private ConsoleAccess consoleAccess = ConsoleAccess.OPEN;
    private PortableLaunch portableLaunch;

    @FunctionalInterface
    public interface PortableLaunch {
        boolean open(RomLibrary.Rom game, RomLibrary.Core core, boolean resume);
    }

    public void attachPortableLauncher(PortableLaunch launch) {
        portableLaunch = launch;
    }

    public void hideDesktopControls() {
        settingsBtn.visible = false;
        appearanceBtn.visible = false;
    }

    public boolean hasLibraryPopup() {
        return showHelp || showCorePicker || popupSystem != null;
    }
    protected boolean showHelp, showCorePicker;
    protected boolean serverLibrary;
    protected boolean libraryLoading;
    protected long lastClickTime;
    protected RomLibrary.Rom lastClicked;

    protected GameSystem popupSystem;
    protected List<RomLibrary.Rom> popupRoms = List.of();
    protected int popupScroll;

    public CoreSelectScreen(BlockPos consolePos) {
        super(ModTexts.c("gui.title"));
        this.consolePos = consolePos;
    }

    public BlockPos consolePos() {
        return consolePos;
    }

    @Override
    protected void init() {
        super.init();
        serverLibrary = portableLaunch == null && ClientLibraryCache.useServerLibrary();

        backBtn = addRenderableWidget(button(Component.literal("⌂"), b -> {
            view = View.CARDS;
            modeBtn.setMessage(viewLabel());
            blip(1.2f);
        }).pos(10, 22).size(20, 18).build());

        searchBox = new EditBox(this instanceof ModernCoreSelectScreen ? UiTypography.editingFont(font) : font, 36, 24, Math.min(140, width - 216), 16, ModTexts.c("gui.search"));
        searchBox.setHint(this instanceof ModernCoreSelectScreen ? UiTypography.text(ModTexts.c("gui.search.hint")) : ModTexts.c("gui.search.hint"));
        searchBox.setResponder(s -> refreshShown());
        addRenderableWidget(searchBox);

        folderBtn = addRenderableWidget(button(ModTexts.c("gui.folder"),
                        b -> Util.getPlatform().openFile(RomLibrary.ensureDir(currentFolder()).toFile()))
                .pos(width - 104, 22).size(44, 18).build());
        folderBtn.active = !serverLibrary;

        settingsBtn = addRenderableWidget(button(ModTexts.c("gui.settings"),
                        b -> { blip(1.1f); ConfigAccess.openScreen(Minecraft.getInstance(), this); })
                .pos(width - 56, 22).size(20, 18)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(ModTexts.c("gui.settings.tooltip")))
                .build());

        helpBtn = addRenderableWidget(button(Component.literal("?"), b -> showHelp = !showHelp)
                .pos(width - 32, 22).size(20, 18).build());

        modeBtn = addRenderableWidget(button(viewLabel(), b -> {
            view = switch (view) {
                case CARDS -> View.LIST;
                case LIST -> View.MANUAL;
                case MANUAL -> View.CARDS;
            };
            b.setMessage(viewLabel());
            blip(1.2f);
            refreshShown();
            ensureActiveTabVisible();
        }).pos(width - 172, 22).size(64, 18).build());

        pickCoreBtn = addRenderableWidget(button(ModTexts.c("gui.core_picker"),
                        b -> { if (selectedRom != null) { showCorePicker = true; pickerScroll = 0; } })
                .pos(width - 86, height - 51).size(76, this instanceof ModernCoreSelectScreen ? 20 : 18).build());

        startBtn = addRenderableWidget(button(ModTexts.c("gui.start"),
                        b -> startEmulator())
                .pos(width / 2 - 60, height - 26).size(120, 20).build());

        appearanceBtn = addRenderableWidget(button(Component.literal("UI"), b -> {
            savePrefs();
            minecraft.setScreen(new UiAppearanceScreen(this, () -> ClientUi.library(consolePos)));
        }).pos(width - 32, 2).size(20, this instanceof ModernCoreSelectScreen ? 18 : 16)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(ModTexts.c("appearance.title"))).build());

        int manageWidth = Math.max(86, textWidth(ModTexts.s("library.manage")) + 16);
        manageBtn = new LibraryButton(0, 0, manageWidth, 18, ModTexts.c("library.manage"), b -> manageSelection());
        manageBtn.visible = false;
        addWidget(manageBtn);

        int accessX = 14 + textWidth(this instanceof ModernCoreSelectScreen ? "RETROCONSOLE" : "§lRETRO CONSOLE");
        accessBtn = addRenderableWidget(button(ModTexts.c("access.button"), b -> openConsoleAccess())
                .pos(accessX, 4).size(52, 18)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(ModTexts.c("access.title"))).build());
        accessBtn.visible = canEditConsole();
        refreshCatalog();
    }

    private RetroConsoleBlockEntity worldConsole() {
        if (portableLaunch != null || consolePos == null || minecraft == null || minecraft.level == null) return null;
        return minecraft.level.getBlockEntity(consolePos) instanceof RetroConsoleBlockEntity console ? console : null;
    }

    private boolean canEditConsole() {
        return worldConsole() != null && minecraft.player != null
                && (minecraft.player.hasPermissions(2) || minecraft.isLocalServer())
                && NetAccess.canSendToServer(RetroPayloads.CONSOLE_ACCESS);
    }

    private void openConsoleAccess() {
        var console = worldConsole();
        if (console == null || console.getConsoleId() == null || !canEditConsole()) return;
        var core = view == View.MANUAL ? selectedCore : coreFor(selectedRom);
        minecraft.setScreen(new ConsoleAccessScreen(this, consolePos, console.getConsoleId(), console.access(),
                selectedRom == null ? "" : selectedRom.id(), core == null ? "" : core.id()));
    }

    private ConsoleAccess currentAccess() {
        var console = worldConsole();
        return console == null ? ConsoleAccess.OPEN : console.access();
    }

    private void refreshCatalog() {
        consoleAccess = currentAccess();
        selectedRom = null;
        selectedCore = null;
        popupSystem = null;
        showCorePicker = false;
        if (serverLibrary) {
            libraryLoading = true;
            ClientLibraryCache.request(consolePos);
        } else {
            lib.scan();
            lib.roms.removeIf(rom -> !consoleAccess.allowsRom(rom.id()));
            lib.cores.removeIf(core -> !consoleAccess.allowsCore(core.id()));
            onLibraryReady();
        }
    }

    /** Called from ClientPacketHandlers when the server catalog arrives. */
    public void onServerLibraryReceived(RetroLibraryPacket pkt) {
        if (!pkt.consolePos().equals(consolePos)) return;
        if (!libraryLoading) return;
        lib.loadFromNetwork(pkt);
        libraryLoading = false;
        onLibraryReady();
    }

    @Override
    public void tick() {
        super.tick();
        if (!consoleAccess.equals(currentAccess())) refreshCatalog();
        if (libraryLoading) {
            ClientLibraryCache.poll(consolePos).ifPresent(this::onServerLibraryReceived);
        }
    }

    protected void onLibraryReady() {
        rebuildTabs();
        loadPrefs();
        if (!consoleAccess.core().isEmpty()) selectedCore = coreById(consoleAccess.core());
        String heroId = PlayStats.lastPlayedRomId();
        heroRom = heroId == null ? null
                : lib.roms.stream().filter(r -> r.id().equals(heroId)).findFirst().orElse(null);
        if (heroRom != null) TextureCache.invalidate(SaveStates.thumbFor(heroRom.id()));
        if (!serverLibrary) {
            for (GameSystem s : tabs) ArtGenerator.ensure(s);
        }
        refreshShown();
    }

    protected Component viewLabel() {
        return switch (view) {
            case CARDS -> ModTexts.c("gui.view.cards");
            case LIST -> ModTexts.c("gui.view.list");
            case MANUAL -> ModTexts.c("gui.view.manual");
        };
    }

    protected void rebuildTabs() {
        tabs.clear();
        for (GameSystem s : GameSystem.all()) {
            boolean hasGames = lib.roms.stream().anyMatch(r -> r.system() == s);
            boolean hasCores = lib.cores.stream().anyMatch(c -> c.system() == s);
            if (hasGames || hasCores) tabs.add(s);
        }
        if (activeTab != null && !tabs.contains(activeTab)) activeTab = null;
    }

    protected void refreshShown() {
        String q = searchBox == null ? "" : searchBox.getValue().toLowerCase(Locale.ROOT).trim();
        shown = lib.roms.stream()
                .filter(r -> view != View.LIST || activeTab == null || r.system() == activeTab)
                .filter(r -> q.isEmpty() || r.displayName().toLowerCase(Locale.ROOT).contains(q))
                .sorted(Comparator
                        .comparing((RomLibrary.Rom r) -> !PlayStats.favorite(r.id()))
                        .thenComparing(r -> r.displayName().toLowerCase(Locale.ROOT)))
                .toList();
        targetRoms = scrollRoms = 0;
        if (selectedRom != null && !shown.contains(selectedRom)) selectedRom = null;
    }

    protected RomLibrary.Core coreById(String id) {
        if (id == null) return null;
        for (RomLibrary.Core c : lib.cores) if (c.id().equals(id)) return c;
        return null;
    }

    protected RomLibrary.Core coreForSystem(GameSystem s) {
        RomLibrary.Core c = coreById(systemOverrides.get(s.id));
        if (c != null) return c;
        for (String hint : s.coreHints)
            for (RomLibrary.Core core : lib.cores)
                if (core.id().toLowerCase(Locale.ROOT).contains(hint)) return core;
        return null;
    }

    /** Core for a game: per-file player choice → per-system choice → system priorities. */
    protected RomLibrary.Core coreFor(RomLibrary.Rom rom) {
        if (rom == null) return null;
        if (!consoleAccess.core().isEmpty()) return coreById(consoleAccess.core());
        RomLibrary.Core c = coreById(overrides.get(rom.id()));
        return c != null ? c : coreForSystem(rom.system());
    }

    protected Path currentFolder() {
        if (view == View.LIST && activeTab != null && activeTab != GameSystem.OTHER)
            return RomLibrary.romsDir().resolve(activeTab.folder);
        return RomLibrary.romsDir();
    }

    protected void startEmulator() {
        startEmulator(false);
    }

    protected void startEmulator(boolean loadAuto) {
        if (selectedRom == null) return;
        RomLibrary.Core core = view == View.MANUAL ? selectedCore : coreFor(selectedRom);
        if (core == null) {
            if (view != View.MANUAL && !lib.cores.isEmpty()) {
                showCorePicker = true;
                pickerScroll = 0;
                blip(1.2f);
            }
            return;
        }
        if (portableLaunch != null) {
            if (portableLaunch.open(selectedRom, core, loadAuto)) savePrefs();
            return;
        }
        if (!currentAccess().allows(core.id(), selectedRom.id())) return;
        savePrefs();
        PlayStats.onLaunch(selectedRom.id());
        blip(2.0f);
        CONTROL_LOG.info("[control] UI launch pos={} core={} rom={} loadAuto={} view={} system={} gameCore={} systemCore={}",
                consolePos, core.id(), selectedRom.id(), loadAuto, view, selectedRom.system().id,
                overrides.get(selectedRom.id()), systemOverrides.get(selectedRom.system().id));
        NetAccess.sendToServer(RetroPayloads.CORE_SELECT,
                new RetroCoreSelectPacket(consolePos, core.id(), selectedRom.id(), loadAuto));
        Minecraft.getInstance().setScreen(
                new TvScreen(consolePos, resolveConsoleId(), selectedRom.id(), selectedRom.system().id, core.id()));
    }

    protected UUID resolveConsoleId() {
        var level = Minecraft.getInstance().level;
        if (level == null) return null;
        if (level.getBlockEntity(consolePos) instanceof RetroConsoleBlockEntity console) {
            UUID id = console.getConsoleId();
            if (id != null) return id;
        }
        for (Direction d : Direction.values()) {
            BlockPos n = consolePos.relative(d);
            if (level.getBlockEntity(n) instanceof ScreenBlockEntity screen) {
                UUID id = screen.getConsoleId();
                if (id != null) return id;
            }
        }
        return null;
    }

    protected List<RomLibrary.Rom> romsOf(GameSystem s) {
        return lib.roms.stream().filter(r -> r.system() == s)
                .sorted(Comparator
                        .comparing((RomLibrary.Rom r) -> !PlayStats.favorite(r.id()))
                        .thenComparing(r -> r.displayName().toLowerCase(Locale.ROOT)))
                .toList();
    }

    protected void openPopup(GameSystem s) {
        popupSystem = s;
        popupRoms = romsOf(s);
        popupScroll = 0;
        selectedRom = popupRoms.isEmpty() ? null : popupRoms.get(0);
        blip(1.2f);
    }

    /** Popup geometry: [x, y, w, h, visible rows]. */
    protected int[] popupGeom() {
        int w = Math.min(width - 60, 440);
        int visible = Math.max(3, Math.min(Math.max(popupRoms.size(), 1), (height - 140) / ITEM_H));
        int h = visible * ITEM_H + 66;
        return new int[]{(width - w) / 2, (height - h) / 2, w, h, visible};
    }

    protected void renderGamePopup(GuiGraphics g, int mx, int my) {
        int[] geo = popupGeom();
        int x = geo[0], y = geo[1], w = geo[2], h = geo[3], visible = geo[4];
g.pose().pushPose(); g.pose().translate(0,0,400); try {
        g.fill(0, 0, width, height, 0xB0000000);
        g.fill(x - 1, y - 1, x + w + 1, y + h + 1, 0xFF3C4250);
        g.fill(x, y, x + w, y + h, COL_PANEL_2);
        g.fill(x, y, x + w, y + 2, popupSystem.color);

        long total = popupRoms.stream().mapToLong(r -> PlayStats.playtimeSec(r.id())).sum();
        drawText(g, "§l" + ModTexts.fullName(popupSystem), x + 12, y + 10, 0xFFFFFFFF);
        String hdr = popupRoms.size() + " " + ModTexts.gamesWord(popupRoms.size())
                + (total > 0 ? " • " + PlayStats.formatPlaytime(total) : "");
        drawText(g, hdr, x + w - textWidth(hdr) - 12, y + 10, 0xFF9098A0);

        int listY = y + 26;
        for (int i = popupScroll; i < popupRoms.size() && i < popupScroll + visible; i++) {
            int ry = listY + (i - popupScroll) * ITEM_H;
            RomLibrary.Rom rom = popupRoms.get(i);
            boolean sel = rom.equals(selectedRom);
            boolean hover = mx >= x + 6 && mx < x + w - 6 && my >= ry && my < ry + ITEM_H;
            boolean playable = coreFor(rom) != null;
            boolean fav = PlayStats.favorite(rom.id());
            g.fill(x + 6, ry, x + w - 6, ry + ITEM_H - 1,
                    sel ? COL_SEL : hover ? COL_HOVER : (i % 2 == 0 ? COL_ROW_A : COL_ROW_B));
            g.fill(x + 6, ry, x + 9, ry + ITEM_H - 1, playable ? popupSystem.color : 0xFF404040);

            long pt = PlayStats.playtimeSec(rom.id());
            String right = (SaveStates.hasSave(rom.id()) ? "§a●§r " : "")
                    + (pt > 0 ? "§7" + PlayStats.formatPlaytime(pt) + "§r  " : "")
                    + "§8" + formatSize(rom.size());
            int rightW = textWidth(right);
            String name = trimText(rom.displayName(),
                    w - 40 - rightW - (fav ? 12 : 0));
            int color = !playable ? 0xFF707070 : sel ? 0xFF80FF90 : hover ? 0xFFFFFFFF : 0xFFC8C8C8;
            drawText(g, (fav ? "§e★ §r" : "") + name, x + 14, ry + 4, color);
            drawText(g, right, x + w - rightW - 10, ry + 4, 0xFFFFFFFF);
        }
        if (popupRoms.isEmpty())
            centerText(g, serverLibrary
                            ? ModTexts.s("empty.popup.server", popupSystem.folder)
                            : ModTexts.s("empty.popup.local", popupSystem.folder),
                    x + w / 2, listY + 16, 0xFF808890);

        RomLibrary.Core core = coreFor(selectedRom);
        boolean hasSave = selectedRom != null && SaveStates.hasSave(selectedRom.id());
        String foot = selectedRom == null ? ModTexts.s("popup.close")
                : core != null ? (hasSave
                    ? ModTexts.s("popup.continue")
                    : ModTexts.s("popup.launch"))
                : ModTexts.s("popup.pick_core");
        drawText(g, foot, x + 12, y + h - 16, 0xFFFFFFFF);
    } finally { g.pose().popPose(); }
}

    protected Button.Builder button(Component message, Button.OnPress action) {
        return Button.builder(message, action);
    }

    protected void drawText(GuiGraphics g, String text, int x, int y, int color) {
        g.drawString(font, text, x, y, color);
    }

    protected void drawText(GuiGraphics g, String text, int x, int y, int color, boolean shadow) {
        g.drawString(font, text, x, y, color, shadow);
    }

    protected void centerText(GuiGraphics g, String text, int x, int y, int color) {
        g.drawCenteredString(font, text, x, y, color);
    }

    protected int textWidth(String text) { return font.width(text); }
    protected String trimText(String text, int width) { return font.plainSubstrByWidth(text, Math.max(0, width)); }
    protected int coreW() { return width / 2 - 18; }
    protected int gameX() { return view == View.LIST ? 10 : width / 2 + 8; }
    protected int gameW() { return view == View.LIST ? width - 20 : width / 2 - 18; }

    protected int listTop() { return view == View.LIST ? 70 : 48; }
    protected int listHeight() { return ((height - listTop() - 58) / ITEM_H) * ITEM_H; }
    protected int cardCols() { return Math.max(2, (width - 20) / 168); }
    protected int cardW() { return (width - 20 - (cardCols() - 1) * 8) / cardCols(); }
    protected int heroY() { return 54; }
    protected int cardsTop() { return heroY() + (heroRom == null ? 0 : 76); }

    @Override
    public void renderBackground(GuiGraphics g) {
        g.fill(0, 0, width, height, 0xE00C0E12);
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        renderBackground(g);
        scrollRoms = approach(scrollRoms, targetRoms);
        scrollCores = approach(scrollCores, targetCores);
        scrollCards = approach(scrollCards, targetCards);

        boolean cards = view == View.CARDS;
        searchBox.visible = !cards;
        backBtn.visible = !cards;
        startBtn.visible = !cards;
        if (cards) pickCoreBtn.visible = false;

        accessBtn.visible = canEditConsole() && !showHelp && !showCorePicker && popupSystem == null;
        renderHeader(g);
        if (libraryLoading) {
            centerText(g, ModTexts.s("gui.loading"), width / 2, height / 2, 0xFFC0C8D0);
            renderTrackedWidgets(g, mx, my, pt);
            return;
        }
        if (cards) {
            String stats = lib.roms.size() + " " + ModTexts.gamesWord(lib.roms.size())
                    + " • " + lib.cores.size() + " " + ModTexts.coresWord(lib.cores.size());
            if (serverLibrary) stats += " " + ModTexts.s("gui.server_tag");
            renderStats(g, stats);
        }

        switch (view) {
            case CARDS -> renderCards(g, mx, my);
            case LIST -> {
                renderTabs(g, mx, my);
                renderPanel(g);
                renderGameList(g, mx, my, gameX(), gameW());
                renderInfoBar(g);
            }
            case MANUAL -> {
                renderPanel(g);
                renderCoreList(g, mx, my);
                renderGameList(g, mx, my, gameX(), gameW());
                renderInfoBar(g);
            }
        }

        renderTrackedWidgets(g, mx, my, pt);
        if (view == View.CARDS) renderCardTextures(g);
        if (popupSystem != null && view == View.CARDS) renderGamePopup(g, mx, my);
        renderManageButton(g, mx, my, pt);
        if (showHelp) renderHelp(g);
        if (showCorePicker) renderCorePicker(g, mx, my);
    }

    protected void renderHeader(GuiGraphics g) {
        g.fill(0, 0, width, 46, COL_PANEL_2);
        g.fill(0, 45, width, 46, COL_EDGE);
        drawText(g, "§lRETRO CONSOLE", 10, 8, 0xFFE0E0E0);
    }

    protected void renderStats(GuiGraphics g, String stats) {
        int x = accessBtn.visible ? accessBtn.getX() + accessBtn.getWidth() + 6 : 110;
        drawText(g, "§8" + trimText(stats, Math.max(0, manageButtonRight() - manageBtn.getWidth() - x - 6)),
                x, 8, 0xFFFFFFFF);
    }

    protected int manageButtonRight() { return width - 40; }
    protected int manageButtonY() { return 2; }

    private void renderManageButton(GuiGraphics g, int mx, int my, float partialTick) {
        boolean popup = popupSystem != null && view == View.CARDS;
        var core = view == View.MANUAL ? selectedCore : coreFor(selectedRom);
        manageBtn.visible = portableLaunch == null && (selectedRom != null && NetAccess.canSendToServer(RetroPayloads.GAME_SAVES_REQUEST)
                || core != null && NetAccess.canSendToServer(RetroPayloads.LIBRARY_CORE_SETTINGS_REQUEST))
                && !showHelp && !showCorePicker;
        if (!manageBtn.visible) return;
        if (popup) {
            int[] geo = popupGeom();
            manageBtn.setPosition(geo[0] + geo[2] - manageBtn.getWidth() - 8, geo[1] + geo[3] - 23);
        } else {
            manageBtn.setPosition(manageButtonRight() - manageBtn.getWidth(), manageButtonY());
        }
        g.pose().pushPose();
        if (popup) g.pose().translate(0, 0, 410);
        manageBtn.render(g, mx, my, partialTick);
        g.pose().popPose();
    }

    private void manageSelection() {
        RomLibrary.Core core = view == View.MANUAL ? selectedCore : coreFor(selectedRom);
        if (selectedRom == null && core == null) return;
        savePrefs();
        minecraft.setScreen(new TvMenu(this, core == null ? "" : core.id(),
                selectedRom == null ? "" : selectedRom.id(),
                selectedRom != null ? selectedRom.displayName() : core.displayName()));
    }

    protected void renderPanel(GuiGraphics g) {
        int top = listTop(), viewH = listHeight();
        g.fill(8, top - 3, width - 8, top + viewH + 3, COL_PANEL);
        g.fill(8, top - 3, width - 8, top - 2, COL_EDGE);
    }

    protected void renderCards(GuiGraphics g, int mx, int my) {
        if (heroRom != null) renderHero(g, mx, my);
        if (tabs.isEmpty()) {
            centerText(g, emptyLibraryHint(), width / 2, height / 2, 0xFF808890);
            return;
        }
        int cols = cardCols(), cw = cardW(), top = cardsTop();
        g.enableScissor(0, top - 4, width, height - 6);
        for (int i = 0; i < tabs.size(); i++) {
            int x = 10 + (i % cols) * (cw + 8);
            int y = top + (i / cols) * (CARD_H + 8) - (int) scrollCards;
            if (y + CARD_H < top - 4 || y > height) continue;
            renderCard(g, tabs.get(i), x, y, cw, mx, my);
        }
        g.disableScissor();
    }

    protected void renderCard(GuiGraphics g, GameSystem s, int x, int y, int w, int mx, int my) {
        boolean hover = mx >= x && mx < x + w && my >= y && my < y + CARD_H && my >= cardsTop() - 4;
        long games = lib.roms.stream().filter(r -> r.system() == s).count();
        boolean hasCore = coreForSystem(s) != null;

        g.fill(x - 1, y - 1, x + w + 1, y + CARD_H + 1, hover ? 0xFF4A5468 : COL_EDGE);
        g.fill(x, y, x + w, y + CARD_H, hover ? COL_HOVER : COL_PANEL_2);

        int artH = CARD_ART_H;
        g.fill(x, y, x + w, y + artH, dim(s.color, 0.15f));
        g.fill(x, y + artH, x + w, y + artH + 2, s.color);

        drawText(g, trimText(ModTexts.tab(s), w - 12), x + 6, y + artH + 7, 0xFFFFFFFF);
        long played = lib.roms.stream().filter(r -> r.system() == s)
                .mapToLong(r -> PlayStats.playtimeSec(r.id())).sum();
        String info = games + " " + ModTexts.gamesWord(games)
                + (hasCore ? "" : ModTexts.s("card.no_core"))
                + (played > 0 ? "  §8" + PlayStats.formatPlaytime(played) : "");
        drawText(g, trimText(info, w - 12), x + 6, y + artH + 19, 0xFF9098A0);
    }

    protected void renderHero(GuiGraphics g, int mx, int my) {
        int x = 10, y = heroY(), w = width - 20, h = 68;
        boolean hover = mx >= x && mx < x + w && my >= y && my < y + h;
        g.fill(x - 1, y - 1, x + w + 1, y + h + 1, hover ? 0xFF4A5468 : COL_EDGE);
        g.fill(x, y, x + w, y + h, hover ? COL_SEL : COL_PANEL_2);

        int tw = 84;
        g.fill(x + 4, y + 4, x + 4 + tw, y + h - 4, dim(heroRom.system().color, 0.15f));

        int tx = x + tw + 14;
        drawText(g, ModTexts.s("hero.continue_label"), tx, y + 9, 0xFFFFFFFF);
        drawText(g, "§l" + trimText(heroRom.displayName(), w - tw - 60),
                tx, y + 22, hover ? 0xFF80FF90 : 0xFFFFFFFF);
        String line = ModTexts.fullName(heroRom.system());
        long pt = PlayStats.playtimeSec(heroRom.id());
        if (pt > 0) line += ModTexts.s("hero.played") + PlayStats.formatPlaytime(pt);
        long st = SaveStates.saveTime(heroRom.id());
        if (st > 0) line += ModTexts.s("hero.save") + PlayStats.formatAgo(st);
        drawText(g, trimText(line, w - tw - 60), tx, y + 38, 0xFF9098A0);
        drawText(g, portableLaunch != null && width < 380
                ? Component.translatable("retroconsole_phone_games.hero_hint").getString() : ModTexts.s("hero.hint"), tx, y + 52, 0xFF707880);

        g.pose().pushPose();
        g.pose().translate(x + w - 24, y + h / 2f - 8, 0);
        g.pose().scale(2f, 2f, 1f);
        drawText(g, "▶", 0, 0, hover ? 0xFF80FF90 : 0xFF506050);
        g.pose().popPose();
    }

    /** Card textures over buttons — no extra dimming renderBackground from super.render(). */
    protected void renderCardTextures(GuiGraphics g) {
        if (heroRom != null) {
            int x = 10, y = heroY(), h = 68, tw = 84;
            TextureCache.Tex thumb = TextureCache.get(SaveStates.thumbFor(heroRom.id()));
            if (thumb != null) {
                g.blit(thumb.location(), x + 4, y + 4, tw, h - 8, 0f, 0f, thumb.width(), thumb.height(), thumb.width(), thumb.height());
            } else {
                g.fill(x + 4, y + 4, x + 4 + tw, y + h - 4, dim(heroRom.system().color, 0.3f));
                centerText(g, heroRom.system().badge, x + 4 + tw / 2, y + h / 2 - 4, 0xFFFFFFFF);
            }
        }
        if (tabs.isEmpty()) return;
        int cols = cardCols(), cw = cardW(), top = cardsTop();
        g.enableScissor(0, top - 4, width, height - 6);
        for (int i = 0; i < tabs.size(); i++) {
            GameSystem s = tabs.get(i);
            int x = 10 + (i % cols) * (cw + 8);
            int y = top + (i / cols) * (CARD_H + 8) - (int) scrollCards;
            if (y + CARD_H < top - 4 || y > height) continue;
            int artH = CARD_ART_H;
            TextureCache.Tex art = serverLibrary
                    ? ClientArtCache.get(s.folder)
                    : TextureCache.get(ArtGenerator.artDir().resolve(s.folder + ".png"));
            if (art != null) {
                g.blit(art.location(), x, y, cw, artH, 0f, 0f, art.width(), art.height(), art.width(), art.height());
            } else {
                g.fill(x, y, x + cw, y + artH, dim(s.color, 0.22f));
                g.fill(x, y + artH - 12, x + cw, y + artH, dim(s.color, 0.35f));
                g.pose().pushPose();
                g.pose().translate(x + cw / 2f, y + artH / 2f - 8, 0);
                g.pose().scale(2f, 2f, 1f);
                centerText(g, s.badge, 0, 0, 0xFFFFFFFF);
                g.pose().popPose();
            }
        }
        g.disableScissor();
    }

    /** Unscrolled tab rectangles: [x, w, index]; index -1 = "All". */
    protected List<int[]> tabRectsRaw() {
        boolean counts = tabCountsFit();
        List<int[]> out = new ArrayList<>();
        int x = 0;
        for (int i = -1; i < tabs.size(); i++) {
            int w = textWidth(tabLabel(i < 0 ? null : tabs.get(i), counts)) + 14;
            out.add(new int[]{x, w, i});
            x += w + 3;
        }
        return out;
    }

    /** Tab rectangles as drawn: strip offset applied, in screen coordinates. */
    protected List<int[]> tabRects() {
        int origin = tabOriginX() - tabScroll;
        List<int[]> out = new ArrayList<>();
        for (int[] r : tabRectsRaw()) out.add(new int[]{origin + r[0], r[1], r[2]});
        return out;
    }

    protected int tabsWidth() {
        List<int[]> raw = tabRectsRaw();
        return raw.isEmpty() ? 0 : raw.get(raw.size() - 1)[0] + raw.get(raw.size() - 1)[1];
    }

    protected boolean tabsOverflow() {
        return tabsWidth() > width - 2 * TAB_EDGE;
    }

    /** Left edge of the strip; the arrow buttons take TAB_ARROW on each side when it scrolls. */
    protected int tabOriginX() {
        return TAB_EDGE + (tabsOverflow() ? TAB_ARROW : 0);
    }

    protected int tabViewportW() {
        return Math.max(1, width - 2 * TAB_EDGE - (tabsOverflow() ? 2 * TAB_ARROW : 0));
    }

    protected int maxTabScroll() {
        return Math.max(0, tabsWidth() - tabViewportW());
    }

    protected void clampTabScroll() {
        tabScroll = Math.max(0, Math.min(tabScroll, maxTabScroll()));
    }

    protected int[] tabArrowRect(boolean left) {
        int x = left ? TAB_EDGE : width - TAB_EDGE - TAB_ARROW;
        return new int[]{x, tabTop(), TAB_ARROW, TAB_H};
    }

    protected boolean tabArrowHit(double mx, double my, boolean left) {
        int[] r = tabArrowRect(left);
        return mx >= r[0] && mx < r[0] + r[2] && my >= r[1] && my < r[1] + r[3];
    }

    protected void scrollTabs(int dir) {
        tabScroll += dir * Math.max(ITEM_H, tabViewportW() - 30);
        clampTabScroll();
        blip(1.0f);
    }

    /** Scrolls the strip just enough to show a drawn tab rectangle. */
    protected void ensureTabVisible(int[] rect) {
        if (!tabsOverflow()) {
            tabScroll = 0;
            return;
        }
        int origin = tabOriginX(), viewW = tabViewportW();
        if (rect[0] < origin) tabScroll -= origin - rect[0];
        else if (rect[0] + rect[1] > origin + viewW) tabScroll += rect[0] + rect[1] - origin - viewW;
        clampTabScroll();
    }

    protected void ensureActiveTabVisible() {
        int index = activeTab == null ? -1 : tabs.indexOf(activeTab);
        for (int[] rect : tabRects()) {
            if (rect[2] == index) {
                ensureTabVisible(rect);
                return;
            }
        }
    }

    protected boolean tabCountsFit() {
        int x = 10;
        for (int i = -1; i < tabs.size(); i++)
            x += textWidth(tabLabel(i < 0 ? null : tabs.get(i), true)) + 17;
        return x <= width - 10;
    }

    protected String tabLabel(GameSystem s, boolean counts) {
        if (s == null) {
            return ModTexts.tabLabel(null, counts, lib.roms.size());
        }
        if (!counts) return ModTexts.tab(s);
        long n = lib.roms.stream().filter(r -> r.system() == s).count();
        return ModTexts.tabLabel(s, true, n);
    }

    protected void renderTabs(GuiGraphics g, int mx, int my) {
        clampTabScroll();
        boolean counts = tabCountsFit();
        boolean overflow = tabsOverflow();
        int viewX = tabOriginX(), viewW = tabViewportW();
        g.enableScissor(viewX, tabTop(), viewX + viewW, tabTop() + TAB_H);
        for (int[] rect : tabRects()) {
            GameSystem s = rect[2] < 0 ? null : tabs.get(rect[2]);
            boolean active = activeTab == s;
            boolean hover = mx >= rect[0] && mx < rect[0] + rect[1] && my >= tabTop() && my < tabTop() + TAB_H;
            g.fill(rect[0], tabTop(), rect[0] + rect[1], tabTop() + TAB_H,
                    active ? COL_SEL : hover ? COL_HOVER : COL_PANEL);
            g.fill(rect[0], tabTop() + TAB_H - 2, rect[0] + rect[1], tabTop() + TAB_H,
                    active ? (s == null ? 0xFF80A0FF : s.color) : COL_EDGE);
            centerText(g, tabLabel(s, counts),
                    rect[0] + rect[1] / 2, tabTop() + 5, active ? 0xFFFFFFFF : hover ? 0xFFD0D0D0 : 0xFF909090);
        }
        g.disableScissor();
        if (overflow) {
            drawTabArrow(g, mx, my, true, tabScroll > 0);
            drawTabArrow(g, mx, my, false, tabScroll < maxTabScroll());
        }
    }

    protected void drawTabArrow(GuiGraphics g, int mx, int my, boolean left, boolean enabled) {
        int[] r = tabArrowRect(left);
        boolean hover = enabled && mx >= r[0] && mx < r[0] + r[2] && my >= r[1] && my < r[1] + r[3];
        g.fill(r[0], r[1], r[0] + r[2], r[1] + r[3], hover ? COL_HOVER : COL_PANEL_2);
        g.fill(left ? r[0] + r[2] - 1 : r[0], r[1], left ? r[0] + r[2] : r[0] + 1, r[1] + r[3], COL_EDGE);
        centerText(g, left ? "\u25C0" : "\u25B6",
                r[0] + r[2] / 2, r[1] + 5, enabled ? (hover ? 0xFFFFFFFF : 0xFFB0B8C0) : 0xFF404850);
    }

    protected void renderGameList(GuiGraphics g, int mx, int my, int x, int w) {
        int top = listTop(), viewH = listHeight();
        int first = (int) (scrollRoms / ITEM_H);
        for (int i = first; i < shown.size(); i++) {
            int y = top + i * ITEM_H - (int) scrollRoms;
            if (y > top + viewH - ITEM_H) break;
            RomLibrary.Rom rom = shown.get(i);
            boolean sel = rom.equals(selectedRom);
            boolean hover = mx >= x && mx < x + w && my >= y && my < y + ITEM_H;
            boolean playable = view == View.MANUAL || coreFor(rom) != null;
            boolean fav = PlayStats.favorite(rom.id());

            g.fill(x, y, x + w, y + ITEM_H - 1,
                    sel ? COL_SEL : hover ? COL_HOVER : (i % 2 == 0 ? COL_ROW_A : COL_ROW_B));
            g.fill(x, y, x + 3, y + ITEM_H - 1, playable ? rom.system().color : 0xFF404040);

            int textX = x + 8;
            if (sel && (Util.getMillis() / 400) % 2 == 0)
                drawText(g, "►", textX, y + 4, 0xFF80FF90);
            textX += 10;

            String badge = rom.system().badge;
            int badgeW = textWidth(badge) + 6;
            g.fill(textX, y + 2, textX + badgeW, y + ITEM_H - 3,
                    playable ? rom.system().color : 0xFF505050);
            drawText(g, badge, textX + 3, y + 4, 0xFF101010, false);

            long pt = PlayStats.playtimeSec(rom.id());
            String right = (SaveStates.hasSave(rom.id()) ? "§a●§r " : "")
                    + (pt > 0 ? "§7" + PlayStats.formatPlaytime(pt) + "§r  " : "")
                    + "§8" + formatSize(rom.size());
            int rightW = textWidth(right);

            String warn = rom.misplaced() ? " ⚠" : "";
            int nameX = textX + badgeW + 6;
            int avail = x + w - nameX - rightW - 12 - (fav ? 12 : 0) - textWidth(warn);
            String name = trimText(rom.displayName(), avail);
            int color = !playable ? 0xFF707070 : sel ? 0xFF80FF90 : hover ? 0xFFFFFFFF : 0xFFC8C8C8;
            drawText(g, (fav ? "§e★ §r" : "") + name + warn, nameX, y + 4, color);
            drawText(g, right, x + w - rightW - 4, y + 4, 0xFFFFFFFF);
        }
        renderScrollbar(g, x + w, top, viewH, shown.size(), scrollRoms);

        if (shown.isEmpty()) {
            String hint = !searchBox.getValue().isEmpty() ? ModTexts.s("gui.no_results")
                    : activeTab != null ? emptyTabHint(activeTab)
                    : emptyLibraryHint();
            centerText(g, hint, x + w / 2, top + 24, 0xFF808890);
        }
    }

    protected void renderCoreList(GuiGraphics g, int mx, int my) {
        int x = 10, w = coreW(), top = listTop(), viewH = listHeight();
        int first = (int) (scrollCores / ITEM_H);
        for (int i = first; i < lib.cores.size(); i++) {
            int y = top + i * ITEM_H - (int) scrollCores;
            if (y > top + viewH - ITEM_H) break;
            RomLibrary.Core core = lib.cores.get(i);
            boolean sel = core.equals(selectedCore);
            boolean hover = mx >= x && mx < x + w && my >= y && my < y + ITEM_H;
            g.fill(x, y, x + w, y + ITEM_H - 1,
                    sel ? COL_SEL : hover ? COL_HOVER : (i % 2 == 0 ? COL_ROW_A : COL_ROW_B));
            g.fill(x, y, x + 3, y + ITEM_H - 1, core.system().color);
            drawText(g, trimText(core.displayName(), w - 12),
                    x + 8, y + 4, sel ? 0xFF80FF90 : hover ? 0xFFFFFFFF : 0xFFC8C8C8);
        }
        renderScrollbar(g, x + w, top, viewH, lib.cores.size(), scrollCores);
        if (lib.cores.isEmpty())
            centerText(g, serverLibrary
                            ? ModTexts.s("empty.cores.server")
                            : ModTexts.s("empty.cores.local"),
                    x + w / 2, top + 24, 0xFF808890);
    }

    protected void renderInfoBar(GuiGraphics g) {
        RomLibrary.Core core = view == View.MANUAL ? selectedCore : coreFor(selectedRom);
        boolean ready = selectedRom != null && core != null;
        startBtn.active = ready;
        pickCoreBtn.visible = view == View.LIST && selectedRom != null && !lib.cores.isEmpty();

        int y = height - 52;
        g.fill(8, y, width - 8, y + 20, COL_PANEL_2);
        int rightLimit = pickCoreBtn.visible ? width - 96 : width - 14;
        if (selectedRom != null) {
            g.fill(8, y, 11, y + 20, selectedRom.system().color);
            String left = "§l" + selectedRom.displayName() + "§r  §7"
                    + ModTexts.fullName(selectedRom.system()) + " • " + formatSize(selectedRom.size());
            long pt = PlayStats.playtimeSec(selectedRom.id());
            if (pt > 0) left += " • " + PlayStats.formatPlaytime(pt);
            long st = SaveStates.saveTime(selectedRom.id());
            if (st > 0) left += ModTexts.s("info.save_short") + PlayStats.formatAgo(st);
            int rightWidth = Math.min(220, (rightLimit - 16) / 2);
            g.drawString(font, font.plainSubstrByWidth(left, rightLimit - 24 - rightWidth), 16, y + 6, 0xFFFFFF);
            String right = ready ? "§a" + core.displayName()
                    : view == View.MANUAL ? ModTexts.s("info.pick_core_manual")
                    : ModTexts.s("info.pick_core_list");
            g.drawString(font, font.plainSubstrByWidth(right, rightWidth),
                    rightLimit - Math.min(rightWidth, font.width(right)), y + 6, 0xFFFFFF);
        } else {
            g.drawString(font, font.plainSubstrByWidth(ModTexts.s("info.hint"), width - 32),
                    16, y + 6, 0xFFFFFF);
        }
    }

    protected void renderHelp(GuiGraphics g) {
g.pose().pushPose(); g.pose().translate(0,0,400); try {
        g.fill(0, 0, width, height, 0xB0000000);
        String[] lines = ModTexts.helpLines(serverLibrary);
        int w = 0;
        for (String l : lines) w = Math.max(w, textWidth(l));
        int cardW = w + 32, cardH = lines.length * 12 + 24;
        float scale = Math.min(1f, Math.min((width - 12f) / cardW, (height - 12f) / cardH));
        int x = (int) ((width / scale - cardW) / 2), y = (int) ((height / scale - cardH) / 2);
        g.pose().scale(scale, scale, 1f);
        g.fill(x - 1, y - 1, x + cardW + 1, y + cardH + 1, 0xFF3C4250);
        g.fill(x, y, x + cardW, y + cardH, COL_PANEL_2);
        int ty = y + 12;
        for (String l : lines) {
            drawText(g, l, x + 16, ty, 0xFFE0E0E0);
            ty += 12;
        }
    } finally { g.pose().popPose(); }
}

    /** Core picker window geometry: [x, y, w, h, visible rows]. */
    protected int[] pickerGeom() {
        int w = 240;
        for (RomLibrary.Core c : lib.cores) w = Math.max(w, textWidth(c.displayName()) + 48);
        w = Math.min(w, width - 40);
        int visible = Math.max(1, Math.min(lib.cores.size(), (height - 110) / ITEM_H));
        int h = visible * ITEM_H + 46;
        return new int[]{(width - w) / 2, (height - h) / 2, w, h, visible};
    }

    protected void renderCorePicker(GuiGraphics g, int mx, int my) {
        int[] geo = pickerGeom();
        int x = geo[0], y = geo[1], w = geo[2], h = geo[3], visible = geo[4];
g.pose().pushPose(); g.pose().translate(0,0,400); try {
        g.fill(0, 0, width, height, 0xB0000000);
        g.fill(x - 1, y - 1, x + w + 1, y + h + 1, 0xFF3C4250);
        g.fill(x, y, x + w, y + h, COL_PANEL_2);

        String title = ModTexts.s("picker.title", selectedRom != null ? selectedRom.displayName() : "");
        drawText(g, trimText(title, w - 24), x + 12, y + 9, 0xFFFFFFFF);

        RomLibrary.Core current = coreFor(selectedRom);
        int listY = y + 24;
        for (int i = pickerScroll; i < lib.cores.size() && i < pickerScroll + visible; i++) {
            int ry = listY + (i - pickerScroll) * ITEM_H;
            RomLibrary.Core core = lib.cores.get(i);
            boolean isCur = core.equals(current);
            boolean hover = mx >= x + 6 && mx < x + w - 6 && my >= ry && my < ry + ITEM_H;
            g.fill(x + 6, ry, x + w - 6, ry + ITEM_H - 1,
                    hover ? COL_SEL : (i % 2 == 0 ? COL_ROW_A : COL_ROW_B));
            g.fill(x + 6, ry, x + 9, ry + ITEM_H - 1, core.system().color);
            String label = (isCur ? "✔ " : "") + core.displayName();
            drawText(g, trimText(label, w - 28), x + 14, ry + 4,
                    isCur ? 0xFF80FF90 : hover ? 0xFFFFFFFF : 0xFFC8C8C8);
        }
        if (lib.cores.size() > visible) {
            String more = ModTexts.s("picker.scroll");
            drawText(g, more, x + w - textWidth(more) - 10, y + h - 14, 0xFF707880);
        }
        drawText(g, ModTexts.s("picker.cancel"), x + 12, y + h - 14, 0xFFFFFFFF);
    } finally { g.pose().popPose(); }
}

    protected void renderScrollbar(GuiGraphics g, int x, int top, int viewH, int count, double scroll) {
        int contentH = count * ITEM_H;
        if (contentH <= viewH) return;
        int barH = Math.max(12, viewH * viewH / contentH);
        int barY = top + (int) (scroll * (viewH - barH) / (contentH - viewH));
        g.fill(x + 2, top, x + 5, top + viewH, 0x30FFFFFF);
        g.fill(x + 2, barY, x + 5, barY + barH, 0xC0AAAAAA);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        double mx = mouseX;
        double my = mouseY;
        
        if (showCorePicker) {
            int[] geo = pickerGeom();
            int listY = geo[1] + 24;
            if (mx >= geo[0] + 6 && mx < geo[0] + geo[2] - 6
                    && my >= listY && my < listY + geo[4] * ITEM_H) {
                int idx = (int) ((my - listY) / ITEM_H) + pickerScroll;
                if (idx >= 0 && idx < lib.cores.size() && selectedRom != null) {
                    RomLibrary.Core chosen = lib.cores.get(idx);
                    if (selectedRom.system().custom)
                        systemOverrides.put(selectedRom.system().id, chosen.id());
                    else
                        overrides.put(selectedRom.id(), chosen.id());
                    savePrefs();
                    blip(1.6f);
                    showCorePicker = false;
                }
                return true;
            }
            showCorePicker = false;
            return true;
        }
        if (showHelp) { showHelp = false; return true; }
        if (manageBtn.mouseClicked(mouseX, mouseY, button)) return true;
        if (popupSystem != null && view == View.CARDS) {
            int[] geo = popupGeom();
            int listY = geo[1] + 26;
            if (mx >= geo[0] + 6 && mx < geo[0] + geo[2] - 6
                    && my >= listY && my < listY + geo[4] * ITEM_H) {
                int idx = (int) ((my - listY) / ITEM_H) + popupScroll;
                if (idx >= 0 && idx < popupRoms.size()) {
                    RomLibrary.Rom rom = popupRoms.get(idx);
                    if (button == 1) {
                        PlayStats.toggleFavorite(rom.id());
                        popupRoms = romsOf(popupSystem);
                        refreshShown();
                        blip(1.2f);
                        return true;
                    }
                    long now = Util.getMillis();
                    if (rom.equals(lastClicked) && now - lastClickTime < 350) {
                        startEmulator(SaveStates.hasSave(rom.id()));
                        return true;
                    }
                    lastClicked = rom;
                    lastClickTime = now;
                    selectedRom = rom;
                    blip(1.6f);
                }
                return true;
            }
            if (mx >= geo[0] - 1 && mx < geo[0] + geo[2] + 1
                    && my >= geo[1] - 1 && my < geo[1] + geo[3] + 1) return true;
            popupSystem = null;
            return true;
        }
        if (super.mouseClicked(mouseX, mouseY, button)) return true;

        if (view == View.CARDS) {
            if (heroRom != null && mx >= 10 && mx < width - 10 && my >= heroY() && my < heroY() + 68) {
                selectedRom = heroRom;
                boolean shift = (button == 0) && hasShiftDown();
                startEmulator(!shift && SaveStates.hasSave(heroRom.id()));
                return true;
            }
            int cols = cardCols(), cw = cardW(), top = cardsTop();
            if (my >= top - 4) {
                for (int i = 0; i < tabs.size(); i++) {
                    int x = 10 + (i % cols) * (cw + 8);
                    int y = top + (i / cols) * (CARD_H + 8) - (int) scrollCards;
                    if (mx >= x && mx < x + cw && my >= y && my < y + CARD_H) {
                        openPopup(tabs.get(i));
                        return true;
                    }
                }
            }
            return false;
        }

        if (view == View.LIST && my >= tabTop() && my < tabTop() + TAB_H) {
            if (tabsOverflow()) {
                if (tabArrowHit(mx, my, true)) { scrollTabs(-1); return true; }
                if (tabArrowHit(mx, my, false)) { scrollTabs(1); return true; }
            }
            if (mx >= tabOriginX() && mx < tabOriginX() + tabViewportW()) {
                for (int[] rect : tabRects()) {
                    if (mx >= rect[0] && mx < rect[0] + rect[1]) {
                        activeTab = rect[2] < 0 ? null : tabs.get(rect[2]);
                        blip(1.2f);
                        refreshShown();
                        ensureTabVisible(rect);
                        return true;
                    }
                }
            }
        }

        int top = listTop(), viewH = listHeight();
        if (my >= top && my < top + viewH) {
            if (view == View.MANUAL && mx >= 10 && mx < 10 + coreW()) {
                int idx = (int) ((my - top + scrollCores) / ITEM_H);
                if (idx >= 0 && idx < lib.cores.size()) {
                    selectedCore = lib.cores.get(idx);
                    blip(1.6f);
                    return true;
                }
            }
            int gx = gameX();
            int gw = gameW();
            if (mx >= gx && mx < gx + gw) {
                int idx = (int) ((my - top + scrollRoms) / ITEM_H);
                if (idx >= 0 && idx < shown.size()) {
                    RomLibrary.Rom rom = shown.get(idx);
                    if (button == 1) {                       // RMB — favorite
                        PlayStats.toggleFavorite(rom.id());
                        blip(1.2f);
                        refreshShown();
                        return true;
                    }
                    long now = Util.getMillis();
                    if (rom.equals(lastClicked) && now - lastClickTime < 350) {
                        startEmulator();
                        return true;
                    }
                    lastClicked = rom;
                    lastClickTime = now;
                    selectedRom = rom;
                    blip(1.6f);
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double hy) {
        if (showCorePicker) {
            int visible = pickerGeom()[4];
            pickerScroll = Math.max(0, Math.min(pickerScroll - (int) Math.signum(hy),
                    Math.max(0, lib.cores.size() - visible)));
            return true;
        }
        if (popupSystem != null && view == View.CARDS) {
            int visible = popupGeom()[4];
            popupScroll = Math.max(0, Math.min(popupScroll - (int) Math.signum(hy),
                    Math.max(0, popupRoms.size() - visible)));
            return true;
        }
        if (view == View.LIST && my >= tabTop() && my < tabTop() + TAB_H && tabsOverflow()) {
            tabScroll += (int) Math.round(-hy * ITEM_H * 1.5);
            clampTabScroll();
            return true;
        }
        if (view == View.CARDS) {
            int rows = (tabs.size() + cardCols() - 1) / cardCols();
            int contentH = rows * (CARD_H + 8);
            int viewH = height - cardsTop() - 6;
            targetCards = Math.max(0, Math.min(targetCards - hy * 24, Math.max(0, contentH - viewH)));
            return true;
        }
        int viewH = listHeight();
        if (view == View.MANUAL && mx < gameX()) {
            targetCores = clamp(targetCores - hy * ITEM_H * 2, lib.cores.size(), viewH);
        } else {
            targetRoms = clamp(targetRoms - hy * ITEM_H * 2, shown.size(), viewH);
        }
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        int key = keyCode;
        if (showCorePicker && key == GLFW.GLFW_KEY_ESCAPE) { showCorePicker = false; return true; }
        if (showHelp && (key == GLFW.GLFW_KEY_ESCAPE || key == GLFW.GLFW_KEY_ENTER)) {
            showHelp = false;
            return true;
        }
        if (popupSystem != null && view == View.CARDS && !showCorePicker) {
            if (key == GLFW.GLFW_KEY_ESCAPE) { popupSystem = null; return true; }
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                boolean shift = hasShiftDown();
                boolean loadAuto = !shift && selectedRom != null && SaveStates.hasSave(selectedRom.id());
                startEmulator(loadAuto);
                return true;
            }
            if (!popupRoms.isEmpty() && (key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_UP)) {
                int idx = selectedRom == null ? -1 : popupRoms.indexOf(selectedRom);
                idx = key == GLFW.GLFW_KEY_DOWN ? Math.min(popupRoms.size() - 1, idx + 1) : Math.max(0, idx - 1);
                selectedRom = popupRoms.get(idx);
                int visible = popupGeom()[4];
                if (idx < popupScroll) popupScroll = idx;
                else if (idx >= popupScroll + visible) popupScroll = idx - visible + 1;
                blip(1.6f);
                return true;
            }
            return true;
        }
        if (!showCorePicker && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER)) {
            if (view == View.CARDS) {
                if (heroRom != null) {
                    selectedRom = heroRom;
                    boolean shift = hasShiftDown();
                    startEmulator(!shift && SaveStates.hasSave(heroRom.id()));
                }
            } else {
                startEmulator(false);
            }
            return true;
        }
        if (!showCorePicker && view != View.CARDS && !searchBox.isFocused()) {
            if (view == View.LIST && (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT)) {
                int idx = activeTab == null ? 0 : tabs.indexOf(activeTab) + 1;
                idx += key == GLFW.GLFW_KEY_RIGHT ? 1 : -1;
                idx = Math.floorMod(idx, tabs.size() + 1);
                activeTab = idx == 0 ? null : tabs.get(idx - 1);
                blip(1.2f);
                refreshShown();
                ensureActiveTabVisible();
                return true;
            }
            if (!shown.isEmpty() && (key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_UP)) {
                int idx = selectedRom == null ? -1 : shown.indexOf(selectedRom);
                idx = key == GLFW.GLFW_KEY_DOWN ? Math.min(shown.size() - 1, idx + 1) : Math.max(0, idx - 1);
                selectedRom = shown.get(idx);
                blip(1.6f);
                int topPix = idx * ITEM_H;
                if (topPix < targetRoms) targetRoms = topPix;
                else if (topPix + ITEM_H > targetRoms + listHeight())
                    targetRoms = topPix + ITEM_H - listHeight();
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean isPauseScreen() { return false; }

    protected void blip(float pitch) {
        Minecraft.getInstance().getSoundManager().play(
                SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_HAT, pitch));
    }

    protected static double approach(double current, double target) {
        double next = current + (target - current) * 0.5;
        return Math.abs(target - next) < 0.5 ? target : next;
    }

    protected void loadPrefs() {
        Properties p = new Properties();
        RomLibrary.loadProps(p, ClientPlayerData.uiFile());
        try { view = View.valueOf(p.getProperty("view", "CARDS")); } catch (Exception ignored) {}
        modeBtn.setMessage(viewLabel());
        String rom = p.getProperty("rom");
        if (rom != null) lib.roms.stream().filter(r -> r.id().equals(rom)).findFirst()
                .ifPresent(r -> selectedRom = r);
        String core = p.getProperty("core");
        if (core != null) lib.cores.stream().filter(c -> c.id().equals(core)).findFirst()
                .ifPresent(c -> selectedCore = c);
        overrides.clear();
        systemOverrides.clear();
        for (String key : p.stringPropertyNames()) {
            if (key.startsWith("override."))
                overrides.put(key.substring("override.".length()), p.getProperty(key));
            if (key.startsWith("syscore."))
                systemOverrides.put(key.substring("syscore.".length()), p.getProperty(key));
        }
    }

    protected void savePrefs() {
        Properties p = new Properties();
        p.setProperty("view", view.name());
        if (selectedRom != null) p.setProperty("rom", selectedRom.id());
        RomLibrary.Core core = view == View.MANUAL ? selectedCore : coreFor(selectedRom);
        if (core != null) p.setProperty("core", core.id());
        for (Map.Entry<String, String> e : overrides.entrySet())
            p.setProperty("override." + e.getKey(), e.getValue());
        for (Map.Entry<String, String> e : systemOverrides.entrySet())
            p.setProperty("syscore." + e.getKey(), e.getValue());
        RomLibrary.saveProps(p, ClientPlayerData.uiFile(), "retroconsole ui prefs");
    }

    protected double clamp(double v, int count, int viewH) {
        return Math.max(0, Math.min(v, Math.max(0, count * ITEM_H - viewH)));
    }

    protected static String formatSize(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f GB", bytes / 1073741824.0);
        if (bytes >= 1024 * 1024) return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
        if (bytes >= 1024) return (bytes / 1024) + " KB";
        return bytes + " B";
    }

    protected String emptyLibraryHint() {
        return serverLibrary
                ? ModTexts.s("empty.library.server")
                : ModTexts.s("empty.library.local");
    }

    protected String emptyTabHint(GameSystem tab) {
        return serverLibrary
                ? ModTexts.s("empty.tab.server", tab.folder)
                : ModTexts.s("empty.tab.local", tab.folder);
    }

    protected static int dim(int color, float f) {
        int r = (int) (((color >> 16) & 0xFF) * f);
        int gr = (int) (((color >> 8) & 0xFF) * f);
        int b = (int) ((color & 0xFF) * f);
        return 0xFF000000 | (r << 16) | (gr << 8) | b;
    }
}
