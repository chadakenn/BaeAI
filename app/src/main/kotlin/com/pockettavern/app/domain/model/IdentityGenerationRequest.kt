package com.pockettavern.app.domain.model

/**
 * Reusable request for identity-conditioned generation.
 * Chat scene painter and Image Studio can both build this object.
 * Ordinary txt2img is still available by omitting the profile or setting useIdentity = false.
 */
data class IdentityGenerationRequest(
    val prompt: String,
    val negativePrompt: String = "",
    val profile: IdentityProfile? = null,
    val useIdentity: Boolean = false,
    val referenceStrength: Float = 0.7f,
    val width: Int = 512,
    val height: Int = 768,
    val steps: Int = 20,
    val cfg: Float = 7f,
    val sampler: String = "Euler",
    val seed: Int = -1
)
