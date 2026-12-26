package io.github.titandrive.otterdo

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.util.Locale

/**
 * What has been heard: phrases that are settled, and the one still being spoken. A recogniser that
 * listens on through a pause may begin its text again after it, saying nothing: "go to the store",
 * then "and", "and bagels". What stood before is then kept as a stretch of its own ([stretches]).
 */
class Heard {
    private val settled = ArrayList<String>()
    /** Of the phrase being spoken: what the recogniser has let go of. */
    private val stretches = ArrayList<String>()
    private var going = ""
    private var last = 0L

    private fun split(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotEmpty() }

    /** Whether [words] tell the whole phrase again, the [stretches] and all. */
    private fun whole(words: String): Boolean {
        if (stretches.isEmpty()) return false
        val w = split(words)
        val first = split(stretches[0])
        if (w.size * 10 < stretches.sumOf { split(it).size } * 7) return false
        val opening = w.take(first.size + 2).toSet()
        return first.count { it in opening } * 10 >= first.size * 6
    }

    /** Whether [words] begin anew rather than carry on, or mend, what is [going]; [gap] ms after it. */
    private fun anew(words: String, gap: Long): Boolean {
        val a = split(going)
        val b = split(words)
        if (a.isEmpty() || b.isEmpty()) return false
        // Mending changes a word or two; it does not take half of the phrase away.
        if (a.size >= 3 && b.size * 2 <= a.size) return true
        return gap > 700 && a[0] != b[0] && a.none { it in b }
    }

    /** The phrase so far, at [now] ms. True when it began anew. */
    fun partial(words: String, now: Long): Boolean {
        val w = words.trim()
        if (w.isEmpty()) return false
        val gap = now - last
        last = now
        if (whole(w)) stretches.clear()
        else if (anew(w, gap)) {
            stretches.add(going)
            going = w
            return true
        }
        going = w
        return false
    }

    /** The phrase ended as [words]; without any, what was last heard of it stands, so nothing said is lost. */
    fun settle(words: String?) {
        val w = words?.trim().orEmpty()
        if (w.isNotEmpty()) {
            if (whole(w)) stretches.clear()
            // Only its last words, told as if they were all.
            else if (anew(w, 0)) stretches.add(going)
            going = w
        }
        settled.addAll(stretches)
        if (going.isNotEmpty()) settled.add(going)
        stretches.clear()
        going = ""
    }

    /** What will not change any more: all but the stretch being spoken. */
    val firm: String get() = (settled + stretches).joinToString(" ")

    val text: String get() = (settled + stretches + going).filter { it.isNotEmpty() }.joinToString(" ")
}

/**
 * Android's speech recogniser, kept listening. It is made for one phrase and ends at a pause, so
 * each time it does it is started again until [finish] or [close]. The one that works on the phone
 * alone is used when the phone has it for the language, else the phone's usual service.
 */
