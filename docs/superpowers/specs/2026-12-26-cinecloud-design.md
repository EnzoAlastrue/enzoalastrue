# CinéCloud — conception

**But.** Une vidéothèque Android personnelle qui retrouve les films et séries du compte MEGA de l'utilisateur et les lit en streaming, sans l'appli MEGA ni téléchargement préalable.

## Validé avec l'utilisateur
- Android (téléphone/tablette), APK installé à la main ; fichiers MP4, MKV et « un peu de tout ».
- Connexion une seule fois, double authentification possible ; identifiants envoyés uniquement à MEGA ; session chiffrée sur l'appareil.
- Accueil : « Reprendre la lecture », Films, Séries, recherche ; affiches et résumés en français (TMDB, clé gratuite facultative).
- Classement automatique par nom ; le reste va dans « À classer », corrigeable à la main.
- Lecteur : avance rapide, pistes audio, sous-titres, reprise, épisode suivant automatique.
- Lecture seule : l'appli ne modifie et ne supprime jamais rien dans le cloud.

## Hors périmètre
Télé, iPhone, PC, téléchargement hors ligne, Play Store, liens MEGA publics.

## Approches
1. **Appli Android native + libVLC (retenue)** : lit presque tous les formats.
2. Site web : MKV/HEVC/AC3 mal lus.
3. SDK officiel MEGA (C++) : complet mais compilation native lourde ; seules la connexion, la liste et la lecture nous servent.

## Choix du constructeur
- Kotlin, Compose. Dossier `cinecloud/`, séparé des cours.
- `core` : module JVM pur testable sans Android (client MEGA, analyse des noms, vidéothèque, TMDB, serveur de flux). `app` : interface, stockage, lecteur.
- MEGA chiffre les fichiers : un petit serveur HTTP sur 127.0.0.1, protégé par un jeton aléatoire, déchiffre à la volée la plage demandée par libVLC. Rien n'est écrit sur le disque.
- Le mot de passe n'est jamais enregistré ; seules la session et la clé maîtresse le sont, chiffrées par Android Keystore.
- Quota MEGA dépassé : message clair avec le délai d'attente quand MEGA le donne.
