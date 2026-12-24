# clip-bridge

Presse-papiers partagé entre un Mac et un téléphone Android, en Wi-Fi local ou en Bluetooth. Sans compte, sans cloud, sans télémétrie.

**État** — texte et images dans les deux sens, en Wi-Fi, avec le Bluetooth en secours pour le texte. Images : PNG et JPEG, 10 Mo au plus, les autres formats sont convertis. À venir : historique.

## Installer
Fichiers dans l'onglet **Releases** du dépôt.

**Mac** (macOS 14 ou plus, puce Apple ou Intel) : ouvrir le `.zip`, glisser `clip-bridge.app` dans Applications, puis l'ouvrir. L'appli n'est pas validée par Apple : si macOS la bloque, aller dans Réglages Système → Confidentialité et sécurité → « Ouvrir quand même ».

**Téléphone** (Android 14 ou plus) : ouvrir le `.apk` et accepter l'installation depuis cette source. Si l'interrupteur d'accessibilité est grisé : Infos de l'appli clip-bridge → menu ⋮ → « Autoriser les paramètres restreints ».

**Relier** : icône clip-bridge sur le Mac → « Associer un téléphone ». Sur le téléphone : « Associer mon Mac », puis scanner le code.

Pour envoyer les copies du téléphone : activer « Envoyer au Mac », puis clip-bridge dans Accessibilité. Secours manuel : tuile « Envoyer au Mac » ou menu Partager.

## Compiler
```bash
./scripts/build-mac.sh                      # macos/dist/clip-bridge.app (Apple et Intel)
cd android && ./gradlew assembleRelease     # demande JAVA_HOME (JDK 17+) et local.properties
```

## Tester
```bash
swift test --package-path macos
./scripts/test-interop.sh        # code Android contre le vrai serveur Swift
./scripts/test-phone.sh          # essais réels, téléphone branché et déverrouillé (installer d'abord :testpad)
./scripts/test-bluetooth.sh      # essais réels en Bluetooth, coupe puis rallume le Wi-Fi du téléphone
./scripts/test-images.sh         # essais réels des images, coupe puis rallume le Wi-Fi du téléphone
./scripts/check-local-only.sh    # aucune adresse Internet dans le code
```

## Sécurité
- Chiffrement Noise IK / IKpsk2 (X25519, AES-GCM, SHA-256), vérifié avec des vecteurs publics. Détails : [protocol/PROTOCOL.md](protocol/PROTOCOL.md).
- QR code à usage unique, valable 2 minutes. Clés dans le Trousseau (Mac) et protégées par l'Android Keystore (téléphone).
- Connexions limitées aux adresses IPv4 privées, ou au Bluetooth pour un téléphone déjà associé. À portée Bluetooth, on peut voir qu'un Mac utilise clip-bridge, pas lire les copies.
- Les copies marquées secrètes et celles des gestionnaires de mots de passe connus ne sont pas envoyées. Un mot de passe copié depuis une autre appli ou un site web peut l'être.
- Sur le téléphone, les copies marquées sensibles et celles des applis exclues ne partent pas. Le service d'accessibilité ne peut ni lire le contenu de l'écran ni agir (`canRetrieveWindowContent=false`).
- La permission Android `INTERNET` est nécessaire pour le Wi-Fi local : la limite au réseau local vient du code, pas du système.

## Licence
[MIT](LICENSE)
