# Walking Guide review • 17 December 2026

[Package status](https://github.com/artkashin/ai-walking-guide/issues/15#issuecomment-7790987487) · [Integrated source](https://github.com/artkashin/ai-walking-guide/tree/78e6971bd6b7069b2b8673989a66e83349ba3299) · [Issue scope](https://github.com/artkashin/ai-walking-guide/issues/15)

The verification tree includes all ten implementation branches and the unchanged #26 head (3448f0f) with #13. It is not a release. The integration includes the autonomous walk requirement in #24. The source branches for #13, #16 and #24 were left unchanged. The controller resolutions are in [9cb9ec1](https://github.com/artkashin/ai-walking-guide/commit/9cb9ec1) and the artwork integration in [977af9d](https://github.com/artkashin/ai-walking-guide/commit/977af9d). Use the combined tree to resolve overlapping changes when reviewing the independent stacks.

## Integrated APK

[Build 49](https://github.com/artkashin/ai-walking-guide/actions/runs/49946217924) at 78e6971 passed lint, assembly and 41 JVM tests with zero failures, errors or skips. [Download the debug APK and SHA256SUMS](https://github.com/artkashin/ai-walking-guide/actions/runs/49946217924/artifacts/17067478315). Both digests were verified after download.

| File | SHA-256 |
| --- | --- |
| Artifact ZIP | `3a4801e393404b34c1b5db89322d647b70a569c6074299494c9d4dbfd2f91913` |
| app-debug.apk | `4fe6502119a0c957b27de4b63e390783df450832b599e4a5f32fad6dbcf2ed5d` |

## Compact-screen checks

Android 15 emulator at 320 × 640. [Before](https://github.com/artkashin/ai-walking-guide/actions/runs/49945862180) uses unchanged #13 application sources with a capture-only test harness. The three primary actions fit without scrolling at default text size. At 150% font scale the first subtitle truncates. The action names remain readable. The large-text fixture renders the component outside the system bars.

| Before #16 | Three actions | 150% text |
| --- | --- | --- |
| ![Old home](walk-checks/walk-before.png) | ![New home](walk-checks/walk-three-actions.png) | ![Large text](walk-checks/walk-large-text.png) |

| Active | Pause | Question |
| --- | --- | --- |
| ![Active](walk-checks/walk-after-active.png) | ![Paused](walk-checks/walk-after-paused.png) | ![Question](walk-checks/walk-after-question.png) |

| Camera fixture without image | Confirmed museum fixture | Five-stop program component |
| --- | --- | --- |
| ![No upload](walk-checks/walk-camera-cancel.png) | ![Museum story](walk-checks/walk-after-museum-handoff.png) | ![Program](walk-checks/walk-program.png) |

### Action counts

The enlarged component test uses one Compose click per action, verifies a single matching callback in order and checks a minimum 48 dp height. The program list test uses one click to select the pinned five-stop version. The standalone photo test records one fake camera launch from a single click with no automatic upload. The free-walk action opens consent in one click. When permissions and voice selection are ready the expected total is two including confirmation. System permission, login and configuration flows were not measured end to end. These counts do not measure physical taps or TalkBack behavior.

## Emulator results

[Integrated API 26 and 35 run](https://github.com/artkashin/ai-walking-guide/actions/runs/49946222999) at 78e6971 passed 34 tests on each API, zero failures or skips. The additional tests cover 150% font scale and database recreation with an interrupted photo parent. The restored player remained stopped and the session kept its version, remaining stops, cursor and paused memory. The API 35 images above come from the linked run and the baseline capture.

[API 26 report and captures](https://github.com/artkashin/ai-walking-guide/actions/runs/49946222999/artifacts/17066543924) · [API 35 report and captures](https://github.com/artkashin/ai-walking-guide/actions/runs/49946222999/artifacts/17066743278)

## Earlier evidence

- [Build 46](https://github.com/artkashin/ai-walking-guide/actions/runs/49945260899) at 1b2707f passed 41 JVM tests, lint and APK assembly. The SHA-256 digest of the downloaded archive matched GitHub. The extracted APK matched SHA256SUMS.
- [API 26 and 35 at 1b2707f](https://github.com/artkashin/ai-walking-guide/actions/runs/49945218906) passed 32 tests on each emulator with no skips. This includes the v3 migration, journal restart, nested museum interruption and cancellation, late player callback, one-tap list selection and Free Mode replay. Free Mode uses synthetic fresh fixes, local stories and a fake playback sink at minutes 2 and 118, a quiet interval and a revisit at minute 90. No inference, location service, real microphone, wake word or real sound was involved in that test.
- The [original #26 run](https://github.com/artkashin/ai-walking-guide/actions/runs/49942939738) failed the replay UI assertion on both versions. Later runs isolated the replay state, invoked the Compose action directly and waited for state publication. The camera test now supplies a fake capture. The API 26 migration fixture explicitly closes the helper. Passing downstream tests do not alter the original run.

## Boundaries

The user must select an installed offline Russian voice. [Speech decision and listening protocol](SPEECH_PROVIDER.md) covers the experimental disabled adapter, quota estimates and unresolved EEA authorization. Preparation only warms an eligible story when its text is already local. [Illustrations](ILLUSTRATIONS.md) map two known subjects to assets. Other towns and courtyard examples are design fixtures. No remote renderer is connected. The journal and recommendations are private, local and optional. A saved program is a snapshot. Later evidence deletion updates the profile without rewriting that program.

No physical test of location, camera handling, TalkBack, live voice quality, Bluetooth, echo, lock screen or OEM background policy. No real account, billing change, remote generation, public sharing or automatic merge. The client cannot verify credit settings. D009 still requires per-process confirmation. The synthetic profile comparison measures no user satisfaction.
