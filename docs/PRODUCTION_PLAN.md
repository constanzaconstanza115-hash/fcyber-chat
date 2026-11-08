# FCyber Chat - Production Plan (Android secure version, real server, launch gates)

Author: planner (Opus 5.5), 2026-10-28/29. Readers: the owner (Spanish parts) and the builder models (English parts).
Status of the project when this was written: Phase 0, Phase 1 and Phase 2 done in C:\Chat (Node/TypeScript test
client, libsignal 0.106.1, own ML-DSA-65 hybrid signature layer, prekey pools, memory-only Python relay, "Delete chat",
181 tests green, everything local, no remote, no deploy). Nothing in this plan was built. No code was written, nothing
was installed, nothing was pushed or deployed while writing it.

Rules for reading this plan
- VERIFIED = the planner checked it on 2026-10-28/29 with the command or URL shown. UNVERIFIED = not checked; a builder
  must check it before relying on it.
- The owner decided: build everything as if it will be launched (no demo shortcuts), but still in phases, and every
  phase ends only when its tests pass.
- The 5 closed decisions are NOT reopened: (1) the company admin approves every member and cannot read messages;
  (2) a message disappears 30 s after it is opened (20 s optional), no visible countdown, unopened messages expire
  after 3 h; (3) web prototype first, Android is the secure version; (4) aliases under a company code, about 50 per
  code, one device per person, no history recovery; (5) libsignal (AGPL-3.0) and the chat code (app + message server)
  are published as open source, while FCyber admin/billing/login/scanner stay closed. Plan B (closed source) =
  vodozemac + OpenMLS + ML-KEM + paid review, only if the lawyer says so.
- Wording rule (applies to this file too, because `packages/ui/test/ui.test.ts` scans every .md file in the repo):
  this plan never writes the forbidden marketing words listed in README.md and RULES_BUILDER.md. When it needs to
  refer to them it says "the forbidden words (F-list)". Builders: keep it that way, or the UI test turns red.

### SUPERSEDED (owner decisions E1-E8, closed 2026-11-07 — read this BEFORE anything below)

The owner closed decisions E1-E8 on 2026-11-07. This block overrides any conflicting text in the rest of this
document (none of the sections below were rewritten yet — a builder opening this plan reads this block first):

- **E1 (Google Play account) — DROPPED.** No Google Play account of any kind, personal or organization. Not needed:
  see E3.
- **E2 (unopened-message retention) — CHANGED.** Max **1 hour** on the server/phone, not 3 h. Every "3 h" in
  sections A.6, B.2, B.3 (point 3 and the sweeper), B.4 is now **1 h**.
- **E3 (Google / Play distribution) — DROPPED. ONLY the `nogms` build exists.** No FCM, no Play Store, no `play`
  build flavour at all — this is not "nogms by default, play optional" anymore, it's the only build. Distribution is
  word-of-mouth / direct link + QR (more private: nothing public to find). This makes irrelevant: all of section A.4
  (Google Play in 2026), A.6 F1-F4 and the FCM half of B.0/B.4, the `play` flavour in B.1/B.4, gate **G-PS (Play
  Store)** in section D, and Phase F/H items about Play listing, closed-test, Data safety form, Play App Signing.
  Keep B.4's "second backend" (own WebSocket / foreground service) as the ONLY push path, not the fallback.
