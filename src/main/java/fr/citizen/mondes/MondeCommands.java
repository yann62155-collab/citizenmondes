package fr.citizen.mondes;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Commande /mondes (alias /mv). */
public final class MondeCommands {
    private static final List<String> REGLES = List.of("pvp", "monstres", "animaux", "respawn", "portails");
    private static final List<String> MODES = List.of("survival", "creative", "adventure", "spectator", "aucun");
    /** Demandes de suppression en attente : joueur/console -> monde (+ heure). */
    private static final Map<String, Long> CONFIRM = new HashMap<>();

    private MondeCommands() {}

    private static final SuggestionProvider<CommandSourceStack> MONDES_CITIZEN = (ctx, b) ->
            SharedSuggestionProvider.suggest(noms(false), b);
    private static final SuggestionProvider<CommandSourceStack> TOUS_MONDES = (ctx, b) -> {
        List<String> l = noms(true);
        if (ctx.getSource().hasPermission(2)) {
            for (ServerLevel lv : ctx.getSource().getServer().getAllLevels()) {
                String n = lv.dimension().location().getPath().toLowerCase(java.util.Locale.ROOT);
                if (!l.contains(n) && !n.equals("the_nether") && !n.equals("the_end")) l.add(n);
            }
        }
        return SharedSuggestionProvider.suggest(l, b);
    };
    private static final SuggestionProvider<CommandSourceStack> TYPES = (ctx, b) ->
            SharedSuggestionProvider.suggest(Generators.TYPES, b);

    private static List<String> noms(boolean avecVanilla) {
        List<String> l = new ArrayList<>();
        if (avecVanilla) l.addAll(List.of("overworld", "nether", "end"));
        if (MondeManager.store() != null) for (MondeConfig c : MondeManager.store().all()) l.add(c.nom);
        return l;
    }

