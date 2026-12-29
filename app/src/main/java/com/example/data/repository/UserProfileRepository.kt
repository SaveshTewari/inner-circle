package com.example.data.repository

import com.example.data.local.PreferencesDataStore
import com.example.domain.model.IdentityTrustState
import com.example.domain.model.UserProfile
import com.example.security.LocalIdentityManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

sealed interface NameValidationResult {
    data class Valid(val sanitizedName: String) : NameValidationResult
    data object Empty : NameValidationResult
    data object TooLong : NameValidationResult
}

class UserProfileRepository(
    private val preferencesDataStore: PreferencesDataStore,
    private val localIdentityManager: LocalIdentityManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    @Volatile internal var completedInProcess = false
        private set

    fun validateDisplayName(rawInput: String): NameValidationResult {
        val cleaned = rawInput.trim().replace(Regex("\\s+"), " ")
        return when {
            cleaned.isEmpty() -> NameValidationResult.Empty
            cleaned.length > MAX_DISPLAY_NAME_LENGTH -> NameValidationResult.TooLong
            else -> NameValidationResult.Valid(cleaned)
        }
    }

    val userProfileFlow: Flow<UserProfile> = combine(
        preferencesDataStore.displayNameFlow,
        preferencesDataStore.onboardingCompletedFlow,
    ) { displayName, completed ->
        val localId = if (completed || localIdentityManager.hasLocalIdentity()) {
            runCatching { localIdentityManager.getExistingLocalIdentityOrNull() }
                .getOrNull()
                .orEmpty()
        } else {
            ""
        }
        UserProfile(
            displayName = displayName,
            localIdentityId = localId,
            identityTrustState = IdentityTrustState.UNVERIFIED_LOCAL,
            onboardingCompleted = completed && localId.isNotEmpty(),
        )
    }.flowOn(ioDispatcher)

    suspend fun completeOnboarding(rawDisplayName: String): Result<UserProfile> =
        withContext(ioDispatcher) {
            when (val validation = validateDisplayName(rawDisplayName)) {
                NameValidationResult.Empty ->
                    Result.failure(IllegalArgumentException("Display name cannot be empty."))
                NameValidationResult.TooLong ->
                    Result.failure(IllegalArgumentException("Display name exceeds $MAX_DISPLAY_NAME_LENGTH characters."))
                is NameValidationResult.Valid -> {
                    runCatching {
                        val identityId = localIdentityManager.getOrCreateLocalIdentity(
                            onboardingCompleted = preferencesDataStore.readOnboardingCompleted(),
                        )
                        preferencesDataStore.saveProfileDisplayName(
                            name = validation.sanitizedName,
                            markOnboardingCompleted = true,
                        )
                        completedInProcess = true
                        UserProfile(
                            displayName = validation.sanitizedName,
                            localIdentityId = identityId,
                            identityTrustState = IdentityTrustState.UNVERIFIED_LOCAL,
                            onboardingCompleted = true,
                        )
                    }
                }
            }
        }

    suspend fun updateDisplayName(rawDisplayName: String): Result<String> =
        withContext(ioDispatcher) {
            when (val validation = validateDisplayName(rawDisplayName)) {
                NameValidationResult.Empty ->
                    Result.failure(IllegalArgumentException("Display name cannot be empty."))
                NameValidationResult.TooLong ->
                    Result.failure(IllegalArgumentException("Display name exceeds $MAX_DISPLAY_NAME_LENGTH characters."))
                is NameValidationResult.Valid -> {
                    runCatching {
                        preferencesDataStore.saveProfileDisplayName(
                            name = validation.sanitizedName,
                            markOnboardingCompleted = true,
                        )
                        validation.sanitizedName
                    }
                }
            }
        }

    companion object {
        const val MAX_DISPLAY_NAME_LENGTH = 40
    }
}
