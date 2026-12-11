# LeafSound

**LeafSound** est le projet audio de l'écosystème LeafVibe : une application Android et multiplateforme orientée musique, podcasts, apprentissage musical et création audio, avec priorité au fonctionnement hors ligne.

## Objectifs
- Lire et organiser les fichiers audio locaux, sans publicité.
- Gérer bibliothèque, favoris, files d'attente et playlists.
- Connecter les bibliothèques Shazam et Spotify via LeafSync, dans les limites des API officielles.
- Découvrir et suivre des podcasts.
- Apprendre la musique, jouer d'instruments virtuels et composer.
- Enregistrer, mixer et exporter de l'audio.
- Créer des performances algorithmiques / algorave en direct.
- Fonctionner hors ligne pour toutes les fonctions qui ne nécessitent pas un service externe.

## Modules prévus

| Module | Rôle |
|---|---|
| LeafPlayer | Lecteur de fichiers audio locaux |
| LeafLibrary | Bibliothèque locale et métadonnées |
| LeafFavorites | Favoris |
| LeafPlaylists | Playlists locales et listes intelligentes |
| LeafPodcast | Podcasts |
| LeafSync | Synchronisation Shazam ↔ Spotify |
| LeafConnect | Ouverture et connexion aux services externes |
| LeafStudio | Studio multipiste, mixage et export |
| LeafSynth | Synthétiseurs et instruments virtuels |
| LeafKeys | Piano, clavier et apprentissage des notes |
| LeafDrums | Batterie, percussions et séquenceur |
| LeafGuitar | Guitare et instruments à cordes virtuels |
| LeafRecorder | Enregistrement audio |
| LeafEffects | Effets et traitement |
| LeafMixer | Mixage et pistes |
| LeafConverter | Conversion de formats pris en charge |
| LeafVisualizer | Visualisations audio |
| LeafLearn | Cours, exercices et progression |
| LeafAlgoRave | Composition algorithmique et performances live |

## Écouter la musique
LeafPlayer lit les fichiers audio locaux compatibles depuis le téléphone, une carte SD ou un support USB accessible. Il gère la recherche, les pochettes, les files d'attente, les playlists, les favoris, la lecture en arrière-plan et les sorties audio compatibles, dont Bluetooth.

Les morceaux Spotify ne sont pas téléchargés ni réémis par LeafSound. LeafConnect ouvre le contenu dans l'application Spotify officielle et LeafSync gère les métadonnées et les playlists avec les autorisations prévues par Spotify. Les fonctions Spotify dépendantes du compte ou de l'accès développeur seront clairement signalées.

## LeafSync — Shazam ↔ Spotify
- Importer un export ou des données partagées depuis Shazam.
- Rechercher les titres correspondants dans Spotify.
- Afficher les correspondances fortes, ambiguës et introuvables.
- Prévisualiser les ajouts et demander confirmation.
- Ajouter les titres validés à une playlist choisie, par défaut « Mes titres Shazam ».
- Détecter les doublons, conserver un historique et permettre la reprise.
- Ne jamais modifier la bibliothèque Shazam source ni supprimer automatiquement des titres Spotify.

Shazam ne doit pas être considéré comme disposant d'une API publique exploitable par défaut. Aucun scraping ou contournement de connexion. Spotify utilise son API officielle et OAuth 2.0 ; les fonctions disponibles dépendent des conditions et accès accordés à l'application.

## Composition et apprentissage
LeafStudio doit proposer un séquenceur multipiste, piano roll, pistes audio et MIDI lorsque pris en charge, métronome, tempo, gamme, accords, effets, enregistrement et export.

LeafLearn accompagne chaque instrument avec des leçons progressives, schémas de notes, exercices rythmiques, accords, gammes, entraînement à l'oreille, métronome, objectifs et suivi de progression. Les exercices doivent fonctionner hors ligne.

LeafAlgoRave permet de créer et modifier des motifs rythmiques et mélodiques pendant leur lecture. Une intégration ou adaptation de Strudel/TidalCycles pourra être étudiée après vérification des licences, compatibilité Android, performances et exigences de publication du code source.

## Principes techniques
- Android en priorité, architecture modulaire.
- Lecture locale hors ligne, moteur audio indépendant des services externes.
- Jetons OAuth stockés de façon sécurisée, jamais dans Git.
- Aucune publicité intégrée et aucun abonnement LeafSound.
- Respect des licences open source, API et conditions des services tiers.

## État du projet
Ce dépôt constitue le point de départ documentaire. Les modules et fonctions ci-dessus sont des objectifs de conception, pas des fonctions déclarées implémentées.

## Documentation
- [Spécification LeafSync — Shazam ↔ Spotify](docs/LEAFSYNC_SHAZAM_SPOTIFY.md)
- [Lecteur, studio, instruments, apprentissage et algorave](docs/LEAFSOUND_AUDIO_STUDIO.md)


## LeafSound 0.13 — audio continu, Bluetooth et playlists hiérarchiques