- **E4 (how contacts/chats start) — REDESIGNED, replaces section B.5 as written.** No admin-signed membership
  roster. Instead: (a) each user has their own QR code; the other scans it and the two become chat contacts, with an
  "unlink" option; (b) the invite LINK is how the app itself spreads — whoever receives it must register AND PAY
  before they can use the app; (c) once registered, that person gets their own shareable link/QR and can invite
  anyone, who is added as a contact of THAT person specifically (a viral chain, not a company roster). Section B.5
  ("Company / admin model": company codes, admin claim, admin-signed membership/revocation records, roster, "X
  joined"/"X removed") needs to be rewritten around this peer-to-peer model instead. Section B.7 (groups/general
  chat = "company roster") and B.6 (admin console's `/prov/companies` API) assumed the company model too and need
  rethinking once B.5 is rewritten — not done yet.
- **E5 (who approves contacts) — DROPPED as "admin approves every member" (was also one of the original "5 closed
  decisions" at the top of this file, point 1 — that point is now overridden).** With E4's peer QR model there is no
  admin gate for individual contacts. What still needs *some* control is the PAYMENT at registration (see E4), not
  contact approval.
- **E6 (hosting) — CONFIRMED Railway**, same provider as the scanner and the game relay (nothing to change in the
  plan).
- **E7 (minSdk/targetSdk) — minSdk CONFIRMED 31** (Android 12), as already written in B.1. **targetSdk/compileSdk 36
  stays as planned (B.1, D1) even though E3 drops Google Play** — the owner chose to build against 36 anyway so
  nothing needs redoing if Play distribution is added later. (The "must target 36" part of D1 is a Play rule that no
  longer applies with E3, but building at 36 regardless was a deliberate forward-compatible choice, not an
  oversight — don't "fix" it back down.)
- **E8 (permissions) — CONFIRMED** (repo/Gradle access, a phone or emulator, private GitHub, Railway staging). The
  **lawyer budget line item is dropped/postponed** — the owner said to leave the lawyer out of scope for now. This
  does NOT remove gate **G-L (Lawyer)** from section D as a future external gate, just removes it as a near-term
  blocker/cost to plan around right now.
- **Payment (new, wasn't in the original E-list):** recommended — and pending final owner confirmation — to use the
  SAME Stripe account already used for the scanner (FCyberSecurity LLC), not a separate personal account. Ties into
  the owner's standing goal to centralize all payments under the LLC.

Net effect on the roadmap (section C): Phase F's Play-listing work and gate G-PS drop out entirely; Phase B's
acceptance tests (company isolation, admin-signed records) need rewriting once B.5 is redesigned; Phase E (closed
admin console) still stands for billing/plan management but its provisioning API shape depends on the new B.5/B.6.
None of this has been rewritten in detail yet — do that (Opus) before Phase A/B builder work starts on the affected
parts.

---------------------------------------------------------------------------------------------------

## A. VERIFIED FACTS

### A.1 libsignal for Android

| # | Fact | Status and source |
|---|------|-------------------|
| A1 | Maven Central is STALE for libsignal: `org.signal:libsignal-android` and `org.signal:libsignal-client` on Maven Central stop at **0.86.5** (lastUpdated 2025-11-17). Our pin 0.106.1 is NOT on Maven Central. | VERIFIED: `curl https://repo1.maven.org/maven2/org/signal/libsignal-android/maven-metadata.xml` |
| A2 | Signal now publishes the Java/Android packages to its own Maven repository `https://build-artifacts.signal.org/libraries/maven/`. The README says "Older builds were published to Maven Central instead." | VERIFIED: README at https://raw.githubusercontent.com/signalapp/libsignal/main/README.md section "Use as a library" |
| A3 | `org.signal:libsignal-android:0.106.1` exists there (versions listed up to 0.106.1, lastUpdated 2026-10-28). The matching `org.signal:libsignal-client:0.106.1` exists too. Same version as our npm pin, so Node and Android can run the exact same libsignal release. | VERIFIED: `curl https://build-artifacts.signal.org/libraries/maven/org/signal/libsignal-android/maven-metadata.xml` |
| A4 | libsignal v0.106.1 was tagged 2026-10-28T00:09Z, v0.106.0 on 2026-10-23, v0.105.4 on 2026-10-22: releases come several times per week. | VERIFIED: GitHub API `repos/signalapp/libsignal/releases` |
| A5 | AAR SHA-256 (published file `libsignal-android-0.106.1.aar.sha256`): `865b2cfba4005ba830800021f70144687252c095880171d4cd213e29f989d204`. `.sha1`, `.asc` (PGP signature) and Gradle `.module` files are published. Who owns the PGP key was NOT checked. | VERIFIED (hash file and HTTP 200 for .asc/.module); PGP key identity UNVERIFIED |
| A6 | POM: license "AGPLv3"; depends on `libsignal-client 0.106.1` (compile), `kotlin-stdlib 2.2.20` (compile), `kotlinx-coroutines-android 1.10.2` (runtime). | VERIFIED: the .pom file |
| A7 | AAR manifest `minSdkVersion 23`; `aar-metadata.properties`: `minCompileSdk=34`, `coreLibraryDesugaringEnabled=true` (our app must enable core library desugaring). Upstream build.gradle at the tag: compileSdk 34, NDK 28.0.13004108, Java 21 source/target. | VERIFIED: AAR entries read with HTTP range requests (no full download); https://raw.githubusercontent.com/signalapp/libsignal/v0.106.1/java/android/build.gradle |
| A8 | ABIs: arm64-v8a, armeabi-v7a, x86, x86_64. Each ABI has `libsignal_jni.so` AND `libsignal_jni_testing.so`. | VERIFIED: AAR file list |
| A9 | Size: the AAR is 215,458,885 bytes. Uncompressed `libsignal_jni.so` is ~124 MB for arm64-v8a (24.7 MB compressed); `libsignal_jni_testing.so` ~151 MB. These look like unstripped binaries; the size inside a final per-ABI APK after symbol stripping and excluding the testing library is UNKNOWN and must be measured (task A2). The `libsignal-client` jar (161 MB) also carries desktop natives (`signal_jni_amd64.dll`, `libsignal_jni_amd64.so`, two `.dylib`) that the README says to exclude with `packaging { resources { excludes += setOf("libsignal_jni*.dylib", "signal_jni*.dll") } }`. | VERIFIED (sizes from zip directory); final APK size UNVERIFIED |
| A10 | 16 KB pages: ELF PT_LOAD alignment of `libsignal_jni.so` is 0x4000 (16 KB) for arm64-v8a and x86_64; 0x1000 for the 32-bit ABIs (Play's rule covers 64-bit devices). | VERIFIED: ELF program headers read from the AAR (script in the planner's scratchpad, not in the repo) |
| A11 | Post-quantum APIs present in the Java API of 0.106.1: `org.signal.libsignal.protocol.kem.KEMKeyPair / KEMPublicKey / KEMSecretKey / KEMKeyType`, `state.KyberPreKeyRecord`, `state.KyberPreKeyStore`, `PreKeyBundle` (Kotlin) whose public constructor takes `kyberPreKeyId, kyberPreKeyPublic: KEMPublicKey, kyberPreKeySignature`; `SessionBuilder.process(PreKeyBundle)`; `SessionCipher`; `metadata.SealedSessionCipher`; `crypto.Aes256GcmSiv`; `kdf.HKDF`; `fingerprint.NumericFingerprintGenerator`; `groups.GroupSessionBuilder` (sender keys). The ML-KEM variant is the same as in Node (ML-KEM-1024, 1569-byte serialized key incl. type byte; measured in Phase 0 via Node). | VERIFIED: class list of `libsignal-client-0.106.1.jar`; source `java/shared/java/org/signal/libsignal/protocol/state/PreKeyBundle.kt` at tag v0.106.1. That the Java KEM type defaults to ML-KEM-1024 exactly like Node: UNVERIFIED (check by key length in task A5) |
| A12 | The `libsignal-client` jar contains a Windows x64 native (`signal_jni_amd64.dll`), so the Kotlin protocol code can be unit-tested on the owner's Windows PC on the plain JVM (JBR 21) without an emulator. | VERIFIED (file present); that it loads on this PC: UNVERIFIED |
| A13 | "Use outside of Signal is unsupported ... All APIs and implementations are subject to change without notice." Contributions need the Signal CLA. | VERIFIED: README |

Consequence: the Android app depends on Signal's own Maven repository, not on Maven Central. Supply-chain control:
Gradle dependency verification (`gradle/verification-metadata.xml` with SHA-256 for every artifact, committed),
a repository content filter so only `org.signal` comes from Signal's repository, and an ALERTS check that watches
Signal's `maven-metadata.xml` and GitHub releases/advisories (section B.13).

### A.2 ML-DSA-65 on the JVM/Android and interop with the TypeScript layer

| # | Fact | Status and source |
|---|------|-------------------|
| B1 | Bouncy Castle `org.bouncycastle:bcprov-jdk18on` latest on Maven Central: **1.86** (release notes date 2026-09-11; notes also name 1.86.1/1.86.2 but Maven Central lists only 1.86). Jar 7,224,011 bytes (R8 will shrink it; final size UNVERIFIED). | VERIFIED: Maven metadata; https://raw.githubusercontent.com/bcgit/bc-java/main/docs/releasenotes.md |
| B2 | License: MIT ("Copyright (c) 2000-2026 The Legion of the Bouncy Castle Inc."); the POM calls it "Bouncy Castle Licence". MIT is compatible with AGPL-3.0 (permissive) - confirm with the lawyer. | VERIFIED: https://raw.githubusercontent.com/bcgit/bc-java/main/LICENSE.html; compatibility = legal question |
| B3 | ML-DSA in 1.86 lives in the standardised package `org.bouncycastle.crypto` (`params.MLDSAParameters`, `MLDSAPrivateKeyParameters`, `MLDSAPublicKeyParameters`, `generators.MLDSAKeyPairGenerator`, `signers.MLDSASigner`, `signers.HashMLDSASigner`) and `params.ParametersWithContext` exists for the FIPS 204 context string. The release notes say the deprecated pre-standard copy (`org.bouncycastle.pqc.crypto.mldsa`) was REMOVED in 1.86, and call the remaining one "the standardised implementation ... FIPS 204". | VERIFIED: class list of the 1.86 jar; release notes |
| B4 | BC 1.86 ML-DSA verify returns `false` (no exception) for malformed signatures. The 1.87 (unreleased) notes fix a bug in the external-mu verify path (`verifyMu`) - we must not use mu mode. 1.86 also made ML-DSA private keys `Destroyable` (zeroization through the JCA API). | VERIFIED: release notes |
| B5 | Android itself ships a repackaged, reduced Bouncy Castle under a different package name; using the BC *lightweight API* (`org.bouncycastle.crypto.*`) directly, never the JCA provider name "BC", avoids conflicts. | UNVERIFIED (common knowledge; check in task A4 on a device) |
| B6 | Other JVM options: JDK 24+ has ML-DSA in the SUN provider (not available on Android's runtime); liboqs-java (needs a native build, and liboqs does not recommend production use per our Phase 0 notes); no Android-platform ML-DSA API was found. | JDK 24 fact VERIFIED indirectly (BC release notes mention "the ML-DSA keys of the JDK's SUN provider from Java 24"); the rest UNVERIFIED |
| B7 | Our TS layer uses `@noble/post-quantum` 0.7.1 ML-DSA-65, pure mode (not HashML-DSA), FIPS 204 context strings `chat-v1/bundle` and `chat-v1/identity-rotation`, hedged (randomized) signing, public key 1952 B, signature 3309 B; keygen from a 32-byte seed; noble and OpenSSL 3.5.5 produced the same public key from the same seed and verified each other's signatures (Phase 0 K1/K2), and noble passed 255 NIST ACVP vectors (Phase 1 M1). | VERIFIED by our own tests (docs/PHASE0_RESULTS.md, PHASE1_RESULTS.md) |

Interop plan (what "byte-compatible" means here):
1. Signatures are hedged (random), so two libraries will NOT produce identical signature bytes. Required property:
   every signature made by one side verifies on the other side, with the same context string, and every tampered
   signature is rejected on both sides.
2. Byte-identical requirements: (a) keygen from the same 32-byte seed gives the same 1952-byte public key in noble and
   BC; (b) the signed message bytes (`bundleSignedBytes`, rotation bytes, key-request bytes) are byte-identical;
   (c) the hashes derived from them (`bundleHash`, QR `bh`, `ph`, hybrid safety number) are byte-identical.
3. Optional deterministic check: FIPS 204 deterministic mode (rnd = 32 zero bytes) should give identical signatures in
   both libraries; noble exposes it, BC's way to request it is UNVERIFIED. Run it if available; not a gate.
4. Test vectors: the NIST ACVP ML-DSA files already downloaded into `C:\Chat\spike\vectors` (hash-checked MANIFEST)
   are run against BC too (keyGen, sigGen deterministic cases, sigVer), plus our own cross-runtime vectors (B.1.3).
5. Storage change: persist the ML-DSA private key as its 32-byte seed (FIPS 204 allows re-deriving), not the 4032-byte
   expanded key the TS code holds today. Smaller, portable, and the same seed must give the same key on both sides.

### A.3 Local storage, keys, screen protection

| # | Fact | Status and source |
|---|------|-------------------|
| C1 | SQLCipher for Android: `net.zetetic:sqlcipher-android`, latest **4.20.0** (published 2026-10-27, one day old) and 4.19.1 before it. AAR 4.0 MB, ABIs arm64-v8a/armeabi-v7a/x86/x86_64, `libsqlcipher.so` ~2.1 MB (arm64), minSdk 23. | VERIFIED: Maven metadata, AAR entries |
| C2 | SQLCipher 16 KB: every ABI's `libsqlcipher.so` has PT_LOAD alignment 0x4000 in both 4.19.1 and 4.20.0. | VERIFIED: ELF headers read from the AARs |
| C3 | License: BSD-3-Clause style ("Copyright (c) 2008-2023, ZETETIC LLC ... Redistribution and use in source and binary forms ... permitted"). Which crypto provider is compiled into the community AAR (OpenSSL/BoringSSL/other) and its license: UNVERIFIED. | LICENSE: VERIFIED https://raw.githubusercontent.com/sqlcipher/sqlcipher-android/master/LICENSE ; provider UNVERIFIED |
| C4 | Pin rule: 4.20.0 is less than 2 weeks old. Pin 4.19.1 for Phase A; move to 4.20.x only after it has been out 2+ weeks and its notes were read. | Planner rule |
| C5 | Android Keystore: StrongBox is requested with `KeyGenParameterSpec.Builder.setIsStrongBoxBacked(true)` and throws `StrongBoxUnavailableException` if unsupported (fall back to TEE); user-auth binding via `setUserAuthenticationParameters()`. | VERIFIED: https://developer.android.com/privacy-and-security/keystore |
| C6 | Android Keystore cannot hold libsignal identity keys (Curve25519/XEdDSA) or ML-DSA keys as non-exportable keys usable by libsignal; libsignal needs the private key bytes in process memory. So: identity keys live encrypted at rest under a Keystore-held AES-256-GCM wrapping key, and are in memory only while the app is unlocked. This is the same pattern Signal-Android uses (UNVERIFIED detail). The design note "Keystore non-exportable key" applies to the WRAPPING key, not the identity key; say so honestly. | Keystore algorithm list: UNVERIFIED for X25519/ML-DSA on Android 16/17; the libsignal constraint follows from its API (VERIFIED: keys are passed as objects/bytes) |
| C7 | `FLAG_SECURE`: "tells Android not to allow screenshots or to display the window view on a non-secure display (such as casting)". Android 15 adds `WindowManager.addScreenRecordingCallback` (state `SCREEN_RECORDING_STATE_VISIBLE`) to detect being recorded. Screenshot detection callback (`Activity.ScreenCaptureCallback`, Android 14) exists. | FLAG_SECURE and API 35 callback VERIFIED: https://developer.android.com/security/fraud-prevention/activities , https://developer.android.com/about/versions/15/features ; API 34 callback UNVERIFIED |
| C8 | Honest limit: none of this stops a camera pointed at the screen, a rooted/compromised phone, accessibility-service malware, or the other person retyping the text. | Fact of the platform |

### A.4 Google Play in 2026

| # | Fact | Status and source |
|---|------|-------------------|
| D1 | "Starting August 31 2026: New apps and app updates must target Android 16 (API level 36) or higher" (phone apps). The owner has SDK 36/36.1 installed, so targetSdk 36 / compileSdk 36 is possible now. | VERIFIED: https://developer.android.com/google/play/requirements/target-sdk |
| D2 | 16 KB: "all apps targeting Android 15 (API level 35) and higher must support 16 KB memory page sizes on 64-bit devices on Google Play. Starting February 1, 2027, if your app updates don't support 16 KB memory page sizes, you won't be able to release these updates." AGP 8.5.1+ with uncompressed shared libraries and 16 KB-aligned prebuilts is enough. Our two native dependencies are aligned (A10, C2). | VERIFIED: https://developer.android.com/guide/practices/page-sizes |
| D3 | Personal developer accounts created after 2023-11-13 must run a closed test with at least **12 testers opted in continuously for 14 days** before applying for production access. | VERIFIED: https://support.google.com/googleplay/android-developer/answer/14151465 |
| D4 | Organization accounts require a **D-U-N-S number** (free from Dun & Bradstreet; beware paid middlemen). An organization account is for "commercial, industrial, professional" activity. Whether organization accounts are exempt from the 12-tester rule: the page that states the rule speaks only of personal accounts; treat as UNVERIFIED until seen in the Play Console. | D-U-N-S VERIFIED: https://support.google.com/googleplay/android-developer/answer/13634885 ; exemption UNVERIFIED |
| D5 | Data safety form: required even if no data is collected, with a privacy policy link. "User data that is sent off device, but that is unreadable by you or anyone other than the sender and recipient as a result of end-to-end encryption does not need to be disclosed." Metadata we DO hold (alias, company membership, push token, IP seen by the host) must be disclosed. Private apps (Managed Google Play) do not need the form. | VERIFIED: https://support.google.com/googleplay/android-developer/answer/10787469 |
| D6 | Account deletion: an app that lets users create an account must offer an in-app deletion path AND a web link for deletion requests. | VERIFIED: https://support.google.com/googleplay/android-developer/answer/13327111 |
| D7 | Android developer verification: "September 30, 2026 Protections begin for all users who install apps from participating stores in Brazil, Indonesia, Singapore, and Thailand on certified devices"; "expanded globally ... in 2027". This matters for any APK distributed OUTSIDE Play (white-label / self-hosted customers). | VERIFIED: https://developer.android.com/developer-verification |
| D8 | Play App Signing: Google holds the app signing key for AAB uploads. For a security app this means Google could in principle sign an app update; reproducible builds (B.11) let anyone compare. Whether Play still allows opting out for new apps: UNVERIFIED (believed: no). | UNVERIFIED |
| D9 | Managed Google Play "private apps" (distribution only to a customer's organization) could avoid a public listing for B2B customers. Requirements UNVERIFIED. | UNVERIFIED |

### A.5 US export rules (EAR) - facts only, the lawyer decides

| # | Fact | Status and source |
|---|------|-------------------|
| E1 | 15 CFR 742.15(b): publicly available encryption source code classified 5D002 "is not subject to the EAR", except that for source code that performs "non-standard cryptography" you must email the URL to crypt@bis.doc.gov and enc@nsa.gov. Our code uses standard algorithms (X25519, ML-KEM, ML-DSA, AES, SHA-2) - so the email is probably not required for the published chat code, but the lawyer must confirm, and sending the courtesy notification costs nothing. | VERIFIED text: eCFR API `title-15 part 742 section 742.15`, version 2026-10-01 |
| E2 | 15 CFR 740.17(b)/(e)(3): "mass market" encryption software self-classified as 5D992 may need a self-classification report; the binary app distributed through Play is "executable software", not source code. Whether FCyber must file the annual self-classification report: lawyer/export counsel question. | VERIFIED text: eCFR 740.17 (2026-10-01); applicability UNVERIFIED |

### A.6 Push notifications

| # | Fact | Status and source |
|---|------|-------------------|
| F1 | FCM: "High priority messages on Android are meant for time sensitive, user visible content, and should result in user-facing notifications. If FCM detects a pattern in which messages don't result in user-facing notifications, your messages may be deprioritized". FCM recommends an expedited WorkManager job for processing, and the newer `AndroidConfigV2` with `RemoteNotification` / `BackgroundSync` types. | VERIFIED: https://firebase.google.com/docs/cloud-messaging/android/message-priority |
| F2 | Our design always shows a visible, content-free notification ("New message"), so it fits FCM's rule. | Design |
| F3 | What leaks to Google with FCM: the app package, a device registration token, the time and size of each push. Not the sender, not the content. | Design statement (FCM internals UNVERIFIED beyond this) |
| F4 | LICENSE RISK (new finding): the FCM client depends on proprietary Google Play services libraries. Signal-Android ships FCM, but Signal owns libsignal's copyright; we do not. Whether an AGPL app we distribute may include proprietary Play services libraries is a lawyer question (new question L14). | Fact of dependency: UNVERIFIED in detail; legal question open |
| F5 | Alternatives: (a) own WebSocket kept alive by a foreground service (persistent "connected" notification, battery cost; Android 14 foreground-service type rules apply - exact type for messaging UNVERIFIED); (b) UnifiedPush (users must install a distributor app; UNVERIFIED maturity); (c) no push: fetch only when the app is opened. | UNVERIFIED |

---------------------------------------------------------------------------------------------------

## B. PRODUCTION ARCHITECTURE

### B.0 Components and trust boundaries

```
  [Android app (open, AGPL)]  --WSS-->  [Railway edge TLS proxy]  -->  [chat-server (open, AGPL)]  --> [Postgres (Railway)]
        |  libsignal 0.106.1                                            | relay queues (ciphertext, <= 3 h)
        |  BC ML-DSA-65 layer                                           | directory (public bundles)
        |  SQLCipher (keys, sessions, roster)                           | membership store (admin-SIGNED records)
        |                                                               | sender-certificate service (libsignal)
        +--FCM wake-up (no content) <-- Google <-- push sender ---------+
                                                                        ^
  [FCyber admin console (closed)] --HTTPS, narrow provisioning API------+   (create company, plan/limits, billing status,
        |  login, billing (Stripe), support                                  suspend company; NO message access, NO keys)
  [Node test client (open)] ------ same wire formats, used for conformance and interop tests ----^
```

Trust boundaries (who can do what if malicious):
1. Railway edge / hosting: sees IP addresses, timing, sizes, TLS-decrypted WebSocket frames (TLS ends at the edge -
   UNVERIFIED for Railway, assume yes). Therefore NO bearer secret may travel in frames (change from Phase 1, see B.3).
2. chat-server operator (FCyber): can drop, delay, reorder messages; sees inbox ids, sizes, timing, push tokens,
   membership metadata (aliases, company). Cannot read content (E2E), cannot add members (admin signatures, B.5),
   cannot swap keys without breaking pinned identities/QR checks. CAN issue sender certificates (it holds the server
   certificate key) - but a certificate only lets a sender reach members who accept that identity, and clients check
   identity pins; still a high-value key (B.12).
3. Company admin: approves/removes members, cannot read messages.
4. FCyber admin console: closed, talks to chat-server only through the provisioning API; holds no message data, no
   member keys, no inbox mapping.
5. Google (FCM): sees wake-ups only.

### B.1 Android app

Language Kotlin, UI Jetpack Compose (Apache-2.0), single-activity. Gradle Kotlin DSL, version catalog, every
version exact, `gradle/verification-metadata.xml` committed, Gradle wrapper checksum pinned.

Module layout (repo folder `C:\Chat\android`, part of the same open repository):
| Module | Kind | Contents | Depends on |
|---|---|---|---|
| `:core:wire` | pure Kotlin/JVM | All byte/JSON formats of section B.1.2 (bundle v2 JSON + signed bytes, QR, inner frame, padding, key-request channel framing, relay protocol frames). No crypto calls except SHA-256 via java.security. | kotlin stdlib only (+ kotlinx-serialization or org.json - choose one, pinned) |
| `:core:crypto` | Kotlin/JVM (runs on desktop JVM for tests, Android at runtime) | The ONLY module that imports libsignal and Bouncy Castle. Hybrid layer (sign/verify bundle, rotation, safety number), account/session/sealed-sender wrappers, prekey manager + issue policy (port of `prekeys.ts`), key-request channel (AES-256-GCM-SIV from libsignal). | `:core:wire`, libsignal-client (JVM tests) / libsignal-android (app), bcprov |
| `:core:store` | Android library | SQLCipher database for identity, sessions, prekeys, contacts/roster, pins, settings; Keystore wrapping key; implementations of libsignal store interfaces. No message tables (see B.2). | `:core:crypto`, sqlcipher-android, androidx.sqlite |
| `:core:net` | Kotlin/JVM + Android | WSS client (OkHttp 5.x, Apache-2.0; 5.5.1 is the latest release on Maven Central - VERIFIED metadata), reconnect with backoff, challenge-signature auth, request/ack bookkeeping, push-token registration. | `:core:wire`, `:core:crypto` |
| `:feature:messaging` | Android library | Disappearing engine (port of `disappear.ts`: 30/20 s after open, 3 h unopened, quote dies with its reply, placeholder merging, Delete chat), in-memory message holder with zeroization of byte arrays. | `:core:*` |
| `:feature:onboarding`, `:feature:qr`, `:feature:company`, `:feature:chat`, `:feature:safety`, `:feature:settings` | Android library | Compose screens. QR scan with CameraX (Apache-2.0) + ZXing core 3.5.4 (Apache-2.0, VERIFIED latest on Maven Central). NOT Google ML Kit (proprietary). | as needed |
| `:app` | Android application | Wiring, FLAG_SECURE on every window, `android:allowBackup="false"`, `dataExtractionRules` excluding everything, no `INTERNET` use except chat-server and FCM, ES/EN resources. | all |
| `:conformance` | JVM test-only | Runs the shared vector files (B.1.3) and the Node<->JVM interop harness. | `:core:wire`, `:core:crypto` |

How libsignal is wrapped: exactly like `packages/protocol` on Node: one module (`:core:crypto`) is the only importer;
everything else sees our types (`HybridBundle`, `Account`, `Unsealed`, reason codes). Same reason codes as the TS code
(`identity_mismatch`, `expired`, `rollback`, `bad_signature`, `qr_hash_mismatch`, ...), so tests on both sides compare
codes, not strings. Static check (like `scripts/static-checks.mjs`): fail the build if `org.signal.libsignal` or
`org.bouncycastle` is imported outside `:core:crypto` (and `:core:store` for the store interfaces only).

Android settings: minSdk = owner decision E7 (recommended 31); targetSdk 36; compileSdk 36; Java 21 bytecode
(libsignal is built for Java 21 - A7) with core library desugaring on; AGP version that supports compileSdk 36 and
16 KB defaults (exact version chosen and pinned in task A2, >= 8.5.1); `packaging.jniLibs.useLegacyPackaging = false`;
exclude `libsignal_jni_testing.so` and the desktop natives; ship an App Bundle so each phone gets one ABI.

#### B.1.2 Wire-format specification to extract (file `docs/WIRE_SPEC.md`, task A1)

Extract from the TS code, freeze as version "wire v2", and from then on every change needs a version bump and new
vectors. Sections:
- W1 Primitives: base64url without padding, canonical only (`fromB64u` re-encodes and compares); `u32`/`u64` big-endian;
  `lp(x) = u32(len) || x`; `str(s) = lp(utf8(s))`. UUID format `^[0-9a-f]{8}-...-[0-9a-f]{12}$` lower-case.
- W2 Hybrid bundle signed bytes (hybrid.ts `bundleSignedBytes`): `str("CHAT-HYBRID-BUNDLE-v2") u32 reg u32 dev str uuid lp ik lp pqik u32 pkId lp pk u32 spkId lp spk lp spkSig u32 kpkId lp kpk lp kpkSig u64 iat u64 exp`.
  Signatures: `sigC` = libsignal identity-key signature over M; `sigPQ` = ML-DSA-65 pure, context `chat-v1/bundle`.
  Sizes: ik 33, pqik 1952, sigPQ 3309. `pk` empty <=> `pkId == 0`.
- W3 Verification order and reason codes (verifyHybridBundle): shape -> pinned identity -> window (exp>iat, exp-iat <=
  7 d, iat <= now+5 min, exp > now) -> rollback (`iat < lastIat`) -> both signatures evaluated, then decided.
  Defaults: signed TTL 24 h (static bundle), 1 h (issued one-time bundle), re-sign every 12 h, rotate 7 d, grace 2 d.
- W4 Bundle JSON v2 (bundle.ts): field names `v reg dev uuid ik pqik pk_id pk spk_id spk spk_sig kpk_id kpk kpk_sig iat exp sig_c sig_pq`, max 32 KiB.
- W5 `bundleHash = SHA-256(M || lp(sigC) || lp(sigPQ))`.
- W6 Rotation statement `CHAT-HYBRID-ROTATE-v2` (all four signatures, context `chat-v1/identity-rotation`, 30 d max age).
- W7 Safety numbers: classical = libsignal `Fingerprint(5200, version 2, localId, localIk, remoteId, remoteIk)`
  (the meaning of `id` bytes must be written down from core.ts `safetyNumber`); hybrid = SHA-256 over
  `"CHAT-HYBRID-SAFETY-v1" || sorted(side(local), side(remote))`, `side = lp(id) lp(ik) lp(SHA-256(pqik))`, 6 groups of
  5 digits (`readUIntBE(i*5,5) % 100000`).
- W8 QR `CHAT1:` + base64url(JSON `{v:1, alias, inbox, ik, ph, bh, cs?}`), exact key count 6 or 7, alias rules
  (1-32 chars, no control chars, trimmed), max 1000 chars.
- W9 Key-request channel (keyx.ts): `ctrlKey = SHA-256("CHAT-KEYX-KEY-v1" || cs)`; blob `[0xCC][kind][nonce 12][AES-256-GCM-SIV(ct||tag)]`, AAD = first 2 bytes, max 40 KiB; request JSON v1 (7 keys) signed over `lp("CHAT-KEYREQ-v1") lp(ownerIk) lp(rid) u64 ts lp(uuid) lp(ik) lp(reply)`; answer JSON; 60 s max age, 5 min max future; policy numbers.
- W10 Inner plaintext: `[u32 metaLen][meta JSON][text bytes][quote bytes]`, meta `{v:1, mid, kind: text|wipe, lang: en|es, sent, qmid, tl, ql}`, metaLen 2..1024, text/quote <= 4*4000 bytes, wipe carries no text/quote/qmid; then pad: append 0x80, then 0x00 to a multiple of 160; unpad strips zeros then one 0x80, rejects otherwise.
- W11 Sealed sender: libsignal sealed sender with trust root -> server certificate -> sender certificate (uuid, device 1, identity key, expiry); validity 24 h.
- W12 Relay protocol: current v1 JSON frames (documented as-is for the Node test client) and the production v2 changes (B.3).

Spec issues found while reading the TS code (resolve during the freeze, each with a test):
1. `qmid` is a fresh random id (core.ts, `send`), not the id of the quoted message. Decide: keep (quote is self-contained, which leaks less) or link. Recommended: keep self-contained, document it.
2. `parseBundle` does not reject unknown extra JSON keys, while `parseQr` and `parseKeyRequest` check the exact key count. Decide one rule (recommended: exact key set everywhere) and make both runtimes enforce it.
3. ML-DSA private key persisted as 32-byte seed (A.2 point 5).
4. `lang` only `en|es`: fine for v1, write it down.
5. `ctrlKey` uses plain SHA-256, not HKDF (noted by the Phase 2 builder): acceptable for a random 256-bit secret; freeze as is or move to HKDF in wire v3 - not both.
6. Inbox authentication by a bearer secret in frames: replaced in production (B.3).
7. JSON number handling: `iat`/`exp`/`sent` are millisecond integers that exceed 2^31; Kotlin must parse them as Long and reject non-integers and values above 2^53-1 exactly like `Number.isSafeInteger`.

#### B.1.3 Conformance vectors (both sides must pass, part of every build)

Folder `C:\Chat\conformance\vectors\` (committed, small JSON files, each with a SHA-256 listed in `MANIFEST.txt`):
- `primitives.json` (b64u canonical/non-canonical, lp, u32/u64 edge values),
- `bundle_v2.json`: fixed seeds and fixed libsignal keys (serialized) -> expected signed bytes (hex), expected JSON, expected bundleHash; plus signatures made by TS that Kotlin must verify; negative cases with expected reason codes (every field tampered, wrong sizes, window violations, rollback, pinned mismatch),
- `rotation.json`, `safety_numbers.json` (incl. Signal's published fingerprint vector already used in test H9),
- `qr.json` (valid, each invalid shape -> null; bundle-vs-QR mismatch codes),
- `keyx.json` (fixed cs + fixed nonce -> expected blob; tamper cases; request/answer JSON),
- `inner.json` (encode/decode, padding, every reject case),
- `relay_v2.json` (frames, error codes),
- `mldsa_cross.json` (seed -> public key equality; signatures from noble that BC must verify; context separation).
Generation: `node scripts/gen-vectors.mjs` (TS is the reference that already passed 181 tests). The Kotlin side then
generates `jvm_signed.json` (bundles/rotations/key requests signed by BC + libsignal-java) that the TS side must
verify (`node --test conformance/test/jvm-signed.test.ts`). Both directions run in CI. Randomness (nonces, seeds) is
injected only in test builds through an explicit parameter, never through a global switch in production code.

Interop harness (the real proof that Node and Android talk): a JVM headless client built from `:core:*` and the
existing Node headless client exchange 20 messages both ways, a key request, a wipe, a rotation, through a local
chat-server; later the same against the staging server over WSS.

### B.2 Local storage on the phone

Persisted, encrypted (SQLCipher database, 256-bit random DB key; the DB key is stored only wrapped by an Android
Keystore AES-256-GCM key, StrongBox if available, `setUnlockedDeviceRequired(true)` (UNVERIFIED API name - check),
non-exportable):
- own identity: libsignal identity key pair, ML-DSA seed, registration id, uuid, alias, company id,
- prekeys (EC, ML-KEM one-time pool, signed prekey, last-resort), issue-policy counters,
- libsignal sessions, identity pins (`ik`, `pqik`, `lastIat`), contacts/roster entries, admin key pin,
- settings (20/30 s, language, app-lock settings), push token.
NOT persisted: message text, quotes, message ids of opened messages, drafts (memory only).

The "no guarda" decision versus Android reality (process death and push wake-ups):
- Android kills background processes at any time. If a decrypted, unopened message lives only in memory, it is
  silently LOST when the process dies (the libsignal session has already advanced, so the ciphertext cannot be
  decrypted again even if the server still had it). That is a product-breaking bug, not a security feature.
- Recommended design (owner decision E2): (1) the server keeps ciphertext (max 3 h); (2) a push only shows
  "New message" - the app does NOT decrypt in the background; (3) decryption happens only when the user unlocks the
  app (app PIN/biometric) and it is in the foreground; (4) an unopened decrypted message is written to a separate
  SQLCipher table encrypted with a per-message random key, kept only until it is opened or until 3 h after the server
  first queued it; on open the row is deleted (SQLCipher `secure_delete` on - UNVERIFIED pragma behaviour on flash;
  flash wear-levelling means deletion is best-effort and must be described that way); (5) an opened message exists
  only in memory and dies with the 30 s timer or with the process (dying early is acceptable).
  Honest wording: "Unopened messages are kept encrypted on the phone for at most 3 hours. Opened messages are never
  written to storage."
- Strict alternative (if the owner refuses any at-rest copy): decrypt only in foreground and accept that a message
  decrypted but not yet opened is lost if Android kills the app. Tests must show the loss is reported ("1 message
  could not be shown") rather than silent.

### B.3 chat-server in production

Language: TypeScript on Node (same runtime as `packages/protocol`). Reason: the server needs libsignal for the
sender-certificate service (ServerCertificate/SenderCertificate) and must validate the same formats; the Node
libsignal prebuild for linux-x64 is already pinned by hash (docs/PINS.md). The Python relay stays as the reference
implementation for the existing tests until the new server passes the same relay test-suite (ported).
Whether the server "modifies" libsignal (AGPL section 13) is a lawyer question; we publish the server anyway (decision 5).

Responsibilities: relay queues, public bundle directory, key-request routing (unchanged: opaque blobs), membership
store with admin-signed records, sender-certificate issuance only to active members, push sender, provisioning API
for the closed console.

Protocol v2 changes (from the Phase 1 relay):
1. Inbox auth by signature instead of a bearer secret: the inbox id is `SHA-256(inbox public key)`; on connect the
   server sends a 32-byte random challenge; the client signs `"CHAT-INBOX-AUTH-v1" || serverName || challenge` with
   the inbox key (libsignal Curve25519 signature). Nothing replayable crosses the TLS-terminating edge.
2. Membership gate: `send` is accepted only from a connection holding a valid sender certificate for an active
   member of the recipient's company (the certificate is checked by the server WITHOUT unsealing; unsealing is
   impossible for it). Exact mechanism to design in Phase B (option: an unlinkable "delivery token" per company epoch,
   so the server does not learn which member sent what; UNVERIFIED feasibility without zero-knowledge credentials -
   Opus decides in Phase B).
3. Persistence for undelivered ciphertext: Postgres table `queue(inbox_id, mid, body, queued_at)` with a hard delete at
   ack and a sweeper every 60 s deleting anything older than 3 h, plus a `DELETE ... WHERE queued_at < now()-3h` in the
   read path so an expired row is never delivered even if the sweeper lagged. Ciphertext only. No backups of this
   table (Railway backup settings must be checked and turned off for it - UNVERIFIED how; if not possible, use a
   separate database without backups).
4. Limits kept from Phase 1 (frame 64 KiB, body 48 KiB, queue 500 per inbox, token bucket) plus per-company caps
   (members <= plan limit, ~50), per-inbox send budget, connection caps, and a global kill switch per company.
5. TLS/WSS only (`wss://`); HSTS on the HTTPS host; the app refuses `ws://`. Certificate pinning against the edge
   certificate is NOT used (it rotates); integrity comes from end-to-end signatures (bundles, admin records). Optional
   later: pin the chat-server's own signing key for signed server responses.
6. Logging policy "no content, no IP": the process writes no request logs, never reads the peer address, never prints
   ids. Only aggregate counters (messages queued/delivered/expired per minute, error-code counts) with no ids. Test
   (port of `test_no_logs.py`): stdout/stderr empty during a full scenario; static grep for address/log calls.
   Railway itself: whether its edge or "HTTP logs" record client IPs is UNVERIFIED - check in Phase A deploy and
   disclose the result in the privacy policy (honest: "our hosting provider can see IP addresses").
7. Scaling: one instance is enough for many companies of ~50 people (Phase 1 relay limit was 1000 inboxes on a
   laptop). Horizontal scaling needs a shared fan-out channel (Postgres LISTEN/NOTIFY or Redis pub/sub) because a
   listener's WebSocket lives on one instance; design it, build it only when needed. Railway Hobby plan limits on
   instances/memory: UNVERIFIED.
8. Backups: none for queues; the membership store (aliases, admin-signed records, company plan) needs a backup or
   companies lose their rosters - this is metadata FCyber holds and must list in the privacy policy. Owner decision
   inside E6.
9. Abuse: per-company kill switch, admin can remove a member immediately (server stops delivery and certificates),
   report-abuse flow = the receiver can forward a decrypted message to its company admin inside the app (never to
   FCyber).

### B.4 Push notifications

Default (if lawyer L14 allows FCM): data-only, high priority, payload = nothing but a constant type field; collapse
key per device so bursts merge; the app posts a local notification "New message" (ES/EN by app language), no sender,
no count beyond "new". The server stores `(inbox_id -> FCM token)`; that link is metadata and must be listed.
Optional privacy mode per company: random delay 0-60 s and coalescing.
Second backend (always built, needed anyway for phones without Google services and if L14 says no): WebSocket kept
by a foreground service while the user enables "stay connected", or fetch-on-open only.
Build flavours: `play` (FCM) and `nogms` (no Google code at all). The open-source build must compile without FCM.

### B.5 Company / admin model

- Company code: random, 10+ characters from a no-confusion alphabet, created by FCyber in the closed console when a
  customer pays; it maps to `company_id` and plan limits (members <= 50 by default).
- First admin: the customer's admin installs the app, enters the code, creates an alias; the console shows a one-time
  "admin claim" code that FCyber gives to the customer out of band; the app generates a hybrid **company admin key**
  (libsignal identity-style key + ML-DSA-65) on the admin's phone. The admin key hash is part of the company QR.
- Joining: a member enters company code + alias -> the request reaches the admin's app -> the admin checks the person
  (in person / QR / safety number) -> the admin's phone signs a **membership record** `{company_id, uuid, alias, ik,
  SHA-256(pqik), epoch, iat}` with both admin keys -> server stores and distributes it. Clients accept a contact only
  with a valid admin-signed record and a pinned admin key. The server cannot invent members.
- Everyone gets a notice when someone joins (decision 1): a roster update is a signed record, clients display
  "X joined" in the general chat.
- Removal / device revocation: admin signs a revocation record (uuid, epoch+1). Server stops certificates and
  delivery at once; clients drop the member's sessions, remove them from groups, show "X was removed".
- Lost phone (decision 4): admin revokes old device, approves the new identity; contacts see "safety number changed
  for X - verify in person" with a full-screen interstitial before the next send; old messages are not recoverable.
- Admin cannot read messages (they are E2E between members). The admin is NOT automatically a recipient.
- Admin key loss: the company must re-verify everyone with a new admin key (FCyber can reset the company through the
  console, which every member sees as an admin-key change). Admin-key backup is NOT offered in v1.
- Where approvals happen: in the Android app on the admin's phone (recommended, owner decision E5), never in the web
  console, because the console is closed and server-side and must not hold signing keys.
- Starting a direct chat: from the admin-signed roster (no QR needed), with QR / safety number as an optional
  "verified" badge (owner decision E4). The Phase 2 QR + `cs` key-request path stays for verification.

### B.6 Admin web console (closed, separate repository and deployment)

Separate private repo (NOT in C:\Chat), separate Railway service, separate database. It owns: FCyber staff login,
customer accounts, billing (Stripe), plan limits, company codes, suspend/delete company, support notes.
API boundary (the only link, HTTPS + mutual auth with a service token stored in both services' environment):
- `POST /prov/companies` {plan, member_limit} -> {company_id, company_code, admin_claim_code}
- `PATCH /prov/companies/{id}` {member_limit | status: active|suspended|deleted}
- `GET /prov/companies/{id}/usage` -> {member_count, last_activity_day} (counts only, no aliases)
- `POST /prov/companies/{id}/admin-reset` -> new admin claim code (all members are told)
Nothing else: no aliases, no inbox ids, no message counts per member, no keys. JSON documented in the open repo
(`docs/PROVISIONING_API.md`) so the separation is visible. This mirrors the lawyer brief ("separate programs talking
to the chat only over a network API"); whether that is legally enough is lawyer question 1.

### B.7 Groups and the general chat

Decision (planner, technical): v1 groups and the company general chat use **client-side fan-out over the existing
1:1 libsignal sessions** (each group message is encrypted separately to every member, sealed sender, the inner frame
carries `group_id` and `group_epoch`).
| Option | Pros | Cons |
|---|---|---|
| Fan-out over 1:1 (chosen for v1) | Same libsignal primitives and PQXDH confidentiality as 1:1; removal is immediate (stop sending); no new crypto; works up to ~50 | N encryptions and N uploads per message (50 x ~0.6 KB = ~30 KB, fine); server sees N blobs at once (reveals group size) |
| libsignal sender keys (`GroupSessionBuilder`) | 1 encryption per message | Sender-key messages are signed with classical keys only; removal needs re-keying; more state |
| MLS (OpenMLS, MIT) | Scales to large groups, formal design | Rust only (no official Android/Kotlin binding; owner refused a Rust toolchain so far); new library, new review scope; PQ ciphersuite availability UNVERIFIED |
Data model designed now (so MLS can replace fan-out later without a data migration): `Group{group_id 16B, name,
created_by, admin_uuid, epoch, members[] (uuid, joined_epoch), signed_by_group_admin}`; inner frame v3 field `g:
{id, epoch}`; a message whose epoch or sender is not in the current signed member list is dropped. The general chat is
the group whose membership equals the company roster. Disappearing rules apply per recipient as in 1:1.

### B.8 Multi-device, recovery, screenshots

- One device per person (decision 4). A second device = a new identity approved by the admin; the old one is revoked.
- Account recovery: none. No cloud backup, no PIN-based key recovery. Lost phone = new identity, history gone.
- Screenshots/recording: FLAG_SECURE on every window incl. dialogs; recent-apps thumbnail hidden by it; Android 15
  recording callback hides content while recording; notification content always generic; clipboard copy disabled for
  message text; secure keyboard flag (`IME_FLAG_NO_PERSONALIZED_LEARNING`) on the input field. Honest limit (C8).
- App lock: own PIN/biometric at each open (Keystore key with user-auth binding), wipe after N failed attempts
  (default 10, admin may set 5-15), panic button (wipe keys + DB at once). Details in Phase D.

### B.9 Reproducible builds

Goal: anyone can rebuild the published app from the tagged source and compare. Plan: a Dockerfile that pins the
build image by digest, JDK (JBR/Temurin 21 exact), Android SDK/NDK/build-tools versions, Gradle wrapper with
checksum; `gradle/verification-metadata.xml`; no timestamps in the build; a script that converts the Play-delivered
APK splits (or our own AAB via bundletool) and compares them to a local build ignoring signature files. Signal-Android
publishes a similar procedure (UNVERIFIED details). Play App Signing re-signs (D8), so the comparison must exclude
signatures. Acceptance: two clean builds on two machines produce identical unsigned APK contents.

### B.10 ALERTS / advisory monitoring in CI (continuous task requested by the owner on Oct 27)

Repository: private GitHub repo first (needs owner permission), public at launch (AGPL obligation). CI = GitHub
Actions (UNVERIFIED cost on a private repo; minutes on the free plan are limited).
Checks on every build and on a daily schedule:
1. npm: existing `scripts/advisory-check.mjs` (npm audit) + `check-pins.mjs`.
2. Gradle: OSV-Scanner over the Gradle lockfile (Apache-2.0; version UNVERIFIED) or the GitHub dependency graph +
   Dependabot alerts; fail on any advisory for pinned libsignal, BC, SQLCipher, OkHttp, AndroidX.
3. libsignal watcher: fetch Signal's `maven-metadata.xml` and GitHub `releases` + `security-advisories` endpoints;
   any new release -> informational alert; any advisory -> red alert. (The advisories endpoint returned an empty
   list on 2026-10-29 - VERIFIED.)
4. Python (while the reference relay exists): `pip-audit` (UNVERIFIED install).
5. Alert delivery: today `ALERTS.txt` + red banner (owner G3). Next: SMS through the owner's existing Twilio setup,
   in a separate small service of this repo (never touching femscanner). Simulated-advisory test (M9) extended to the
   Gradle and libsignal-watcher paths.
Update policy: a new libsignal release is taken only after (a) reading its release notes, (b) all conformance and
interop tests pass on both runtimes, (c) Node and Android move together (same version), (d) new hashes recorded in
PINS.md. Security advisories: patch within 7 days or block new sends server-side if the flaw is exploitable remotely.

### B.11 Secrets handling

- App: contains no secrets (only the sealed-sender trust-root PUBLIC key and the server name).
- Trust root private key: generated offline, kept offline (two encrypted USB copies in two places), used only to
  sign server certificates valid <= 90 days. The server-certificate private key lives in Railway environment
  variables (encrypted at rest by Railway: UNVERIFIED).
- Provisioning API service token, FCM service-account key, Stripe keys (console only), Postgres URL: Railway variables
  per service; never in git; secret-scan pre-commit hook (exists) extended to Kotlin/Gradle files.
- Play upload key: generated locally, backed up offline; the app signing key is held by Play App Signing (D8).
- Rotation runbook for each secret, tested once before launch.

### B.12 Observability that leaks nothing

Server: aggregate counters only (no ids, no IPs, no per-inbox numbers), exported to a private dashboard; health
endpoint; error codes. App: no analytics SDK, no crash SDK at launch; a user-triggered "export diagnostics" that
contains only versions and error codes, which the user can read before sending. A static test fails if an analytics
or crash-reporting dependency appears in the Gradle graph.

---------------------------------------------------------------------------------------------------

## C. PHASED ROADMAP TO A REAL LAUNCH

Who builds: Opus designs each phase (spec + acceptance tests) and reviews every security-critical change (crypto
wrapper, storage keys, membership signatures, server auth); Sonnet builds the mechanical parts (Gradle, ports with
vectors, UI, tests, docs). "Days" = agent working days, honest ranges, not calendar time. Each phase ends only when
its automated suite is green on a clean checkout, plus its manual checklist.

| Phase | Deliverables | Acceptance tests (all must pass) | Builder | Agent days | Owner must decide/provide |
|---|---|---|---|---|---|
| S. Spec freeze | `docs/WIRE_SPEC.md` (W1-W12), conformance vectors + generator, the 7 spec issues resolved | TS suite still 181+ green; TS passes its own vectors; forbidden-word test green | Opus spec, Sonnet extraction | 2-3 | Nothing (decisions E4/E5 inform it) |
| A. Android vertical slice (production-grade) | Android project + `:core:*` modules; JVM conformance; chat-server v1 (TS) with protocol v2 auth, Postgres queue, 3 h expiry, limits, no-logs; staging deploy on Railway over WSS; slice UI: onboarding (alias), my QR, scan QR, chat list, conversation, open-to-read, 30 s vanish, Delete chat, ES/EN, FLAG_SECURE | Section F tests; Node<->JVM interop; Android<->Node and Android<->Android through staging WSS; no-logs and opaque-state tests on the new server; 16 KB check; APK size measured | Opus reviews A3-A5, A8; Sonnet builds | 18-24 | Approvals: download Gradle/Maven deps (incl. Signal's Maven repo), an emulator system image OR a real Android phone with USB debugging, Railway staging service + Postgres, GitHub private repo; decisions E1-E3, E6, E7 |
| B. Company, admin, membership | company codes, admin claim, admin key, signed membership/revocation records, join requests, roster, "X joined"/"X removed" notices, safety-number change UX, certificate service gated by membership, provisioning API (server side) | server cannot add a member (forged record rejected on all clients); company isolation (company A cannot reach B); removed member cannot send or receive within 1 s; admin cannot decrypt; 50-member limit; join notice reaches all | Opus design + review, Sonnet build | 12-16 | E4, E5; text of in-app notices ES/EN |
| C. Groups + general chat | fan-out groups, group admin, epochs, general chat = roster | non-member/old-epoch messages dropped; removal stops delivery to the removed person; 50-member send under N seconds on a mid-range phone (number set by Opus) | Sonnet (Opus review) | 7-10 | none |
| D. Phone hardening | app lock PIN/biometric, wipe after N fails, panic wipe, unopened-at-rest store (E2), no backups, generic notifications, push (`play`/`nogms`), screen-recording handling, optional root/integrity warning | wipe leaves no DB/key files; backup extraction (`adb backup`/device transfer) yields nothing; FLAG_SECURE on every screen (instrumented); process-death test for unopened messages; notification contains no alias/text | Opus design, Sonnet build | 10-14 | E2, E3, lawyer L14 (FCM) |
| E. Closed admin console | separate private repo: staff login, Stripe billing, plan limits, company lifecycle, calls the provisioning API | console cannot read aliases/messages (API test); service token rotation; Stripe test mode end to end | Sonnet (Opus API review) | 8-12 | Stripe account for this product, pricing (see precios-mercado memory), domain fcyberchat.com |
| F. Release engineering | CI (GitHub Actions), ALERTS for Gradle/libsignal + SMS, reproducible build Docker + compare script, Play listing, Data safety, privacy policy/terms pages, account deletion web page, signing keys | simulated advisory -> SMS arrives; two clean builds identical; Play pre-launch report clean; internal test track install works | Sonnet (Opus review of release docs) | 6-9 | Play Console account (E1), D-U-N-S if organization, privacy policy approval by lawyer, support e-mail |
| G. Internal security pass | fuzzing of all parsers (Kotlin + TS, Jazzer/fast-check - versions UNVERIFIED), static analysis (Android Lint security checks, detekt, Semgrep), the owner's own scanner against staging (with written self-authorization), internal red-team week, second-model review of crypto glue | 0 open high findings; fuzzers run N hours without crash; every finding has a regression test | Opus | 5-8 | Permission to scan our own staging server |
| Beta (between C and D, can overlap) | 3-6 friends, free, private build (internal testing track or APK) | real-use feedback only, not a security proof | - | 1-2 support | Choose testers; tell them "not reviewed, nothing truly secret" |
| H. External gates | lawyer answers, penetration test, independent crypto review, fixes, Play closed test 14 days (if personal account) | Section D gates all closed | Opus coordinates fixes | 5-15 fixes | Budgets and contracts (section D) |

Total agent work: about 75-110 days before the external gates, plus calendar waiting for lawyer, auditors and Play.

---------------------------------------------------------------------------------------------------

## D. LAUNCH GATES (none can be skipped to call it launch-ready)

| Gate | What "closed" means | Evidence file |
|---|---|---|
| G-L Lawyer | Written answers to brief questions 1-13 plus new questions L14 (FCM/Play services libraries inside an AGPL app we do not own), L15 (Bouncy Castle MIT + SQLCipher BSD + AndroidX Apache inside AGPL distribution), L16 (publishing duty for the server and the provisioning API boundary), L17 (records-retention wording for customers vs 30 s deletion), L18 (trademark: knockout search for "FCyber Chat" beyond the owner's own Play Store and USPTO word searches, which found nothing; filing class 9/38/42; domain fcyberchat.com) | `docs/legal/LAWYER_ANSWERS.md` (summary, no privileged text if the lawyer objects) |
| G-A Independent crypto review | A recognised firm reviews: our hybrid ML-DSA layer and its binding to libsignal, the key-request channel, prekey policy, membership/admin signatures, wire formats, Android key storage, disappearing logic, server auth. Owner's budget reference $15k-$50k; real quotes for this scope may be higher (UNVERIFIED). All high/critical findings fixed and re-checked; report published (or summary, if the firm allows). | report PDF + fix log |
| G-P Penetration test | Server, provisioning API, admin console, Android app (dynamic + static), by a party other than us. The owner's scanner is a pre-check, not this gate. | report + fix log |
| G-PS Play Store | target 36, 16 KB, Data safety form matching B.3/B.4 metadata, privacy policy URL, account deletion (in-app + web), content rating, closed test (12 testers x 14 days if personal account), pre-launch report clean | Play Console screenshots in `docs/release/` |
| G-EX Export (EAR) | Lawyer/export counsel says what is needed (742.15 notification for published source?, 740.17 self-classification report for the app?), and it is done | copy of e-mails / report |
| G-PP Privacy policy and terms | Plain description of what we hold (aliases, memberships, push tokens, IPs seen by the host), retention, law-enforcement policy, no content access, deletion; B2B terms incl. customer's retention duties and acceptable use | published pages on fcyberchat.com |
| G-I Insurance | Cyber liability + tech E&O covering this product (owner's existing plan notes mention E&O + cyber) | policy summary |
| G-IR Incident response | Written runbook: who is called, how to rotate each secret, how to push a forced update, how to suspend sending, how customers are told, 72 h notice target; one tabletop exercise done | `docs/INCIDENT_RESPONSE.md` |
| G-OSS Source publication | Public repo with the exact tag of every release, LICENSE (AGPL-3.0), third-party notices (libsignal acknowledgments file is inside the AAR - VERIFIED), build instructions, reproducible-build script | public repo URL |

What we may and may not say at each stage:
| Stage | Allowed | Not allowed |
|---|---|---|
| Now (test client) | "Prototype test client. Not for real secrets." | any security promise |
| Private beta | "Private beta. Not independently reviewed. Do not use it for confidential information." | "secure", "private", "post-quantum secure" as a promise |
| Before the independent review, even if everything else is ready | "Uses libsignal (Signal's open-source protocol library) with ML-KEM-1024 hybrid key exchange; identity bundles also carry ML-DSA-65 signatures from our own layer, pending independent review." | that it was reviewed; any word of the F-list |
| After G-A and G-P closed | "Independent cryptographic review by <firm>, <date>, scope: <link>." (exact scope, no more) | the F-list; "quantum-proof"; "zero metadata"; "anonymous" (IPs are visible to the host); "HIPAA compliant" (unless the lawyer and a BAA say so); using Signal's name or logo beyond the factual "uses libsignal" sentence the lawyer approves |
| Always | "Messages are deleted from the app shortly after they are read"; "unopened messages expire after 3 hours" | "messages can never be copied" (screenshots by camera, other people) |

---------------------------------------------------------------------------------------------------

## E. RIESGOS Y DECISIONES PARA EL DUEÑO — CERRADAS el 7 nov 2026

Las 8 quedaron contestadas. Se deja la pregunta original de referencia y, debajo, la **decisión final**.

1. **Tipo de cuenta de Google Play.**
   (pregunta original: personal vs organización)
   **DECIDIDO: ninguna cuenta de Google Play. No se publica ahí por ahora** (ver punto 3) — se reparte por
   link/QR, de boca en boca, no listado públicamente. Más privacidad.

2. **Mensajes sin abrir cuando Android cierra la app.**
   **DECIDIDO: máximo 1 HORA** (no 3 h). Igual se borran del almacenamiento al abrirlos y viven solo en memoria los
   30 s.

3. **Notificaciones (push).**
   **DECIDIDO: SOLO la versión SIN Google (sin FCM).** No se construye la versión con Google por ahora. Usa
   conexión propia (gasta un poco más de batería, aviso fijo "conectado"). Sin duda legal por mezclar código de
   Google, porque no se usa.

4. **Cómo empieza un chat entre compañeros.**
   **DECIDIDO — diseño distinto al original (ya no hay lista de admin curada):**
   (a) cada persona tiene su propio QR; el otro lo escanea y quedan asociados para chatear, con opción de
   "desvincular"; (b) el link de invitación sirve para compartir la app — quien lo recibe debe **registrarse y
   pagar** antes de poder usarla; (c) una vez registrado, esa persona también puede compartir su propio link/QR con
   cualquiera, y quien lo escanee queda agregado al chat de ESA persona (cadena de invitaciones, no una lista única
   de empresa).

5. **Dónde aprueba el admin a los miembros.**
   **DECIDIDO: ya no hace falta aprobación de admin por contacto** (consecuencia directa del punto 4 — cada quien
   agrega a quien escanea su QR). Lo único que sigue necesitando control es el **cobro** al registrarse con el link
   (ver pregunta de pago más abajo).

6. **Servidor en Railway y qué datos guarda.**
   **DECIDIDO: sí, Railway** (mismo proveedor que el escáner y el relé del juego). El resto de la nota (IPs
   visibles para Railway, mensajes cifrados máx. 1 h ahora en vez de 3h) sigue igual.

7. **Versión mínima de Android.**
   **DECIDIDO: Android 12 (minSdk 31).** Y además: **se construye apuntando a API 36** (targetSdk/compileSdk) aunque
   no sea obligatorio sin Google Play — así, si más adelante se decide publicar en Play, no hay que rehacer nada.

8. **Permisos y presupuesto.**
   **DECIDIDO: sí a 1 (librerías Gradle/Signal), 3 (repo privado GitHub), 4 (staging + Postgres en Railway).**
   2 (teléfono/emulador de prueba): pendiente de cuál usar cuando toque construir. 5 (SMS vía Twilio): queda para
   la fase F, sin cambios. **6 (presupuesto de abogado/pentest/revisión criptográfica): pospuesto — el dueño pidió
   sacarlo de la lista por ahora**, no se gestiona todavía.

**Pago (pregunta nueva, no estaba en la lista original):** cuando alguien se registra con el link de invitación y
paga para poder usar la app — ¿a qué cuenta de Stripe entra ese cobro? Recomendado y pendiente de confirmación
final: la MISMA cuenta de Stripe que ya usa el escáner (FCyberSecurity LLC), no una cuenta personal nueva — encaja
con la meta ya existente de centralizar todos los cobros en la LLC.

---------------------------------------------------------------------------------------------------

## F. FIRST 10 BUILD TASKS - Android Phase A (ready for Sonnet builders)

General rules for every task: RULES_BUILDER.md applies (no secrets, no logging of keys/text, commit by explicit path,
exact versions, every task ships with its tests, nothing pushed or deployed without the owner's written approval).
Kotlin code: no `println`/`Log.*` of variables named key/secret/plaintext/text (static check like the TS one).
Each task lists its test plan; a task is done only when its tests and all earlier tests are green.

**A1. Wire spec + conformance vectors (TS side).** (Sonnet, Opus reviews the spec; 2 days)
- Write `docs/WIRE_SPEC.md` (sections W1-W12 of B.1.2) from the TS code, resolve the 7 spec issues with the defaults
  recommended there (exact key sets everywhere: add the key-count check to `parseBundle` with a test).
- `scripts/gen-vectors.mjs` writes `conformance/vectors/*.json` + `MANIFEST.txt` (SHA-256 per file); randomness
  injected via parameters only in the generator.
- Tests: `conformance/test/ts-vectors.test.ts` - TS re-reads every vector and gets exactly the expected bytes/codes;
  regenerating twice gives identical files (determinism); the forbidden-word test and the full `npm test` stay green.

**A2. Android project skeleton and supply-chain controls.** (Sonnet; 2 days; needs owner approval 8.1)
- `C:\Chat\android`: Gradle KTS, version catalog with exact versions (libsignal-android/client 0.106.1 from Signal's
  Maven repo with a `content { includeGroup("org.signal") }` filter; bcprov-jdk18on 1.86; sqlcipher-android 4.19.1;
  OkHttp 5.5.1; ZXing core 3.5.4; Compose BOM/AGP/Kotlin chosen and recorded in PINS.md with license and reason).
- `gradle/verification-metadata.xml` (SHA-256 for every artifact; the libsignal AAR hash must equal
  `865b2cfb...89d204`); Gradle wrapper with `distributionSha256Sum`; modules from B.1 (empty but compiling).
- Packaging: exclude `libsignal_jni_testing.so`, desktop natives; App Bundle; targetSdk 36; minSdk per E7.
- Gradle task `checkElfAlignment`: fails if any 64-bit `.so` in the built APK has PT_LOAD alignment < 0x4000.
- Tests: `./gradlew build` offline after first sync; changing one hash in verification metadata fails the build;
  `checkElfAlignment` passes and fails on a fixture .so with 4 KB alignment; record per-ABI APK size in PINS.md.

**A3. `:core:wire` in Kotlin.** (Sonnet; 2 days)
- Implement W1, W2 (signed bytes), W4, W5, W8, W9 framing, W10, W12 v1 frames, strict parsers returning null/reason
  codes exactly like TS. Long handling per spec issue 7.
- Tests (JUnit 5 on the JVM): every vector in `conformance/vectors` (positive bytes equal, negative -> null/code);
  property tests: encode->decode round trip for 10k random inputs; padding edge cases (lengths 0, 159, 160, 161).

**A4. Hybrid layer in Kotlin (`:core:crypto`, part 1).** (Sonnet builds, Opus reviews; 2-3 days)
- ML-DSA-65 via BC lightweight API (`MLDSAKeyPairGenerator` from seed, `MLDSASigner` + `ParametersWithContext`,
  contexts `chat-v1/bundle`, `chat-v1/identity-rotation`); libsignal-java identity sign/verify; `signHybridBundle`,
  `verifyHybridBundle` (same order, both signatures evaluated before deciding), rotation, hybrid safety number.
- Tests: NIST ACVP ML-DSA-65 keyGen/sigVer (and deterministic sigGen if BC supports it) from `spike/vectors`;
  seed->public key equals noble's (vectors); TS-signed bundles/rotations verify; every flipped byte of either
  signature rejected; swap-key and downgrade cases (port H1-H9, F1-F7); Kotlin writes `jvm_signed.json` and
  `node --test conformance/test/jvm-signed.test.ts` verifies it in TS.

**A5. Sessions, sealed sender, prekeys, key requests in Kotlin (`:core:crypto`, part 2).** (Sonnet builds, Opus reviews; 3 days)
- libsignal Java wrappers: in-memory stores first (port of `stores.ts` incl. last-resort triple check), `PrekeyManager`
  + `IssuePolicy` (port of `prekeys.ts`), sealed sender with a test trust root, key-request channel (W9).
- Check: the Kyber key from `KEMKeyPair.generate()` serializes to 1569 bytes (ML-KEM-1024), same as Node.
- Tests (JVM on Windows using the dll in libsignal-client): port T1-T9, S1-S4, K1-K18; then the **interop harness**:
  JVM headless client <-> existing Node headless client through the local Python relay: 20 messages both ways,
  session glare, key request with one-time keys, last-resort fallback, wipe, rotation - 0 failures in a 40-round run.

**A6. `:core:store` with SQLCipher and Keystore.** (Sonnet builds, Opus reviews; 2-3 days; needs a device or emulator)
- DB key: 32 random bytes, wrapped by a Keystore AES-256-GCM key (StrongBox if available, fallback TEE, unlocked-device
  requirement); persistent libsignal stores (identity, sessions, prekeys, kyber with used-triple table, signed prekeys)
  and contacts/pins; ML-DSA stored as seed; no message tables at all in this phase.
- Tests (instrumented): data survives process restart; DB file contains none of a planted alias/marker in plaintext
  (byte scan of the file); wrong/missing wrapping key -> clean "reset required" state, never a crash; schema contains
  no table/column for message text (static test over the schema); store unit tests ported from `stores.test.ts`.

**A7. chat-server v1 (TypeScript) with protocol v2.** (Sonnet builds, Opus designs auth and reviews; 3-4 days)
- New package `server/` (Node, TS): WSS endpoint, challenge-signature inbox auth, bundle directory, queue in Postgres
  with 3 h expiry (read-path filter + sweeper), ack deletes, Phase 1 limits, sender-certificate issuance from a test
  trust root (real trust root in Phase B), no logs, never reads peer addresses, `--dump-state` only with CHAT_TEST_MODE.
- Local Postgres for tests: UNVERIFIED how (no install allowed) - options: an in-process Postgres-compatible test DB
  package (version/licence to check) or a storage interface with an in-memory implementation for unit tests plus the
  real Postgres only on staging. Builder asks before installing anything.
- Tests: port of all relay tests (limits, 3 h with fake clock, ack by non-owner refused), auth (replayed challenge
  refused, wrong key refused, no secret in any frame), no-logs subprocess test, opaque-state test (marker/alias/uuid
  absent), Node client works against it with a v2 adapter.

**A8. `:core:net` WSS client.** (Sonnet; 2 days)
- OkHttp WebSocket, `wss://` only, challenge signing with the inbox key, request/ack bookkeeping, reconnect with
  jittered backoff, offline queue for outgoing sealed blobs (in memory only), push-token registration stub.
- Tests: JVM tests against the A7 server started locally: deliver/ack, reconnect after server restart without losing
  queued messages, `ws://` refused, oversize frame -> `too_big`, server error codes mapped to app states.

**A9. Slice UI (Compose).** (Sonnet; 3-4 days)
- Onboarding (alias, language), My QR (shows `CHAT1:` QR, fresh after re-sign), Scan QR (CameraX + ZXing; paste
  fallback), chat list (previews never show text: "New message - tap to open", "Opened", "Expired unread (3 h)"),
  conversation (fixed notice "Messages are deleted shortly after they are read", tap to open, no countdown, 30/20 s
  deletion, placeholder merging, reply quote dying with its reply, "Delete chat" with inline confirmation and the
  remote wipe request), safety number screen, ES/EN with accents, `TEST BUILD - NOT FOR REAL SECRETS` banner until
  the launch gates close, FLAG_SECURE on every window, `allowBackup=false`.
- Port of `disappear.ts` into `:feature:messaging` with an injected clock; plaintext held as ByteArray and zero-filled.
- Tests: JVM unit tests of the disappearing engine (port of the 13 disappear tests + wipe tests); Compose UI tests:
  no countdown text exists, previews never contain message text, i18n key sets identical EN/ES, forbidden words
  absent; instrumented check that every Activity/Dialog window has FLAG_SECURE.

**A10. End-to-end acceptance of the slice over a real server.** (Sonnet runs, Opus signs off; 2 days; needs owner approval 8.4)
- Deploy A7 to a Railway STAGING service with Postgres, TLS (wss). Check and record whether Railway logs client IPs.
- Scenarios (automated where possible, manual checklist `docs/PHASE_A_MANUAL_TESTS.md` otherwise):
  1) Android <-> Android (two devices or device + emulator): QR exchange, safety numbers equal, 3 messages each way,
     open -> gone after 30 s, unopened -> "Expired unread" after 3 h (fake clock build), Delete chat both sides;
  2) Android <-> Node test client (interop over WSS);
  3) server restart in the middle: queued ciphertext still delivered, nothing older than 3 h delivered;
  4) airplane mode on the receiver for 10 min, then back: messages arrive in order;
  5) screenshot attempt -> blocked; recent-apps thumbnail blank;
  6) server-side: opaque-state dump has no marker/alias; process output empty.
- Exit: all scenarios pass twice in a row; results written to `docs/PHASE_A_RESULTS.md` with versions and hashes.
