package fr.citizen.mondes;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** /mondes lien ... et /mondes schem ... : import de maps et de schematics par lien. */
final class SchemCommands {
    private static final Pattern NOM = Pattern.compile("[a-z0-9_\\-]{1,40}");
    private static final List<String> EXT = List.of(".schem", ".schematic", ".litematic", ".nbt");

    private SchemCommands() {}

    // ------------------------------------------------------------------ dossiers

    static Path racine(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("citizenmondes");
    }

    static Path bibliotheque(MinecraftServer server) {
        return racine(server).resolve("schematics");
    }

    static Path temp(MinecraftServer server) {
        return racine(server).resolve("tmp");
    }

    static List<String> noms(MinecraftServer server) {
        List<String> l = new ArrayList<>();
        Path dir = bibliotheque(server);
        if (!Files.isDirectory(dir)) return l;
        try (Stream<Path> s = Files.list(dir)) {
            s.filter(Files::isRegularFile).forEach(p -> {
                String n = p.getFileName().toString();
                String bas = n.toLowerCase(Locale.ROOT);
                for (String e : EXT) {
                    if (bas.endsWith(e)) {
                        l.add(n.substring(0, n.length() - e.length()));
                        break;
                    }
                }
            });
        } catch (Exception ignored) {
        }
        l.sort(String::compareTo);
        return l;
    }

    static Path fichier(MinecraftServer server, String nom) {
        for (String e : EXT) {
            Path p = bibliotheque(server).resolve(nom + e);
            if (Files.isRegularFile(p)) return p;
        }
        return null;
    }

    private static final SuggestionProvider<CommandSourceStack> SCHEMS = (c, b) ->
            SharedSuggestionProvider.suggest(noms(c.getSource().getServer()), b);

    /** Les messages arrivent depuis d'autres threads : on les renvoie sur le thread serveur. */
    private static Consumer<Component> vers(CommandSourceStack s) {
        MinecraftServer server = s.getServer();
        return c -> server.execute(() -> s.sendSuccess(() -> c, true));
    }

    private static void async(String nom, Runnable r) {
        Thread t = new Thread(r, "CitizenMondes-" + nom);
        t.setDaemon(true);
        t.start();
    }

    private static String erreur(Throwable e) {
        String m = e.getMessage();
        return m == null || m.isBlank() ? e.getClass().getSimpleName() : m;
    }

    // ------------------------------------------------------------------ arbre de commandes

    static LiteralArgumentBuilder<CommandSourceStack> lien() {
        return Commands.literal("lien").requires(s -> s.hasPermission(2))
                .then(Commands.literal("map")
                        .then(Commands.argument("nom", StringArgumentType.word())
                                .then(Commands.argument("type", StringArgumentType.word())
                                        .suggests((c, b) -> SharedSuggestionProvider.suggest(Generators.TYPES, b))
                                        .then(Commands.argument("url", StringArgumentType.greedyString())
                                                .executes(SchemCommands::lienMap)))))
                .then(Commands.literal("schem")
                        .then(Commands.argument("nom", StringArgumentType.word())
                                .then(Commands.argument("url", StringArgumentType.greedyString())
                                        .executes(SchemCommands::lienSchem))))
                .then(Commands.literal("monde")
                        .then(Commands.argument("nom", StringArgumentType.word())
                                .then(Commands.argument("url", StringArgumentType.greedyString())
                                        .executes(SchemCommands::lienMonde))));
    }

    static LiteralArgumentBuilder<CommandSourceStack> schem() {
        return Commands.literal("schem").requires(s -> s.hasPermission(2))
                .then(Commands.literal("liste").executes(SchemCommands::liste))
                .then(Commands.literal("info")
                        .then(Commands.argument("nom", StringArgumentType.word()).suggests(SCHEMS)
                                .executes(SchemCommands::info)))
                .then(Commands.literal("coller")
                        .then(Commands.argument("nom", StringArgumentType.word()).suggests(SCHEMS)
                                .executes(c -> coller(c, "0", "avecair"))
                                .then(Commands.argument("rotation", StringArgumentType.word())
                                        .suggests((c, b) -> SharedSuggestionProvider.suggest(List.of("0", "90", "180", "270"), b))
                                        .executes(c -> coller(c, StringArgumentType.getString(c, "rotation"), "avecair"))
                                        .then(Commands.argument("air", StringArgumentType.word())
                                                .suggests((c, b) -> SharedSuggestionProvider.suggest(List.of("avecair", "sansair"), b))
                                                .executes(c -> coller(c, StringArgumentType.getString(c, "rotation"),
                                                        StringArgumentType.getString(c, "air")))))))
                .then(Commands.literal("annuler").executes(SchemCommands::annuler))
                .then(Commands.literal("supprimer")
                        .then(Commands.argument("nom", StringArgumentType.word()).suggests(SCHEMS)
                                .executes(SchemCommands::supprimer)));
    }

