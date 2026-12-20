package fr.citizen.mondes;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Portails : une zone du monde qui envoie les joueurs dans un autre monde.
 * Selection avec la baguette (clic gauche / clic droit) ou /mondes portail pos1 / pos2.
 */
public final class Portails {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int MAX_VOLUME = 4096;
    private static final long DELAI_MS = 3000;
    private static final List<String> MATIERES = List.of("nether", "end", "invisible");
    private static final String TAG_BAGUETTE = "citizenmondes_baguette";

    static final class Portail {
        String nom;
        /** Monde ou se trouve le portail (cle complete, ex. minecraft:overworld). */
        String monde;
        int minX, minY, minZ, maxX, maxY, maxZ;
        /** Nom du monde d'arrivee (overworld, nether, end ou un monde Citizen). */
        String destination;
        String matiere = "nether";
        boolean arriveeDefinie = false;
        double x, y, z;
        float yaw, pitch;

        AABB zone() {
            return new AABB(minX, minY, minZ, maxX + 1, maxY + 1, maxZ + 1);
        }

        boolean contient(BlockPos p) {
            return p.getX() >= minX && p.getX() <= maxX && p.getY() >= minY && p.getY() <= maxY
                    && p.getZ() >= minZ && p.getZ() <= maxZ;
        }
    }

    private static final List<Portail> PORTAILS = new ArrayList<>();
    private static final Map<UUID, BlockPos[]> SELECTION = new HashMap<>();
    private static final Map<UUID, String> SELECTION_MONDE = new HashMap<>();
    private static final Map<UUID, Long> DERNIER_TP = new HashMap<>();
    private static final Set<UUID> EN_COURS = new HashSet<>();
    private static Path fichier;
    private static int compteur = 0;

    private Portails() {}

    // ------------------------------------------------------------------ sauvegarde

    static void charger(MinecraftServer server) {
        fichier = server.getWorldPath(LevelResource.ROOT).resolve("citizenmondes").resolve("portails.json");
        PORTAILS.clear();
        if (!Files.exists(fichier)) return;
        try (Reader r = Files.newBufferedReader(fichier, StandardCharsets.UTF_8)) {
            List<Portail> l = GSON.fromJson(r, new TypeToken<List<Portail>>() {}.getType());
            if (l != null) for (Portail p : l) if (p != null && p.nom != null && p.monde != null) PORTAILS.add(p);
        } catch (Exception e) {
            CitizenMondes.LOG.error("[Citizen Mondes] portails.json illisible", e);
        }
    }

    static void vider() {
        PORTAILS.clear();
        SELECTION.clear();
        SELECTION_MONDE.clear();
        DERNIER_TP.clear();
        EN_COURS.clear();
        fichier = null;
    }

    private static void sauver() {
        if (fichier == null) return;
        try {
            Files.createDirectories(fichier.getParent());
            try (Writer w = Files.newBufferedWriter(fichier, StandardCharsets.UTF_8)) {
                GSON.toJson(PORTAILS, w);
            }
        } catch (Exception e) {
            CitizenMondes.LOG.error("[Citizen Mondes] ecriture de portails.json impossible", e);
        }
    }

    private static Portail get(String nom) {
        for (Portail p : PORTAILS) if (p.nom.equals(nom)) return p;
        return null;
    }

    private static ServerLevel niveau(MinecraftServer server, Portail p) {
        ResourceLocation rl = ResourceLocation.tryParse(p.monde);
        if (rl == null) return null;
        return server.getLevel(ResourceKey.create(Registries.DIMENSION, rl));
    }

    // ------------------------------------------------------------------ blocs du portail

    private static BlockState bloc(Portail p) {
        return switch (p.matiere) {
            case "end" -> Blocks.END_PORTAL.defaultBlockState();
            case "invisible" -> null;
            default -> Blocks.NETHER_PORTAL.defaultBlockState().setValue(NetherPortalBlock.AXIS,
                    (p.maxX - p.minX) >= (p.maxZ - p.minZ) ? Direction.Axis.X : Direction.Axis.Z);
        };
    }

