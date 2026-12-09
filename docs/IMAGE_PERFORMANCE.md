# Image performance (v0.2 development)

## Z-Image Turbo
The backend discovers compatible split-weight model choices through ComfyUI object_info. The dedicated graph is derived from the official template: https://github.com/Comfy-Org/workflow_templates/blob/main/templates/image_z_image_turbo.json

Required weights: a Z-Image Turbo diffusion model in diffusion_models, qwen_3_4b.safetensors in text_encoders and ae.safetensors in vae. Required nodes include UNETLoader, CLIPLoader (lumina2), VAELoader, ModelSamplingAuraFlow, EmptySD3LatentImage, ConditioningZeroOut, KSampler and SaveImage. Refresh model discovery after installation. The Turbo entry uses eight steps, CFG 1, res_multistep/simple and shift 3, matching the template. Negative prompt and reference conditioning are not supported on this path. Ordinary checkpoint generation retains its own parameters.

## Shared GPU
The app serializes its own image jobs and releases the slot on cancellation. It cannot prevent concurrent jobs from other clients or enforce a server-wide GPU limit. An optional setting unloads only the configured, dedicated Ollama model on the same host as ComfyUI (Ollama port 11434). It checks /api/ps before and after unloading and does not unload other model names. Disabled by default. It cannot coordinate other clients using that same model, so enable only for an exclusive BaeAI model. A failure stops the image request and reports an error.

## Recovery
The ComfyUI backend stores acknowledged prompt IDs in app-private atomic storage scoped to the server URL, then polls the original job. A repository recovery API allows retrieving that job without POSTing a new prompt. Terminal server errors and successfully delivered images remove the record. Pending records are retained after connection errors, cancellation or timeout. Recovery requires the original configured server and its retained history.

Image Studio lists pending jobs and supports explicit recovery to its private gallery. Recovered images are saved before the pending record is cleared. An ambiguous submission where the server accepts a POST but no ID reaches the client cannot be recovered automatically. No recovered image is automatically inserted into chat.

## Validation
Android compilation and live ComfyUI tests are required. This document describes the implementation, not a verified device or server result.
