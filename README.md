# Citizen Mondes (`citizenmondes`)

Gestion multi-mondes façon **Multiverse-Core** pour le serveur RP Citizen.
Minecraft 1.21.1 · NeoForge **21.1.215** · Java 21.

Le mod tourne **uniquement côté serveur** : les joueurs PC et console (Geyser) n'ont rien à installer.
Il peut quand même être présent chez les joueurs sans gêner.

## Installation
1. Télécharger le `.jar` dans la dernière Release du dépôt (compilé par GitHub Actions).
2. Le déposer dans le dossier `mods/` du serveur, redémarrer.

## Commandes (`/mondes`, alias `/mv`)

| Commande | Qui | Effet |
|---|---|---|
| `/mondes liste` | tous | Liste les mondes (boutons cliquables) |
| `/mondes info <monde>` | tous | Détails et règles d'un monde |
| `/mondes aller <monde>` | tous* | Aller au spawn d'un monde ouvert à tous |
| `/mondes spawn` | tous | Retour au spawn du monde actuel |
| `/mondes creer <nom> <normal\|nether\|end\|plat\|vide> [graine]` | admin | Crée un monde tout de suite, sans redémarrer |
| `/mondes importer <nom> <type> <dossier>` | admin | Importe une map (dossier contenant `region/`) posée dans le dossier du serveur |
| `/mondes charger <monde>` / `decharger <monde>` | admin | Ouvre / ferme un monde (les joueurs dedans reviennent au monde principal) |
| `/mondes supprimer <monde>` | admin | Supprime le monde et ses fichiers (confirmation 60 s) |
| `/mondes tp <joueurs> <monde>` | admin | Envoie des joueurs (`@a`, pseudo…) dans un monde |
| `/mondes setspawn` | admin | Place le spawn du monde à ta position |
| `/mondes regle <monde> <pvp\|monstres\|animaux\|respawn\|portails> <true\|false>` | admin | Règles du monde |
| `/mondes mode <monde> <survival\|creative\|adventure\|spectator\|aucun>` | admin | Mode de jeu forcé à l'entrée (hors admins) |
| `/mondes acces <monde> <tous\|admin>` | admin | Qui peut entrer (par défaut : admins) |

### Mondes d'un seul biome (admin)

`/mondes biome <nom> <biome> [graine]` crée un monde entièrement dans un biome : `champignon`, `desert`, `jungle`, `neige`, `glace`, `foret`, `foret_sombre`, `bouleaux`, `taiga`, `savane`, `plaines`, `fleurs`, `cerisiers`, `marais`, `mangrove`, `ocean`, `badlands`, `montagnes`, `grottes_luxuriantes`, `foret_cramoisie`, `foret_biscornue`, `basaltes`, `ames`… ou n'importe quel id (`minecraft:mushroom_fields`, biomes de mods compris).
Les biomes du Nether donnent un monde type Nether, ceux de l'End un monde type End.

### Décor sculk (blocs du warden)

