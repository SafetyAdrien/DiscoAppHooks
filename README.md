# Dishooks

*Anciennement DiscoAppHooks.*

Application Android native pour composer et envoyer des messages Discord via webhooks. C'est la version mobile de [discohook.app](https://discohook.app), avec le design actuel de Discord (la refonte 2025–2026, commune au desktop et au mobile : squircles, thèmes Light, Ash, Dark et Onyx, barre d'onglets et barre de chat).

- **Cœur en Rust** (`core/`) : modèle de document, annulation et rétablissement, validation des limites Discord, parseur markdown Discord, liens de partage et import/export JSON, stockage local, client HTTP webhook (rustls).
- **Interface Jetpack Compose** (`android/`) : affiche les états produits par le cœur et lui renvoie les modifications via UniFFI.

## Compatibilité

| | |
|---|---|
| Android minimum | **5.0 (API 21)**, testé sur émulateur Android 5.0.2 et Android 15 |
| ABI | arm64-v8a, armeabi-v7a, x86_64, x86 |
| Taille | ~9 Mo (APK release, 4 ABI) |

Android 5.0 est le plancher commun du NDK Rust et de Jetpack Compose : les versions de Compose et d'AndroidX sont figées sur les dernières qui supportent encore l'API 21. Le TLS passe par rustls avec ses propres certificats racines, ce qui évite le magasin de certificats souvent obsolète des vieux appareils.

## Fonctionnalités

- **Messages multiples** (jusqu'à 10), envoyés dans l'ordre vers un ou plusieurs webhooks.
- **Messages classiques** : contenu, jusqu'à 10 embeds (auteur, titre, description, couleur, champs en ligne, image, miniature, pied de page, horodatage), rangées de boutons et menus.
- **Components V2** : conteneurs (accent, spoiler), textes, sections avec miniature ou bouton, galeries 1–10 médias, séparateurs, fichiers, rangées d'actions. Chaque bloc se replie, se réordonne, se duplique, peut être enveloppé dans un conteneur ou en sortir. On peut aussi convertir un message classique en V2.
- **Fils et posts** : envoi dans un fil existant (`thread_id`), création de post de forum ou média (`thread_name`).
- **Modification** de messages déjà envoyés (lien du message), chargement depuis Discord, suppression.
- **Zones de rédaction enrichies** : en haut à gauche de chaque zone (contenu, description, valeur de champ, texte V2), l'icône média ouvre l'import de fichiers. On y trouve des onglets par type, les fichiers du message, et une zone d'import qui vérifie la taille réelle selon les limites Discord. Le fichier est ensuite placé là où l'on écrivait : en image de l'embed, ou dans une galerie ou un composant fichier V2. En haut à droite, l'icône @ liste @everyone/@here, et, avec un bot, les rôles, membres et salons, triés par type et par catégorie.
- **Barre de saisie** reprise du design Discord (+, texte, emoji, dictée vocale). Elle n'apparaît que pendant l'écriture dans l'éditeur. Elle donne accès à un sélecteur de 1 900+ emojis, plus les emojis du serveur avec un bot.
- **Glisser-déposer** (poignée ⋮⋮) pour les messages, les embeds, les rangées d'actions et les composants V2, y compris dans les conteneurs. Chaque déplacement compte comme une seule étape d'annulation.
- **Sélecteur de couleurs** : carré saturation/luminosité, teinte, opacité, saisie HEX, RGB, HSL, HSB et CSS (148 noms CSS, `rgb()`, `hsl()`, `hsb()`, entier Discord), favoris et couleurs récentes.
- **Bot optionnel** (Vous → Bot Discord). Un webhook ne donne accès ni aux salons, ni aux rôles, ni aux membres d'un serveur. Avec le token de ton propre bot (stocké uniquement sur l'appareil), l'app affiche le vrai nom des mentions dans l'aperçu, liste les salons, déplace un webhook vers un autre salon et connaît la taille maximale des fichiers selon le niveau de boost.
- **Mises à jour** : à chaque nouvelle version, un bandeau animé s'affiche ; il mène à Vous → À propos, où l'on peut télécharger et installer la version. Le journal complet des modifications s'y trouve aussi.
- **Aperçu fidèle à Discord** : regroupement par auteur, badge APP, markdown complet (titres, `-#`, listes, citations, code, spoilers, mentions, horodatages `<t:…>`, emojis personnalisés et jumbo), grille de champs, mosaïques de galerie, modes confortable et compact.
- **Validation en direct** avant l'envoi, sur toutes les limites Discord (2000/4096/6000 caractères, 40 composants V2, etc.).
- **Design Discord actuel** : « les personnes sont des cercles, les choses des squircles » (coins continus, algorithme de lissage de Figma), barre d'onglets en bas (Éditeur, Aperçu, Sauvegardes, Vous), barre d'envoi façon barre de chat (+ : choisir un type de message, appui long : message rapide), menus en feuilles d'action, réglages en listes groupées.
- **Thèmes** : les 4 thèmes de base de Discord (Light, Ash, Dark, Onyx en vrai noir AMOLED), des thèmes de couleur (Mint Apple, Sakura, Noir, Minuit) et des **thèmes personnalisés** éditables couleur par couleur avec aperçu en direct. « Comme l'appareil » avec un thème clair et un thème sombre au choix, et une saturation réglable (accessibilité). Discord ne publie pas ses couleurs : elles sont relevées à l'œil sur les applications officielles.
- **Compatibilité Discohook** : import et export des liens `discohook.app/?data=…` et du JSON. Les liens Discohook s'ouvrent directement dans l'app, et l'app accepte le partage de texte depuis n'importe quelle autre app.
- **Sauvegardes locales** et brouillon enregistré automatiquement. Double volet sur tablette et en paysage.

