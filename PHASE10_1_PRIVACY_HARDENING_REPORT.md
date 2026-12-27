# J.A.R.V.I.S — Phase 10.1 Privacy Hardening, Backup Isolation & Notification Listener Manifest Audit Report

**Status:** `PHASE 10.1 COMPLETE — AUTOMATED VERIFICATION PASSED — DEVICE TESTING PENDING`  
**Version:** `1.9.1` (`versionCode = 13`)  
**Previous Baseline:** `1.9.0` (`versionCode = 12`, Phase 10)  
**Application ID:** `com.jarvis.assistant`  
**Resource Namespace:** `com.example`  
**SDK Targets:** `minSdk = 26`, `targetSdk = 37`  
**Target Device:** vivo Y19s Pro / vivo V2507 (Android 16, API 36)  
**Operating Mode:** Local First (zero cloud services, zero `INTERNET`, zero new dependencies)  

---

## A. Initial Backup Configuration (Pre-Hardening Baseline)

Prior to Phase 10.1:
- `AndroidManifest.xml` declared `android:allowBackup="true"`, `android:fullBackupContent="@xml/backup_rules"`, and `android:dataExtractionRules="@xml/data_extraction_rules"`.
- Both `app/src/main/res/xml/backup_rules.xml` and `app/src/main/res/xml/data_extraction_rules.xml` contained unmodified template defaults with **zero `<exclude>` rules**.
- As a result, Android Auto Backup and device-to-device (D2D) transfers included both:
  - `jarvis_local.db` (Room v3), which stored the `notification_history` table (including encrypted notification title/body ciphertexts and metadata) alongside unrelated `commands`, `aliases`, and `execution_logs`.
  - `jarvis_notification_intelligence_prefs.xml`, which stored notification feature toggles, retention policy, quiet hours, lock-screen policy, and per-app notification rules.

---

## B. Initial `NotificationListenerService` Manifest Configuration

Prior to Phase 10.1, `JarvisNotificationListenerService` in `app/src/main/AndroidManifest.xml` was declared with:
- `android:exported="true"`
- `android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"`
- `android:label="@string/notification_listener_service_label"`
- Intent filter action `android.service.notification.NotificationListenerService`

---

## C. Why These Changes Were Necessary

1. **Non-exportable `AndroidKeyStore` keys & notification privacy:** Notification content in `notification_history` is encrypted with package-scoped AES-256-GCM keys held in hardware-backed `AndroidKeyStore` (`jarvis_notif_<first 24 hex chars of SHA-256(packageName)>`). Because `AndroidKeyStore` keys do not transfer through Auto Backup or D2D restore, backed-up encrypted notification rows cannot be validly decrypted on a new device, and notification metadata/preferences should not leave the device unnecessarily via cloud backup, D2D, or cross-platform transfers.
2. **Selective isolation without collateral loss:** Disabling `android:allowBackup` globally would unnecessarily block backup of unrelated user-authored J.A.R.V.I.S data (`commands`, `aliases`, `execution_logs`, voice/wake/background settings). Moving notification history into its own SQLite database makes file-level backup exclusion exact and clean.
3. **Official `NotificationListenerService` contract:** Official Android documentation specifies `android:exported="false"` together with `android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"` and the `android.service.notification.NotificationListenerService` intent filter. Keeping `exported="false"` avoids unnecessarily exposing the component beyond the Android system binding contract.

---

## D. New Database & Persistence Layout

| Store | Type | Schema / File | Contents | Backup Status |
| :--- | :--- | :--- | :--- | :--- |
| `JarvisDatabase` | Room SQLite | `jarvis_local.db` (**v4**) | `commands`, `aliases`, `execution_logs` | **Eligible for backup** |
| `NotificationDatabase` | Room SQLite | `jarvis_notifications.db` (**v1**) | `notification_history` (metadata + AES-256-GCM blobs) | **Excluded** |
| Voice response prefs | `SharedPreferences` | `jarvis_voice_response_prefs.xml` | TTS voice, rate, pitch, volume, audio options | **Eligible for backup** |
| Wake word prefs | `SharedPreferences` | `jarvis_wake_word_prefs.xml` | Wake word sensitivity and diagnostic settings | **Eligible for backup** |
| Background assistant prefs | `SharedPreferences` | `jarvis_background_assistant_prefs.xml` | Background service & conversation timeout settings | **Eligible for backup** |
| Notification prefs | `SharedPreferences` | `jarvis_notification_intelligence_prefs.xml` | Notification toggles, per-app rules, retention, quiet hours, migration markers (`legacy_notification_db_migrated_v1`, `legacy_notification_table_removed_v1`) | **Excluded** |

