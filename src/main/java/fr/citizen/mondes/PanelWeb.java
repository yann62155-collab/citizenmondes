package fr.citizen.mondes;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Panel web du staff (port 30111 par defaut) : deposer une map (.zip) ou un schematic,
 * recuperer un lien direct + la commande a taper en jeu, ou l'installer directement sur le serveur.
 */
public final class PanelWeb {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final SecureRandom RND = new SecureRandom();
    private static final long MAX_ENVOI = Long.MAX_VALUE;
    private static final long SESSION_MS = 12L * 3600 * 1000;

    static final class Reglages {
        int port = 30111;
        String adresse = "mc312.boxtoplay.com";
        String motDePasse;
        boolean actif = true;
    }

    static final class Fichier {
        String nom;
        /** map ou schem */
        String type;
        String fichier;
        String jeton;
        long taille;
        long date;
        String format;
        String dimensions;
    }

    private static HttpServer http;
    private static ExecutorService pool;
    private static MinecraftServer mc;
    private static Reglages reglages;
    private static Path dossier;
    /** Dossier ou l'on peut deposer des saves / schematics par FTP. */
    private static Path depot;
    private static final List<Fichier> FICHIERS = new ArrayList<>();
    private static final Map<String, Long> SESSIONS = new ConcurrentHashMap<>();
    private static final Deque<String> JOURNAL = new ArrayDeque<>();
    private static final List<GrosseSave.Progression> TACHES = new ArrayList<>();

    private PanelWeb() {}

    // ------------------------------------------------------------------ cycle de vie

    private static Path fichierReglages(MinecraftServer server) {
        return SchemCommands.racine(server).resolve("panel.json");
    }

    static void demarrer(MinecraftServer server) {
        mc = server;
        dossier = SchemCommands.racine(server).resolve("fichiers");
        depot = SchemCommands.racine(server).resolve("depot");
        try {
            Files.createDirectories(depot);
        } catch (IOException e) {
            CitizenMondes.LOG.warn("[Citizen Mondes] dossier depot impossible a creer", e);
        }
        lireReglages(server);
        chargerIndex();
        if (!reglages.actif) {
            CitizenMondes.LOG.info("[Citizen Mondes] panel web desactive (panel.json)");
            return;
        }
        try {
            http = HttpServer.create(new InetSocketAddress("0.0.0.0", reglages.port), 50);
            pool = Executors.newFixedThreadPool(6, r -> {
                Thread t = new Thread(r, "CitizenMondes-web");
                t.setDaemon(true);
                return t;
            });
            http.setExecutor(pool);
            http.createContext("/", PanelWeb::router);
            http.start();
            CitizenMondes.LOG.info("[Citizen Mondes] panel web : http://{}:{} (mot de passe : /mondes panel en jeu)",
                    reglages.adresse, reglages.port);
        } catch (Exception e) {
            CitizenMondes.LOG.error("[Citizen Mondes] impossible d'ouvrir le panel web sur le port {}", reglages.port, e);
            http = null;
        }
    }

    static void arreter() {
        if (http != null) http.stop(0);
        if (pool != null) pool.shutdownNow();
        http = null;
        pool = null;
        SESSIONS.clear();
        mc = null;
    }

    private static void lireReglages(MinecraftServer server) {
        Path f = fichierReglages(server);
        Reglages r = null;
        if (Files.exists(f)) {
            try (Reader rd = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                r = GSON.fromJson(rd, Reglages.class);
            } catch (Exception e) {
                CitizenMondes.LOG.error("[Citizen Mondes] panel.json illisible", e);
            }
        }
        if (r == null) r = new Reglages();
        if (r.motDePasse == null || r.motDePasse.isBlank()) {
            r.motDePasse = HexFormat.of().formatHex(aleatoire(5));
        }
        reglages = r;
        sauverReglages(server);
    }

    private static void sauverReglages(MinecraftServer server) {
        try {
            Files.createDirectories(fichierReglages(server).getParent());
            try (Writer w = Files.newBufferedWriter(fichierReglages(server), StandardCharsets.UTF_8)) {
                GSON.toJson(reglages, w);
            }
        } catch (Exception e) {
            CitizenMondes.LOG.error("[Citizen Mondes] ecriture de panel.json impossible", e);
        }
    }

    private static byte[] aleatoire(int n) {
        byte[] b = new byte[n];
        RND.nextBytes(b);
        return b;
    }

