# Exact signed TV9 diagnostic — not release acceptance

This isolated harness does not modify the ordinary Nexus acceptance, Android
build or OTA publisher. It runs only on one pristine API 28 Android TV emulator
(`android-tv`, `x86`, `tv_1080p`). No app source is compiled.

Before any run, integrate the independently reviewed *exact* diagnostic
helpers into this folder (not the normal QA folder): import-safe `visual.py`,
`tv_links_probe.py`, and `extra_routes.py` with `diagnostic_tv=True`. A missing
helper fails preflight. The normal signed candidate verifier at
`tools/nexus-qa/candidate.py` is reused without changes.

Only after explicit release-coordinator approval, use a unique lightweight tag
pointing to the final diagnostic harness commit with this exact format:

`nexus-tvdiag-<app-source-SHA40>-<successful-android-run-id>-<signed-artifact-id>-<APK-SHA256>`

The application source SHA need not equal the harness SHA. The workflow accepts
only an exact successful signed Android workflow from the repository's existing
candidate or production source branch, verifies the artifact ZIP digest, then
re-verifies the vc68 universal APK package, pinned signing identity and bytes.
There is no "latest" lookup, APK rebuilding, promotion, or fallback candidate.

The two probes exercise only saved-link creation/persistence/editing and Back,
real file overflow Rename → Cancel, and real search text/result, using D-pad
and disposable fixture contents. They run sequentially and retain independent
evidence even when a case fails. The output is
`Nexus-TV9-diagnostic-<harnessSHA>`: actual PNGs, UI hierarchies, focused-window
/ IME evidence, exact APK provenance and explicit failed/missing cases. It is
diagnostic evidence, not the normal three-form-factor release gate. Never use a
diagnostic green run as release authorization or physical-TV verification.
