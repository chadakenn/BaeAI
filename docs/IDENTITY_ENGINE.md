# Character reference conditioning

Image Generation settings includes a local reference profile library. Create a profile, enter appearance notes and import PNG, JPEG or WebP reference images. Profiles support up to eight images, stored privately outside Android automatic backups. Imported images are converted to PNG.

In Image Studio, explicitly select a profile to use its appearance notes and first three photos. The backend uploads those references to the configured ComfyUI server, which retains the input files. The SDXL text-to-image graph uses IPAdapterAdvanced nodes, not img2img.

## Dependencies

- ComfyUI_IPAdapter_plus: https://github.com/cubiq/ComfyUI_IPAdapter_plus
- SDXL checkpoint
- clip_vision/CLIP-ViT-H-14-laion2B-s32B-b79K.safetensors
- ipadapter/ip-adapter-plus-face_sdxl_vit-h.safetensors for face references
- ipadapter/ip-adapter-plus_sdxl_vit-h.safetensors for body and feature references

The app checks the required nodes and model choices through object_info before uploading. Unsupported configurations fail explicitly.

## Limitations

Identity similarity is not guaranteed. Z-Image Turbo and img2img combinations are not supported. The profile picker is currently connected to Image Studio, not chat. The first three imported references are used; individual selection and adjustable strengths in the UI remain future work. Actual server and device validation is required; compilation alone cannot establish image fidelity.
