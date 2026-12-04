# PyRenDiag Privacy Policy

_Effective date: 2026-12-04 · Applies to PyRenDiag 0.1.0-beta_

PyRenDiag is a free, open-source (GNU GPLv3) OBD-II diagnostic app. This policy explains, in plain language, what the app does with your data.

## Summary

**PyRenDiag collects, transmits, and shares zero user data.**

- No analytics, no advertising, no crash-reporting services, and no third-party SDKs.
- No user accounts and no servers operated by the developer.
- The app does not request the `INTERNET` permission and does not send any data over the network.

## Data stored on your device

The following files are created by the app and stay **strictly local on your device**, in the app's private storage:

| Data | Location | Purpose |
|------|----------|---------|
| TX/RX hex communication logs (rotating, capped in size) | `files/logs/` | Troubleshooting adapter communication |
| Pre-clear DTC snapshots (JSON: timestamp, VIN if reported by the vehicle, battery voltage, stored/pending fault codes) | `files/backups/` | Safety record saved automatically before fault codes are cleared |

- These files are never uploaded, synced, or shared by PyRenDiag.
- They are **excluded from Android Auto Backup (cloud backup) and from device-to-device transfer**.
- You can delete logs with **Clear Logs** in the app, or delete all app data by clearing storage or uninstalling the app.

## Permissions

- **Bluetooth "Nearby devices" (`BLUETOOTH_CONNECT`)** is requested solely to communicate with the **paired OBD-II adapter that you select**. On Android 11 and earlier, the legacy `BLUETOOTH` / `BLUETOOTH_ADMIN` permissions are used for the same purpose.
- PyRenDiag does **not** scan for nearby devices and does **not** request Location, contacts, camera, microphone, or storage permissions.

## Vehicle data

Data read from your vehicle (live parameters, fault codes, VIN) is displayed on screen and processed only on your device. The app does not transmit it anywhere.

## Children

The app does not knowingly collect any information from anyone, including children.

## Affiliation

PyRenDiag is an independent open-source tool and is not affiliated with, endorsed by, or sponsored by any vehicle manufacturer or OEM diagnostic tool vendor.

## Changes to this policy

If this policy changes, the updated version will be published in this repository with a new effective date.

## Contact

- Email: [oeladawy@protonmail.com](mailto:oeladawy@protonmail.com)
- GitHub Issues: <https://github.com/Omareladawy/PyRenDiag/issues>
