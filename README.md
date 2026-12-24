# clip-bridge

Presse-papiers partagé entre un Mac et un téléphone Android, sur le réseau local. Sans compte, sans cloud, sans télémétrie.

**État : étape 2** — texte dans les deux sens, en Wi-Fi. À venir : Bluetooth en secours.

## Installer
```bash
./scripts/build-mac.sh                      # macos/dist/clip-bridge.app
cd android && ./gradlew assembleRelease     # demande JAVA_HOME (JDK 17+) et local.properties
adb install -r app/build/outputs/apk/release/app-release.apk
```
Sur le Mac : icône clip-bridge → « Associer un téléphone… ». Sur le téléphone : « Associer mon Mac », puis scanner le code.

Pour envoyer les copies du téléphone : activer « Envoyer mes copies au Mac », puis clip-bridge dans Accessibilité. Secours manuel : tuile « Envoyer au Mac » ou menu Partager.

## Tester
```bash
swift test --package-path macos
./scripts/test-interop.sh        # code Android contre le vrai serveur Swift
./scripts/test-phone.sh          # essais réels, téléphone branché et déverrouillé (installer d'abord :testpad)
./scripts/check-local-only.sh    # aucune adresse Internet dans le code
```

## Sécurité
- Chiffrement Noise IK / IKpsk2 (X25519, AES-GCM, SHA-256), vérifié avec des vecteurs publics. Détails : [protocol/PROTOCOL.md](protocol/PROTOCOL.md).
- QR code à usage unique, valable 2 minutes. Clés dans le Trousseau (Mac) et protégées par l'Android Keystore (téléphone).
- Connexions limitées aux adresses IPv4 privées.
- Les copies marquées secrètes et celles des gestionnaires de mots de passe connus ne sont pas envoyées. Un mot de passe copié depuis une autre appli ou un site web peut l'être.
- Sur le téléphone, les copies marquées sensibles et celles des applis exclues ne partent pas. Le service d'accessibilité ne peut ni lire le contenu de l'écran ni agir (`canRetrieveWindowContent=false`).
- La permission Android `INTERNET` est nécessaire pour le Wi-Fi local : la limite au réseau local vient du code, pas du système.