    static void register(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> d = event.getDispatcher();
        var root = Commands.literal("mondes")
                .executes(MondeCommands::aide)
                .then(Commands.literal("aide").executes(MondeCommands::aide))
                .then(Commands.literal("liste").executes(MondeCommands::liste))
                .then(Commands.literal("info")
                        .then(Commands.argument("monde", StringArgumentType.word()).suggests(TOUS_MONDES)
                                .executes(MondeCommands::info)))
                .then(Commands.literal("aller")
                        .then(Commands.argument("monde", StringArgumentType.word()).suggests(TOUS_MONDES)
                                .executes(MondeCommands::aller)))
                .then(Commands.literal("spawn").executes(MondeCommands::spawn))
                // ---- admin
                .then(Commands.literal("creer").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("nom", StringArgumentType.word())
                                .then(Commands.argument("type", StringArgumentType.word()).suggests(TYPES)
                                        .executes(c -> creer(c, null))
                                        .then(Commands.argument("graine", StringArgumentType.greedyString())
                                                .executes(c -> creer(c, StringArgumentType.getString(c, "graine")))))))
                .then(Commands.literal("importer").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("nom", StringArgumentType.word())
                                .then(Commands.argument("type", StringArgumentType.word()).suggests(TYPES)
                                        .then(Commands.argument("dossier", StringArgumentType.greedyString())
                                                .executes(MondeCommands::importer)))))
                .then(Commands.literal("charger").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("monde", StringArgumentType.word()).suggests(MONDES_CITIZEN)
                                .executes(MondeCommands::charger)))
                .then(Commands.literal("decharger").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("monde", StringArgumentType.word()).suggests(MONDES_CITIZEN)
                                .executes(MondeCommands::decharger)))
                .then(Commands.literal("supprimer").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("monde", StringArgumentType.word()).suggests(MONDES_CITIZEN)
                                .executes(c -> supprimer(c, false))
                                .then(Commands.literal("confirmer").executes(c -> supprimer(c, true)))))
                .then(Commands.literal("tp").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("joueurs", EntityArgument.players())
                                .then(Commands.argument("monde", StringArgumentType.word()).suggests(TOUS_MONDES)
                                        .executes(MondeCommands::tp))))
                .then(Commands.literal("setspawn").requires(s -> s.hasPermission(2)).executes(MondeCommands::setspawn))
                .then(Commands.literal("regle").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("monde", StringArgumentType.word()).suggests(MONDES_CITIZEN)
                                .then(Commands.argument("regle", StringArgumentType.word())
                                        .suggests((c, b) -> SharedSuggestionProvider.suggest(REGLES, b))
                                        .then(Commands.argument("valeur", BoolArgumentType.bool())
                                                .executes(MondeCommands::regle)))))
                .then(Commands.literal("mode").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("monde", StringArgumentType.word()).suggests(MONDES_CITIZEN)
                                .then(Commands.argument("mode", StringArgumentType.word())
                                        .suggests((c, b) -> SharedSuggestionProvider.suggest(MODES, b))
                                        .executes(MondeCommands::mode))))
                .then(Commands.literal("acces").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("monde", StringArgumentType.word()).suggests(MONDES_CITIZEN)
                                .then(Commands.argument("acces", StringArgumentType.word())
                                        .suggests((c, b) -> SharedSuggestionProvider.suggest(List.of("tous", "admin"), b))
                                        .executes(MondeCommands::acces))))
                .then(SchemCommands.lien())
                .then(SchemCommands.schem())
                .then(Portails.commande())
                .then(Commands.literal("decor").requires(src -> src.hasPermission(2))
                        .then(Commands.argument("monde", StringArgumentType.word()).suggests(MONDES_CITIZEN)
                                .then(Commands.argument("decor", StringArgumentType.word())
                                        .suggests((c, b) -> SharedSuggestionProvider.suggest(Decors.DECORS, b))
                                        .executes(MondeCommands::decor))))
                .then(Commands.literal("biome").requires(src -> src.hasPermission(2))
                        .then(Commands.argument("nom", StringArgumentType.word())
                                .then(Commands.argument("biome", net.minecraft.commands.arguments.ResourceLocationArgument.id())
                                        .suggests((c, b) -> {
                                            List<String> l = new ArrayList<>(Generators.ALIAS_BIOMES.keySet());
                                            for (var k : c.getSource().getServer().registryAccess()
                                                    .registryOrThrow(net.minecraft.core.registries.Registries.BIOME).keySet()) {
                                                l.add(k.toString());
                                            }
                                            return SharedSuggestionProvider.suggest(l, b);
                                        })
                                        .executes(c -> creerBiome(c, null))
                                        .then(Commands.argument("graine", StringArgumentType.greedyString())
                                                .executes(c -> creerBiome(c, StringArgumentType.getString(c, "graine")))))))
                .then(PanelWeb.commande());
        var node = d.register(root);
        d.register(Commands.literal("mv").redirect(node).executes(MondeCommands::aide));
    }

    // ------------------------------------------------------------------ helpers

    private static boolean pret(CommandSourceStack s) {
        if (MondeManager.store() == null) {
            s.sendFailure(Msg.err("Le serveur n'a pas fini de demarrer."));
            return false;
        }
        return true;
    }

    private static MondeConfig cfgOuErreur(CommandSourceStack s, String nom) {
        MondeConfig c = MondeManager.store().get(nom);
        if (c == null) s.sendFailure(Msg.err("Aucun monde Citizen nomme '" + nom + "'. Voir /mondes liste"));
        return c;
    }

    private static void ok(CommandSourceStack s, Component c) {
        s.sendSuccess(() -> c, true);
    }

    private static long graine(String g) {
        if (g == null || g.isBlank()) return new java.util.Random().nextLong();
        try {
            return Long.parseLong(g.trim());
        } catch (NumberFormatException e) {
            return g.trim().hashCode();
        }
    }

    // ------------------------------------------------------------------ joueurs

    private static int aide(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        boolean admin = s.hasPermission(2);
        MutableComponent m = Component.literal("------ Citizen Mondes ------").withStyle(ChatFormatting.GOLD);
        String[][] lignes = {
                {"/mondes liste", "liste des mondes"},
                {"/mondes info <monde>", "details d'un monde"},
                {"/mondes aller <monde>", "aller dans un monde ouvert"},
                {"/mondes spawn", "retour au spawn du monde actuel"},
        };
        String[][] admins = {
                {"/mondes creer <nom> <normal|nether|end|plat|vide> [graine]", "creer un monde"},
                {"/mondes importer <nom> <type> <dossier>", "importer une map du dossier serveur"},
                {"/mondes charger | decharger <monde>", "ouvrir / fermer un monde"},
                {"/mondes supprimer <monde>", "supprimer un monde (avec confirmation)"},
                {"/mondes tp <joueurs> <monde>", "envoyer des joueurs"},
                {"/mondes setspawn", "spawn du monde a ta position"},
                {"/mondes regle <monde> <pvp|monstres|animaux|respawn|portails> <true|false>", "regles"},
                {"/mondes mode <monde> <survival|creative|adventure|spectator|aucun>", "mode de jeu force"},
                {"/mondes acces <monde> <tous|admin>", "qui peut entrer"},
                {"/mondes lien map <nom> <type> <lien du .zip>", "nouveau monde depuis une map en ligne"},
                {"/mondes lien schem <nom> <lien>", "telecharger un schematic (.schem, .litematic, .nbt)"},
                {"/mondes lien monde <nom> <lien>", "nouveau monde vide avec le schematic pose au centre"},
                {"/mondes schem liste | info <nom>", "schematics telecharges"},
                {"/mondes schem coller <nom> [0|90|180|270] [avecair|sansair]", "coller a ta position"},
                {"/mondes schem annuler", "annuler ton dernier collage"},
                {"/mondes schem supprimer <nom>", "supprimer un schematic"},
                {"/mondes biome <nom> <biome> [graine]", "monde d'un seul biome (champignon, desert, jungle...)"},
                {"/mondes decor <monde> <aucun|sculk>", "recouvrir le monde de blocs du warden"},
                {"/mondes portail", "creer des portails vers un monde (baguette, creer, arrivee...)"},
                {"/mondes panel", "adresse et mot de passe du panel web des maps"},
                {"/mondes panel motdepasse <mdp>", "changer le mot de passe du panel"},
        };
        for (String[] l : lignes) m.append(ligne(l[0], l[1]));
        if (admin) {
            m.append(Component.literal("\n-- Admin --").withStyle(ChatFormatting.DARK_RED));
            for (String[] l : admins) m.append(ligne(l[0], l[1]));
        }
        s.sendSuccess(() -> m, false);
        return 1;
    }

    private static Component ligne(String cmd, String desc) {
        return Component.literal("\n" + cmd).withStyle(ChatFormatting.YELLOW)
                .append(Component.literal(" - " + desc).withStyle(ChatFormatting.GRAY));
    }

    private static int liste(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        if (!pret(s)) return 0;
        MinecraftServer server = s.getServer();
        boolean admin = s.hasPermission(2);
        MutableComponent m = Component.literal("------ Mondes ------").withStyle(ChatFormatting.GOLD);
        for (String v : List.of("overworld", "nether", "end")) {
            ServerLevel l = MondeManager.resolve(server, v);
            if (l == null) continue;
            m.append(Component.literal("\n"));
            if (admin) m.append(Msg.bouton("[Aller] ", "/mondes aller " + v, "Se teleporter", ChatFormatting.GREEN));
            m.append(Component.literal(v).withStyle(ChatFormatting.WHITE))
                    .append(Component.literal(" (vanilla, " + l.players().size() + " joueur(s))").withStyle(ChatFormatting.GRAY));
        }
        for (MondeConfig cfg : MondeManager.store().all()) {
            ServerLevel l = MondeManager.resolve(server, cfg.nom);
            boolean visible = admin || cfg.estPublic();
            if (!visible) continue;
            m.append(Component.literal("\n"));
            if (l != null) m.append(Msg.bouton("[Aller] ", "/mondes aller " + cfg.nom, "Se teleporter", ChatFormatting.GREEN));
            else m.append(Component.literal("[Ferme] ").withStyle(ChatFormatting.DARK_GRAY));
            m.append(Msg.bouton(cfg.nom, "/mondes info " + cfg.nom, "Voir les details", ChatFormatting.GOLD));
            String etat = l == null ? "ferme" : l.players().size() + " joueur(s)";
            m.append(Component.literal(" (" + Generators.libelle(cfg.type) + ", " + etat + (cfg.estPublic() ? ", ouvert a tous" : ", admin") + ")")
                    .withStyle(ChatFormatting.GRAY));
        }
        if (MondeManager.store().all().isEmpty() && admin) {
            m.append(Component.literal("\nAucun monde Citizen. Cree-en un : /mondes creer <nom> normal").withStyle(ChatFormatting.GRAY));
        }
        s.sendSuccess(() -> m, false);
        return 1;
    }

    private static int info(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        if (!pret(s)) return 0;
        String nom = StringArgumentType.getString(c, "monde");
        ServerLevel l = MondeManager.resolve(s.getServer(), nom);
        MondeConfig cfg = MondeManager.store().get(nom);
        if (cfg == null) {
            if (l == null) {
                s.sendFailure(Msg.err("Monde inconnu : " + nom));
                return 0;
            }
            s.sendSuccess(() -> Msg.info(nom + " : monde vanilla, " + l.players().size() + " joueur(s)."), false);
            return 1;
        }
        if (!cfg.estPublic() && !s.hasPermission(2)) {
            s.sendFailure(Msg.err("Monde inconnu : " + nom));
            return 0;
        }
        MutableComponent m = Component.literal("------ " + cfg.nom + " ------").withStyle(ChatFormatting.GOLD);
        m.append(ligne("Type", Generators.libelle(cfg.type)));
        m.append(ligne("Etat", l == null ? "ferme" : "ouvert, " + l.players().size() + " joueur(s)"));
        m.append(ligne("Acces", cfg.estPublic() ? "tous" : "admins"));
        m.append(ligne("PvP", oui(cfg.pvp)));
        m.append(ligne("Monstres", oui(cfg.monstres)));
        m.append(ligne("Animaux", oui(cfg.animaux)));
        m.append(ligne("Respawn ici", oui(cfg.respawnIci)));
        m.append(ligne("Portails", oui(cfg.portails)));
        m.append(ligne("Mode force", cfg.modeDeJeu == null ? "aucun" : cfg.modeDeJeu));
        m.append(ligne("Decor", cfg.decor == null ? "aucun" : cfg.decor));
        if (s.hasPermission(2)) {
            m.append(ligne("Graine", String.valueOf(cfg.graine)));
            if (cfg.spawnDefini) m.append(ligne("Spawn", (int) cfg.spawnX + " " + (int) cfg.spawnY + " " + (int) cfg.spawnZ));
            m.append(ligne("Dossier", MondeManager.dossier(s.getServer(), cfg.nom).toString()));
        }
        s.sendSuccess(() -> m, false);
        return 1;
    }

    private static String oui(boolean b) {
        return b ? "oui" : "non";
    }

    private static int aller(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        CommandSourceStack s = c.getSource();
        if (!pret(s)) return 0;
        ServerPlayer p = s.getPlayerOrException();
        String nom = StringArgumentType.getString(c, "monde");
        ServerLevel l = MondeManager.resolve(s.getServer(), nom);
        MondeConfig cfg = MondeManager.store().get(nom);
        boolean admin = s.hasPermission(2);
        if (!admin && (cfg == null || !cfg.estPublic())) {
            s.sendFailure(Msg.err(cfg == null && l != null ? "Tu ne peux pas aller dans ce monde." : "Monde inconnu : " + nom));
            return 0;
        }
        if (l == null) {
            s.sendFailure(Msg.err(cfg != null ? "Ce monde est ferme." : "Monde inconnu : " + nom));
            return 0;
        }
        Teleports.toSpawn(p, l);
        s.sendSuccess(() -> Msg.ok("Teleporte dans " + MondeManager.nomDe(l) + "."), false);
        return 1;
    }

    private static int spawn(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        CommandSourceStack s = c.getSource();
        if (!pret(s)) return 0;
        ServerPlayer p = s.getPlayerOrException();
        Teleports.toSpawn(p, p.serverLevel());
        s.sendSuccess(() -> Msg.ok("Retour au spawn de " + MondeManager.nomDe(p.serverLevel()) + "."), false);
        return 1;
    }

    // ------------------------------------------------------------------ admin

    private static int creerBiome(CommandContext<CommandSourceStack> c, String g) {
        CommandSourceStack s = c.getSource();
        if (!pret(s)) return 0;
        String saisie = net.minecraft.commands.arguments.ResourceLocationArgument.getId(c, "biome").toString();
        String biome = Generators.biome(s.getServer(), saisie);
        if (biome == null) {
            s.sendFailure(Msg.err("Biome inconnu : " + saisie.replace("minecraft:", "")
                    + ". Exemples : champignon, desert, jungle, neige, cerisiers, minecraft:mushroom_fields"));
            return 0;
        }
        return creerType(s, StringArgumentType.getString(c, "nom").toLowerCase(), "biome:" + biome, g);
    }

    private static int creer(CommandContext<CommandSourceStack> c, String g) {
        CommandSourceStack s = c.getSource();
        if (!pret(s)) return 0;
        return creerType(s, StringArgumentType.getString(c, "nom").toLowerCase(),
                StringArgumentType.getString(c, "type").toLowerCase(), g);
    }

    private static int creerType(CommandSourceStack s, String nom, String type, String g) {
        if (!MondeManager.nomValide(nom)) {
            s.sendFailure(Msg.err("Nom invalide : lettres minuscules, chiffres, _ ou - (32 max)."));
            return 0;
        }
        if (!Generators.isType(type)) {
            s.sendFailure(Msg.err("Type inconnu. Types : " + String.join(", ", Generators.TYPES)));
            return 0;
        }
        if (MondeManager.store().get(nom) != null) {
            s.sendFailure(Msg.err("Le monde " + nom + " existe deja."));
            return 0;
        }
        try {
            s.sendSuccess(() -> Msg.info("Creation du monde " + nom + " (" + Generators.libelle(type) + ")..."), false);
            MondeConfig cfg = MondeManager.create(s.getServer(), nom, type, graine(g));
            MutableComponent m = Msg.ok("Monde " + nom + " cree ! ")
                    .append(Msg.bouton("[Y aller]", "/mondes aller " + nom, "Se teleporter", ChatFormatting.AQUA));
            ok(s, m);
            s.sendSuccess(() -> Msg.info("Acces : admins seulement. Pour l'ouvrir : /mondes acces " + cfg.nom + " tous"), false);
            return 1;
        } catch (Exception e) {
            CitizenMondes.LOG.error("[Citizen Mondes] creation de '{}' echouee", nom, e);
            s.sendFailure(Msg.err("Echec de la creation : " + e));
            return 0;
        }
    }

    private static int importer(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        if (!pret(s)) return 0;
        String nom = StringArgumentType.getString(c, "nom").toLowerCase();
        String type = StringArgumentType.getString(c, "type").toLowerCase();
        String dossier = StringArgumentType.getString(c, "dossier").trim();
        if (!MondeManager.nomValide(nom) || !Generators.isType(type)) {
            s.sendFailure(Msg.err("Nom ou type invalide (types : " + String.join(", ", Generators.TYPES) + ")."));
            return 0;
        }
        if (MondeManager.store().get(nom) != null) {
            s.sendFailure(Msg.err("Le monde " + nom + " existe deja."));
            return 0;
        }
        MinecraftServer server = s.getServer();
        Path racine = server.getServerDirectory().toAbsolutePath().normalize();
        Path src = racine.resolve(dossier).normalize();
        if (!src.startsWith(racine)) {
            s.sendFailure(Msg.err("Le dossier doit etre dans le dossier du serveur."));
            return 0;
        }
        if (!Files.isDirectory(src.resolve("region"))) {
            s.sendFailure(Msg.err("Aucun dossier 'region' dans " + dossier + " : ce n'est pas une map Minecraft."));
            return 0;
        }
        if (Files.exists(MondeManager.dossier(server, nom))) {
            s.sendFailure(Msg.err("Un dossier existe deja pour " + nom + ". Choisis un autre nom."));
            return 0;
        }
        s.sendSuccess(() -> Msg.info("Copie de la map " + dossier + " en cours..."), true);
        MondeManager.importer(server, nom, type, src, erreur -> {
            if (erreur == null) {
                ok(s, Msg.ok("Map importee dans le monde " + nom + " ! ")
                        .append(Msg.bouton("[Y aller]", "/mondes aller " + nom, "Se teleporter", ChatFormatting.AQUA)));
            } else {
                s.sendFailure(Msg.err("Import echoue : " + erreur));
            }
        });
        return 1;
    }

    private static int charger(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        if (!pret(s)) return 0;
        MondeConfig cfg = cfgOuErreur(s, StringArgumentType.getString(c, "monde"));
        if (cfg == null) return 0;
        if (MondeManager.resolve(s.getServer(), cfg.nom) != null) {
            s.sendFailure(Msg.err("Ce monde est deja ouvert."));
            return 0;
        }
        try {
            MondeManager.load(s.getServer(), cfg);
            cfg.chargementAuto = true;
            MondeManager.store().save();
            ok(s, Msg.ok("Monde " + cfg.nom + " ouvert."));
            return 1;
        } catch (Exception e) {
            CitizenMondes.LOG.error("[Citizen Mondes] chargement de '{}' echoue", cfg.nom, e);
            s.sendFailure(Msg.err("Echec : " + e));
            return 0;
        }
    }

    private static int decharger(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        if (!pret(s)) return 0;
        MondeConfig cfg = cfgOuErreur(s, StringArgumentType.getString(c, "monde"));
        if (cfg == null) return 0;
        ServerLevel l = MondeManager.resolve(s.getServer(), cfg.nom);
        if (l == null) {
            s.sendFailure(Msg.err("Ce monde est deja ferme."));
            return 0;
        }
        MinecraftServer server = s.getServer();
        MondeManager.nextTick(() -> {
            try {
                MondeManager.unload(server, l);
                cfg.chargementAuto = false;
                MondeManager.store().save();
                ok(s, Msg.ok("Monde " + cfg.nom + " ferme (il ne s'ouvrira plus au demarrage)."));
            } catch (Exception e) {
                CitizenMondes.LOG.error("[Citizen Mondes] dechargement de '{}' echoue", cfg.nom, e);
                s.sendFailure(Msg.err("Echec : " + e));
            }
        });
        return 1;
    }

    private static String cleConfirm(CommandSourceStack s, String nom) {
        UUID id = s.getEntity() != null ? s.getEntity().getUUID() : null;
        return (id == null ? "console" : id.toString()) + ":" + nom;
    }

    private static int supprimer(CommandContext<CommandSourceStack> c, boolean confirme) {
        CommandSourceStack s = c.getSource();
        if (!pret(s)) return 0;
        MondeConfig cfg = cfgOuErreur(s, StringArgumentType.getString(c, "monde"));
        if (cfg == null) return 0;
        String cle = cleConfirm(s, cfg.nom);
        Long demande = CONFIRM.get(cle);
        if (!confirme || demande == null || System.currentTimeMillis() - demande > 60_000) {
            CONFIRM.put(cle, System.currentTimeMillis());
            s.sendSuccess(() -> Msg.err("Supprimer DEFINITIVEMENT le monde " + cfg.nom + " et tous ses fichiers ? ")
                    .append(Msg.bouton("[Confirmer]", "/mondes supprimer " + cfg.nom + " confirmer",
                            "Suppression irreversible (valable 60 s)", ChatFormatting.DARK_RED)), false);
            return 1;
        }
        CONFIRM.remove(cle);
        MinecraftServer server = s.getServer();
        ServerLevel l = MondeManager.resolve(server, cfg.nom);
        MondeManager.nextTick(() -> {
            try {
                if (l != null) MondeManager.unload(server, l);
                MondeManager.store().remove(cfg.nom);
                Portails.mondeSupprime(cfg.nom);
                MondeManager.deleteFolder(MondeManager.dossier(server, cfg.nom));
                ok(s, Msg.ok("Monde " + cfg.nom + " supprime."));
            } catch (Exception e) {
                CitizenMondes.LOG.error("[Citizen Mondes] suppression de '{}' echouee", cfg.nom, e);
                s.sendFailure(Msg.err("Echec : " + e));
            }
        });
        return 1;
    }

    private static int tp(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        CommandSourceStack s = c.getSource();
        if (!pret(s)) return 0;
        Collection<ServerPlayer> joueurs = EntityArgument.getPlayers(c, "joueurs");
        String nom = StringArgumentType.getString(c, "monde");
        ServerLevel l = MondeManager.resolve(s.getServer(), nom);
        if (l == null) {
            s.sendFailure(Msg.err("Monde inconnu ou ferme : " + nom));
            return 0;
        }
        for (ServerPlayer p : joueurs) Teleports.toSpawn(p, l);
        ok(s, Msg.ok(joueurs.size() + " joueur(s) envoye(s) dans " + MondeManager.nomDe(l) + "."));
        return joueurs.size();
    }

    private static int setspawn(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        CommandSourceStack s = c.getSource();
        if (!pret(s)) return 0;
        ServerPlayer p = s.getPlayerOrException();
        MondeConfig cfg = MondeManager.config(p.serverLevel());
        if (cfg == null) {
            s.sendFailure(Msg.err("Tu n'es pas dans un monde Citizen (pour le monde principal : /setworldspawn)."));
            return 0;
        }
        cfg.spawnDefini = true;
        cfg.spawnX = p.getX();
        cfg.spawnY = p.getY();
        cfg.spawnZ = p.getZ();
        cfg.spawnYaw = p.getYRot();
        cfg.spawnPitch = p.getXRot();
        MondeManager.store().save();
        ok(s, Msg.ok("Spawn du monde " + cfg.nom + " place ici."));
        return 1;
    }

    private static int regle(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        if (!pret(s)) return 0;
        MondeConfig cfg = cfgOuErreur(s, StringArgumentType.getString(c, "monde"));
        if (cfg == null) return 0;
        String r = StringArgumentType.getString(c, "regle").toLowerCase();
        boolean v = BoolArgumentType.getBool(c, "valeur");
        switch (r) {
            case "pvp" -> cfg.pvp = v;
            case "monstres" -> cfg.monstres = v;
            case "animaux" -> cfg.animaux = v;
            case "respawn" -> cfg.respawnIci = v;
            case "portails" -> cfg.portails = v;
            default -> {
                s.sendFailure(Msg.err("Regle inconnue. Regles : " + String.join(", ", REGLES)));
                return 0;
            }
        }
        MondeManager.store().save();
        ok(s, Msg.ok(cfg.nom + " : " + r + " = " + oui(v)));
        return 1;
    }

    private static int mode(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        if (!pret(s)) return 0;
        MondeConfig cfg = cfgOuErreur(s, StringArgumentType.getString(c, "monde"));
        if (cfg == null) return 0;
        String m = StringArgumentType.getString(c, "mode").toLowerCase();
        if ("aucun".equals(m)) {
            cfg.modeDeJeu = null;
        } else {
            GameType gt = GameType.byName(m, null);
            if (gt == null) {
                s.sendFailure(Msg.err("Mode inconnu : " + String.join(", ", MODES)));
                return 0;
            }
            cfg.modeDeJeu = gt.getName();
        }
        MondeManager.store().save();
        ok(s, Msg.ok(cfg.nom + " : mode de jeu force = " + m + " (les admins ne sont pas concernes)."));
        return 1;
    }

    private static int decor(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        if (!pret(s)) return 0;
        MondeConfig cfg = cfgOuErreur(s, StringArgumentType.getString(c, "monde"));
        if (cfg == null) return 0;
        String d = StringArgumentType.getString(c, "decor").toLowerCase();
        if (!Decors.DECORS.contains(d)) {
            s.sendFailure(Msg.err("Decors : " + String.join(", ", Decors.DECORS)));
            return 0;
        }
        cfg.decor = "aucun".equals(d) ? null : d;
        MondeManager.store().save();
        if (cfg.decor == null) {
            ok(s, Msg.ok(cfg.nom + " : plus de decor sur les nouveaux chunks (ce qui est deja pose reste)."));
            return 1;
        }
        ServerLevel l = MondeManager.resolve(s.getServer(), cfg.nom);
        int n = l != null ? Decors.decorerAutour(l, cfg) : 0;
        ok(s, Msg.ok(cfg.nom + " : decor " + d + " active. " + n + " chunk(s) deja charges decores, les nouveaux le seront en les explorant."));
        return 1;
    }

    private static int acces(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        if (!pret(s)) return 0;
        MondeConfig cfg = cfgOuErreur(s, StringArgumentType.getString(c, "monde"));
        if (cfg == null) return 0;
        String a = StringArgumentType.getString(c, "acces").toLowerCase();
        if (!a.equals("tous") && !a.equals("admin")) {
            s.sendFailure(Msg.err("Valeurs : tous, admin"));
            return 0;
        }
        cfg.acces = a;
        MondeManager.store().save();
        ok(s, Msg.ok(cfg.nom + " : acces = " + (a.equals("tous") ? "tout le monde" : "admins seulement")));
        return 1;
    }
}
