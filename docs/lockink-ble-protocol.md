# Lockink Smart Key Pod — BLE Protocol & Chaster Bridge Plan

**Source:** Official Lockink Android app, `app-1117.apk` (71 MB)
**SHA-256:** `5c125b139269e73e336bae3ecd42438694a0e7ca6709ba335a4bf1419a318ee6`
**Method:** Static analysis (jadx 1.5.1) + device identification from the owner's Android bug report (dumpstate). GATT packet bytes not yet captured on the wire (no binary btsnoop in the report).
**Date:** 2026-12-02

---

## 0.1 The target pod — CONFIRMED

From the Android bug report, the target pod advertises over BLE as **`AA-A1002`** (MAC OUI `ED:2F:13`). In the app this is `DEVICE_NAME_TWO`, which maps to the **oldest, plaintext protocol family** — so:

- **No encryption, no AES key, no session token, no pairing/PIN** for this pod. (The AES/token machinery in §3b applies only to the newest model `AA_A1013`; it does **not** apply here.)
- **The app only ever sends an UNLOCK command over BLE. There is no "lock" command.** In `DeviceControlActivity`, when the user "locks" an `AA-A1002`, the code path is literally `if (locking) return;` — it sends nothing. **Closing the pod is mechanical** (you push the shackle shut by hand); the electronics only *release* it. This matches how a hygiene opening works in practice: the bridge opens the pod, you close it by hand afterwards.
- Everything is local BLE. No Lockink login/server needed.

**The entire control surface for this pod:**
| Action | Bytes written to `0x8ac1` (with response) | Notes |
|---|---|---|
| **Unlock / open** | `AA 01 01 <voltage>` | `voltage` = release drive strength; app uses `0` for a plain manual unlock, or a configured `unlockVoltage` for timed releases. `AA 01 01 00` is the basic open. |
| **Battery read** | `AA 03` | Pod replies `AA 03 <level>` on notify `0x8ac2`, `level` = 0–100. |
| Lock | — | None. Closing is physical. |

Frame = `0xAA` header + method byte + args (no trailer, no checksum on this family). This is `setActionData(METHOD_LOCK_OLD=1, state, voltage)` where `state=1` means unlock.

> **One quick live check remains:** confirm `AA 01 01 00` actually pops your pod (and whether it wants a non-zero `voltage`). That's a 20-second test against the real device once the driver skeleton exists — not a design blocker. No binary HCI snoop packets were present in the bug report (Samsung didn't include the btsnoop file), but the device identity above is confirmed and the code path for this exact model is unambiguous.

---

## 0. Bottom line (general, all models)

- The pod's BLE commands use **AES-128-ECB with a single hardcoded key that is baked into the app and identical for every device and every user**. The key is **not** per-device and is **not** fetched from Lockink's servers.
- Lock/unlock needs **no login, no internet, and no Lockink account**. Everything happens locally over BLE. The app's account/server side is only for the social features (chat, video, battery history), not for operating the lock.
- **Conclusion: a custom app can fully replace the official one for opening/locking the pod.** Nothing on the lock side depends on Lockink's backend.
- There are two–three device "generations" with different framing. Your specific pod advertises a name like `AA-A10xx`; that name selects which framing to use. We should confirm which model you have (and ideally grab one HCI snoop log) before writing firmware-critical code.

The app is a white-labelled build: the real package is `com.weather.life`, and it bundles Tencent IM/live-video + AMap SDKs (a full social app). The lock logic is a small, self-contained corner of it: `com.weather.life.ble`.

---

## 1. GATT profile (services & characteristics)

Two profiles are defined; the device exposes one of them.

**Legacy profile (16-bit-style UUIDs, "AA" devices):**
| Role | UUID |
|---|---|
| Service | `00008ac0-0000-1000-8000-00805f9b34fb` |
| Write (commands) | `00008ac1-0000-1000-8000-00805f9b34fb` |
| Notify / Read (replies) | `00008ac2-0000-1000-8000-00805f9b34fb` |

**Newer profile (custom 128-bit UUIDs):**
| Role | UUID |
|---|---|
| Service | `8653000a-43e6-47b7-9cb0-5fc21d4ae340` |
| Notify | `8653000b-43e6-47b7-9cb0-5fc21d4ae340` |
| Write (commands) | `8653000c-43e6-47b7-9cb0-5fc21d4ae340` |

