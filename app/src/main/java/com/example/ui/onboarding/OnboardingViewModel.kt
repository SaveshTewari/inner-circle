package com.example.ui.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.repository.NameValidationResult
import com.example.data.repository.UserProfileRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class OnboardingError {
    EMPTY_NAME,
    NAME_TOO_LONG,
    STORAGE_FAILED,
}

data class OnboardingUiState(
    val nameInput: String = "",
    val error: OnboardingError? = null,
    val isSubmitting: Boolean = false,
)

class OnboardingViewModel(
    private val userProfileRepository: UserProfileRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(OnboardingUiState())
    val uiState: StateFlow<OnboardingUiState> = _uiState.asStateFlow()

    fun onNameChanged(value: String) {
        _uiState.update { it.copy(nameInput = value, error = null) }
    }

    fun submit(onSuccess: () -> Unit) {
        val current = _uiState.value
        if (current.isSubmitting) return

        when (userProfileRepository.validateDisplayName(current.nameInput)) {
            NameValidationResult.Empty -> {
                _uiState.update { it.copy(error = OnboardingError.EMPTY_NAME) }
                return
            }
            NameValidationResult.TooLong -> {
                _uiState.update { it.copy(error = OnboardingError.NAME_TOO_LONG) }
                return
            }
            is NameValidationResult.Valid -> Unit
        }

        _uiState.update { it.copy(isSubmitting = true, error = null) }
        viewModelScope.launch {
            val result = userProfileRepository.completeOnboarding(current.nameInput)
            if (result.isSuccess) {
                _uiState.update { it.copy(isSubmitting = false) }
                onSuccess()
            } else {
                _uiState.update {
                    it.copy(isSubmitting = false, error = OnboardingError.STORAGE_FAILED)
                }
            }
        }
    }
}
