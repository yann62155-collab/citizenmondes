package fr.citizen.mondes;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Lecture / ecriture de la liste des mondes en JSON. */
public final class MondeStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path file;
    private final Map<String, MondeConfig> mondes = new LinkedHashMap<>();

    public MondeStore(Path file) {
        this.file = file;
    }

    public void load() {
        mondes.clear();
        if (!Files.exists(file)) return;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            List<MondeConfig> list = GSON.fromJson(r, new TypeToken<List<MondeConfig>>() {}.getType());
            if (list != null) {
                for (MondeConfig c : list) {
                    if (c != null && c.nom != null) mondes.put(c.nom, c);
                }
            }
        } catch (Exception e) {
            CitizenMondes.LOG.error("[Citizen Mondes] lecture impossible de {}", file, e);
        }
    }

    public void save() {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(new ArrayList<>(mondes.values()), w);
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            CitizenMondes.LOG.error("[Citizen Mondes] ecriture impossible de {}", file, e);
        }
    }

    public MondeConfig get(String nom) {
        return mondes.get(nom);
    }

    public Collection<MondeConfig> all() {
        return mondes.values();
    }

    public void put(MondeConfig c) {
        mondes.put(c.nom, c);
        save();
    }

    public void remove(String nom) {
        mondes.remove(nom);
        save();
    }
}
