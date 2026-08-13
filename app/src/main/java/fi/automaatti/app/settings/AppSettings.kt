package fi.automaatti.app.settings

import android.content.Context
import java.util.Locale

enum class AppLanguage(val tag: String) {
    AUTOMATIC("auto"),
    FINNISH("fi-FI"),
    ENGLISH("en-GB");

    fun resolved(): AppLanguage = when (this) {
        AUTOMATIC -> if (Locale.getDefault().language.equals("fi", ignoreCase = true)) FINNISH else ENGLISH
        else -> this
    }
}

class AppSettings(context: Context) {
    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var language: AppLanguage
        get() = runCatching {
            AppLanguage.valueOf(preferences.getString(KEY_LANGUAGE, AppLanguage.AUTOMATIC.name)!!)
        }.getOrDefault(AppLanguage.AUTOMATIC)
        set(value) { preferences.edit().putString(KEY_LANGUAGE, value.name).apply() }

    var briefingServerUrl: String
        get() = preferences.getString(KEY_SERVER_URL, "")?.trim().orEmpty().trimEnd('/')
        set(value) { preferences.edit().putString(KEY_SERVER_URL, value.trim().trimEnd('/')).apply() }

    var briefingAccessToken: String
        get() = preferences.getString(KEY_ACCESS_TOKEN, "").orEmpty()
        set(value) { preferences.edit().putString(KEY_ACCESS_TOKEN, value.trim()).apply() }

    val aiBriefingsConfigured: Boolean
        get() = briefingServerUrl.startsWith("https://") && briefingAccessToken.isNotBlank()

    private companion object {
        const val KEY_LANGUAGE = "language"
        const val KEY_SERVER_URL = "briefing_server_url"
        const val KEY_ACCESS_TOKEN = "briefing_access_token"
    }
}
