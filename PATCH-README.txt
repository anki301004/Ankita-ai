ANKITA Student AI Assistant — UI Parity, Launcher Icon & Permissions Patch
==============================================================================

SYNC STATUS: NOT SYNCED / NOT PUSHED TO GITHUB
This archive was generated locally in /app/applet because this environment
has no .git repository, gh CLI, or GitHub write credentials.

Repository:    anki301004/Ankita-ai
Target branch: feature/student-ai-standalone-apk
Base commit:   f5a7cf0a2d7461ca3da4738a3f522755f30175ef
DO NOT APPLY TO: main, android/, android-companion/, or .github/workflows/build-apk.yml

Archive
-------
Filename: ankita-ui-parity-patch.zip
Size:     566415 bytes
SHA-256:  521d8e1576bd754ff408af3afb1f45a37c9c82d96b9791b7799bb4efde6baa07
Entries:  30 files (25 added, 5 modified)

Notes on Files NOT Included
---------------------------
- package.json is NOT included because esbuild ^0.28.2 is already on
  feature/student-ai-standalone-apk (f5a7cf0a2d7461ca3da4738a3f522755f30175ef).
- No node_modules, dist/, build outputs, secrets, API keys, or unrelated files.
- Untouched: main, android/, android-companion/, .github/workflows/build-apk.yml,
  .github/workflows/build-android-option-b.yml, server.ts, bun.lock.

Included Files (Exact Repository-Relative Destination Paths & SHA-256)
----------------------------------------------------------------------

[Added Files]
- src/lib/devicePermissions.ts
  Destination: src/lib/devicePermissions.ts
  Size:        5489 bytes (compressed: 1464 bytes)
  SHA-256:     f832905cc9ac981c5f541f53634fc93b63898e6d8b824325d616f3a3ccbee8e9
- src/components/PermissionsSection.tsx
  Destination: src/components/PermissionsSection.tsx
  Size:        16179 bytes (compressed: 3684 bytes)
  SHA-256:     e72b43a7dfad07388f2507c36a13e5f5a368600cc1806b1931cc22841c125259
- student-ai-android/android-overlay/AndroidManifest.xml
  Destination: student-ai-android/android-overlay/AndroidManifest.xml
  Size:        2233 bytes (compressed: 817 bytes)
  SHA-256:     082fa3f23493c40b80db0c1cab399f0705ea36f0b5e4d69e458208329a38bc2b
- student-ai-android/android-overlay/java/com/ankita/studentaiassistant/AnkitaPermissionsPlugin.java
  Destination: student-ai-android/android-overlay/java/com/ankita/studentaiassistant/AnkitaPermissionsPlugin.java
  Size:        6242 bytes (compressed: 1552 bytes)
  SHA-256:     22cc8f45f41ba1317fdc17a9cd3eecb2f6357298b2a628f92de6f72de37ab692
- student-ai-android/android-overlay/java/com/ankita/studentaiassistant/MainActivity.java
  Destination: student-ai-android/android-overlay/java/com/ankita/studentaiassistant/MainActivity.java
  Size:        1550 bytes (compressed: 586 bytes)
  SHA-256:     6f3c77f9636135774a6d4d877e144c85ab04897baf1952a88a1c37d46b036e3c
- student-ai-android/android-overlay/res/values/styles.xml
  Destination: student-ai-android/android-overlay/res/values/styles.xml
  Size:        1208 bytes (compressed: 349 bytes)
  SHA-256:     7ab679ce280e672157e45a469f431801a3ab8ebf21f937253489441d2b79de36
- student-ai-android/android-resources/res/drawable/ic_launcher_background.xml
  Destination: student-ai-android/android-resources/res/drawable/ic_launcher_background.xml
  Size:        826 bytes (compressed: 327 bytes)
  SHA-256:     28c746c1d7ded252b573c6c62c2fcca493849e9a11c6a66655ad2c6dad34f582
- student-ai-android/android-resources/res/mipmap-anydpi-v26/ic_launcher.xml
  Destination: student-ai-android/android-resources/res/mipmap-anydpi-v26/ic_launcher.xml
  Size:        271 bytes (compressed: 159 bytes)
  SHA-256:     7de0107b4bcfb9ea8952d8796a3cae2f985da4e7d07db07fcb594bd69deecc33
- student-ai-android/android-resources/res/mipmap-anydpi-v26/ic_launcher_round.xml
  Destination: student-ai-android/android-resources/res/mipmap-anydpi-v26/ic_launcher_round.xml
  Size:        271 bytes (compressed: 159 bytes)
  SHA-256:     7de0107b4bcfb9ea8952d8796a3cae2f985da4e7d07db07fcb594bd69deecc33
