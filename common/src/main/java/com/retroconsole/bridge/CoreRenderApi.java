package com.retroconsole.bridge;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import static com.retroconsole.bridge.LibretroEnvironment.RETRO_HW_CONTEXT_VULKAN;

enum CoreRenderApi {
    AUTO("Auto"), OPENGL("OpenGL"), VULKAN("Vulkan");

    static final String OPTION = "retroconsole_graphics_api";
    static final List<String> CHOICES = List.of(AUTO.label, OPENGL.label, VULKAN.label);
    private static final Pattern RENDERER_KEY =
            Pattern.compile(".*_(renderer|backend|gpu_api|graphics_api|gfx_api|video_api|video_driver|rendering_api)$");
    private static final List<String> GL_VALUES = List.of("opengl", "openglcore", "glcore", "gl", "opengles", "gles");
    final String label;

    CoreRenderApi(String label) { this.label = label; }

    static CoreRenderApi from(String value) {
        for (CoreRenderApi api : values()) if (api.label.equalsIgnoreCase(value)) return api;
        return AUTO;
    }

    static boolean knownHardwareCore(String stem) {
        return stem.toLowerCase(Locale.ROOT).matches("(flycast|pcsx2|lrps2|pcee2|ppsspp|dolphin|cemu|citra|boom3|mkxp-z)_libretro.*");
    }

    static boolean isHardware(int context) {
        return context >= 1 && context <= RETRO_HW_CONTEXT_VULKAN;
    }

    boolean accepts(int context) {
        return switch (this) {
            case AUTO -> true;
            case OPENGL -> context >= 1 && context < RETRO_HW_CONTEXT_VULKAN;
            case VULKAN -> context == RETRO_HW_CONTEXT_VULKAN;
        };
    }

    String rendererValue(String key, List<String> values) {
        if (this == AUTO || !RENDERER_KEY.matcher(key).matches()) return null;
        for (String wanted : this == VULKAN ? List.of("vulkan") : GL_VALUES) {
            for (String value : values) {
                if (value != null && wanted.equals(value.toLowerCase(Locale.ROOT).replaceAll("[ _-]", ""))) {
                    return value;
                }
            }
        }
        return null;
    }

    static boolean hasRendererChoice(String key, List<String> values) {
        return OPENGL.rendererValue(key, values) != null || VULKAN.rendererValue(key, values) != null;
    }
}