    // ------------------------------------------------------------------ index des fichiers

    private static Path index() {
        return dossier.resolve("fichiers.json");
    }

    private static void chargerIndex() {
        synchronized (FICHIERS) {
            FICHIERS.clear();
            if (!Files.exists(index())) return;
            try (Reader r = Files.newBufferedReader(index(), StandardCharsets.UTF_8)) {
                List<Fichier> l = GSON.fromJson(r, new TypeToken<List<Fichier>>() {}.getType());
                if (l != null) {
                    for (Fichier f : l) if (f != null && f.fichier != null && Files.isRegularFile(dossier.resolve(f.fichier))) FICHIERS.add(f);
                }
            } catch (Exception e) {
                CitizenMondes.LOG.error("[Citizen Mondes] fichiers.json illisible", e);
            }
        }
    }

    private static void sauverIndex() {
        synchronized (FICHIERS) {
            try {
                Files.createDirectories(dossier);
                try (Writer w = Files.newBufferedWriter(index(), StandardCharsets.UTF_8)) {
                    GSON.toJson(FICHIERS, w);
                }
            } catch (Exception e) {
                CitizenMondes.LOG.error("[Citizen Mondes] ecriture de fichiers.json impossible", e);
            }
        }
    }

    private static Fichier parJeton(String jeton) {
        synchronized (FICHIERS) {
            for (Fichier f : FICHIERS) if (f.jeton.equals(jeton)) return f;
        }
        return null;
    }

    /**
     * Si l'adresse pointe vers un fichier du panel (/f/<jeton>/...), renvoie le fichier sur le disque :
     * le serveur n'a pas besoin de se telecharger lui-meme.
     */
    public static Path fichierLocal(String url) {
        if (dossier == null || url == null) return null;
        try {
            String chemin = URI.create(url.trim()).getPath();
            if (chemin == null || !chemin.startsWith("/f/")) return null;
            String[] parts = chemin.split("/");
            if (parts.length < 3) return null;
            Fichier f = parJeton(parts[2]);
            return f == null ? null : dossier.resolve(f.fichier);
        } catch (Exception e) {
            return null;
        }
    }

    private static void journal(String ligne) {
        String l = new SimpleDateFormat("HH:mm:ss").format(new Date()) + "  " + ligne;
        synchronized (JOURNAL) {
            JOURNAL.addFirst(l);
            while (JOURNAL.size() > 40) JOURNAL.removeLast();
        }
    }

    private static Consumer<Component> versJournal() {
        return c -> journal(c.getString().replace("[Mondes] ", ""));
    }

    // ------------------------------------------------------------------ HTTP

    private static void router(HttpExchange ex) {
        try {
            String chemin = ex.getRequestURI().getPath();
            String methode = ex.getRequestMethod();
            if (chemin.startsWith("/f/") && "GET".equals(methode)) {
                telechargement(ex, chemin);
                return;
            }
            if (chemin.equals("/") || chemin.equals("/index.html")) {
                page(ex);
                return;
            }
            if (chemin.equals("/api/connexion") && "POST".equals(methode)) {
                connexion(ex);
                return;
            }
            if (!chemin.startsWith("/api/")) {
                texte(ex, 404, "text/plain", "Introuvable");
                return;
            }
            if (!connecte(ex)) {
                json(ex, 401, erreurJson("Session expiree, reconnecte-toi."));
                return;
            }
            switch (chemin) {
                case "/api/deconnexion" -> {
                    String s = cookie(ex);
                    if (s != null) SESSIONS.remove(s);
                    json(ex, 200, new JsonObject());
                }
                case "/api/etat" -> etat(ex);
                case "/api/envoi" -> envoi(ex);
                case "/api/supprimer" -> supprimer(ex);
                case "/api/installer" -> installer(ex);
                case "/api/lien" -> lien(ex);
                case "/api/depot" -> installerDepot(ex);
                case "/api/depot-supprimer" -> supprimerDepot(ex);
                case "/api/save-monde" -> mondeDepuisSave(ex);
                case "/api/save-supprimer" -> supprimerSave(ex);
                default -> texte(ex, 404, "text/plain", "Introuvable");
            }
        } catch (Exception e) {
            CitizenMondes.LOG.error("[Citizen Mondes] erreur du panel web", e);
            try {
                json(ex, 500, erreurJson("Erreur serveur : " + SchemCommands.erreur(e)));
            } catch (Exception ignored) {
            }
        } finally {
            ex.close();
        }
    }

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> m = new HashMap<>();
        String q = ex.getRequestURI().getRawQuery();
        if (q == null) return m;
        for (String kv : q.split("&")) {
            int i = kv.indexOf('=');
            if (i <= 0) continue;
            m.put(URLDecoder.decode(kv.substring(0, i), StandardCharsets.UTF_8),
                    URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
        }
        return m;
    }