    // ------------------------------------------------------------------ /mondes lien map

    private static int lienMap(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        if (MondeManager.store() == null) return 0;
        String nom = StringArgumentType.getString(c, "nom").toLowerCase(Locale.ROOT);
        String type = StringArgumentType.getString(c, "type").toLowerCase(Locale.ROOT);
        String url = StringArgumentType.getString(c, "url");
        MinecraftServer server = s.getServer();
        if (!MondeManager.nomValide(nom) || !Generators.isType(type)) {
            s.sendFailure(Msg.err("Nom ou type invalide (types : " + String.join(", ", Generators.TYPES) + ")."));
            return 0;
        }
        if (MondeManager.store().get(nom) != null || Files.exists(MondeManager.dossier(server, nom))) {
            s.sendFailure(Msg.err("Le monde " + nom + " existe deja."));
            return 0;
        }
        Consumer<Component> msg = vers(s);
        s.sendSuccess(() -> Msg.info("Telechargement de la map en cours..."), true);
        async("map", () -> {
            Path fichier = null, dezip = null;
            try {
                fichier = Liens.telecharger(url, Liens.MAX_MAP, temp(server));
                if (!Liens.estZip(fichier)) throw new Exception("le fichier n'est pas un .zip de map");
                msg.accept(Msg.info("Telechargement termine (" + (Files.size(fichier) >> 20) + " Mo), decompression..."));
                dezip = Liens.dezipper(fichier, temp(server));
                Path monde = Liens.trouverMonde(dezip);
                if (monde == null) throw new Exception("aucun dossier 'region' dans le zip (map Bedrock ou zip incomplet ?)");
                Path aNettoyer = dezip, zip = fichier;
                MondeManager.importer(server, nom, type, monde, erreur -> {
                    async("nettoyage", () -> {
                        Liens.supprimer(aNettoyer);
                        Liens.supprimer(zip);
                    });
                    if (erreur == null) {
                        s.sendSuccess(() -> Msg.ok("Map importee dans le monde " + nom + " ! ")
                                .append(Msg.bouton("[Y aller]", "/mondes aller " + nom, "Se teleporter", ChatFormatting.AQUA)), true);
                        s.sendSuccess(() -> Msg.info("Pense a placer le spawn avec /mondes setspawn une fois sur place."), false);
                    } else {
                        s.sendFailure(Msg.err("Import echoue : " + erreur));
                    }
                });
            } catch (Throwable e) {
                Liens.supprimer(dezip);
                Liens.supprimer(fichier);
                CitizenMondes.LOG.error("[Citizen Mondes] import de map par lien echoue", e);
                msg.accept(Msg.err("Import echoue : " + erreur(e)));
            }
        });
        return 1;
    }

    // ------------------------------------------------------------------ /mondes lien schem

    /** Telecharge, verifie et range un schematic dans la bibliotheque. Bloquant. */
    private static Schematique telechargerSchem(MinecraftServer server, String nom, String url, Consumer<Component> msg) throws Exception {
        Path fichier = null, dezip = null;
        try {
            fichier = Liens.telecharger(url, Liens.MAX_SCHEM, temp(server));
            Path source = fichier;
            if (Liens.estZip(fichier)) {
                dezip = Liens.dezipper(fichier, temp(server));
                source = Liens.trouverSchem(dezip);
                if (source == null) throw new Exception("aucun .schem / .litematic / .nbt dans le zip");
            }
            Schematique sc = Schematique.lire(source, server);
            Files.createDirectories(bibliotheque(server));
            Path ancien = fichier(server, nom);
            if (ancien != null) Files.deleteIfExists(ancien);
            Files.copy(source, bibliotheque(server).resolve(nom + sc.extension()));
            msg.accept(Msg.ok("Schematic " + nom + " telecharge : " + sc.largeur + "x" + sc.hauteur + "x" + sc.longueur
                    + " (" + sc.format + ")" + (sc.inconnus > 0 ? ", " + sc.inconnus + " bloc(s) inconnu(s) remplace(s) par de l'air" : "")));
            return sc;
        } finally {
            Liens.supprimer(dezip);
            Liens.supprimer(fichier);
        }
    }

