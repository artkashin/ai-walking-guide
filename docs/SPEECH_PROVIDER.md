# Russian speech recommendation

**Use Android TextToSpeech with a locally installed Russian voice for the first implementation**, through a replaceable provider interface. Prefer a voice reporting `isNetworkConnectionRequired == false`; if unavailable, offer voice installation and keep narration silent rather than silently enabling a network service. Installation and voice availability vary by device/engine. This recommendation avoids a new separately billed API and keeps narration text local during synthesis.

For pause/resume and cache support, use `synthesizeToFile`, wait for successful completion, then play the file with Media3. Android TTS itself does not provide reliable arbitrary pause/resume. Include locale, engine/version, voice, text hash and synthesis options in the cache key. Break very long narration at sentence boundaries under the engine's input limit. Handle cancellation, failed synthesis, audio focus, headphones and session skip before playing.

This is a provisional engineering choice, not a claim that every phone has a natural Russian voice. W06 must compare pronunciation of Russian names, dates, stress, latency, offline operation and perceived naturalness on a real device. If quality is insufficient, request approval for a cloud provider before integrating it.

OpenAI text-to-speech documents Russian support, but voices are described as optimized for English. It is a candidate for a quality trial after separate billing approval. The reviewed SIWC flow documents eligible Responses requests and does not confirm speech endpoint access; do not reuse OAuth tokens against speech endpoints merely to probe billing. No paid provider has been enabled.

The current OpenAI speech guide also announces shutdown of its legacy TTS models on 2027-01-06 and recommends a Realtime workflow for migration. Any future cloud trial must recheck the supported model, endpoint, entitlement and pricing rather than build against the legacy examples.

Sources accessed 2026-10-30:

- [Android TextToSpeech](https://developer.android.com/reference/android/speech/tts/TextToSpeech)
- [Android Voice](https://developer.android.com/reference/android/speech/tts/Voice)
- [OpenAI text to speech and supported languages](https://developers.openai.com/api/docs/guides/text-to-speech)
- [SIWC preview limitations](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations)

## Selection and eligibility review, 2026-12-17 (#14)

There is no default selection. Select an installed offline Russian voice in Settings or from the walk access dialog. The app persists the Android engine ID (model), exact voice name and pace. Missing or changed selections require explicit action. ChatGPT retains guide authorship under D009. Only approved text, voice and delivery parameters belong at the synthesis boundary. The Gemini adapter has no transport or credential support, even with consent.

- [Speech generation](https://ai.google.dev/gemini-api/docs/speech-generation) lists both gemini-3.8-flash-tts and gemini-3.8-flash-lite-tts with Russian. This verifies documentation, not account access.
- [Regions](https://ai.google.dev/gemini-api/docs/available-regions) includes Denmark. [Additional Terms](https://ai.google.dev/gemini-api/terms), effective March 23, distinguish professional/business developer testing (18+, eligibility still to verify) from making a client available to EEA users, which requires Paid Services. For the API that requires a project with active billing. The terms also restrict clients likely to be used by minors. No account or billing changes are authorized. Unpaid inputs/outputs generally may be reviewed and used for improvement. In the EEA the paid data-use terms apply even to unpaid quota, excluding product improvement but permitting limited abuse logging. This data provision does not authorize distribution.
- [Standard prices](https://ai.google.dev/gemini-api/docs/pricing) list free tier input and output for both and 25 audio tokens per second. [Limits](https://ai.google.dev/gemini-api/docs/rate-limits) depend on project and tier and are shown in AI Studio. No live project limits were accessed. Actual free RPM, TPM, RPD and eligible walk duration remain unknown. Secure access, verified quota, explicit transmission consent and zero incremental cost are unresolved. Keep remote speech disabled.

With 25% speaking time, 60 seconds of output per request, no retries or cache hits, and excluding text inputs:

| Walk hours | Speech minutes | Requests | Estimated output tokens |
| --- | --- | --- | --- |
| 1 | 15 | 15 | 22,500 |
| 2 | 30 | 30 | 45,000 |
| 4 | 60 | 60 | 90,000 |

At 50% speaking time double all three usage columns. Bursts, short answers, chunking and text/style input affect quota. Android local synthesis consumes zero Gemini requests.

### Listening protocol (unperformed)

Before starting a walk, open Settings → Russian speech. Record phone, engine/version, headphones and installed voices. In airplane mode select five different installed voices when available, at normal pace and identical volume. Play both built-in Odense samples (SAMPLE and EXTENDED in SpeechProvider.kt) for each without edits. Repeat in shuffled order at relaxed pace. Time tap to first sound, cancel midway and confirm silence, then reopen to check selection. For each voice record stress on Оденсе, Фюн and Sankt Knuds Kirke, date and architectural terms, omissions, pacing, voice drift and fatigue after repeated long passages. Record unavailable voices explicitly. No phone, listening scores, live-generation latency or measured quota results are available from fixtures.

## Local preparation and recovery (#17)

During POI playback the controller may predict one nearby eligible object using a fresh fix. It only synthesizes matching previously authorized text on disk with the chosen local voice. A cold walk has no speculative network usage. Repeated fixes for the same prediction do not retry failed preparation. Questions and manual requests cancel predictions. Only an eligible reserved object in the same excursion can start automatic playback. A stale prediction creates no history entry. Text remains available on preparation failure. Check the selected voice, then retry from the player when ready. Discovery can continue while automatic playback is held.

The writer serializes synthesis and validates duration before atomic publication and again on reuse. Keys cover provider, engine and version, exact voice, locale, delivery, speed, pitch, format revision and text. The 100 MiB cap protects the playing playlist. Clearing history also clears speech files. Settings diagnostics show in-process counters only, including preparation latency, generated duration, cache hits, failures and the absence of service-reported tokens.

JVM fixtures simulate concurrent requests, stale results, changed voices, corrupt files, offline replay, network failure and 429. Phone checks remain for focus changes, notification controls, latency, disk pressure and engine-specific cancellation. No live cloud performance or quota is inferred.
