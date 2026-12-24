# Protocole clip-bridge v1

Le téléphone se connecte au Mac en TCP (IPv4, adresse privée uniquement), ou en Bluetooth si le Wi-Fi ne marche pas. Les octets échangés sont les mêmes.

## QR code d'association
`clipbridge://pair?v=1&k=<clé publique du Mac>&s=<secret de 32 octets>&p=<port>&h=<ip,ip>&n=<nom>`
Clé et secret en base64url sans remplissage. Secret valable 2 minutes, une seule association.

## Découverte
Service Bonjour `_clipbridge._tcp`, nom `clip-bridge-` + 8 premiers hexas du SHA-256 de la clé publique du Mac.

## Bluetooth
Le Mac est périphérique BLE. Il annonce un service dont l'UUID est formé des 16 premiers octets de SHA-256(`clip-bridge bluetooth` + clé publique du Mac).
Ce service a une caractéristique en lecture, `8C1F0B5E-6E1A-4F0B-9C5D-2B7A3F4E9D10` : le numéro du canal L2CAP (PSM), sur 2 octets gros-boutistes. Il change à chaque lancement.
Le téléphone lit ce numéro puis ouvre le canal, sans jumelage ni chiffrement système : la protection vient de Noise. L'association (mode 0) y est refusée.

## Connexion
1. Le téléphone envoie 5 octets : `CLB1` + mode (0 = association, 1 = connexion). Ils servent de prologue Noise.
2. Association : `Noise_IKpsk2_25519_AESGCM_SHA256`. Connexion : `Noise_IK_25519_AESGCM_SHA256`. Téléphone = initiateur. Chaque charge utile contient un octet de capacités : bit 0 = sait recevoir des images. Les versions avant la 0.5.0 l'envoient vide et ne la lisent pas.
3. Le téléphone envoie `hello`. Le Mac ne fait confiance à la session, et n'enregistre une association, qu'après l'avoir déchiffré.
4. Le Mac répond `hello`. Le téléphone n'enregistre l'association qu'à ce moment.

## Trames
Longueur sur 2 octets (gros-boutiste) + message Noise. Une fois déchiffré : 1 octet (1 = dernier morceau, 0 = suite) + données. Message réassemblé : 1 Mo + 64 octets au plus, ou 10 Mo + 64 octets pour une image.

## Messages
| Type | Nom | Contenu |
|---|---|---|
| 1 | hello | nom de l'appareil, UTF-8 |
| 2 | clip | identifiant (16 octets) + texte UTF-8 |
| 3 | ping | vide |
| 4 | pong | vide |
| 5 | ack | identifiant (16 octets) |
| 6 | image | identifiant (16 octets) + format (1 = PNG, 2 = JPEG) + données |

Une image n'est envoyée qu'en Wi-Fi, à un appareil qui a annoncé savoir la recevoir. En Bluetooth, elle attend.

Une copie est renvoyée après une coupure tant que son `ack` n'est pas arrivé (téléphone : 1 minute, Mac : 30 minutes). Le récepteur ignore un identifiant identique au dernier reçu.
