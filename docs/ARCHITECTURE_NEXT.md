# Next architecture milestone: plan only (no code, no claims)

Status: design for review. Nothing here is implemented or verified. Items tagged **(verify)** are API or policy facts recalled
from documentation that must be checked against current official docs before implementation; dependency versions are deliberately not chosen here.
Gate: implementation starts only after `./scripts/verify.sh` prints `OVERALL: PASS` on a real Android toolchain.

## 1. Claims policy
Allowed once true and evidenced: "app-managed data is encrypted at rest on this device"; "the app requests no network permission".
Never claimed: end-to-end encryption, protection of carrier SMS transport, protection of the system SMS provider, forensic unrecoverability, or production readiness without device testing.

## 2. Source of truth and data classes
| Data | Lives in | Protection |
|---|---|---|
| Normal inbox messages | Android Telephony provider (the default SMS app must write them) | **Plaintext, system-managed, readable by privileged apps.** Not covered by this app's encryption. |
| Filtered/blocked messages, vault messages | App database only, NOT written to the provider (decision D-7) | Encrypted at rest by the app |
| Whitelist, blacklist, rules, retention, settings | App database | Encrypted at rest |
| Attachments of app-managed messages | App-private files | Encrypted at rest (streaming AEAD) |
| Auth throttle state | App-private storage | AEAD under a Keystore key (closes finding A-2) |
Consequence: moving a conversation into the vault means copying it into the encrypted DB and deleting it from the provider; if the user stops using this app as default, vault data is not in the system store.

## 3. Modules (dependency rule: only `:app` sees everything; `:core` stays pure JVM and gains no crypto)
`:core` (pure rules) / `:security` (Android: Keystore, BiometricPrompt, key wrapping) / `:storage` (Room, SQLCipher, migrations, repositories) / `:telephony` (receivers, provider access, role, SMS/MMS) / `:app` (Compose UI, wiring).

## 4. Key hierarchy
| Key | Origin | Purpose |
|---|---|---|
| KEK (Keystore) | AES-256 key generated inside Android Keystore, non-exportable, StrongBox when available (verify) | Wraps data keys |
| DEK-db | 256 random bits from `SecureRandom` | Opens the SQLCipher database |
| DEK-vault | separate random key (D-3) | Vault data |
| Attachment keys | random per file, wrapped by a DEK | Attachment files |
| Vault KEK | Keystore key requiring user authentication (BiometricPrompt `CryptoObject`) | Gates vault access |
Keys never exist as `String`; byte arrays are cleared after use; nothing key-like is logged, backed up, or put in an intent. No hardcoded keys.

## 5. Ciphers: one requirement conflict to resolve (D-1)
The requirement says "AES-256-GCM" and "SQLCipher-compatible database". **SQLCipher encrypts database pages with AES-256-CBC plus HMAC-SHA512 by default, not GCM (verify).**
So the honest wording is: database = SQLCipher (AES-256 + HMAC); wrapped keys, blobs, attachments, backups, throttle state = AES-256-GCM.
Alternative: field-level AES-GCM inside plain Room, which loses SQL search and FTS over message bodies (conflicts with the message-search requirement).
GCM rules for every blob: 96-bit IV never reused (let the Keystore provider generate it, `randomizedEncryptionRequired`), 128-bit tag, versioned record header `version | keyId | iv | ciphertext+tag`, associated data binding table, row id and format version so ciphertexts cannot be swapped between rows, and a per-key invocation budget (NIST SP 800-38D limit for random IVs, 2^32) that triggers rotation. Use platform `javax.crypto` or a reviewed library (e.g. Tink); no custom constructions, no custom chunking for attachments.

## 6. Key rotation
1) KEK rotation: create new Keystore key, re-wrap DEKs (no data rewrite). 2) DEK rotation: re-key the database (SQLCipher rekey/export) and re-encrypt attachments.
Crash safety: write new, verify (decrypt sample + integrity), switch a single journaled pointer, delete old; resumable after process death. Triggers: schedule (D-4), suspected compromise, invalidated Keystore key, invocation budget.
Pure parts (rotation state machine, header parsing, journal) can live in `:core` and be unit-tested on the JVM; Keystore behaviour needs instrumented tests.

