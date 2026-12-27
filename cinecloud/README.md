# CinéCloud

Vidéothèque Android personnelle : retrouve les films et séries d'un ou plusieurs comptes MEGA (un par profil) et les lit en streaming, sans l'appli MEGA ni téléchargement préalable. L'appli ne modifie jamais le cloud.

- `core/` : client MEGA en lecture seule, déchiffrement à la volée, classement par nom de fichier, TMDB.
- `app/` : interface, stockage chiffré, lecteur libVLC.

## Fabriquer l'APK
JDK 17 ou plus et SDK Android 36 :

    ./gradlew :core:test :app:testDebugUnitTest :app:assembleRelease

Les APK sont dans `app/build/outputs/apk/release/` (`arm64-v8a` pour presque tous les téléphones). Ils sont signés avec la clé de débogage de la machine : un APK fabriqué ailleurs demande de désinstaller l'ancien.

## Affiches
Clé gratuite de themoviedb.org à coller dans les réglages. This product uses the TMDB API but is not endorsed or certified by TMDB.
