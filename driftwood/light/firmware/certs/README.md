# Root CA certificates

The firmware checks the server certificate of `api.oceanlive.org` against the root CAs in this folder. Peer verification is always required, so the build stops if this folder has no `.pem` file.

Put one PEM file per root CA here (any file name ending in `.pem`; they are loaded in name order). Each one goes into its own modem security tag, starting at `CONFIG_OL_SEC_TAG_BASE` (4200).

Cloudflare picks the Universal SSL certificate authority itself, so the device needs the ECDSA roots of every CA it may use (protocol-v1.md section 1.5):

| File (suggested) | Root |
|---|---|
| `10-isrg-root-x1.pem` | ISRG Root X1 (Let's Encrypt) |
| `11-isrg-root-x2.pem` | ISRG Root X2 (Let's Encrypt, ECDSA) |
| `20-gts-root-r1.pem` | GTS Root R1 (Google Trust Services) |
| `21-gts-root-r4.pem` | GTS Root R4 (Google Trust Services, ECDSA) |
| `30-ssl-com-ecc.pem` | SSL.com Root Certification Authority ECC |
| `40-usertrust-ecc.pem` | USERTrust ECC Certification Authority (Sectigo, backup certificates) |

Get each file from the CA's own website and check its SHA-256 fingerprint against the one the CA publishes. Before a release, check Cloudflare's current list of certificate authorities (developers.cloudflare.com, SSL/TLS, "Certificate authorities"), because it changes.

Not verified: whether the modem's credential storage holds all six. If it does not, start with the ECDSA roots (ISRG X2, GTS R4, SSL.com ECC, USERTrust ECC) and test on the bench (protocol section 10).
