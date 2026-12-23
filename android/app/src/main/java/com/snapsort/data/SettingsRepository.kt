package com.snapsort.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.snapsort.common.AppLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** The single DataStore file `settings.preferences_pb` in app-private storage (detailed-design 4-2). */
val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** App settings (basic-design 3-3 `Settings`, detailed-design 4-2). Unset values are null. */
data class Settings(
    val targetFolderUri: String? = null,
    val targetFolderName: String? = null,
    val awsRegion: String? = null,
    val bucket: String? = null,
    val basePrefix: String? = null,
    val identityPoolId: String? = null,
    val confidenceThreshold: Float = DEFAULT_THRESHOLD,
    /** Guest identity from Cognito `GetId`; native-only, never sent to JS. */
    val cognitoIdentityId: String? = null,
) {
    /** Everything a batch run needs is set (detailed-design 7-3 `isComplete`). */
    val isComplete: Boolean
        get() = targetFolderUri != null && awsRegion != null && bucket != null && basePrefix != null && identityPoolId != null

    companion object {
        const val DEFAULT_THRESHOLD = 0.50f
    }
}

/** S3 and classification settings saved together from the settings screen (already validated). */
data class S3Settings(
    val awsRegion: String,
    val bucket: String,
    val basePrefix: String,
    val identityPoolId: String,
    val confidenceThreshold: Float,
)

/**
 * Auto-capture choices made on the camera screen (O-05). Kept apart from [Settings]: they are not
 * part of the settings screen's save and never block a batch.
 */
data class AutoCaptureSettings(
    val enabled: Boolean = false,
    val labels: Set<String> = emptySet(),
)

/** Reads and writes [Settings] in DataStore (detailed-design 2-4). */
class SettingsRepository(
    private val store: DataStore<Preferences>,
) {
    val settings: Flow<Settings> = store.data.map { it.toSettings() }

    suspend fun current(): Settings = settings.first()

    /**
     * Saves validated S3 settings. When the identity pool changes, the stored guest identity
     * belongs to the old pool, so it is cleared in the same edit (basic-design 6-3).
     */
    suspend fun saveS3(value: S3Settings) {
        store.edit { p ->
            if (p[Keys.IDENTITY_POOL_ID] != value.identityPoolId) p.remove(Keys.COGNITO_IDENTITY_ID)
            p[Keys.AWS_REGION] = value.awsRegion
            p[Keys.BUCKET] = value.bucket
            p[Keys.BASE_PREFIX] = value.basePrefix
            p[Keys.IDENTITY_POOL_ID] = value.identityPoolId
            p[Keys.CONFIDENCE_THRESHOLD] = value.confidenceThreshold
        }
    }

    suspend fun saveTargetFolder(
        uri: String,
        name: String,
    ) {
        store.edit { p ->
            p[Keys.TARGET_FOLDER_URI] = uri
            p[Keys.TARGET_FOLDER_NAME] = name
        }
    }

    suspend fun saveCognitoIdentityId(id: String) {
        store.edit { it[Keys.COGNITO_IDENTITY_ID] = id }
    }

    suspend fun clearCognitoIdentityId() {
        store.edit { it.remove(Keys.COGNITO_IDENTITY_ID) }
    }

    val autoCapture: Flow<AutoCaptureSettings> =
        store.data.map {
            AutoCaptureSettings(
                enabled = it[Keys.AUTO_CAPTURE_ENABLED] ?: false,
                labels = it[Keys.AUTO_CAPTURE_LABELS] ?: emptySet(),
            )
        }

    suspend fun currentAutoCapture(): AutoCaptureSettings = autoCapture.first()

    /** Saves the camera screen's auto-capture choices; labels are checked by the caller. */
    suspend fun saveAutoCapture(value: AutoCaptureSettings) {
        store.edit { p ->
            p[Keys.AUTO_CAPTURE_ENABLED] = value.enabled
            p[Keys.AUTO_CAPTURE_LABELS] = value.labels
        }
    }

    /** The UI language setting (O-06). An unknown stored value reads as [AppLanguage.AUTO]. */
    val language: Flow<AppLanguage> =
        store.data.map { AppLanguage.fromJs(it[Keys.APP_LANGUAGE]) ?: AppLanguage.AUTO }

    suspend fun currentLanguage(): AppLanguage = language.first()

    suspend fun saveLanguage(value: AppLanguage) {
        store.edit { it[Keys.APP_LANGUAGE] = value.js }
    }

    private fun Preferences.toSettings() =
        Settings(
            targetFolderUri = this[Keys.TARGET_FOLDER_URI],
            targetFolderName = this[Keys.TARGET_FOLDER_NAME],
            awsRegion = this[Keys.AWS_REGION],
            bucket = this[Keys.BUCKET],
            basePrefix = this[Keys.BASE_PREFIX],
            identityPoolId = this[Keys.IDENTITY_POOL_ID],
            confidenceThreshold = this[Keys.CONFIDENCE_THRESHOLD] ?: Settings.DEFAULT_THRESHOLD,
            cognitoIdentityId = this[Keys.COGNITO_IDENTITY_ID],
        )

    /** Key names are fixed by detailed-design 4-2: renaming one loses users' settings. */
    internal object Keys {
        val TARGET_FOLDER_URI = stringPreferencesKey("target_folder_uri")
        val TARGET_FOLDER_NAME = stringPreferencesKey("target_folder_name")
        val AWS_REGION = stringPreferencesKey("aws_region")
        val BUCKET = stringPreferencesKey("bucket")
        val BASE_PREFIX = stringPreferencesKey("base_prefix")
        val IDENTITY_POOL_ID = stringPreferencesKey("identity_pool_id")
        val CONFIDENCE_THRESHOLD = floatPreferencesKey("confidence_threshold")
        val COGNITO_IDENTITY_ID = stringPreferencesKey("cognito_identity_id")
        val AUTO_CAPTURE_ENABLED = booleanPreferencesKey("auto_capture_enabled")
        val AUTO_CAPTURE_LABELS = stringSetPreferencesKey("auto_capture_labels")
        val APP_LANGUAGE = stringPreferencesKey("app_language")
    }
}
