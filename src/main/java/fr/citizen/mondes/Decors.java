package fr.citizen.mondes;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.SculkShriekerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.neoforge.event.level.ChunkEvent;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * Decors poses sur les nouveaux chunks d'un monde (ex. "sculk" : la surface se couvre de blocs du warden).
 * La pose se fait petit a petit pendant les ticks du serveur.
 */
public final class Decors {
    public static final List<String> DECORS = List.of("aucun", "sculk");
    private static final int FLAGS = 2 | 16;
    private static final int CHUNKS_PAR_TICK = 4;

    private record Travail(ServerLevel level, ChunkPos pos) {}

    private static final Deque<Travail> FILE = new ArrayDeque<>();

    private Decors() {}

    static void onChunkLoad(ChunkEvent.Load e) {
        if (!e.isNewChunk() || !(e.getLevel() instanceof ServerLevel level)) return;
        MondeConfig cfg = MondeManager.config(level);
        if (cfg == null || cfg.decor == null) return;
        synchronized (FILE) {
            FILE.add(new Travail(level, e.getChunk().getPos()));
        }
    }

    static void tick() {
        for (int i = 0; i < CHUNKS_PAR_TICK; i++) {
            Travail t;
            synchronized (FILE) {
                t = FILE.poll();
            }
            if (t == null) return;
            try {
                MondeConfig cfg = MondeManager.config(t.level());
                if (cfg != null && "sculk".equals(cfg.decor) && t.level().hasChunk(t.pos().x, t.pos().z)) {
                    sculk(t.level(), t.pos());
                }
            } catch (Exception ex) {
                CitizenMondes.LOG.warn("[Citizen Mondes] decor impossible sur le chunk {}", t.pos(), ex);
            }
        }
    }

    static void vider() {
        synchronized (FILE) {
            FILE.clear();
        }
    }

    /** Decore aussi les chunks deja charges autour des joueurs et du spawn (quand on active le decor). */
    static int decorerAutour(ServerLevel level, MondeConfig cfg) {
        int n = 0;
        java.util.Set<Long> vus = new java.util.HashSet<>();
        List<BlockPos> centres = new java.util.ArrayList<>();
        for (ServerPlayer p : level.players()) centres.add(p.blockPosition());
        centres.add(BlockPos.containing(cfg.spawnX, cfg.spawnY, cfg.spawnZ));
        for (BlockPos c : centres) {
            int cx = c.getX() >> 4, cz = c.getZ() >> 4;
            for (int dx = -8; dx <= 8; dx++) {
                for (int dz = -8; dz <= 8; dz++) {
                    ChunkPos cp = new ChunkPos(cx + dx, cz + dz);
                    if (!vus.add(cp.toLong()) || !level.hasChunk(cp.x, cp.z)) continue;
                    synchronized (FILE) {
                        FILE.add(new Travail(level, cp));
                    }
                    n++;
                }
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ sculk

    private static boolean intouchable(BlockState st) {
        return st.is(Blocks.RED_MUSHROOM_BLOCK) || st.is(Blocks.BROWN_MUSHROOM_BLOCK) || st.is(Blocks.MUSHROOM_STEM)
                || st.is(BlockTags.LOGS) || st.is(BlockTags.LEAVES) || st.is(Blocks.WATER) || st.is(Blocks.LAVA)
                || st.is(Blocks.BEDROCK) || st.hasBlockEntity();
    }

    private static void sculk(ServerLevel level, ChunkPos cp) {
        RandomSource rnd = RandomSource.create(cp.toLong() * 341873128712L ^ level.getSeed());
        BlockState veine = Blocks.SCULK_VEIN.defaultBlockState().setValue(MultifaceBlock.getFaceProperty(Direction.DOWN), true);
        BlockState hurleur = Blocks.SCULK_SHRIEKER.defaultBlockState().setValue(SculkShriekerBlock.CAN_SUMMON, false);
        for (int x = cp.getMinBlockX(); x <= cp.getMaxBlockX(); x++) {
            for (int z = cp.getMinBlockZ(); z <= cp.getMaxBlockZ(); z++) {
                int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
                if (y <= level.getMinBuildHeight()) continue;
                BlockPos sol = new BlockPos(x, y, z);
                BlockState st = level.getBlockState(sol);
                if (intouchable(st) || !st.isSolidRender(level, sol)) continue;
                BlockPos dessus = sol.above();
                boolean libre = level.getBlockState(dessus).isAir();
                float r = rnd.nextFloat();
                if (r < 0.60f) {
                    level.setBlock(sol, Blocks.SCULK.defaultBlockState(), FLAGS);
                    if (libre) {
                        float r2 = rnd.nextFloat();
                        if (r2 < 0.015f) level.setBlock(dessus, Blocks.SCULK_SENSOR.defaultBlockState(), FLAGS);
                        else if (r2 < 0.019f) level.setBlock(dessus, hurleur, FLAGS);
                        else if (r2 < 0.020f) level.setBlock(sol, Blocks.SCULK_CATALYST.defaultBlockState(), FLAGS);
                    }
                } else if (r < 0.70f && libre) {
                    level.setBlock(dessus, veine, FLAGS);
                }
            }
        }
    }
}
