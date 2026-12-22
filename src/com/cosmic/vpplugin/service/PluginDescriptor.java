package com.cosmic.vpplugin.service;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Visual Paradigm legge pulsanti e menu solo dal plugin.xml nella cartella del plugin, fuori dal jar. Il jar porta con se' il suo: cosi', per
 * aggiornare il plugin basta sostituire il jar.
 */
public final class PluginDescriptor {

    private PluginDescriptor() { }

    /**
     * Mette nella cartella del plugin il plugin.xml del jar, se quello che c'e' e' diverso.
     *
     * @param mine il plugin.xml del jar; null se manca
     * @return true se il file e' stato sostituito: vale dal prossimo avvio di Visual Paradigm
     */
    public static boolean update(byte[] mine, File pluginDir) throws IOException {
        Path installed = new File(pluginDir, "plugin.xml").toPath();
        if (mine == null || !Files.isRegularFile(installed) || plain(mine).equals(plain(Files.readAllBytes(installed)))) return false;
        Path fresh = new File(pluginDir, "nuovo-plugin.xml").toPath();       // prima intero accanto, poi al suo posto: mai un file a meta'
        try {
            Files.write(fresh, mine);
            Files.move(fresh, installed, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(fresh);
        }
        return true;
    }

    private static String plain(byte[] xml) {
        return new String(xml, StandardCharsets.UTF_8).replaceAll("\\s+", " ").trim();
    }
}
