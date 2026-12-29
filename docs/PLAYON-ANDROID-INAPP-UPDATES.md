# PlayON Android in-app updates

PlayON checks the public GitHub Releases page on startup and also exposes **Settings → Check for Updates**. It downloads the release asset named `PlayON-Android-Lite.apk` and hands installation to Android.

## One-time signing setup

Android only accepts an in-place APK update when the new APK is signed with the same certificate as the installed APK. Keep the keystore and passwords safe; losing them means future APKs cannot update the installed app.

On Windows PowerShell, create a permanent release keystore (run this once in a safe folder):

```powershell
keytool -genkeypair -v -keystore playon-release.jks -alias playon -keyalg RSA -keysize 4096 -validity 10000
```

Encode the keystore for a GitHub Actions secret:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes(".\playon-release.jks")) | Set-Clipboard
```

In the repository, open **Settings → Secrets and variables → Actions → New repository secret** and add:

- `PLAYON_KEYSTORE_BASE64`: paste the Base64 value copied above.
- `PLAYON_KEYSTORE_PASSWORD`: the keystore password chosen above.
- `PLAYON_KEY_ALIAS`: `playon`.
- `PLAYON_KEY_PASSWORD`: the key password chosen above.

Never commit the keystore or its passwords to the repository.

## Publish the first release

After the four secrets exist, open **Actions → Publish PlayON Android Release → Run workflow** and use tag `v2.0.1`. The workflow checks that the tag matches `versionName`, builds the release APK, signs it with the permanent keystore, and publishes it as `PlayON-Android-Lite.apk`.

For every later release:
1. Increase both `versionCode` and `versionName` in `android-app/app/build.gradle.kts`.
2. Use a matching tag such as `v2.0.2`.
3. Run the same release workflow.

## First-install migration warning

The earlier Android CI workflow signs its downloadable APK with a temporary key generated for each run. An APK installed from that workflow may have a different signing certificate from the permanent release key. Android will then require a one-time uninstall before installing the first permanent-key release. After that migration, subsequent compatible releases can update the same installed app without uninstalling it.

The in-app updater does not silently install APKs. Android displays its normal install confirmation and may ask once for permission to install unknown apps.