class Listener(
    private val context: Context,
    /** The words so far, whenever they change. */
    private val onText: (String) -> Unit,
    /** How loud it is, 0 to 1. */
    private val onLevel: (Float) -> Unit,
    /** It stopped by itself: with why, or null after a long silence. */
    private val onStop: (String?) -> Unit,
) : RecognitionListener {
    private val main = Handler(Looper.getMainLooper())
    private var heard = Heard()
    private var recognizer: SpeechRecognizer? = null
    private var local = false
    private var running = false
    private var finishing: ((String) -> Unit)? = null
    private var lastHeard = 0L
    /** As last put in the log. */
    private var noted = ""
    /** Failures in a row, without a word in between. */
    private var failures = 0
    private val again = Runnable { listen() }
    private val giveUp = Runnable { done() }

    /** [Heard.firm]. */
    val firm: String get() = heard.firm

    fun start() {
        heard = Heard()
        running = true
        failures = 0
        lastHeard = SystemClock.elapsedRealtime()
        local = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        if (!local && !SpeechRecognizer.isRecognitionAvailable(context)) return stop("This phone has no speech recognition turned on.")
        make()
        listen()
    }

    private fun make() {
        recognizer?.destroy()
        recognizer = (if (local && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context))
            .also { it.setRecognitionListener(this) }
        Log.i(TAG, "yapper: listening " + if (local) "on the phone" else "through the phone's speech service")
        note("recogniser", "on_phone" to local)
    }

    private fun note(what: String, vararg facts: Pair<String, Any?>) = YapLog.put(context, what, *facts)

    private fun listen() {
        if (!running || finishing != null) return
        note("listen")
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            // A wish some services follow: hold on through a pause for thought.
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 5_000)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 5_000)
        try {
            recognizer?.startListening(intent)
        } catch (e: SecurityException) {
            stop("The microphone is not allowed for this app.")
        }
    }

    /** Stops listening and hands over all that was heard, once the last phrase is settled or a moment has passed. */
    fun finish(done: (String) -> Unit) {
        if (finishing != null) return
        finishing = done
        main.removeCallbacks(again)
        if (!running) return done()
        recognizer?.stopListening()
        main.postDelayed(giveUp, 800)
    }

    private fun done() {
        val then = finishing ?: return
        heard.settle(null)
        val text = heard.text
        note("finished", "words" to text)
        close()
        then(text)
    }

    private fun stop(why: String?) {
        heard.settle(null)
        note("stopped by itself", "why" to (why ?: "silence"), "words" to heard.text)
        onText(heard.text)
        close()
        onStop(why)
    }

    fun close() {
        running = false
        finishing = null
        main.removeCallbacks(again)
        main.removeCallbacks(giveUp)
        recognizer?.destroy()
        recognizer = null
    }

    /** A phrase is over: on to the next, or finish. */
    private fun next(wait: Long) {
        onText(heard.text)
        when {
            finishing != null -> done()
            !running -> {}
            // Nobody is speaking: the microphone is not left on.
            SystemClock.elapsedRealtime() - lastHeard > SILENCE_MS -> stop(null)
            else -> {
                main.removeCallbacks(again)
                main.postDelayed(again, wait)
            }
        }
    }

    private fun words(b: Bundle?): String? = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    override fun onPartialResults(partialResults: Bundle?) {
        if (!running) return
        val w = words(partialResults)?.takeIf { it.isNotBlank() } ?: return
        lastHeard = SystemClock.elapsedRealtime()
        failures = 0
        // Not what was said, only that it happened.
        val anew = heard.partial(w, lastHeard)
        if (anew) Log.i(TAG, "yapper: the recogniser began anew; earlier words kept")
        if (w != noted) note("hears", "words" to w, "anew" to anew.takeIf { it })
        noted = w
        onText(heard.text)
    }

    override fun onResults(results: Bundle?) {
        if (!running) return
        val w = words(results)
        note("phrase", "words" to w.orEmpty())
        if (!w.isNullOrBlank()) {
            lastHeard = SystemClock.elapsedRealtime()
            failures = 0
        }
        heard.settle(w)
        next(0)
    }

    override fun onError(error: Int) {
        if (!running) return
        note("recogniser error", "code" to error)
        heard.settle(null)
        if (finishing != null) return done()
        when (error) {
            // Only a pause.
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> next(50)
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> stop("The microphone is not allowed for this app.")
            else -> {
                Log.i(TAG, "yapper: recogniser error $error")
                failures++
                when {
                    // The language is not on the phone, or its own recogniser does not work: the usual service instead.
                    local && (error == LANGUAGE_NOT_SUPPORTED || error == LANGUAGE_UNAVAILABLE || failures > 2) && SpeechRecognizer.isRecognitionAvailable(context) -> {
                        local = false
                        failures = 0
                        make()
                        next(50)
                    }
                    failures > 4 -> stop(if (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) "Speech recognition needs a network here." else "Speech recognition stopped working (error $error).")
                    else -> {
                        make()
                        next(300L * failures)
                    }
                }
            }
        }
    }

    override fun onRmsChanged(rmsdB: Float) {
        if (running) onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
    }

    override fun onReadyForSpeech(params: Bundle?) = note("ready")
    override fun onBeginningOfSpeech() = note("speech begins")
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() = note("speech ends")
    override fun onEvent(eventType: Int, params: Bundle?) {}

    private companion object {
        const val TAG = "Otterdo"
        const val SILENCE_MS = 45_000L
        // SpeechRecognizer's own names for these came with Android 12.
        const val LANGUAGE_NOT_SUPPORTED = 12
        const val LANGUAGE_UNAVAILABLE = 13
    }
}