    private static String cookie(HttpExchange ex) {
        List<String> c = ex.getRequestHeaders().get("Cookie");
        if (c == null) return null;
        for (String ligne : c) {
            for (String part : ligne.split(";")) {
                String p = part.trim();
                if (p.startsWith("cm_session=")) return p.substring("cm_session=".length());
            }
        }
        return null;
    }

    private static boolean connecte(HttpExchange ex) {
        String s = cookie(ex);
        if (s == null) return false;
        Long fin = SESSIONS.get(s);
        if (fin == null || fin < System.currentTimeMillis()) {
            if (fin != null) SESSIONS.remove(s);
            return false;
        }
        return true;
    }

    private static void connexion(HttpExchange ex) throws IOException {
        JsonObject body;
        try (InputStream in = ex.getRequestBody()) {
            body = GSON.fromJson(new String(in.readNBytes(4096), StandardCharsets.UTF_8), JsonObject.class);
        } catch (Exception e) {
            body = null;
        }
        String mdp = body != null && body.has("mdp") ? body.get("mdp").getAsString() : "";
        boolean ok = MessageDigest.isEqual(mdp.getBytes(StandardCharsets.UTF_8),
                reglages.motDePasse.getBytes(StandardCharsets.UTF_8));
        if (!ok) {
            try {
                Thread.sleep(1200);
            } catch (InterruptedException ignored) {
            }
            json(ex, 403, erreurJson("Mot de passe incorrect."));
            return;
        }
        String jeton = HexFormat.of().formatHex(aleatoire(24));
        SESSIONS.put(jeton, System.currentTimeMillis() + SESSION_MS);
        ex.getResponseHeaders().add("Set-Cookie", "cm_session=" + jeton + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=43200");
        json(ex, 200, new JsonObject());
    }

    private static void page(HttpExchange ex) throws IOException {
        try (InputStream in = PanelWeb.class.getResourceAsStream("/web/mondes.html")) {
            if (in == null) {
                texte(ex, 500, "text/plain", "Page absente du mod");
                return;
            }
            byte[] b = in.readAllBytes();
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        }
    }

    private static void telechargement(HttpExchange ex, String chemin) throws IOException {
        String[] parts = chemin.split("/");
        Fichier f = parts.length >= 3 ? parJeton(parts[2]) : null;
        Path p = f == null ? null : dossier.resolve(f.fichier);
        if (p == null || !Files.isRegularFile(p)) {
            texte(ex, 404, "text/plain", "Fichier introuvable");
            return;
        }
        ex.getResponseHeaders().set("Content-Type", "application/octet-stream");
        ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + f.fichier + "\"");
        ex.sendResponseHeaders(200, Files.size(p));
        try (OutputStream os = ex.getResponseBody()) {
            Files.copy(p, os);
        }
    }

    private static String hote(HttpExchange ex) {
        String h = ex.getRequestHeaders().getFirst("Host");
        if (h == null || h.isBlank() || h.contains("\"") || h.contains("<")) h = reglages.adresse + ":" + reglages.port;
        return h;
    }

