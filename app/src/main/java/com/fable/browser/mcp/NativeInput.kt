package com.fable.browser.mcp

import android.os.SystemClock
import android.view.*
import android.view.inputmethod.EditorInfo
import android.text.InputType
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlinx.coroutines.*
import com.fable.browser.ui.browser.GeckoCaptureHandle
import com.fable.browser.ui.browser.BrowserViewModel
import com.fable.browser.engine.BrowserTab

internal class Page(val vm: BrowserViewModel, val tab: BrowserTab, val capture: GeckoCaptureHandle) {
    fun view(): View? = if (capture.hybridActive) capture.blinkView else capture.view
    fun permitted() = vm.findQuery.value == null && vm.prompt.value == null && vm.contextMenu.value == null && !vm.omniboxFocused.value && !vm.showDisclosure.value &&
        !tab.isIncognito && !tab.isSuper && vm.activeTabId.value == tab.id && !vm.isIncognito.value &&
        !tab.isLoading.value && tab.interstitial.value == null && LiveSpec.publicPage(tab.url.value) &&
        tab.isHybridBlink.value == capture.hybridActive && if (capture.hybridActive) {
            val w = capture.blinkView
            w != null && w === tab.retainedBlinkView && w.url == tab.url.value
        } else capture.view?.session === tab.session
    fun target(): Target {
        val v = view() ?: throw DustProblem("Open an ordinary HTTPS page first.")
        return Target(this,v,tab.url.value,v.width,v.height).also { it.guard() }
    }
}
internal class Target(val page: Page, val view: View, val location: String, val w: Int, val h: Int) {
    fun guard() {
        if (page.view() !== view || page.tab.url.value != location || !page.permitted() || !view.isShown || !view.isAttachedToWindow ||
            !view.hasWindowFocus() || w < 2 || h < 2 || view.width != w || view.height != h)
            throw DustProblem("Target unavailable or changed. Review the current tab and try again.")
    }
    val engine get() = if (view is WebView) "Blink" else "Gecko"
    fun labels(): String {
        guard()
        val out = StringBuilder("$engine $w × $h. Normalized centers:\n")
        val queue = ArrayDeque<AccessibilityNodeInfo>(); val origin = IntArray(2); view.getLocationOnScreen(origin)
        val provider = view.accessibilityNodeProvider
        val root = provider?.createAccessibilityNodeInfo(View.NO_ID) ?: view.createAccessibilityNodeInfo() ?: throw DustProblem("This tab has no accessible surface.")
        queue.add(root)
        var budget = 80
        val start = SystemClock.uptimeMillis()
        while (queue.isNotEmpty() && budget-- > 0 && SystemClock.uptimeMillis()-start < 28) {
            val node = queue.removeFirst()
            if (node.isPassword) throw DustProblem("Password field detected. Control disabled.")
            if (node.isVisibleToUser && !node.isEditable && node.isClickable) {
                val text = (node.contentDescription ?: node.text)?.toString()?.take(60)?.replace(Regex("[\\p{Cntrl}]"), " ").orEmpty()
                if (text.contains(Regex("(?i)(sign in|log in|password|payment|credit card|one.time code)"))) throw DustProblem("Sensitive page. Control disabled.")
                val r = Rect(); node.getBoundsInScreen(r); r.offset(-origin[0],-origin[1])
                if (text.isNotBlank() && r.intersect(0,0,w,h) && out.length < 1200)
                    out.append("${LiveSpec.normalized(r.centerX(),w)},${LiveSpec.normalized(r.centerY(),h)}: $text\n")
            }
            for (i in 0 until node.childCount.coerceAtMost(24)) {
                if (queue.size >= 80) break
                runCatching { node.getChild(i) }.getOrNull()?.let { queue.add(it) }
            }
        }
        return out.toString()
    }
    suspend fun thumbnail(): android.graphics.Bitmap {
        guard()
        val result = CompletableDeferred<android.graphics.Bitmap?>()
        page.capture.capture { image -> if (!result.complete(image)) image?.recycle() }
        val bitmap = try { withTimeout(1600) { result.await() } } finally { result.cancel() }
            ?: throw DustProblem("No image from this engine.")
        guard(); return bitmap
    }
    suspend fun encode(image: android.graphics.Bitmap) = withContext(Dispatchers.Default) {
        val buf = ByteArrayOutputStream()
        check(image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 76, buf)); require(buf.size() <= 300000)
        "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(buf.toByteArray())
    }
}

