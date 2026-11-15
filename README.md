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

\* les admins (op niveau 2) peuvent aller partout, y compris `overworld`, `nether`, `end`.

Le monde `vide` crée une plateforme de pierre au spawn (pratique pour construire une map ou un lobby).

## Fonctionnement
- Les mondes sont stockés dans `world/dimensions/citizenmondes/<nom>/` et la liste dans `world/citizenmondes/mondes.json`.
- Ils se rechargent automatiquement au démarrage (sauf ceux fermés avec `decharger`).
- Chaque monde a sa propre graine. L'heure et la météo suivent le monde principal.
- Un `end` créé n'a pas de combat contre le dragon (pour ne pas casser celui du vrai End).
- Les portails d'un monde Citizen mènent au Nether / monde principal vanilla (désactivables avec la règle `portails`).
