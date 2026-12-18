# Traque

Jeu de traque entre amis : les cibles partagent leur position à intervalles réguliers,
les chasseurs les suivent sur une carte. Modes classique et zombie, zone qui rétrécit,
drapeaux, pouvoirs, avance des cibles.

- **Appli Android** : dernière version dans les [Releases](https://github.com/Bigisaac18/traque/releases/latest).
  Fonctionne écran verrouillé.
- **Version web** (iPhone, ou sans installer) : https://bigisaac18.github.io/traque/ —
  joue dans les mêmes parties que l'appli, tant que la page reste ouverte.
- Relais : base Firebase Realtime Database (offre gratuite Spark), contenu chiffré avec le code de partie.
  Règles d'accès : `database.rules.json`, à coller dans la console Firebase (onglet « Règles »).

## Compiler l'appli
`./gradlew assembleRelease` → `app/build/outputs/apk/release/app-release.apk`

La clé de signature n'est pas dans le dépôt. Sur GitHub, elle vient des secrets
`TRAQUE_KEYSTORE_B64` (fichier .p12 en base64) et `TRAQUE_KEYSTORE_PASSWORD` ;
chaque push sur `main` compile alors l'APK et le publie dans les *Releases*.
En local, définissez `TRAQUE_KEYSTORE` (chemin du .p12) et `TRAQUE_KEYSTORE_PASSWORD`,
sinon l'APK est signé avec une clé de test.

## Version web
Fichiers `index.html` et `web/`, publiés par GitHub Pages depuis `main`.
Tests : `cd web && node --test` (dont des valeurs de référence produites par l'appli).
