# Version web de Traque (GitHub Pages) — conception courte

## Pourquoi
Des joueurs sur iPhone, ou qui ne veulent pas installer l'APK, doivent pouvoir jouer
dans les mêmes parties que l'appli Android, depuis un navigateur, à l'adresse
https://bigisaac18.github.io/traque/.

## Objectifs
- Même protocole que l'appli : relais ntfy.sh, même topic, même chiffrement AES-GCM
  (clé = SHA-256("key:" + CODE)), mêmes messages JSON (`game`, `hello`, `bye`, `pos`,
  `skip`, `hpos`, `caught`, `end`, `flag`, `flagmiss`).
- Mêmes règles calculées à l'identique : calendrier des envois (splitmix64, hashCode Java),
  zone qui rétrécit (java.util.Random), drapeaux, avance, pouvoirs, mode zombie.
- Mêmes écrans : accueil, salon (rôle + règles pour l'organisateur), carte plein écran
  (carte d'infos, boutons 🎯 📍 ⭕ ⋯, boussole, action principale), écran de fin.
- Les deux rôles sont possibles sur le web.

## Non-objectifs
- Pas de fonctionnement écran verrouillé ni de notifications page fermée (impossible
  sur iPhone sans serveur de notifications) : c'est dit clairement aux joueurs web.
- Pas de scan de QR code dans la page : le QR code contient un lien vers la page avec
  le code (`…/traque/#CODE`), que l'appareil photo de l'iPhone ouvre directement.

## Contraintes
- Pages statiques, sans étape de compilation. Leaflet et un générateur de QR code
  sont copiés dans le dépôt (pas de dépendance à un CDN).
- Cible web : avertissement « gardez la page ouverte et l'écran allumé » ; Wake Lock
  quand le navigateur le permet. Une cible web qui ferme la page rate ses envois.

## Approches envisagées
1. **Page statique en JS natif + Leaflet, publiée depuis la branche main** (retenue) :
   aucun outil de build, fichiers lisibles, déploiement immédiat par Pages.
2. Framework (React/Vite) + workflow de déploiement Pages : plus lourd, demande de
   changer la source Pages dans les réglages ; rien à y gagner pour ces écrans.
3. Page « chasseur seulement » : plus simple mais exclut les joueurs iPhone du rôle cible.

## Décidé avec l'utilisateur
- Les deux rôles sur le web, avertissement pour la cible web.
- Conseil « Ajouter à l'écran d'accueil » sur iPhone.
- Nouvelle clé de signature de l'APK, retirée du dépôt (devenu public) et rangée dans
  les secrets GitHub ; une dernière désinstallation sera nécessaire.

## Laissé au constructeur
- Organisation des fichiers web, style visuel (repris de l'appli), textes.
- L'appli Android met aussi le lien web dans son QR code et son message d'invitation,
  et son scanner accepte ce lien.

## Révision du 18/12/2026 : version web en spectateur
Le test réel a montré que ntfy.sh refuse depuis le 16/12/2026 tout envoi venant d'une page
web d'un autre site (HTTP 403 « blocked », documenté dans la page « Publishing from a website »
de ntfy). L'utilisateur a choisi la **version web spectateur** : la page lit les parties
(lecture autorisée) et n'envoie rien. Pas de création de partie, pas de rôle cible, pas
d'« Attrapé ! » sur le web. Le code complet reste derrière la constante `SPECTATOR` de
`web/ui.js`, pour le jour où un serveur ntfy personnel serait utilisé.

## Révision du 18/12/2026 (2) : passage à Firebase

Le relais ntfy.sh est remplacé par une base Firebase Realtime Database (offre gratuite Spark),
lue et écrite par son API REST, depuis l'appli comme depuis la page. La page web redevient un
joueur complet (créer, cible, chasseur, « Attrapé »). Format : `games/<canal>/<clé>` =
`{ t: heure serveur, d: contenu chiffré }`, même canal et même chiffrement qu'avant.
Lecture triée par clé à partir de la dernière clé lue (ou des 12 dernières heures).
Règles d'accès dans `database.rules.json`.