    private static void etat(HttpExchange ex) throws Exception {
        String base = "http://" + hote(ex);
        JsonObject o = new JsonObject();
        JsonArray fichiers = new JsonArray();
        synchronized (FICHIERS) {
            for (Fichier f : FICHIERS) {
                JsonObject j = new JsonObject();
                String url = base + "/f/" + f.jeton + "/" + f.fichier;
                j.addProperty("nom", f.nom);
                j.addProperty("type", f.type);
                j.addProperty("jeton", f.jeton);
                j.addProperty("taille", f.taille);
                j.addProperty("date", f.date);
                j.addProperty("format", f.format);
                j.addProperty("dimensions", f.dimensions);
                j.addProperty("lien", url);
                JsonArray cmds = new JsonArray();
                if ("map".equals(f.type)) {
                    cmds.add("/mondes lien map " + f.nom + " vide " + url);
                    cmds.add("/mondes lien map " + f.nom + " normal " + url);
                } else {
                    cmds.add("/mondes lien schem " + f.nom + " " + url);
                    cmds.add("/mondes lien monde " + f.nom + " " + url);
                }
                j.add("commandes", cmds);
                fichiers.add(j);
            }
        }
        o.add("fichiers", fichiers);

        MinecraftServer server = mc;
        JsonArray mondes = new JsonArray();
        JsonArray schems = new JsonArray();
        if (server != null) {
            List<String[]> l = server.submit(() -> {
                List<String[]> r = new ArrayList<>();
                if (MondeManager.store() != null) {
                    for (MondeConfig c : MondeManager.store().all()) {
                        ServerLevel lvl = MondeManager.resolve(server, c.nom);
                        r.add(new String[]{c.nom, c.type, lvl == null ? "ferme" : lvl.players().size() + " joueur(s)",
                                c.estPublic() ? "tous" : "admin"});
                    }
                }
                return r;
            }).get(5, TimeUnit.SECONDS);
            for (String[] m : l) {
                JsonObject j = new JsonObject();
                j.addProperty("nom", m[0]);
                j.addProperty("type", m[1]);
                j.addProperty("etat", m[2]);
                j.addProperty("acces", m[3]);
                mondes.add(j);
            }
            for (String n : SchemCommands.noms(server)) schems.add(n);
        }
        o.add("mondes", mondes);
        o.add("schematics", schems);
        JsonArray j = new JsonArray();
        synchronized (JOURNAL) {
            for (String l : JOURNAL) j.add(l);
        }
        o.add("journal", j);
        JsonArray taches = new JsonArray();
        synchronized (TACHES) {
            TACHES.removeIf(t -> t.fin > 0 && System.currentTimeMillis() - t.fin > 10 * 60_000);
            for (GrosseSave.Progression t : TACHES) {
                JsonObject x = new JsonObject();
                x.addProperty("nom", t.nom);
                x.addProperty("etape", t.etape);
                x.addProperty("octets", t.octets);
                x.addProperty("total", t.total);
                x.addProperty("duree", ((t.fin > 0 ? t.fin : System.currentTimeMillis()) - t.debut) / 1000);
                x.addProperty("fini", t.fin > 0);
                if (t.erreur != null) x.addProperty("erreur", t.erreur);
                taches.add(x);
            }
        }
        o.add("taches", taches);
        JsonArray dep = new JsonArray();
        if (depot != null && Files.isDirectory(depot)) {
            try (java.util.stream.Stream<Path> st = Files.list(depot)) {
                for (Path f : st.filter(Files::isRegularFile).sorted().toList()) {
                    String n = f.getFileName().toString();
                    String bas = n.toLowerCase(Locale.ROOT);
                    String type = (bas.endsWith(".zip") || bas.endsWith(".7z") || bas.endsWith(".tar.gz") || bas.endsWith(".tgz") || bas.endsWith(".tar")) ? "map"
                            : (bas.endsWith(".schem") || bas.endsWith(".litematic") || bas.endsWith(".nbt") || bas.endsWith(".schematic")) ? "schem" : null;
                    if (type == null) continue;
                    JsonObject x = new JsonObject();
                    x.addProperty("fichier", n);
                    x.addProperty("type", type);
                    x.addProperty("taille", Files.size(f));
                    x.addProperty("nom", n.replaceAll("(\\.tar)?\\.[^.]+$", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]+", "_"));
                    dep.add(x);
                }
            }
            o.addProperty("dossierDepot", depot.toString().replace('\\', '/'));
        }
        o.add("depot", dep);
        JsonArray sv = new JsonArray();
        if (server != null) {
            Path racineSaves = SchemCommands.saves(server);
            if (Files.isDirectory(racineSaves)) {
                List<String> installes = server.submit(() -> {
                    List<String> r = new ArrayList<>();
                    if (MondeManager.store() != null) for (MondeConfig c : MondeManager.store().all()) r.add(c.nom);
                    return r;
                }).get(5, TimeUnit.SECONDS);
                try (java.util.stream.Stream<Path> st = Files.list(racineSaves)) {
                    for (Path d : st.filter(Files::isDirectory).sorted().toList()) {
                        String n = d.getFileName().toString();
                        boolean enCours = false;
                        synchronized (TACHES) {
                            for (GrosseSave.Progression t : TACHES) if (t.fin == 0 && t.nom.equals(n)) enCours = true;
                        }
                        JsonObject x = new JsonObject();
                        x.addProperty("dossier", n);
                        x.addProperty("installe", installes.contains(n.toLowerCase(Locale.ROOT)));
                        x.addProperty("enCours", enCours);
                        sv.add(x);
                    }
                }
            }
            o.addProperty("dossierSaves", racineSaves.toString().replace('\\', '/'));
        }
        o.add("saves", sv);
        o.addProperty("types", String.join(",", Generators.TYPES));
        json(ex, 200, o);
    }

    private static void envoi(HttpExchange ex) throws Exception {
        if (!"PUT".equals(ex.getRequestMethod()) && !"POST".equals(ex.getRequestMethod())) {
            json(ex, 405, erreurJson("Methode non permise"));
            return;
        }
        Map<String, String> q = query(ex);
        String nom = q.getOrDefault("nom", "").toLowerCase(Locale.ROOT).trim();
        String type = q.getOrDefault("type", "");
        if (!SchemCommands.NOM.matcher(nom).matches()) {
            json(ex, 400, erreurJson("Nom invalide : lettres minuscules, chiffres, _ ou - (40 max)."));
            return;
        }
        if (!type.equals("map") && !type.equals("schem")) {
            json(ex, 400, erreurJson("Type invalide."));
            return;
        }
        Files.createDirectories(dossier);
        Path tmp = Files.createTempFile(dossier, "envoi-", ".tmp");
        Path definitif = tmp;
        try {
            long total = 0;
            byte[] buf = new byte[1 << 16];
            try (InputStream in = ex.getRequestBody(); OutputStream out = Files.newOutputStream(tmp)) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_ENVOI) throw new IOException("fichier trop gros");
                    out.write(buf, 0, n);
                }
            }
            if (total == 0) throw new IOException("fichier vide");

