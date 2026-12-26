package fr.citizen.mondes;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;

import java.io.BufferedInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Installation d'une save (monde Minecraft en .zip) depuis un lien, sans limite de taille.
 * Le zip est decompresse pendant le telechargement : il n'est jamais stocke en entier sur le disque.
 */
public final class GrosseSave {
    private GrosseSave() {}

    /** Avancement visible sur le panel. */
    public static final class Progression {
        public final String nom;
        public final long debut = System.currentTimeMillis();
        public volatile String etape = "Connexion au lien...";
        public volatile long octets = 0;
        public volatile long total = -1;
        public volatile long fin = 0;
        public volatile String erreur = null;

        Progression(String nom) {
            this.nom = nom;
        }
    }

    private static final class Compteur extends FilterInputStream {
        private final Progression prog;

        Compteur(InputStream in, Progression prog) {
            super(in);
            this.prog = prog;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) prog.octets++;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) prog.octets += n;
            return n;
        }
    }

    public static String taille(long o) {
        if (o < 0) return "?";
        if (o >= 1L << 30) return String.format(java.util.Locale.FRANCE, "%.1f Go", o / (double) (1L << 30));
        if (o >= 1L << 20) return String.format(java.util.Locale.FRANCE, "%.1f Mo", o / (double) (1L << 20));
        return Math.max(1, o >> 10) + " Ko";
    }

    /**
     * Telecharge + dezippe + cree le monde. Bloquant : a lancer dans un thread a part.
     * msg recoit les messages a afficher, prog l'avancement.
     */
    public static void installer(MinecraftServer server, String lien, String nom, String type,
                                 Consumer<Component> msg, Progression prog) {
        Path temp = SchemCommands.temp(server);
        Path dest = null;
        Thread suivi = null;
        try {
            Files.createDirectories(temp);
            dest = Files.createTempDirectory(temp, "save-").toAbsolutePath().normalize();
            HttpResponse<InputStream> rep = Liens.ouvrir(lien);
            prog.total = Liens.taille(rep);
            long libre = Files.getFileStore(temp).getUsableSpace();
            if (prog.total > 0 && libre < prog.total) {
                rep.body().close();
                throw new IOException("espace disque insuffisant sur le serveur : il faut au moins " + taille(prog.total)
                        + ", il reste " + taille(libre));
            }
            msg.accept(Msg.info("Telechargement et decompression de la save" + (prog.total > 0 ? " (" + taille(prog.total) + ")" : "") + "..."));
            prog.etape = "Telechargement et decompression";

            suivi = new Thread(() -> {
                try {
                    while (true) {
                        Thread.sleep(15_000);
                        String pct = prog.total > 0 ? " (" + (100 * prog.octets / prog.total) + " %)" : "";
                        msg.accept(Msg.info(prog.nom + " : " + taille(prog.octets) + (prog.total > 0 ? " / " + taille(prog.total) : "") + pct));
                    }
                } catch (InterruptedException ignored) {
                }
            }, "CitizenMondes-suivi");
            suivi.setDaemon(true);
            suivi.start();

            int fichiers;
            try (InputStream in = rep.body()) {
                fichiers = extraireFlux(new BufferedInputStream(new Compteur(in, prog), 1 << 20), dest);
            } catch (ZipException ze) {
                // Certains zip (entrees "stockees" avec descripteur) ne se lisent pas en flux : on telecharge puis on lit
                if (ze.getMessage() == null || !ze.getMessage().contains("EXT descriptor")) throw ze;
                msg.accept(Msg.info("Ce zip doit etre telecharge en entier avant d'etre ouvert, on recommence..."));
                Liens.supprimer(dest);
                dest = Files.createTempDirectory(temp, "save-").toAbsolutePath().normalize();
                prog.octets = 0;
                prog.etape = "Telechargement";
                Path zip = Liens.telecharger(lien, Long.MAX_VALUE, temp);
                try {
                    prog.etape = "Decompression";
                    fichiers = extraireFichier(zip, dest);
                } finally {
                    Liens.supprimer(zip);
                }
            }
            if (fichiers == 0) throw new IOException("le lien ne donne pas un .zip (ou le zip est vide). Les .rar et .7z ne sont pas acceptes.");

            prog.etape = "Recherche du monde dans la save";
            Path monde = Liens.trouverMonde(dest);
            if (monde == null) throw new IOException("aucun dossier 'region' dans la save (map Bedrock ou zip incomplet ?)");

            prog.etape = "Creation du monde";
            Path aNettoyer = dest;
            dest = null; // le nettoyage se fera apres l'import
            MondeManager.importer(server, nom, type, monde, true, erreur -> {
                SchemCommands.async("nettoyage", () -> Liens.supprimer(aNettoyer));
                if (erreur == null) {
                    prog.etape = "Termine";
                    msg.accept(Msg.ok("Save installee dans le monde " + nom + " ! En jeu : /mondes aller " + nom));
                } else {
                    prog.etape = "Echec";
                    prog.erreur = erreur;
                    msg.accept(Msg.err("Import echoue : " + erreur));
                }
                prog.fin = System.currentTimeMillis();
            });
        } catch (Throwable e) {
            CitizenMondes.LOG.error("[Citizen Mondes] installation de save par lien echouee", e);
            String m = SchemCommands.erreur(e);
            if (m.contains("No space left")) m = "plus de place sur le disque du serveur";
            prog.etape = "Echec";
            prog.erreur = m;
            prog.fin = System.currentTimeMillis();
            msg.accept(Msg.err("Installation echouee : " + m));
            Liens.supprimer(dest);
        } finally {
            if (suivi != null) suivi.interrupt();
        }
    }

    private static Path sortie(Path dest, String nomEntree) throws IOException {
        Path out = dest.resolve(nomEntree.replace('\\', '/').replaceFirst("^/+", "")).normalize();
        if (!out.startsWith(dest)) throw new IOException("zip invalide (chemin " + nomEntree + ")");
        return out;
    }

    private static int extraireFlux(InputStream in, Path dest) throws IOException {
        int n = 0;
        byte[] buf = new byte[1 << 16];
        try (ZipInputStream zin = new ZipInputStream(in)) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                Path out = sortie(dest, e.getName());
                if (e.isDirectory()) {
                    Files.createDirectories(out);
                    continue;
                }
                Files.createDirectories(out.getParent());
                try (OutputStream os = Files.newOutputStream(out)) {
                    int r;
                    while ((r = zin.read(buf)) > 0) os.write(buf, 0, r);
                }
                n++;
            }
        }
        return n;
    }

    private static int extraireFichier(Path zip, Path dest) throws IOException {
        int n = 0;
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                Path out = sortie(dest, e.getName());
                if (e.isDirectory()) {
                    Files.createDirectories(out);
                    continue;
                }
                Files.createDirectories(out.getParent());
                try (InputStream is = zf.getInputStream(e)) {
                    Files.copy(is, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                n++;
            }
        }
        return n;
    }
}
