package fr.citizen.mondes;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Clearable;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Pose des schematics petit a petit (quelques millisecondes par tick) pour ne pas faire laguer le serveur,
 * et garde de quoi annuler le dernier collage de chaque admin.
 */
public final class Chantiers {
    private static final long BUDGET_NS = 25_000_000L;
    private static final int MAX_ANNULATION = 6_000_000;
    private static final int FLAGS = 2 | 16; // envoyer aux clients, sans mise a jour des voisins

    private static final Deque<Travail> FILE = new ArrayDeque<>();
    private static final Map<UUID, List<Ancien>> ANNULER = new HashMap<>();
    private static Travail courant;

    private Chantiers() {}

    private record Ancien(ServerLevel level, long pos, BlockState etat, CompoundTag be) {}

    private interface Travail {
        /** @return true quand c'est termine */
        boolean avancer(long finNs);

        void terminer();

        Consumer<Component> messages();

        int pourcent();
    }

    public static int enAttente() {
        return FILE.size() + (courant != null ? 1 : 0);
    }

    public static boolean peutAnnuler(UUID id) {
        return ANNULER.containsKey(id);
    }

    static void tick() {
        long fin = System.nanoTime() + BUDGET_NS;
        while (System.nanoTime() < fin) {
            if (courant == null) {
                courant = FILE.poll();
                if (courant == null) return;
            }
            boolean fini;
            try {
                fini = courant.avancer(fin);
            } catch (Exception e) {
                CitizenMondes.LOG.error("[Citizen Mondes] erreur pendant le collage", e);
                courant.messages().accept(Msg.err("Erreur pendant le collage : " + e.getMessage()));
                fini = true;
            }
            if (fini) {
                Travail t = courant;
                courant = null;
                t.terminer();
            }
        }
    }

    static void vider() {
        FILE.clear();
        ANNULER.clear();
        courant = null;
    }

    // ------------------------------------------------------------------ collage

    /** Rotation des positions autour de l'origine (meme convention que les structures vanilla). */
    private static BlockPos tourner(int x, int y, int z, Rotation r) {
        return switch (r) {
            case CLOCKWISE_90 -> new BlockPos(-z, y, x);
            case CLOCKWISE_180 -> new BlockPos(-x, y, -z);
            case COUNTERCLOCKWISE_90 -> new BlockPos(z, y, -x);
            default -> new BlockPos(x, y, z);
        };
    }

    public static void coller(ServerLevel level, Schematique s, BlockPos origine, Rotation rot, boolean air,
                              UUID auteur, Consumer<Component> messages, Runnable apres) {
        boolean garder = auteur != null && s.volume() <= MAX_ANNULATION;
        List<Ancien> anciens = garder ? new ArrayList<>() : null;
        if (auteur != null && !garder) messages.accept(Msg.info("Construction tres grande : ce collage ne pourra pas etre annule."));
        FILE.add(new Travail() {
            int i = 0;
            int poses = 0;
            long dernierMsg = System.currentTimeMillis();

            @Override
            public boolean avancer(long finNs) {
                int w = s.largeur, l = s.longueur, couche = w * l;
                while (i < s.blocs.length) {
                    if ((i & 255) == 0 && System.nanoTime() > finNs) break;
                    int idx = i++;
                    int p = s.blocs[idx];
                    if (p < 0) continue;
                    BlockState st = s.palette[p];
                    if (!air && st.isAir()) continue;
                    int y = idx / couche, rest = idx % couche, z = rest / w, x = rest % w;
                    BlockPos pos = origine.offset(tourner(x, y, z, rot));
                    if (level.isOutsideBuildHeight(pos)) continue;
                    st = st.rotate(rot);
                    BlockState avant = level.getBlockState(pos);
                    BlockEntity vieux = level.getBlockEntity(pos);
                    CompoundTag tag = s.entites.get(idx);
                    if (avant == st && vieux == null && tag == null) continue;
                    if (anciens != null) {
                        anciens.add(new Ancien(level, pos.asLong(), avant,
                                vieux != null ? vieux.saveWithFullMetadata(level.registryAccess()) : null));
                    }
                    Clearable.tryClear(vieux);
                    level.setBlock(pos, st, FLAGS);
                    if (tag != null) charger(level, pos, st, tag);
                    poses++;
                }
                if (System.currentTimeMillis() - dernierMsg > 5000 && i < s.blocs.length) {
                    dernierMsg = System.currentTimeMillis();
                    messages.accept(Msg.info("Collage : " + pourcent() + " %"));
                }
                return i >= s.blocs.length;
            }

            @Override
            public void terminer() {
                if (anciens != null) ANNULER.put(auteur, anciens);
                messages.accept(Msg.ok("Collage termine : " + poses + " blocs poses."
                        + (anciens != null ? " (/mondes schem annuler pour revenir en arriere)" : "")));
                if (apres != null) apres.run();
            }

            @Override
            public Consumer<Component> messages() {
                return messages;
            }

            @Override
            public int pourcent() {
                return (int) (100L * i / Math.max(1, s.blocs.length));
            }
        });
        if (enAttente() > 1) messages.accept(Msg.info("Collage mis en file d'attente (" + (enAttente() - 1) + " avant)."));
    }

    public static boolean annuler(UUID auteur, Consumer<Component> messages) {
        List<Ancien> anciens = ANNULER.remove(auteur);
        if (anciens == null) return false;
        FILE.add(new Travail() {
            int i = anciens.size() - 1;

            @Override
            public boolean avancer(long finNs) {
                while (i >= 0) {
                    if ((i & 255) == 0 && System.nanoTime() > finNs) break;
                    Ancien a = anciens.get(i--);
                    BlockPos pos = BlockPos.of(a.pos());
                    Clearable.tryClear(a.level().getBlockEntity(pos));
                    a.level().setBlock(pos, a.etat(), FLAGS);
                    if (a.be() != null) charger(a.level(), pos, a.etat(), a.be());
                }
                return i < 0;
            }

            @Override
            public void terminer() {
                messages.accept(Msg.ok("Collage annule (" + anciens.size() + " blocs remis)."));
            }

            @Override
            public Consumer<Component> messages() {
                return messages;
            }

            @Override
            public int pourcent() {
                return (int) (100L * (anciens.size() - 1 - i) / Math.max(1, anciens.size()));
            }
        });
        return true;
    }

    private static void charger(ServerLevel level, BlockPos pos, BlockState st, CompoundTag tag) {
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null) return;
        CompoundTag t = tag.copy();
        t.putInt("x", pos.getX());
        t.putInt("y", pos.getY());
        t.putInt("z", pos.getZ());
        try {
            be.loadWithComponents(t, level.registryAccess());
            be.setChanged();
            level.sendBlockUpdated(pos, st, st, 3);
        } catch (Exception e) {
            CitizenMondes.LOG.warn("[Citizen Mondes] donnees de bloc ignorees en {}", pos);
        }
    }
}
