package com.arb.datetimepill

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The floating DATE | TIME pill.
 * It ignores every screen event. It only acts when you tap the pill,
 * and then only pastes text into the box your cursor is in.
 * There is no internet permission, so nothing can leave the phone.
 */
class PillService : AccessibilityService() {

    companion object {
        var instance: PillService? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var pill: LinearLayout? = null
    private val hideRunnable = Runnable { hidePill() }

    // How long the pill stays after a tap (milliseconds)
    private val stayAfterTap = 3000L

    // Remembers your own clipboard so it can be put back after pasting
    private var savedClip: ClipData? = null
    private var clipSaved = false
    private val restoreClip = Runnable {
        try {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            val old = savedClip
            if (old != null) cm.setPrimaryClip(old) else cm.clearPrimaryClip()
        } catch (_: Exception) {
        }
        savedClip = null
        clipSaved = false
    }

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Deliberately empty: we never look at what is on screen.
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        hidePill()
        instance = null
        return super.onUnbind(intent)
    }

    fun isShowing() = pill != null

    fun toggle() {
        if (pill == null) {
            showPill()
            // Close the swipe-down panel so your text box is active again
            handler.postDelayed({
                performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            }, 250)
        } else {
            hidePill()
        }
    }

    // ---------- Formats (change these to fine-tune) ----------
    private fun dateText() = SimpleDateFormat("ddMMMyy", Locale.ENGLISH).format(Date()) // 07Nov26
    private fun timeText() = SimpleDateFormat("HH:mm", Locale.ENGLISH).format(Date())   // 14:35

    private fun textFor(side: String) = if (side == "date") dateText() else timeText()

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ---------- The pill itself ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun half(label: String, onTap: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 18f
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(14), dp(8), dp(14))
        layoutParams = LinearLayout.LayoutParams(dp(112), LinearLayout.LayoutParams.WRAP_CONTENT)
        setOnClickListener { onTap() }
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(dp(2), LinearLayout.LayoutParams.MATCH_PARENT)
    }

    private fun showPill() {
        try {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager

            val dateTimePill = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(30).toFloat()
                    setColor(Color.parseColor("#2B2B2B"))
                    setStroke(dp(2), Color.WHITE)
                }
                addView(half("DATE") { tap("date") })
                addView(divider())
                addView(half("TIME") { tap("time") })
            }

            // An explicit size for the pill (this is what made it appear reliably)
            val stack = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    dateTimePill,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                )
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                // NOT_FOCUSABLE keeps your cursor in the text box
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(340) // height above the bottom of the screen; change to move the pill
            }

            wm.addView(stack, params)
            pill = stack
        } catch (_: Exception) {
            toast("Couldn't show the pill")
        }
    }

    private fun hidePill() {
        handler.removeCallbacks(hideRunnable)
        pill?.let {
            try {
                (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it)
            } catch (_: Exception) {
            }
        }
        pill = null
    }

    // ---------- Pasting ----------
    private fun tap(side: String) {
        val root = rootInActiveWindow
        val input = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

        if (input != null && input.isPassword) {
            toast("Not available in password boxes")
            return
        }

        // First choice: paste through the clipboard, like you pasting it yourself
        var done = pasteText(root, side)

        // Backup: write straight into a normal text box
        if (!done && input != null && input.isEditable) {
            done = writeDirect(input, side)
        }

        if (!done) {
            toast("Couldn't find a place to paste")
        }

        handler.removeCallbacks(hideRunnable)
        handler.postDelayed(hideRunnable, stayAfterTap)
    }

    private fun pasteText(root: AccessibilityNodeInfo?, side: String): Boolean {
        if (root == null) return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
            ?: findFocusedNode(root, 0)
            ?: return false

        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager

        // Remember your own clipboard once, even if you tap DATE and TIME quickly
        if (!clipSaved) {
            savedClip = try {
                cm.primaryClip
            } catch (_: Exception) {
                null
            }
            clipSaved = true
        }
        handler.removeCallbacks(restoreClip)

        cm.setPrimaryClip(ClipData.newPlainText("date/time", textFor(side)))
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)

        // Put your own clipboard back shortly afterwards
        handler.postDelayed(restoreClip, 700)

        return ok
    }

    private fun writeDirect(node: AccessibilityNodeInfo, side: String): Boolean {
        val current = if (node.isShowingHintText) "" else (node.text?.toString() ?: "")
        val text = textFor(side)
        var s = node.textSelectionStart
        var e = node.textSelectionEnd
        if (s < 0 || e < 0) {
            s = current.length
            e = current.length
        }
        val from = minOf(s, e).coerceIn(0, current.length)
        val to = maxOf(s, e).coerceIn(0, current.length)
        val newText = current.substring(0, from) + text + current.substring(to)

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        val sel = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, from + text.length)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, from + text.length)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)

        // Give the app a moment, then check the box really changed
        try {
            Thread.sleep(80)
        } catch (_: InterruptedException) {
        }
        node.refresh()
        val now = if (node.isShowingHintText) "" else (node.text?.toString() ?: "")
        return now == newText
    }

    private fun findFocusedNode(n: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 25) return null
        if (n.isFocused) return n
        for (i in 0 until n.childCount) {
            val child = n.getChild(i) ?: continue
            val found = findFocusedNode(child, depth + 1)
            if (found != null) return found
        }
        return null
    }
}

/** The tile in the swipe-down panel that shows or hides the pill. */
class PillTileService : TileService() {

    override fun onStartListening() {
        refresh()
    }

    override fun onClick() {
        val service = PillService.instance
        if (service == null) {
            Toast.makeText(
                this,
                "First turn on Date Time Pill in Accessibility settings",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        service.toggle()
        refresh()
    }

    private fun refresh() {
        qsTile?.apply {
            label = "Date/Time"
            state = if (PillService.instance?.isShowing() == true) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }
}

/** A small setup screen with shortcuts to the two settings pages you need. */
class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }

        column.addView(TextView(this).apply {
            text = "Date Time Pill\n\n" +
                "Setup, once only:\n" +
                "1. Tap the first button. Tap the three dots (top right) and choose " +
                "\"Allow restricted settings\".\n" +
                "2. Tap the second button, find Date Time Pill and switch it on.\n" +
                "3. Swipe down twice, tap the pencil, and drag the Date/Time tile into your panel.\n\n" +
                "Then, whenever you want the pill, tap the tile."
            textSize = 16f
        })

        column.addView(Button(this).apply {
            text = "1. App info (restricted settings)"
            setOnClickListener {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        })

        column.addView(Button(this).apply {
            text = "2. Accessibility settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })

        setContentView(column)
    }
}
