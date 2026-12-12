package com.retroconsole.bridge;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.retroconsole.config.CoreOptionView;
import com.retroconsole.config.CoreOptionView.Filter;
import com.retroconsole.config.CoreOptionView.Source;
import com.retroconsole.config.CoreOptionView.Value;
import com.retroconsole.config.JsonConfigFile;
import com.retroconsole.config.RetroArchConfig;
import com.retroconsole.platform.OsUtil;
import com.retroconsole.platform.SuyuProfile;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Options declared by one running core and the operator's overrides for this launch. */
final class CoreOptions {
    private static final Logger LOGGER = LoggerFactory.getLogger("LibretroCoreOptions");
    private static final Gson GSON = new Gson();
    private static final int POINTER_SIZE = Native.POINTER_SIZE;
    private static final int MAX_VALUES = 128; // RETRO_NUM_CORE_OPTION_VALUES_MAX
    private static final int MAX_DEFINITIONS = 4096;
    private static final Pattern VIDEO = Pattern.compile("\\b(graphic\\w*|video|display|render\\w*|resolution|aspect|vsync|v sync|shader\\w*|texture\\w*|fps|efb|xfb|overscan|antialiasing|anti aliasing|palette)\\b");
    private static final Pattern AUDIO = Pattern.compile("\\b(audio|sound|dsp|volume|resampl\\w*|sample rate)\\b");
    private static final Pattern INPUT = Pattern.compile("\\b(input|control\\w*|gamepad\\w*|joypad\\w*|wiimote\\w*|mouse|keyboard|rumble|lightgun\\w*|multitap|hotkey\\w*|deadzone|bluetooth)\\b");
    private static final Pattern VIDEO_COMMON = Pattern.compile("\\b(resolution|aspect|vsync|v sync|renderer|rendering backend|video driver|graphics api)\\b");

    private record Definition(String description, String category, String help, String defaultValue,
                              List<String> values, Map<String, String> labels) {
        String label(String value) { return labels.getOrDefault(value, value); }
    }
    private record AvailableOption(String description, String defaultValue, String effectiveValue,
                                   List<String> values, String category, String help, Map<String, String> labels,
                                   String presetValue) {}
    private record MenuOption(String description, String help, Filter filter, boolean commonVideo, Value running,
                              Value fallback, List<CoreOptionView.Choice> choices) {}

    private final Map<String, Definition> definitions = new HashMap<>();
    private final Map<String, String> overrides = new HashMap<>();
    private final RetroArchConfig imported;
    private final Path overrideFile;
    private volatile Map<String, MenuOption> menu = Map.of();

