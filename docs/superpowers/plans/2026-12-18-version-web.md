# Version web de Traque — plan d'implémentation

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** une page GitHub Pages qui joue dans les mêmes parties que l'appli Android.

**Architecture:** page statique (index.html à la racine du dépôt, publiée par Pages depuis main) + modules ES dans `web/`. La logique pure (`web/core.js`) est un portage ligne à ligne de `Model.kt` et se teste sous Node ; `web/relay.js` reproduit `Relay.kt` avec WebCrypto ; `web/engine.js` reproduit la boucle de `GameService.kt` ; `web/ui.js` reproduit les écrans de `MainActivity.kt`.

**Tech Stack:** JavaScript natif (modules ES), Leaflet 1.9 et qrcode-generator copiés dans `web/vendor/`, node:test pour les tests, Robolectric/JUnit pour les vecteurs de référence côté Kotlin.

**Spec:** `docs/superpowers/specs/2026-12-18-version-web-design.md`

## Global Constraints
- Serveur `https://ntfy.sh`, topic `"traque_" + hex(sha256("topic:" + CODE))[0:32]`, clé AES-256 = sha256("key:" + CODE), message = base64(iv(12) + chiffré GCM tag 128).
- CODE = trim + majuscules.
- Calendrier : `gap(k) = min + floor(seeded(hashCode(id)*1000003 + k) * (max-min)) / 1000 * 1000` (arithmétique Long 64 bits), zone finale via `java.util.Random(hashCode(id)*7919 + 17)`.
- Textes en français, mêmes libellés que l'appli.
- Aucune ressource externe à part ntfy.sh et les tuiles de carte (OSM, Esri).

## Review Focus
- Cible web qui met la page en arrière-plan : au retour, elle rattrape l'envoi le plus récent au lieu d'envoyer tous les envois manqués (test `catchUpSlot`).
- Joueur web et joueur Android : même calendrier pour un même n° de partie (vecteurs Kotlin = JS).
- Message chiffré par la page lisible par l'appli, et inversement (vecteur fixe).
- Géolocalisation refusée : la page reste utilisable comme chasseur, sans distance ni boussole.
- Rechargement de la page en pleine partie : l'état (localStorage) est repris, sans tout renotifier.

---

### Task 1: Logique pure et chiffrement, vérifiés contre l'appli
**Files:** Create `web/core.js`, `web/relay.js`, `web/test/core.test.js`; Modify `app/src/test/java/fr/traque/ScheduleTest.kt`
**Produces:** `javaHashCode(s)`, `seeded(seed: BigInt)`, `JavaRandom`, `distanceM`, `offsetM`, `randomInCircle`, `flagCircle`, `flagLevelAfter`, `makeGame(json)` avec `slotTime/slotIndex/nextWindow/flagIndex/flagTime/zoneStage/zoneForStage/zoneAt/nextZone/shrinks/endsAt/firstPosAt`, `gameToJson`; `topic(code)`, `encrypt(code, text)`, `decrypt(code, blob)`, `publish(code, obj)`, `poll(code, since)`.
- [ ] Test Kotlin `webVectors` : affiche et vérifie slotTime(0..5) pour id "ab12cd34" (2–6 min), zoneForStage(5), topic("loup-7342"), et déchiffre un blob produit par le JS.
- [ ] Tests JS : mêmes valeurs ; `decrypt(encrypt(x)) == x`.
- [ ] Les deux suites passent ; commit.

### Task 2: État et moteur de partie
**Files:** Create `web/store.js`, `web/engine.js`; Test `web/test/engine.test.js`
**Consumes:** Task 1. **Produces:** `Store` (mêmes champs que Store.kt, localStorage), `Engine.tick()`, `Engine.process(msg, catchUp)`, actions `caught/quit/stop/scramble/skip/launch/leave`.
- [ ] Tests : `process` d'un `pos` met à jour l'historique ; `caught` en zombie fait passer la cible en chasseur ; `catchUpSlot` ; fin quand toutes les cibles sont attrapées.
- [ ] Commit.

### Task 3: Écrans
**Files:** Create `index.html`, `web/style.css`, `web/ui.js`, `web/vendor/*`, `web/manifest.json`, `.nojekyll`
- [ ] Accueil, salon, partie, fin ; avertissement cible web ; conseil iPhone ; `#CODE` dans l'URL pré-remplit le code.
- [ ] Captures Playwright (téléphone) des 4 écrans relues ; commit.

### Task 4: Appli Android et publication
**Files:** Modify `Qr.kt`, `MainActivity.kt` (invitation), `.github/workflows/build.yml`, `app/build.gradle.kts`; Delete `app/traque.keystore`
- [ ] QR = `https://bigisaac18.github.io/traque/#CODE`, le scanner accepte lien et ancien format.
- [ ] Signature lue depuis les secrets `TRAQUE_KEYSTORE_B64` / `TRAQUE_KEYSTORE_PASSWORD` ; sans secret, pas de release.
- [ ] Le workflow APK ignore `web/**`, `index.html`, `docs/**`.
- [ ] Build + tests ; push ; essai réel page ↔ ntfy.sh si l'hôte est autorisé.