- All 4 `SharedPreferences` files were already physically separated; no preference relocation or copy was required.
- `AndroidKeyStoreContentCrypto.aliasForPackage(packageName)` (`jarvis_notif_<first 24 hex of SHA-256(pkg)>`) was preserved untouched.
- `NotificationDatabase` explicitly omits `fallbackToDestructiveMigration()`.
- `JarvisDatabase` explicitly omits `fallbackToDestructiveMigration()` and retains `MIGRATION_1_2` and `MIGRATION_2_3` verbatim.

---

## E. Exact Notification History Migration Procedure

Implemented in `com.jarvis.assistant.notifications.data.NotificationHistoryDatabaseMigrator` and wired inside `JarvisAppContainer` **before** `JarvisDatabase.getInstance(...)`:

1. Check `KEY_LEGACY_TABLE_REMOVED_V1` in `jarvis_notification_intelligence_prefs`. If `true`, return `AlreadyCompleted` immediately.
2. Check whether `context.getDatabasePath("jarvis_local.db")` exists. If absent (fresh install), commit both completion flags and return `NoLegacyDatabase`.
3. Open `jarvis_local.db` strictly read-only (`SQLiteDatabase.OPEN_READONLY`).
4. Query `sqlite_master` for table `notification_history`. If absent (v1/v2 or already migrated v4), commit both completion flags and return `NoLegacyTable`.
5. Read all rows ordered by `id ASC` across all 15 columns (`id`, `package_name`, `app_label`, `timestamp`, `notification_key`, `dedup_fingerprint`, `category`, `content_availability`, `has_content`, `encrypted_title`, `title_iv`, `encrypted_body`, `body_iv`, `was_announced`, `was_removed`).
6. If zero rows exist, commit `KEY_LEGACY_DB_MIGRATED_V1 = true` and return `EmptyLegacyTable`.
7. Insert all rows into `NotificationDatabase` inside `targetDatabase.withTransaction { dao.insertAllIgnore(sourceRows) }`, preserving original `id` values and exact raw ciphertext/IV BLOB bytes (`OnConflictStrategy.IGNORE`).
8. Load target rows via `dao.getAllForMigration()` and run `verifyCopiedRows(...)`:
   - Confirm every source row exists by `id` and matches all fields and BLOB bytes (`target == source`).
   - For rows where `hasContent == true`, `contentAvailability == AVAILABLE`, and `contentCrypto.hasKeyForApp(packageName)` is `true`, verify AES-256-GCM decryption returns non-empty text for each present encrypted title/body pair.
9. Commit `KEY_LEGACY_DB_MIGRATED_V1 = true` synchronously via `.commit()`. Return `Migrated(rowCount)`.
10. When `JarvisDatabase.getInstance(...)` subsequently opens `jarvis_local.db`, guarded `createMigration3To4(isLegacyNotificationCopyVerified, onLegacyTableDropped)` executes:
    - If `notification_history` is absent, invokes `onLegacyTableDropped()` and returns.
    - If row count `> 0` and `!isLegacyNotificationCopyVerified()`, throws `IllegalStateException("Refusing to drop populated legacy notification_history ...")`.
    - Otherwise drops the 3 indices (`index_notification_history_timestamp`, `index_notification_history_package_name`, `index_notification_history_dedup_fingerprint`), drops `notification_history`, and invokes `onLegacyTableDropped()`, which commits `KEY_LEGACY_TABLE_REMOVED_V1 = true`.

---

## F. Migration Safety & Idempotency

- **Read-only source access:** `NotificationHistoryDatabaseMigrator` never mutates or drops tables in `jarvis_local.db`.
- **Fail-closed drop guard:** `JarvisDatabase.MIGRATION_3_4` defaults to `isLegacyNotificationCopyVerified = { false }`, so no code path can drop populated legacy notification history without verified relocation.
- **No key regeneration:** Existing `AndroidKeyStore` key aliases are never deleted, rotated, or recreated during migration.
- **Crash-safe retries:** `OnConflictStrategy.IGNORE` with original `id` primary keys makes repeated executions after process death or partial failure idempotent with zero duplicate rows.
- **Synchronous marker persistence:** Completion markers use `.commit()` rather than `.apply()`, ensuring durability before the legacy table is eligible for removal.
- **Preserved failure rollback:** Any read, write, verification, or marker-persistence error returns `LegacyNotificationMigrationResult.Failed(canDropLegacyTable = false)` so the legacy table remains intact for retry on next launch.

