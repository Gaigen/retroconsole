package com.retroconsole.client;

import com.retroconsole.block.ConsoleAccess;
import com.retroconsole.network.NetAccess;
import com.retroconsole.network.RetroConsoleAccessPacket;
import com.retroconsole.network.payload.RetroPayloads;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.UUID;

final class ConsoleAccessScreen extends Screen {
    private final Screen parent;
    private final BlockPos pos;
    private final UUID consoleId;
    private final ConsoleAccess initial;
    private final String selectedRom;
    private final String selectedCore;
    private EditBox folder, rom, core;
    private Component status;

    ConsoleAccessScreen(Screen parent, BlockPos pos, UUID consoleId, ConsoleAccess initial,
                        String selectedRom, String selectedCore) {
        super(ModTexts.c("access.title"));
        this.parent = parent;
        this.pos = pos;
        this.consoleId = consoleId;
        this.initial = initial;
        this.selectedRom = selectedRom;
        this.selectedCore = selectedCore;
    }

    private int panelWidth() { return Math.min(348, width - 24); }
    private int left() { return (width - panelWidth()) / 2; }
    private int top() { return Math.max(12, (height - 193) / 2); }

    @Override
    protected void init() {
        int x = left(), y = top(), w = panelWidth();
        String folderValue = folder == null ? initial.folder() : folder.getValue();
        String romValue = rom == null ? initial.rom() : rom.getValue();
        String coreValue = core == null ? initial.core() : core.getValue();
        folder = field("access.folder", folderValue, x, y + 42, w);
        rom = field("access.game", romValue, x, y + 77, w);
        core = field("access.core", coreValue, x, y + 112, w);
        int buttonWidth = (w - 8) / 3;
        var useSelection = addRenderableWidget(Button.builder(ModTexts.c("access.use_selection"), button -> {
            if (!selectedRom.isEmpty()) rom.setValue(selectedRom);
            if (!selectedCore.isEmpty()) core.setValue(selectedCore);
            status = null;
        }).bounds(x, y + 139, buttonWidth, 20).build());
        useSelection.active = !selectedRom.isEmpty() || !selectedCore.isEmpty();
        addRenderableWidget(Button.builder(ModTexts.c("access.clear"), button -> {
            folder.setValue("");
            rom.setValue("");
            core.setValue("");
            status = null;
        }).bounds(x + buttonWidth + 4, y + 139, buttonWidth, 20).build());
        addRenderableWidget(Button.builder(ModTexts.c("access.save"), button -> save())
                .bounds(x + 2 * buttonWidth + 8, y + 139, buttonWidth, 20).build());
        setInitialFocus(folder);
    }

    private EditBox field(String key, String value, int x, int y, int width) {
        var box = new EditBox(font, x, y, width, 18, ModTexts.c(key));
        box.setMaxLength(RetroConsoleAccessPacket.MAX_FIELD_LENGTH);
        box.setValue(value);
        box.setResponder(s -> status = null);
        return addRenderableWidget(box);
    }

    private void save() {
        var rules = ConsoleAccess.parse(folder.getValue(), rom.getValue(), core.getValue()).orElse(null);
        if (rules == null) {
            status = ModTexts.c("access.invalid");
            return;
        }
        NetAccess.sendToServer(RetroPayloads.CONSOLE_ACCESS,
                new RetroConsoleAccessPacket(pos, consoleId, rules.folder(), rules.rom(), rules.core()));
        onClose();
    }

    @Override
    public void onClose() {
        if (minecraft != null) minecraft.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractBackground(graphics, mouseX, mouseY, delta);
        graphics.fill(left() - 8, top() - 8, left() + panelWidth() + 8, top() + 187, 0xF0171C25);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        int x = left(), y = top();
        graphics.text(font, getTitle(), x, y, 0xFFFFFFFF);
        graphics.text(font, ModTexts.c("access.hint"), x, y + 14, 0xFFC8D0DB);
        graphics.text(font, ModTexts.c("access.folder"), x, y + 31, 0xFFFFFFFF);
        graphics.text(font, ModTexts.c("access.game"), x, y + 66, 0xFFFFFFFF);
        graphics.text(font, ModTexts.c("access.core"), x, y + 101, 0xFFFFFFFF);
        if (status != null) {
            graphics.textWithWordWrap(font, status, x, y + 166, panelWidth(), 0xFFFFAA88);
        }
    }
}