- student-ai-android/android-resources/res/mipmap-hdpi/ic_launcher.png
  Destination: student-ai-android/android-resources/res/mipmap-hdpi/ic_launcher.png
  Size:        8726 bytes (compressed: 8731 bytes)
  SHA-256:     cff6e9d9bbbc14985607675fdd39058ecc3c143fdb06794b5e4be843cc49d303
- student-ai-android/android-resources/res/mipmap-hdpi/ic_launcher_foreground.png
  Destination: student-ai-android/android-resources/res/mipmap-hdpi/ic_launcher_foreground.png
  Size:        20606 bytes (compressed: 20533 bytes)
  SHA-256:     c46d746035e234413756bdde30504f374d6d82cee5ae0d05fe20afcbe16e0e4f
- student-ai-android/android-resources/res/mipmap-hdpi/ic_launcher_round.png
  Destination: student-ai-android/android-resources/res/mipmap-hdpi/ic_launcher_round.png
  Size:        9106 bytes (compressed: 9111 bytes)
  SHA-256:     69e639f2891b63241030eead7e457fd8339409dbac105ff16ab0744319014451
- student-ai-android/android-resources/res/mipmap-mdpi/ic_launcher.png
  Destination: student-ai-android/android-resources/res/mipmap-mdpi/ic_launcher.png
  Size:        4292 bytes (compressed: 4297 bytes)
  SHA-256:     e01dfa9ad6b14d27bb95e39ff63a827dafcb2542b36d894bd28a2254b1178f70
- student-ai-android/android-resources/res/mipmap-mdpi/ic_launcher_foreground.png
  Destination: student-ai-android/android-resources/res/mipmap-mdpi/ic_launcher_foreground.png
  Size:        10698 bytes (compressed: 10668 bytes)
  SHA-256:     639c2130c38c916111b5fe6638e1a15b8ce2758ce6ec61fc4ee789f9a318928f
- student-ai-android/android-resources/res/mipmap-mdpi/ic_launcher_round.png
  Destination: student-ai-android/android-resources/res/mipmap-mdpi/ic_launcher_round.png
  Size:        4660 bytes (compressed: 4665 bytes)
  SHA-256:     5aa050f302f3e73cface1df7c544d1d119b10b9a62b527ef85dbfb854abd1843
- student-ai-android/android-resources/res/mipmap-xhdpi/ic_launcher.png
  Destination: student-ai-android/android-resources/res/mipmap-xhdpi/ic_launcher.png
  Size:        14655 bytes (compressed: 14660 bytes)
  SHA-256:     44c08dcfb7a482ce06313e483e6439f781b70ee6293da343a8843c84bd0d8d65
- student-ai-android/android-resources/res/mipmap-xhdpi/ic_launcher_foreground.png
  Destination: student-ai-android/android-resources/res/mipmap-xhdpi/ic_launcher_foreground.png
  Size:        33081 bytes (compressed: 32919 bytes)
  SHA-256:     c73b49c71c5921f719d3cde699ebad1bca2adac185b772f8799a798118970262
- student-ai-android/android-resources/res/mipmap-xhdpi/ic_launcher_round.png
  Destination: student-ai-android/android-resources/res/mipmap-xhdpi/ic_launcher_round.png
  Size:        14916 bytes (compressed: 14921 bytes)
  SHA-256:     c1b884c94abf017cd34eb9c36cfc880e873f5b00ee53662b803a8d1cf6e1d6dc
- student-ai-android/android-resources/res/mipmap-xxhdpi/ic_launcher.png
  Destination: student-ai-android/android-resources/res/mipmap-xxhdpi/ic_launcher.png
  Size:        30533 bytes (compressed: 30543 bytes)
  SHA-256:     237cdc0c9c8b38477bc8665dbf898279e863044a3f92ee2118d9e42b2a919970
- student-ai-android/android-resources/res/mipmap-xxhdpi/ic_launcher_foreground.png
  Destination: student-ai-android/android-resources/res/mipmap-xxhdpi/ic_launcher_foreground.png
  Size:        67676 bytes (compressed: 67121 bytes)
  SHA-256:     62776c2137d7ad7a4768c616ed1e599d96a2364071c4c579a025391e777a8aed
- student-ai-android/android-resources/res/mipmap-xxhdpi/ic_launcher_round.png
  Destination: student-ai-android/android-resources/res/mipmap-xxhdpi/ic_launcher_round.png
  Size:        30376 bytes (compressed: 30386 bytes)
  SHA-256:     3a0cad14c1ee7b31d748e6d1add3cdd3760f494e96c174109b7ce2df474dbacf
- student-ai-android/android-resources/res/mipmap-xxxhdpi/ic_launcher.png
  Destination: student-ai-android/android-resources/res/mipmap-xxxhdpi/ic_launcher.png
  Size:        52332 bytes (compressed: 52352 bytes)
  SHA-256:     52dfafb125973dff8f38d09c0e115dc949e30716a0b85c276b1441eded87e0ee