## 7. Recovery
Keystore keys are device-bound: factory reset, a new device, key invalidation (including biometric re-enrolment if `setInvalidatedByBiometricEnrollment` is set) make data permanently unreadable. There is no cloud recovery by design.
Options: R1 encrypted local backup (Phase 8: Argon2id, which needs a library, plus AES-256-GCM, versioned and tamper-checked); R2 optional recovery key (random 256 bits shown once, wraps the DEK). Forgetting the backup password and losing the recovery key means permanent data loss and the UI must say so.

## 8. SMS/MMS and the default SMS role (verify all)
- Becoming default: `RoleManager.ROLE_SMS` on Android 10+, `Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT` below. Only from an explicit user action.
- Components the role requires: a receiver for `SMS_DELIVER` (permission `BROADCAST_SMS`), a receiver for `WAP_PUSH_DELIVER` with the MMS MIME type (permission `BROADCAST_WAP_PUSH`), an activity for `SENDTO` on sms/smsto/mms/mmsto, and a service for respond-via-message (permission `SEND_RESPOND_VIA_MESSAGE`). These are exported by necessity and guarded by those system permissions; each needs an explicit review.
- Permissions to request, each justified at first use: SEND_SMS, RECEIVE_SMS, READ_SMS, RECEIVE_MMS, RECEIVE_WAP_PUSH; optional READ_CONTACTS; POST_NOTIFICATIONS (Android 13+); USE_BIOMETRIC. Multi-SIM may need phone-state access. Google Play restricts SMS permissions to default-handler apps (policy, verify before publishing).
- Receive path: `SMS_DELIVER` -> normalize -> `FilterEngine` -> route: INBOX writes to the provider and notifies; FILTERED/BLOCKED/vault go to the encrypted DB only. Keep receiver work short; hand off to expedited WorkManager.
- Losing the role: the app can no longer write the provider; it must degrade to read-only and say so.
- MMS has no public parser for received PDUs. Prefer `SmsManager` MMS APIs, which are performed by the system and should need no INTERNET permission (verify). A custom MMS HTTP stack would need network capabilities and an explicit architecture decision; until then keep `tools:node="remove"` for INTERNET. Recommend MMS as its own late milestone because it cannot be tested without a SIM and carrier.

## 9. Test strategy per layer
JVM (core: rules, header/journal state machines) / instrumented on emulator (Keystore, SQLCipher, Room migrations, provider writes, `adb emu sms send`) / physical device with SIM (default-role flow, multi-SIM, MMS, biometrics, carrier behaviour). A layer is "verified" only with executed results for that layer.

## 10. Milestones and acceptance evidence
M0 verification pass (`OVERALL: PASS`) -> M1 `:security` Keystore wrapper -> M2 `:storage` encrypted DB -> M3 `:telephony` SMS + role -> M4 vault -> M5 backup/restore -> M6 MMS. Each milestone is done only with executed test output; M3 and later also require device evidence.

## 11. Decisions needed from the owner
| ID | Decision |
|---|---|
| D-1 | Accept "SQLCipher (AES-256+HMAC) for the database, AES-256-GCM for everything else", or give up SQL search to use GCM everywhere |
| D-2 | Is the main (non-vault) DB unlocked silently at app start, or behind biometrics/PIN? |
| D-3 | One DB with one DEK, or a separate DB/DEK for the vault |
| D-4 | Rotation schedule (e.g. yearly), and whether rotation is automatic |
| D-5 | App PIN: separate KDF-derived secret (needs an Argon2id library) vs system device credential only |
| D-6 | Offer a recovery key (R2)? |
| D-7 | Keep filtered/blocked messages out of the system provider (recommended) |
| D-8 | Allow whitelisting alphanumeric/short-code senders (spoofable), and with what warning |
