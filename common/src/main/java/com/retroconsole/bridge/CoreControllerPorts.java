package com.retroconsole.bridge;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.retroconsole.config.CoreOptionView;
import com.retroconsole.config.CoreOptionView.Source;
import com.retroconsole.config.CoreOptionView.Value;
import com.retroconsole.config.JsonConfigFile;
import com.retroconsole.config.RetroArchConfig;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Copies libretro controller descriptions and applies configured devices at game launch. */
final class CoreControllerPorts {
    private static final Logger LOGGER = LoggerFactory.getLogger("LibretroControllerPorts");
    private static final Gson GSON = new Gson();
    // Both structs are one pointer followed by an unsigned int and alignment padding.
    private static final int STRUCT_SIZE = 2 * Native.POINTER_SIZE;
    private static final int MAX_DEVICE_TYPES = 256;
    private static final int LEGACY_PORTS = 2;

    private record Device(long id, String description) {}
    private record Port(Long effectiveDevice, List<Device> devices) {}
    private record Selection(long id, Path source) {}
    private record Applied(long id, Source source) {}
    private record MenuPort(List<Device> devices, Applied running, Applied fallback) {}

    private final Path configFile;
    private final Path catalogFile;
    private final Map<Integer, Selection> configured = new LinkedHashMap<>();
    private final Map<Integer, Selection> imported = new LinkedHashMap<>();
    private final Map<Integer, Applied> applied = new LinkedHashMap<>();
    private volatile Map<String, MenuPort> menu = Map.of();
    private volatile List<LibretroCore.ControllerPort> activePorts = List.of();
    private Map<Integer, List<Device>> advertised = Map.of();

