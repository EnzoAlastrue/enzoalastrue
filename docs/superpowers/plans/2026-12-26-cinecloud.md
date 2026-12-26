# CinéCloud Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans.

**Goal:** APK Android qui classe et lit en streaming les vidéos d'un compte MEGA.
**Architecture:** `core` (JVM pur, testé) + `app` (Compose, libVLC). libVLC lit une URL locale servie par `StreamServer`, qui déchiffre MEGA à la volée.
**Tech Stack:** Kotlin, OkHttp, kotlinx.serialization, Compose, libVLC.
**Spec:** docs/superpowers/specs/2026-12-26-cinecloud-design.md

## Global Constraints
- Seules commandes MEGA autorisées : `us0`, `us`, `f`, `g`, `sml` (lecture seule).
- Mot de passe jamais enregistré ni journalisé ; textes de l'appli en français.
- Aucun fichier vidéo écrit sur le disque.

## Review Focus
- Titre contenant une année (`1917.2019`, `Blade Runner 2049`) : titre intact.
- Seek au milieu d'un bloc AES : octets exacts.
- Coupure réseau en cours de lecture : reprise au bon octet.
- Quota 509 : erreur explicite, pas de lecture figée.
- Clé de fichier illisible : ce fichier est ignoré, pas toute la liste.

## Tasks
- [ ] **1. Crypto et client MEGA** — `MegaCrypto.kt`, `MegaClient.kt`. Produit `MegaClient.login(email, password, mfa): MegaSession`, `listFiles(): List<MegaFile>`, `downloadUrl(handle): DownloadInfo`. Tests : données générées par une implémentation tierce (megajs).
- [ ] **2. Serveur de flux** — `StreamServer.kt`. Produit `urlFor(file): String`. Tests : plages, HEAD, reprise, 509, jeton invalide.
- [ ] **3. Noms et vidéothèque** — `NameParser.kt`, `Library.kt`. Produit `NameParser.parse(path): Parsed`, `Library.build(files, overrides)`, `nextEpisode`. Tests : tableau de noms réels.
- [ ] **4. TMDB** — `Tmdb.kt`. Produit `movie(title, year)`, `series(title)` en `fr-FR`. Test : faux serveur.
- [ ] **5. Appli** — stockage chiffré, écrans, lecteur. Vérification : `assembleDebug`, lint, essai sur émulateur si possible.
- [ ] **6. README d'installation, relecture finale, envoi de l'APK.**
