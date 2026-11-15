package fr.citizen.mondes;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Teleportations et recherche d'un endroit sur. */
public final class Teleports {
    private static final Set<UUID> BYPASS = new HashSet<>();

    private Teleports() {}

    public static boolean isBypassing(UUID id) {
        return BYPASS.contains(id);
    }

    /** Teleporte en contournant les restrictions d'acces / portails du mod. */
    public static void teleport(ServerPlayer p, ServerLevel level, double x, double y, double z, float yaw, float pitch) {
        BYPASS.add(p.getUUID());
        try {
            p.teleportTo(level, x, y, z, yaw, pitch);
        } finally {
            BYPASS.remove(p.getUUID());
        }
    }

    /** Teleporte au spawn du monde (spawn defini, sinon un endroit sur). */
    public static void toSpawn(ServerPlayer p, ServerLevel level) {
        MondeConfig cfg = MondeManager.config(level);
        if (cfg != null && cfg.spawnDefini) {
            teleport(p, level, cfg.spawnX, cfg.spawnY, cfg.spawnZ, cfg.spawnYaw, cfg.spawnPitch);
            return;
        }
        BlockPos base;
        if (level.dimension() == Level.OVERWORLD) {
            base = level.getSharedSpawnPos();
        } else if (level.dimension() == Level.END) {
            base = ServerLevel.END_SPAWN_POINT;
        } else {
            base = BlockPos.ZERO;
        }
        BlockPos safe = safe(level, base.getX(), base.getZ());
        teleport(p, level, safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5, p.getYRot(), 0f);
    }

    /** Cherche une position ou se tenir en (x, z). Pose une petite plateforme si rien n'est trouve. */
    public static BlockPos safe(ServerLevel level, int x, int z) {
        level.getChunk(x >> 4, z >> 4);
        int min = level.getMinBuildHeight();
        if (!level.dimensionType().hasCeiling()) {
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            if (y > min + 1) {
                BlockState below = level.getBlockState(new BlockPos(x, y - 1, z));
                if (below.getFluidState().isEmpty()) return new BlockPos(x, y, z);
            }
        } else {
            int top = Math.min(level.getLogicalHeight() - 3, level.getMaxBuildHeight() - 3);
            for (int y = top; y > min + 1; y--) {
                if (standable(level, new BlockPos(x, y, z))) return new BlockPos(x, y, z);
            }
        }
        // Rien de sur (monde vide, lave, ocean...) : plateforme de pierre
        int py = Math.max(min + 2, Math.min(64, level.getMaxBuildHeight() - 3));
        if (level.dimensionType().hasCeiling()) py = Math.min(py, level.getLogicalHeight() - 4);
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                level.setBlockAndUpdate(new BlockPos(x + dx, py - 1, z + dz), Blocks.STONE.defaultBlockState());
                level.setBlockAndUpdate(new BlockPos(x + dx, py, z + dz), Blocks.AIR.defaultBlockState());
                level.setBlockAndUpdate(new BlockPos(x + dx, py + 1, z + dz), Blocks.AIR.defaultBlockState());
            }
        }
        return new BlockPos(x, py, z);
    }

    private static boolean standable(ServerLevel level, BlockPos pos) {
        BlockState below = level.getBlockState(pos.below());
        BlockState feet = level.getBlockState(pos);
        BlockState head = level.getBlockState(pos.above());
        return below.blocksMotion() && below.getFluidState().isEmpty()
                && feet.isAir() && head.isAir();
    }
}
