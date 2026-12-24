# EuroMillions et Loto · fréquences

Un tiroir latéral permet de passer de l'EuroMillions au Loto (Loto, Super Loto et Grand Loto, depuis le 6 octobre 2008).

Application web (adaptée au téléphone) de statistiques EuroMillions :

- numéros et étoiles les plus sortis, par mois (même mois toutes années, 12 derniers mois, historique, mois seul) ;
- calendrier des tirages (mardi, vendredi) avec une grille suggérée pondérée par la fréquence, et comparaison avec le résultat réel pour les tirages passés ;
- paires les plus fréquentes.

Chaque grille a la même probabilité de gagner le jackpot : 1 sur 139 838 160 à l'EuroMillions, 1 sur 19 068 840 au Loto. Les fréquences décrivent le passé et ne prédisent rien.

- `template.html` : code source (le marqueur `__DATA__` est remplacé par les tirages)
- `tirages.csv` : historique des tirages (source : github.com/dev-baris/lottery-archive)
- `loto.csv` : historique du Loto, mis à jour par `maj_loto.py` (sources : github.com/Djice21-dev/loto-fdj et github.com/airfilmstudio-collab/lotolabo)
- `index.html` : page générée, à ouvrir directement dans un navigateur

## Mise à jour automatique

Au lancement, au retour dans l'app et toutes les 10 minutes, la page télécharge les derniers tirages depuis l'archive publique ; les données sont vérifiées (format, plages 1-50 et 1-12) avant d'être utilisées, sinon l'app garde les dernières données valides. Après `python3 build.py`, `index.html` contient l'historique à jour.

## App Android

Le projet est dans `android/`. Le workflow `.github/workflows/android.yml` compile l'APK à chaque modification et le publie dans la release `android-latest` du dépôt. L'app vérifie aussi en arrière-plan, le mardi et le vendredi soir, si un nouveau résultat est publié et envoie une notification.
