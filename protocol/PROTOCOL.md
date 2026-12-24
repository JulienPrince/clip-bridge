# Protocole clip-bridge v1

Le téléphone se connecte au Mac en TCP (IPv4, adresse privée uniquement).

## QR code d'association
`clipbridge://pair?v=1&k=<clé publique du Mac>&s=<secret de 32 octets>&p=<port>&h=<ip,ip>&n=<nom>`
Clé et secret en base64url sans remplissage. Secret valable 2 minutes, une seule association.

## Découverte
Service Bonjour `_clipbridge._tcp`, nom `clip-bridge-` + 8 premiers hexas du SHA-256 de la clé publique du Mac.

## Connexion
1. Le téléphone envoie 5 octets : `CLB1` + mode (0 = association, 1 = connexion). Ils servent de prologue Noise.
2. Association : `Noise_IKpsk2_25519_AESGCM_SHA256`. Connexion : `Noise_IK_25519_AESGCM_SHA256`. Téléphone = initiateur, charges utiles vides.
3. Le téléphone envoie `hello`. Le Mac ne fait confiance à la session, et n'enregistre une association, qu'après l'avoir déchiffré.
4. Le Mac répond `hello`. Le téléphone n'enregistre l'association qu'à ce moment.

## Trames
Longueur sur 2 octets (gros-boutiste) + message Noise. Une fois déchiffré : 1 octet (1 = dernier morceau, 0 = suite) + données. Message réassemblé : 1 Mo de texte + 64 octets au plus.

## Messages
| Type | Nom | Contenu |
|---|---|---|
| 1 | hello | nom de l'appareil, UTF-8 |
| 2 | clip | identifiant (16 octets) + texte UTF-8 |
| 3 | ping | vide |
| 4 | pong | vide |
| 5 | ack | identifiant (16 octets) |
