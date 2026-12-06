# Security Policy

## Security Architecture Summary

DialMesh is designed for private, offline Bluetooth voice communication:
- **Zero Internet / Zero Location Permissions**: Enforced by manifest audit tests (`AppModuleTest`).
- **End-to-End Encryption (E2EE)**: `Ed25519` long-term identities (`AndroidKeyStore` AES-256-GCM), ephemeral `X25519` key exchange, `ChaCha20-Poly1305` AEAD with AAD binding, 128-packet sliding-window anti-replay protection, and `HKDF-SHA256` key rotation.
- **Opaque Relays**: Application-layer relays never decrypt voice payloads and are strictly disabled by default (`opt-in`).
- **Sanitized Diagnostics**: Logs and exported diagnostic reports pass through `LogSanitizer`.

For deep technical specifications, see [docs/SECURITY.md](docs/SECURITY.md).

## Supported Versions

| Version | Supported |
|---|---|
| `3.0.x` (`v3.0-premium`) | Yes |
| `< 3.0.0` | No |

## Reporting a Vulnerability

Please **do not** report security vulnerabilities through public GitHub issues.

Instead, report vulnerabilities privately using **GitHub Security Advisories** ("Report a vulnerability" in the Security tab of `MarceloupOff/DialMesh`).

Please include:
- A clear description of the vulnerability and its potential impact (cryptography, protocol framing, Bluetooth/GATT handling, permission boundary, or DoS).
- Steps to reproduce or a minimal proof of concept.
- Affected Android version(s), device model(s), and DialMesh version/commit hash.

We aim to acknowledge reports promptly and coordinate a fix before public disclosure.
