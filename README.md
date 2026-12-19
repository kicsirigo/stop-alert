# Stop Alert

An open-source, privacy-first, **Android-only** geofencing alarm app distributed via **GitHub Releases**. Pick any destination on the map, set a radius (or tap a transport mode preset), and wake up reliably when your device enters the zone — whether you're traveling by bus, train, car, tram, bike, or on foot.

## Key Features
- **MapLibre + OpenFreeMap Vector Tiles** with live translucent geofence circle overlays and automatic offline tile caching around your destination.
- **Photon Address & Stop Search** with map-center bias + tap-anywhere pin placement.
- **100% FOSS Location Tracking** using pure AOSP `LocationManager` (`FUSED_PROVIDER` on Android 12+ with `GPS_PROVIDER` / `NETWORK_PROVIDER` fallback — zero Google Play Services required).
- **Transport Mode Presets**: Car/Highway, Train/Rail, Bus, Tram/Metro, Bike/Walk.
- **Built-in Anti-Pitfall Safeguards**:
  - Continuous Haversine inside-zone checks (prevents missed `onEnter` overshoots).
  - GPS drift filter (`accuracy <= 100 m`) + 2-consecutive-fix / dwell confirmation.
  - Optional dynamic speed-adjusted trigger radius.
  - Dedicated Android `ALARM` audio stream (`AudioAttributes.USAGE_ALARM`) + vibration + lock-screen full-screen alarm activity (overrides Silent / Do Not Disturb).
  - **Snooze + Backup Inner Radius** (re-triggers after timeout or closer inner ring).
  - **Safety Net** warnings for lost GPS lock (> 3 min) or low battery (<= 15%).
  - **Test Alarm** button and zero-alarm-volume warning banner.
- **Favorites & Recent Zones** stored locally in Room for one-tap daily commutes.
- **In-App GitHub Releases Update Checker** & built-in **dontkillmyapp.com** OEM battery guidance.
- **100% Local-Only Privacy**: No accounts, no analytics, no backend servers.

## Installing (Sideloading APK)
1. Download the latest `stop-alert-vX.Y.Z.apk` from **GitHub Releases**.
2. On your Android device, open the downloaded APK. If prompted, enable **Install unknown apps** for your browser or file manager.
3. Open **Stop Alert** and follow the one-time permissions prompt (Location, Background Location, Notifications, Full-Screen Alarm, and Ignore Battery Optimizations).

## Building Locally
Requirements: JDK 21 and Android SDK (API 36).

```bash
export JAVA_HOME=/path/to/jdk-21
export ANDROID_HOME=/path/to/android-sdk
./gradlew testDebugUnitTest assembleDebug
```

## Automated Signed Releases (GitHub Actions)
Push a semver tag (`git tag v1.0.0 && git push origin v1.0.0`) after configuring these repository secrets:
- `KEYSTORE_BASE64`: Base64-encoded `.jks` / `.keystore` file.
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

Consistent release signing ensures users can install newer APKs directly over older versions without losing saved favorites.

## License
MIT License — see [LICENSE](LICENSE).
