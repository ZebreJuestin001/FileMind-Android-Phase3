# Build and release notes

- Gradle: 8.11.1
- Android Gradle Plugin: 8.9.1
- JDK: 17
- compileSdk: 35
- minSdk: 24
- targetSdk: 35

Run `gradle :app:assembleDebug`. The CI workflow runs the same command on GitHub-hosted Ubuntu with Android SDK Platform 35 and publishes `app-debug.apk` as the `filemind-debug-apk` artifact.

This source tree was created because the linked Phase3 repository was empty (0 KB, no commits, no branches). It is a new, buildable baseline, not a merge of legacy source that was not available.
