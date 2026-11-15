package fr.citizen.mondes;

import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.progress.ChunkProgressListener;
import net.minecraft.world.level.CustomSpawner;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.ServerLevelData;

import java.util.List;
import java.util.concurrent.Executor;

/**
 * Monde cree a chaud. Il a sa propre graine (le ServerLevel vanilla prend toujours
 * la graine du monde principal) : la graine est passee via un ThreadLocal car elle est
 * lue pendant le constructeur parent (ChunkMap / RandomState / structures).
 */
public class MondeLevel extends ServerLevel {
    private static final ThreadLocal<Long> PENDING_SEED = new ThreadLocal<>();

    private final long mondeSeed;
    private final String nomMonde;

    private MondeLevel(MinecraftServer server, Executor executor, LevelStorageSource.LevelStorageAccess storage,
                       ServerLevelData data, ResourceKey<Level> key, LevelStem stem, ChunkProgressListener listener,
                       boolean debug, long seed, List<CustomSpawner> spawners, String nom) {
        super(server, executor, storage, data, key, stem, listener, debug, BiomeManager.obfuscateSeed(seed), spawners, false, null);
        this.mondeSeed = seed;
        this.nomMonde = nom;
    }

    public static MondeLevel create(MinecraftServer server, Executor executor, LevelStorageSource.LevelStorageAccess storage,
                                    ServerLevelData data, ResourceKey<Level> key, LevelStem stem, ChunkProgressListener listener,
                                    boolean debug, long seed, List<CustomSpawner> spawners, String nom) {
        PENDING_SEED.set(seed);
        try {
            return new MondeLevel(server, executor, storage, data, key, stem, listener, debug, seed, spawners, nom);
        } finally {
            PENDING_SEED.remove();
        }
    }

    @Override
    public long getSeed() {
        Long pending = PENDING_SEED.get();
        if (pending != null) return pending;
        return mondeSeed;
    }

    public String nomMonde() {
        return nomMonde;
    }
}