Standard CCCD `00002902-...` is written to enable notifications. The `0x8ac0` family is a common cheap-BLE-module profile.

The app tries the legacy profile first, then the newer one (`selectProfile(... UUID_SERVICE ...) || selectProfile(... UUID_SERVICE_NEW ...)`).

Write types: legacy path uses **write-with-response**; the encrypted "new-gen" path uses **write-without-response**.

---

## 2. Connection & pairing

- **No bonding / no PIN.** The app calls `getRemoteDevice(mac).connectGatt(context, false, ...)` — a plain GATT connection. There is no `createBond()`, no passkey, no Just-Works pairing enforced by the app.
- Discovery: unfiltered LE scan, then match by advertised device **name**. Known names are `AA-A1001` … `AA-A1017` (and one with an underscore, `AA_A1013`). The MAC is remembered locally (`DeviceBean`).
- So to connect: scan for a device whose name starts with `AA-A10` (or `AA_A1013`), remember its MAC, `connectGatt`, discover services, enable notifications on the notify characteristic.

---

## 3. Command framing

Opcode constants (new-gen "method" byte):
```
METHOD_ELECTRIC      = 1   (e-stim / shock)
METHOD_OPEN_LOCK     = 2
METHOD_CLOSE_LOCK    = 3
METHOD_TIMER         = 4
METHOD_CHECK_BATTERY = 5
METHOD_CLASSIC_MODE  = 6
METHOD_BERSERK_MODE  = 8
METHOD_RANDOM_MODE   = 9
METHOD_LIGHT_CONTROL = 14
-- oldest devices use a different, smaller set:
METHOD_LOCK_OLD      = 1
METHOD_ELECTRIC_OLD  = 2
METHOD_CHECK_BATTERY_OLD = 3
```

### 3a. Legacy / mid-gen frames — PLAINTEXT (no encryption)

Most `AA-A10xx` models. Frames are written **unencrypted** to the `0x8ac1` write characteristic.

`setAction(method)` → 10 bytes:
```
AA 09 <method> 00 00 00 00 00 00 FF
```
So:
- **Unlock (open):** `AA 09 02 00 00 00 00 00 00 FF`
- **Lock (close):**  `AA 09 03 00 00 00 00 00 00 FF`

Parameterised variants (used for e-stim/timer/modes) fill the zero bytes:
```
setAction(m,p1,p2,p3,p4)  -> AA 09 m p1 p2 p3 p4 00 00 FF
setAction2(m,p1,p2,p3,p4) -> AA 09 m p1 p2 1 1 p3 p4 FF   (timer)
```
Header `0xAA`, length/const `0x09`, trailer `0xFF`.

Oldest devices (`setActionData`) use shorter plaintext frames, e.g. `AA <method> <args...>` (lock = method 1, with an extra "unlock voltage" byte).

Replies on these models: battery heartbeat frame has `bArr[2] == 5`, battery value in `bArr[3]` (0–100).

### 3b. New-gen frames — AES-128-ECB ENCRYPTED, with session token

Used by the newest model (realName `AA_A1013`). Every 16-byte plaintext block is AES-ECB encrypted, then written to `8653000c` (write-without-response). Replies on `8653000b` are 16 bytes and AES-decrypted.

**The key (hardcoded, app-wide, same for all devices):**
```
AES-128, mode AES/ECB/NoPadding
key (hex) = 8F2A1C7B4D5E9063C8B7A6D5E4F32109   (16 bytes)
```
(`com.weather.life.util.AESECBEncryption`)

Plaintext block layouts (always 16 bytes):

**Token request** (`generateCommand`), opcode `01`:
```
00 E1 01 00 <t0 t1 t2 t3> 00 00 00 00 00 00 00 00
            ^ unix epoch seconds, big-endian (System.currentTimeMillis()/1000)
```
Device replies (after decrypt) with `[2]==1` and a **4-byte session token in bytes [4..7]**. The app stores these 4 bytes as `mToken` and includes them in every later command.

**Control / status** (`generateCommand2(a,b,c)`), opcode `04`:
```
00 E1 04 <tok0 tok1 tok2 tok3> <a> <b> <c> 00 00 00 00 00 00
```
- Battery/status read: `(a,b,c) = (1,0,1)`. Reply has `[2]==4`, `[3]==0`, **battery % in byte [15]**.
- E-stim ("electric"): `(a,b,c) = (level, on/off, …)`.