            Fichier f = new Fichier();
            f.nom = nom;
            f.type = type;
            f.taille = total;
            f.date = System.currentTimeMillis();
            if (type.equals("map")) {
                Archives.Type at = Archives.detecter(tmp);
                if (at == Archives.Type.INCONNU || at == Archives.Type.RAR) {
                    throw new IOException("une map doit etre envoyee en .zip, .7z ou .tar.gz");
                }
                f.fichier = nom + Archives.extension(at);
                f.format = Archives.extension(at).substring(1);
            } else {
                Path dezip = null;
                try {
                    if (Liens.estZip(tmp)) {
                        dezip = Liens.dezipper(tmp, SchemCommands.temp(mc));
                        Path s = Liens.trouverSchem(dezip);
                        if (s == null) throw new IOException("aucun .schem / .litematic / .nbt dans le zip");
                        definitif = Files.createTempFile(dossier, "envoi-", ".tmp");
                        Files.copy(s, definitif, StandardCopyOption.REPLACE_EXISTING);
                        Files.deleteIfExists(tmp);
                    }
                    Schematique sc = Schematique.lire(definitif, mc);
                    f.fichier = nom + sc.extension();
                    f.format = sc.format;
                    f.dimensions = sc.largeur + " x " + sc.hauteur + " x " + sc.longueur;
                    f.taille = Files.size(definitif);
                } finally {
                    Liens.supprimer(dezip);
                }
            }
            synchronized (FICHIERS) {
                Fichier ancien = null;
                for (Fichier x : FICHIERS) if (x.nom.equals(nom) && x.type.equals(type)) ancien = x;
                if (ancien != null) {
                    FICHIERS.remove(ancien);
                    Files.deleteIfExists(dossier.resolve(ancien.fichier));
                    f.jeton = ancien.jeton;
                } else {
                    f.jeton = HexFormat.of().formatHex(aleatoire(8));
                }
                Files.move(definitif, dossier.resolve(f.fichier), StandardCopyOption.REPLACE_EXISTING);
                FICHIERS.add(0, f);
            }
            sauverIndex();
            journal("Envoi de " + f.fichier + " (" + Math.max(1, f.taille >> 20) + " Mo)");
            json(ex, 200, new JsonObject());
        } catch (Exception e) {
            Files.deleteIfExists(tmp);
            if (definitif != tmp) Files.deleteIfExists(definitif);
            json(ex, 400, erreurJson(SchemCommands.erreur(e)));
        }
    }

    private static void supprimer(HttpExchange ex) throws IOException {
        Fichier f = parJeton(query(ex).getOrDefault("jeton", ""));
        if (f == null) {
            json(ex, 404, erreurJson("Fichier introuvable."));
            return;
        }
        synchronized (FICHIERS) {
            FICHIERS.remove(f);
        }
        Files.deleteIfExists(dossier.resolve(f.fichier));
        sauverIndex();
        journal("Fichier " + f.fichier + " supprime");
        json(ex, 200, new JsonObject());
    }

    /** Installation directe : schematic dans la bibliotheque, ou map en nouveau monde. */
    private static void installer(HttpExchange ex) throws Exception {
        Map<String, String> q = query(ex);
        Fichier f = parJeton(q.getOrDefault("jeton", ""));
        MinecraftServer server = mc;
        if (f == null || server == null) {
            json(ex, 404, erreurJson("Fichier introuvable."));
            return;
        }
        Path p = dossier.resolve(f.fichier);
        String nom = q.getOrDefault("nom", f.nom).toLowerCase(Locale.ROOT).trim();
        Consumer<Component> msg = versJournal();
        if ("map".equals(f.type)) {
            String type = q.getOrDefault("generation", "vide");
            String pb = server.submit(() -> SchemCommands.verifierNouveauMonde(server, nom, type)).get(5, TimeUnit.SECONDS);
            if (pb == null) pb = SchemCommands.verifierSave(server, nom);
            if (pb != null) {
                json(ex, 400, erreurJson(pb));
                return;
            }
            journal("Installation de la map " + f.nom + " dans le monde " + nom + "...");
            SchemCommands.async("panel-map", () -> {
                try {
                    SchemCommands.importerZip(server, nom, type, p, false, msg);
                } catch (Throwable e) {
                    msg.accept(Msg.err("Import echoue : " + SchemCommands.erreur(e)));
                }
            });
        } else {
            if (!SchemCommands.NOM.matcher(nom).matches()) {
                json(ex, 400, erreurJson("Nom invalide."));
                return;
            }
            journal("Ajout du schematic " + nom + " en jeu...");
            SchemCommands.async("panel-schem", () -> {
                try {
                    SchemCommands.rangerSchem(server, nom, p, msg);
                    msg.accept(Msg.info("En jeu : /mondes schem coller " + nom));
                } catch (Throwable e) {
                    msg.accept(Msg.err("Ajout echoue : " + SchemCommands.erreur(e)));
                }
            });
        }
        json(ex, 200, new JsonObject());
    }

    /** Installation d'une save depuis un lien, sans limite de taille. */
    private static void lien(HttpExchange ex) throws Exception {
        Map<String, String> q = query(ex);
        MinecraftServer server = mc;
        String url = q.getOrDefault("url", "").trim();
        String nom = q.getOrDefault("nom", "").toLowerCase(Locale.ROOT).trim();
        String type = q.getOrDefault("generation", "vide");
        if (server == null) {
            json(ex, 503, erreurJson("Le serveur n'est pas pret."));
            return;
        }
        try {
            Liens.normaliser(url);
        } catch (IllegalArgumentException e) {
            json(ex, 400, erreurJson("Lien invalide : " + e.getMessage()));
            return;
        }
        boolean creer = !"0".equals(q.getOrDefault("creer", "1"));
        String pb = creer ? server.submit(() -> SchemCommands.verifierNouveauMonde(server, nom, type)).get(5, TimeUnit.SECONDS) : null;
        if (pb == null) pb = SchemCommands.verifierSave(server, nom);
        if (pb != null) {
            json(ex, 400, erreurJson(pb));
            return;
        }
        synchronized (TACHES) {
            for (GrosseSave.Progression t : TACHES) {
                if (t.fin == 0 && t.nom.equals(nom)) {
                    json(ex, 400, erreurJson("Une installation du monde " + nom + " est deja en cours."));
                    return;
                }
            }
        }
        GrosseSave.Progression prog = new GrosseSave.Progression(nom);
        synchronized (TACHES) {
            TACHES.add(0, prog);
        }
        journal("Installation de la save " + nom + " depuis un lien...");
        SchemCommands.async("save-" + nom, () -> GrosseSave.installer(server, url, nom, type, creer, versJournal(), prog));
        json(ex, 200, new JsonObject());
    }

    private static Path fichierDepot(String nom) {
        if (depot == null || nom == null || nom.isBlank() || nom.contains("/") || nom.contains("\\") || nom.contains("..")) return null;
        Path p = depot.resolve(nom);
        return Files.isRegularFile(p) ? p : null;
    }

    /** Installe un fichier depose par FTP dans le dossier depot. */
    private static void installerDepot(HttpExchange ex) throws Exception {
        Map<String, String> q = query(ex);
        MinecraftServer server = mc;
        Path p = fichierDepot(q.get("fichier"));
        if (p == null || server == null) {
            json(ex, 404, erreurJson("Fichier introuvable dans le dossier depot."));
            return;
        }
        String nom = q.getOrDefault("nom", "").toLowerCase(Locale.ROOT).trim();
        Consumer<Component> msg = versJournal();
        String bas = p.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!(bas.endsWith(".schem") || bas.endsWith(".litematic") || bas.endsWith(".nbt") || bas.endsWith(".schematic"))) {
            String type = q.getOrDefault("generation", "vide");
            boolean creer = !"0".equals(q.getOrDefault("creer", "1"));
            String pb = creer ? server.submit(() -> SchemCommands.verifierNouveauMonde(server, nom, type)).get(5, TimeUnit.SECONDS) : null;
            if (pb == null) pb = SchemCommands.verifierSave(server, nom);
            if (pb != null) {
                json(ex, 400, erreurJson(pb));
                return;
            }
            GrosseSave.Progression prog = new GrosseSave.Progression(nom);
            prog.etape = "Decompression de " + p.getFileName();
            prog.total = Files.size(p);
            synchronized (TACHES) {
                TACHES.add(0, prog);
            }
            journal("Installation de " + p.getFileName() + " dans le monde " + nom + "...");
            SchemCommands.async("depot-" + nom, () -> {
                try {
                    SchemCommands.importerZip(server, nom, type, p, false, creer, c -> {
                        msg.accept(c);
                        String t = c.getString();
                        if (t.contains("importee") || (!creer && t.contains("decompressee"))) {
                            prog.etape = "Termine";
                            prog.octets = prog.total;
                            prog.fin = System.currentTimeMillis();
                        } else if (t.contains("echoue")) {
                            prog.etape = "Echec";
                            prog.erreur = t.replace("[Mondes] ", "");
                            prog.fin = System.currentTimeMillis();
                        }
                    });
                    if (prog.fin == 0) prog.etape = "Creation du monde";
                } catch (Throwable e) {
                    prog.etape = "Echec";
                    prog.erreur = SchemCommands.erreur(e);
                    prog.fin = System.currentTimeMillis();
                    msg.accept(Msg.err("Import echoue : " + SchemCommands.erreur(e)));
                }
            });
        } else {
            if (!SchemCommands.NOM.matcher(nom).matches()) {
                json(ex, 400, erreurJson("Nom invalide."));
                return;
            }
            journal("Ajout de " + p.getFileName() + " en jeu sous le nom " + nom + "...");
            SchemCommands.async("depot-schem", () -> {
                try {
                    SchemCommands.rangerSchem(server, nom, p, msg);
                    msg.accept(Msg.info("En jeu : /mondes schem coller " + nom));
                } catch (Throwable e) {
                    msg.accept(Msg.err("Ajout echoue : " + SchemCommands.erreur(e)));
                }
            });
        }
        json(ex, 200, new JsonObject());
    }

    private static Path dossierSave(MinecraftServer server, String nom) {
        if (server == null || nom == null || nom.isBlank() || nom.contains("/") || nom.contains("\\") || nom.contains("..")) return null;
        Path p = SchemCommands.saves(server).resolve(nom);
        return Files.isDirectory(p) ? p : null;
    }

    /** Cree un monde a partir d'une save deja dezippee dans save/ (par le panel ou envoyee par FTP). */
    private static void mondeDepuisSave(HttpExchange ex) throws Exception {
        Map<String, String> q = query(ex);
        MinecraftServer server = mc;
        Path d = dossierSave(server, q.get("dossier"));
        if (d == null) {
            json(ex, 404, erreurJson("Dossier introuvable dans save/."));
            return;
        }
        String nom = q.getOrDefault("nom", "").toLowerCase(Locale.ROOT).trim();
        String type = q.getOrDefault("generation", "vide");
        String pb = server.submit(() -> SchemCommands.verifierNouveauMonde(server, nom, type)).get(5, TimeUnit.SECONDS);
        if (pb != null) {
            json(ex, 400, erreurJson(pb));
            return;
        }
        Path monde = Liens.trouverMonde(d);
        if (monde == null) {
            json(ex, 400, erreurJson("Aucun dossier 'region' dans save/" + d.getFileName() + " : ce n'est pas un monde Minecraft Java."));
            return;
        }
        journal("Creation du monde " + nom + " depuis save/" + d.getFileName() + "...");
        SchemCommands.creerDepuisSave(server, nom, type, monde, versJournal());
        json(ex, 200, new JsonObject());
    }

    private static void supprimerSave(HttpExchange ex) throws Exception {
        MinecraftServer server = mc;
        Path d = dossierSave(server, query(ex).get("dossier"));
        if (d == null) {
            json(ex, 404, erreurJson("Dossier introuvable."));
            return;
        }
        String n = d.getFileName().toString();
        synchronized (TACHES) {
            for (GrosseSave.Progression t : TACHES) {
                if (t.fin == 0 && t.nom.equals(n)) {
                    json(ex, 400, erreurJson("Une installation utilise encore ce dossier."));
                    return;
                }
            }
        }
        journal("Suppression de save/" + n + "...");
        SchemCommands.async("suppr-save", () -> {
            Liens.supprimer(d);
            journal("save/" + n + " supprime (les mondes deja crees ne bougent pas)");
        });
        json(ex, 200, new JsonObject());
    }

    private static void supprimerDepot(HttpExchange ex) throws IOException {
        Path p = fichierDepot(query(ex).get("fichier"));
        if (p == null) {
            json(ex, 404, erreurJson("Fichier introuvable."));
            return;
        }
        Files.delete(p);
        journal("Fichier " + p.getFileName() + " supprime du dossier depot");
        json(ex, 200, new JsonObject());
    }

    private static JsonObject erreurJson(String m) {
        JsonObject o = new JsonObject();
        o.addProperty("erreur", m);
        return o;
    }

    private static void json(HttpExchange ex, int code, JsonObject o) throws IOException {
        texte(ex, code, "application/json; charset=utf-8", GSON.toJson(o));
    }

    private static void texte(HttpExchange ex, int code, String type, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }

    // ------------------------------------------------------------------ commande /mondes panel

    static LiteralArgumentBuilder<CommandSourceStack> commande() {
        return Commands.literal("panel").requires(s -> s.hasPermission(2))
                .executes(c -> {
                    CommandSourceStack s = c.getSource();
                    if (reglages == null) {
                        s.sendFailure(Msg.err("Le serveur n'a pas fini de demarrer."));
                        return 0;
                    }
                    String url = "http://" + reglages.adresse + ":" + reglages.port;
                    String mdp = reglages.motDePasse;
                    boolean ouvert = http != null;
                    s.sendSuccess(() -> Msg.info("Panel des maps : ")
                            .append(Component.literal(url).withStyle(Style.EMPTY.withColor(ChatFormatting.AQUA).withUnderlined(true)
                                    .withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url))
                                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Ouvrir le panel")))))
                            .append(Component.literal("\nMot de passe : ").withStyle(ChatFormatting.YELLOW))
                            .append(Component.literal(mdp).withStyle(Style.EMPTY.withColor(ChatFormatting.WHITE)
                                    .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, mdp))
                                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Cliquer pour copier")))))
                            .append(Component.literal(ouvert ? "" : "\n(Panel ferme : port indisponible ou desactive dans panel.json)")
                                    .withStyle(ChatFormatting.RED)), false);
                    return 1;
                })
                .then(Commands.literal("motdepasse")
                        .then(Commands.argument("mdp", StringArgumentType.word())
                                .executes(c -> {
                                    CommandSourceStack s = c.getSource();
                                    String m = StringArgumentType.getString(c, "mdp");
                                    if (reglages == null || m.length() < 4) {
                                        s.sendFailure(Msg.err("Mot de passe trop court (4 caracteres minimum)."));
                                        return 0;
                                    }
                                    reglages.motDePasse = m;
                                    sauverReglages(s.getServer());
                                    SESSIONS.clear();
                                    s.sendSuccess(() -> Msg.ok("Mot de passe du panel change."), true);
                                    return 1;
                                })));
    }
}
