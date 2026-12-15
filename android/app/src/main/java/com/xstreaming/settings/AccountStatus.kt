package com.xstreaming.settings

import android.content.Context
import com.tencent.mmkv.MMKV
import com.xstreaming.R
import org.json.JSONArray
import org.json.JSONObject

/**
 * Read-only Kotlin port of the account-status logic
 * src/pages/settings/model/useSettingsScreen.ts and
 * src/entities/gfn-account/model/auth.ts compute for the GFN/Xbox account
 * rows -- whether each is signed in, and what name/plan to show.
 *
 * Extended with [XboxProfileManager] so multiple Xbox accounts can be saved,
 * switched with one tap, and managed without losing tokens.
 */
data class AccountDisplay(val signedIn: Boolean, val userName: String?, val planTitle: String?)

data class SavedXboxProfile(
    val id: String,
    val gamertag: String,
    val planTitle: String?,
    val tokenStoreJson: String,
    val profileCacheJson: String?,
    val lastUsedAt: Long,
)

private fun nameFromJwt(token: String?): String? {
    val claims = decodeJwtClaims(token) ?: return null
    val preferred = stringOrNull(claims, "preferred_username")
    if (!preferred.isNullOrEmpty()) {
        return preferred
    }
    val email = stringOrNull(claims, "email")
    return if (email != null && email.contains("@")) email.substringBefore("@").ifEmpty { null } else null
}

fun getGfnAccountStatus(context: Context): AccountDisplay {
    ensureMmkvInitialized(context)
    val tokens = parseJsonObjectOrNull(NativeSettingsStore.nativeGetGfnTokensJson())
    val accessToken = stringOrNull(tokens, "accessToken")
    if (accessToken.isNullOrEmpty()) {
        return AccountDisplay(signedIn = false, userName = null, planTitle = null)
    }
    val userName = nameFromJwt(stringOrNull(tokens, "idToken")) ?: nameFromJwt(accessToken)
    return AccountDisplay(signedIn = true, userName = userName, planTitle = null)
}

fun getXboxAccountStatus(context: Context): AccountDisplay {
    ensureMmkvInitialized(context)
    val store = parseJsonObjectOrNull(NativeSettingsStore.nativeGetXboxTokenStoreJson())

    var isAuthed = false
    var fallbackName: String? = null

    val authorizationToken = objOrNull(objOrNull(store, "sisuToken"), "AuthorizationToken")
    if (authorizationToken != null) {
        isAuthed = true
        fallbackName = stringOrNull(firstXuiClaim(authorizationToken), "mgt")
    }

    if (!stringOrNull(objOrNull(store, "userToken"), "access_token").isNullOrEmpty()) {
        isAuthed = true
    }

    if (!isAuthed) {
        return AccountDisplay(signedIn = false, userName = null, planTitle = null)
    }

    val profile = objOrNull(parseJsonObjectOrNull(NativeSettingsStore.nativeGetXboxProfileCacheJson()), "profile")
    val gamertag = stringOrNull(profile, "gamertag")
    val userName = if (!gamertag.isNullOrEmpty()) gamertag else fallbackName
    val planTitle = if (stringOrNull(profile, "accountTier") == "Gold") {
        context.getString(R.string.XboxGamePassActive)
    } else {
        null
    }
    val display = AccountDisplay(signedIn = true, userName = userName, planTitle = planTitle)
    runCatching { XboxProfileManager.syncCurrentAccount(context, display) }
    return display
}

/**
 * Multi-profile vault for Xbox accounts.
 * Stores snapshots of `"user.tokenstore"` and `"xbox.profile.cache"` in private SharedPreferences
 * so users can add multiple Xbox accounts and switch between them instantaneously.
 */
object XboxProfileManager {
    private const val PREFS_NAME = "xstreaming_xbox_profiles_v1"
    private const val KEY_PROFILES_JSON = "saved_profiles"
    private const val MMKV_TOKEN_STORE = "user.tokenstore"
    private const val MMKV_PROFILE_CACHE = "xbox.profile.cache"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun extractProfileId(tokenStoreRaw: String?, fallbackGamertag: String?): String? {
        val store = parseJsonObjectOrNull(tokenStoreRaw) ?: return fallbackGamertag?.takeIf { it.isNotEmpty() }
        val authToken = objOrNull(objOrNull(store, "sisuToken"), "AuthorizationToken")
        val claim = firstXuiClaim(authToken)
        val xid = stringOrNull(claim, "xid")
        if (!xid.isNullOrEmpty()) return xid
        val uhs = stringOrNull(claim, "uhs")
        if (!uhs.isNullOrEmpty()) return uhs
        val mgt = stringOrNull(claim, "mgt")
        if (!mgt.isNullOrEmpty()) return mgt
        return fallbackGamertag?.takeIf { it.isNotEmpty() }
    }

    fun getActiveProfileId(context: Context): String? {
        ensureMmkvInitialized(context)
        val rawToken = NativeSettingsStore.nativeGetXboxTokenStoreJson()
        if (rawToken.isNullOrEmpty()) return null
        val profile = objOrNull(parseJsonObjectOrNull(NativeSettingsStore.nativeGetXboxProfileCacheJson()), "profile")
        val gamertag = stringOrNull(profile, "gamertag")
        return extractProfileId(rawToken, gamertag)
    }

