# Android build, test, and install

This workflow uses the prepared Debian ARM64 PRoot and Shizuku. Never store Shizuku credentials, API tokens, or session logs here.

## Build inside PRoot

The PRoot has Temurin 17, API 36/Build Tools 36.0.0, and a Linux ARM64 `aapt2`. Login shells load the setup automatically. If needed, enter it with `proot-distro login debian`; launch `opencode` from the desired workspace.

Check the environment:

```sh
java -version
printf 'ANDROID_HOME=%s\n' "$ANDROID_HOME"
grep android.aapt2FromMavenOverride /root/.gradle/gradle.properties
```

The Gradle override points to `/opt/android-arm64-build-tools/aapt2`. Keep `LD_LIBRARY_PATH` unset; setting it to Termux libraries prevents this Linux `aapt2` from starting.

**Build outside `/storage/emulated/0`.** Android shared storage rejects a symlink Chaquopy creates during Python packaging. Use a private-storage copy/worktree and keep it synced with the edited checkout. The prepared build copy is:

```sh
cd /data/data/com.termux/files/home/build-work/android-hello-world
bash ./gradlew --no-daemon --console=plain assembleDebug
bash ./gradlew --no-daemon --console=plain --max-workers=2 test lint
```

APK: `app/build/outputs/apk/debug/app-debug.apk`. Current checks: `assembleDebug` succeeds; there are no unit-test sources; lint reports 1 error and 22 warnings. The error is `ByteArrayOutputStream.toString(Charset)` in `SidebandServer.kt` (API 33, app minSdk 26).

## Install and launch through Shizuku

Run this section in the Termux host shell, not inside Debian PRoot (`rish` invokes Android's `app_process`).

1. In Shizuku, open **Use Shizuku in terminal apps → Export files** and export `rish` plus `rish_shizuku.dex` to shared storage, for example `Download/rish/`.
2. From Termux, copy both files into its private bin directory and make the DEX read-only:

   ```sh
   cp /storage/emulated/0/Download/rish/rish "$PREFIX/bin/rish"
   cp /storage/emulated/0/Download/rish/rish_shizuku.dex "$PREFIX/bin/rish_shizuku.dex"
   chmod 755 "$PREFIX/bin/rish"
   chmod 400 "$PREFIX/bin/rish_shizuku.dex"
   ```

3. Keep Shizuku running. Connect as Termux and approve its prompt if shown:

   ```sh
   export RISH_APPLICATION_ID=com.termux
   rish -c id   # should report uid=2000(shell)
   ```

   If `rish` times out, set battery use to **Unrestricted** for Termux and Shizuku, reopen Shizuku, and retry.
4. Copy the APK to shared storage so the shell user can read it, then install and launch:

   ```sh
   cp "$HOME/build-work/android-hello-world/app/build/outputs/apk/debug/app-debug.apk" /storage/emulated/0/Download/lumine2-app-debug.apk
   rish -c 'pm install -r -t /storage/emulated/0/Download/lumine2-app-debug.apk'
   rish -c 'am start -n org.example.helloworld/.MainActivity'
   ```

Verified here: `rish -c id` returned `uid=2000(shell)` and the activity start returned `Status: ok`. Verify the app opens and smoke-test its browser and **Run Python** flows after changes. Never commit Shizuku authorization data.