> **Open gap:** in the decompiled flow, the explicit `writeLockData` open/close path builds the **plaintext** `AA 09 02/03 …` frame even though `AA_A1013` otherwise speaks the encrypted channel. This is very likely a decompiler/branch artifact — the real `AA_A1013` lock/unlock almost certainly rides the same encrypted opcode-`04` channel (open=2 / close=3 as the parameter), mirroring battery and e-stim. **This is the one thing to confirm with an HCI snoop log of a real unlock** before trusting it in code. For the plaintext models there is no ambiguity.

**The token is a device-generated BLE challenge, not a server value.** It is read over BLE during connect and only gates replay within a session. The app can compute everything offline.

---

## 4. Does the app depend on Lockink's servers for locking? — No

- AES key: constant in the APK.
- Session token: obtained over BLE from the pod itself.
- Account/token (`CommonAppConfig.getUid()/getToken()`) is only checked so the app doesn't act for the wrong logged-in user and to **upload battery history** to Lockink's backend (`updateBattery` → `mac`, `remainingCharge`). Operating the lock does not require it.

So a replacement app needs only: BLE + the key above + the framing above. No Lockink login, no internet.

---

## 5. Chaster side (for the bridge)

A **personal bridge does not need a published Chaster extension or OAuth.** Chaster supports a **developer token** (personal access token, created in Chaster developer settings) that reads your own lock:

- `GET https://api.chaster.app/locks/{lockId}` → lock object with a `status` ("locked"/"unlocked") and related timing fields. (An existing open-source [ESP8266 Chaster-locked safe](https://github.com/bdsm-spuddy/esp8266-chaster-safe) uses exactly this: dev token + read lock status, unlock the hardware when Chaster reports unlocked.)

**Events your bridge needs (from Chaster action logs / webhooks):**
| Event | Meaning | Pod action |
|---|---|---|
| `locked` | new lock started | lock the pod (`close`) |
| `unlocked` | lock ended | open the pod (`open`) |
| `temporary_opening_opened` | **hygiene opening started** | open the pod |
| `temporary_opening_locked` | session resumed | lock the pod again |
| `temporary_opening_locked_late` | resumed late | lock the pod again |

Delivery options: **webhooks** (Chaster POSTs on state change — needs a public URL / the full Extensions-API onboarding) **or** simple **polling** of the lock object on an interval (what the ESP8266 project does; no server to host). For a phone app, polling every N seconds (or on app foreground) is simplest and avoids running a public endpoint.

---

## 6. Proposed bridge app

A single standalone Android app (Kotlin) that replaces the official app for the hygiene/lock-sync use case:

1. **Pod driver (local BLE):**
   - Scan → match name `AA-A10xx` → `connectGatt` → discover services → enable notify.
   - Detect profile (legacy `0x8ac0` vs new `8653…`).
   - Implement `open()` / `lock()`:
     - Legacy: write plaintext `AA 09 02/03 … FF`.
     - New-gen: token handshake (opcode 01) → encrypted opcode-04 open/close (pending snoop-log confirmation).
   - Optional: battery read for display.
   - Bundle the AES key + framing from §3.

2. **Chaster client:** store the user's Chaster **developer token**; poll `GET /locks/{lockId}` (and/or read action logs) on a timer; derive desired pod state from the events in §5.

3. **Sync logic:** when Chaster says unlocked / hygiene-open → `open()` the pod; when locked / resumed → `lock()`. Debounce, and keep a manual override + a "backup key" warning (never rely solely on BLE for a physical lock).

4. **No backend required.** Everything runs on the phone. (A webhook mode can be added later if you want instant reactions instead of polling.)

### Recommended before writing lock-critical code
- Confirm your pod's advertised **model name** (`AA-A10xx`) → tells us legacy vs encrypted framing.
- Capture **one Android HCI snoop log** of an official unlock + a hygiene-style open, to (a) confirm the exact open/close bytes on the newest model and (b) validate the AES framing end-to-end.
- Then: a ~30-line test that connects and sends the open frame to the real pod.

---

## 7. Files / provenance
- Decompiled source of interest: `com/weather/life/ble/` — `BleController.java` (GATT + UUIDs + write path), `BindBlePresenter.java` (opcodes, frame builders, token/battery), `DeviceConnectionSession.java` (token handshake state machine), `com/weather/life/util/AESECBEncryption.java` (key + cipher).
- APK kept isolated and treated as untrusted; only static analysis performed.
