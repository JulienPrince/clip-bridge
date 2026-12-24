# clip-bridge

Presse-papiers partagé entre un Mac et un téléphone Android, sur le réseau local. Sans compte, sans cloud, sans télémétrie.

**État : étape 1** — texte du Mac vers le téléphone, en Wi-Fi. À venir : téléphone vers Mac, puis Bluetooth.

## Installer
```bash
./scripts/build-mac.sh                      # macos/dist/clip-bridge.app
cd android && ./gradlew assembleRelease     # demande JAVA_HOME (JDK 17+) et local.properties
adb install -r app/build/outputs/apk/release/app-release.apk
```
Sur le Mac : icône clip-bridge → « Associer un téléphone… ». Sur le téléphone : « Associer mon Mac », puis scanner le code.

## Tester
```bash
swift test --package-path macos
./scripts/test-interop.sh        # code Android contre le vrai serveur Swift
./scripts/check-local-only.sh    # aucune adresse Internet dans le code
```

## Sécurité
- Chiffrement Noise IK / IKpsk2 (X25519, AES-GCM, SHA-256), vérifié avec des vecteurs publics. Détails : [protocol/PROTOCOL.md](protocol/PROTOCOL.md).
- QR code à usage unique, valable 2 minutes. Clés dans le Trousseau (Mac) et protégées par l'Android Keystore (téléphone).
- Connexions limitées aux adresses IPv4 privées.
- Les copies marquées secrètes et celles des gestionnaires de mots de passe connus ne sont pas envoyées. Un mot de passe copié depuis une autre appli ou un site web peut l'être.
- La permission Android `INTERNET` est nécessaire pour le Wi-Fi local : la limite au réseau local vient du code, pas du système.
