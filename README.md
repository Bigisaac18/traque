# Traque

Appli Android de jeu de traque : une cible partage sa position toutes les X minutes,
les chasseurs la suivent sur une carte.

- La cible choisit les règles (intervalle, durée, position floue, bonus, zone de jeu) et lance la partie.
- Les chasseurs rejoignent avec le même code de partie, se voient entre eux sur la carte,
  s'envoient des messages rapides, peuvent utiliser des bonus et déclarer la cible attrapée.
- Fonctionne écran verrouillé (service au premier plan).
- Relais : ntfy.sh (public, gratuit), contenu chiffré avec le code de partie.

## Compiler
`./gradlew assembleRelease` → `app/build/outputs/apk/release/app-release.apk`

Chaque push sur `main` compile l'APK sur GitHub et le publie dans les *Releases*.
