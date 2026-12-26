package fr.citizen.mondes;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;

import java.io.BufferedInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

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
    public static void installer(MinecraftServer server, String lien, String nom, String type, boolean creerMonde,
                                 Consumer<Component> msg, Progression prog) {
        Path temp = SchemCommands.temp(server);
        Path dest = null;
        Thread suivi = null;
        try {
            Files.createDirectories(temp);
            Path cible = SchemCommands.saves(server).resolve(nom);
            if (Files.exists(cible)) throw new IOException("le dossier save/" + nom + " existe deja");
            Files.createDirectories(cible);
            dest = cible.toAbsolutePath().normalize();
            Liens.Flux flux = Liens.ouvrirFlux(lien);
            prog.total = flux.taille();
            long libre = Files.getFileStore(temp).getUsableSpace();
            if (prog.total > 0 && libre < prog.total) {
                flux.in().close();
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
            try (InputStream brut = flux.in()) {
                BufferedInputStream in = new BufferedInputStream(new Compteur(brut, prog), 1 << 20);
                in.mark(1024);
                byte[] tete = new byte[512];
                int lu = in.readNBytes(tete, 0, tete.length);
                in.reset();
                Archives.Type format = Archives.detecter(tete, lu);
                if (format == Archives.Type.SEPTZ) {
                    // le 7z se lit seulement depuis un fichier complet
                    prog.etape = "Telechargement (7z)";
                    Path f = Files.createTempFile(temp, "save-", ".7z");
                    try {
                        Files.copy(in, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        prog.etape = "Decompression du 7z";
                        fichiers = Archives.extraire(f, dest);
                    } finally {
                        Files.deleteIfExists(f);
                    }
                } else {
                    fichiers = Archives.extraireFlux(in, dest, format);
                }
            }
            if (fichiers == 0) throw new IOException("l'archive est vide");
            msg.accept(Msg.ok("Save decompressee dans le dossier save/" + nom + " (" + fichiers + " fichiers)."));
            if (!creerMonde) {
                prog.etape = "Termine (dezippee dans save/" + nom + ")";
                prog.fin = System.currentTimeMillis();
                return;
            }

            prog.etape = "Recherche du monde dans la save";
            Path monde = Liens.trouverMonde(dest);
            if (monde == null) throw new IOException("aucun dossier 'region' dans la save (map Bedrock ou zip incomplet ?)");

            prog.etape = "Creation du monde";
            dest = null; // la save reste dans save/
            MondeManager.importer(server, nom, type, monde, false, erreur -> {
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



}
