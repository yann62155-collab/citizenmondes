package fr.citizen.mondes;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Telechargement de maps et de schematics depuis un lien (Google Drive, Dropbox, Discord, GitHub, lien direct). */
public final class Liens {
    public static final long MAX_SCHEM = 256L * 1024 * 1024;
    public static final long MAX_MAP = 2L * 1024 * 1024 * 1024;
    private static final long MAX_DEZIP = 8L * 1024 * 1024 * 1024;

    private static final Pattern DRIVE_FILE = Pattern.compile("drive\\.google\\.com/file/d/([A-Za-z0-9_-]+)");
    private static final Pattern DRIVE_ID = Pattern.compile("[?&]id=([A-Za-z0-9_-]+)");

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .connectTimeout(Duration.ofSeconds(20))
            .build();

    private Liens() {}

    /** Transforme un lien de partage en lien de telechargement direct. */
    public static String normaliser(String brut) {
        String url = brut.trim();
        if (url.startsWith("<") && url.endsWith(">")) url = url.substring(1, url.length() - 1);
        String bas = url.toLowerCase(Locale.ROOT);
        if (bas.startsWith("ftp://")) return url;
        if (bas.startsWith("ftps://") || bas.startsWith("sftp://")) {
            throw new IllegalArgumentException("seuls les liens ftp:// sont acceptes (pas sftp ni ftps)");
        }
        if (!bas.startsWith("http://") && !bas.startsWith("https://")) {
            throw new IllegalArgumentException("le lien doit commencer par http://, https:// ou ftp://");
        }
        if (bas.contains("mediafire.com")) {
            throw new IllegalArgumentException("MediaFire ne donne pas de lien direct. Utilise Google Drive, Dropbox, Discord, GitHub ou un lien direct.");
        }
        if (bas.contains("drive.google.com")) {
            Matcher m = DRIVE_FILE.matcher(url);
            String id = m.find() ? m.group(1) : null;
            if (id == null) {
                Matcher m2 = DRIVE_ID.matcher(url);
                if (m2.find()) id = m2.group(1);
            }
            if (id == null) throw new IllegalArgumentException("lien Google Drive non reconnu");
            return "https://drive.usercontent.google.com/download?id=" + id + "&export=download&confirm=t";
        }
        if (bas.contains("dropbox.com")) {
            if (url.contains("dl=0")) return url.replace("dl=0", "dl=1");
            if (!url.contains("dl=1") && !url.contains("raw=1")) return url + (url.contains("?") ? "&" : "?") + "dl=1";
            return url;
        }
        if (bas.contains("github.com/") && url.contains("/blob/")) {
            return url.replace("/blob/", "/raw/");
        }
        return url;
    }

    /** Ouvre le lien et verifie qu'il donne bien un fichier (bloquant). */
    public static HttpResponse<InputStream> ouvrir(String lien) throws Exception {
        String url = normaliser(lien);
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .header("User-Agent", "Mozilla/5.0 (CitizenMondes)")
                .timeout(Duration.ofMinutes(5))
                .GET().build();
        HttpResponse<InputStream> rep = HTTP.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (rep.statusCode() / 100 != 2) {
            rep.body().close();
            throw new IOException("le site a repondu " + rep.statusCode() + " (lien prive, expire ou introuvable ?)");
        }
        String type = rep.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
        if (type.startsWith("text/html")) {
            rep.body().close();
            throw new IOException("le lien ouvre une page web et pas un fichier. Partage le fichier en public ou donne un lien direct.");
        }
        return rep;
    }