    private static int lienSchem(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        String nom = StringArgumentType.getString(c, "nom").toLowerCase(Locale.ROOT);
        String url = StringArgumentType.getString(c, "url");
        if (!NOM.matcher(nom).matches()) {
            s.sendFailure(Msg.err("Nom invalide : lettres minuscules, chiffres, _ ou -."));
            return 0;
        }
        MinecraftServer server = s.getServer();
        Consumer<Component> msg = vers(s);
        s.sendSuccess(() -> Msg.info("Telechargement du schematic " + nom + "..."), true);
        async("schem", () -> {
            try {
                telechargerSchem(server, nom, url, msg);
                msg.accept(Msg.bouton("[Coller ici]", "/mondes schem coller " + nom,
                        "Coller a ta position (coin bas, vers +X / +Z)", ChatFormatting.AQUA)
                        .append(Component.literal("  "))
                        .append(Msg.bouton("[Coller sans l'air]", "/mondes schem coller " + nom + " 0 sansair",
                                "Ne remplace pas les blocs existants par de l'air", ChatFormatting.AQUA)));
            } catch (Throwable e) {
                CitizenMondes.LOG.error("[Citizen Mondes] telechargement de schematic echoue", e);
                msg.accept(Msg.err("Echec : " + erreur(e)));
            }
        });
        return 1;
    }

    // ------------------------------------------------------------------ /mondes lien monde

    private static int lienMonde(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        if (MondeManager.store() == null) return 0;
        String nom = StringArgumentType.getString(c, "nom").toLowerCase(Locale.ROOT);
        String url = StringArgumentType.getString(c, "url");
        MinecraftServer server = s.getServer();
        if (!MondeManager.nomValide(nom)) {
            s.sendFailure(Msg.err("Nom invalide : lettres minuscules, chiffres, _ ou -."));
            return 0;
        }
        if (MondeManager.store().get(nom) != null || Files.exists(MondeManager.dossier(server, nom))) {
            s.sendFailure(Msg.err("Le monde " + nom + " existe deja."));
            return 0;
        }
        Consumer<Component> msg = vers(s);
        UUID auteur = s.getEntity() != null ? s.getEntity().getUUID() : null;
        s.sendSuccess(() -> Msg.info("Telechargement de la construction pour le monde " + nom + "..."), true);
        async("monde", () -> {
            try {
                Schematique sc = telechargerSchem(server, nom, url, msg);
                server.execute(() -> {
                    try {
                        MondeConfig cfg = MondeManager.create(server, nom, "vide", System.nanoTime());
                        ServerLevel level = MondeManager.resolve(server, nom);
                        BlockPos origine = new BlockPos(-sc.largeur / 2, 64, -sc.longueur / 2);
                        msg.accept(Msg.info("Monde vide " + nom + " cree, pose de la construction..."));
                        Chantiers.coller(level, sc, origine, Rotation.NONE, true, auteur, msg, () -> {
                            BlockPos sp = Teleports.safe(level, 0, 0);
                            cfg.spawnDefini = true;
                            cfg.spawnX = sp.getX() + 0.5;
                            cfg.spawnY = sp.getY();
                            cfg.spawnZ = sp.getZ() + 0.5;
                            MondeManager.store().save();
                            msg.accept(Msg.ok("Monde " + nom + " pret ! ")
                                    .append(Msg.bouton("[Y aller]", "/mondes aller " + nom, "Se teleporter", ChatFormatting.AQUA)));
                        });
                    } catch (Exception e) {
                        CitizenMondes.LOG.error("[Citizen Mondes] creation du monde {} echouee", nom, e);
                        msg.accept(Msg.err("Creation du monde echouee : " + erreur(e)));
                    }
                });
            } catch (Throwable e) {
                CitizenMondes.LOG.error("[Citizen Mondes] telechargement echoue", e);
                msg.accept(Msg.err("Echec : " + erreur(e)));
            }
        });
        return 1;
    }

    // ------------------------------------------------------------------ /mondes schem ...