## Compiler

Prérequis : rustup avec les cibles Android, `cargo-ndk`, Android SDK 35, NDK 27.2.12479018, JDK 17.

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android
cargo install cargo-ndk

cd android
./gradlew assembleRelease     # ou assembleDebug, ou "Run" dans Android Studio
```

Gradle lance `scripts/build-rust.sh` avant chaque build. Ce script compile `core/` pour les 4 ABI et régénère les bindings Kotlin dans `app/src/main/java/uniffi/`. Ni ces bindings ni les `.so` ne sont versionnés.

Le cœur se teste seul : `cd core && cargo test`.

### Version, mises à jour et releases

Dépôt : <https://github.com/SafetyAdrien/Dishooks>. L'app lit ses releases (`discoapphooks.updateSource=SafetyAdrien/Dishooks` dans `android/gradle.properties`) et propose chaque nouvelle version, y compris les pré-versions.

Publier une version :

1. Ajoute l'entrée en tête de `core/data/changelog.json` (`version`, `date`, `title`, `authors`, `changes` avec `kind` = `feature` / `change` / `visual` / `technical` / `fix`). Gradle en tire `versionName` et `versionCode` ; les formats `1.2.3`, `beta-0.2` et `0.3.0-rc` sont gérés, et une bêta passe avant la version finale de même numéro.
2. Commite et pousse.
3. Lance `scripts/release.sh` (ou `--dry-run` pour seulement compiler l'APK et générer les notes).

Le script compile l'APK, crée le tag puis la release GitHub. Les bêtas sont publiées en pré-version. Les notes suivent la même mise en page que l'écran « Nouveautés » de l'app, qui s'affiche une seule fois après chaque mise à jour : « Quoi de neuf », puis « Changements détaillés » (Ajouts, Modifications, Fixes), puis « Contributeurs ».

Une mise à jour doit être signée avec la même clé que la version installée, sinon Android refuse de l'installer. Publie donc toujours depuis la même machine, ou avec le même keystore.

L'APK release est signé avec la clé de debug pour pouvoir être installé tel quel. Remplace `signingConfig` dans `android/app/build.gradle.kts` par ton propre keystore avant de publier.

## Architecture

```
core/src/
  engine.rs    API UniFFI : Engine (document, webhooks, sauvegardes, réglages)
  editor.rs    document JSON + opérations par JSON Pointer + undo/redo
  validate.rs  limites Discord → liste d'erreurs et d'avertissements par chemin
  markdown.rs  parseur markdown Discord → AST JSON
  convert.rs   payloads REST, conversion vers Components V2, restauration
  webhook.rs   client HTTP (ureq + rustls), multipart, rate limits
  share.rs     liens de partage et import/export Discohook
  storage.rs   brouillon, réglages, webhooks, sauvegardes (écritures atomiques)
  theme.rs     palettes ; time.rs : ISO 8601
  color.rs     couleurs CSS/HEX/RGB/HSL/HSB
  attach.rs    placement des fichiers importés, limites de taille
  bot.rs       bot optionnel : salons, rôles, membres, emojis, déplacement de webhook
  emoji.rs     catalogue d'emojis (data/emoji.json)
  update.rs    journal (data/changelog.json), vérification et téléchargement des mises à jour
android/app/src/main/java/app/discoapphooks/
  AppViewModel.kt   pont Engine ↔ Compose
  ui/               Editor, ComponentEditors, Preview, Markdown, Dialogs, Screens, App,
                    ChatInput (barre de saisie), RichSheets (fichiers, mentions, emojis),
                    ColorPicker, Updates (bandeau, À propos, bot)
```

Le document est un arbre JSON au format `d2` de Discohook. Les champs que l'app ne connaît pas survivent donc à l'aller-retour. Chaque modification est un appel synchrone au cœur, qui renvoie un nouvel instantané avec sa validation ; les appels réseau s'exécutent hors du thread principal.

## Limites connues

- Les **boutons interactifs et menus** ne fonctionnent qu'avec un webhook créé par un bot, et ce bot doit traiter les interactions. Les boutons lien marchent partout.
- **Sans bot**, les mentions s'affichent avec leur identifiant (`@rôle·5678`), et le changement de salon d'un webhook est impossible : c'est une restriction de l'API Discord.
- Les fonctions liées à un **compte Discohook** (sauvegardes cloud, liens courts `?share=`, flows, bot) ne sont pas reprises : l'app fonctionne entièrement en local.
- La police gg sans de Discord est propriétaire ; l'app utilise la police système.

## Licence

AGPL-3.0-or-later (voir `LICENSE`). Le format de données, les règles markdown et les limites sont portés depuis [Discohook](https://github.com/discohook/discohook), lui-même sous AGPL-3.0. Projet non affilié à Discord Inc. ni à Discohook.
