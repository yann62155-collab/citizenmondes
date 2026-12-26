package fr.citizen.mondes;

import org.apache.commons.compress.archivers.ArchiveEntry;
import org.apache.commons.compress.archivers.ArchiveInputStream;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Enumeration;

/**
 * Lecture des archives de maps : .zip (y compris Deflate64, le format des gros zip faits par Windows),
 * .7z, .tar.gz / .tgz et .tar.
 */
public final class Archives {
    public enum Type { ZIP, SEPTZ, TARGZ, TAR, RAR, INCONNU }

    private Archives() {}

    public static Type detecter(byte[] b, int n) {
        if (n >= 4 && b[0] == 'P' && b[1] == 'K' && (b[2] == 3 || b[2] == 5 || b[2] == 7) ) return Type.ZIP;
        if (n >= 6 && b[0] == '7' && b[1] == 'z' && (b[2] & 0xFF) == 0xBC && (b[3] & 0xFF) == 0xAF) return Type.SEPTZ;
        if (n >= 2 && (b[0] & 0xFF) == 0x1F && (b[1] & 0xFF) == 0x8B) return Type.TARGZ;
        if (n >= 4 && b[0] == 'R' && b[1] == 'a' && b[2] == 'r' && b[3] == '!') return Type.RAR;
        if (n >= 262 && b[257] == 'u' && b[258] == 's' && b[259] == 't' && b[260] == 'a' && b[261] == 'r') return Type.TAR;
        return Type.INCONNU;
    }

    public static Type detecter(Path f) throws IOException {
        try (InputStream in = Files.newInputStream(f)) {
            byte[] b = new byte[512];
            int n = in.readNBytes(b, 0, b.length);
            return detecter(b, n);
        }
    }

    public static boolean estArchive(Path f) throws IOException {
        Type t = detecter(f);
        return t != Type.INCONNU && t != Type.RAR;
    }

    public static String extension(Type t) {
        return switch (t) {
            case SEPTZ -> ".7z";
            case TARGZ -> ".tar.gz";
            case TAR -> ".tar";
            default -> ".zip";
        };
    }

    private static IOException nonSupporte(Type t) {
        if (t == Type.RAR) return new IOException("les .rar ne sont pas acceptes : recompresse la save en .zip ou .7z");
        return new IOException("ce n'est pas une archive acceptee (.zip, .7z, .tar.gz ou .tar)");
    }

    private static Path sortie(Path dest, String nomEntree) throws IOException {
        Path out = dest.resolve(nomEntree.replace('\\', '/').replaceFirst("^/+", "")).normalize();
        if (!out.startsWith(dest)) throw new IOException("archive invalide (chemin " + nomEntree + ")");
        return out;
    }

    /** Extrait une archive deja sur le disque. @return nombre de fichiers extraits */
    public static int extraire(Path archive, Path dest) throws IOException {
        dest = dest.toAbsolutePath().normalize();
        Type t = detecter(archive);
        switch (t) {
            case ZIP -> {
                int n = 0;
                try (ZipFile zf = new ZipFile(archive.toFile())) {
                    Enumeration<ZipArchiveEntry> en = zf.getEntries();
                    while (en.hasMoreElements()) {
                        ZipArchiveEntry e = en.nextElement();
                        Path out = sortie(dest, e.getName());
                        if (e.isDirectory()) {
                            Files.createDirectories(out);
                            continue;
                        }
                        if (!zf.canReadEntryData(e)) throw new IOException("compression non geree dans le zip (" + e.getName() + ")");
                        Files.createDirectories(out.getParent());
                        try (InputStream is = zf.getInputStream(e)) {
                            Files.copy(is, out, StandardCopyOption.REPLACE_EXISTING);
                        }
                        n++;
                    }
                }
                return n;
            }
            case SEPTZ -> {
                int n = 0;
                byte[] buf = new byte[1 << 16];
                try (SevenZFile z = new SevenZFile(archive.toFile())) {
                    SevenZArchiveEntry e;
                    while ((e = z.getNextEntry()) != null) {
                        Path out = sortie(dest, e.getName());
                        if (e.isDirectory()) {
                            Files.createDirectories(out);
                            continue;
                        }
                        Files.createDirectories(out.getParent());
                        try (OutputStream os = Files.newOutputStream(out)) {
                            int r;
                            while ((r = z.read(buf)) > 0) os.write(buf, 0, r);
                        }
                        n++;
                    }
                }
                return n;
            }
            case TARGZ, TAR -> {
                try (InputStream in = new BufferedInputStream(Files.newInputStream(archive), 1 << 20)) {
                    return extraireFlux(in, dest, t);
                }
            }
            default -> throw nonSupporte(t);
        }
    }

    /**
     * Extrait une archive lue en flux (telechargement). Le .7z ne se lit pas en flux :
     * dans ce cas BesoinFichier est levee et il faut d'abord enregistrer le fichier.
     */
    public static int extraireFlux(InputStream in, Path dest, Type t) throws IOException {
        dest = dest.toAbsolutePath().normalize();
        ArchiveInputStream<? extends ArchiveEntry> ain = switch (t) {
            case ZIP -> new ZipArchiveInputStream(in, "UTF8", true, true);
            case TARGZ -> new TarArchiveInputStream(new GzipCompressorInputStream(in, true));
            case TAR -> new TarArchiveInputStream(in);
            case SEPTZ -> throw new BesoinFichier();
            default -> throw nonSupporte(t);
        };
        int n = 0;
        byte[] buf = new byte[1 << 16];
        try (ain) {
            ArchiveEntry e;
            while ((e = ain.getNextEntry()) != null) {
                Path out = sortie(dest, e.getName());
                if (e.isDirectory()) {
                    Files.createDirectories(out);
                    continue;
                }
                if (!ain.canReadEntryData(e)) throw new IOException("compression non geree dans l'archive (" + e.getName() + ")");
                Files.createDirectories(out.getParent());
                try (OutputStream os = Files.newOutputStream(out)) {
                    int r;
                    while ((r = ain.read(buf)) > 0) os.write(buf, 0, r);
                }
                n++;
            }
        }
        return n;
    }

    /** Le format demande d'avoir le fichier complet sur le disque (7z). */
    public static final class BesoinFichier extends IOException {
        public BesoinFichier() {
            super("archive a enregistrer avant extraction");
        }
    }
}
