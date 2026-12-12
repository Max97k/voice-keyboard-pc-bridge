# Security Policy

## Supported Versions

| Version | Supported |
| :--- | :--- |
| `0.7.x` | Yes |
| `< 0.7.0` | No (upgrade to the latest release) |

## Reporting a Vulnerability

Please **do not** report security vulnerabilities through public GitHub issues.

Report vulnerabilities privately through GitHub Security Advisories:

- https://github.com/Max97k/voice-keyboard-pc-bridge/security/advisories/new

Include the affected component, reproduction steps, and potential impact. You should receive an acknowledgment within 7 days.

## Security Scope

- Android floating voice overlay app (`com.max97k.akeyboard`), permissions (`RECORD_AUDIO`, `SYSTEM_ALERT_WINDOW`, `BLUETOOTH_CONNECT`, `POST_NOTIFICATIONS`), and `FLAG_SECURE` / encrypted local Gemini API key storage.
- Windows Bluetooth Classic RFCOMM bridge scripts (`tools/akeyboard_bridge.py`, `tools/akeyboard_bridge.min.py`).
- Third-party dependency supply chain (`CycloneDX` SBOM and `Licensee` license inventory).

## Supply-Chain & License Transparency

Every release starting with `v0.7.0` attaches machine-verifiable supply-chain and license compliance artifacts to its GitHub Release:

- `akeyboard-v<version>-sbom.cdx.json` — CycloneDX 1.6 SBOM covering `releaseRuntimeClasspath` with component hashes and dependency graph.
- `akeyboard-v<version>-licenses.json` — Complete Licensee third-party artifact and SPDX license inventory (also bundled inside the Android AAB at `assets/app/cash/licensee/artifacts.json` and viewable in Settings -> Open-source licenses).
- `akeyboard-v<version>-SHA256SUMS.txt` — SHA-256 digests for the attached compliance artifacts.
