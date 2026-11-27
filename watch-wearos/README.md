# ⌚ Montre « sous canapé » (mission 1)

Appli Wear OS pour la **Galaxy Watch SM-R800**, flashée sous Wear OS 3.5 avec le portage
[Depth118/galaxy-watch-wearos](https://github.com/Depth118/galaxy-watch-wearos). La montre se présente comme une
« Google Pixel Watch » sous Android 11. Sous Tizen, l'appli ne pouvait pas être signée : Samsung ne délivre plus
de certificat pour les montres.

| Moment | Écran | La montre |
|---|---|---|
| TV en direct BFM ou en introduction | morse sombre, « EN ATTENTE » | rien |
| Salle de crise affichée (fin de l'intro) | « TRANSMISSION INTERROMPUE / agent non détecté » | **sonne** (volume alarme max) et vibre, jusqu'à ce qu'on la porte |
| Au poignet | morse cyan, « TRANSMISSION EN COURS » | vibre **SOUS CANAPE** en morse, en boucle (19 s + 3 s de pause) |
| Retirée | « TRANSMISSION INTERROMPUE / agent non détecté » | se tait ; remise au poignet, le morse reprend (elle ne resonne pas) |
| Clé USB de la mission 1 branchée sur le Pi, montre portée | cocarde tricolore plein écran, compte à rebours jusqu'à minuit | plus de vibration |
| Clé 1 récupérée, montre retirée | cocarde, « AGENT NON DÉTECTÉ » à la place du compte à rebours | vibre en continu jusqu'à ce qu'on la remette |
| « ↺ Revenir au direct BFM » dans l'admin | | nouvelle partie : elle resonnera à la prochaine salle de crise |

L'admin (carte « Montre ») affiche la connexion, l'état, le poignet et la batterie. Elle a aussi deux boutons :
- **🔔 Faire sonner** fait sonner la montre quelle que soit la phase ; au poignet, elle passe au morse.
- **🔕 Arrêter** la rend muette.

Le forçage dure jusqu'au prochain changement de phase. La clé 1 l'emporte sur tout forçage, et la récupérer
l'annule.

« Au poignet » vient du capteur Samsung « porté / retiré » (lecteur optique sous la montre). Le pouls sert de
secours.

## Kiosque

L'appli remplace l'écran d'accueil : elle s'affiche au démarrage, et le bouton du bas y ramène. Le bouton du haut
et le balayage ne la ferment pas.

- **Sortir** : appuie **5 fois rapidement sur le bouton du haut**, puis tape le code **1664**. Tu retrouves le
  cadran normal pendant 15 minutes, ou jusqu'à ce que le jeu ait besoin de l'écran (sonnerie, morse, clé 1), ou
  jusqu'au redémarrage.
- L'appli repasse seule au premier plan quand le jeu en a besoin : `--install` lui accorde pour cela la
  permission de s'afficher par-dessus les autres applis.
- **Rendre le cadran pour de bon** : `./build.sh --restore-home`. Pour revenir au kiosque : `./build.sh --install`.
- **Désinstaller** : `./build.sh --restore-home` puis `adb -s <montre> uninstall fr.nouvelan2027.montre`.
- Le kiosque n'est pas total : l'appui long sur le bouton du bas (menu d'extinction) reste possible. Wear OS ne
  permet pas de le bloquer sur une montre liée à un compte Google.

## Construire et installer

Il faut le même SDK Android que `tv-kiosk/` (build-tools 37, android-30), sans Gradle, et adb Windows
(`C:\platform-tools`).

```bash
cd watch-wearos
./build.sh --install            # WATCH=192.168.1.197:45455 par défaut
```

`--install` fait cinq choses :
- installe l'appli ;
- accorde l'accès aux capteurs du corps ;
- exclut l'appli de la mise en veille réseau ;
- la définit comme écran d'accueil ;
- la lance.

**Débogage adb** : sur la montre, active Options pour les développeurs › Débogage sans fil. La première fois,
associe le PC avec « Associer un nouvel appareil » : `adb pair <IP:port> <code>`. Ensuite, si le port a changé,
`adb mdns services` donne celui de la montre.

**Logs** : `adb -s <montre> logcat | grep " montre "`.

**Tester sans le Pi** : `adb shell am start -n fr.nouvelan2027.montre/.MainActivity -e test morse` (ou
`ringing`, `idle`, puis `auto` pour revenir au jeu). Le shell adb ne peut pas faire vibrer la montre lui-même.

L'adresse du Pi et les timings du morse sont en tête de `WatchService.java`. Le dessin du morse se trouve dans
`art/morse.html` ; il est rendu en PNG avec Chrome sans fenêtre (headless) dans `res/drawable-nodpi/morse.png`.

## Pièges connus

- Android 11 coupe toute vibration quand l'écran s'éteint. Le morse est donc envoyé signal par signal, et le
  signal en cours est relancé à l'extinction de l'écran.
- Wear OS fait passer les applis par le Bluetooth du téléphone, et par là le Pi n'est pas joignable. L'appli
  demande donc le Wi-Fi et y lie sa connexion.
- La montre doit être sur le même Wi-Fi que le Pi.

## Avant la partie

1. Charge la batterie : le processeur reste éveillé pendant tout le jeu.
2. Vérifie dans la carte Montre de l'admin qu'elle est « Connectée ».
3. Fais un essai avec **Faire sonner** puis **Arrêter**.
4. Cache la montre.
