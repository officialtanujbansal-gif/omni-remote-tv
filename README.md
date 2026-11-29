# OmniRemote TV

OmniRemote TV is a direct phone-to-TV remote for Android TV / Google TV and compatible Fire TV devices.

## Download APKs

Install the latest debug-signed APKs directly:

- **[Download OmniRemote TV receiver APK](https://github.com/officialtanujbansal-gif/omni-remote-tv/releases/download/omni-remote-tv-latest/OmniRemote-TV.apk)** — install this on the Android TV / Google TV / compatible Fire TV.
- **[Download OmniRemote Phone companion APK](https://github.com/officialtanujbansal-gif/omni-remote-tv/releases/download/omni-remote-phone-latest/OmniRemote-Phone.apk)** — install this on the Android phone.

These stable links are refreshed by the respective GitHub Actions build whenever a new APK build succeeds. The APKs are debug-signed sideload builds, not Google Play / Amazon Appstore releases.

## Local connection: Bluetooth Classic

The TV receiver and native Android phone companion use one persistent **Bluetooth Classic RFCOMM** connection. The TV hosts a secure Bluetooth server socket; the phone connects as the client. Button presses are sent over the already-open socket, not through a new connection for each command.

- `omni-remote-tv/`: Android TV / Fire TV receiver APK.
- `omni-remote-phone/`: native Android phone remote APK.
- `phone-remote/` and `cloud-relay/`: separate browser / cloud remote components kept for the internet-control option. They are not used by the Bluetooth TV receiver.

The RFCOMM socket is created with Android's secure Bluetooth service-record API. Bluetooth system pairing is required first; Android authenticates and encrypts the link after the user confirms pairing. This uses the standard Android Bluetooth server/client pattern: [Android Bluetooth connection guide](https://developer.android.com/develop/connectivity/bluetooth/connect-bluetooth-devices).

## What works in this Bluetooth beta

- Persistent Bluetooth link from one paired Android phone to one TV.
- D-pad up/down/left/right and Select, subject to Android OS input capability.
- Back, Home, Volume +/−, Mute and Power Menu, subject to TV firmware.
- TV-side receiver foreground service keeps the RFCOMM listener available while the TV app is running.
- Phone shows paired Bluetooth devices and reconnects manually to the selected TV.

### Platform limitations

- Full system D-pad actions through Android's AccessibilityService global actions require Android API 33 / Android 13 or newer. Older Fire OS models connect over Bluetooth but may reject those directional commands; a separate legacy input adapter would be needed.
- Bluetooth requires the phone to be physically near the TV, within normal Bluetooth range. It does **not** provide control from another city or another network.
- Away-from-home control is a separate internet mode. It needs an always-online TV-side relay connection or a VPN/network tunnel. The Bluetooth-only TV APK does not open WebSockets and does not currently expose internet control.
- TV hardware/firmware must support acting as a Bluetooth Classic RFCOMM server. Android APIs provide the server/client mechanism, but vendor builds can restrict or omit some Bluetooth capabilities. Test on the exact TV / Fire Stick model.
- Discoverability is requested for up to five minutes to allow first-time system pairing. Once paired, a bonded phone can reconnect without repeated discovery. The receiver socket stays open while the TV service remains active.
- Power Menu opens the system power dialog. It cannot reliably wake a TV that is fully powered off.
- iPhone and the browser PWA are not Bluetooth Classic clients. Use the native Android phone APK for this Bluetooth version.

## Install and pair

### 1. Install the TV receiver

Download the [OmniRemote TV APK](https://github.com/officialtanujbansal-gif/omni-remote-tv/releases/download/omni-remote-tv-latest/OmniRemote-TV.apk), then sideload it onto the TV.

For Fire TV, enable Developer Options / ADB Debugging and install from a computer on the same LAN:

```bash
adb install -r OmniRemote-TV.apk
```

### 2. Install the Android phone companion

Download the [OmniRemote Phone APK](https://github.com/officialtanujbansal-gif/omni-remote-tv/releases/download/omni-remote-phone-latest/OmniRemote-Phone.apk) and install it on an Android phone.

### 3. Pair once in Bluetooth Settings

1. Open OmniRemote TV.
2. Press **Start Bluetooth Receiver** and grant the requested Nearby devices / Bluetooth permissions.
3. Approve the system request to make the TV discoverable.
4. Open Bluetooth settings on the phone. Find the TV and complete normal Android Bluetooth pairing.
5. Open OmniRemote Phone and grant Nearby devices permission.
6. Select the paired TV from the device list.
7. Keep the TV receiver service running. The phone maintains one Bluetooth connection while the remote is being used.

The TV may only remain discoverable for five minutes, but that applies to finding/pairing a new phone. It is not a five-minute limit on an already bonded phone's connection.

## Build from source

Requirements: JDK 17, Android SDK Platform 35, Gradle 8.10.2.

TV receiver:

```bash
cd omni-remote-tv
gradle --no-daemon :app:assembleDebug
```

Phone companion:

```bash
cd omni-remote-phone
gradle --no-daemon :app:assembleDebug
```

Output path for each project:

```
app/build/outputs/apk/debug/app-debug.apk
```

Both builds are debug-signed sideload artifacts, not store releases.

## Bluetooth protocol

The TV and phone use the same RFCOMM service UUID:

```
6f6d6e69-7265-6d6f-7465-74762d303031
```

Commands are newline-delimited JSON, for example:

```json
{"type":"control","id":"unique-command-id","action":"left"}
```

The TV validates commands against an allow-list and returns a newline-delimited `command_result` message. The Bluetooth system handles device bonding and link encryption.

## Optional internet remote

The separate `phone-remote/` browser app and `cloud-relay/` service are retained for an internet-control edition. They require a deployed HTTPS/WSS relay and a TV-side internet agent. They are not needed by the Bluetooth mode described above. A Bluetooth link cannot carry commands when the phone is outside Bluetooth range.

## Current validation

The latest TV receiver APK and native phone companion APK both built successfully in GitHub Actions. The cloud relay integration test also passed. CI confirms compilation and automated relay tests; it does not replace physical pairing and command testing on the exact TV / Fire TV hardware. Vendor firmware may still restrict incoming Bluetooth RFCOMM connections or particular system actions.
