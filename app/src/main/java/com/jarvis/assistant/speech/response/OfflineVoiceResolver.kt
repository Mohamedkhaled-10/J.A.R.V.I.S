package com.jarvis.assistant.speech.response

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/**
 * Inspects installed Android [Voice] entries and strictly accepts ONLY local, offline,
 * English (US) voices with `isNetworkConnectionRequired == false`.
 *
 * Never selects a network-required voice or blindly falls back to the device default voice.
 */
object OfflineVoiceResolver {

    const val FEATURE_NOT_INSTALLED = TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED

    data class VoiceCandidate(
        val id: String,
        val localeLanguage: String,
        val localeCountry: String,
        val networkConnectionRequired: Boolean,
        val features: Set<String>,
        val quality: Int = 0,
        val latency: Int = 0,
    )

    fun fromAndroidVoice(voice: Voice): VoiceCandidate = VoiceCandidate(
        id = voice.name,
        localeLanguage = voice.locale?.language.orEmpty(),
        localeCountry = voice.locale?.country.orEmpty(),
        networkConnectionRequired = voice.isNetworkConnectionRequired,
        features = voice.features.orEmpty(),
        quality = voice.quality,
        latency = voice.latency,
    )

    fun isEligibleOfflineEnglishUs(candidate: VoiceCandidate): Boolean {
        if (candidate.networkConnectionRequired) return false
        if (!candidate.localeLanguage.equals(Locale.US.language, ignoreCase = true)) return false
        if (!candidate.localeCountry.equals(Locale.US.country, ignoreCase = true)) return false
        if (candidate.features.contains(FEATURE_NOT_INSTALLED)) return false
        return candidate.id.isNotBlank()
    }

    fun filterEligible(candidates: Collection<VoiceCandidate>): List<OfflineVoiceInfo> =
        candidates
            .filter(::isEligibleOfflineEnglishUs)
            .sortedWith(compareByDescending<VoiceCandidate> { it.quality }.thenBy { it.latency }.thenBy { it.id })
            .map { c ->
                OfflineVoiceInfo(
                    id = c.id,
                    displayName = formatVoiceDisplayName(c.id),
                    localeTag = "${c.localeLanguage}-${c.localeCountry}",
                    networkConnectionRequired = false,
                    quality = c.quality,
                    latency = c.latency,
                )
            }

    fun resolvePreferred(
        candidates: Collection<VoiceCandidate>,
        preferredVoiceId: String?,
    ): OfflineVoiceInfo? {
        val eligible = filterEligible(candidates)
        if (eligible.isEmpty()) return null
        if (!preferredVoiceId.isNullOrBlank()) {
            eligible.firstOrNull { it.id == preferredVoiceId }?.let { return it }
        }
        return eligible.first()
    }

    private fun formatVoiceDisplayName(voiceId: String): String =
        voiceId
            .replace("-local", " (Offline)")
            .replace("_", " ")
            .trim()
}
