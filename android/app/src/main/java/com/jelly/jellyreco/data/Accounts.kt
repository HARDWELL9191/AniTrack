package com.jelly.jellyreco.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.serialization.Serializable
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable data class SavedUser(val id: String, val name: String, val token: String, val image: String? = null, val admin: Boolean = false)

/** `urls`: the first one is in use, the others are the same server at home or outside. */
@Serializable data class SavedServer(val id: String, val name: String, val urls: List<String>, val version: String? = null, val users: List<SavedUser> = emptyList())

@Serializable data class Saved(val servers: List<SavedServer> = emptyList(), val server: String? = null, val user: String? = null) {
    val currentServer get() = servers.firstOrNull { it.id == server }
    val currentUser get() = currentServer?.users?.firstOrNull { it.id == user }

    private fun change(id: String, how: (SavedServer) -> SavedServer) = copy(servers = servers.map { if (it.id == id) how(it) else it })

    /** The address just used comes first; the ones known before stay. */
    fun withServer(id: String, name: String, url: String, version: String?) =
        if (servers.any { it.id == id }) change(id) { it.copy(name = name, version = version, urls = listOf(url) + (it.urls - url)) }
        else copy(servers = servers + SavedServer(id, name, listOf(url), version))

    fun signedIn(id: String, new: SavedUser) = change(id) { s -> s.copy(users = s.users.filter { it.id != new.id } + new) }.copy(server = id, user = new.id)
    fun updated(id: String, user: String, how: (SavedUser) -> SavedUser) = change(id) { s -> s.copy(users = s.users.map { if (it.id == user) how(it) else it }) }
    fun withUrls(id: String, urls: List<String>) = if (urls.isEmpty()) this else change(id) { it.copy(urls = urls) }

    fun withoutUser(id: String, gone: String) = change(id) { s -> s.copy(users = s.users.filter { it.id != gone }) }
        .let { if (server == id && user == gone) it.copy(user = null) else it }
    fun withoutServer(id: String) = copy(servers = servers.filter { it.id != id }).let { if (server == id) it.copy(server = null, user = null) else it }

    /** Signed out: the next saved account on any server, if there is one. */
    fun next(): Saved = servers.firstOrNull { it.users.isNotEmpty() }?.let { copy(server = it.id, user = it.users.first().id) } ?: copy(server = null, user = null)
}

/** Every server and user signed in on this phone, encrypted with a key that never leaves its secure hardware (Android Keystore). */
class AccountStore(context: Context) {
    private val prefs = context.getSharedPreferences("accounts", Context.MODE_PRIVATE)

    /** One id per install, so the server sees one device. */
    val device: String = prefs.getString("device", null) ?: UUID.randomUUID().toString().also { prefs.edit { putString("device", it) } }

    var saved by mutableStateOf(load()); private set
    fun change(how: (Saved) -> Saved) { saved = how(saved); write("servers", AppJson.encodeToString(saved)) }

    /** Other secrets: the TMDB key and each account's AniList sign-in. */
    fun secret(name: String): String? = read("secret.$name")
    fun secret(name: String, value: String?) = if (value == null) prefs.edit { remove("secret.$name") } else write("secret.$name", value)

    private fun load() = read("servers")?.let { runCatching { AppJson.decodeFromString<Saved>(it) }.getOrNull() } ?: Saved()

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }

    private fun read(name: String): String? = runCatching {
        val (iv, data) = (prefs.getString(name, null) ?: return null).split(":").map { Base64.decode(it, Base64.NO_WRAP) }
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }.doFinal(data).decodeToString()
    }.getOrNull()

    private fun write(name: String, text: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = c.doFinal(text.encodeToByteArray())
        prefs.edit { putString(name, Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(data, Base64.NO_WRAP)) }
    }

    private companion object { const val ALIAS = "jellyreco-session" }
}