- Moteur audio indépendant de l'écran principal via MediaSessionService.
- Gestion du focus audio Android, des interruptions et de la déconnexion des écouteurs avec ExoPlayer.
- Notification multimédia Android avec commandes de lecture, accès à l'application, playlist suivante et aléatoire sur les interfaces compatibles.
- Détection des sorties audio Bluetooth A2DP/BLE, filaires et USB ; la sélection de la sortie reste contrôlée par Android.
- Bibliothèque organisée par catégorie, sous-catégorie et playlists associées, avec sauvegarde JSON.
- Réglages d'aide pour les notifications Android et l'optimisation batterie Samsung.


## LeafSound 0.14 — organisation et sauvegarde continue

- Accès rapide aux favoris, aux écoutes récentes et aux recommandations locales (basées sur les favoris et le nombre d'écoutes, sans profilage distant).
- Historique d'écoute et compteurs conservés localement.
- Partage d'un fichier audio via la feuille de partage Android ; les droits de lecture du fichier sont transmis à l'application destinataire.
- Lecture des métadonnées intégrées (artiste, album, titre, durée) pour les fichiers dont les tags sont accessibles ; les métadonnées absentes ne sont pas inventées.
- Instantané JSON automatique privé dans le stockage interne de l'application à chaque sauvegarde de bibliothèque. L'export JSON vers un emplacement choisi reste disponible pour déplacer une sauvegarde hors du téléphone.
- Le JSON conserve les URI et métadonnées de bibliothèque, pas les fichiers audio eux-mêmes. Les URI SAF et autorisations d'accès peuvent devoir être réattribuées sur un autre appareil.

## Priorités de développement restantes

1. **P0 — fiabilité du lecteur :** tests réels écran éteint, appels, navigation GPS, Bluetooth A2DP/BLE, reconnexion, casque et Android Auto ; reprise et file d'attente après interruption.
2. **P1 — bibliothèque :** édition manuelle artiste/album, scan incrémental SD/USB, détection de doublons par empreinte, filtres et playlists intelligentes.
3. **P2 — échange Leaf :** paquet d'échange versionné (JSON + fichiers audio sélectionnés), manifeste, empreintes SHA-256, aperçu avant import et détection de doublons. Ne jamais synchroniser des URI locales comme si elles étaient portables.
4. **P3 — création :** projets LeafStudio indépendants de la lecture, sauvegarde automatique par projet, séquenceur, piano roll, instruments et export WAV/OGG. Les flux de services de streaming ne sont pas importables dans le mixeur.
5. **P4 — sécurité :** coffre local optionnel pour projets et jetons, Android Keystore, permissions minimales, export chiffré facultatif et confirmation avant partage externe.

L'instantané automatique est privé à l'application : il protège contre une fermeture ou une modification accidentelle, mais ne remplace pas une copie JSON exportée sur carte SD ou USB.


## LeafSound 0.15.0 — audio et bibliothèque

- Les nouveaux fichiers découverts dans le dossier SD sont ajoutés à la bibliothèque générale, jamais automatiquement à la playlist actuellement active.
- Indexation des tags artiste, album, titre et durée exécutée en arrière-plan.
- Navigation de la bibliothèque par artiste et album, recherche dans les titres, artistes et albums.
- Détection indicative des doublons à partir du titre, de l'artiste et de la durée ; aucune suppression automatique.
- Les sorties audio sont surveillées pendant que l'application est au premier plan ; les changements de périphérique déclenchent une actualisation de l'état.
- Le lecteur reste fondé sur Media3 MediaSessionService, avec gestion de l'audio focus, du retrait casque et des commandes média Android/Bluetooth.

L'indexation des tags dépend des métadonnées intégrées et des autorisations de lecture fournies par Android. Les fichiers sans tags exploitables restent accessibles par leur nom. La lecture Bluetooth réelle, les interruptions et la reprise doivent être validées sur les appareils cibles.

## LeafSound 0.16.0 — catégories corrigées et interface allégée

- Chaque playlist créée depuis une sous-catégorie est immédiatement rattachée à cette sous-catégorie, puis l'application propose de sélectionner les morceaux à y ajouter.
- La sélection et la lecture d'une catégorie legacy utilisent désormais uniquement les morceaux affectés à cette catégorie, au lieu de retomber sur toute la bibliothèque.
- Les catégories de départ sont réduites à quelques grands genres ; les sous-catégories et playlists sont créées au fur et à mesure, là où elles doivent se trouver.
- Les outils de bibliothèque (dossier SD, scan, ajout ponctuel, indexation et navigation artiste/album) sont regroupés dans un seul accès.
- Les actions de chaque morceau sont regroupées dans un menu contextuel au lieu d'afficher plusieurs boutons côte à côte.
- La hiérarchie proposée est : catégorie principale → sous-catégorie → playlists personnelles.


## LeafSound 0.16.1 — affichage strict de la playlist active

- Le bouton de gestion des morceaux ouvre directement la sélection de titres de la playlist active, sans basculer vers toute la bibliothèque.
- Après l'ajout ou le retrait d'un titre depuis le menu contextuel, l'affichage revient à la playlist active (sauf si l'utilisateur travaille dans un univers/catégorie).
- La liste principale reste donc cohérente avec la playlist sélectionnée ; « Toute la bibliothèque » reste un filtre volontaire et séparé.