---

## G. Exact Backup Exclusions

### `app/src/main/res/xml/backup_rules.xml` (Android 11 / API 30 and lower)
```xml
<full-backup-content>
    <exclude domain="database" path="jarvis_notifications.db" />
    <exclude domain="database" path="jarvis_notifications.db-wal" />
    <exclude domain="database" path="jarvis_notifications.db-shm" />
    <exclude domain="database" path="jarvis_notifications.db-journal" />
    <exclude domain="sharedpref" path="jarvis_notification_intelligence_prefs.xml" />
</full-backup-content>
```

### `app/src/main/res/xml/data_extraction_rules.xml` (Android 12+ / API 31+ and API 36.1+ cross-platform transfer)
- `<cloud-backup disableIfNoEncryptionCapabilities="true">` — excludes the exact 5 paths above.
- `<device-transfer>` — excludes the exact 5 paths above.
- `<cross-platform-transfer platform="ios">` — excludes the exact 5 paths above.

No `<include>` tags are specified, so Android preserves normal default backup eligibility for all non-excluded files.

---

## H. Application Data That Remains Backed Up

With `android:allowBackup="true"` preserved:
- `jarvis_local.db` (plus its SQLite sidecars): `commands`, `aliases`, `execution_logs`
- `jarvis_voice_response_prefs.xml`
- `jarvis_wake_word_prefs.xml`
- `jarvis_background_assistant_prefs.xml`

---

## I. Notification Data Excluded From Backup & Transfer

Excluded across legacy Auto Backup (API ≤ 30), Cloud Backup (API 31+), Device-to-Device transfer (API 31+), and Cross-Platform transfer (`platform="ios"`, API 36.1+):
- `databases/jarvis_notifications.db`
- `databases/jarvis_notifications.db-wal`
- `databases/jarvis_notifications.db-shm`
- `databases/jarvis_notifications.db-journal`
- `shared_prefs/jarvis_notification_intelligence_prefs.xml` (includes notification rules, retention/quiet-hours/lock-screen preferences, and migration markers)

---

## J. Final `NotificationListenerService` Security Declaration

In `app/src/main/AndroidManifest.xml`:
```xml
<service
    android:name="com.jarvis.assistant.notifications.service.JarvisNotificationListenerService"
    android:exported="false"
    android:label="@string/notification_listener_service_label"
    android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE">
    <intent-filter>
        <action android:name="android.service.notification.NotificationListenerService" />
    </intent-filter>
</service>
```
Unchanged services:
- `JarvisBackgroundAssistantService`: `android:exported="false"`, `android:foregroundServiceType="microphone"`
- `JarvisAccessibilityService`: `android:exported="true"`, `android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"`

---

## K. Final Merged Manifest & Permissions

Inspected `app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml`:
- `package="com.jarvis.assistant"`, `android:versionCode="13"`, `android:versionName="1.9.1"`, `minSdkVersion="26"`, `targetSdkVersion="37"`.
- `android:allowBackup="true"`, `android:dataExtractionRules="@xml/data_extraction_rules"`, `android:fullBackupContent="@xml/backup_rules"`.
- **Exact 5 app `<uses-permission>` entries:**
  1. `android.permission.RECORD_AUDIO`
  2. `android.permission.FOREGROUND_SERVICE`
  3. `android.permission.FOREGROUND_SERVICE_MICROPHONE`
  4. `android.permission.POST_NOTIFICATIONS`
  5. `android.permission.WAKE_LOCK`
- Plus AndroidX internal signature-level `com.jarvis.assistant.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`.
- **Narrow `<queries>`:** `ACTION_MAIN` + `CATEGORY_LAUNCHER`, and `ACTION_TTS_SERVICE`.
- **Zero prohibited permissions** (`INTERNET`, `BIND_NOTIFICATION_LISTENER_SERVICE` `<uses-permission>`, `QUERY_ALL_PACKAGES`, `SYSTEM_ALERT_WINDOW`, `RECEIVE_BOOT_COMPLETED`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `READ_SMS`, `READ_CALL_LOG`, `READ_CONTACTS`, `MEDIA_CONTENT_CONTROL`, or Device Admin).

---

