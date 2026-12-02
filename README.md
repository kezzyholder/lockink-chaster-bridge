# Lockink ↔ Chaster Bridge

Opens your Lockink keypod when Chaster unlocks it or starts a hygiene opening.
It replaces the official Lockink app for this one job — no Lockink account,
login, or server required. Available as an **Android app** and a **web app**.

### Android app (recommended)
1. Download the `.apk` from the **[latest release](../../releases/latest)** on your Android phone.
2. Open it; if prompted, allow installing from this source.
3. Open the app, tap **Login with Chaster**, and sign in.

### Web version (no download needed)
Just open the web app in your browser: **https://kezzyholder.github.io/lockink-chaster-bridge/**
Works on Android, Windows, macOS, Linux and ChromeOS in **Chrome or Edge**. On
**iPhone/iPad**, Safari and Chrome can't use Bluetooth — open the page in the
free **[Bluefy](https://apps.apple.com/app/bluefy-web-ble-browser/id1492822055)**
browser instead. Tap **Chaster Login** to sign in (same as the app), or paste a
developer token under Settings as a fallback.

### Pairing the pod
- Hold the button on the keypod until it flashes, then tap the connect dot.
- After you've locked back up, hold the keypod button until it powers off to save battery.

Works with both keypod generations. The big indicator shows **green** (unlocked /
no active lock), **yellow** (hygiene opening) or **red** (locked).

> **Safety:** this pod has **no electronic lock command**. It simply opens, then
> **automatically re-locks after ~8 seconds no matter what** — that's the pod's
> own hardware, not something the app controls. This re-lock does **not** affect
> your Chaster unlock or hygiene-opening state: while your Chaster lock is
> unlocked or in a hygiene opening, you can open the pod **as many times as you
> need**. Always keep a physical backup key. This is hobbyist software with no
> warranty; don't rely on it as your only way out of a physical restraint.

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

- Redirect URI (register this on the Chaster OAuth app): **`lockinkbridge://auth`**
- Scopes: `openid profile locks:read offline_access`
- The app's OAuth client id/secret are injected into `BuildConfig` at build time
  from a gitignored `secrets.properties` (local) or GitHub Actions secrets
  `CHASTER_CLIENT_ID` / `CHASTER_CLIENT_SECRET` (CI). See `secrets.properties.example`.

## Setup

1. **Get the APK.** Repo's **Actions** tab → latest **Build APK** run →
   **Artifacts** → `lockink-bridge-debug-apk`. (Or build locally: copy
   `secrets.properties.example` to `secrets.properties`, fill in your client
   id/secret, then `./gradlew assembleDebug`.)
2. **Install** on your phone (allow installing from this source).
3. **Login with Chaster**; optionally set a specific Lock ID (blank auto-detects
   your first active lock).
4. **Test:** tap **Test: open pod now** with the pod nearby. If `AA 01 01 00`
   doesn't open it, bump the **unlock voltage** field a little.
5. **Start bridge.** Foreground service; keeps the pod in sync and survives reboots.

## Security

- Tokens are stored only in Android **EncryptedSharedPreferences** on the device.
- The OAuth client secret is shipped in the APK (an accepted tradeoff for a
  no-backend mobile app) but is **not** committed to the repo — it's injected at
  build time from gitignored local secrets or CI secrets.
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
