package com.kon.myaacapp.domain.role

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppActorRole {
    CAREGIVER,
    CHILD,
}

class RoleAccessDeniedException(
    val requiredRole: AppActorRole,
    val actualRole: AppActorRole,
    val operation: String,
) : SecurityException(
    "Role $requiredRole is required for '$operation', but current role is $actualRole",
)

/**
 * Tracks the active session role on this device.
 *
 * The communication screen runs in [AppActorRole.CHILD] mode. Unlocking the PIN-protected
 * caregiver area transitions the session to [AppActorRole.CAREGIVER], and returning to the
 * communication screen locks the session back to [AppActorRole.CHILD].
 */
class RoleSessionManager(
    initialRole: AppActorRole = AppActorRole.CAREGIVER,
) {
    private val _currentRole = MutableStateFlow(initialRole)
    val currentRole: StateFlow<AppActorRole> = _currentRole.asStateFlow()

    val isCaregiver: Boolean
        get() = _currentRole.value == AppActorRole.CAREGIVER

    val isChild: Boolean
        get() = _currentRole.value == AppActorRole.CHILD

    fun unlockCaregiverMode() {
        _currentRole.value = AppActorRole.CAREGIVER
    }

    fun enterChildMode() {
        _currentRole.value = AppActorRole.CHILD
    }

    fun setRole(role: AppActorRole) {
        _currentRole.value = role
    }

    fun requireCaregiver(operation: String) {
        val actual = _currentRole.value
        if (actual != AppActorRole.CAREGIVER) {
            throw RoleAccessDeniedException(
                requiredRole = AppActorRole.CAREGIVER,
                actualRole = actual,
                operation = operation,
            )
        }
    }
}
