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
- **Chaster side.** Each user signs in with their own Chaster account via OAuth
  (`Login with Chaster`). Polls `GET /locks/{id}` (and the lock history). Opens
  the pod on transition to unlocked or when a `temporary_opening_opened`
  (hygiene) event is active.

## Sign-in (OAuth)

Any Chaster user signs in with their own account via **Login with Chaster**
(OAuth 2 / Keycloak authorization-code flow) — no per-user developer token. A
manual developer-token field remains as an advanced fallback.

- This is a **public OAuth client using PKCE** — no client secret is used or shipped.
  Configure your Chaster OAuth application as a public/PKCE client.
- Redirect URIs to register on the Chaster OAuth app:
  - **`lockinkbridge://auth`** (Android app)
  - **`https://<your-user>.github.io/<repo>/`** (hosted web app)
- Scopes: `openid profile locks:read offline_access`
- Only the OAuth client **id** is injected into `BuildConfig` at build time, from a
  gitignored `secrets.properties` (local) or the GitHub Actions secret
  `CHASTER_CLIENT_ID` (CI). See `secrets.properties.example`.

## Setup

1. **Get the APK** from the latest [release](../../releases) (`lockink-bridge-vX.Y.Z.apk`).
   (Or build locally: copy `secrets.properties.example` to `secrets.properties`,
   fill in your client id, then `./gradlew assembleRelease`.)
2. **Install** on your phone (allow installing from this source).
3. **Chaster Login**; optionally set a specific Lock ID under Settings (blank
   auto-detects your first active lock).
4. **Pair the pod:** hold the keypod button until it flashes, then tap the connect
   dot. Tap **Unlock pod** (only enabled while Chaster is unlocked or in a hygiene
   opening). If `AA 01 01 00` doesn't open it, bump the **unlock voltage** in Settings.

## Security

- Tokens are stored only in Android **EncryptedSharedPreferences** on the device.
- **No client secret** is shipped. The app is a public PKCE OAuth client, so the
  APK and the web page contain only the public client id — nothing sensitive.
- `secrets.properties` / `local.properties` are gitignored.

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