## L. Database Migration Test Results (`Phase10PrivacyHardeningTest`)

All 20 migration scenarios (`m01`–`m20`) plus manifest and XML verification passed in `Phase10PrivacyHardeningTest` (`7` test methods, `0.895s`):
- `m01_to_m11_m15` — covers fresh install, empty legacy table, populated v3→v4 migration preserving IDs/fingerprints/metadata/ciphertext BLOBs, key-present decryptability verification, `commands`/`aliases`/`execution_logs` preservation, idempotency on repeat runs, and legacy table drop after verification.
- `m12_m13` — covers read/copy error returning `Failed(canDropLegacyTable = false)` and fail-closed `MIGRATION_3_4` refusing to drop populated `notification_history` when unverified.
- `m14_m16_m17` — covers missing package key preservation without key regeneration, metadata-only rows, and v1/v2 upgrade paths without `notification_history`.
- `m18` — covers `OnConflictStrategy.IGNORE` crash-recovery retry without duplicate rows.
- `m19_m20` — covers marker persistence failure handling and post-drop `AlreadyCompleted` fast path.
- `manifest_listenerServiceProtectedAndExportedFalse_exactPermissionsAndBackupRefs` — asserts merged manifest `exported="false"`, `BIND_NOTIFICATION_LISTENER_SERVICE`, exact 5 app permissions, and backup XML attributes.
- `backupRulesXml_legacyAndDataExtractionRules_excludeOnlyNotificationData` — parses `backup_rules.xml` and all 3 sections of `data_extraction_rules.xml` (`cloud-backup` with `disableIfNoEncryptionCapabilities="true"`, `device-transfer`, `cross-platform-transfer platform="ios"`), asserting exact 5 exclusions and zero blanket excludes.

---

## M. Full Automated Test Results

Command: `timeout 300 ./gradlew :app:testDebugUnitTest --console=plain`  
Result: **`BUILD SUCCESSFUL in 1m 49s` — `suites=17 tests=233 failures=0 errors=0 skipped=0`**

| Suite | Tests | Time (s) |
| :--- | ---: | ---: |
| `BackgroundAssistantTest` | 38 | 5.096 |
| `CommandDatabaseTest` | 8 | 0.671 |
| `CommandInterpreterTest` | 9 | 0.652 |
| `ControlEngineTest` | 11 | 0.766 |
| `ExampleRobolectricTest` | 1 | 11.439 |
| `ExampleUnitTest` | 1 | 0.001 |
| `ExecutionHistoryDatabaseTest` | 2 | 0.159 |
| `JarvisFoundationTest` | 3 | 8.181 |
| `NotificationIntelligenceTest` | 22 | 5.969 |
| `Phase08StabilityAndValidationTest` | 6 | 0.399 |
| `Phase09AppSwitchingAndConversationTest` | 40 | 4.254 |
| `Phase10PrivacyHardeningTest` | 7 | 0.895 |
| `SpeechEngineTest` | 7 | 1.294 |
| `VoiceCommandGrammarAndNBestTest` | 8 | 0.258 |
| `VoiceResponseAudioTest` | 40 | 6.353 |
| `WakeWordDiagnosticTest` | 20 | 0.250 |
| `WakeWordEngineTest` | 10 | 0.053 |
| **Total** | **233** | — |

Pre-existing non-blocking deprecation warnings only (`createComposeRule()` in `JarvisFoundationTest`/`NotificationIntelligenceTest`; Robolectric `addResolveInfoForIntent`/`isActivityIntent` in `Phase09AppSwitchingAndConversationTest`).

---

## N. APK Build & Protected Asset Integrity Results

Command: `timeout 240 ./gradlew assembleDebug --console=plain`  
Result: **`BUILD SUCCESSFUL in 19s`**
- **APK Path:** `app/build/outputs/apk/debug/app-debug.apk`
- **Exact Size:** `176,072,293` bytes
- **Timestamp:** `2026-12-27 11:37:58.944374291 +0000`
- **Packaged XML Resources Verified in APK:** `res/xml/backup_rules.xml`, `res/xml/data_extraction_rules.xml`, `res/xml/jarvis_accessibility_service.xml`
- **Protected Assets (Disk vs APK SHA-256): `17/17` EXACT MATCH**

