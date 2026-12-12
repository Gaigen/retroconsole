package com.retroconsole.client;

import com.retroconsole.client.bezel.BezelSettingsScreen;
import com.retroconsole.client.input.GamepadCapture;
import com.retroconsole.client.input.GamepadPoller;
import com.retroconsole.client.input.GamepadProfile;
import com.retroconsole.client.library.SoundPrefs;
import com.retroconsole.client.library.SaveStates;
import com.retroconsole.config.CoreOptionView;
import com.retroconsole.config.CoreOptionView.Filter;
import com.retroconsole.platform.SuyuProfile;
import com.retroconsole.network.NetAccess;
import com.retroconsole.network.RetroCoopRequest;
import com.retroconsole.network.RetroCoopState;
import com.retroconsole.network.RetroCoreOptionsPacket;
import com.retroconsole.network.RetroCoreOptionsRequest;
import com.retroconsole.network.RetroCoreOptionsRequest.Action;
import com.retroconsole.network.RetroGameSaves;
import com.retroconsole.network.RetroLibraryCoreOptionsRequest;
import com.retroconsole.network.payload.NetPayload;
import com.retroconsole.network.payload.RetroPayloads;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Settings and controls for a running TV or a selection in the game library. */
public final class TvMenu extends Screen {
    /** Client-side emulator behind an embedded menu, with no world position. */
    public interface PortableSession {
        String gameName();
        GamepadPoller gamepad();
        void suspendGameInput();
        void requestState(boolean save);
        void returnToLibrary();
        void requestCoreSettings(RetroCoreOptionsRequest request, Consumer<RetroCoreOptionsPacket> reply);
    }

