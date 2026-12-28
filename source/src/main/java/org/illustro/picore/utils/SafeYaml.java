package org.illustro.picore.utils;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Loading for data files PiCore also writes back. A file that can't be read (one bad indent is enough) loads as empty,
 * and the next save would then wipe it - so a copy is kept beside it first, as {@code <name>.broken-<time>}.
 */
public final class SafeYaml {

    private SafeYaml() { }

    /** Like {@link YamlConfiguration#loadConfiguration(File)}, but an unreadable file is copied aside. */
    public static YamlConfiguration load(File file, Logger log) {
        YamlConfiguration out = new YamlConfiguration();
        if (file == null || !file.isFile()) return out;
        try {
            out.load(file);
            return out;
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            log.log(Level.SEVERE, "Cannot read " + file.getPath() + ": " + ex.getMessage());
            keepBroken(file, log);
            return new YamlConfiguration();
        }
    }

    /** Copies an unreadable data file aside; the same content is only kept once. Returns the copy, or null. */
    public static File keepBroken(File file, Logger log) {
        if (file == null || !file.isFile() || file.length() == 0) return null;
        try {
            String prefix = file.getName() + ".broken-";
            File[] kept = file.getParentFile().listFiles((d, n) -> n.startsWith(prefix));
            if (kept != null) for (File k : kept) {
                if (k.length() == file.length() && Files.mismatch(k.toPath(), file.toPath()) < 0) return k;
            }
            File copy = new File(file.getParentFile(), prefix + new SimpleDateFormat("yyyyMMdd-HHmmss-SSS").format(new Date()));
            Files.copy(file.toPath(), copy.toPath(), StandardCopyOption.REPLACE_EXISTING);
            log.severe("Kept a copy as " + copy.getName() + " - fix it and put it back, because the original will be overwritten.");
            return copy;
        } catch (IOException | RuntimeException ex) {
            log.log(Level.SEVERE, "Could not keep a copy of the unreadable " + file.getPath(), ex);
            return null;
        }
    }
}