- student-ai-android/android-resources/res/mipmap-xxxhdpi/ic_launcher_foreground.png
  Destination: student-ai-android/android-resources/res/mipmap-xxxhdpi/ic_launcher_foreground.png
  Size:        150732 bytes (compressed: 149870 bytes)
  SHA-256:     f715aba7b3978310fa384f775dbc832c791ab372656bda6f65f6f928ada176a0
- student-ai-android/android-resources/res/mipmap-xxxhdpi/ic_launcher_round.png
  Destination: student-ai-android/android-resources/res/mipmap-xxxhdpi/ic_launcher_round.png
  Size:        51822 bytes (compressed: 51842 bytes)
  SHA-256:     419b817dbbc29e30b77b1f98846c9977ed1568bf195d75977415694eb2eb743c
- student-ai-android/android-resources/res/values/ic_launcher_background.xml
  Destination: student-ai-android/android-resources/res/values/ic_launcher_background.xml
  Size:        121 bytes (compressed: 106 bytes)
  SHA-256:     9e4fe003a95570bc17cfda8217fa9ded111c3fbe4b3422014a9f56a51b96fa96

[Modified Files]
- src/components/SettingsView.tsx
  Destination: src/components/SettingsView.tsx
  Size:        4426 bytes (compressed: 1240 bytes)
  SHA-256:     519f6ed82d55a07a43b59a4e98f7d3d5a43d381d8d1dbd2fc24991cfd806fe3f
- src/index.css
  Destination: src/index.css
  Size:        7989 bytes (compressed: 2133 bytes)
  SHA-256:     51c5954573651bcf62fa196c6497835c72c78f5606b4645fe18f538a324eb92b
- src/App.tsx
  Destination: src/App.tsx
  Size:        189147 bytes (compressed: 42281 bytes)
  SHA-256:     91210af7c07d0975b7bec809a0560777b9b340bee446ee302ae95c2ad7965e61
- student-ai-android/capacitor.config.json
  Destination: student-ai-android/capacitor.config.json
  Size:        194 bytes (compressed: 142 bytes)
  SHA-256:     53709adb994526384cf189b184bd51f6d31744e933ca23289b19d0f17547fb92
- .github/workflows/build-student-ai-apk.yml
  Destination: .github/workflows/build-student-ai-apk.yml
  Size:        9971 bytes (compressed: 2647 bytes)
  SHA-256:     755b1ecfbbc6ec6677be378d344ee8a3479c281bc35d484032e018056aebd2f1

Safe Instructions to Apply to feature/student-ai-standalone-apk
---------------------------------------------------------------
1. Verify the ZIP checksum before extracting:
   sha256sum ankita-ui-parity-patch.zip
   # Expected: 521d8e1576bd754ff408af3afb1f45a37c9c82d96b9791b7799bb4efde6baa07

2. Clone (or update) your authenticated local clone and checkout the feature branch:
   git clone https://github.com/anki301004/Ankita-ai.git
   cd Ankita-ai
   git checkout feature/student-ai-standalone-apk
   git pull --ff-only origin feature/student-ai-standalone-apk

3. Confirm you are NOT on main:
   git branch --show-current
   # Must print: feature/student-ai-standalone-apk

4. Extract the archive into the repository root (preserves exact paths):
   unzip -o /path/to/ankita-ui-parity-patch.zip -d .

5. Verify the exact changed file list and diff:
   git status
   git diff --stat

6. Stage ONLY the patch files, commit, and push to the feature branch:
   git add src/lib/devicePermissions.ts src/components/PermissionsSection.tsx \
           src/components/SettingsView.tsx src/index.css src/App.tsx \
           student-ai-android/capacitor.config.json \
           student-ai-android/android-overlay student-ai-android/android-resources \
           .github/workflows/build-student-ai-apk.yml
   git commit -m "Add ANKITA adaptive icons, dark bars, and Android permissions UI"
   git push origin feature/student-ai-standalone-apk

7. Trigger the standalone APK workflow manually on GitHub Actions:
   Actions -> Build ANKITA Student AI Assistant APK (Capacitor)
   -> Run workflow -> Branch: feature/student-ai-standalone-apk
   Verify Gradle compiles MainActivity.java & AnkitaPermissionsPlugin.java,
   and confirm aapt2 dump permissions lists INTERNET, RECORD_AUDIO,
   MODIFY_AUDIO_SETTINGS, CAMERA, and POST_NOTIFICATIONS.

8. Runtime note:
   Backend-dependent /api/* features still require a deployed HTTPS backend
   URL with CORS enabled for https://localhost.
