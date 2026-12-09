# Character Identity Engine (v0.2.0)

## Overview
Reusable per-character identity profiles that preserve facial features, hair color, tattoos and body proportions across scenes.

Reference images (face, full body, distinguishing features) are stored only in app-private storage and are never committed to Git.

## Server requirements (RTX 3060 12 GB, ComfyUI on Ubuntu/Proxmox)

For true identity conditioning (not basic img2img):

- **IP-Adapter Plus / IP-Adapter Advanced** custom nodes + SDXL IP-Adapter models
- **InstantID** custom nodes + InsightFace + InstantID controlnet / models
- **PuLID** (optional alternative)

The engine calls `/object_info/<node>` to discover which nodes are installed before enabling a workflow. If none are present it returns a clear error and leaves ordinary text-to-image available.

Recommended models (place in ComfyUI `models/` directories as required by the custom nodes):
- `ip-adapter-plus_sdxl_vit-h.safetensors` (or equivalent)
- InstantID models if using InstantID path
- Corresponding CLIP / insightface weights

VRAM note: identity conditioning on SDXL typically needs 8–11 GB. On a 12 GB 3060, unload Ollama models first when possible.

## Integration
- `IdentityRepository` — local profile CRUD (JSON + private PNG refs)
- `IdentityEngine` — capability discovery + validation
- `IdentityGenerationRequest` — shared request object for chat and Image Studio

Basic img2img via `ComfyUiBackend` remains unchanged and is not treated as identity lock.
