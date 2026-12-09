package com.pockettavern.app.domain.model

import kotlinx.serialization.Serializable

enum class ReferenceKind {
    FACE,
    FULL_BODY,
    FEATURE
}

@Serializable
data class CharacterReference(
    val id: String,
    val kind: ReferenceKind,
    val localPath: String,
    val strength: Float = 0.7f,
    val note: String = ""
)

@Serializable
data class IdentityProfile(
    val characterId: String,
    val displayName: String,
    val appearance: String = "",
    val references: List<CharacterReference> = emptyList(),
    val preferredWorkflow: String = "ipadapter",
    val updatedAt: Long = System.currentTimeMillis()
)

data class IdentityCapabilities(
    val supportsIpAdapter: Boolean = false,
    val supportsInstantId: Boolean = false,
    val supportsPulid: Boolean = false,
    val missingNodes: List<String> = emptyList(),
    val missingModels: List<String> = emptyList()
) {
    val hasAnyIdentityConditioning: Boolean
        get() = supportsIpAdapter || supportsInstantId || supportsPulid
}
