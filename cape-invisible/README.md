# Cape invisible — version téléphone

Remplace un tissu coloré par le fond, en temps réel, avec la caméra de ton téléphone Android.
C'est une app web installable (PWA) : rien à télécharger depuis le Play Store, et tout le
traitement se fait **sur le téléphone** (aucune image n'est envoyée sur Internet).

Adaptation mobile en JavaScript de
[ElFamosoBandito/cape-invisible](https://github.com/ElFamosoBandito/cape-invisible) (Python + OpenCV).

## Utiliser

1. Ouvre la page de l'app dans **Chrome** sur ton téléphone (elle doit être servie en HTTPS,
   par exemple avec GitHub Pages, voir plus bas).
2. Menu ⋮ → **Ajouter à l'écran d'accueil** pour l'installer comme une app.
3. Appuie sur **Activer la caméra** et autorise l'accès.
4. **Pose le téléphone** (contre un objet ou sur un trépied) : il ne doit plus bouger.
5. Sors du champ pendant le compte à rebours et la capture du fond.
6. Reviens avec un tissu rouge, vert ou bleu, puis **touche le tissu à l'écran** pour calibrer.

Garde un éclairage stable. Si tu bouges le téléphone, appuie sur **Fond** pour recapturer.

## Boutons

| Bouton | Effet |
| --- | --- |
| Appui sur le tissu | Calibrer la couleur (pipette) et suivre ce tissu |
| Couleur (Rouge / Vert / Bleu) | Changer de couleur prédéfinie |
| Vue | Cape, Masque, Comparaison (avant / après), Original |
| ⟲ Caméra | Basculer entre caméra avant et arrière |
| ⚙ | Réglages : tolérance, saturation, luminosité, nettoyage, élargissement, adoucissement, qualité, FPS |
| Fond | Recapturer le fond |
| ● | Démarrer / arrêter l'enregistrement vidéo (avec le son) |
| Photo | Prendre une photo |

Après une photo ou une vidéo, le menu de **partage** d'Android s'ouvre : tu peux l'envoyer
directement dans WhatsApp, l'enregistrer dans la galerie, etc.

## Et les appels vidéo WhatsApp ?

Android et iOS ne permettent pas à une application de se déclarer comme « caméra » pour une
autre application. WhatsApp sur téléphone utilise toujours la vraie caméra, sans passer par
une autre app. L'app ne peut donc pas apparaître comme caméra dans un appel WhatsApp sans
rooter le téléphone. Ce qui marche sans root :

- enregistrer une vidéo avec l'effet puis l'envoyer dans WhatsApp (bouton ●, puis Partager) ;
- en appel, utiliser le **partage d'écran** de WhatsApp avec l'app ouverte : ton correspondant
  voit l'écran, donc l'effet.

## Conseils si la détection est mauvaise

- Touche le tissu pour calibrer : c'est bien plus précis que les couleurs prédéfinies.
- Des taches restent visibles : augmente la **tolérance de teinte** ou baisse la **saturation minimale**.
- Des objets ou ta peau disparaissent : fais l'inverse, ou recalibre en touchant le tissu.
- Liseré coloré autour du tissu : augmente **Élargissement** ou **Adoucissement**.
- L'image saccade : choisis la qualité **Rapide (320 px)**.

## Héberger avec GitHub Pages

La caméra n'est accessible qu'en HTTPS. Dans le dépôt GitHub : **Settings → Pages →
Deploy from a branch**, choisis la branche et le dossier racine `/`. L'app sera à l'adresse
`https://<utilisateur>.github.io/<dépôt>/cape-invisible/`.

Pour tester sur un ordinateur : `python3 -m http.server` dans ce dossier, puis
`http://localhost:8000` (localhost est autorisé sans HTTPS).

## Tests

```bash
npm test
```

## Fichiers

| Fichier | Rôle |
| --- | --- |
| `cloak.js` | Moteur : fond médian, détection HSV, masque, composition |
| `app.js` | Caméra, interface, enregistrement et partage |
| `index.html`, `style.css` | Interface mobile |
| `manifest.webmanifest`, `sw.js`, icônes | Installation et fonctionnement hors ligne |

## Licence

Algorithme adapté de [cape-invisible](https://github.com/ElFamosoBandito/cape-invisible),
sous licence MIT, © 2026 Invisibility Cloak Contributors. Voir [LICENSE](LICENSE).
