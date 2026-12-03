# PyRenDiag — Agent & Architecture Rules

These permanent project, safety, licensing, and architecture rules govern all development in **PyRenDiag**. Every change must comply with them strictly.

---

## Project & Build Constraints

- **App**: PyRenDiag (`package: io.github.omareladawy.pyrendiag`).
- **Stack**: Kotlin + Jetpack Compose (Material Design 3 Dark Mode), `minSdk = 26`, `compileSdk = 37`, `targetSdk = 37`.
- **License**: GNU GPLv3. Use **open-source dependencies ONLY** (no closed-source SDKs, analytics, or crash reporters).
- **Build Hygiene**:
  - Do **NOT** upgrade Gradle, AGP, or Kotlin versions unless strictly required to fix a build error.
  - Do **NOT** add Hilt, Dagger, KSP, Room, or unnecessary navigation libraries—use simple manual dependency injection via an `Application`-scoped `AppContainer` and lightweight state-based screen navigation.

---

## Phased Roadmap

### Current Phase — Beta 0.1 (Google Play Closed Testing)
- **In Scope**:
  - Standard OBD-II (SAE J1979 Modes `01`, `03`, `04`, `07`, `09`).
  - Bluetooth Classic RFCOMM (bonded devices only, `BLUETOOTH_CONNECT`, no Location permission).
  - Raw ELM327 Terminal.
  - Rotating TX/RX hex logger.
  - Virtual Demo Mode.
  - Clone ELM327 probe.
  - Automatic pre-clear DTC snapshot backup.
  - Tiered battery voltage safety guard.
- **Explicitly OUT of Scope for Beta 0.1**:
  - **NO** Wi-Fi transport.
  - **NO** `ForegroundService`.
  - **NO** Chaquopy / PyRen3 dependency yet.
  - **NO** "Coming Soon" or disabled placeholder UI buttons.

### Future Phase — v1.0 (Post-Beta)
- Plug unmodified upstream **PyRen3** (Python 3 via Chaquopy) into `RawByteTransport` via a thin `mod_elm.Port` bridge for user-imported diagnostic `.zip` archives (**never** rewrite UDS / KWP2000 / ISO-TP or XML parsing in Kotlin).
- Expose **ONLY** safe read-only diagnostics (ECU scan, live parameters/states, DTCs + freeze frames, read-only system config) and Clear DTC (with automatic pre-clear ECU dump/fault backup).
- Add Wi-Fi TCP transport (`192.168.0.10:35000` bound to `TRANSPORT_WIFI` via `ConnectivityManager`) and `DiagnosticForegroundService` (`FOREGROUND_SERVICE_CONNECTED_DEVICE`) observing `AppContainer`'s session state.

### Future Phase — v1.1
- Add CLIP Actuator Tests (`AC` — lights, mirrors, fans, relays) with mandatory prerequisite confirmation dialogs, voltage checks, and an abort button.

### Permanently Out of Scope (Hard-Blocked for Vehicle Safety)
- **NO** DDT2000 / EEPROM writing.
- **NO** `CF` (Changing Configuration).
- **NO** `VP` (VIN Programming).
- **NO** `SC` (CLIP Scenarios).
- **NO** general `RZ` adaptation resets.

### Play Store Copy Rule
- In Beta 0.1 UI strings, app name, and icons, **NEVER** use automaker or OEM tool trademarks (no `"Renault"`, `"Dacia"`, or `"CLIP"`).
- Use neutral OBD-II terminology and include a short non-affiliation disclaimer in Settings / About.

---

## Transport & Session Architecture (Mandatory for v1.0 PyRen3 Compatibility)

- **Pure JVM `transport/` Package**:
  - Keep `io.github.omareladawy.pyrendiag.transport` pure Kotlin/JVM with **NO** Android `Context` or `android.*` dependency (pass `logDir: File` into the logger) so JVM unit tests run cleanly without Robolectric.

- **Two-Layer I/O Split**:
  1. **`RawByteTransport`** (pyserial-compatible raw byte stream):
     - Members: `connect()`, `disconnect()`, `isConnected: Boolean`, `write(bytes: ByteArray)`, `read(maxBytes: Int, timeoutMs: Long, cancelFlag: AtomicBoolean): ByteArray`, `availableBytes(): Int`, `clearInputBuffer()`.
     - **Strict `read()` Contract**:
       - Return immediately once `1..maxBytes` are available (do **NOT** block waiting to fill `maxBytes`).
       - Return an empty `ByteArray` **ONLY** if `0` bytes arrive before `timeoutMs` expires.
       - Throw `TransportCancelledException` if `cancelFlag` is set.
       - Throw `TransportDisconnectedException` on EOF / stream close (including Bluetooth `InputStream.read()` returning `-1` on API 37+).
     - Wrap `RawByteTransport` with `LoggingTransportWrapper` so all TX/RX frames (Kotlin OBD-II now, PyRen3 later) are logged identically in `filesDir/logs/` (rotating: max 5 files, 2 MB each, UTC timestamp, TX/RX hex + ASCII preview).
  2. **`ElmCommandClient`** (sits above `RawByteTransport`):
     - Handles ASCII command sending terminated with `'\r'` (CR), reading until the ELM327 `'>'` prompt, stripping echoed commands/whitespace, enforcing per-command timeouts, and propagating cooperative `cancelFlag: AtomicBoolean` cancellation.

- **Threading & Lifecycle**:
  - All ELM327 I/O runs on a single dedicated background JVM thread via a generic `ElmSessionExecutor` exposing a coroutine-friendly `suspend fun <T> execute(block: (AtomicBoolean) -> T): T` API (not hardcoded to `String` commands, so both Kotlin OBD-II and future blocking PyRen3 calls serialize cleanly on the same thread) plus a `cancelCurrent()` trigger.
  - Session state and `ElmSessionExecutor` live in an `Application`-scoped `AppContainer` (surviving screen rotation) and expose UI state to Compose via `StateFlow`.
  - Enforce an `ATWS` / `ATZ` session reset boundary whenever switching modes over an active connection.

- **Android 17 (API 37) UI Rules**:
  - Handle edge-to-edge `WindowInsets` (`safeDrawing` and `imePadding`, using `consumeWindowInsets` to prevent double inset padding) explicitly on every screen.
  - Keep all Compose layouts responsive and resizable for large screens and orientation changes.
