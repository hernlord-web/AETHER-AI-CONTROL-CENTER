package com.aether.controlcenter.security

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aether.controlcenter.data.db.AetherDatabase
import com.aether.controlcenter.data.db.AuditLogEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

internal val Context.ztDataStore by preferencesDataStore(name = "aether_zero_trust")

enum class Role(val level: Int) { VIEWER(0), OPERATOR(1), ADMIN(2) }

enum class Permission {
    READ_DATA,
    MANAGE_BOTS,
    RUN_AI,
    APPROVE_PUBLISH,
    MANAGE_NETWORK,
    MANAGE_KNOWLEDGE,
    READ_ADMIN_KNOWLEDGE,
    MANAGE_SECURITY,
    EXPORT_SECRETS
}

class ZeroTrustException(message: String) : SecurityException(message)

/**
 * Service-layer RBAC and audit enforcement. UI checks are convenience only; every sensitive
 * repository/service call also validates [authorize].
 */
class ZeroTrust(private val context: Context, private val db: AetherDatabase) {
    private val pinHashKey = stringPreferencesKey("admin_pin_hash")
    private val pinSaltKey = stringPreferencesKey("admin_pin_salt")

    private val _role = MutableStateFlow(Role.ADMIN)
    val role: StateFlow<Role> = _role

    @Volatile private var lastUnlockedAt = System.currentTimeMillis()

    suspend fun initialize() {
        val prefs = context.ztDataStore.data.first()
        // Once a PIN exists, start locked as OPERATOR until authenticated.
        _role.value = if (prefs[pinHashKey].isNullOrBlank()) Role.ADMIN else Role.OPERATOR
        lastUnlockedAt = System.currentTimeMillis()
    }

    fun currentRole(): Role {
        if (_role.value == Role.ADMIN && hasPinBlocking() && System.currentTimeMillis() - lastUnlockedAt > SESSION_TIMEOUT_MS) {
            _role.value = Role.OPERATOR
        }
        return _role.value
    }

    @Volatile private var cachedHasPin: Boolean? = null

    private fun hasPinBlocking(): Boolean {
        cachedHasPin?.let { return it }
        return cachedHasPin ?: false
    }

    suspend fun refreshPinCache(): Boolean {
        val has = !context.ztDataStore.data.first()[pinHashKey].isNullOrBlank()
        cachedHasPin = has
        return has
    }

    suspend fun hasPin(): Boolean = refreshPinCache()

    suspend fun setPin(pin: String): Boolean {
        validatePin(pin)
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = pbkdf2(pin, salt)
        context.ztDataStore.edit {
            it[pinHashKey] = hash.joinToString("") { b -> "%02x".format(b) }
            it[pinSaltKey] = salt.joinToString("") { b -> "%02x".format(b) }
        }
        cachedHasPin = true
        _role.value = Role.ADMIN
        lastUnlockedAt = System.currentTimeMillis()
        audit("SECURITY_SET_PIN", "admin", true, "Admin PIN configured")
        return true
    }

    suspend fun unlock(pin: String): Boolean {
        val prefs = context.ztDataStore.data.first()
        val expectedHex = prefs[pinHashKey] ?: return false
        val saltHex = prefs[pinSaltKey] ?: return false
        val salt = saltHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val actual = pbkdf2(pin, salt).joinToString("") { "%02x".format(it) }
        val ok = actual == expectedHex
        if (ok) {
            _role.value = Role.ADMIN
            lastUnlockedAt = System.currentTimeMillis()
        }
        audit("SECURITY_UNLOCK", "admin", ok, if (ok) "Admin session unlocked" else "Invalid PIN")
        return ok
    }

    suspend fun lockSession() {
        _role.value = if (hasPin()) Role.OPERATOR else Role.VIEWER
        audit("SECURITY_LOCK", "session", true, "Session locked")
    }

    suspend fun setSessionRole(newRole: Role) {
        authorize(Permission.MANAGE_SECURITY, "change session role")
        _role.value = newRole
        audit("SECURITY_SET_ROLE", "session", true, "Role set to $newRole")
    }

    fun permissionsFor(role: Role): Set<Permission> = when (role) {
        Role.VIEWER -> setOf(Permission.READ_DATA)
        Role.OPERATOR -> setOf(
            Permission.READ_DATA, Permission.RUN_AI, Permission.APPROVE_PUBLISH,
            Permission.MANAGE_KNOWLEDGE, Permission.MANAGE_NETWORK
        )
        Role.ADMIN -> Permission.entries.toSet()
    }

    suspend fun authorize(permission: Permission, action: String) {
        val r = currentRole()
        val ok = permission in permissionsFor(r)
        audit("AUTHORIZE", action, ok, "role=$r permission=$permission")
        if (!ok) throw ZeroTrustException("Role $r is not permitted to $action ($permission)")
    }

    suspend fun audit(action: String, targetType: String, success: Boolean, detail: String) {
        runCatching {
            db.systemDao().insertAudit(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actorRole = currentRole().name,
                    action = action,
                    targetType = targetType,
                    success = success,
                    detail = detail.take(500)
                )
            )
        }
    }

    private fun validatePin(pin: String) {
        require(pin.length >= 6 && pin.all { it.isDigit() }) { "PIN must be at least 6 digits" }
    }

    private fun pbkdf2(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 120_000, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    companion object {
        const val SESSION_TIMEOUT_MS = 15 * 60 * 1000L
    }
}