    private final PortableSession portable;
    enum Page { MAIN, SAVES, CONTROLS, KEYBOARD, AV, BEZEL, CORE_HOME, CORE_OPTIONS, CORE_OPTION,
        CONTROLLER_PORTS, CONTROLLER_PORT, COOP, GAMEPAD, GAMEPAD_BUTTONS, GAMEPAD_BUTTON, GAMEPAD_AXES, GAMEPAD_AXIS,
        LIBRARY, LIBRARY_SAVES }
    private static final Logger LOGGER = LoggerFactory.getLogger(TvMenu.class);
    private static final AtomicInteger REQUESTS = new AtomicInteger();
    private static final DateTimeFormatter SAVE_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.systemDefault());
    private final TvScreen owner;
    private final CoreSelectScreen library;
    private final String coreId;
    private final String romId;
    private final String libraryName;
    private Page page=Page.MAIN;
    private boolean open;
    private int scroll, maxScroll;
    private int cursor;
    private BezelSettingsScreen bezel;
    private RetroCoreOptionsPacket optionResponse;
    private EditBox optionSearch;
    private int optionRequestId;
    private long optionRequestTime;
    private int optionPage;
    private Filter optionFilter = Filter.ALL;
    private Page coreParent = Page.MAIN;
    private Page coopParent = Page.MAIN;
    private String optionQuery = "";
    private String searchDraft = "";
    private UUID optionSession = RetroCoreOptionsRequest.NO_SESSION;
    private boolean probing;
    private RetroGameSaves savesResponse;
    private int savesRequestId;
    private long savesRequestTime;
    private RetroCoopState coopState;
    private int coopRequestId;
    private long coopRequestTime, coopRefreshAt;
    private boolean coopChangingSeat;
    private GamepadPoller pad;
    private GamepadPoller.Device padDevice;
    private GamepadCapture padCapture;
    private int padCaptureDevice, padBinding;
    private Page padButtonBack = Page.GAMEPAD_BUTTONS;
    private long padDevicePollAt;
    private String padStatus;
    private final List<AbstractWidget> body=new ArrayList<>(), chrome=new ArrayList<>();
    private record Line(FormattedCharSequence text, int y, int height, int color) {}
    private final List<Line> lines=new ArrayList<>();
    private record KeyHint(String action, String key) {}
    private record BindingCell(KeyHint hint, int x, int y, int width) {}
    private final List<BindingCell> bindings=new ArrayList<>();
    private int headerTextX() {return x()+12+(page==Page.MAIN || page==Page.LIBRARY?0:28);}
    TvMenu(TvScreen owner) {
        super(ModTexts.c("play.menu"));
        this.owner = owner;
        portable = null;
        library = null;
        coreId = romId = libraryName = "";
    }

    public TvMenu(PortableSession portable) {
        super(ModTexts.c("play.menu"));
        this.portable = Objects.requireNonNull(portable);
        owner = null;
        library = null;
        coreId = romId = libraryName = "";
    }

    public void showPortable(boolean keyboardControls) {
        portable.suspendGameInput();
        open = true;
        page(keyboardControls ? Page.KEYBOARD : Page.MAIN);
    }

    TvMenu(CoreSelectScreen library, String coreId, String romId, String name) {
        super(ModTexts.c("library.manage"));
        owner = null;
        portable = null;
        this.library = library;
        this.coreId = coreId;
        this.romId = romId;
        libraryName = name;
        page = Page.LIBRARY;
        open = true;
    }
    /** Embedded UI, not Minecraft.screen: do not publish global ScreenEvent.Init events.
     * In NeoForge Screen.rebuildWidgets fires those events; GUI integrations may cancel
     * the init of a non-current screen, leaving an open panel with no buttons on resize. */
    @Override protected void rebuildWidgets() {
        clearWidgets();setFocused(null);setDragging(false);init();
    }
    @Override public void resize(net.minecraft.client.Minecraft mc,int w,int h) {
        minecraft=mc;font=mc.font;width=w;height=h;rebuildWidgets();
    }

    public boolean isOpen() { return open; }
    int panelWidth() {
        if (library != null || (portable != null && width < 440)) return width;
        return Math.min(width, Math.max(232, Math.min(336, width * 49 / 100)));
    }
    public int videoWidth() { return open && page!=Page.BEZEL ? Math.max(1,width-panelWidth()) : width; }
    private int x() {return width-panelWidth();}
    private int bottom() {
        if (page == Page.MAIN) return height - 52;
        return hasOptionPager() ? height - 34 : height - 10;
    }
    private int buttonH() {return height<300?18:20;}
    void open(Page target) {
        owner.suspendGameInput();open=true;
        if (target == Page.COOP) openCoop();
        else page(target);
    }
    void closeMenu() {
        open=false;padCapture=null;clearWidgets();body.clear();chrome.clear();setFocused(null);
        if (library != null) minecraft.setScreen(library);
    }
    private void page(Page target) {page=target;scroll=0;rebuildWidgets();}
    @Override protected void init() {
        body.clear();chrome.clear();lines.clear();bindings.clear();optionSearch=null;cursor=46-scroll;
        if(!open)return;
        if(page==Page.BEZEL) {
            bezel=new BezelSettingsScreen(owner) { @Override public void onClose(){page(Page.AV);} };
            bezel.initEmbedded(minecraft,width,height);return;
        }
        int left=x()+12, w=panelWidth()-24;
        chrome.add(addRenderableWidget(new LibraryButton(width-34,12,22,22,Component.literal("×"),b->closeMenu())));
        if(page!=Page.MAIN && page!=Page.LIBRARY) chrome.add(addRenderableWidget(new LibraryButton(left,12,22,22,Component.literal("<"),b->back())));
        switch(page) {
            case LIBRARY -> libraryMenu();
            case LIBRARY_SAVES -> librarySaves();
            case MAIN -> {
                button(ModTexts.c("play.resume"),()->closeMenu(),true);
                button(ModTexts.c("play.controls"),()->page(Page.CONTROLS),false);
                if (portable == null) button(ModTexts.c("play.coop"), this::openCoop, false);
                button(ModTexts.c("play.core_options"), this::openCoreHome, false);
                button(ModTexts.c("play.av"),()->page(Page.AV),false);
                button(ModTexts.c("play.saves"),()->page(Page.SAVES),false);
                chrome.add(addRenderableWidget(new LibraryButton(left,height-46,w,18,ModTexts.c("play.library"),b->{ if (portable != null) portable.returnToLibrary(); else owner.returnToLibrary(); })));
                if (portable == null) chrome.add(addRenderableWidget(new LibraryButton(left,height-24,w,18,ModTexts.c("tv.power_off"),b->owner.powerOffFromMenu())));
            }
            case SAVES -> {
                note(ModTexts.s("play.save_slot"));
                button(ModTexts.c("play.save",ModKeys.SAVE_STATE.getTranslatedKeyMessage().getString()),()->requestState(true),false);
                button(ModTexts.c("play.load",ModKeys.LOAD_STATE.getTranslatedKeyMessage().getString()),()->requestState(false),false);
                note(ModTexts.s("play.save_notice"));
            }
            case CONTROLS -> controls();
            case KEYBOARD -> keyboard();
            case CORE_HOME -> coreHome();
            case CORE_OPTIONS -> coreOptionList();
            case CORE_OPTION, CONTROLLER_PORT -> coreOptionDetail();
            case CONTROLLER_PORTS -> controllerPorts();
            case GAMEPAD -> gamepadHome();
            case GAMEPAD_BUTTONS -> gamepadButtons();
            case GAMEPAD_BUTTON -> gamepadButton();
            case GAMEPAD_AXES -> gamepadAxes();
            case GAMEPAD_AXIS -> gamepadAxis();
            case COOP -> coop();
            case AV -> {
                volume();
                row(ModTexts.s("play.core_filter.video"), ModTexts.s("play.core_video_in_av"),
                        () -> openCoreOptions(Filter.VIDEO, Page.AV));
                if (portable == null) button(ModTexts.c("tv.bezel"),()->page(Page.BEZEL),false);
            }
            default -> {}
        }
        maxScroll=Math.max(0,cursor+scroll-bottom());
        if(scroll>maxScroll){scroll=maxScroll;rebuildWidgets();return;}
        for(var widget:body)widget.visible=widget.getY()>=42&&widget.getY()+widget.getHeight()<=bottom();
    }

    private void back() {
        if (padCapture != null) {
            cancelPadCapture();
            return;
        }
        switch (page) {
            case LIBRARY -> closeMenu();
            case CORE_HOME, LIBRARY_SAVES -> page(library == null ? Page.MAIN : Page.LIBRARY);
            case CORE_OPTION -> requestOptionList(optionPage);
            case CORE_OPTIONS -> page(coreParent);
            case CONTROLLER_PORT -> openControllerPorts();
            case CONTROLLER_PORTS -> page(library == null ? Page.CONTROLS : Page.LIBRARY);
            case GAMEPAD, KEYBOARD -> page(Page.CONTROLS);
            case GAMEPAD_BUTTON -> page(padButtonBack);
            case GAMEPAD_BUTTONS, GAMEPAD_AXES -> page(Page.GAMEPAD);
            case GAMEPAD_AXIS -> page(Page.GAMEPAD_AXES);
            case COOP -> {
                if (coopParent == Page.CONTROLLER_PORTS) openControllerPorts();
                else page(coopParent);
            }
            default -> page(Page.MAIN);
        }
    }

    private void libraryMenu() {
        if (!coreId.isEmpty() && NetAccess.canSendToServer(RetroPayloads.LIBRARY_CORE_SETTINGS_REQUEST)) {
            button(ModTexts.c("play.core_options"), () -> page(Page.CORE_HOME), false);
            button(ModTexts.c("play.controller_ports"), this::openControllerPorts, false);
            note(ModTexts.s("library.settings_core", coreId));
        } else if (coreId.isEmpty()) {
            note(ModTexts.s("library.select_core"));
        }
        if (!romId.isEmpty() && NetAccess.canSendToServer(RetroPayloads.GAME_SAVES_REQUEST)) {
            button(ModTexts.c("library.saves"), () -> requestSaves(RetroGameSaves.Kind.AUTO, RetroGameSaves.Action.LIST), false);
        }
    }

    private void requestSaves(RetroGameSaves.Kind kind, RetroGameSaves.Action action) {
        savesRequestId = REQUESTS.incrementAndGet();
        savesRequestTime = net.minecraft.Util.getMillis();
        savesResponse = null;
        page(Page.LIBRARY_SAVES);
        NetAccess.sendToServer(RetroPayloads.GAME_SAVES_REQUEST,
                new RetroGameSaves.Request(library.consolePos(), savesRequestId, romId, kind, action));
    }

    void onGameSaves(RetroGameSaves response) {
        if (!open || page != Page.LIBRARY_SAVES || response.requestId() != savesRequestId) return;
        savesResponse = response;
        savesRequestTime = 0;
        rebuildWidgets();
    }

    private void librarySaves() {
        if (savesResponse == null) {
            note(ModTexts.s("library.saves_loading"));
            return;
        }
        var status = savesResponse.status();
        boolean editable = status == RetroGameSaves.Status.READY
                || status == RetroGameSaves.Status.UPDATED || status == RetroGameSaves.Status.CONFLICT;
        if (status != RetroGameSaves.Status.READY) {
            note(ModTexts.s("library.saves_status." + status.name().toLowerCase(Locale.ROOT)));
        }
        if (status == RetroGameSaves.Status.IN_USE || savesResponse.files().isEmpty()) {
            button(ModTexts.c("play.core_retry"),
                    () -> requestSaves(RetroGameSaves.Kind.AUTO, RetroGameSaves.Action.LIST), false);
        }
        if (!coreId.isEmpty() && status != RetroGameSaves.Status.IN_USE
                && savesResponse.files().stream().anyMatch(file -> file.kind() != RetroGameSaves.Kind.BATTERY
                        && file.modified() != 0)) {
            button(ModTexts.c("modern.continue"), () -> library.startEmulator(true), true);
        }
        for (var file : savesResponse.files()) {
            section(ModTexts.s("library.save_kind." + file.kind().name().toLowerCase(Locale.ROOT)));
            if (file.modified() == 0 && file.archived() == 0) line(ModTexts.s("library.save_missing"));
            if (file.modified() != 0) {
                line(ModTexts.s("library.save_active", SAVE_DATE.format(Instant.ofEpochMilli(file.modified()))));
            }
            if (file.archived() != 0) {
                line(ModTexts.s("library.save_archived", SAVE_DATE.format(Instant.ofEpochMilli(file.archived()))));
            }
            if (editable && file.modified() != 0 && file.archived() == 0) {
                button(ModTexts.c("library.archive_save"),
                        () -> requestSaves(file.kind(), RetroGameSaves.Action.ARCHIVE), false);
            }
            if (editable && file.modified() == 0 && file.archived() != 0) {
                button(ModTexts.c("library.restore_save"),
                        () -> requestSaves(file.kind(), RetroGameSaves.Action.RESTORE), false);
            }
            if (editable && file.modified() != 0 && file.archived() != 0) {
                button(ModTexts.c("library.swap_save"),
                        () -> requestSaves(file.kind(), RetroGameSaves.Action.SWAP), false);
            }
        }
        note(ModTexts.s("library.core_save_notice"));
        if (!library.serverLibrary) {
            button(ModTexts.c("library.open_saves"),
                    () -> net.minecraft.Util.getPlatform().openFile(SaveStates.saveRoot().toFile()), false);
        }
    }

    private void openControllerPorts() {
        page = Page.CONTROLLER_PORTS;
        requestOptions(Action.PORT_LIST, "", "");
    }

    private boolean isPortPage() {
        return page == Page.CONTROLLER_PORTS || page == Page.CONTROLLER_PORT;
    }

    private boolean isSettingsPage() {
        return isPortPage() || page == Page.CORE_OPTIONS || page == Page.CORE_OPTION;
    }

    private void coreHome() {
        for (Filter filter : List.of(Filter.VIDEO, Filter.AUDIO, Filter.INPUT, Filter.ALL, Filter.CHANGED)) {
            row(filterTitle(filter), ModTexts.s("play.core_filter_hint." + filter.id()),
                    () -> openCoreOptions(filter, Page.CORE_HOME));
        }
    }

    private void openCoreHome() {
        if (portable != null || NetAccess.canSendToServer(RetroPayloads.EMULATOR_SETTINGS_REQUEST)) page(Page.CORE_HOME);
        else openCoreOptions(Filter.ALL, Page.MAIN);
    }

    private static String filterTitle(Filter filter) {
        return ModTexts.s("play.core_filter." + filter.id());
    }

    private void openCoreOptions(Filter filter, Page parent) {
        optionFilter = portable != null || library != null || NetAccess.canSendToServer(RetroPayloads.EMULATOR_SETTINGS_REQUEST)
                ? filter : Filter.ALL;
        coreParent = parent;
        optionQuery = "";
        searchDraft = "";
        requestOptionList(0);
    }

    private void requestOptionList(int pageNumber) {
        optionPage = pageNumber;
        page = Page.CORE_OPTIONS;
        requestOptions(Action.LIST, optionQuery, optionFilter.id());
    }

    private void searchOptions() {
        optionQuery = searchDraft;
        requestOptionList(0);
    }

    private void requestOptions(Action action, String key, String value) {
        optionResponse = null;
        optionRequestTime = 0;
        scroll = 0;
        optionRequestId = REQUESTS.incrementAndGet();
        probing = action.isProbe();
        if (portable != null) {
            optionRequestTime = net.minecraft.Util.getMillis();
            rebuildWidgets();
            portable.requestCoreSettings(new RetroCoreOptionsRequest(null, optionRequestId, optionSession,
                    action, key, value, optionPage), this::onCoreOptions);
            return;
        }
        if (optionsSupported(action.isPort())) {
            optionRequestTime = net.minecraft.Util.getMillis();
            var request = new RetroCoreOptionsRequest(library != null ? library.consolePos() : owner.consolePosition(),
                    optionRequestId, optionSession, action, key, value, optionPage);
            if (library != null) {
                NetAccess.sendToServer(RetroPayloads.LIBRARY_CORE_SETTINGS_REQUEST,
                        new RetroLibraryCoreOptionsRequest(coreId, romId, request));
            } else {
                NetAccess.sendToServer(optionsChannel(action.isPort()), request);
            }
        }
        rebuildWidgets();
    }

    private boolean optionsSupported(boolean ports) {
        return portable != null || NetAccess.canSendToServer(library != null ? RetroPayloads.LIBRARY_CORE_SETTINGS_REQUEST : optionsChannel(ports));
    }

    private static NetPayload<RetroCoreOptionsRequest> optionsChannel(boolean ports) {
        if (ports) return RetroPayloads.CONTROLLER_PORTS_REQUEST;
        return NetAccess.canSendToServer(RetroPayloads.EMULATOR_SETTINGS_REQUEST)
                ? RetroPayloads.EMULATOR_SETTINGS_REQUEST : RetroPayloads.CORE_OPTIONS_REQUEST;
    }

    void onCoreOptions(RetroCoreOptionsPacket response) {
        if (!open || !isSettingsPage()) return;
        if (response.requestId() != optionRequestId) return;
        optionResponse = response;
        optionRequestTime = 0;
        optionSession = response.session();
        rebuildWidgets();
    }

    @Override public void tick() {
        if (optionSearch != null) optionSearch.tick();
        if (open && isGamepadPage()) tickGamepad();
        if (open && page == Page.COOP && NetAccess.canSendToServer(RetroPayloads.COOP_REQUEST)) {
            long now = net.minecraft.Util.getMillis();
            if (coopRequestTime != 0 && now - coopRequestTime > 5000) {
                onCoopState(new RetroCoopState(coopRequestId, RetroCoopRequest.NO_SESSION,
                        RetroCoopState.Status.UNAVAILABLE, RetroCoopRequest.WATCH, List.of()));
            } else if (coopRequestTime == 0 && now >= coopRefreshAt) {
                requestCoop(RetroCoopRequest.LIST);
            }
        }
        if (open && isSettingsPage() && optionRequestTime != 0
                && net.minecraft.Util.getMillis() - optionRequestTime > (probing ? 30000 : 5000)) {
            onCoreOptions(new RetroCoreOptionsPacket(optionRequestId, RetroCoreOptionsRequest.NO_SESSION, false,
                    RetroCoreOptionsPacket.Status.UNAVAILABLE, false, List.of()));
        }
        if (open && page == Page.LIBRARY_SAVES && savesRequestTime != 0
                && net.minecraft.Util.getMillis() - savesRequestTime > 15000) {
            onGameSaves(new RetroGameSaves(savesRequestId, RetroGameSaves.Status.UNAVAILABLE, List.of()));
        }
    }

    private void coreOptionList() {
        int left = x() + 12;
        int contentWidth = panelWidth() - 24;
        int findWidth = 62;
        optionSearch = new TvSearchBox(font, left, cursor, contentWidth - findWidth - 4,
                buttonH(), ModTexts.c("play.core_search"));
        optionSearch.setMaxLength(CoreOptionView.MAX_KEY);
        optionSearch.setHint(ModTexts.c("play.core_search"));
        optionSearch.setValue(searchDraft);
        optionSearch.setResponder(text -> searchDraft = text);
        body.add(addRenderableWidget(optionSearch));
        body.add(addRenderableWidget(new LibraryButton(left + contentWidth - findWidth, cursor, findWidth, buttonH(),
                ModTexts.c("play.core_find"), ignored -> searchOptions())));
        cursor += buttonH() + 5;

        if (!renderOptionStatus()) return;
        if (optionResponse.options().isEmpty()) {
            String empty = optionQuery.isBlank() && optionFilter == Filter.ALL ? "play.core_empty" : "play.core_no_match";
            if (library != null && optionQuery.isBlank() && optionFilter == Filter.ALL && !hasOptionPager()) {
                emptyLibraryCatalog(false);
            } else note(ModTexts.s(empty));
            if (hasOptionPager()) optionPager();
            return;
        }
        for (CoreOptionView option : optionResponse.options()) {
            String value = optionLabel(option.key(), option.next().text(), option.next().label());
            String summary = library == null && pending(option) ? ModTexts.s("play.core_after_restart", value) : value;
            boolean suyu = SuyuProfile.OPTION.equals(option.key());
            String title = suyu ? ModTexts.s("play.suyu_profile") : optionTitle(option.description());
            var widget = row(title, summary, () -> {
                page = Page.CORE_OPTION;
                requestOptions(Action.DETAIL, option.key(), "");
            });
            widget.setTooltip(Tooltip.create(Component.literal(suyu ? title : option.description())));
        }
        if (hasOptionPager()) optionPager();
    }

    private boolean hasOptionPager() {
        return page == Page.CORE_OPTIONS && optionResponse != null
                && optionResponse.status() == RetroCoreOptionsPacket.Status.READY
                && (optionPage > 0 || optionResponse.hasMore());
    }

    private void optionPager() {
        int left = x() + 12;
        int width = (panelWidth() - 24 - 6) / 2;
        int y = height - 27;
        var previous = new LibraryButton(left, y, width, buttonH(), ModTexts.c("play.core_previous"),
                ignored -> requestOptionList(optionPage - 1));
        var next = new LibraryButton(left + width + 6, y, width, buttonH(), ModTexts.c("play.core_next"),
                ignored -> requestOptionList(optionPage + 1));
        previous.active = optionPage > 0;
        next.active = optionResponse.hasMore();
        chrome.add(addRenderableWidget(previous));
        chrome.add(addRenderableWidget(next));
    }

    private void controllerPorts() {
        note(ModTexts.s("play.port_types_help"));
        if (library == null && portable == null) button(ModTexts.c("play.seat_choose"), () -> openCoop(Page.CONTROLLER_PORTS), false);
        if (!renderOptionStatus()) return;
        if (optionResponse.options().isEmpty()) {
            if (library != null) emptyLibraryCatalog(true);
            else note(ModTexts.s("play.ports_empty"));
            return;
        }
        for (int i = 0; i < optionResponse.options().size(); i++) {
            CoreOptionView port = optionResponse.options().get(i);
            String value = deviceName(port.next().text());
            String summary = library == null && pending(port) ? ModTexts.s("play.core_after_restart", value) : value;
            tile(i, ModTexts.s("play.port_number", port.key()), summary, () -> {
                page = Page.CONTROLLER_PORT;
                requestOptions(Action.PORT_DETAIL, port.key(), "");
            });
        }
        finishTiles(optionResponse.options().size());
    }

    private void emptyLibraryCatalog(boolean ports) {
        note(ModTexts.s("library.catalog_empty"));
        if (optionResponse.editable() && !probing) {
            button(ModTexts.c("library.read_core"), () -> requestOptions(ports ? Action.PORT_PROBE : Action.PROBE,
                    optionQuery, optionFilter.id()), false);
        }
    }

    private void coreOptionDetail() {
        if (!renderOptionStatus()) return;
        if (optionResponse.options().isEmpty()) {
            note(ModTexts.s(isPortPage() ? "play.ports_empty" : "play.core_empty"));
            return;
        }
        CoreOptionView option = optionResponse.options().get(0);
        boolean port = isPortPage();
        boolean suyu = SuyuProfile.OPTION.equals(option.key());
        String[] description = option.description().split("\n", 2);
        String title = suyu ? ModTexts.s("play.suyu_profile") : optionTitle(description[0]);
        section(port ? ModTexts.s("play.port_number", option.key()) : title);
        String next = port ? deviceName(option.next().text())
                : optionLabel(option.key(), option.next().text(), option.next().label());
        if (library != null) {
            line(ModTexts.s("library.next_launch", next));
        } else {
            String running = port ? deviceName(option.running().text())
                    : optionLabel(option.key(), option.running().text(), option.running().label());
            line(ModTexts.s("play.core_now", running));
        }
        if (library == null && pending(option)) {
            line(ModTexts.s("play.core_after_restart", next));
            note(ModTexts.s("play.core_restart"));
        } else {
            cursor += 6;
        }
        if (!optionResponse.editable()) note(ModTexts.s("play.core_readonly"));
        if (option.hasOverride() && optionResponse.editable()) {
            button(ModTexts.c("play.core_reset"),
                    () -> requestOptions(port ? Action.PORT_RESET : Action.RESET, option.key(), ""), false);
        }
        for (CoreOptionView.Choice choice : option.choices()) {
            String label = port ? deviceName(choice.label()) : optionLabel(option.key(), choice.value(), choice.label());
            var widget = button(Component.literal(label),
                    () -> requestOptions(port ? Action.PORT_SET : Action.SET, option.key(), choice.value()), false);
            widget.active = optionResponse.editable();
            widget.selected(() -> (port ? choice.label() : choice.value()).equals(option.next().text()));
            if (port) widget.setTooltip(Tooltip.create(Component.literal(choice.label())));
        }
        cursor += 6;
        if (suyu) {
            note(ModTexts.s(SuyuProfile.RETROCONSOLE.equals(option.next().text())
                    ? "play.suyu_profile_retroconsole_path" : "play.suyu_profile_external_path"));
            note(ModTexts.s("play.suyu_firmware_path", SuyuProfile.FIRMWARE));
            note(ModTexts.s("play.suyu_mii_path", SuyuProfile.MII_DATABASE));
        }
        if (description.length > 1) note(description[1]);
        if (!port && !description[0].equals(optionTitle(description[0]))) note(description[0]);
        note(ModTexts.s("play.core_origin", optionSource(option.next().source())));
    }

    private static boolean pending(CoreOptionView option) {
        return !option.running().text().equals(option.next().text());
    }

    private static String optionTitle(String description) {
        int separator = description.lastIndexOf(" > ");
        return separator < 0 ? description : description.substring(separator + 3);
    }

    private static String optionLabel(String key, String value, String label) {
        if (SuyuProfile.OPTION.equals(key)) {
            if (SuyuProfile.RETROCONSOLE.equals(value)) return "RetroConsole";
            if (SuyuProfile.EXTERNAL.equals(value)) return ModTexts.s("play.suyu_profile_external");
        }
        return optionValue(label);
    }

    private static String optionValue(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "enabled", "on", "true" -> ModTexts.s("play.core_on");
            case "disabled", "off", "false" -> ModTexts.s("play.core_off");
            default -> value;
        };
    }

    private static String deviceName(String label) {
        return label.replaceFirst(" \\(#\\d+\\)$", "");
    }

    private boolean renderOptionStatus() {
        if (optionResponse == null) {
            String label = optionsSupported(isPortPage())
                    ? (isPortPage() ? "play.ports_loading" : "play.core_loading")
                    : (isPortPage() ? "play.ports_unsupported" : "play.core_unsupported");
            note(ModTexts.s(label));
            return false;
        }
        var status = optionResponse.status();
        if (status == RetroCoreOptionsPacket.Status.READY || status == RetroCoreOptionsPacket.Status.SAVED) return true;
        note(ModTexts.s("play.core_error." + status.name().toLowerCase(Locale.ROOT)));
        button(ModTexts.c("play.core_retry"), () -> {
            if (isPortPage()) openControllerPorts();
            else requestOptionList(optionPage);
        }, false);
        return false;
    }

    private static String optionSource(CoreOptionView.Source source) {
        return ModTexts.s("play.core_source." + source.name().toLowerCase(Locale.ROOT));
    }

    private boolean isGamepadPage() {
        return switch (page) {
            case GAMEPAD, GAMEPAD_BUTTONS, GAMEPAD_BUTTON, GAMEPAD_AXES, GAMEPAD_AXIS -> true;
            default -> false;
        };
    }

    private void openGamepad() {
        pad = portable != null ? portable.gamepad() : owner.gamepad();
        pad.reloadProfile();
        padDevice = pad.device();
        padStatus = null;
        page(Page.GAMEPAD);
    }

    private void openPadBinding(Page target, int binding) {
        if (target == Page.GAMEPAD_BUTTON) padButtonBack = page;
        padBinding = binding;
        padStatus = null;
        page(target);
    }

    private void gamepadHome() {
        if (!pad.profile().editable()) {
            note(ModTexts.s("play.pad_no_core"));
            return;
        }
        padNotice();
        if (renderPadCapture()) return;
        if (padDevice == null) {
            note(ModTexts.s("play.pad_no_device"));
        } else {
            line(ModTexts.s("play.pad_detected", padDevice.name()));
            cursor += 6;
            row(ModTexts.s("play.pad_find_button"), ModTexts.s("play.pad_find_hint"),
                    () -> startPadCapture(GamepadCapture.Kind.BUTTON));
        }
        row(ModTexts.s("play.pad_button_list"), ModTexts.s("play.pad_button_hint"), () -> page(Page.GAMEPAD_BUTTONS));
        row(ModTexts.s("play.pad_axes"), ModTexts.s("play.pad_axes_hint"), () -> page(Page.GAMEPAD_AXES));
        cursor += 4;
        note(ModTexts.s("play.pad_local_help", pad.coreId()));
    }

    private void gamepadButtons() {
        note(ModTexts.s("play.pad_buttons_help"));
        for (int i = 0; i < GamepadProfile.GLFW_BUTTONS.size(); i++) {
            int physical = i;
            tile(i, padLabel(GamepadProfile.GLFW_BUTTONS.get(i)), padTarget(pad.profile().button(i)),
                    () -> openPadBinding(Page.GAMEPAD_BUTTON, physical));
        }
        finishTiles(GamepadProfile.GLFW_BUTTONS.size());
    }

    private void gamepadButton() {
        int current = pad.profile().button(padBinding);
        padNotice();
        section(padPhysical(padBinding));
        line(ModTexts.s("play.pad_game_action", padTarget(current)));
        cursor += 6;
        int defaultTarget = GamepadProfile.defaultButton(padBinding);
        var actions = buttonPair(ModTexts.c("play.pad_default"), () -> savePadButton(defaultTarget),
                ModTexts.c("play.pad_clear"), () -> savePadButton(GamepadProfile.UNBOUND));
        actions.get(0).active = current != defaultTarget;
        actions.get(1).active = current != GamepadProfile.UNBOUND;
        section(ModTexts.s("play.pad_choose_action"));
        for (int i = 0; i < RetroInputBindings.BUTTONS.length; i += 2) {
            int left = RetroInputBindings.BUTTONS[i].retroId();
            int right = RetroInputBindings.BUTTONS[i + 1].retroId();
            var pair = buttonPair(Component.literal(padTarget(left)), () -> savePadButton(left),
                    Component.literal(padTarget(right)), () -> savePadButton(right));
            pair.get(0).selected(() -> current == left);
            pair.get(1).selected(() -> current == right);
        }
        section(ModTexts.s("play.pad_extra_actions"));
        for (int i = RetroInputBindings.BUTTONS.length; i < GamepadProfile.RETRO_BUTTONS.size(); i++) {
            int action = i;
            button(Component.literal(padTarget(i)), () -> savePadButton(action), false).selected(() -> current == action);
        }
    }

    private static String padPhysical(int input) {
        return ModTexts.s("play.pad_physical", padLabel(GamepadProfile.GLFW_BUTTONS.get(input)));
    }

    private void gamepadAxes() {
        note(ModTexts.s("play.pad_axes_help"));
        for (int i = 0; i < GamepadProfile.AXES.size(); i++) {
            int output = i;
            tile(i, padAxisName(i), padAxisBinding(pad.profile().axis(i)), () -> openPadBinding(Page.GAMEPAD_AXIS, output));
        }
        finishTiles(GamepadProfile.AXES.size());
    }

    private void gamepadAxis() {
        padNotice();
        if (renderPadCapture()) return;
        var current = pad.profile().axis(padBinding);
        boolean trigger = padBinding >= GamepadProfile.FIRST_TRIGGER;
        section(padAxisName(padBinding));
        line(ModTexts.s("play.pad_axis_from", padAxisBinding(current)));
        cursor += 6;
        if (padDevice != null) {
            button(ModTexts.c("play.pad_find_axis"),
                    () -> startPadCapture(trigger ? GamepadCapture.Kind.TRIGGER : GamepadCapture.Kind.STICK), true);
        }
        var defaultAxis = GamepadProfile.defaultAxis(padBinding);
        var actions = buttonPair(ModTexts.c("play.pad_default"), () -> savePadAxis(defaultAxis),
                ModTexts.c("play.pad_clear"), () -> savePadAxis(new GamepadProfile.Axis(GamepadProfile.UNBOUND, false)));
        actions.get(0).active = !defaultAxis.equals(current);
        actions.get(1).active = current.index() >= 0;
        if (!trigger && current.index() >= 0) {
            button(ModTexts.c("play.pad_invert"), () -> savePadAxis(new GamepadProfile.Axis(current.index(), !current.inverted())), false)
                    .selected(current::inverted);
        }
        section(ModTexts.s("play.pad_choose_axis"));
        int first = trigger ? GamepadProfile.FIRST_TRIGGER : 0;
        int end = trigger ? GamepadProfile.AXES.size() : GamepadProfile.FIRST_TRIGGER;
        for (int i = first; i < end; i++) {
            int source = i;
            button(Component.literal(padAxisName(i)), () -> savePadAxis(new GamepadProfile.Axis(source, false)), false)
                    .selected(() -> current.index() == source);
        }
    }

    private void startPadCapture(GamepadCapture.Kind kind) {
        if (padDevice == null) return;
        padCaptureDevice = padDevice.id();
        padCapture = new GamepadCapture(kind);
        padStatus = null;
        scroll = 0;
        rebuildWidgets();
    }

    private boolean renderPadCapture() {
        if (padCapture == null) return false;
        String instruction = switch (padCapture.stage()) {
            case WAIT_FOR_NEUTRAL -> "play.pad_capture_neutral";
            case WAIT_FOR_RELEASE, COMPLETE -> "play.pad_capture_release";
            case WAIT_FOR_INPUT -> page == Page.GAMEPAD ? "play.pad_capture_button"
                    : padBinding >= GamepadProfile.FIRST_TRIGGER ? "play.pad_capture_trigger"
                    : padBinding % 2 == 0 ? "play.pad_capture_right" : "play.pad_capture_down";
        };
        note(ModTexts.s(instruction));
        button(ModTexts.c("play.pad_cancel"), this::cancelPadCapture, false);
        return true;
    }

    private void cancelPadCapture() {
        padCapture = null;
        rebuildWidgets();
    }

    private void tickGamepad() {
        if (padCapture != null) {
            var previous = padCapture.stage();
            if (!pad.capture(padCaptureDevice, padCapture)) {
                padDevice = pad.device();
                padStatus = "play.pad_disconnected";
                cancelPadCapture();
            } else if (padCapture.stage() == GamepadCapture.Stage.COMPLETE) {
                var selection = padCapture.selection();
                padCapture = null;
                if (page == Page.GAMEPAD) openPadBinding(Page.GAMEPAD_BUTTON, selection.index());
                else savePadAxis(new GamepadProfile.Axis(selection.index(), selection.inverted()));
            } else if (previous != padCapture.stage()) {
                rebuildWidgets();
            }
            return;
        }
        long now = net.minecraft.Util.getMillis();
        if (now < padDevicePollAt) return;
        padDevicePollAt = now + 750;
        var detected = pad.device();
        if (!Objects.equals(detected, padDevice)) {
            padDevice = detected;
            rebuildWidgets();
        }
    }

    private void savePadButton(int target) {
        try {
            pad.bindButton(padBinding, target);
            padStatus = "play.pad_saved";
        } catch (IOException | RuntimeException e) {
            padSaveFailed(e);
        }
        scroll = 0;
        rebuildWidgets();
    }

    private void savePadAxis(GamepadProfile.Axis binding) {
        try {
            pad.bindAxis(padBinding, binding);
            padStatus = "play.pad_saved";
        } catch (IOException | RuntimeException e) {
            padSaveFailed(e);
        }
        scroll = 0;
        rebuildWidgets();
    }

    private void padSaveFailed(Exception error) {
        LOGGER.warn("Could not save gamepad profile for {}: {}", pad.coreId(), error.getMessage());
        padStatus = "play.pad_save_error";
    }

    private void padNotice() {
        if (padStatus != null) note(ModTexts.s(padStatus));
    }

    private String padTarget(int button) {
        if (button < 0) return ModTexts.s("play.pad_unbound");
        return button < 16 ? buttonName(button) : padLabel(GamepadProfile.RETRO_BUTTONS.get(button));
    }

    private static String padLabel(String control) {
        return control.length() == 1 ? control.toUpperCase(Locale.ROOT) : ModTexts.s("play.pad_input." + control);
    }

    private static String padAxisName(int axis) {
        return padLabel(GamepadProfile.AXES.get(axis));
    }

    private static String padAxisBinding(GamepadProfile.Axis axis) {
        if (axis.index() < 0) return ModTexts.s("play.pad_unbound");
        String name = padAxisName(axis.index());
        return axis.inverted() ? ModTexts.s("play.pad_inverted", name) : name;
    }

    private void openCoop() {
        openCoop(Page.MAIN);
    }

    private void openCoop(Page parent) {
        coopParent = parent;
        page = Page.COOP;
        scroll = 0;
        coopState = null;
        coopChangingSeat = false;
        coopRequestTime = 0;
        if (NetAccess.canSendToServer(RetroPayloads.COOP_REQUEST)) requestCoop(RetroCoopRequest.LIST);
        rebuildWidgets();
    }

    private void requestCoop(int selection) {
        UUID session = coopState == null ? RetroCoopRequest.NO_SESSION : coopState.session();
        coopRequestId = REQUESTS.incrementAndGet();
        coopChangingSeat = selection != RetroCoopRequest.LIST;
        coopRequestTime = net.minecraft.Util.getMillis();
        NetAccess.sendToServer(RetroPayloads.COOP_REQUEST,
                new RetroCoopRequest(owner.consolePosition(), coopRequestId, session, selection));
        if (coopChangingSeat) rebuildWidgets();
    }

    void onCoopState(RetroCoopState state) {
        if (!open || page != Page.COOP || state.requestId() != coopRequestId) return;
        RetroCoopState previous = coopState;
        boolean redraw = coopChangingSeat || previous == null || state.status() != previous.status()
                || state.selection() != previous.selection() || !state.seats().equals(previous.seats());
        coopState = state;
        coopChangingSeat = false;
        coopRequestTime = 0;
        coopRefreshAt = net.minecraft.Util.getMillis() + (state.status() == RetroCoopState.Status.READY ? 1000 : 2500);
        if (redraw) rebuildWidgets();
    }

    private void coop() {
        if (coopState == null) {
            note(ModTexts.s(NetAccess.canSendToServer(RetroPayloads.COOP_REQUEST)
                    ? "play.coop_loading" : "play.coop_unsupported"));
            return;
        }
        if (coopState.status() != RetroCoopState.Status.READY) {
            note(ModTexts.s("play.coop_status." + coopState.status().name().toLowerCase(Locale.ROOT)));
            if (coopState.status() == RetroCoopState.Status.UNAVAILABLE) return;
        }
        int selected = coopState.selection();
        boolean shared = coopState.seats().stream().anyMatch(seat -> seat.port() == 0 && seat.player().isEmpty());
        String role = selected >= 0 ? ModTexts.s("play.coop_role_seat", selected + 1)
                : ModTexts.s(selected == RetroCoopRequest.SHARED && shared ? "play.coop_role_shared" : "play.coop_role_watch");
        section(role);
        note(ModTexts.s("play.coop_route_help"));
        for (int i = 0; i < coopState.seats().size(); i++) {
            var seat = coopState.seats().get(i);
            boolean ownSeat = seat.port() == selected;
            boolean free = seat.player().isEmpty();
            int port = seat.port() + 1;
            String title = free ? ModTexts.s("play.coop_join_seat", port)
                    : ModTexts.s("play.coop_seat", port, ownSeat ? ModTexts.s("play.coop_you", seat.player()) : seat.player());
            var widget = tile(i, title, deviceName(seat.device()), () -> requestCoop(seat.port())).selected(ownSeat);
            widget.active = free && !ownSeat && !coopChangingSeat;
        }
        finishTiles(coopState.seats().size());
        cursor += 4;
        var modes = buttonPair(ModTexts.c("play.coop_shared"), () -> requestCoop(RetroCoopRequest.SHARED),
                ModTexts.c("play.coop_watch"), () -> requestCoop(RetroCoopRequest.WATCH));
        var sharedButton = modes.get(0).selected(() -> selected == RetroCoopRequest.SHARED && shared);
        sharedButton.active = shared && selected != RetroCoopRequest.SHARED && !coopChangingSeat;
        var watchButton = modes.get(1).selected(() -> selected == RetroCoopRequest.WATCH);
        watchButton.active = selected != RetroCoopRequest.WATCH && !coopChangingSeat;
    }
    private String buttonName(int id) {
        return switch(id) {
            case 0->"B";case 1->"Y";case 2->"Select";case 3->"Start";
            case 4->padLabel("dpad_up");case 5->padLabel("dpad_down");case 6->padLabel("dpad_left");case 7->padLabel("dpad_right");
            case 8->"A";case 9->"X";case 10->"L1";case 11->"R1";
            case 12->"L2";case 13->"R2";case 14->"L3";case 15->"R3";default->Integer.toString(id);
        };
    }
    private String keyName(KeyMapping key) {return key.getTranslatedKeyMessage().getString();}
    private void controls() {
        if (portable == null) row(ModTexts.s("play.seat_choose"), ModTexts.s("play.seat_hint"), () -> openCoop(Page.CONTROLS));
        row(ModTexts.s("play.pad_profile"), ModTexts.s("play.pad_profile_hint"), this::openGamepad);
        row(ModTexts.s("play.keyboard"), ModTexts.s("play.keyboard_hint"), () -> page(Page.KEYBOARD));
        row(ModTexts.s("play.controller_ports"), ModTexts.s("play.port_types_hint"), this::openControllerPorts);
    }

    private void keyboard() {
        note(ModTexts.s("play.keyboard_edit"));
        section(ModTexts.s("play.keyboard_buttons"));
        List<KeyHint> buttons = new ArrayList<>();
        List<KeyHint> directions = new ArrayList<>();
        for (var bind : RetroInputBindings.BUTTONS) {
            String direction = switch (bind.retroId()) {
                case 4 -> "up";
                case 5 -> "down";
                case 6 -> "left";
                case 7 -> "right";
                default -> "";
            };
            if (direction.isEmpty()) buttons.add(keyHint(buttonName(bind.retroId()), bind.key()));
            else directions.add(keyHint(directionLabel(direction), bind.key()));
        }
        keyGrid(buttons);
        section(ModTexts.s("play.keyboard_dpad"));
        keyGrid(directions);
        stickKeys("play.keyboard_left_stick", RetroInputBindings.LEFT_STICK);
        stickKeys("play.keyboard_right_stick", RetroInputBindings.RIGHT_STICK);
        if (owner != null && owner.touchProfile()) {
            section(ModTexts.s("play.keyboard_touch"));
            keyGrid(List.of(keyHint(ModTexts.s("play.bind.mic"), ModKeys.BTN_MIC), keyHint(ModTexts.s("play.bind.layout"), ModKeys.BTN_LAYOUT),
                    keyHint(ModTexts.s("play.bind.lid"), ModKeys.BTN_LID), keyHint(ModTexts.s("play.bind.touch"), ModKeys.BTN_CURSOR_TOUCH),
                    keyHint(ModTexts.s("play.bind.stylus"), ModKeys.VIRTUAL_STYLUS)));
        }
        section(ModTexts.s("play.menu"));
        keyGrid(List.of(keyHint(ModTexts.s("play.keyboard_open_menu"), ModKeys.OPEN_MENU),
                new KeyHint(ModTexts.s("play.keyboard_exit"), "Esc"),
                keyHint(ModTexts.s("play.keyboard_save"), ModKeys.SAVE_STATE),
                keyHint(ModTexts.s("play.keyboard_load"), ModKeys.LOAD_STATE)));
        if (owner != null && owner.keyboardProfile()) note(ModTexts.s("play.capture_compact"));
    }

    private KeyHint keyHint(String action, KeyMapping key) {
        return new KeyHint(action, keyName(key));
    }

    private void stickKeys(String title, RetroInputBindings.StickBind stick) {
        section(ModTexts.s(title));
        keyGrid(List.of(keyHint(directionLabel("up"), stick.up()), keyHint(directionLabel("down"), stick.down()),
                keyHint(directionLabel("left"), stick.left()), keyHint(directionLabel("right"), stick.right())));
    }

    private static String directionLabel(String direction) {
        return Component.translatable("key.keyboard." + direction).getString();
    }

    private static final int KEY_CELL_HEIGHT = 18;

    private void keyGrid(List<KeyHint> hints) {
        int content = panelWidth() - 24;
        int gap = 6;
        int width = (content - gap) / 2;
        boolean twoColumns = hints.stream().allMatch(hint -> UiTypography.bindingWidth(font, hint.action())
                + UiTypography.bindingWidth(font, hint.key()) + 26 <= width);
        int columns = twoColumns ? 2 : 1;
        int cellWidth = twoColumns ? width : content;
        for (int i = 0; i < hints.size(); i++) {
            int x = x() + 12 + i % columns * (cellWidth + gap);
            bindings.add(new BindingCell(hints.get(i), x, cursor + (i / columns) * (KEY_CELL_HEIGHT + 3), cellWidth));
        }
        cursor += ((hints.size() + columns - 1) / columns) * (KEY_CELL_HEIGHT + 3) + 7;
    }

    private Component renderBindings(GuiGraphics g, int mx, int my) {
        Component tooltip = null;
        for (var cell : bindings) {
            if (cell.y() + KEY_CELL_HEIGHT <= 42 || cell.y() >= bottom()) continue;
            var hint = cell.hint();
            String key = UiTypography.fitBinding(font, hint.key(), cell.width() * 2 / 3);
            int keyWidth = UiTypography.bindingWidth(font, key);
            int right = cell.x() + cell.width();
            int keyLeft = right - keyWidth - 11;
            String label = UiTypography.fitBinding(font, hint.action(), keyLeft - cell.x() - 12);
            g.fill(cell.x(), cell.y(), right, cell.y() + KEY_CELL_HEIGHT, 0xFF222B3A);
            g.fill(keyLeft, cell.y() + 2, right - 4, cell.y() + KEY_CELL_HEIGHT - 2, 0xFF364359);
            float y = UiTypography.bindingY(cell.y(), KEY_CELL_HEIGHT);
            UiTypography.drawAtY(g, font, UiTypography.bindingText(label), cell.x() + 6, y, 0xFFBEC9DA);
            UiTypography.drawAtY(g, font, UiTypography.bindingText(key), keyLeft + 4, y, 0xFFF0F4FD);
            if (mx >= cell.x() && mx < right && my >= Math.max(42, cell.y()) && my < Math.min(bottom(), cell.y() + KEY_CELL_HEIGHT)
                    && (!label.equals(hint.action()) || !key.equals(hint.key()))) {
                tooltip = UiTypography.text(hint.action() + " · " + hint.key());
            }
        }
        return tooltip;
    }

    private void volume() {
        int y=cursor;cursor+=28;
        var slider=new UiSlider(x()+12,y,panelWidth()-24,24,SoundPrefs.volume(),v->{ if (portable == null) ClientAudioHandler.setVolume((float)v); },v->ModTexts.c("tv.volume",(int)Math.round(v*100))) {
            @Override public void onRelease(double mouseX, double mouseY) {super.onRelease(mouseX, mouseY);SoundPrefs.setVolume((float)value);}
            @Override protected void applyValue(){super.applyValue();SoundPrefs.setVolume((float)value);}
        };
        body.add(addRenderableWidget(slider));
    }
    private LibraryButton button(Component label,Runnable action,boolean primary) {
        var b=new LibraryButton(x()+12,cursor,panelWidth()-24,buttonH(),label,ignored->action.run());
        if(primary)b.primary();body.add(addRenderableWidget(b));cursor+=buttonH()+3;
        return b;
    }

    private List<LibraryButton> buttonPair(Component left, Runnable first, Component right, Runnable second) {
        int width = (panelWidth() - 24 - 6) / 2;
        var a = new LibraryButton(x() + 12, cursor, width, buttonH(), left, ignored -> first.run());
        var b = new LibraryButton(x() + 12 + width + 6, cursor, width, buttonH(), right, ignored -> second.run());
        body.add(addRenderableWidget(a));
        body.add(addRenderableWidget(b));
        cursor += buttonH() + 3;
        return List.of(a, b);
    }

    private TvMenuRow row(String title, String detail, Runnable action) {
        int height = detail.isEmpty() ? buttonH() + 4 : 33;
        var row = new TvMenuRow(x() + 12, cursor, panelWidth() - 24, height, title, detail, action);
        body.add(addRenderableWidget(row));
        cursor += height + 4;
        return row;
    }

    private static final int TILE_HEIGHT = 33;

    private TvMenuRow tile(int index, String title, String detail, Runnable action) {
        int width = (panelWidth() - 24 - 6) / 2;
        int column = index % 2;
        var tile = new TvMenuRow(x() + 12 + column * (width + 6), cursor, width, TILE_HEIGHT, title, detail, action);
        tile.setTooltip(Tooltip.create(Component.literal(detail.isBlank() ? title : title + " · " + detail)));
        body.add(addRenderableWidget(tile));
        if (column == 1) cursor += TILE_HEIGHT + 4;
        return tile;
    }

    private void finishTiles(int count) {
        if (count % 2 != 0) cursor += TILE_HEIGHT + 4;
    }

    private void section(String text) {
        addLabel(text, 14, 0xFFE9EFFB);
        cursor += 16;
    }

    private void line(String text) {
        addLabel(text, 13, 0xFFADB7C8);
        cursor += 13;
    }

    private void addLabel(String text, int height, int color) {
        String label = TvMenuRow.fit(font, text, panelWidth() - 24);
        lines.add(new Line(UiTypography.text(label).getVisualOrderText(), cursor, height, color));
    }

    private void note(String text) {
        cursor += 4;
        for (var line : font.split(UiTypography.text(text), panelWidth() - 24)) {
            lines.add(new Line(line, cursor, 14, 0xFFADB7C8));
            cursor += 14;
        }
        cursor += 4;
    }
    @Override public void render(GuiGraphics g,int mx,int my,float pt) {
        if(!open)return;
g.pose().pushPose(); g.pose().translate(0,0,400); try {
        if(page==Page.BEZEL){bezel.renderBackground(g);bezel.render(g,mx,my,pt);return;}
        g.fill(x(),0,width,height,0xFF181D25);g.fill(x(),0,x()+1,height,0xFF4D5769);
        int tx=headerTextX();
        String heading=switch(page){
            case MAIN -> gameName();
            case LIBRARY -> ModTexts.s("library.manage");
            case LIBRARY_SAVES -> ModTexts.s("library.saves");
            case CORE_OPTIONS -> filterTitle(optionFilter);
            default -> ModTexts.s(switch(page){
            case SAVES -> "play.saves";
            case CONTROLS -> "play.controls";
            case KEYBOARD -> "play.keyboard";
            case CORE_HOME, CORE_OPTION -> "play.core_options";
            case CONTROLLER_PORTS, CONTROLLER_PORT -> "play.controller_ports";
            case COOP -> "play.coop";
            case GAMEPAD, GAMEPAD_BUTTON -> "play.pad_profile";
            case GAMEPAD_BUTTONS -> "play.pad_button_list";
            case GAMEPAD_AXES, GAMEPAD_AXIS -> "play.pad_axes";
            default -> "play.av";
            });
        };
        g.drawString(font,UiTypography.text(UiTypography.trim(font,heading,width-40-tx)),tx,16,0xFFE8EAF0,false);
        String context = library != null ? libraryName : gameName();
        g.drawString(font,UiTypography.text(page==Page.MAIN?ModTexts.s("play.menu"):UiTypography.trim(font,context,width-40-tx)),tx,29,0xFFADB7C8,false);
        g.fill(x()+1,40,width,41,0xFF353F50);
        g.enableScissor(x()+1,42,width,bottom());
        for (var line : lines) {
            UiTypography.drawAtY(g, font, line.text(), x() + 12, UiTypography.textY(line.y(), line.height()), line.color());
        }
        Component keyTooltip = renderBindings(g,mx,my);
        for(var widget:body)widget.render(g,mx,my,pt);
        g.disableScissor();
        if(maxScroll>0) {
            int h=Math.max(12,(bottom()-44)*(bottom()-44)/(bottom()-44+maxScroll));
            int sy=44+(bottom()-44-h)*scroll/Math.max(1,maxScroll);
            g.fill(width-4,44,width-2,bottom(),0xFF353F50);g.fill(width-4,sy,width-2,sy+h,0xFF818FBF);
        }
        if(page==Page.MAIN || hasOptionPager()) g.fill(x()+1,bottom()+2,width,bottom()+3,0xFF353F50);
        for(var widget:chrome)widget.render(g,mx,my,pt);
        if (keyTooltip != null) g.renderTooltip(font, keyTooltip, mx, my);
    } finally { g.pose().popPose(); }
}
    @Override public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        InputConstants.Key key = InputConstants.getKey(keyCode, scanCode);
        if(ModKeys.isActiveAndMatches(ModKeys.OPEN_MENU, key)){closeMenu();return true;}
        if(page==Page.BEZEL)return bezel.keyPressed(keyCode, scanCode, modifiers);
        if (page == Page.KEYBOARD && ModKeys.isActiveAndMatches(ModKeys.OPEN_CONTROLS, key)) { closeMenu(); return true; }
        if(keyCode==256){if(page==Page.MAIN)closeMenu();else back();return true;}
        if (optionSearch != null && optionSearch.isFocused()) {
            if (keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER) {
                searchOptions();
                return true;
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        if((owner != null || portable != null) && ModKeys.isActiveAndMatches(ModKeys.SAVE_STATE, key)){requestState(true);return true;}
        if((owner != null || portable != null) && ModKeys.isActiveAndMatches(ModKeys.LOAD_STATE, key)){requestState(false);return true;}
        if(keyCode==266||keyCode==267){scrollBy(keyCode==266?-72:72);return true;}
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
    @Override public boolean keyReleased(int keyCode, int scanCode, int modifiers){return page==Page.BEZEL?bezel.keyReleased(keyCode, scanCode, modifiers):super.keyReleased(keyCode, scanCode, modifiers);}
    @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if(page==Page.BEZEL)return bezel.mouseClicked(mouseX, mouseY, button);
        if(mouseX<x())return true;
        return super.mouseClicked(mouseX, mouseY, button);
    }
    @Override public boolean mouseDragged(double mouseX, double mouseY, int button, double dx, double dy){return page==Page.BEZEL?bezel.mouseDragged(mouseX, mouseY, button, dx, dy):super.mouseDragged(mouseX, mouseY, button, dx, dy);}
    @Override public boolean mouseReleased(double mouseX, double mouseY, int button){return page==Page.BEZEL?bezel.mouseReleased(mouseX, mouseY, button):super.mouseReleased(mouseX, mouseY, button);}
    @Override public boolean mouseScrolled(double mx,double my,double hy){if(page==Page.BEZEL)return bezel.mouseScrolled(mx,my,hy);scrollBy((int)(-hy*24));return true;}
    private void scrollBy(int amount){int next=Math.max(0,Math.min(maxScroll,scroll+amount));if(next!=scroll){scroll=next;rebuildWidgets();}}
    private String gameName() {
        return portable != null ? portable.gameName() : owner.gameName();
    }

    private void requestState(boolean save) {
        if (portable != null) portable.requestState(save);
        else owner.requestState(save);
    }

    @Override public void onClose(){closeMenu();}
    @Override public boolean isPauseScreen(){return false;}
}
