package com.pickup.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * One-shot, opt-in command capture after the caller announcement.
 * Ambiguous or conflicting recognition alternatives never trigger a call action.
 */
class VoiceCommandSession(
    private val context: Context,
    private val languageTag: String,
    private val onDecision: (Decision) -> Unit,
    private val onUnclear: () -> Unit
) {
    private var recognizer: SpeechRecognizer? = null
    private var completed = false

    fun start() {
        if (completed) return
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            complete(null)
            return
        }
        try {
            val speech = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = speech
            speech.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    val alternatives = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        .orEmpty()
                        .mapNotNull(::classify)
                    val actions = alternatives.distinctBy { Triple(it.action, it.message, it.minutes) }
                    complete(if (actions.size == 1) actions.first() else null)
                }

                override fun onError(error: Int) { complete(null) }
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, Net.offline(context))
                .putStringArrayListExtra(
                    "android.speech.extra.BIASING_STRINGS",
                    arrayListOf("answer", "decline", "later", "call later", "meeting", "driving", "who is it")
                )
            if (languageTag.isNotBlank()) request.putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            speech.startListening(request)
        } catch (_: Exception) {
            complete(null)
        }
    }

    fun stop() {
        completed = true
        releaseRecognizer()
    }

    private fun complete(decision: Decision?) {
        if (completed) return
        completed = true
        releaseRecognizer()
        if (decision == null) onUnclear() else onDecision(decision)
    }

    private fun releaseRecognizer() {
        val current = recognizer ?: return
        recognizer = null
        try { current.cancel() } catch (_: Exception) {}
        try { current.destroy() } catch (_: Exception) {}
    }

    private fun classify(raw: String): Decision? {
        val text = raw.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}\\s']"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (text.isBlank()) return null

        // A negated or self-contradictory phrase is deliberately treated as unclear.
        if (Regex("\\b(not|never|don't|dont|do not|can't|cannot)\\b").containsMatchIn(text)) return null

        if (Regex("^(please )?(answer|accept|pick up|pickup|yes|yeah|yep|yup|okay|ok)( the call)?( please)?$").matches(text))
            return Decision("ANSWER", null, null)

        if (Regex("^(please )?(decline|reject|hang up|end the call|no|no thanks)( please)?$").matches(text))
            return Decision("DECLINE", null, null)

        if (Regex("^(i am |i'm )?(in a )?meeting( right now)?$").matches(text) || text == "meeting")
            return Decision("MEETING", null, null)

        if (Regex("^(i am |i'm )?(currently )?driving$").matches(text) || text == "driving")
            return Decision("DRIVING", null, null)

        if (Regex("^(call me )?(later|back later)$").matches(text) || text == "later" || text == "call back")
            return Decision("LATER", null, Actions.parseMinutes(text))

        if (text == "who is it" || text == "who is this" || text == "who's calling" || text == "ask who it is")
            return Decision("ASK", null, null)

        val custom = Regex("^(tell (him|her|them|the caller)|text)( that)? (.+)$").find(text)
        if (custom != null) return Decision("CUSTOM", custom.groupValues[4].replaceFirstChar { it.uppercase() }, null)

        return null
    }
}
