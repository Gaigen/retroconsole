package com.retroconsole.bridge;

import com.retroconsole.platform.OsUtil;
import com.sun.jna.Function;
import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;

import static com.retroconsole.bridge.LibretroEnvironment.*;

/** A headless libretro Vulkan context and its CPU-visible frame queue, owned by one core. */
final class VulkanRender implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(VulkanRender.class);
    private static final int VULKAN_INTERFACE_TYPE = 0;
    private static final int NEGOTIATION_VERSION = 2;
    private static final Object[] NO_ARGS = new Object[0];

    public interface Bridge extends Library {
        int rcv_available();
        Pointer rcv_create();
        int rcv_negotiate(Pointer handle, Pointer data);
        int rcv_open(Pointer handle);
        Pointer rcv_interface(Pointer handle);
        void rcv_begin(Pointer handle);
        int rcv_finish(Pointer handle, int width, int height, int capture);
        int rcv_take(Pointer handle, Pointer pixels, int capacity, int[] dimensions);
        void rcv_idle(Pointer handle);
        void rcv_free(Pointer handle);
    }

    private static final class NativeBridge {
        private static final Bridge INSTANCE = load();

        private static Bridge load() {
            String resource = "/natives/libheadless_vulkan." + OsUtil.nativeLibExt();
            try {
                var library = Native.extractFromResourcePath(resource, VulkanRender.class.getClassLoader());
                Bridge bridge = Native.load(library.getAbsolutePath(), Bridge.class);
                if (bridge.rcv_available() != 0) return bridge;
                LOGGER.info("Vulkan loader is unavailable");
            } catch (IOException | LinkageError e) {
                LOGGER.info("Vulkan bridge is unavailable: {}", e.getMessage());
            }
            return null;
        }
    }

    record Frame(int[] pixels, int width, int height) {}

    private Pointer handle;
    private Pointer contextReset;
    private Pointer contextDestroy;
    private boolean requested;
    private boolean ready;
    private boolean resetAttempted;
    private boolean refreshed;
    private int frameWidth, frameHeight;
    private final int[] dimensions = new int[2];
    private Memory pixels;
    private int capacity;
    private volatile int lastError;

    static boolean handlesEnvironment(int cmd) {
        return cmd == GET_HW_RENDER_INTERFACE || cmd == SET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE
                || cmd == GET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_SUPPORT;
    }

    boolean environment(int cmd, Pointer data) {
        if (data == null) return false;
        if (cmd == GET_HW_RENDER_INTERFACE) {
            if (!ready) return false;
            data.setPointer(0, NativeBridge.INSTANCE.rcv_interface(handle));
            return true;
        }
        if (data.getInt(0) != VULKAN_INTERFACE_TYPE || NativeBridge.INSTANCE == null) return false;
        if (cmd == GET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_SUPPORT) {
            data.setInt(4, NEGOTIATION_VERSION);
            return true;
        }
        return ensureHandle() && NativeBridge.INSTANCE.rcv_negotiate(handle, data) != 0;
    }

    boolean request(Pointer data) {
        if (ready || !ensureHandle()) return false;
        contextReset = data.getPointer(0x08);
        contextDestroy = data.getPointer(0x30);
        // These entry points belong to GL. Vulkan cores use GET_HW_RENDER_INTERFACE.
        data.setPointer(0x10, null);
        data.setPointer(0x18, null);
        requested = true;
        return true;
    }

    private boolean ensureHandle() {
        if (NativeBridge.INSTANCE == null) return false;
        if (handle == null) handle = NativeBridge.INSTANCE.rcv_create();
        return handle != null;
    }

    static boolean available() { return NativeBridge.INSTANCE != null; }

    boolean requested() { return requested; }
    boolean ready() { return ready; }
    void cancelRequest() { if (!ready) requested = false; }

    boolean open() {
        if (NativeBridge.INSTANCE.rcv_open(handle) == 0) {
            LOGGER.error("Failed to initialize the libretro Vulkan device");
            return false;
        }
        ready = true;
        if (contextReset != null) {
            resetAttempted = true;
            Function.getFunction(contextReset).invokeVoid(NO_ARGS);
        }
        LOGGER.info("Libretro Vulkan context initialized");
        return true;
    }

    /** Intercept hardware and duplicate frames, while allowing software frames from hybrid cores. */
    boolean video(Pointer data, int width, int height) {
        if (!requested) return false;
        long address = Pointer.nativeValue(data);
        if (address != -1 && address != 0) return false;
        refreshed = true;
        if (address == 0) return true;
        frameWidth = width;
        frameHeight = height;
        return true;
    }

    void begin() {
        refreshed = false;
        frameWidth = frameHeight = 0;
        NativeBridge.INSTANCE.rcv_begin(handle);
    }

    void finish(boolean capture) {
        if (!refreshed) return;
        int error = NativeBridge.INSTANCE.rcv_finish(handle, frameWidth, frameHeight, capture ? 1 : 0);
        if (error != 0 && error != lastError) LOGGER.warn("Vulkan frame submission failed with VkResult {}", error);
        lastError = error;
    }

    int errorCode() { return lastError; }

    String errorMessage() {
        int error = lastError;
        return error != 0 ? "Vulkan frame submission failed (VkResult " + error + ")" : null;
    }

    Frame take(int[] reuse) {
        int result = NativeBridge.INSTANCE.rcv_take(handle, pixels, capacity, dimensions);
        if (result == -1) {
            if (pixels != null) pixels.close();
            capacity = dimensions[0] * dimensions[1];
            pixels = new Memory((long) capacity * Integer.BYTES);
            result = NativeBridge.INSTANCE.rcv_take(handle, pixels, capacity, dimensions);
        }
        if (result != 1) return null;
        int count = dimensions[0] * dimensions[1];
        int[] output = reuse != null && reuse.length == count ? reuse : new int[count];
        pixels.read(0, output, 0, count);
        return new Frame(output, dimensions[0], dimensions[1]);
    }

    void idle() {
        if (ready) NativeBridge.INSTANCE.rcv_idle(handle);
    }

    void destroyContext() {
        if (resetAttempted && contextDestroy != null) {
            resetAttempted = false;
            try {
                Function.getFunction(contextDestroy).invokeVoid(NO_ARGS);
            } catch (Throwable failure) {
                LOGGER.warn("Vulkan context_destroy failed", failure);
            }
        }
    }

    @Override
    public void close() {
        if (handle != null) NativeBridge.INSTANCE.rcv_free(handle);
        if (pixels != null) pixels.close();
        handle = contextReset = contextDestroy = null;
        pixels = null;
        capacity = lastError = 0;
        ready = requested = resetAttempted = false;
    }
}