/** Operates only on the exact browser View bound when the user approved the plan. */
internal class NativeInput(private val v: View, private val guard: () -> Unit) {
    private val down = linkedMapOf<Int,Long>()
    private var touch: Long? = null
    private var x = 0f; private var y = 0f
    private fun code(key: String): Int = when (key) {
        "SHIFT" -> KeyEvent.KEYCODE_SHIFT_LEFT
        "BACKSPACE" -> KeyEvent.KEYCODE_DEL
        "UP", "DOWN", "RIGHT", "LEFT" -> KeyEvent.keyCodeFromString("KEYCODE_DPAD_$key")
        else -> KeyEvent.keyCodeFromString("KEYCODE_$key")
    }.also { require(it != KeyEvent.KEYCODE_UNKNOWN) }
    private fun event(k: Int, time: Long, action: Int): Boolean {
        val meta = if (KeyEvent.KEYCODE_SHIFT_LEFT in down) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
        return v.dispatchKeyEvent(KeyEvent(time,SystemClock.uptimeMillis(),action,k,0,meta,KeyCharacterMap.VIRTUAL_KEYBOARD,0,0,InputDevice.SOURCE_KEYBOARD))
    }
    private fun motion(kind: Int): Boolean {
        val e = MotionEvent.obtain(touch ?: return false, SystemClock.uptimeMillis(),kind,x,y,0)
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        return try { v.dispatchTouchEvent(e) } finally { e.recycle() }
    }
    fun release() {
        if (touch != null) { runCatching { motion(MotionEvent.ACTION_CANCEL) }; touch = null }
        for ((k,t) in down.entries.toList().asReversed()) { down.remove(k); runCatching { event(k,t,KeyEvent.ACTION_UP) } }
    }
    private suspend fun pause(ms: Int) {
        val end = SystemClock.uptimeMillis() + ms
        do { delay((end-SystemClock.uptimeMillis()).coerceIn(1,32)); guard() } while (SystemClock.uptimeMillis() < end)
    }
    private fun edit(a: Action) {
        val info = EditorInfo()
        val ic = v.onCreateInputConnection(info) ?: throw DustProblem("Tap an editable field first.")
        val type = info.inputType and InputType.TYPE_MASK_CLASS
        val variant = info.inputType and InputType.TYPE_MASK_VARIATION
        if (type != InputType.TYPE_CLASS_TEXT || variant in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) ||
            info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
            throw DustProblem("Private or unsupported input. Enter it yourself.")
        ic.beginBatchEdit()
        try {
            if (a.op != "insert" && !ic.performContextMenuAction(android.R.id.selectAll)) throw DustProblem("Editor refused select all.")
            if (!ic.commitText(a.value,1)) throw DustProblem("Editor refused text.")
        } finally { ic.endBatchEdit() }
    }
    suspend fun run(a: Action) {
        guard()
        if (a.op == "wait") { pause(a.ms); return }
        if (!v.hasFocus() && !v.requestFocus()) throw DustProblem("Focus the tab first.")
        guard()
        try {
            when (a.op) {
                "key", "hold" -> {
                    for (name in a.keys) {
                        guard(); val k = code(name); val t = SystemClock.uptimeMillis(); down[k] = t
                        if (!event(k,t,KeyEvent.ACTION_DOWN)) throw DustProblem("The page did not handle $name.")
                    }
                    pause(a.ms)
                }
                "letters" -> {
                    val editor=EditorInfo()
                    if (v.onCreateInputConnection(editor) != null) {
                        val variation=editor.inputType and InputType.TYPE_MASK_VARIATION
                        if (variation in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_NUMBER_VARIATION_PASSWORD) ||
                            editor.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
                            throw DustProblem("Private editor. Enter the text yourself.")
                    }
                    val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(a.value.toCharArray()) ?: throw DustProblem("Try bulk insert for this text.")
                    for (k in events) {
                        guard(); val now = SystemClock.uptimeMillis()
                        if (k.action == KeyEvent.ACTION_DOWN) down[k.keyCode] = now
                        val handled = v.dispatchKeyEvent(KeyEvent(down[k.keyCode] ?: now,now,k.action,k.keyCode,0,k.metaState,KeyCharacterMap.VIRTUAL_KEYBOARD,0,0,InputDevice.SOURCE_KEYBOARD))
                        if (k.action == KeyEvent.ACTION_UP) { down.remove(k.keyCode); delay(16) } else if (!handled) throw DustProblem("Editor rejected key input.")
                    }
                }
                "replace","clear","insert" -> edit(a)
                "scroll" -> {
                    // Scroll is not emulated with a finger: it must not accidentally activate a button.
                    val dy = LiveSpec.pixel(a.y,v.height) - LiveSpec.pixel(a.y2,v.height)
                    val props = MotionEvent.PointerProperties().apply { id=0; toolType=MotionEvent.TOOL_TYPE_MOUSE }
                    val coords = MotionEvent.PointerCoords().apply { x = LiveSpec.pixel(a.x,v.width); y = LiveSpec.pixel(a.y,v.height); setAxisValue(MotionEvent.AXIS_VSCROLL,-dy/ViewConfiguration.get(v.context).scaledVerticalScrollFactor.coerceAtLeast(1f)) }
                    val time=SystemClock.uptimeMillis()
                    val e=MotionEvent.obtain(time,time,MotionEvent.ACTION_SCROLL,1,arrayOf(props),arrayOf(coords),0,0,1f,1f,0,0,InputDevice.SOURCE_MOUSE,0)
                    try { if (!v.dispatchGenericMotionEvent(e)) throw DustProblem("Scroll not supported. Review a swipe instead.") } finally { e.recycle() }
                }
                "tap", "press", "drag", "swipe" -> {
                    val sx=LiveSpec.pixel(a.x,v.width); val sy=LiveSpec.pixel(a.y,v.height)
                    x=sx; y=sy; val time=SystemClock.uptimeMillis(); touch=time
                    if (!motion(MotionEvent.ACTION_DOWN)) throw DustProblem("The page rejected touch.")
                    if (a.op == "swipe" || a.op == "drag") {
                        val dx=LiveSpec.pixel(a.x2,v.width)-sx; val dy=LiveSpec.pixel(a.y2,v.height)-sy
                        do {
                            delay(12); guard(); val fraction=((SystemClock.uptimeMillis()-time)/a.ms.toFloat()).coerceAtMost(1f)
                            x=sx+dx*fraction; y=sy+dy*fraction; motion(MotionEvent.ACTION_MOVE)
                        } while (fraction < 1f)
                    } else pause(a.ms)
                    guard(); motion(MotionEvent.ACTION_UP); touch = null
                }
                else -> throw DustProblem("Unavailable action")
            }
        } finally { release() }
    }
}
