ANKITA Student AI Assistant — Three Fixes Transfer Patch
==========================================================

SYNC STATUS: NOT SYNCED / NOT PUSHED TO GITHUB
Repository:    anki301004/Ankita-ai
Target branch: feature/student-ai-standalone-apk

Archive Details
---------------
Archive: ankita-three-fixes-patch.zip
Size:    4935 bytes
SHA-256: 8ab2d98ea3b6db22a76116853b1fba27718d5a87e39e0dbe346116215c97593d
Entries: 3 files

Included Files (Exact Repository-Relative Paths)
------------------------------------------------
- package.json
  Size:       1016 bytes (compressed: 427 bytes)
  SHA-256:    5afa55e80740f80ef4c8e0482decd44bef360523d5f24438a271f6066c1425c4
- src/lib/devicePermissions.ts
  Size:       5203 bytes (compressed: 1428 bytes)
  SHA-256:    a71724866d253071392676173b1cc5b87b7bd9e3ff619954d6ad787b7f0d850c
- .github/workflows/build-student-ai-apk.yml
  Size:       10047 bytes (compressed: 2666 bytes)
  SHA-256:    c2ac990f90f5191c37f993a908a8f27fe348f0032c36bab0d68555de2267d420

Summary of Included Fixes
-------------------------
1. package.json: Added exact-pinned "@capacitor/core": "7.6.11" under dependencies.
2. src/lib/devicePermissions.ts: Switched to Capacitor 7 registerPlugin() API with
   strict Capacitor.isNativePlatform() && Capacitor.getPlatform() === "android" gating.
3. .github/workflows/build-student-ai-apk.yml: Fixed set -u unbound variables using
   ${ANDROID_HOME:-<unset>} / ${ANDROID_SDK_ROOT:-<unset>} and added :? guards on
   AAPT2 and APKSIGNER paths.

Exclusions
----------
No node_modules, dist/, package-lock.json, bun.lock, secrets, or unrelated files.

Extraction & Safe Apply Instructions
------------------------------------
1. Verify archive checksum before extracting:
   sha256sum ankita-three-fixes-patch.zip
   # Expected: 8ab2d98ea3b6db22a76116853b1fba27718d5a87e39e0dbe346116215c97593d

2. Confirm you are on the target feature branch (NEVER main):
   git branch --show-current
   # Expected: feature/student-ai-standalone-apk

3. Extract into the repository root (preserves exact relative paths):
   unzip -o /path/to/ankita-three-fixes-patch.zip -d .

4. Verify checksums of extracted files match this README:
   sha256sum package.json src/lib/devicePermissions.ts .github/workflows/build-student-ai-apk.yml

5. Review changes before committing to feature/student-ai-standalone-apk:
   git status
   git diff package.json src/lib/devicePermissions.ts .github/workflows/build-student-ai-apk.yml
