# Security Policy

## Reporting a Vulnerability

DialMesh is an open-source, offline Bluetooth voice and messaging application maintained by **MarceloupOff**.

If you discover a security vulnerability (in encryption, Bluetooth transport, media handling, or Android permissions), please report it responsibly:

- Open a **Private Security Advisory** on GitHub: `https://github.com/MarceloupOff/DialMesh/security/advisories/new`
- Please do **not** publish exploit details publicly before a fix is released.

## Security Guarantees

- **Zero Internet / Zero Location**: DialMesh does not request `INTERNET` or location permissions.
- **End-to-End Encryption**: `X25519` + `HKDF-SHA256` + `ChaCha20-Poly1305` + `Ed25519` signatures, with keys protected by `AndroidKeyStore` (`AES-256-GCM`).
- **Official APK Verification**: Official releases are signed exclusively with MarceloupOff's private Release signing key (SHA-256 fingerprint published in `README.md`).
