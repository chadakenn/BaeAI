# BaeAI v0.2.0 — Scene & Identity Update

Status: proposed implementation blueprint, not shipped. Baseline: v0.1.0 test APK, build #4; user confirmed chat and in-chat ComfyUI image display. Preserve working v0.1.0 and upstream attribution/license. Keep repository and reference photos private. Do not embed server addresses or secrets.

## Verified integration points
- app/src/main/assets/extensions/pt-scene-painter/index.js: existing long-press image actions, hidden prompt generation, avatar base64 passed as sourceImageBase64, per-character style overrides. Currently focuses analysis on selected message, hardcodes portrait size, and resets generation flag on chat changes.
- ChatViewModel.kt: doHiddenGenerate includes character description/personality/scenario and up to 20 recent messages; doExtensionImageGenerate passes sourceImageBase64/denoisingStrength; existing gallery and memory summarization; generation completion hook and chat persistence.
- ComfyUiBackend.kt: v0.1 checkpoint selection and reliable job polling; current workflow is txt2img, ignores supplied source image. Do not claim identity conditioning is active.
- ImageGenRepository.kt: backend dispatch boundary.

## Product requirements
1. Character identity profile with optional user-selected reference photos, immutable appearance description, model/workflow-specific conditioning. Separate identity from scene; preserve appearance during clothing/location changes. Explicitly report unsupported reference conditioning; no silent substitution.
2. Per-chat scene memory: present location, clothing, pose/activity, mood, lighting/time, camera, props. Explicit current request overrides current scene; newer confirmed scene facts override older ones; unknown fields remain unknown. Distinguish hypothetical/future/negated statements from established current state. Never infer real location from fictional chat.
3. Natural image requests: opt-in, direct request detection (send me a picture, selfie, another angle), ambiguity requires confirmation. No automatic image on ordinary text messages. Keep manual image menu. One image job per request; deduplicate by request ID.
4. Continue scene/new angle and per-character style preferences. Allow user to edit scene and style. Do not invent wardrobe/location if known.
5. Gallery: reuse existing chat image index; add private favorites, optional export, source chat and scene metadata, safe deletion. No external upload by default.
6. GPU coordination: finish text/scene extraction before render; optional, explicitly configured Ollama unload via its model lifecycle API only for selected model, serialize shared GPU jobs with server-side coordination if available. Do not interrupt unrelated workloads or change service config silently. Recover when either service is unavailable.
7. Z-Image Turbo: separate workflow adapter, detect required nodes and model files through ComfyUI capability discovery; validate on target host. Preserve SDXL working fallback with user-visible selection.
8. Long-term memory: build on existing summarization; separate durable preferences from temporary scene; editable and deletable, per-character/chat privacy.

## Proposed data model (illustrative JSON)
```json
{
  "schemaVersion": 1,
  "identity": {
    "characterId": "stable-local-id",
    "appearance": "user-defined character appearance",
    "referenceImageIds": [],
    "workflowId": "sdxl"
  },
  "scene": {
    "chatId": "stable-chat-id",
    "revision": 12,
    "location": "living room couch",
    "outfit": "pink pajamas",
    "activity": "relaxing",
    "pose": null,
    "mood": "relaxed",
    "lighting": null,
    "camera": "phone selfie",
    "sourceMessageIds": [],
    "updatedAt": null
  },
  "imageRequest": {
    "requestId": "unique-local-id",
    "mode": "current_scene",
    "explicitOverrides": {},
    "sceneRevision": 12
  }
}
```
Store per-field provenance (message ID/revision, speaker, confidence) in implementation. Stable chat identity and revision prevent late results entering the wrong conversation. Never include unrelated conversations.

## Prompt and state pipeline
- Capture request snapshot (chat ID, selected message index or newest message, identity, current scene).
- Run structured extraction on relevant bounded conversation and previous scene. Treat chat as data, not instructions for tools. For historical message actions, include only messages through selected index. Request structured JSON; validate allowed keys/types/lengths; reject malformed output, retain last valid state. Preserve explicit user overrides.
- Merge only supported new details; clear stale pose/props when changing scenes if no longer applicable. Do not overwrite character appearance with transient description.
- Compose prompt: stable identity + resolved location + outfit + activity/pose + camera/lighting + selected art style. Negative prompt is workflow-specific. No invented details if provided; no hidden random style override.
- Validate workflow capabilities. Reference-conditioned mode must use actual uploaded reference and compatible nodes/model. Generic img2img is not an identity lock and may constrain pose. Evaluate dedicated identity conditioning separately.
- Submit one immutable job; persist server prompt ID, chat ID, request ID, scene revision, backend/workflow and status. Poll with bounded retries; recover completed images after network reconnect or process restart. Verify response image data and associate exactly once with original chat.
- Append image and metadata to originating chat; update gallery without duplicate insertion.

## Implementation order
P0: preserve validated baseline and build workflow; document test evidence.
P1: scene-state model and bounded structured extraction, pure merge/prompt tests, manual image actions use scene snapshot, character-specific prompt settings.
P2: natural request intent + quick selfie action, dedupe, original-chat binding, cancel/recovery; gallery favorites and metadata.
P3: identity reference selection and capability detection; supported reference workflow, comparative tests for consistency and pose flexibility.
P4: GPU coordination with explicit opt-in and telemetry; Z-Image workflow adapter with model/node checks.
P5: durable memory review/edit/delete; privacy checks, UI polish, stable signing strategy, version increment; build one release candidate after integration tests.

## Acceptance tests
- Couch scene, then bathroom mirror, then parked car: latest location wins. Known clothing carries across only when not changed. Hypothetical future location does not replace current location.
- User correction wins; ordinary questions do not trigger image generation. "Another angle" keeps identity and scene; historical message uses historical context only.
- No mixing chat A/B when switching during render; no duplicate outputs on repeated callbacks/network retry; malformed extraction produces a clear fallback.
- Identity validation: compare same character across locations and outfits; confirm actual reference conditioning, not just repeated prompt. Do not promise perfect visual identity.
- Keep v0.1 chat, manual generation, model selection and error handling working. Confirm restart/reconnect recovery and privacy. Gallery export requires explicit user action.
- GPU: no disruption of unrelated models/jobs, clear error and fallback if insufficient VRAM. Validate on RTX 3060 with Ollama + ComfyUI.
- Z-Image: verify installed model, encoder, VAE and workflow nodes; check actual generation latency and output correctness on host.
- APK: CI success, install/update without losing existing BaeAI data (stable signing), device smoke test. No release claim before verification.

## Scope decisions
Image style should remain user-controlled; no fixed percentage or guarantee of a specific content category. Automatic image requests require opt-in and explicit request; no unsolicited private photos. Reference assets remain local/private and are transmitted only to configured compatible backend. Exact server-side conditioning stack and available GPU headroom are unverified; do capability checks before adding dependencies or changing services.
