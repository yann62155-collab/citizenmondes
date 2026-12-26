package fr.citizen.mondes;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.storage.DerivedLevelData;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.WorldData;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.LevelEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Creation, chargement, dechargement, suppression et import des mondes. */
public final class MondeManager {
    private static final Pattern NOM = Pattern.compile("[a-z0-9_\\-]{1,32}");
    private static final List<String> RESERVES = List.of("overworld", "monde", "nether", "end", "the_nether", "the_end");

    private static MondeStore store;
    private static final Deque<Runnable> NEXT_TICK = new ArrayDeque<>();

    private MondeManager() {}

    // ---------------------------------------------------------------- utilitaires

    public static boolean nomValide(String nom) {
        return NOM.matcher(nom).matches() && !RESERVES.contains(nom);
    }

    public static ResourceKey<Level> key(String nom) {
        return ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath(CitizenMondes.MODID, nom));
    }

    public static MondeStore store() {
        return store;
    }

    public static MondeConfig config(ServerLevel level) {
        if (store == null) return null;
        ResourceKey<Level> k = level.dimension();
        if (!CitizenMondes.MODID.equals(k.location().getNamespace())) return null;
        return store.get(k.location().getPath());
    }

    public static MondeConfig config(ResourceKey<Level> k) {
        if (store == null || !CitizenMondes.MODID.equals(k.location().getNamespace())) return null;
        return store.get(k.location().getPath());
    }

    /** Resout un nom tape par un joueur vers un monde charge (vanilla compris). */
    public static ServerLevel resolve(MinecraftServer server, String nom) {
        switch (nom) {
            case "overworld", "monde" -> { return server.overworld(); }
            case "nether", "the_nether" -> { return server.getLevel(Level.NETHER); }
            case "end", "the_end" -> { return server.getLevel(Level.END); }
            default -> {
                ServerLevel l = server.getLevel(key(nom));
                if (l != null) return l;
                // dimensions d'autres mods : par leur nom (sans majuscules) ou leur id complet
                for (ServerLevel lv : server.getAllLevels()) {
                    ResourceLocation loc = lv.dimension().location();
                    if (loc.getPath().equalsIgnoreCase(nom) || loc.toString().equalsIgnoreCase(nom)) return lv;
                }
                return null;
            }
        }
    }

    public static String nomDe(ServerLevel level) {
        ResourceKey<Level> k = level.dimension();
        if (k == Level.OVERWORLD) return "overworld";
        if (k == Level.NETHER) return "nether";
        if (k == Level.END) return "end";
        if (CitizenMondes.MODID.equals(k.location().getNamespace())) return k.location().getPath();
        return k.location().toString();
    }

    public static Path dossier(MinecraftServer server, String nom) {
        return DimensionType.getStorageFolder(key(nom), server.getWorldPath(LevelResource.ROOT));
    }

    /** Execute une action a la fin du tick serveur (hors de la boucle des mondes). */
    public static void nextTick(Runnable r) {
        synchronized (NEXT_TICK) {
            NEXT_TICK.add(r);
        }
    }

    static void runPending() {
        List<Runnable> todo;
        synchronized (NEXT_TICK) {
            if (NEXT_TICK.isEmpty()) return;
            todo = new ArrayList<>(NEXT_TICK);
            NEXT_TICK.clear();
        }
        for (Runnable r : todo) {
            try {
                r.run();
            } catch (Exception e) {
                CitizenMondes.LOG.error("[Citizen Mondes] erreur", e);
            }
        }
    }

    // ---------------------------------------------------------------- cycle serveur

    static void onServerStarted(MinecraftServer server) {
        store = new MondeStore(server.getWorldPath(LevelResource.ROOT).resolve("citizenmondes").resolve("mondes.json"));
        store.load();
        for (MondeConfig cfg : new ArrayList<>(store.all())) {
            if (!cfg.chargementAuto) continue;
            try {
                load(server, cfg);
                CitizenMondes.LOG.info("[Citizen Mondes] monde '{}' ({}) charge", cfg.nom, cfg.type);
            } catch (Exception e) {
                CitizenMondes.LOG.error("[Citizen Mondes] impossible de charger le monde '{}'", cfg.nom, e);
            }
        }
    }

    static void onServerStopped() {
        store = null;
        synchronized (NEXT_TICK) {
            NEXT_TICK.clear();
        }
    }

    // ---------------------------------------------------------------- operations

    public static MondeConfig create(MinecraftServer server, String nom, String type, long graine) throws Exception {
        MondeConfig cfg = new MondeConfig();
        cfg.nom = nom;
        cfg.type = type;
        cfg.graine = graine;
        if ("vide".equals(type)) {
            cfg.monstres = false;
            cfg.animaux = false;
        }
        store.put(cfg);
        try {
            ServerLevel level = load(server, cfg);
            // Calcule et memorise un spawn sur des la creation
            BlockPos base = "end".equals(type) ? ServerLevel.END_SPAWN_POINT : BlockPos.ZERO;
            BlockPos safe = Teleports.safe(level, base.getX(), base.getZ());
            cfg.spawnDefini = true;
            cfg.spawnX = safe.getX() + 0.5;
            cfg.spawnY = safe.getY();
            cfg.spawnZ = safe.getZ() + 0.5;
            store.save();
        } catch (Exception e) {
            store.remove(nom);
            throw e;
        }
        return cfg;
    }

    public static ServerLevel load(MinecraftServer server, MondeConfig cfg) {
        ResourceKey<Level> key = key(cfg.nom);
        ServerLevel existing = server.getLevel(key);
        if (existing != null) return existing;

        LevelStem stem = Generators.stem(server, cfg.type);
        WorldData worldData = server.getWorldData();
        DerivedLevelData data = new DerivedLevelData(worldData, worldData.overworldData());

        MondeLevel level = MondeLevel.create(server, Reflect.executor(server), Reflect.storage(server), data, key, stem,
                Reflect.noProgress(), worldData.isDebugWorld(), cfg.graine, Generators.spawners(cfg.type), cfg.nom);
        if ("end".equals(cfg.type)) Reflect.clearDragonFight(level);

        Reflect.levels(server).put(key, level);
        Reflect.markWorldsDirty(server);
        NeoForge.EVENT_BUS.post(new LevelEvent.Load(level));
        return level;
    }

    /** Vide le monde de ses joueurs, le sauvegarde et le retire du serveur. A appeler hors du tick des mondes. */
    public static void unload(MinecraftServer server, ServerLevel level) throws IOException {
        ServerLevel overworld = server.overworld();
        BlockPos sp = overworld.getSharedSpawnPos();
        for (ServerPlayer p : new ArrayList<>(level.players())) {
            p.sendSystemMessage(Msg.info("Le monde " + nomDe(level) + " ferme : retour au monde principal."));
            Teleports.teleport(p, overworld, sp.getX() + 0.5, sp.getY(), sp.getZ() + 0.5, p.getYRot(), p.getXRot());
        }
        level.save(null, true, false);
        Reflect.levels(server).remove(level.dimension());
        Reflect.markWorldsDirty(server);
        NeoForge.EVENT_BUS.post(new LevelEvent.Unload(level));
        level.close();
    }

    public static void deleteFolder(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    /**
     * Copie un dossier de monde (contenant region/) depuis le dossier du serveur vers le nouveau monde.
     * La copie se fait hors du thread serveur, puis le monde est charge sur le thread serveur.
     */
    public static void importer(MinecraftServer server, String nom, String type, Path source, Consumer<String> retour) {
        importer(server, nom, type, source, false, retour);
    }

    /** deplacer = true : les dossiers sont deplaces au lieu d'etre copies (gros mondes, meme disque). */
    public static void importer(MinecraftServer server, String nom, String type, Path source, boolean deplacer, Consumer<String> retour) {
        Path cible = dossier(server, nom);
        Thread t = new Thread(() -> {
            try {
                Files.createDirectories(cible);
                for (String sous : List.of("region", "entities", "poi", "data")) {
                    Path src = source.resolve(sous);
                    if (!Files.isDirectory(src)) continue;
                    if (deplacer && !Files.exists(cible.resolve(sous))) {
                        try {
                            Files.move(src, cible.resolve(sous));
                            continue;
                        } catch (IOException e) {
                            CitizenMondes.LOG.info("[Citizen Mondes] deplacement impossible, copie de {}", src);
                        }
                    }
                    copyTree(src, cible.resolve(sous));
                }
                server.execute(() -> {
                    try {
                        MondeConfig cfg = new MondeConfig();
                        cfg.nom = nom;
                        cfg.type = type;
                        cfg.graine = System.nanoTime();
                        if ("vide".equals(type)) {
                            cfg.monstres = false;
                            cfg.animaux = false;
                        }
                        store.put(cfg);
                        load(server, cfg);
                        retour.accept(null);
                    } catch (Exception e) {
                        store.remove(nom);
                        CitizenMondes.LOG.error("[Citizen Mondes] import de '{}' echoue", nom, e);
                        retour.accept(e.getMessage());
                    }
                });
            } catch (Exception e) {
                CitizenMondes.LOG.error("[Citizen Mondes] copie de '{}' echouee", source, e);
                server.execute(() -> retour.accept("copie impossible : " + e.getMessage()));
            }
        }, "CitizenMondes-import");
        t.setDaemon(true);
        t.start();
    }

    private static void copyTree(Path src, Path dst) throws IOException {
        try (Stream<Path> walk = Files.walk(src)) {
            for (Path p : walk.toList()) {
                Path d = dst.resolve(src.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(d);
                } else {
                    Files.createDirectories(d.getParent());
                    Files.copy(p, d, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }
}
