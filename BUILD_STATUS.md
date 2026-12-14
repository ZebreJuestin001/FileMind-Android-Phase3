# Build status

- Pure Java protocol tests: **10/10 passed** locally.
- Android SDK / Gradle are not installed in the authoring container, so no local APK is claimed.
- GitHub Actions workflow is configured to run Android Gradle compilation and upload `app-debug.apk` as an artifact after push.
- Physical Bluetooth pairing and transfer tests are not performed; require two Android devices.