    CoreOptions(Path directory, Path corePath, Path romPath) {
        overrideFile = CoreConfigFiles.forCore(directory, corePath);
        imported = directory == null ? RetroArchConfig.firstAvailable() : RetroArchConfig.firstAvailable(
                CoreConfigFiles.forGame(directory, corePath, romPath, ".opt"),
                directory.resolve(CoreConfigFiles.stem(corePath) + ".opt"));
        if (OsUtil.isWindows() && corePath != null
                && CoreConfigFiles.stem(corePath).toLowerCase(Locale.ROOT).startsWith("suyu_libretro")) {
            addSuyuProfile(SuyuProfile.EXTERNAL);
        }
        if (corePath != null && CoreRenderApi.knownHardwareCore(CoreConfigFiles.stem(corePath))) offerRenderApi();
        if (overrideFile == null) return;
        try {
            for (var entry : JsonConfigFile.read(overrideFile).entrySet()) {
                JsonElement value = entry.getValue();
                if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
                    overrides.put(entry.getKey(), value.getAsString());
                } else {
                    LOGGER.warn("Ignoring core option {} in {}: expected a string", entry.getKey(), overrideFile);
                }
            }
        } catch (IOException | RuntimeException e) {
            overrides.clear();
            LOGGER.warn("Could not read core options from {}: {}", overrideFile, e.getMessage());
        }
        if (overrides.containsKey(CoreRenderApi.OPTION)) offerRenderApi();
    }

    void offerRenderApi() {
        definitions.putIfAbsent(CoreRenderApi.OPTION, new Definition("Graphics API (RetroConsole)", "graphics",
                "Applies on the next launch. Vulkan requires support in both the core and the graphics driver.",
                CoreRenderApi.AUTO.label, CoreRenderApi.CHOICES, Map.of()));
    }

    CoreRenderApi renderApi() {
        return CoreRenderApi.from(overrides.get(CoreRenderApi.OPTION));
    }

    String renderOverride(String key) {
        if (CoreRenderApi.OPTION.equals(key)) return renderApi().label;
        Definition definition = definitions.get(key);
        return definition == null ? null : renderApi().rendererValue(key, definition.values());
    }

    private void declare(String key, Definition definition) {
        definitions.put(key, definition);
        if (CoreRenderApi.hasRendererChoice(key, definition.values())) offerRenderApi();
    }

    private void addSuyuProfile(String defaultChoice) {
        definitions.put(SuyuProfile.OPTION, new Definition("Suyu profile (firmware and saves)", "", "",
                defaultChoice, List.of(SuyuProfile.RETROCONSOLE, SuyuProfile.EXTERNAL),
                Map.of(SuyuProfile.EXTERNAL, "Existing Suyu profile", SuyuProfile.RETROCONSOLE, "RetroConsole")));
    }

    void setSuyuSystemDirectory(Path systemDir) {
        if (definitions.containsKey(SuyuProfile.OPTION)) addSuyuProfile(SuyuProfile.defaultChoice(systemDir));
    }

    String defaultValue(String key) {
        Definition definition = definitions.get(key);
        return definition == null ? null : definition.defaultValue();
    }

    String override(String key) {
        String value = overrides.get(key);
        Definition definition = definitions.get(key);
        if (definition == null) return null;
        if (value != null && definition.values().contains(value)) return value;
        value = imported.values().get(key);
        return value != null && definition.values().contains(value) ? value : null;
    }

    String declaredValue(String key, String value) {
        Definition definition = definitions.get(key);
        if (definition == null) return null;
        return definition.values().stream().filter(value::equalsIgnoreCase).findFirst().orElse(null);
    }

    void readVariables(Pointer variables, BiConsumer<String, String> registerDefault, boolean useLastValue) {
        if (variables == null) return;
        for (int i = 0; i < MAX_DEFINITIONS; i++) {
            long offset = (long) i * 2 * POINTER_SIZE;
            String key = readString(variables, offset);
            if (key == null || key.isEmpty()) break;
            String specification = readString(variables, offset + POINTER_SIZE);
            int separator = specification == null ? -1 : specification.indexOf(';');
            String description = separator < 0 ? specification : specification.substring(0, separator);
            List<String> values = new ArrayList<>();
            if (separator >= 0) {
                for (String value : specification.substring(separator + 1).split("\\|")) {
                    if (!value.isBlank()) values.add(value.trim());
                }
            }
            String defaultValue = values.isEmpty() ? "" : values.get(0);
            declare(key, new Definition(description, "", "", defaultValue, values, Map.of()));
            String fallback = useLastValue && !values.isEmpty() ? values.get(values.size() - 1) : defaultValue;
            registerDefault.accept(key, fallback);
        }
    }

    void readStructured(Pointer options, boolean versionTwo, boolean international,
                        BiConsumer<String, String> registerDefault) {
        if (options == null) return;
        Pointer array = international ? options.getPointer(0) : options;
        if (array == null) return;
        if (versionTwo) array = array.getPointer(POINTER_SIZE);
        if (array == null) return;

        int valuesOffset = (versionTwo ? 6 : 3) * POINTER_SIZE;
        int defaultOffset = valuesOffset + MAX_VALUES * 2 * POINTER_SIZE;
        int stride = defaultOffset + POINTER_SIZE;
        for (int i = 0; i < MAX_DEFINITIONS; i++) {
            long offset = (long) i * stride;
            String key = readString(array, offset);
            if (key == null || key.isEmpty()) break;
            String description = readString(array, offset + POINTER_SIZE);
            String category = versionTwo ? readString(array, offset + 5L * POINTER_SIZE) : "";
            String help = readString(array, offset + (versionTwo ? 3L : 2L) * POINTER_SIZE);
            List<String> values = new ArrayList<>();
            Map<String, String> labels = new HashMap<>();
            for (int valueIndex = 0; valueIndex < MAX_VALUES; valueIndex++) {
                long itemOffset = offset + valuesOffset + (long) valueIndex * 2 * POINTER_SIZE;
                String value = readString(array, itemOffset);
                if (value == null) break;
                values.add(value);
                String label = readString(array, itemOffset + POINTER_SIZE);
                if (label != null && !label.isBlank()) labels.put(value, trim(label));
            }
            String declaredDefault = readString(array, offset + defaultOffset);
            String defaultValue = declaredDefault;
            if ((defaultValue == null || defaultValue.isEmpty()) && !values.isEmpty()) {
                defaultValue = values.get(0);
            }
            declare(key, new Definition(description, category, help, defaultValue, values, labels));
            registerDefault.accept(key, declaredDefault == null ? "" : declaredDefault);
        }
    }

    private static String readString(Pointer struct, long offset) {
        Pointer value = struct.getPointer(offset);
        return value == null ? null : value.getString(0, "UTF-8");
    }

    void writeCatalog(Function<String, String> resolve, Function<String, String> fallback, boolean onlyMissing) {
        if (overrideFile == null) return;
        Path target = catalogFile();
        if (onlyMissing && Files.isRegularFile(target)) return;
        for (String key : overrides.keySet()) {
            Definition definition = definitions.get(key);
            if (definition == null || !definition.values().contains(overrides.get(key))) {
                LOGGER.warn("Ignoring core option {} in {}: key or value is not declared by this core",
                        key, overrideFile);
            }
        }
        if (imported.file() != null) {
            int matches = 0;
            for (var entry : imported.values().entrySet()) {
                Definition definition = definitions.get(entry.getKey());
                if (definition != null && definition.values().contains(entry.getValue())) matches++;
            }
            LOGGER.info("RetroArch options {}: {} of {} entries match this core",
                    imported.file(), matches, imported.values().size());
        }
        if (definitions.isEmpty()) return;

        try {
            Map<String, AvailableOption> available = new TreeMap<>();
            Map<String, MenuOption> published = new TreeMap<>();
            definitions.forEach((key, definition) -> {
                String effective = resolve.apply(key);
                available.put(key, new AvailableOption(
                        definition.description(), definition.defaultValue(), effective, definition.values(),
                        definition.category(), definition.help(), definition.labels(), fallback.apply(key)));
                if (key.length() > CoreOptionView.MAX_KEY || definition.values().isEmpty()) return;
                MenuOption row = menuOption(key, definition, available.get(key).presetValue(), effective);
                if (!row.choices().isEmpty()) published.put(key, row);
            });
            menu = Collections.unmodifiableMap(published);
            JsonConfigFile.write(target, available);
            LOGGER.info("Core options: {} (overrides: {})", target, overrideFile);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not write available core options to {}: {}", target, e.getMessage());
        }
    }

    private Path catalogFile() {
        return overrideFile.resolveSibling("available").resolve(overrideFile.getFileName());
    }

    void readCatalog() throws IOException {
        Map<String, MenuOption> published = new TreeMap<>();
        for (var entry : JsonConfigFile.read(catalogFile()).entrySet()) {
            String key = entry.getKey();
            if (key.length() > CoreOptionView.MAX_KEY || !entry.getValue().isJsonObject()) continue;
            AvailableOption option = GSON.fromJson(entry.getValue(), AvailableOption.class);
            if (option.values() == null || option.values().isEmpty()) continue;
            if (CoreRenderApi.OPTION.equals(key)) {
                offerRenderApi();
                continue;
            }
            var definition = new Definition(option.description(), option.category(), option.help(),
                    option.defaultValue(), option.values(), option.labels() == null ? Map.of() : option.labels());
            if (CoreRenderApi.hasRendererChoice(key, definition.values())) offerRenderApi();
            String renderer = renderApi().rendererValue(key, definition.values());
            MenuOption row = menuOption(key, definition, option.presetValue(), renderer != null ? renderer : overrides.get(key));
            if (!row.choices().isEmpty()) published.put(key, row);
        }
        Definition profile = definitions.get(SuyuProfile.OPTION);
        if (profile != null) {
            published.put(SuyuProfile.OPTION, menuOption(SuyuProfile.OPTION, profile,
                    profile.defaultValue(), override(SuyuProfile.OPTION)));
        }
        Definition renderer = definitions.get(CoreRenderApi.OPTION);
        if (renderer != null) {
            published.put(CoreRenderApi.OPTION, menuOption(CoreRenderApi.OPTION, renderer,
                    renderer.defaultValue(), renderApi().label));
        }
        menu = Collections.unmodifiableMap(published);
    }

    private MenuOption menuOption(String key, Definition definition, String preset, String effective) {
        Value base = displayValue(definition, preset,
                preset == null || preset.isEmpty() || preset.equals(definition.defaultValue())
                        ? Source.CORE_DEFAULT : Source.PRESET);
        String importedValue = imported.values().get(key);
        if (importedValue != null && definition.values().contains(importedValue)) {
            base = displayValue(definition, importedValue, Source.RETROARCH);
        }
        String configured = overrides.get(key);
        boolean overriddenRenderer = renderApi().rendererValue(key, definition.values()) != null;
        Value running = overriddenRenderer || (configured != null && definition.values().contains(configured))
                ? displayValue(definition, effective, Source.RETROCONSOLE) : base;
        List<CoreOptionView.Choice> choices = definition.values().stream()
                .filter(value -> value != null && value.length() <= CoreOptionView.MAX_TEXT)
                .distinct().limit(MAX_VALUES).map(value -> new CoreOptionView.Choice(value, trim(definition.label(value))))
                .toList();
        String description = definition.description();
        String title = trim(description == null || description.isBlank() ? key : description);
        Filter filter = categorize(key, title, definition.category());
        return new MenuOption(title, trim(definition.help()), filter,
                filter == Filter.VIDEO && VIDEO_COMMON.matcher(words(key + " " + title)).find(),
                running, base, choices);
    }

    private static Filter categorize(String key, String title, String category) {
        Filter explicit = categoryOf(words(category));
        if (explicit != Filter.ALL) return explicit;
        int separator = title.indexOf('>');
        if (separator >= 0) {
            explicit = categoryOf(words(title.substring(0, separator)));
            if (explicit != Filter.ALL) return explicit;
        }
        return categoryOf(words(key + " " + title));
    }

    private static Filter categoryOf(String words) {
        if (AUDIO.matcher(words).find()) return Filter.AUDIO;
        if (VIDEO.matcher(words).find()) return Filter.VIDEO;
        if (INPUT.matcher(words).find()) return Filter.INPUT;
        return Filter.ALL;
    }

    private static String words(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT).replace('_', ' ').replace('-', ' ');
    }

    CoreOptionView.Page menu(String query, int page, String optionKey, Filter filter) throws IOException {
        Map<String, MenuOption> snapshot = menu;
        if (snapshot.isEmpty()) return new CoreOptionView.Page(List.of(), false);
        JsonObject configured = JsonConfigFile.read(overrideFile);
        if (optionKey != null) {
            MenuOption option = snapshot.get(optionKey);
            return new CoreOptionView.Page(option == null ? List.of()
                    : List.of(menuRow(optionKey, option, configured, true)), false);
        }

        String text = query.strip().toLowerCase(Locale.ROOT);
        long offset = (long) Math.max(0, page) * CoreOptionView.PAGE_SIZE;
        List<CoreOptionView> result = new ArrayList<>();
        var matches = snapshot.entrySet().stream()
                .filter(entry -> filter == Filter.ALL
                        || (filter == Filter.CHANGED ? configured.has(entry.getKey()) : entry.getValue().filter() == filter));
        if (filter == Filter.VIDEO) {
            matches = matches.sorted(Comparator.<Map.Entry<String, MenuOption>, Boolean>comparing(
                    entry -> !CoreRenderApi.OPTION.equals(entry.getKey())).thenComparing(entry -> !entry.getValue().commonVideo()));
        }
        for (var entry : matches.toList()) {
            String key = entry.getKey();
            MenuOption option = entry.getValue();
            if (!key.toLowerCase(Locale.ROOT).contains(text)
                    && !option.description().toLowerCase(Locale.ROOT).contains(text)) continue;
            if (offset > 0) {
                offset--;
                continue;
            }
            if (result.size() == CoreOptionView.PAGE_SIZE) return new CoreOptionView.Page(List.copyOf(result), true);
            result.add(menuRow(key, option, configured, false));
        }
        return new CoreOptionView.Page(List.copyOf(result), false);
    }

    private static CoreOptionView menuRow(String key, MenuOption option, JsonObject configured, boolean details) {
        JsonElement element = configured.get(key);
        String value = element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
                ? element.getAsString() : null;
        CoreOptionView.Choice choice = option.choices().stream().filter(candidate -> candidate.value().equals(value))
                .findFirst().orElse(null);
        Value next = choice == null ? option.fallback() : new Value(choice.value(), choice.label(), Source.RETROCONSOLE);
        String description = option.description();
        if (details && !option.help().isBlank()) description = trim(description + "\n" + option.help());
        return new CoreOptionView(key, description, option.running(), next,
                element != null, details ? option.choices() : List.of());
    }

    boolean save(String key, String value, boolean reset) throws IOException {
        MenuOption option = menu.get(key);
        if (option == null || (!reset && option.choices().stream().noneMatch(choice -> choice.value().equals(value)))) return false;
        JsonObject configured = JsonConfigFile.read(overrideFile);
        if (reset) {
            if (configured.remove(key) == null) return true;
        } else {
            configured.addProperty(key, value);
        }
        JsonConfigFile.write(overrideFile, configured);
        return true;
    }

    private static Value displayValue(Definition option, String value, Source source) {
        String raw = value == null || value.isEmpty() ? trim(option.defaultValue()) : value;
        return new Value(trim(raw), trim(option.label(raw)), source);
    }

    private static String trim(String value) {
        if (value == null) return "";
        return value.length() <= CoreOptionView.MAX_TEXT ? value : value.substring(0, CoreOptionView.MAX_TEXT);
    }
}
