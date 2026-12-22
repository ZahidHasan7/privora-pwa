# Cryptographic library evaluation (12 Dec 2026)

Status: **proposed, blocked on a licence decision**. Based on a short targeted search, not a code audit.

| | libsignal | vodozemac | OpenMLS |
|---|---|---|---|
| Licence | AGPL-3.0 | Apache-2.0 | MIT |
| Protocol | PQXDH + Triple Ratchet | Olm | MLS (RFC 9420) |
| Post-quantum | Yes, hybrid | No | Not assumed for MVP |
| Android | Java/Kotlin artifacts | Own binding work | Own binding work |
| Concerns | Unsupported outside Signal; APIs change without notice | 64-bit MAC in Olm v1; Feb 2026 disclosure (Matrix disputes exploitability); require >= 0.11.2 | Group protocol needs commit ordering and update policy for 1:1; dependency advisories to track |

## Proposal
Use libsignal, pinned to an exact version, **only if PRIVORA is released under AGPL-3.0**. It is the only candidate here with hybrid post-quantum ratcheting and Android artifacts. Every upgrade needs a session-state migration test.

If AGPL is unacceptable: evaluate OpenMLS next, including a binding and its own review. Do not ship until then. No custom protocol in any case.

## Sources
- https://github.com/signalapp/libsignal
- https://matrix.org/blog/2026/02/analysis-of-reported-issues-in-vodozemac/ (18 Feb 2026)
- https://osv.dev/vulnerability/RUSTSEC-2026-0445 ; RUSTSEC-2026-0451 (6 Nov 2026)
- https://blog.openmls.tech/SRL-OpenMLS_security_assurance_assessment.pdf (11 Mar 2026)

## Still to verify
Exact versions, minimum SDK, transitive licences, SQLCipher for Android, current MASVS/MASTG, export obligations.

## Proof of concept (12 Dec 2026)
libsignal 0.108.7 (Node, not Android): two-party tests through the relay pass; see `../../chat`. Adoption still needs the AGPL decision.

## Decision (12 Dec 2026)
The owner asked for the best option: libsignal, with PRIVORA released under AGPL-3.0. Revisit before first distribution if that is unacceptable.
