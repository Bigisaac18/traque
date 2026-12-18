# Traque

Jeu de traque entre amis : les cibles partagent leur position à intervalles réguliers,
les chasseurs les suivent sur une carte. Modes classique et zombie, zone qui rétrécit,
drapeaux, pouvoirs, avance des cibles.

- **Appli Android** : dernière version dans les [Releases](https://github.com/Bigisaac18/traque/releases/latest).
  Fonctionne écran verrouillé.
- **Version web** (iPhone, ou sans installer) : https://bigisaac18.github.io/traque/ —
  suit les parties en spectateur (carte en direct), tant que la page reste ouverte.
- Relais : ntfy.sh (public, gratuit), contenu chiffré avec le code de partie.

## Compiler l'appli
`./gradlew assembleRelease` → `app/build/outputs/apk/release/app-release.apk`

La clé de signature n'est pas dans le dépôt. Sur GitHub, elle vient des secrets
`TRAQUE_KEYSTORE_B64` (fichier .p12 en base64) et `TRAQUE_KEYSTORE_PASSWORD` ;
chaque push sur `main` compile alors l'APK et le publie dans les *Releases*.
En local, définissez `TRAQUE_KEYSTORE` (chemin du .p12) et `TRAQUE_KEYSTORE_PASSWORD`,
sinon l'APK est signé avec une clé de test.

## Version web
Fichiers `index.html` et `web/`, publiés par GitHub Pages depuis `main`.
La page web est en **mode spectateur** : elle lit les parties (carte, cibles, chasseurs,
zone, fin de partie) mais n'envoie rien. Le relais public ntfy.sh refuse les envois
venant d'une page web d'un autre site. Créer une partie, être cible ou déclarer
« Attrapé » se fait donc depuis l'appli Android.
Tests : `cd web && node --test` (dont des valeurs de référence produites par l'appli).