    CoreControllerPorts(Path directory, Path corePath, RetroArchConfig remap) {
        configFile = CoreConfigFiles.forCore(directory == null ? null : directory.resolve("controllers"), corePath);
        catalogFile = configFile == null ? null
                : directory.resolve("available").resolve("controllers").resolve(configFile.getFileName());
        if (configFile == null) return;
        if (remap.file() != null) {
            for (int port = 1; port <= LibretroCore.MAX_PORTS; port++) {
                String value = remap.values().get("input_libretro_device_p" + port);
                if (value != null) readDevice(imported, port, value, remap.file());
            }
        }
        try {
            for (var entry : JsonConfigFile.read(configFile).entrySet()) {
                readSelection(entry.getKey(), entry.getValue());
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not read controller ports from {}: {}", configFile, e.getMessage());
        }
    }

    private void readSelection(String key, JsonElement value) {
        try {
            int port = Integer.parseInt(key);
            if (port < 1 || port > LibretroCore.MAX_PORTS || !Integer.toString(port).equals(key)) {
                LOGGER.warn("Ignoring controller port {} in {}: expected a port from 1 to {}",
                        key, configFile, LibretroCore.MAX_PORTS);
                return;
            }
            Long device = jsonDevice(value);
            if (device == null) {
                throw new NumberFormatException();
            }
            configured.put(port - 1, new Selection(device, configFile));
        } catch (NumberFormatException e) {
            LOGGER.warn("Ignoring controller selection for port {} in {}: expected a port number and an integer device ID",
                    key, configFile);
        }
    }

    private static Long jsonDevice(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return null;
        return deviceId(value.getAsString());
    }

    private static Long deviceId(String value) {
        try {
            long device = Long.parseLong(value);
            return device >= 0 && device <= 0xFFFF_FFFFL ? device : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static void readDevice(Map<Integer, Selection> selections, int port, String value, Path source) {
        Long device = deviceId(value);
        if (device == null) {
            LOGGER.warn("Ignoring controller port {} in {}: invalid device ID", port, source);
            return;
        }
        selections.put(port - 1, new Selection(device, source));
    }

    void capture(Pointer data) {
        if (data == null) return;
        Map<Integer, List<Device>> ports = new LinkedHashMap<>();
        for (int port = 0; port < LibretroCore.MAX_PORTS; port++) {
            long offset = (long) port * STRUCT_SIZE;
            Pointer types = data.getPointer(offset);
            if (types == null) break; // zeroed terminator
            int count = data.getInt(offset + Native.POINTER_SIZE);
            List<Device> devices = new ArrayList<>();
            for (int i = 0; i < Math.min(count, MAX_DEVICE_TYPES); i++) {
                long typeOffset = (long) i * STRUCT_SIZE;
                Pointer description = types.getPointer(typeOffset);
                long id = Integer.toUnsignedLong(types.getInt(typeOffset + Native.POINTER_SIZE));
                devices.add(new Device(id, description == null ? null : description.getString(0, "UTF-8")));
            }
            if (!devices.isEmpty()) ports.put(port, List.copyOf(devices));
        }
        advertised = ports;
    }

    void apply(LibretroBridge core, boolean flycast) {
        applied.clear();
        for (int port = 0; port < LibretroCore.MAX_PORTS; port++) {
            if (port >= LEGACY_PORTS && !advertised.containsKey(port)) {
                // Flycast waits for all four calls before configuring its VMU.
                if (flycast && port < 4) core.retro_set_controller_port_device(port, LibretroBridge.RETRO_DEVICE_NONE);
                continue;
            }
            Selection selected = validate(port, configured.get(port));
            Applied device;
            if (selected != null) {
                device = new Applied(selected.id(), Source.RETROCONSOLE);
            } else {
                Selection fromRemap = validate(port, imported.get(port));
                device = fromRemap != null ? new Applied(fromRemap.id(), Source.RETROARCH) : defaultDevice(port);
            }
            core.retro_set_controller_port_device(port, (int) device.id());
            applied.put(port, device);
        }
        activePorts = snapshotActivePorts();
        LOGGER.info("Controller device IDs (P1 onward): {}", applied.values().stream().map(Applied::id).toList());
    }

    List<LibretroCore.ControllerPort> activePorts() {
        return activePorts;
    }

    private List<LibretroCore.ControllerPort> snapshotActivePorts() {
        List<LibretroCore.ControllerPort> ports = new ArrayList<>();
        applied.forEach((port, device) -> {
            if (device.id() == LibretroBridge.RETRO_DEVICE_NONE) return;
            List<Device> devices = advertised.getOrDefault(port, List.of());
            String label = devices.stream().filter(type -> type.id() == device.id())
                    .findFirst().map(CoreControllerPorts::deviceLabel).orElse("");
            ports.add(new LibretroCore.ControllerPort(port, label));
        });
        return List.copyOf(ports);
    }

    private Selection validate(int port, Selection requested) {
        if (requested == null) return null;
        if (advertised.getOrDefault(port, List.of()).stream().anyMatch(type -> type.id() == requested.id())) {
            return requested;
        }
        LOGGER.warn("Ignoring controller device {} for port {} in {}: core did not advertise it for that port",
                requested.id(), port + 1, requested.source());
        return null;
    }

    void writeCatalog(boolean onlyMissing) {
        if (catalogFile == null || advertised.isEmpty()) return;
        if (onlyMissing && Files.isRegularFile(catalogFile)) return;
        Map<Integer, Port> catalog = new LinkedHashMap<>();
        Map<String, MenuPort> published = new LinkedHashMap<>();
        advertised.forEach((port, devices) -> {
            Applied running = applied.get(port);
            catalog.put(port + 1, new Port(running == null ? null : running.id(), devices));
            if (running == null) return;
            Selection fromRemap = imported.get(port);
            Applied fallback = fromRemap != null && isAdvertised(devices, fromRemap.id())
                    ? new Applied(fromRemap.id(), Source.RETROARCH) : defaultDevice(port);
            published.put(Integer.toString(port + 1), new MenuPort(devices, running, fallback));
        });
        menu = Collections.unmodifiableMap(published);
        try {
            JsonConfigFile.write(catalogFile, catalog);
            LOGGER.info("Controller ports: {} (overrides: {})", catalogFile, configFile);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not write controller port catalog to {}: {}", catalogFile, e.getMessage());
        }
    }

    void readCatalog() throws IOException {
        Map<Integer, List<Device>> devicesByPort = new LinkedHashMap<>();
        for (var entry : JsonConfigFile.read(catalogFile).entrySet()) {
            int port = Integer.parseInt(entry.getKey()) - 1;
            if (port < 0 || port >= LibretroCore.MAX_PORTS || !entry.getValue().isJsonObject()) continue;
            Port description = GSON.fromJson(entry.getValue(), Port.class);
            if (description.devices() != null && !description.devices().isEmpty()) {
                devicesByPort.put(port, description.devices());
            }
        }
        advertised = devicesByPort;
        Map<String, MenuPort> published = new LinkedHashMap<>();
        devicesByPort.forEach((port, devices) -> {
            Selection fromRemap = imported.get(port);
            Applied fallback = fromRemap != null && isAdvertised(devices, fromRemap.id())
                    ? new Applied(fromRemap.id(), Source.RETROARCH) : defaultDevice(port);
            published.put(Integer.toString(port + 1), new MenuPort(devices, fallback, fallback));
        });
        menu = Collections.unmodifiableMap(published);
    }

    CoreOptionView.Page menu(String portKey) throws IOException {
        Map<String, MenuPort> snapshot = menu;
        if (snapshot.isEmpty()) return new CoreOptionView.Page(List.of(), false);
        JsonObject selections = JsonConfigFile.read(configFile);
        List<CoreOptionView> rows = new ArrayList<>();
        for (var entry : snapshot.entrySet()) {
            String key = entry.getKey();
            if (portKey != null && !portKey.equals(key)) continue;
            MenuPort port = entry.getValue();
            JsonElement entryValue = selections.get(key);
            Long choice = jsonDevice(entryValue);
            Applied next = choice != null && isAdvertised(port.devices(), choice)
                    ? new Applied(choice, Source.RETROCONSOLE) : port.fallback();
            List<CoreOptionView.Choice> choices = portKey == null ? List.of() : port.devices().stream()
                    .map(device -> new CoreOptionView.Choice(Long.toString(device.id()), deviceLabel(device)))
                    .distinct().toList();
            rows.add(new CoreOptionView(key, "", describe(port, port.running()), describe(port, next),
                    entryValue != null, choices));
        }
        return new CoreOptionView.Page(List.copyOf(rows), false);
    }

    boolean save(String portKey, String value, boolean reset) throws IOException {
        MenuPort port = menu.get(portKey);
        if (port == null) return false;
        Long device = reset ? null : deviceId(value);
        if (!reset && (device == null || !isAdvertised(port.devices(), device))) return false;
        JsonObject configured = JsonConfigFile.read(configFile);
        if (reset) {
            if (configured.remove(portKey) == null) return true;
        } else {
            configured.addProperty(portKey, device);
        }
        JsonConfigFile.write(configFile, configured);
        return true;
    }

    private Applied defaultDevice(int port) {
        long id = LibretroBridge.RETRO_DEVICE_JOYPAD;
        if (port >= LEGACY_PORTS) {
            List<Device> devices = advertised.get(port);
            if (!isAdvertised(devices, id)) {
                id = devices.stream().filter(device -> device.id() != LibretroBridge.RETRO_DEVICE_NONE)
                        .findFirst().orElse(devices.get(0)).id();
            }
        }
        return new Applied(id, Source.CORE_DEFAULT);
    }

    private static boolean isAdvertised(List<Device> devices, long id) {
        return devices.stream().anyMatch(device -> device.id() == id);
    }

    private static Value describe(MenuPort port, Applied device) {
        String label = port.devices().stream().filter(candidate -> candidate.id() == device.id())
                .findFirst().map(CoreControllerPorts::deviceLabel).orElse(Long.toString(device.id()));
        return new Value(label, device.source());
    }

    private static String deviceLabel(Device device) {
        String suffix = " (#" + device.id() + ")";
        String description = device.description();
        if (description == null || description.isBlank()) return Long.toString(device.id());
        int maxDescription = CoreOptionView.MAX_TEXT - suffix.length();
        return description.substring(0, Math.min(description.length(), maxDescription)) + suffix;
    }
}