    /** Taille annoncee par le site, ou -1. */
    public static long taille(HttpResponse<?> rep) {
        try {
            return Long.parseLong(rep.headers().firstValue("Content-Length").orElse("-1"));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Flux d'un fichier distant et sa taille annoncee (-1 si inconnue). */
    public record Flux(InputStream in, long taille) {}

    /** Ouvre un lien http(s) ou ftp:// (ftp://utilisateur:motdepasse@hote:port/chemin/save.zip). */
    public static Flux ouvrirFlux(String lien) throws Exception {
        String url = normaliser(lien);
        if (url.toLowerCase(Locale.ROOT).startsWith("ftp://")) {
            java.net.URLConnection c = URI.create(url).toURL().openConnection();
            c.setConnectTimeout(20_000);
            c.setReadTimeout(180_000);
            try {
                InputStream in = c.getInputStream();
                return new Flux(in, c.getContentLengthLong());
            } catch (IOException e) {
                throw new IOException("connexion FTP impossible (" + SchemCommands.erreur(e)
                        + "). Verifie l'adresse, l'identifiant, le mot de passe et le chemin du fichier.");
            }
        }
        HttpResponse<InputStream> rep = ouvrir(url);
        return new Flux(rep.body(), taille(rep));
    }

    /** Telecharge le lien dans un fichier temporaire (bloquant : a appeler hors du thread serveur). */
    public static Path telecharger(String lien, long max, Path dossierTemp) throws Exception {
        Flux flux = ouvrirFlux(lien);
        try (InputStream in = flux.in()) {
            if (flux.taille() > max) throw new IOException("fichier trop gros (max " + (max >> 20) + " Mo)");
            Files.createDirectories(dossierTemp);
            Path f = Files.createTempFile(dossierTemp, "dl-", ".bin");
            long total = 0;
            byte[] buf = new byte[1 << 16];
            try (OutputStream out = Files.newOutputStream(f)) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > max) throw new IOException("fichier trop gros (max " + (max >> 20) + " Mo)");
                    out.write(buf, 0, n);
                }
            } catch (Exception e) {
                Files.deleteIfExists(f);
                throw e;
            }
            if (total == 0) {
                Files.deleteIfExists(f);
                throw new IOException("fichier vide");
            }
            return f;
        }
    }

    public static boolean estZip(Path f) throws IOException {
        try (InputStream in = Files.newInputStream(f)) {
            byte[] b = in.readNBytes(4);
            return b.length == 4 && b[0] == 'P' && b[1] == 'K' && b[2] == 3 && b[3] == 4;
        }
    }

    /** Dezippe en se protegeant des chemins malveillants (../). */
    public static Path dezipper(Path zip, Path dossierTemp) throws IOException {
        return dezipper(zip, dossierTemp, MAX_DEZIP);
    }

    public static Path dezipper(Path zip, Path dossierTemp, long max) throws IOException {
        Files.createDirectories(dossierTemp);
        Path dest = Files.createTempDirectory(dossierTemp, "zip-").toAbsolutePath().normalize();
        long total = 0;
        byte[] buf = new byte[1 << 16];
        try (ZipInputStream zin = new ZipInputStream(Files.newInputStream(zip))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                Path out = dest.resolve(e.getName().replace('\\', '/').replaceFirst("^/+", "")).normalize();
                if (!out.startsWith(dest)) throw new IOException("zip invalide (chemin " + e.getName() + ")");
                if (e.isDirectory()) {
                    Files.createDirectories(out);
                    continue;
                }
                Files.createDirectories(out.getParent());
                try (OutputStream os = Files.newOutputStream(out)) {
                    int n;
                    while ((n = zin.read(buf)) > 0) {
                        total += n;
                        if (total > max) throw new IOException("zip trop gros une fois decompresse");
                        os.write(buf, 0, n);
                    }
                }
            }
        }
        return dest;
    }

    /** Trouve le dossier de monde (celui qui contient region/) le plus proche de la racine. */
    public static Path trouverMonde(Path racine) throws IOException {
        try (Stream<Path> s = Files.walk(racine, 6)) {
            return s.filter(p -> Files.isDirectory(p) && p.getFileName() != null
                            && p.getFileName().toString().equals("region")
                            && !racine.relativize(p).toString().contains("DIM"))
                    .min(Comparator.comparingInt(Path::getNameCount))
                    .map(Path::getParent)
                    .orElse(null);
        }
    }

    /** Trouve un fichier schematic dans un dossier dezippe. */
    public static Path trouverSchem(Path racine) throws IOException {
        try (Stream<Path> s = Files.walk(racine, 6)) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return List.of(".schem", ".schematic", ".litematic", ".nbt").stream().anyMatch(n::endsWith);
                    })
                    .findFirst().orElse(null);
        }
    }

    public static void supprimer(Path p) {
        if (p == null) return;
        try {
            MondeManager.deleteFolder(p);
        } catch (Exception e) {
            CitizenMondes.LOG.warn("[Citizen Mondes] nettoyage impossible de {}", p);
        }
    }
}
