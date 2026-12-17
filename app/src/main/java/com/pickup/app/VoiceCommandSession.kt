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
                        .filter { it.isNotBlank() }
                    val decisions = alternatives.map(::classify)
                    val actions = decisions.filterNotNull()
                        .distinctBy { Triple(it.action, it.message, it.minutes) }
                    // Every recognizer alternative must agree; one unclear or conflicting result cancels the action.
                    complete(if (decisions.isNotEmpty() && decisions.all { it != null } && actions.size == 1) actions.first() else null)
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

        // Explicit, short negative commands are safe. Longer negated phrases remain unclear.
        if (text in setOf("no", "no thanks", "decline", "reject", "hang up", "end the call",
                "don't answer", "do not answer", "मना करें", "मना करो", "nahi", "nahin", "नहीं", "नही", "काटो",
                "వద్దు", "కాదు", "లేదు", "కట్", "ಬೇಡ", "ಇಲ್ಲ", "ಕಟ್", "வேண்டாம்", "இல்லை", "கட்"))
            return Decision("DECLINE", null, null)
        if (Regex("\\b(not|never|don't|dont|do not|can't|cannot)\\b").containsMatchIn(text)) return null

        if (Regex("^(please )?(answer|accept|pick up|pickup|yes|yeah|yep|yup|okay|ok)( the call)?( please)?$").matches(text) ||
            text in setOf("yes please", "please answer", "हाँ", "हां", "हाँ उठाओ", "हां उठाओ", "उठाओ", "उठा लो",
                "అవును", "ఎత్తు", "తీసుకో", "ಹೌದು", "ಎತ್ತು", "ஆம்", "எடு"))
            return Decision("ANSWER", null, null)

        if (text == "meeting" || Regex("^(i am |i'm )?(in a )?meeting( right now)?$").matches(text) ||
            listOf("मीटिंग", "మీటింగ్", "ಮೀಟಿಂಗ್", "கூட்டம்").any { it in text })
            return Decision("MEETING", null, null)

        if (text == "driving" || Regex("^(i am |i'm )?(currently )?driving$").matches(text) ||
            listOf("ड्राइविंग", "ड्राइव", "డ్రైవింగ్", "డ్రైవ్", "ಡ್ರೈವಿಂಗ್", "ಡ್ರೈವ್", "ட்ரைவிங்", "ட்ரைவ்", "வண்டி").any { it in text })
            return Decision("DRIVING", null, null)

        val minutes = Actions.parseMinutes(text)
        if (text == "later" || text.contains("later") || text == "call back" ||
            listOf("बाद में", "बाद", "తర్వాత", "తరువాత", "ನಂತರ", "பிறகு", "அப்புறம்").any { it in text } ||
            (minutes != null && (text.contains("call") || text.contains("back"))))
            return Decision("LATER", null, minutes)

        if (text == "who is it" || text == "who is this" || text == "who's calling" || text == "ask who it is" ||
            listOf("कौन", "कौन है", "ఎవరు", "ఎవరు కాల్ చేస్తున్నారు", "ಯಾರು", "யார்").any { it in text })
            return Decision("ASK", null, null)

        val custom = Regex("^(tell (him|her|them|the caller)|text)( that)? (.+)$").find(text)
        if (custom != null) return Decision("CUSTOM", custom.groupValues[4].replaceFirstChar { it.uppercase() }, null)

        return null
    }
}
