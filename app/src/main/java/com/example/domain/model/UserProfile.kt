package com.example.domain.model

enum class IdentityTrustState {
    /** Cryptographically random device-local ID created in Stage 1. Not remote-verified. */
    UNVERIFIED_LOCAL,

    /** Reserved for Stage 2 authenticated cryptographic device identity. */
    DEVICE_KEYPAIR_READY,

    /** Reserved for Stage 2/3 peer-verified identity. */
    VERIFIED_REMOTE,
}

data class UserProfile(
    val displayName: String,
    val localIdentityId: String,
    val identityTrustState: IdentityTrustState = IdentityTrustState.UNVERIFIED_LOCAL,
    val onboardingCompleted: Boolean = false,
) {
    val shortIdentityPreview: String
        get() = if (localIdentityId.length >= 16) {
            "${localIdentityId.take(8)}-${localIdentityId.substring(8, 16)}"
        } else {
            localIdentityId
        }
}
