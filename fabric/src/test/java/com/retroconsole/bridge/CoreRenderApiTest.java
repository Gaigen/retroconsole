package com.retroconsole.bridge;

import com.retroconsole.config.CoreOptionView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoreRenderApiTest {
    @Test
    void rendererValuesFollowTheCoreDeclaration() {
        assertEquals("Vulkan", CoreRenderApi.VULKAN.rendererValue("pcsx2_renderer", List.of("Auto", "OpenGL", "Vulkan")));
        assertEquals("opengl", CoreRenderApi.OPENGL.rendererValue("ppsspp_backend", List.of("auto", "opengl", "vulkan")));
        assertNull(CoreRenderApi.VULKAN.rendererValue("test_backend", List.of("software", "OpenGL")));
        assertNull(CoreRenderApi.VULKAN.rendererValue("test_output_device", List.of("OpenGL", "Vulkan")));
        assertNull(CoreRenderApi.AUTO.rendererValue("pcsx2_renderer", List.of("OpenGL", "Vulkan")));
    }

    @Test
    void existingHardwareCoreCanChooseAndPersistTheApiBeforeLaunch(@TempDir Path directory) throws Exception {
        var path = directory.resolve("flycast_libretro.dll");
        var options = new CoreOptions(directory, path, null);
        options.readCatalog();
        var page = options.menu("", 0, CoreRenderApi.OPTION, CoreOptionView.Filter.VIDEO);
        assertEquals(List.of("Auto", "OpenGL", "Vulkan"),
                page.options().get(0).choices().stream().map(CoreOptionView.Choice::value).toList());
        assertFalse(options.save(CoreRenderApi.OPTION, "D3D11", false));
        assertTrue(options.save(CoreRenderApi.OPTION, "Vulkan", false));
        assertEquals(CoreRenderApi.VULKAN, new CoreOptions(directory, path, null).renderApi());
        assertTrue(Files.isRegularFile(directory.resolve("flycast_libretro.json")));
        assertTrue(options.save(CoreRenderApi.OPTION, "", true));
        assertEquals(CoreRenderApi.AUTO, new CoreOptions(directory, path, null).renderApi());
    }

    @Test
    void discoveringHardwareExposesAChoiceForAnUnknownCore(@TempDir Path directory) throws Exception {
        var path = directory.resolve("example_libretro.dll");
        var options = new CoreOptions(directory, path, null);
        options.readCatalog();
        assertTrue(options.menu("", 0, CoreRenderApi.OPTION, CoreOptionView.Filter.VIDEO).options().isEmpty());

        options.offerRenderApi();
        options.writeCatalog(options::renderOverride, options::defaultValue, false);
        var cached = new CoreOptions(directory, path, null);
        cached.readCatalog();
        assertEquals(1, cached.menu("", 0, CoreRenderApi.OPTION, CoreOptionView.Filter.VIDEO).options().size());
        assertFalse(CoreRenderApi.VULKAN.accepts(LibretroEnvironment.RETRO_HW_CONTEXT_OPENGL_CORE));
        assertTrue(CoreRenderApi.VULKAN.accepts(LibretroEnvironment.RETRO_HW_CONTEXT_VULKAN));
    }
}
