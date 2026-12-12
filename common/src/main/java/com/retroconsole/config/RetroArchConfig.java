package com.retroconsole.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Reads the flat key/value files written by RetroArch for core options and input remaps. */
public record RetroArchConfig(Path file, Map<String, String> values) {
    private static final Logger LOGGER = LoggerFactory.getLogger("RetroArchConfig");
    private static final Pattern ENTRY = Pattern.compile(
            "^\\s*([^\\s=#\"]+)\\s*=\\s*(?:\"([^\"]*)\"|([^\\s#\"]+))\\s*(?:#.*)?$");

    public static RetroArchConfig firstAvailable(Path... candidates) {
        for (Path candidate : candidates) {
            if (candidate == null) continue;
            try (var reader = Files.newBufferedReader(candidate)) {
                Map<String, String> entries = new LinkedHashMap<>();
                String line;
                int lineNumber = 0;
                while ((line = reader.readLine()) != null) {
                    if (++lineNumber == 1 && line.startsWith("\uFEFF")) line = line.substring(1);
                    String trimmed = line.stripLeading();
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                    var match = ENTRY.matcher(line);
                    if (match.matches()) {
                        entries.putIfAbsent(match.group(1), match.group(2) != null ? match.group(2) : match.group(3));
                    } else {
                        LOGGER.warn("Ignoring malformed RetroArch setting in {} at line {}", candidate, lineNumber);
                    }
                }
                return new RetroArchConfig(candidate, Map.copyOf(entries));
            } catch (NoSuchFileException ignored) {
                // Try the less specific file.
            } catch (IOException e) {
                LOGGER.warn("Could not read RetroArch settings from {}: {}", candidate, e.getMessage());
            }
        }
        return new RetroArchConfig(null, Map.of());
    }
}
