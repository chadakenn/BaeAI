# Image Performance Features (v0.2.0)

## Z-Image Turbo
- `ZImageTurboSupport` discovers checkpoints, CLIP/text encoders, VAEs and turbo-related nodes via ComfyUI `/object_info`.
- Classifies models containing "turbo", "zimage" or "z-image" and applies low-step / low-CFG defaults.
- Dedicated workflow builder used when a turbo model is selected; existing SDXL CheckpointLoader path remains available.
- Missing nodes or empty model lists are reported clearly.

## GPU coordination (RTX 3060 12GB, Ollama + ComfyUI)
- `GpuCoordinator` serializes image jobs with a mutex so only one GPU-heavy generation runs at a time.
- Optional unload of the current Ollama model via `POST /api/generate` with `keep_alive: 0` before image generation.
- Ollama reloads the model automatically on the next chat request.
- Network failures during unload are non-fatal; generation continues and surfaces VRAM errors from ComfyUI if they occur.
- Does not interrupt unrelated server processes.

## Image job recovery
- `ImageJobStore` persists ComfyUI `prompt_id` values in app-private storage.
- After network loss or app restart the same prompt ID can be polled via `/history/{id}` instead of resubmitting.
- Prevents duplicate submissions.

## Required server-side notes
- ComfyUI must expose standard nodes (`CheckpointLoaderSimple`, `KSampler`, `CLIPTextEncode`, `VAEDecode`, `SaveImage`).
- For true Z-Image Turbo specialized nodes (if present on the host) they are detected; the workflow falls back to standard nodes with turbo-friendly sampling defaults.
- Ollama API reachable at the configured LLM server URL for optional unload.
- No credentials or private addresses are committed.
