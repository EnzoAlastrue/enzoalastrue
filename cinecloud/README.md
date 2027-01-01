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

## Code PIN
Un code facultatif, propre à chaque profil, cache ce qui n'est pas tout public. Le tri (`core/.../Nsfw.kt`) croise les titres reconnus par TMDB et l'avis d'un modèle d'images qui tourne sur le téléphone, sur les aperçus déjà prêts (`app/.../Eye.kt`). Dans le doute, la vidéo est cachée. Modèle : NSFWJS « MobileNetV2Mid », licence MIT (`app/src/main/assets/nsfw-LICENSE.txt`).
