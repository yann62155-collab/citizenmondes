package fr.citizen.mondes;

/** Reglages d'un monde (sauvegardes dans world/citizenmondes/mondes.json). */
public class MondeConfig {
    public String nom;
    /** normal, nether, end, plat, vide */
    public String type = "normal";
    public long graine;
    /** Charge automatiquement au demarrage du serveur. */
    public boolean chargementAuto = true;

    // Point d'apparition propre au monde
    public boolean spawnDefini = false;
    public double spawnX, spawnY, spawnZ;
    public float spawnYaw, spawnPitch;

    // Regles du monde
    public boolean pvp = true;
    public boolean monstres = true;
    public boolean animaux = true;
    /** Reapparaitre dans ce monde (a son spawn) quand on y meurt sans lit. */
    public boolean respawnIci = true;
    /** Autoriser les portails (nether/end) depuis ce monde. */
    public boolean portails = true;
    /** Mode de jeu force a l'entree (survival, creative, adventure, spectator) ou null. */
    public String modeDeJeu = null;
    /** "admin" = seuls les admins (op 2) peuvent entrer, "tous" = tout le monde. */
    public String acces = "admin";
    /** Decor pose sur les nouveaux chunks : null ou "sculk". */
    public String decor = null;

    public long creeLe = System.currentTimeMillis();

    public boolean estPublic() {
        return "tous".equals(acces);
    }
}
