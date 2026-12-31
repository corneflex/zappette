package fr.zappette.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.WindowManager
import org.json.JSONObject
import java.util.Locale

/**
 * Oreille et voix de la conversation mains libres. Tout se fait sur le fil principal, avec la reconnaissance et la voix du téléphone.
 * [emit] reçoit « partial », « level », « heard », « silence », « spoken » ou « error ».
 */
class Voice(private val activity: Activity, private val emit: (JSONObject) -> Unit) {
    private var ear: SpeechRecognizer? = null
    private var mouth: TextToSpeech? = null
    private var ready = false
    private var waiting: String? = null
    /** Change à chaque tour : une réponse tardive d'un tour précédent ne compte plus. */
    private var turn = 0
    private var levelAt = 0L

    private fun send(what: String, text: String = "") = emit(JSONObject().put("what", what).put("text", text))

    fun listen() {
        hush()
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) return send("error", "Aucune reconnaissance vocale n'est installée sur ce téléphone.")
        val mine = ++turn
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ear?.destroy()
        ear = SpeechRecognizer.createSpeechRecognizer(activity).apply {
            setRecognitionListener(object : RecognitionListener {
                private fun best(results: Bundle?) = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                override fun onPartialResults(results: Bundle?) { if (mine == turn) best(results).let { if (it.isNotEmpty()) send("partial", it) } }
                override fun onResults(results: Bundle?) { if (mine == turn) best(results).let { if (it.isEmpty()) send("silence") else send("heard", it) } }
                override fun onRmsChanged(level: Float) {
                    val now = System.currentTimeMillis()
                    if (mine != turn || now - levelAt < 90) return
                    levelAt = now
                    emit(JSONObject().put("what", "level").put("level", ((level + 2) / 12).coerceIn(0f, 1f).toDouble()))
                }
                override fun onError(error: Int) {
                    if (mine != turn) return
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> send("silence")
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> send("error", "Le micro n'est pas autorisé pour Zappette ou pour la dictée du téléphone.")
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> send("error", "La reconnaissance vocale a besoin d'internet.")
                        else -> send("error", "La reconnaissance vocale s'est arrêtée (erreur $error).")
                    }
                }
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(type: Int, params: Bundle?) = Unit
            })
            startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
            )
        }
    }

    fun say(text: String) {
        turn++
        ear?.cancel()
        if (mouth == null) {
            waiting = text
            // Sans moteur vocal, Android répond avant même la fin de la création : on passe toujours par la file d'attente.
            mouth = TextToSpeech(activity) { status -> Handler(Looper.getMainLooper()).post { opened(status == TextToSpeech.SUCCESS) } }
        } else if (ready) speak(text) else waiting = text
    }

    private fun opened(works: Boolean) {
        val voice = mouth ?: return
        ready = works && voice.setLanguage(Locale.FRANCE) >= TextToSpeech.LANG_AVAILABLE
        val text = waiting
        waiting = null
        if (!ready) {
            voice.shutdown()
            mouth = null
            if (text != null) send("error", "Aucune voix française n'est installée. Ajoute-la dans Paramètres > Synthèse vocale.")
            return
        }
        voice.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            private fun done(id: String?) = activity.runOnUiThread { if (id == turn.toString()) send("spoken") }
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) = done(id)
            @Deprecated("Demandé par Android")
            override fun onError(id: String?) = done(id)
        })
        if (text != null) speak(text)
    }

    private fun speak(text: String) {
        if (mouth?.speak(text, TextToSpeech.QUEUE_FLUSH, null, turn.toString()) != TextToSpeech.SUCCESS) send("spoken")
    }

    /** Se tait et n'écoute plus, sans finir la conversation. */
    fun hush() {
        turn++
        waiting = null
        ear?.cancel()
        mouth?.stop()
    }

    fun stop() {
        hush()
        ear?.destroy()
        ear = null
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    fun close() {
        stop()
        mouth?.shutdown()
        mouth = null
        ready = false
    }
}
