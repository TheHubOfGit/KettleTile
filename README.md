<p align="center">
  <img src="assets/icon.png" width="96" height="96" alt="KettleTile icon" />
</p>

# KettleTile

a Wear OS app, tile, and watch face complication for controlling a COSORI kettle over Bluetooth.

## What's included

- **Watch app** — Pick a target temperature with the rotating crown or quick preset pills (`190 / 197 / 201 / 205°F` or `88 / 92 / 94 / 96°C`), start a 60-minute heat & hold cycle, and monitor live water temperature on a concentric heating gauge.
- **Wear OS Tile (`COSORI Kettle`)** — Check kettle state and start or stop heating directly from the tile carousel, or tap to open the full app.
- **Watch face complication (`Kettle Temp`)** — Shows live water temperature and heating progress while active, and collapses to a monochrome kettle icon when idle (one tap opens the app).
- **Direct BLE + Android Keystore** — Connects straight from the watch to the kettle over Bluetooth Low Energy with no phone companion, cloud account, or VeSync login required. The 32-character hex pairing key is encrypted with AES-GCM in Android Keystore.

## Build & install

```bash
./gradlew assembleRelease
adb install -r -g app/build/outputs/apk/release/app-release.apk
```

## Adding your kettle pairing key

On first launch, tap **Enter key** to enter your 32-character hexadecimal COSORI BLE registration key on the watch (or via the Wear OS phone keyboard).

On debug builds, you can also import the key once over ADB:

```bash
printf '%s' 'YOUR_32_HEX_KEY' | adb shell "run-as com.kettletile.wear sh -c 'cat > files/kettle_key_import.txt'"
```

The app encrypts the key into Android Keystore on startup and deletes the temporary file immediately.

## Tests

```bash
./gradlew testDebugUnitTest
```
