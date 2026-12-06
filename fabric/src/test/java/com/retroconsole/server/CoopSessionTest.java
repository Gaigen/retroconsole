package com.retroconsole.server;

import com.retroconsole.bridge.LibretroBridge;
import com.retroconsole.bridge.LibretroCore;
import com.retroconsole.network.RetroCoopState.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static com.retroconsole.network.RetroCoopRequest.SHARED;
import static com.retroconsole.network.RetroCoopRequest.WATCH;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class CoopSessionTest {
    @BeforeEach void hasNativeCore() {
        assumeTrue(System.getProperty("retroconsole.testCore") != null, "Synthetic libretro core not configured");
    }

    @Test void switchesAndReleasesFourSeatsWithoutLeavingInputHeld(@TempDir Path temp) throws Exception {
        Path rom = Files.write(temp.resolve("four-ports.bin"), new byte[]{4});
        try (LibretroCore core = newCore(temp)) {
            assertTrue(core.loadGame(rom));
            var coop = new CoopSession(core);
            assertEquals(List.of(0, 1, 2, 3), coop.ports().stream().map(LibretroCore.ControllerPort::index).toList());
            assertEquals(1, readInput(core).getInt(34));
            assertEquals(1, readInput(core).getInt(38));
            UUID p1 = UUID.randomUUID(), p2 = UUID.randomUUID(), p3 = UUID.randomUUID(), p4 = UUID.randomUUID();
            assertEquals(Status.READY, coop.select(p1, 0));
            assertEquals(Status.READY, coop.select(p2, 1));
            assertEquals(Status.READY, coop.select(p3, 2));
            assertEquals(Status.READY, coop.select(p4, 3));
            assertEquals(Status.TAKEN, coop.select(p3, 3));
            assertEquals(Status.INVALID, coop.select(p3, 4));
            assertEquals(2, coop.selection(p3));
            coop.button(p3, 0, true);
            coop.button(p4, 1, true);
            coop.analog(p3, (short) 3200, (short) 0, (short) 0, (short) -4000);
            coop.triggers(p4, (short) 5000, (short) 6000, 1);

            var state = readInput(core);
            assertEquals(1, state.getShort(42));
            assertEquals(3200, state.getShort(44));
            assertEquals(-4000, state.getShort(46));
            assertEquals(2 | (1 << 12), state.getShort(52));
            assertEquals(5000, state.getShort(58));
            assertEquals(6000, state.getShort(60));

            coop.release(p4);
            assertNull(coop.occupant(3));
            assertEquals(Status.READY, coop.select(p3, 3));
            assertNull(coop.occupant(2));
            assertEquals(p3, coop.occupant(3));
            state = readInput(core);
            for (int offset = 42; offset < 62; offset += 2) assertEquals(0, state.getShort(offset));
            assertEquals(Status.READY, coop.select(p3, WATCH));
            assertEquals(Status.READY, coop.select(p4, 3));
            coop.button(p3, 0, true);
            coop.button(p4, 1, true);
            assertEquals(2, readInput(core).getShort(52));
        }
    }

    @Test void sharedP1KeepsOtherPlayersHeldButtonsUntilSomeoneTakesTheSeat(@TempDir Path temp) throws Exception {
        Path rom = Files.write(temp.resolve("two-ports.bin"), new byte[]{0});
        try (LibretroCore core = newCore(temp)) {
            assertTrue(core.loadGame(rom));
            var coop = new CoopSession(core);
            UUID p1 = UUID.randomUUID(), other = UUID.randomUUID();
            assertEquals(List.of(0, 1), coop.ports().stream().map(LibretroCore.ControllerPort::index).toList());
            assertEquals(Status.INVALID, coop.select(p1, 2));
            assertEquals(SHARED, coop.selection(p1));
            coop.button(other, LibretroBridge.RETRO_DEVICE_ID_JOYPAD_MIC, true);
            assertEquals(1, readInput(core).get(6));
            coop.button(p1, 0, true);
            coop.button(other, 0, true);
            coop.button(p1, 0, false);
            assertEquals(1, readInput(core).getShort(24));
            coop.key(p1, 'a', true);
            coop.key(other, 'a', true);
            coop.key(p1, 'a', false);
            coop.mouse(other, 0, 0, 1, 0);
            coop.pointer(other, (short) 100, (short) 200, true);
            var state = readInput(core);
            for (int offset = 62; offset <= 64; offset++) assertEquals(1, state.get(offset));

            assertEquals(Status.READY, coop.select(p1, 0));
            coop.button(other, 0, true);
            state = readInput(core);
            assertEquals(0, state.getShort(24));
            assertEquals(0, state.get(6));
            for (int offset = 62; offset <= 64; offset++) assertEquals(0, state.get(offset));
            assertEquals(Status.READY, coop.select(p1, 1));
            coop.button(other, 0, true);
            assertEquals(1, readInput(core).getShort(24));
            coop.release(other);
            assertEquals(0, readInput(core).getShort(24));
        }
    }

    private LibretroCore newCore(Path temp) {
        return LibretroCore.load(Path.of(System.getProperty("retroconsole.testCore")), temp.toString(), temp.toString());
    }

    private ByteBuffer readInput(LibretroCore core) {
        core.runFrame();
        return ByteBuffer.wrap(core.getSaveRam()).order(ByteOrder.nativeOrder());
    }
}