    fun getSavedProfiles(context: Context): List<SavedXboxProfile> {
        val raw = prefs(context).getString(KEY_PROFILES_JSON, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<SavedXboxProfile>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                val tokenStore = obj.optString("tokenStoreJson", "")
                if (id.isEmpty() || tokenStore.isEmpty()) continue
                list.add(
                    SavedXboxProfile(
                        id = id,
                        gamertag = obj.optString("gamertag", "Xbox Player"),
                        planTitle = obj.optString("planTitle", "").ifEmpty { null },
                        tokenStoreJson = tokenStore,
                        profileCacheJson = obj.optString("profileCacheJson", "").ifEmpty { null },
                        lastUsedAt = obj.optLong("lastUsedAt", 0L),
                    )
                )
            }
            list.sortedByDescending { it.lastUsedAt }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun persistProfiles(context: Context, profiles: List<SavedXboxProfile>) {
        val arr = JSONArray()
        for (p in profiles) {
            val obj = JSONObject().apply {
                put("id", p.id)
                put("gamertag", p.gamertag)
                put("planTitle", p.planTitle ?: "")
                put("tokenStoreJson", p.tokenStoreJson)
                put("profileCacheJson", p.profileCacheJson ?: "")
                put("lastUsedAt", p.lastUsedAt)
            }
            arr.put(obj)
        }
        prefs(context).edit().putString(KEY_PROFILES_JSON, arr.toString()).apply()
    }

    fun syncCurrentAccount(context: Context, status: AccountDisplay? = null) {
        ensureMmkvInitialized(context)
        val tokenRaw = NativeSettingsStore.nativeGetXboxTokenStoreJson()
        if (tokenRaw.isNullOrEmpty()) return
        val store = parseJsonObjectOrNull(tokenRaw) ?: return
        val hasSisu = objOrNull(objOrNull(store, "sisuToken"), "AuthorizationToken") != null
        val hasUser = !stringOrNull(objOrNull(store, "userToken"), "access_token").isNullOrEmpty()
        if (!hasSisu && !hasUser) return

        val profileCacheRaw = NativeSettingsStore.nativeGetXboxProfileCacheJson()
        val profileObj = objOrNull(parseJsonObjectOrNull(profileCacheRaw), "profile")
        val cachedGamertag = stringOrNull(profileObj, "gamertag")
        val gamertag = status?.userName?.takeIf { it.isNotEmpty() }
            ?: cachedGamertag?.takeIf { it.isNotEmpty() }
            ?: "Xbox Account"
        val id = extractProfileId(tokenRaw, gamertag) ?: return
        val plan = status?.planTitle ?: if (stringOrNull(profileObj, "accountTier") == "Gold") {
            context.getString(R.string.XboxGamePassActive)
        } else {
            null
        }

        val current = getSavedProfiles(context).toMutableList()
        val existingIdx = current.indexOfFirst { it.id == id }
        val updated = SavedXboxProfile(
            id = id,
            gamertag = gamertag,
            planTitle = plan,
            tokenStoreJson = tokenRaw,
            profileCacheJson = profileCacheRaw,
            lastUsedAt = if (existingIdx >= 0) current[existingIdx].lastUsedAt else System.currentTimeMillis(),
        )
        if (existingIdx >= 0) {
            current[existingIdx] = updated
        } else {
            current.add(0, updated)
        }
        persistProfiles(context, current)
    }

    fun prepareAddAccount(context: Context) {
        syncCurrentAccount(context)
        clearXcloudSessionData(context)
        writeMmkvString(context, MMKV_TOKEN_STORE, null)
        writeMmkvString(context, MMKV_PROFILE_CACHE, null)
    }

    fun switchToProfile(context: Context, profileId: String): Boolean {
        syncCurrentAccount(context)
        val profiles = getSavedProfiles(context).toMutableList()
        val idx = profiles.indexOfFirst { it.id == profileId }
        if (idx < 0) return false
        val target = profiles[idx]

        clearXcloudSessionData(context)
        writeMmkvString(context, MMKV_TOKEN_STORE, target.tokenStoreJson)
        writeMmkvString(context, MMKV_PROFILE_CACHE, target.profileCacheJson)

        profiles[idx] = target.copy(lastUsedAt = System.currentTimeMillis())
        persistProfiles(context, profiles)
        return true
    }

    fun removeProfile(context: Context, profileId: String) {
        val remaining = getSavedProfiles(context).filterNot { it.id == profileId }
        persistProfiles(context, remaining)
    }

    private fun writeMmkvString(context: Context, key: String, value: String?) {
        ensureMmkvInitialized(context)
        runCatching {
            val mmkv = MMKV.defaultMMKV()
            if (value.isNullOrEmpty()) {
                mmkv.removeValueForKey(key)
            } else {
                mmkv.encode(key, value)
            }
        }
    }
}
