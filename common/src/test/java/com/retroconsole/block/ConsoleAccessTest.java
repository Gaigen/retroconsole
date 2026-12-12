package com.retroconsole.block;

import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ConsoleAccessTest {
    @Test
    void directoryRestrictionMatchesWholePathSegments() {
        var access = ConsoleAccess.parse("arcade\\gamecube/", "", "dolphin").orElseThrow();

        assertTrue(access.allows("dolphin", "arcade/gamecube/Party.iso"));
        assertTrue(access.allows("dolphin", "arcade/gamecube/region/Party.iso"));
        assertFalse(access.allows("snes9x", "arcade/gamecube/Party.iso"));
        assertFalse(access.allows("dolphin", "arcade/gamecube_other/Party.iso"));
        assertFalse(access.allows("dolphin", "arcade/gamecube/../Party.iso"));
    }

    @Test
    void oneGameCanBePinnedAndRulesSurviveSaveAndLoad() {
        var access = ConsoleAccess.parse("", "snes/Arcade Game.sfc", "snes9x").orElseThrow();
        var tag = new CompoundTag();
        access.save(tag);

        var loaded = ConsoleAccess.load(tag);
        assertEquals(access, loaded);
        assertTrue(loaded.allows("snes9x", "snes/Arcade Game.sfc"));
        assertFalse(loaded.allows("snes9x", "snes/Other Game.sfc"));
        assertEquals(ConsoleAccess.OPEN, ConsoleAccess.load(new CompoundTag()));
    }

    @Test
    void invalidRulesAreRejected() {
        assertTrue(ConsoleAccess.parse("../snes", "", "").isEmpty());
        assertTrue(ConsoleAccess.parse("", "C:/outside.sfc", "").isEmpty());
        assertTrue(ConsoleAccess.parse("snes", "gba/Other.gba", "").isEmpty());
        assertTrue(ConsoleAccess.parse("", "", "some/other_core").isEmpty());
    }
}
