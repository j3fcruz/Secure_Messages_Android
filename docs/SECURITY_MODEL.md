# Security model, limitations and design decisions

Evidence: engine behaviour below is covered by JVM tests that were compiled and run in the authoring sandbox (see README). Android
behaviour (Keystore, WorkManager, camera, FLAG_SECURE, device credential) is written but **not verified on a device**.

## 1. Protocol PHD-SM1 (kept; no cryptographic defect was demonstrated)
- Identity = two P-256 key pairs: key agreement (ek) and signatures (sk). Fingerprint = SHA-256("PHD-SM1/fp" | ek | sk).
- Contact card `PHDCARD1:` is self-signed (detects corruption, NOT impersonation: only fingerprint verification does that).
- Message `PHDMSG1:`: fresh ephemeral P-256 key per message -> ECDH with recipient ek -> HKDF-SHA256 (salt = ephPub|recipientEk, info = label|senderFp|recipientFp) -> AES-256-GCM
  over msgId(16) | timestamp(8) | length(4) | body, padded to 128-byte blocks, AAD = header|senderFp|recipientFp. Encrypt-then-sign: ECDSA-P256-SHA256 over label|fps|header|ciphertext.
- Nonce uniqueness: a fresh random 96-bit nonce AND a fresh key per message (tested over 150 messages).
- Verified by: round trips, modified-ciphertext/-signature/-header rejection, wrong recipient, replay, and a message produced by an independent Python/`cryptography` (OpenSSL) implementation that opens here; HKDF (RFC 5869), PBKDF2 (RFC 7914), AES-GCM, ECDH and ECDSA known answers.

## 2. Signal protocol evaluation (decision: NOT integrated)
`libsignal` provides X3DH + Double Ratchet (forward secrecy, post-compromise security). Reasons it was not added now:
1. It needs pre-key bundles and per-contact session state that is updated on every message in both directions. Offline copy/paste transports lose, duplicate and reorder messages, which is exactly where ratchet state desynchronises; a server normally distributes one-time pre-keys, which this design deliberately does not have.
2. Dependency weight (native libraries per ABI) and licensing: as far as I know libsignal is AGPL-3.0 licensed, which has consequences for a commercial/closed product. Confirm before any adoption.
3. The brief forbids inventing a ratchet; none was invented.
Decision: keep PHD-SM1 with honest limits (section 3). A future migration path is a new protocol version byte plus `libsignal` sessions inside the same transports.

## 3. Known cryptographic limitations (shown to the user in Settings and the Security dashboard)
- **No forward secrecy / no post-compromise security.** Per-message ephemeral keys protect the sender side only; the recipient's long-term ek decrypts everything addressed to it. Stolen keys + saved ciphertext = readable history.
- Key ids (first 8 bytes of the fingerprint) are visible in every message: a carrier can see who talks to whom.
- Sender authenticity needs fingerprint verification. Unverified contacts are labelled; the app never shows "verified/secure" for them. A phone number or display name is never treated as identity.
- Delivery "DELIVERED" exists only when a signed receipt arrives inside the peer's reply. "Handed off" is not proof of delivery.
- Not independently audited. No side-channel analysis.

## 4. Trust and filtering order
1. Explicit blacklist (by key id, checked on the envelope before any decryption; only counters are kept).
2. Allowed contacts (whitelist) -> normal chats.
3. Unknown but known-card senders -> Message Requests. Unknown cards -> encrypted token held (cap 30) until a card is imported.
4. Verification is separate from permission: an allowed contact stays "Unverified" until fingerprints are confirmed or the PHDVER1 code matches.
Key change (rotation notice or a different card for a known name) -> "Key changed" state and warning; rotation notices are signed by both the old and the new signing key.

## 5. Transports (outside the security boundary)
Share sheet, clipboard, exported file and QR carry **ciphertext or public cards only**; they never see plaintext or keys.
Whoever carries the text (SMS/chat/e-mail provider, clipboard managers, cloud drives) sees sender and recipient accounts, time and size, and can delete, delay, duplicate or reorder it. Screens next to each action state this. There is no INTERNET permission and no cloud component.
Exports are written to `cache/exports` (FileProvider, ciphertext only) and cleared on every app start.

## 6. Storage
One AEAD blob (AES-256-GCM, non-exportable Android Keystore key, AAD-bound, atomic replace) holds identity keys, contacts, messages, filters and counters. Attachments are separate files sealed with a per-attachment random key stored only in the message record. Vault format v2 migrates v1 automatically (tested with a v1 fixture). A vault that cannot be decrypted is never deleted automatically. FLAG_SECURE blocks screenshots and recents thumbnails. Logs contain no message content (none is written).

## 7. Auto-delete
Presets 24h/3d/7d/14d/30d, custom hours, per conversation, vault-specific, manual delete, attachment file cleanup. WorkManager runs about every 6 hours (Android controls timing) and the app also cleans on open. Safeguards (from `:core`, tested): wall-vs-monotonic clock check, anchor that is not advanced after a suspicious jump, forward jumps pause deletion, mass-deletion hold (>=100 messages and >=50%) needs confirmation, unread and queued messages are protected by default.
**Deletion cannot erase** exported or shared ciphertext, decrypted copies the user saved, screenshots, backups made earlier, the carrier's copy, or the recipient's copy. Flash storage may retain deleted blocks until overwritten.

## 8. Backup
`PHDBAK1`: PBKDF2-HMAC-SHA256 (600,000 iterations), AES-256-GCM with the header as AAD, inner SHA-256, minimum 12-character password, fresh salt and nonce, iteration-downgrade rejected. Contains private keys: treat like a key. Replay memory is included so a restore cannot reopen the replay window. Attachments are excluded. The file contains no plaintext (tested).

## 9. Threats considered
| Threat | Mitigation | Residual |
|---|---|---|
| Card swapped in transit | fingerprint / PHDVER1 verification, clear UI state | user skips verification |
| Replay / duplicate | persistent seen-id set, replay floor, 24h skew | old backups restore old state (replay list is in the backup) |
| Modified ciphertext | AEAD + signature | none known |
| Wrong recipient | recipient key id + AAD fingerprints | metadata visible |
| Blocked sender flood | rejected pre-decryption, counters only | storage of counters |
| Clock manipulation vs auto-delete | clock guard, hold, confirmation | cannot stop a user who confirms |
| Device compromise | Keystore key, FLAG_SECURE, app lock | no forward secrecy; root/malware can read memory |
| Malicious file/attachment | size caps, strict parsers, hash + AEAD, sanitised names | parser bugs possible; fuzz-style tests only |

## 10. Product notes
Distribution as a free/privacy tier (GitHub release or Gumroad APK) with paid options (multi-identity, scheduled encrypted backups, team contact directories) is possible; none is implemented. Any paid layer must not weaken the offline guarantee.
