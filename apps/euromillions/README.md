# EuroMillions · fréquences

Application web (adaptée au téléphone) de statistiques EuroMillions :

- numéros et étoiles les plus sortis, par mois (même mois toutes années, 12 derniers mois, historique, mois seul) ;
- calendrier des tirages (mardi, vendredi) avec une grille suggérée pondérée par la fréquence, et comparaison avec le résultat réel pour les tirages passés ;
- paires les plus fréquentes.

Chaque grille a la même probabilité de gagner le jackpot : 1 sur 139 838 160. Les fréquences décrivent le passé et ne prédisent rien.

- `template.html` : code source (le marqueur `__DATA__` est remplacé par les tirages)
- `tirages.csv` : historique des tirages (source : github.com/dev-baris/lottery-archive)
- `index.html` : page générée, à ouvrir directement dans un navigateur
