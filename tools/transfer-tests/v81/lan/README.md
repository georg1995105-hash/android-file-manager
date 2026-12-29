# Narrow signed LAN diagnosis, not release acceptance

From the exact existing `signed-01333` job, after its `artifacts.py` and Android-hosted setup steps, run:

    bash tools/transfer-tests/v81/run-lan-diag.sh

Use the same immutable official baseline and candidate APK inputs and signing checks. No application rebuild, signature change, other hosted profiles, QR enrollment, sharing or data replay. The job must run on ubuntu-24.04 with the canonical phone35/TV30 images and ordinary SDK-installed emulator and ADB identity. No physical device or owner's network is accessed.

Outputs only `files81-evidence/lan-diag.json`; retain this existing evidence directory, never upload `RUNNER_TEMP/files81`. The two official packages are installed fresh, then .33 installed over exactly .32 preserving package UID/firstInstallTime. Both versions use normal UI (legacy nearby dialog vs inline nearby), without pairing or visiting a peer row. Read only the optional native QR endpoint to select a single peer's own TLS receiver port for a plain TCP reachability test; QR contents, secrets, screenshots and generic Android dumps are never emitted. No ADB forwarding. A TCP connection is not proof of product discovery, TLS authorization or transfer.

In a separate test-only package and UID, ordinary NsdManager observes the product's exact _pfmtransfer._tcp service, with a specific physical Network on Android 13+ and the platform legacy default on TV30. The result requires resolution to the other guest's own IPv4, not merely a matching name. The independent single TV fixture advertiser on _files81qa._tcp and phone observer run in fresh fixture processes after product observation, so a failed resolver cannot poison that control. Never acquire a MulticastLock or alter Android multicast filters. Read-only bounded OS dump marker counts are corroboration only, not a claim of successful registration if the exact callback/peer resolution wasn't observed. Legacy callbacks may expose IPv6-first mismatch; don't silently replace it with a fabricated IPv4.

All probes are off-VPN; no binding around VPN, no permission/appop grants, no network/route override. A configured Android lockdown or observed VPN suppresses explicit physical probes. This does not exercise lockdown, actual phones/TV, commercial VPN, camera, transfer integrity or release acceptance. Preserves independent leg failures and both version observations in JSON; exit 2 if exact bilateral candidate discovery is not confirmed, exit 1 for unhandled harness failure. Preserve failed evidence.

No new workflow or deployment is included: the coordinator may add the narrow conditional dispatch option in the existing QA workflow only if needed. No product file changes.