`/mondes decor <monde> sculk` recouvre la surface du monde de blocs du warden : sculk, veines de sculk, capteurs, quelques hurleurs (qui n'appellent pas le warden) et catalyseurs. Les champignons géants et les arbres ne sont pas touchés.
Le décor s'applique aux chunks déjà chargés autour des joueurs et du spawn, puis à chaque nouveau chunk exploré. `/mondes decor <monde> aucun` l'arrête.

Exemple champignon + warden :
```
/mondes biome champiwarden champignon
/mondes decor champiwarden sculk
```

### Portails (admin)

| Commande | Effet |
|---|---|
| `/mondes portail baguette` | Donne la baguette : clic gauche = coin 1, clic droit = coin 2 |
| `/mondes portail pos1` / `pos2 [x y z]` | Choisir les coins sans baguette (ta position ou des coordonnées) |
| `/mondes portail creer <nom> <monde> [nether\|end\|invisible]` | Remplit la zone de blocs de portail (violet, noir, ou rien) qui envoient vers le monde |
| `/mondes portail arrivee <nom> [spawn]` | L'arrivée se fait à ta position actuelle (dans le monde cible), ou au spawn |
| `/mondes portail cible <nom> <monde>` | Change le monde d'arrivée |
| `/mondes portail liste` / `tp <nom>` / `supprimer <nom>` | Gestion |

Construis ton cadre (pierre, obsidienne, ce que tu veux), sélectionne l'intérieur et crée le portail. Les blocs de portail cassés se reposent tout seuls. Les portails ne mènent jamais au Nether / à l'End vanilla par erreur, et respectent l'accès des mondes (`/mondes acces`).

### Import par lien (admin)

| Commande | Effet |
|---|---|
| `/mondes lien map <nom> <type> <lien>` | Télécharge un `.zip` de map Java, le dézippe et crée le monde `<nom>`. Le `type` sert à générer le terrain autour de la map (`vide` pour n'avoir que la map). |
| `/mondes lien schem <nom> <lien>` | Télécharge un schematic et le range dans la bibliothèque du serveur |
| `/mondes lien monde <nom> <lien>` | Crée un monde vide et y pose le schematic au centre (spawn placé dessus) |
| `/mondes schem liste` / `info <nom>` | Bibliothèque des schematics |
| `/mondes schem coller <nom> [0\|90\|180\|270] [avecair\|sansair]` | Colle à ta position (coin bas, vers +X / +Z), sans lag : la pose est étalée sur plusieurs ticks |
| `/mondes schem annuler` | Annule ton dernier collage |
| `/mondes schem supprimer <nom>` | Supprime un schematic |

**Formats** : `.schem` (WorldEdit / FAWE), `.litematic` (Litematica), `.nbt` (bloc structure). Un `.zip` qui contient l'un de ces fichiers marche aussi.
L'ancien format `.schematic` (avant 1.13) et les maps Bedrock (`.mcworld`) ne sont pas acceptés.

**Liens acceptés** : Google Drive (fichier partagé « tous ceux qui ont le lien »), Dropbox, Discord (pièce jointe), GitHub, ou tout lien direct vers le fichier. MediaFire n'est pas accepté (pas de lien direct).
Limites : 2 Go pour une map, 256 Mo pour un schematic.

### Dossier `save/`

Toutes les saves installées (par lien, par le dépôt FTP ou par le panel) sont **dézippées en entier** dans le dossier `save/<nom>` à la racine du serveur (FTP). Le monde en jeu est créé en copiant le terrain depuis ce dossier : la save complète (playerdata, Nether, End, level.dat…) reste disponible.
Tu peux aussi envoyer une save déjà dézippée par FTP dans `save/`, puis cliquer sur **Créer le monde** dans le panel.

### Panel web des maps (port 30111)

Page réservée au staff, protégée par mot de passe : `http://mc312.boxtoplay.com:30111`
(`/mondes panel` en jeu donne l'adresse et le mot de passe, `/mondes panel motdepasse <mdp>` le change).

- Glisser une map (.zip) ou une construction (.schem / .litematic / .nbt) et l'envoyer.
- Chaque fichier reçoit un **lien direct** et les **commandes prêtes à copier** (`/mondes lien map ...`, `/mondes lien schem ...`).
- **Installer une save depuis un lien** : colle le lien d'un .zip (Google Drive, Dropbox, GitHub, lien direct), donne un nom, et le serveur télécharge + dézippe + crée le monde. Formats : .zip (y compris les gros zip faits par Windows), .7z, .tar.gz. Aucune limite de taille (même 100 Go) : la save est décompressée pendant le téléchargement, le .zip n'est jamais stocké. Avancement (Go, %, vitesse) affiché en direct.
- **Liens FTP** : `ftp://identifiant:motdepasse@adresse:21/dossier/save.zip` — le serveur récupère la save directement depuis un autre serveur FTP (NAS, hébergeur…), sans passer par ton PC.
- **Dossier de dépôt FTP** : tout `.zip` / `.schem` / `.litematic` / `.nbt` envoyé par FTP dans `world/citizenmondes/depot/` apparaît sur le panel avec un bouton **Installer sur le serveur**.
- Bouton **Installer sur le serveur** : crée le monde ou ajoute la construction sans passer par le jeu.
- Journal des installations, liste des mondes et des constructions disponibles.

Réglages dans `world/citizenmondes/panel.json` (port, adresse, mot de passe, `actif`). Fichiers stockés dans `world/citizenmondes/fichiers/`.

Tu peux aussi déposer des fichiers à la main (FTP) dans `world/citizenmondes/schematics/` : ils apparaissent dans `/mondes schem liste`.

\* les admins (op niveau 2) peuvent aller partout, y compris `overworld`, `nether`, `end`.

Le monde `vide` crée une plateforme de pierre au spawn (pratique pour construire une map ou un lobby).

## Fonctionnement
- Les mondes sont stockés dans `world/dimensions/citizenmondes/<nom>/` et la liste dans `world/citizenmondes/mondes.json`.
- Ils se rechargent automatiquement au démarrage (sauf ceux fermés avec `decharger`).
- Chaque monde a sa propre graine. L'heure et la météo suivent le monde principal.
- Un `end` créé n'a pas de combat contre le dragon (pour ne pas casser celui du vrai End).
- Les portails d'un monde Citizen mènent au Nether / monde principal vanilla (désactivables avec la règle `portails`).