| Asset | Bytes | SHA-256 |
| :--- | ---: | :--- |
| `assets/audio/welcome_sir.wav` | 1,072,822 | `D6ED072CFB0E98FE1FE12410AF24DAB8D39AA7EF158BFE14EEAA0ED90A20BEE6` |
| `assets/wakeword/jarvis.onnx` | 415,224 | `C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4` |
| `assets/model-en-us/README` | 199 | `C0CF286E4F7783306C5F6469B37DB69228FB16803B03CAE661EDB2D7BBA64EBB` |
| `assets/model-en-us/am/final.mdl` | 15,962,575 | `75370A0137F9DAF8F469DEDD7DAA4513AE7A621F03240C6E512E2B50B656A7B6` |
| `assets/model-en-us/conf/mfcc.conf` | 131 | `1E2228006D01D805AD1C267FEE9F79709CA87AC51BD82B0E3F5C69BA543F0FC4` |
| `assets/model-en-us/conf/model.conf` | 290 | `8F14CB1EEB07C762C371DB648C6BE688D347236155CA0F64FB13B6567A8CE81F` |
| `assets/model-en-us/graph/Gr.fst` | 24,013,795 | `023C8B7E30704A9E37765C635C252E608A02F361235BF94ABDCF2A5225D85B20` |
| `assets/model-en-us/graph/HCLr.fst` | 22,416,994 | `5CAAFBA3081E1646545AC6BFF0DD7A318E53DCBDC86F237909CE1D2AC1293D34` |
| `assets/model-en-us/graph/disambig_tid.int` | 102 | `9AD87CC166D0998F08F758F47A6223A120DFFFCBEE805C4849C3AA5E6BB3C0FC` |
| `assets/model-en-us/graph/phones/word_boundary.int` | 1,761 | `DA199D9C991E0E84681DDBB34627B915B26302D50A8FDAA23C51E2BC3A50B5C3` |
| `assets/model-en-us/ivector/final.dubm` | 168,048 | `8C5D7DD69D2122313BAAF19F61F35DD3FA18B70C62AC0687E311E1C46E6DACA7` |
| `assets/model-en-us/ivector/final.ie` | 8,288,887 | `3F37FAF90C375B9E4740B569398B5829ED9CC07D19BE6D441F72C3B71D7EFCC6` |
| `assets/model-en-us/ivector/final.mat` | 44,975 | `DDD83586DC5F928CDA8738B922C85FFE38FC789CB5F9151A712CA12F37265382` |
| `assets/model-en-us/ivector/global_cmvn.stats` | 1,080 | `33BE09AFCC80059847A275C3D043B51F1AB954C7C2438DDBBF4745E8BA144FF9` |
| `assets/model-en-us/ivector/online_cmvn.conf` | 95 | `A2F3571754B64297CB7EFB2E7CA3DF61995C5A45FCBB97188F90613552BB2DFE` |
| `assets/model-en-us/ivector/splice.conf` | 35 | `9F0C5F7C82D18EAF25D8BCE470EFA9F7741F88411FE428774BC0A9BB69A24756` |
| `assets/model-en-us/uuid` | 36 | `CC8B38A035209FE59794630EE002469BE9F15D39AF4B7CC6DBC98C951ECF5939` |

---

## O. Remaining Physical-Device Tests (Pending)

The following **cannot** be executed inside this headless build container and remain pending on the physical **vivo Y19s Pro / V2507 (Android 16, API 36)**:

1. **System Notification Listener Binding (`exported="false"`):** Verify Android Settings lists J.A.R.V.I.S Notification Access, grants access cleanly, and binds/unbinds `JarvisNotificationListenerService` without error when `android:exported="false"`.
2. **Real Backup & D2D Exclusion Verification:** Run real Android backup inspection (`adb shell bmgr backupnow` / restore test or real D2D transfer) to confirm `jarvis_notifications.db*` and `jarvis_notification_intelligence_prefs.xml` are excluded while `jarvis_local.db` and voice/wake/background prefs remain included.
3. **Real On-Device v3 → v4 Upgrade with `AndroidKeyStore` Ciphertext:** Upgrade an installed v1.9.0 (`versionCode = 12`) build containing real encrypted `notification_history` rows to v1.9.1 (`versionCode = 13`) and confirm existing rows remain readable in Notification History and via voice query without key loss or duplicate entries.
4. **Full Phase 10 Hardware Checklist:** Real `AndroidKeyStore` AES-GCM encryption/purge, live lock-screen redaction, quiet hours, rapid notification grouping, mid-queue privacy downgrade, isolated voice stop behavior, and ongoing Phase 06–09 acoustic/foreground service checks.
