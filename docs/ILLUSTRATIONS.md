# Optional walk illustrations (#25)

![Clockwise from upper left — Odense, Paris, fictional courtyard, fictional small town](art-preview.png)

These are original vector sketch fixtures with ink outlines and translucent washes. The upper pair ships as offline PNGs (16,803 and 31,917 bytes). See [Odense](https://en.wikipedia.org/wiki/Hans_Christian_Andersen_Museum) and [Paris](https://en.wikipedia.org/wiki/Eiffel_Tower) for identity and subject context. No source pixels were copied. The lower pair demonstrates scale and palette only. Neither has a verified location, so neither is mapped to a walk. Visual review shows the two upper silhouettes stay distinct and centered with free edges. The fixtures simplify architecture and lack hand-painted texture. Real provider output, device readability and latency remain unmeasured.

## Data flow

A canonical Wikipedia/Wikidata match selects a known story subject, otherwise a representative saved goal or an unambiguous nearby locality. No lookup by title, GPS coordinate, camera input or extra permission. Unknown geography leaves the existing neutral screen intact. Show the image area only after decoding succeeds. An active story without a verified reference suppresses artwork from unrelated stops, including other cities in the same plan. Compose owns the label and crops the centered subject to 2:1 or 3:2. Never supply these decorative images to identification, navigation or narration.

A single conflated request per walk screen cancels prior work, and speech takes priority. The cache uses app-private cache storage, atomic replacement and an 8 MiB oldest-access eviction limit. Clear via IllustrationSlot.clear or Android clear cache. The embedded originals remain available offline. Bump asset filenames when visual inputs change. The replay tests use deterministic fixture bytes and assert one local read across 50 requests and a reopened slot, no remote access under restriction, and no display of late results.

## Provider decision

The [OpenAI image generation guide](https://developers.openai.com/api/docs/guides/image-generation/) points to [API pricing](https://developers.openai.com/api/docs/pricing/#image-generation). We have no verified included image entitlement for this Android sign-in. Production installs no remote provider, even if online. No ChatGPT token, photo, coordinates or movement history enter a provider. Additional local packs can be prepared from permitted original artwork before a walk. To extend coverage, add a versioned centered PNG under assets/illustrations and a curated Reference with stable locality and subject IDs, details and provenance. Arbitrary new towns remain unsupported until a separately approved cost-free renderer and grounding source exist. A remote implementation would also require explicit consent, quota checks and secure access.
