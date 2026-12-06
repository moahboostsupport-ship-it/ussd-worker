package ke.bingwatech.worker

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * [WORKER-ACCESS 2026-12-06] Android never hands the USSD reply to the app that dialled it,
 * so this service reads the dialog window instead. It also answers menu steps by clicking the
 * matching option, which is what makes an unattended run possible.
 */
class UssdService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val root = rootInActiveWindow ?: return
        val all = StringBuilder()
        collect(root, all)
        val text = all.toString().trim()
        if (text.length < 4) return
        lastText = text
        val cb = listener
        cb?.invoke(text)
    }

    private fun collect(node: AccessibilityNodeInfo, sb: StringBuilder) {
        if (!node.text.isNullOrBlank()) sb.append(node.text).append('\n')
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, sb)
        }
    }

    /** taps the first node whose text matches any of the given words, used for menu steps */
    fun tapOption(words: List<String>): Boolean {
        val root = rootInActiveWindow ?: return false
        for (w in words) {
            val found = root.findAccessibilityNodeInfosByText(w) ?: continue
            for (n in found) {
                var target = n
                var depth = 0
                while (depth < 6 && !target.isClickable) {
                    target = target.parent ?: break
                    depth++
                }
                if (target.isClickable) {
                    target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    return true
                }
            }
        }
        return false
    }

    override fun onInterrupt() {}

    companion object {
        @Volatile
        var lastText: String = ""

        @Volatile
        var listener: ((String) -> Unit)? = null

        @Volatile
        var instance: UssdService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }
}
