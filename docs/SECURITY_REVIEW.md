# Security boundary review (`:core`), audit remediation

Scope: static review of the pure-JVM `:core` module at five boundaries: authentication state persistence, clock
manipulation, address normalization, deletion safeguards, restoration of external state. Method: reading the code, writing
the abuse cases as tests, cross-checking expected values with an independent Python port.
Not in scope: cryptography (none implemented yet), Android components, device behaviour, penetration testing.
Severity is the reviewer's judgement of impact on the app's stated goals (privacy, correct filtering, no unintended data loss).

**Evidence status: nothing below has been compiled or executed.** The new tests exist (63 test annotations in 8 new files) and their
expected values were cross-checked in Python, but they have not been run by JUnit. Status words: FIXED = code and tests written;
DOCUMENTED = limitation recorded, no code change possible in `:core`; DEFERRED = belongs to a later phase.

## Findings
| ID | Boundary | Finding | Sev. | Status |
|---|---|---|---|---|
| A-1 | Auth state | Loaded `ThrottleState` was trusted as is: negative or oversized values, or a lock without its failures, could be injected, and **deleted or corrupt state meant "clean"**, which resets attempts. | High | FIXED: `ThrottleStateValidator`, strict canonical `ThrottleStateCodec`, `ThrottleRecovery` fails closed (maximum lock) on corrupt, invalid, or deleted-after-setup state. |
| A-2 | Auth state | An attacker who can write the store with a valid key can still reset it. The "setup completed" marker is itself a stored flag. | High | DEFERRED to Phase 4: encrypt state with AEAD under a Keystore key; derive "setup completed" from the existence of the Keystore key alias rather than a flag in the same store. |
| A-3 | Auth state | After a reboot only the wall clock is available; moving it forward shortens a lock. | Med | DOCUMENTED. Mitigation plan: prefer system-enforced throttling for credentials gated by Keystore user authentication; app-level PIN needs a design decision (see ARCHITECTURE_NEXT D-5). |
| B-1 | Clock | A forward jump of the device clock made retention delete data early, undetectably. | High | FIXED: `ClockGuard` (monotonic vs wall drift in one boot; wall gap limit across reboots), `RetentionEvaluator.planGuarded`, anchor that does not advance past an unconfirmed verdict (waiting does not launder a jump), mass-deletion hold (>=100 and >=50% of messages). Every non-OK verdict only pauses deletion. |
| B-2 | Clock | The unguarded `plan()` remains for compatibility. | Low | DOCUMENTED: scheduled cleanup must call `planGuarded` and persist the anchor. |
| B-3 | Clock | Temporary blocks (`SenderListManager`) use the wall clock; a forward jump ends them early. | Low | DOCUMENTED: not a security boundary on a user-owned device. |
| C-1 | Normalization | `trim()` copied attacker-sized input before the length check. | Low | FIXED: reject raw input over 256 chars first. |
| C-2 | Normalization | National-format numbers are interpreted under one default region; if the region changes (travel, SIM swap) they map to different keys and a blacklist silently fails open. | Med | DOCUMENTED: integration must supply the SIM/network country per message and store E.164. |
| C-3 | Normalization | **Alphanumeric sender IDs and caller IDs are not authenticated by carriers.** Whitelisting `BANK` (or a number) lets anyone who spoofs it bypass the blacklist and the unknown-sender filters, because whitelist wins. | Med | DOCUMENTED, needs a product decision (ARCHITECTURE_NEXT D-8): warn in the UI when whitelisting an alphanumeric/short-code sender; treat the whitelist as convenience, never as authentication. |
| C-4 | Normalization | `+44 (0) 7911...` style numbers, NANP area-code validity, and code points newer than the runtime's Unicode tables are rejected or unresolvable. | Low | DOCUMENTED: all fail safe (never block). |
| D-1 | Deletion | Confirmation was a bare `Boolean`: a dialog could confirm request A while code executed request B. | Med | FIXED: `DeletionTicket` bound to a request fingerprint, 2-minute TTL, expires if the clock moves backwards. The Boolean overload remains for compatibility. |
| D-2 | Deletion | Deleting vault messages needed no extra authentication. | Med | PARTLY FIXED: `ManualDeletionSelection.includesVaultMessages`. Core cannot authenticate; the caller must require fresh vault authentication when it is true (Phase 5). |
| D-3 | Deletion | Auto-cleanup safety rules (drafts, in-flight, unread kept by default) | n/a | Reviewed, no defect. |
| E-1 | External state | `restore` accepted any `SenderEntry`: a non-canonical address could never match, so a blacklist entry looked present but never worked; hostile ids could overflow `nextId`; labels/notes bypassed validation (bidi controls reach the UI). | High | FIXED: canonical address check (`AddressKeys`), id range 1..`MAX_ENTRY_ID`, canonical text, non-negative timestamps; id space exhaustion reported as `LimitReached`. Restore stays all-or-nothing. |
| E-2 | External state | Persisted `RetentionPolicy` was unvalidated (sizes, key forms). | Med | FIXED: `RetentionPolicyValidator`. |
| E-3 | External state | Provider timestamps: sender-supplied `date_sent` must not drive retention. | Low | DEFERRED to SMS integration: use the local receipt time. |
| E-4 | External state | Encrypted-backup parsing (version, sizes, tampering) is not implemented. | n/a | DEFERRED to Phase 8; same principle: validate before parse, canonical form on import. |

## Remaining limitations (security)
- No cryptography exists yet. Nothing in this repository encrypts anything; no claim of encryption, end-to-end security or production readiness is made.
- Normal SMS in the Android system provider will be plaintext regardless of this app (see ARCHITECTURE_NEXT section 2).
- Local filtering does not stop carrier delivery. "Blocked" means hidden by the app.
- None of the above has been verified on a device or an emulator.

## Addendum (0.2.0): messenger release
Cryptography now exists. See `docs/SECURITY_MODEL.md`. Resolved from the findings above: A-2 partly (vault AEAD under a Keystore key), E-4 (backup parser validates before use; tamper tests), D-2 (vault requires device credential to open; vault chats are hidden on background). Still open: A-3, C-2/C-3 (SMS is not part of this product direction), no device verification of any Android behaviour.