    /** Pose les blocs de portail dans les cases vides. @return nombre de blocs poses */
    private static int remplir(ServerLevel level, Portail p) {
        BlockState st = bloc(p);
        if (st == null) return 0;
        int n = 0;
        for (BlockPos pos : BlockPos.betweenClosed(p.minX, p.minY, p.minZ, p.maxX, p.maxY, p.maxZ)) {
            if (!level.hasChunkAt(pos)) continue;
            if (level.getBlockState(pos).isAir()) {
                level.setBlock(pos, st, 2 | 16);
                n++;
            }
        }
        return n;
    }

    private static void vider(ServerLevel level, Portail p) {
        BlockState st = bloc(p);
        if (st == null) return;
        for (BlockPos pos : BlockPos.betweenClosed(p.minX, p.minY, p.minZ, p.maxX, p.maxY, p.maxZ)) {
            if (level.getBlockState(pos).is(st.getBlock())) level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2 | 16);
        }
    }

    /** Toutes les 5 secondes : repose les blocs de portail casses (les portails sans cadre d'obsidienne peuvent sauter). */
    static void tick(MinecraftServer server) {
        if (++compteur < 100 || PORTAILS.isEmpty()) return;
        compteur = 0;
        for (Portail p : PORTAILS) {
            ServerLevel level = niveau(server, p);
            if (level != null) remplir(level, p);
        }
        long maintenant = System.currentTimeMillis();
        DERNIER_TP.values().removeIf(t -> maintenant - t > 60_000);
    }

    // ------------------------------------------------------------------ passage dans un portail

    static void onEntityTick(EntityTickEvent.Pre e) {
        if (PORTAILS.isEmpty()) return;
        Entity ent = e.getEntity();
        if (!(ent.level() instanceof ServerLevel level)) return;
        String monde = level.dimension().location().toString();
        AABB box = ent.getBoundingBox();
        for (Portail p : PORTAILS) {
            if (!p.monde.equals(monde)) continue;
            AABB zone = p.zone();
            if (!box.intersects(zone.inflate(2))) continue;
            // Empeche le portail vanilla (nether / end) de se declencher
            ent.setPortalCooldown();
            if (ent instanceof ServerPlayer joueur && box.intersects(zone)) passer(joueur, p);
            return;
        }
    }

    private static void passer(ServerPlayer joueur, Portail p) {
        UUID id = joueur.getUUID();
        long maintenant = System.currentTimeMillis();
        Long dernier = DERNIER_TP.get(id);
        if (EN_COURS.contains(id) || (dernier != null && maintenant - dernier < DELAI_MS)) return;
        DERNIER_TP.put(id, maintenant);
        MinecraftServer server = joueur.server;
        ServerLevel cible = MondeManager.resolve(server, p.destination);
        if (cible == null) {
            joueur.sendSystemMessage(Msg.err("Ce portail mene au monde " + p.destination + ", qui est ferme."));
            return;
        }
        MondeConfig cfg = MondeManager.config(cible);
        if (cfg != null && !cfg.estPublic() && !joueur.hasPermissions(2)) {
            joueur.sendSystemMessage(Msg.err("Le monde " + p.destination + " est reserve aux admins."));
            return;
        }
        EN_COURS.add(id);
        MondeManager.nextTick(() -> {
            try {
                if (joueur.isRemoved()) return;
                if (p.arriveeDefinie) {
                    Teleports.teleport(joueur, cible, p.x, p.y, p.z, p.yaw, p.pitch);
                } else {
                    Teleports.toSpawn(joueur, cible);
                }
                cible.playSound(null, joueur.blockPosition(), SoundEvents.ENDERMAN_TELEPORT, SoundSource.PLAYERS, 0.8f, 1.0f);
                DERNIER_TP.put(id, System.currentTimeMillis());
            } finally {
                EN_COURS.remove(id);
            }
        });
    }

    // ------------------------------------------------------------------ baguette de selection

    private static boolean estBaguette(ItemStack st) {
        if (!st.is(Items.BLAZE_ROD)) return false;
        CustomData cd = st.get(DataComponents.CUSTOM_DATA);
        return cd != null && cd.copyTag().getBoolean(TAG_BAGUETTE);
    }

    private static void choisir(ServerPlayer p, BlockPos pos, int coin) {
        UUID id = p.getUUID();
        String monde = p.level().dimension().location().toString();
        if (!monde.equals(SELECTION_MONDE.get(id))) SELECTION.remove(id);
        SELECTION_MONDE.put(id, monde);
        BlockPos[] sel = SELECTION.computeIfAbsent(id, k -> new BlockPos[2]);
        sel[coin] = pos.immutable();
        String taille = "";
        if (sel[0] != null && sel[1] != null) {
            taille = " (zone " + (Math.abs(sel[0].getX() - sel[1].getX()) + 1) + " x "
                    + (Math.abs(sel[0].getY() - sel[1].getY()) + 1) + " x "
                    + (Math.abs(sel[0].getZ() - sel[1].getZ()) + 1) + ")";
        }
        p.sendSystemMessage(Msg.info("Coin " + (coin + 1) + " : " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + taille));
    }

    static void onLeftClick(PlayerInteractEvent.LeftClickBlock e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || !p.hasPermissions(2) || !estBaguette(e.getItemStack())) return;
        e.setCanceled(true);
        if (e.getAction() == PlayerInteractEvent.LeftClickBlock.Action.START) choisir(p, e.getPos(), 0);
    }

    static void onRightClick(PlayerInteractEvent.RightClickBlock e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || !p.hasPermissions(2) || !estBaguette(e.getItemStack())) return;
        e.setCanceled(true);
        if (e.getHand() == net.minecraft.world.InteractionHand.MAIN_HAND) choisir(p, e.getPos(), 1);
    }

    // ------------------------------------------------------------------ commandes

    private static final SuggestionProvider<CommandSourceStack> NOMS = (c, b) -> {
        List<String> l = new ArrayList<>();
        for (Portail p : PORTAILS) l.add(p.nom);
        return SharedSuggestionProvider.suggest(l, b);
    };

    private static final SuggestionProvider<CommandSourceStack> MONDES = (c, b) -> {
        List<String> l = new ArrayList<>(List.of("overworld", "nether", "end"));
        if (MondeManager.store() != null) for (MondeConfig m : MondeManager.store().all()) l.add(m.nom);
        for (ServerLevel lv : c.getSource().getServer().getAllLevels()) {
            String n = lv.dimension().location().getPath().toLowerCase(Locale.ROOT);
            if (!l.contains(n) && !n.equals("the_nether") && !n.equals("the_end")) l.add(n);
        }
        return SharedSuggestionProvider.suggest(l, b);
    };

    static LiteralArgumentBuilder<CommandSourceStack> commande() {
        return Commands.literal("portail").requires(s -> s.hasPermission(2))
                .executes(Portails::aide)
                .then(Commands.literal("baguette").executes(Portails::baguette))
                .then(Commands.literal("pos1")
                        .executes(c -> pos(c, 0, null))
                        .then(Commands.argument("position", BlockPosArgument.blockPos())
                                .executes(c -> pos(c, 0, BlockPosArgument.getLoadedBlockPos(c, "position")))))
                .then(Commands.literal("pos2")
                        .executes(c -> pos(c, 1, null))
                        .then(Commands.argument("position", BlockPosArgument.blockPos())
                                .executes(c -> pos(c, 1, BlockPosArgument.getLoadedBlockPos(c, "position")))))
                .then(Commands.literal("creer")
                        .then(Commands.argument("nom", StringArgumentType.word())
                                .then(Commands.argument("monde", StringArgumentType.word()).suggests(MONDES)
                                        .executes(c -> creer(c, "nether"))
                                        .then(Commands.argument("matiere", StringArgumentType.word())
                                                .suggests((c, b) -> SharedSuggestionProvider.suggest(MATIERES, b))
                                                .executes(c -> creer(c, StringArgumentType.getString(c, "matiere")))))))
                .then(Commands.literal("cible")
                        .then(Commands.argument("nom", StringArgumentType.word()).suggests(NOMS)
                                .then(Commands.argument("monde", StringArgumentType.word()).suggests(MONDES)
                                        .executes(Portails::cible))))
                .then(Commands.literal("arrivee")
                        .then(Commands.argument("nom", StringArgumentType.word()).suggests(NOMS)
                                .executes(c -> arrivee(c, false))
                                .then(Commands.literal("spawn").executes(c -> arrivee(c, true)))))
                .then(Commands.literal("liste").executes(Portails::liste))
                .then(Commands.literal("tp")
                        .then(Commands.argument("nom", StringArgumentType.word()).suggests(NOMS)
                                .executes(Portails::tp)))
                .then(Commands.literal("supprimer")
                        .then(Commands.argument("nom", StringArgumentType.word()).suggests(NOMS)
                                .executes(Portails::supprimer)));
    }

    private static int aide(CommandContext<CommandSourceStack> c) {
        MutableComponent m = Component.literal("------ Portails ------").withStyle(ChatFormatting.GOLD);
        String[][] l = {
                {"/mondes portail baguette", "baguette : clic gauche = coin 1, clic droit = coin 2"},
                {"/mondes portail pos1 | pos2 [x y z]", "choisir les coins sans baguette (ta position)"},
                {"/mondes portail creer <nom> <monde> [nether|end|invisible]", "creer le portail dans la zone"},
                {"/mondes portail arrivee <nom> [spawn]", "arrivee du portail a ta position (ou au spawn)"},
                {"/mondes portail cible <nom> <monde>", "changer le monde d'arrivee"},
                {"/mondes portail liste | tp <nom> | supprimer <nom>", "gerer les portails"},
        };
        for (String[] x : l) {
            m.append(Component.literal("\n" + x[0]).withStyle(ChatFormatting.YELLOW))
                    .append(Component.literal(" - " + x[1]).withStyle(ChatFormatting.GRAY));
        }
        c.getSource().sendSuccess(() -> m, false);
        return 1;
    }

    private static int baguette(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        ServerPlayer p = c.getSource().getPlayerOrException();
        ItemStack st = new ItemStack(Items.BLAZE_ROD);
        st.set(DataComponents.CUSTOM_NAME, Component.literal("Baguette de portail").withStyle(ChatFormatting.GOLD));
        CompoundTag tag = new CompoundTag();
        tag.putBoolean(TAG_BAGUETTE, true);
        st.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        if (!p.getInventory().add(st)) p.drop(st, false);
        c.getSource().sendSuccess(() -> Msg.ok("Baguette donnee : clic gauche = coin 1, clic droit = coin 2."), false);
        return 1;
    }

    private static int pos(CommandContext<CommandSourceStack> c, int coin, BlockPos donne) throws CommandSyntaxException {
        ServerPlayer p = c.getSource().getPlayerOrException();
        choisir(p, donne != null ? donne : p.blockPosition(), coin);
        return 1;
    }

    private static int creer(CommandContext<CommandSourceStack> c, String matiere) throws CommandSyntaxException {
        CommandSourceStack s = c.getSource();
        ServerPlayer p = s.getPlayerOrException();
        String nom = StringArgumentType.getString(c, "nom").toLowerCase(Locale.ROOT);
        String dest = StringArgumentType.getString(c, "monde").toLowerCase(Locale.ROOT);
        matiere = matiere.toLowerCase(Locale.ROOT);
        if (!SchemCommands.NOM.matcher(nom).matches()) {
            s.sendFailure(Msg.err("Nom invalide : lettres minuscules, chiffres, _ ou -."));
            return 0;
        }
        if (get(nom) != null) {
            s.sendFailure(Msg.err("Un portail " + nom + " existe deja."));
            return 0;
        }
        if (!MATIERES.contains(matiere)) {
            s.sendFailure(Msg.err("Matiere : nether, end ou invisible."));
            return 0;
        }
        if (MondeManager.resolve(s.getServer(), dest) == null
                && (MondeManager.store() == null || MondeManager.store().get(dest) == null)) {
            s.sendFailure(Msg.err("Monde inconnu : " + dest + ". Voir /mondes liste"));
            return 0;
        }
        BlockPos[] sel = SELECTION.get(p.getUUID());
        String monde = p.level().dimension().location().toString();
        if (sel == null || sel[0] == null || sel[1] == null || !monde.equals(SELECTION_MONDE.get(p.getUUID()))) {
            s.sendFailure(Msg.err("Choisis d'abord les 2 coins dans ce monde : /mondes portail baguette (ou pos1 / pos2)."));
            return 0;
        }
        Portail po = new Portail();
        po.nom = nom;
        po.monde = monde;
        po.destination = dest;
        po.matiere = matiere;
        po.minX = Math.min(sel[0].getX(), sel[1].getX());
        po.minY = Math.min(sel[0].getY(), sel[1].getY());
        po.minZ = Math.min(sel[0].getZ(), sel[1].getZ());
        po.maxX = Math.max(sel[0].getX(), sel[1].getX());
        po.maxY = Math.max(sel[0].getY(), sel[1].getY());
        po.maxZ = Math.max(sel[0].getZ(), sel[1].getZ());
        long vol = (long) (po.maxX - po.minX + 1) * (po.maxY - po.minY + 1) * (po.maxZ - po.minZ + 1);
        if (vol > MAX_VOLUME) {
            s.sendFailure(Msg.err("Zone trop grande (" + vol + " blocs, " + MAX_VOLUME + " max)."));
            return 0;
        }
        for (Portail autre : PORTAILS) {
            if (autre.monde.equals(monde) && autre.zone().intersects(po.zone())) {
                s.sendFailure(Msg.err("Cette zone touche deja le portail " + autre.nom + "."));
                return 0;
            }
        }
        if (po.zone().contains(p.position())) {
            // evite d'etre envoye des la creation
            DERNIER_TP.put(p.getUUID(), System.currentTimeMillis() + 5000);
        }
        PORTAILS.add(po);
        sauver();
        int poses = remplir(p.serverLevel(), po);
        SELECTION.remove(p.getUUID());
        s.sendSuccess(() -> Msg.ok("Portail " + nom + " cree vers " + dest
                + ("invisible".equals(po.matiere) ? " (zone invisible)." : " (" + poses + " blocs de portail poses).")), true);
        s.sendSuccess(() -> Msg.info("Arrivee : spawn du monde " + dest + ". Pour une arrivee precise : va sur place et tape /mondes portail arrivee " + nom), false);
        return 1;
    }

    private static int cible(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        Portail p = get(StringArgumentType.getString(c, "nom"));
        String dest = StringArgumentType.getString(c, "monde").toLowerCase(Locale.ROOT);
        if (p == null) {
            s.sendFailure(Msg.err("Portail inconnu."));
            return 0;
        }
        if (MondeManager.resolve(s.getServer(), dest) == null
                && (MondeManager.store() == null || MondeManager.store().get(dest) == null)) {
            s.sendFailure(Msg.err("Monde inconnu : " + dest));
            return 0;
        }
        p.destination = dest;
        p.arriveeDefinie = false;
        sauver();
        s.sendSuccess(() -> Msg.ok("Le portail " + p.nom + " mene maintenant au monde " + dest + " (arrivee au spawn)."), true);
        return 1;
    }

    private static int arrivee(CommandContext<CommandSourceStack> c, boolean spawn) throws CommandSyntaxException {
        CommandSourceStack s = c.getSource();
        Portail p = get(StringArgumentType.getString(c, "nom"));
        if (p == null) {
            s.sendFailure(Msg.err("Portail inconnu."));
            return 0;
        }
        if (spawn) {
            p.arriveeDefinie = false;
            sauver();
            s.sendSuccess(() -> Msg.ok("Arrivee du portail " + p.nom + " : spawn du monde " + p.destination + "."), true);
            return 1;
        }
        ServerPlayer j = s.getPlayerOrException();
        String ici = MondeManager.nomDe(j.serverLevel());
        ServerLevel cible = MondeManager.resolve(s.getServer(), p.destination);
        if (cible == null || cible != j.serverLevel()) {
            s.sendFailure(Msg.err("Tu dois etre dans le monde " + p.destination + " (tu es dans " + ici + ")."));
            return 0;
        }
        p.arriveeDefinie = true;
        p.x = j.getX();
        p.y = j.getY();
        p.z = j.getZ();
        p.yaw = j.getYRot();
        p.pitch = j.getXRot();
        sauver();
        s.sendSuccess(() -> Msg.ok("Arrivee du portail " + p.nom + " placee ici."), true);
        return 1;
    }

    private static int liste(CommandContext<CommandSourceStack> c) {
        MutableComponent m = Component.literal("------ Portails ------").withStyle(ChatFormatting.GOLD);
        if (PORTAILS.isEmpty()) m.append(Component.literal("\nAucun portail. Voir /mondes portail").withStyle(ChatFormatting.GRAY));
        for (Portail p : PORTAILS) {
            m.append(Component.literal("\n"))
                    .append(Msg.bouton("[Aller] ", "/mondes portail tp " + p.nom, "Se teleporter au portail", ChatFormatting.GREEN))
                    .append(Component.literal(p.nom).withStyle(ChatFormatting.GOLD))
                    .append(Component.literal(" -> " + p.destination + " (" + p.matiere + ", dans "
                            + p.monde.replace("minecraft:", "").replace(CitizenMondes.MODID + ":", "")
                            + " en " + p.minX + " " + p.minY + " " + p.minZ + ")").withStyle(ChatFormatting.GRAY));
        }
        c.getSource().sendSuccess(() -> m, false);
        return PORTAILS.size();
    }

    private static int tp(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        CommandSourceStack s = c.getSource();
        ServerPlayer j = s.getPlayerOrException();
        Portail p = get(StringArgumentType.getString(c, "nom"));
        if (p == null) {
            s.sendFailure(Msg.err("Portail inconnu."));
            return 0;
        }
        ServerLevel level = niveau(s.getServer(), p);
        if (level == null) {
            s.sendFailure(Msg.err("Le monde de ce portail est ferme."));
            return 0;
        }
        // devant le portail, sur le cote le plus long
        boolean axeX = (p.maxX - p.minX) >= (p.maxZ - p.minZ);
        int x = axeX ? (p.minX + p.maxX) / 2 : p.maxX + 2;
        int z = axeX ? p.maxZ + 2 : (p.minZ + p.maxZ) / 2;
        DERNIER_TP.put(j.getUUID(), System.currentTimeMillis());
        Teleports.teleport(j, level, x + 0.5, p.minY, z + 0.5, j.getYRot(), j.getXRot());
        return 1;
    }

    private static int supprimer(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        Portail p = get(StringArgumentType.getString(c, "nom"));
        if (p == null) {
            s.sendFailure(Msg.err("Portail inconnu."));
            return 0;
        }
        PORTAILS.remove(p);
        sauver();
        ServerLevel level = niveau(s.getServer(), p);
        if (level != null) vider(level, p);
        s.sendSuccess(() -> Msg.ok("Portail " + p.nom + " supprime."), true);
        return 1;
    }

    /** Utilise par la suppression d'un monde : retire les portails qui s'y trouvent. */
    static void mondeSupprime(String nom) {
        String cle = CitizenMondes.MODID + ":" + nom;
        if (PORTAILS.removeIf(p -> p.monde.equals(cle))) sauver();
    }

    static boolean dansUnPortail(Level level, BlockPos pos) {
        String monde = level.dimension().location().toString();
        for (Portail p : PORTAILS) if (p.monde.equals(monde) && p.contient(pos)) return true;
        return false;
    }
}
