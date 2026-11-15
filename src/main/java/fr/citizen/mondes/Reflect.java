package fr.citizen.mondes;

import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.progress.ChunkProgressListener;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelStorageSource;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * Acces aux champs internes de MinecraftServer necessaires pour ajouter un monde a chaud.
 * NeoForge 1.21.1 tourne avec les noms Mojang en production : on cherche par nom, puis par type.
 */
final class Reflect {
    private Reflect() {}

    private static Field find(Class<?> owner, String name, Class<?> type) {
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (type.isAssignableFrom(f.getType()) && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    return f;
                }
            }
        }
        throw new IllegalStateException("Champ introuvable : " + owner.getSimpleName() + "." + name);
    }

    @SuppressWarnings("unchecked")
    static Map<ResourceKey<Level>, ServerLevel> levels(MinecraftServer server) {
        try {
            Field f;
            try {
                f = MinecraftServer.class.getDeclaredField("levels");
                f.setAccessible(true);
            } catch (NoSuchFieldException e) {
                f = null;
                for (Field cand : MinecraftServer.class.getDeclaredFields()) {
                    if (Map.class.isAssignableFrom(cand.getType())) {
                        cand.setAccessible(true);
                        Object v = cand.get(server);
                        if (v instanceof Map<?, ?> m && m.containsKey(Level.OVERWORLD)) {
                            f = cand;
                            break;
                        }
                    }
                }
                if (f == null) throw new IllegalStateException("Map des mondes introuvable");
            }
            return (Map<ResourceKey<Level>, ServerLevel>) f.get(server);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    static Executor executor(MinecraftServer server) {
        try {
            return (Executor) find(MinecraftServer.class, "executor", Executor.class).get(server);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    static LevelStorageSource.LevelStorageAccess storage(MinecraftServer server) {
        try {
            return (LevelStorageSource.LevelStorageAccess)
                    find(MinecraftServer.class, "storageSource", LevelStorageSource.LevelStorageAccess.class).get(server);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Previent NeoForge que la liste des mondes a change (sinon le nouveau monde ne tick pas). */
    static void markWorldsDirty(MinecraftServer server) {
        try {
            Method m = MinecraftServer.class.getMethod("markWorldsDirty");
            m.invoke(server);
        } catch (Exception e) {
            CitizenMondes.LOG.warn("[Citizen Mondes] markWorldsDirty indisponible", e);
        }
    }

    /** Un End cree a chaud ne doit pas partager le combat du dragon du vrai End. */
    static void clearDragonFight(ServerLevel level) {
        try {
            Field f = ServerLevel.class.getDeclaredField("dragonFight");
            f.setAccessible(true);
            f.set(level, null);
        } catch (Exception e) {
            CitizenMondes.LOG.warn("[Citizen Mondes] impossible de retirer le dragon du monde {}", level.dimension().location(), e);
        }
    }

    /** Listener de progression de chunks qui ne fait rien. */
    static ChunkProgressListener noProgress() {
        return (ChunkProgressListener) Proxy.newProxyInstance(
                ChunkProgressListener.class.getClassLoader(),
                new Class<?>[]{ChunkProgressListener.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        case "toString":
                            return "CitizenMondesNoProgress";
                        default:
                            return null;
                    }
                });
    }
}
