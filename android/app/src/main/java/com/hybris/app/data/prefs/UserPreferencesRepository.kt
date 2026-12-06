package com.hybris.app.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.hybris.app.model.AudioQuality
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "hybris_prefs")

data class UserSettings(
    val audioQuality: AudioQuality = AudioQuality.HIGH,
    val wifiOnlyHighResCovers: Boolean = true,
    /** Spazio massimo della cache audio, uno dei [CACHE_STOPS_MB]. 0 = solo streaming in RAM. */
    val cacheLimitMb: Int = DEFAULT_CACHE_MB,
    /** Riprendere da sola quando finisce un video, un vocale o una chiamata di un'altra app. */
    val resumeAfterInterruption: Boolean = true,
    /** Normalizzazione del volume col volume percepito di YouTube (accesa di base, come YouTube Music). */
    val normalize: Boolean = true,
    /** Equalizzatore acceso e guadagni delle 10 bande in dB (AudioFx.BANDS). */
    val eqOn: Boolean = false,
    val eqGains: List<Float> = List(10) { 0f },
    /** Crossfade in secondi, uno di AudioFx.CROSSFADE_STEPS (0 = spento). */
    val crossfadeS: Int = 0,
    /** Velocità di riproduzione, una di [com.hybris.app.player.PlaybackSpeed.STEPS] (gratis). */
    val speed: Float = 1f,
    /** Chiudendo l'app dalle app recenti la musica si ferma (spenta di base: continua a suonare). */
    val stopOnTaskRemoved: Boolean = false
) {
    companion object {
        const val DEFAULT_CACHE_MB = 100
        const val MIN_CACHE_MB = 0
        const val MAX_CACHE_MB = 2048

        /**
         * Valori del cursore: fitti in basso (dove conta ogni MB) e larghi in alto. 0 = niente
         * disco, l'audio passa solo dalla RAM; 100 è il predefinito; 2048 = 2 GB.
         */
        val CACHE_STOPS_MB = listOf(0, 50, 100, 150, 200, 250, 300, 400, 500, 600, 700, 800, 900, 1000, 1200, 1400, 1600, 1800, 2048)

        /** Il valore valido più vicino (a parità, il più piccolo): anche quelli salvati dalle versioni vecchie. */
        fun clampCache(mb: Int): Int {
            val c = mb.coerceIn(MIN_CACHE_MB, MAX_CACHE_MB)
            return CACHE_STOPS_MB.minBy { kotlin.math.abs(it - c) }
        }

        fun cacheStopIndex(mb: Int): Int = CACHE_STOPS_MB.indexOf(clampCache(mb))
    }
}

class UserPreferencesRepository(private val context: Context) {

    private val keyQuality = stringPreferencesKey("audio_quality")
    private val keyWifiCovers = booleanPreferencesKey("wifi_only_high_res_covers")
    private val keyCacheMb = intPreferencesKey("cache_limit_mb")
    private val keyResumeAfterInterruption = booleanPreferencesKey("resume_after_interruption")
    private val keyNormalize = booleanPreferencesKey("normalize")
    private val keyEqOn = booleanPreferencesKey("eq_on")
    private val keyEqGains = stringPreferencesKey("eq_gains")
    private val keyCrossfade = intPreferencesKey("crossfade_s")
    private val keySpeed = androidx.datastore.preferences.core.floatPreferencesKey("playback_speed")
    private val keyStopOnTaskRemoved = booleanPreferencesKey("stop_on_task_removed")

    val settingsFlow: Flow<UserSettings> = context.dataStore.data.map { prefs ->
        // Predefinita: Alta qualità. "Bilanciato" (fino alla 1.08) diventa Alta qualità.
        val quality = AudioQuality.parse(prefs[keyQuality]) ?: AudioQuality.HIGH
        UserSettings(
            audioQuality = quality,
            wifiOnlyHighResCovers = prefs[keyWifiCovers] ?: true,
            cacheLimitMb = UserSettings.clampCache(prefs[keyCacheMb] ?: UserSettings.DEFAULT_CACHE_MB),
            resumeAfterInterruption = prefs[keyResumeAfterInterruption] ?: true,
            normalize = prefs[keyNormalize] ?: true,
            eqOn = prefs[keyEqOn] ?: false,
            eqGains = com.hybris.app.player.AudioFx.gainsFrom(prefs[keyEqGains]),
            crossfadeS = (prefs[keyCrossfade] ?: 0).let { s -> if (s in com.hybris.app.player.AudioFx.CROSSFADE_STEPS) s else 0 },
            speed = com.hybris.app.player.PlaybackSpeed.clamp(prefs[keySpeed] ?: 1f),
            stopOnTaskRemoved = prefs[keyStopOnTaskRemoved] ?: false
        )
    }

    suspend fun getCurrentQuality(): AudioQuality = settingsFlow.first().audioQuality

    suspend fun setAudioQuality(quality: AudioQuality) {
        context.dataStore.edit { it[keyQuality] = quality.name }
    }

    suspend fun setCacheLimitMb(mb: Int) {
        context.dataStore.edit { it[keyCacheMb] = UserSettings.clampCache(mb) }
    }

    suspend fun setResumeAfterInterruption(enabled: Boolean) {
        context.dataStore.edit { it[keyResumeAfterInterruption] = enabled }
    }

    suspend fun setStopOnTaskRemoved(enabled: Boolean) {
        context.dataStore.edit { it[keyStopOnTaskRemoved] = enabled }
    }

    suspend fun setNormalize(enabled: Boolean) {
        context.dataStore.edit { it[keyNormalize] = enabled }
    }

    suspend fun setEqOn(enabled: Boolean) {
        context.dataStore.edit { it[keyEqOn] = enabled }
    }

    /** Guadagni delle bande; [on] accende o spegne insieme l'equalizzatore (null = lascia com'è). */
    suspend fun setEqGains(gains: List<Float>, on: Boolean? = null) {
        context.dataStore.edit {
            it[keyEqGains] = gains.joinToString(",")
            if (on != null) it[keyEqOn] = on
        }
    }

    suspend fun setSpeed(speed: Float) {
        context.dataStore.edit { it[keySpeed] = com.hybris.app.player.PlaybackSpeed.clamp(speed) }
    }

    suspend fun setCrossfade(seconds: Int) {
        context.dataStore.edit { it[keyCrossfade] = seconds }
    }

    suspend fun setWifiOnlyHighResCovers(enabled: Boolean) {
        context.dataStore.edit { it[keyWifiCovers] = enabled }
    }
}
