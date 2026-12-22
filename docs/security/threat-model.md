# Threat model (STRIDE + privacy), draft 1

**Assets:** message content, identity and session keys, contact graph, local history, invitations.
**Trust boundary:** only the two endpoints see plaintext. Relay, network and push providers are untrusted.

- **Content confidentiality:** E2EE protects it between uncompromised devices.
- **Identity privacy:** no phone or email; this is pseudonymity, not anonymity.
- **Metadata privacy:** relay still sees IP, timing, size and queue activity.
- **Device security:** separate controls; a compromised OS defeats them.

"Test" means planned. Only relay behaviour (authorization, replay, tampering, expiry, limits) has automated tests, in `relay/test`; no row is fully verified.

| # | Threat and attacker | Impact | Mitigation | Residual risk | Test |
|---|---|---|---|---|---|
|1|Relay takeover (full control)|Metadata, drop/delay|E2EE; no keys on server|Traffic correlation, denial of service|Inspect relay memory/DB for canary plaintext|
|2|Database dump|Queue records, ciphertext|Store token/key material minimally; TTL|Sizes and times leak|Dump and review|
|3|Network interception|Metadata|TLS + E2EE|IP visible|Proxy capture|
|4|Malicious relay replays/withholds|Confusion, loss|Protocol replay rejection; message IDs|Withholding may look like offline|Fault-injecting relay|
|5|MITM during invite|Impersonation|QR in person; bind identity hash; safety number|Link sent over a hostile channel|Swap bundle|
|6|Key substitution|Impersonation|Trust on first scan; block on key change|User approves blindly|Change key, expect block|
|7|Tampering|Corruption|Authenticated encryption|Drop still possible|Bit-flip|
|8|Reordering|Misleading history|Ratchet skipped-key limits|Delays|Shuffle delivery|
|9|Queue impersonation|Theft or spam|Per-queue signing keys|Stolen device keys|Forged, replayed requests|
|10|Device theft|History exposed|Encrypted DB, Keystore, app lock|Unlocked device, weak passcode|Extract storage|
|11|Malware/spyware|Full compromise|FLAG_SECURE, no secrets in logs|**Cannot prevent**|Review only|
|12|Phishing invite|Contact with attacker|Show unverified state|Social engineering|Usability review|
|13|Malicious update|Full compromise|Protected signing key, pinned and verified dependencies, reproducible builds as goal|Signer compromise|Dependency verification|
|14|Traffic/IP analysis|Who talks to whom|Separate queues; optional Tor later|Significant in MVP|Capture analysis|
|15|Local data access|Leak|No plaintext caches; clipboard marked sensitive|Rooted device|File scan|
|16|Cloud backup|Key/history leak|Disable backup and device transfer|OEM tools|Backup and restore attempt|
|17|Recipient compromised or dishonest|Copies of content|Disclose; disappearing messages|**Unpreventable**|Review|
|18|Abusive user|Spam, harassment|Delete queue to block; size and rate limits|New invite needed to abuse again, but leaked invites can be used once|Limit and block tests|
