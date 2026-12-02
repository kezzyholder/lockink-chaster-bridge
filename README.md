# Lockink ↔ Chaster Bridge

A small, standalone Android app that connects a **Chaster** chastity lock to a
**Lockink smart key pod** over Bluetooth LE. When Chaster reports that the lock
has ended or a **hygiene (temporary) opening** has started, the app opens the
pod. It replaces the official Lockink app for this one job — no Lockink account,
login, or server required.

> **Safety:** this pod has **no electronic lock command** — you close it by
> hand; the electronics only *release* it. The app only ever *opens* the pod.
> Always keep a physical backup key. This is hobbyist software with no warranty;
> don't rely on it as your only way out of a physical restraint.

## How it works

```
Chaster API  ──poll──▶  SyncEngine  ──BLE open──▶  Lockink pod (AA-A1002)
 (dev token)            decides when          AA 01 01 00
                        the pod should open
```

- **Pod side (local BLE).** Scans for a device named `AA-A10xx`, connects with a
  plain GATT connection (no pairing), and writes the unlock command to the
  Lockink service. Protocol reverse-engineered from the official app — see
  [`docs/lockink-ble-protocol.md`](docs/lockink-ble-protocol.md).
  - Open: `AA 01 01 <voltage>` (voltage `0` by default)
  - Battery: `AA 03` → reply `AA 03 <level>`
- **Chaster side.** Polls `GET /locks/{id}` (and the lock history) with your
  personal **developer token**. Opens the pod on transition to unlocked or when
  a `temporary_opening_opened` (hygiene) event is active.

## Setup

1. **Build/install.** Open the project in Android Studio (Giraffe+), let it sync,
   and run on your phone. (CLI: `./gradlew assembleDebug`.)
2. **Get a Chaster developer token.** Chaster developer interface → your
   application → **Tokens** → generate a developer token.
3. **In the app:** paste the token, optionally a specific Lock ID (blank =
   auto-detect your first active lock), then **Save**.
4. **Test:** tap **Test: open pod now** with the pod nearby to confirm it pops.
   If `AA 01 01 00` doesn't open it, bump the **unlock voltage** field a little.
5. **Start bridge.** Runs as a foreground service and keeps the pod in sync with
   Chaster. Survives reboots once configured.

## Security

- The Chaster token is stored only in Android **EncryptedSharedPreferences** on
  your device. It is **never** written to the repo or any commit.
- `secrets.properties` / `local.properties` are gitignored.
- If a token has ever been shared in plain text (chat, etc.), rotate it in
  Chaster once things work.

## Project layout

| Path | What |
|---|---|
| `ble/PodProtocol.kt` | UUIDs + command frames for the pod |
| `ble/PodBleManager.kt` | scan / connect / open / battery over BLE |
| `chaster/` | Chaster API client + lock→intent logic |
| `sync/SyncEngine.kt` | the poll-and-open loop |
| `sync/BridgeService.kt` | foreground service |
| `ui/MainActivity.kt` | settings + manual controls |
| `docs/` | reverse-engineered protocol write-up |

## Status / TODO

- [ ] Confirm the exact unlock byte on the real pod (`voltage` value).
- [ ] Verify Chaster lock-object field names against a live response (the app
      logs the raw lock JSON on first poll — check Logcat tag `ChasterRepo`).
- [ ] Optional: webhook mode instead of polling.

Built for Evan's own device, for interoperability with hardware he owns.
