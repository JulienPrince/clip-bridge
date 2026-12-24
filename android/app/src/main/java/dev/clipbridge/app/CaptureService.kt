package dev.clipbridge.app

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import kotlin.concurrent.thread

/** Repère une copie, puis prend le focus un court instant pour lire le presse-papiers. */
class CaptureService : AccessibilityService() {
    private lateinit var store: PairingStore
    private val main = Handler(Looper.getMainLooper())
    private var keyboards = emptySet<String>()
    private var foreground: String? = null
    private var reader: View? = null
    private var lastTimestamp = 0L
    private val capture = Runnable { capture(2) }
    private var previewUntil = 0L
    private var readerRemovedAt = 0L

    override fun onServiceConnected() {
        store = PairingStore(this)
        keyboards = getSystemService(InputMethodManager::class.java).enabledInputMethodList.map { it.packageName }.toSet()
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        main.removeCallbacksAndMessages(null)
        removeReader()
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val source = event.packageName?.toString() ?: return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && source !in keyboards && source !in SYSTEM && source != packageName) foreground = source
        if (!::store.isInitialized || !store.sendEnabled || !BridgeService.isRunning) return
        val labels = event.text + event.contentDescription
        val now = SystemClock.uptimeMillis()
        val copied = when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED ->
                // L'aperçu du système reste affiché et se met à jour sans prévenir : pendant ce temps, tout appui peut être une copie.
                now < previewUntil || labels.any(CopySignals::isCopyButton)
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> source == SYSTEM_UI && isClipboardPreview(event)
            else -> labels.any(CopySignals::isConfirmation)
        }
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "type=${event.eventType} de=$source classe=${event.className} textes=${event.text.size} pane=${event.contentChangeTypes} copie=$copied")
        }
        if (!copied) return
        if (event.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED) previewUntil = now + PREVIEW_MS
        if (!mayCapture(tapped = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED)) return
        main.removeCallbacks(capture)
        main.postDelayed(capture, 250)
    }

    private fun mayCapture(tapped: Boolean): Boolean {
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) return false
        // Une copie reçue du Mac fait aussi apparaître l'aperçu du système. Un appui, lui, vient de l'utilisateur :
        // il compte même juste après une réception, et l'étiquette de la copie évite de la renvoyer au Mac.
        if (!tapped && BridgeService.justPasted()) return false
        val app = foreground
        return app != null && !store.isExcluded(app)
    }

    /**
     * L'aperçu que le système affiche après chaque copie (constaté sur Pixel, Android 17) : une fenêtre simple de
     * System UI, sans indicateur de panneau. D'autres fenêtres peuvent y ressembler : la date de la copie tranche ensuite.
     */
    private fun isClipboardPreview(event: AccessibilityEvent) =
        event.contentChangeTypes == 0 && event.className == "android.widget.FrameLayout" && event.text.size <= 3 &&
            // Retirer notre fenêtre de lecture peut faire réagir System UI : sans ce délai, on tournerait en boucle.
            SystemClock.uptimeMillis() - readerRemovedAt > 300

    private fun capture(attempts: Int) {
        if (reader != null) return
        val windows = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val view = object : View(this) {
            override fun onWindowFocusChanged(hasFocus: Boolean) {
                if (hasFocus) post { if (reader === this) finish(attempts) }
            }
        }
        val params = WindowManager.LayoutParams(
            1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // Garde le clavier ouvert et laisse passer les touches de l'utilisateur.
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT)
        reader = view
        runCatching { windows.addView(view, params) }.onFailure { Log.w(TAG, "Fenêtre refusée : ${it.javaClass.simpleName}"); reader = null; return }
        main.postDelayed({ if (reader === view) { Log.w(TAG, "Focus non obtenu"); removeReader() } }, 1_000)
    }

    private fun finish(attempts: Int) {
        val result = runCatching { ClipReader.read(this, MAX_AGE_MS, store.images) }.getOrDefault(ClipReader.Result.Nothing)
        removeReader()
        Log.d(TAG, "Lecture : ${result.javaClass.simpleName}, essais restants ${attempts - 1}")
        when (result) {
            is ClipReader.Result.Text ->
                if (result.timestamp != lastTimestamp) {
                    lastTimestamp = result.timestamp
                    previewUntil = SystemClock.uptimeMillis() + PREVIEW_MS
                    BridgeService.offer(result.text)
                    Log.i(TAG, "Copie envoyée (${result.text.length} caractères)")
                } else if (attempts > 1) main.postDelayed({ capture(attempts - 1) }, 400) // L'appli n'a peut-être pas fini d'écrire.
            is ClipReader.Result.Image ->
                if (result.timestamp != lastTimestamp) {
                    lastTimestamp = result.timestamp
                    previewUntil = SystemClock.uptimeMillis() + PREVIEW_MS
                    sendImage(result.uri)
                } else if (attempts > 1) main.postDelayed({ capture(attempts - 1) }, 400)
            ClipReader.Result.Sensitive -> { previewUntil = SystemClock.uptimeMillis() + PREVIEW_MS; Log.i(TAG, "Copie sensible ignorée") }
            ClipReader.Result.Stale -> if (attempts > 1) main.postDelayed({ capture(attempts - 1) }, 400)
            else -> Log.i(TAG, "Rien à envoyer")
        }
    }

    private fun sendImage(uri: android.net.Uri) {
        val timestamp = lastTimestamp
        thread(name = "clip-bridge-image") {
            val loaded = runCatching { Images.load(this, uri) }
            main.post {
                loaded.onSuccess { (data, format) ->
                    // Une copie plus récente est peut-être déjà partie.
                    if (timestamp == lastTimestamp) { BridgeService.offer(data, format); Log.i(TAG, "Image envoyée (${data.size} octets)") }
                }.onFailure {
                    Log.w(TAG, "Image non envoyée : ${it.javaClass.simpleName}")
                    if (it is Images.TooLarge) Toast.makeText(this, "clip-bridge : image trop lourde (10 Mo au plus)", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun removeReader() {
        readerRemovedAt = SystemClock.uptimeMillis()
        reader?.let { view -> runCatching { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeViewImmediate(view) } }
        reader = null
    }

    companion object {
        private const val TAG = "clip-bridge"
        private const val MAX_AGE_MS = 4_000L
        private const val PREVIEW_MS = 10_000L
        private const val SYSTEM_UI = "com.android.systemui"
        private val SYSTEM = setOf(SYSTEM_UI, "android")
    }
}
