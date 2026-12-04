package com.liquidglass.app.data.auth

import android.content.Context
import java.io.File

/**
 * Encrypted local repository for Zhixing Portal authorization credentials.
 * Uses Android Keystore AES-256-GCM to encrypt data inside private app filesDir.
 */
class CredentialStore(context: Context) {
    private val appContext = context.applicationContext
    private val credFile: File
        get() = File(appContext.filesDir, "zx_portal_cred.enc")

    @Synchronized
    fun load(): PortalCredentials? {
        val file = credFile
        if (!file.exists()) return null
        return runCatching {
            val encrypted = file.readBytes()
            val decrypted = KeystoreCrypto.decrypt(encrypted).toString(Charsets.UTF_8)
            PortalCredentials.parseFromJson(decrypted).getOrNull()
        }.getOrNull()
    }

    @Synchronized
    fun save(credentials: PortalCredentials) {
        val jsonBytes = credentials.toEncryptedJsonString().toByteArray(Charsets.UTF_8)
        val encrypted = KeystoreCrypto.encrypt(jsonBytes)
        val tmp = File(appContext.filesDir, "zx_portal_cred.enc.tmp")
        tmp.writeBytes(encrypted)
        if (!tmp.renameTo(credFile)) {
            credFile.writeBytes(encrypted)
            tmp.delete()
        }
    }

    @Synchronized
    fun clear() {
        runCatching { credFile.delete() }
    }

    fun hasStoredCredentials(): Boolean = credFile.exists()
}