    private static int liste(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        List<String> l = noms(s.getServer());
        MutableComponent m = Component.literal("------ Schematics ------").withStyle(ChatFormatting.GOLD);
        if (l.isEmpty()) {
            m.append(Component.literal("\nAucun. Ajoute-en un : /mondes lien schem <nom> <lien>").withStyle(ChatFormatting.GRAY));
        }
        for (String n : l) {
            m.append(Component.literal("\n"))
                    .append(Msg.bouton("[Coller] ", "/mondes schem coller " + n, "Coller a ta position", ChatFormatting.GREEN))
                    .append(Msg.bouton(n, "/mondes schem info " + n, "Voir les details", ChatFormatting.GOLD));
        }
        s.sendSuccess(() -> m, false);
        return l.size();
    }

    private static int info(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        String nom = StringArgumentType.getString(c, "nom");
        MinecraftServer server = s.getServer();
        Path f = fichier(server, nom);
        if (f == null) {
            s.sendFailure(Msg.err("Schematic inconnu : " + nom));
            return 0;
        }
        Consumer<Component> msg = vers(s);
        async("info", () -> {
            try {
                Schematique sc = Schematique.lire(f, server);
                long poses = 0;
                for (int p : sc.blocs) if (p >= 0 && !sc.palette[p].isAir()) poses++;
                msg.accept(Msg.info(nom + " : " + sc.largeur + " x " + sc.hauteur + " x " + sc.longueur
                        + " (L x H x P), " + poses + " blocs, format " + sc.format
                        + ", " + (Files.size(f) >> 10) + " Ko"));
            } catch (Throwable e) {
                msg.accept(Msg.err("Lecture impossible : " + erreur(e)));
            }
        });
        return 1;
    }

    private static int coller(CommandContext<CommandSourceStack> c, String rotation, String air) throws CommandSyntaxException {
        CommandSourceStack s = c.getSource();
        ServerPlayer p = s.getPlayerOrException();
        String nom = StringArgumentType.getString(c, "nom");
        MinecraftServer server = s.getServer();
        Path f = fichier(server, nom);
        if (f == null) {
            s.sendFailure(Msg.err("Schematic inconnu : " + nom + ". Voir /mondes schem liste"));
            return 0;
        }
        Rotation rot = switch (rotation) {
            case "90" -> Rotation.CLOCKWISE_90;
            case "180" -> Rotation.CLOCKWISE_180;
            case "270", "-90" -> Rotation.COUNTERCLOCKWISE_90;
            case "0" -> Rotation.NONE;
            default -> null;
        };
        if (rot == null) {
            s.sendFailure(Msg.err("Rotation : 0, 90, 180 ou 270."));
            return 0;
        }
        boolean avecAir = !"sansair".equalsIgnoreCase(air);
        ServerLevel level = p.serverLevel();
        BlockPos origine = p.blockPosition();
        UUID auteur = p.getUUID();
        Consumer<Component> msg = vers(s);
        s.sendSuccess(() -> Msg.info("Lecture de " + nom + "..."), false);
        async("coller", () -> {
            try {
                Schematique sc = Schematique.lire(f, server);
                server.execute(() -> {
                    msg.accept(Msg.info("Collage de " + nom + " (" + sc.largeur + "x" + sc.hauteur + "x" + sc.longueur
                            + ") en " + origine.getX() + " " + origine.getY() + " " + origine.getZ() + "..."));
                    Chantiers.coller(level, sc, origine, rot, avecAir, auteur, msg, null);
                });
            } catch (Throwable e) {
                msg.accept(Msg.err("Lecture impossible : " + erreur(e)));
            }
        });
        return 1;
    }

    private static int annuler(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        CommandSourceStack s = c.getSource();
        ServerPlayer p = s.getPlayerOrException();
        if (!Chantiers.annuler(p.getUUID(), vers(s))) {
            s.sendFailure(Msg.err("Aucun collage a annuler (seul le dernier collage termine peut etre annule)."));
            return 0;
        }
        s.sendSuccess(() -> Msg.info("Annulation en cours..."), false);
        return 1;
    }

    private static int supprimer(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        String nom = StringArgumentType.getString(c, "nom");
        Path f = fichier(s.getServer(), nom);
        if (f == null) {
            s.sendFailure(Msg.err("Schematic inconnu : " + nom));
            return 0;
        }
        try {
            Files.delete(f);
            s.sendSuccess(() -> Msg.ok("Schematic " + nom + " supprime."), true);
            return 1;
        } catch (Exception e) {
            s.sendFailure(Msg.err("Suppression impossible : " + erreur(e)));
            return 0;
        }
    }
}
