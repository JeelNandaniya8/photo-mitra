package org.jeelunbound.photofriends

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.BreakIterator

internal fun Context.px(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
internal fun Context.text(value: String, size: Float, strong: Boolean = false, color: Int = R.color.ink) = TextView(this).apply {
    text = value; textSize = size; setTextColor(getColor(color))
    typeface = Typeface.create(if (strong) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
    includeFontPadding = false
    fontFeatureSettings = "tnum"
    setLineSpacing(px(3).toFloat(), 1f)
    if (strong && size >= 22f) isAccessibilityHeading = true
}

internal fun Context.pageTitle(value: String, size: Float = 36f) = text(value, size, true).apply {
    typeface = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 670, false)
    letterSpacing = -.033f
    setLineSpacing(px(2).toFloat(), 1f)
}

internal fun Context.friendInitial(name: String, size: Int = 48) = text(
    BreakIterator.getCharacterInstance().run {
        val label = name.trim()
        setText(label)
        val end = next()
        if (end == BreakIterator.DONE) "" else label.substring(0, end).uppercase(resources.configuration.locales[0])
    }, (size * .37f).coerceIn(16f, 24f), true, R.color.accent,
).apply {
    layoutParams = LinearLayout.LayoutParams(px(size), px(size))
    gravity = Gravity.CENTER
    maxLines = 1
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    val paper = listOf(R.color.tint,R.color.sky,R.color.sun,R.color.lilac)[Math.floorMod(name.hashCode(),4)]
    background = fill(paper,size/2)
    setTextColor(getColor(R.color.ink))
    typeface = Typeface.create(Typeface.DEFAULT,720,false)
}

internal fun Context.rule() = View(this).apply {
    layoutParams = LinearLayout.LayoutParams(-1, px(1))
    setBackgroundColor(getColor(R.color.outline))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

internal fun Context.fill(color: Int, radius: Int = 0) = GradientDrawable().apply {
    setColor(getColor(color)); cornerRadius = px(radius).toFloat()
}
internal fun Context.pressable(color: Int? = null, radius: Int = 8) = RippleDrawable(
    ColorStateList.valueOf(getColor(R.color.outline)), color?.let { fill(it, radius) }, fill(R.color.surface, radius)
)
internal fun Context.button(label: String, primary: Boolean = true, action: () -> Unit) = Button(this).apply {
    text = label; textSize = 16f; isAllCaps = false; minHeight = px(54); minimumHeight = px(54)
    setPadding(px(18), px(12), px(20), px(12)); stateListAnimator = null; elevation = 0f
    letterSpacing = 0f
    val textColor = getColor(if (primary) R.color.canvas else R.color.accent)
    setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(getColor(R.color.secondary), textColor)))
    typeface = Typeface.create(Typeface.DEFAULT,620,false)
    background = if(primary) android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(-android.R.attr.state_enabled),fill(R.color.surface,ControlRadius))
        addState(intArrayOf(),glassAction())
    } else pressable(radius=ControlRadius)
    setOnClickListener { action() }
}
internal fun column(context: Context) = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
internal fun block(context: Context, top: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.px(top) }

internal fun Context.screenBar(title: String, backLabel: String, onBack: () -> Unit) =
    LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(10), px(4), px(12), px(4))
        addView(icon(Mark.BACK, backLabel, action = onBack).apply { background=pressable(R.color.surface,24) })
        addView(text(title, 18f, true), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(12) })
    }

internal fun Context.formColumn() = column(this).apply {
    val gutter = ((resources.configuration.screenWidthDp - 520) / 2).coerceAtLeast(24)
    setPadding(px(gutter), px(18), px(gutter), px(28))
}

internal fun Context.section(container: LinearLayout, title: Int, top: Int = 24) {
    container.addView(albumHeading(getString(title)), block(this, top))
}

internal enum class Mark { PHOTOS, PEOPLE, FINDER, FOLDER, ZIP, CLOUD, PRIVACY, BACK, CLOSE, EMAIL, PHONE, NEXT, ACCOUNT, FACE, SHARE }
internal class PhotoMark @JvmOverloads constructor(context: Context, private val mark: Mark = Mark.PHOTOS, private val color: Int = R.color.ink) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.save(); canvas.translate((width - context.px(24)) / 2f, (height - context.px(24)) / 2f)
        val scale = resources.displayMetrics.density
        canvas.scale(scale, scale); paint.color = context.getColor(color); paint.strokeWidth = 1.55f
        when (mark) {
            Mark.FINDER -> {
                canvas.drawCircle(10f,10f,7f,paint);canvas.drawLine(15f,15f,21f,21f,paint)
                canvas.drawCircle(10f,8f,1.4f,paint)
                canvas.drawArc(6.5f,12f,13.5f,18f,200f,140f,false,paint)
            }
            Mark.ZIP -> {
                canvas.drawRoundRect(5f,2f,19f,22f,3f,3f,paint)
                for(i in 1..4) canvas.drawPoint(if(i%2==0) 11f else 13f,2f+2*i,paint)
                canvas.drawRoundRect(10f,13f,14f,17f,1f,1f,paint)
            }
            Mark.FOLDER -> {
                canvas.drawRoundRect(2f,7f,22f,20f,3f,3f,paint)
                canvas.drawLine(2f,11f,2f,5f,paint);canvas.drawLine(2f,5f,9f,5f,paint);canvas.drawLine(9f,5f,11f,7f,paint)
            }
            Mark.CLOUD -> {
                canvas.drawArc(2f,10f,11f,19f,90f,176f,false,paint)
                canvas.drawArc(6f,5f,18f,17f,186f,178f,false,paint)
                canvas.drawArc(14f,11f,22f,19f,270f,180f,false,paint)
                canvas.drawLine(6f,19f,18f,19f,paint)
            }
            Mark.PHOTOS -> {
                canvas.drawRoundRect(6f,2f,22f,18f,3f,3f,paint)
                canvas.drawCircle(11f,7f,1f,paint)
                canvas.drawLine(7f,16f,16f,10f,paint)
                canvas.drawLine(16f,10f,21f,14f,paint)
                canvas.drawLine(2f,7f,2f,19f,paint)
                canvas.drawArc(2f,16f,8f,22f,90f,90f,false,paint)
                canvas.drawLine(5f,22f,17f,22f,paint)
            }
            Mark.PEOPLE -> { canvas.drawCircle(9f, 8f, 3f, paint); canvas.drawArc(3f, 13f, 15f, 24f, 185f, 170f, false, paint); canvas.drawArc(12f, 5f, 20f, 11f, -75f, 150f, false, paint); canvas.drawArc(13f, 14f, 23f, 24f, 200f, 140f, false, paint) }
            Mark.PRIVACY -> { canvas.drawRoundRect(5f, 10f, 19f, 21f, 3f, 3f, paint); canvas.drawArc(8f, 3f, 16f, 14f, 180f, 180f, false, paint); canvas.drawLine(12f, 14f, 12f, 17f, paint) }
            Mark.BACK -> {
                if (layoutDirection == LAYOUT_DIRECTION_RTL) { canvas.translate(24f, 0f); canvas.scale(-1f, 1f) }
                canvas.drawLine(19f, 12f, 5f, 12f, paint)
                canvas.drawLine(5f, 12f, 11f, 6f, paint)
                canvas.drawLine(5f, 12f, 11f, 18f, paint)
            }
            Mark.CLOSE -> { canvas.drawLine(6f, 6f, 18f, 18f, paint); canvas.drawLine(18f, 6f, 6f, 18f, paint) }
            Mark.NEXT -> {
                canvas.translate(12f, 0f)
                canvas.scale(if (layoutDirection == LAYOUT_DIRECTION_RTL) -1f else 1f, 1f)
                canvas.drawLine(-2f, 7f, 3f, 12f, paint)
                canvas.drawLine(3f, 12f, -2f, 17f, paint)
            }
            Mark.EMAIL -> {
                canvas.drawRoundRect(2.5f, 5f, 21.5f, 19f, 3f, 3f, paint)
                canvas.drawLine(4f, 7f, 12f, 13f, paint)
                canvas.drawLine(12f, 13f, 20f, 7f, paint)
            }
            Mark.ACCOUNT -> {
                canvas.drawCircle(12f, 12f, 9f, paint)
                canvas.drawCircle(12f, 9f, 2.7f, paint)
                canvas.drawArc(6.5f, 13f, 17.5f, 22f, 200f, 140f, false, paint)
            }
            Mark.SHARE -> {
                canvas.drawLine(12f, 15f, 12f, 3f, paint)
                canvas.drawLine(12f, 3f, 8f, 7f, paint)
                canvas.drawLine(12f, 3f, 16f, 7f, paint)
                canvas.drawLine(5f, 11f, 5f, 20f, paint)
                canvas.drawLine(5f, 20f, 19f, 20f, paint)
                canvas.drawLine(19f, 20f, 19f, 11f, paint)
            }
            Mark.FACE -> {
                val corners = floatArrayOf(8f, 3f, 3f, 3f, 3f, 3f, 3f, 8f, 16f, 3f, 21f, 3f, 21f, 3f, 21f, 8f,
                    3f, 16f, 3f, 21f, 3f, 21f, 8f, 21f, 21f, 16f, 21f, 21f, 21f, 21f, 16f, 21f)
                canvas.drawLines(corners, paint)
                canvas.drawPoint(9f, 10f, paint); canvas.drawPoint(15f, 10f, paint)
                canvas.drawArc(9f, 11f, 15f, 16f, 20f, 140f, false, paint)
            }
            Mark.PHONE -> {
                canvas.drawRoundRect(6f, 2f, 18f, 22f, 3f, 3f, paint)
                canvas.drawLine(10.5f, 18.5f, 13.5f, 18.5f, paint)
            }
        }
        canvas.restore()
    }
}
internal fun Context.icon(mark: Mark, label: String, color: Int = R.color.ink, action: () -> Unit) = FrameLayout(this).apply {
    minimumWidth = px(48); minimumHeight = px(48); background = pressable()
    contentDescription = label; isFocusable = true; isClickable = true
    addView(PhotoMark(context, mark, color), FrameLayout.LayoutParams(px(48), px(48), Gravity.CENTER))
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(host, info); info.className = Button::class.java.name }
    }
    setOnClickListener { action() }
}

abstract class PhotoScreen : Activity() {
    private var photoBackdrop = false
    private var fullBleed = false

    protected fun immersiveCover(root: FrameLayout, enabled: Boolean) {
        fullBleed = enabled
        backdrop(root, enabled)
        if (enabled) root.setBackgroundColor(android.graphics.Color.TRANSPARENT)
    }

    protected fun backdrop(root: FrameLayout, dark: Boolean) {
        photoBackdrop = dark
        root.setBackgroundColor(getColor(if (dark) R.color.viewer_canvas else R.color.canvas))
        if (root.isAttachedToWindow) {
            protectNavigation(root)
            applyBars()
        }
    }

    protected fun install(root: FrameLayout, dark: Boolean = false, underlay: View? = null) {
        backdrop(root, dark)
        root.setOnApplyWindowInsetsListener { _, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                root.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            } else {
                @Suppress("DEPRECATION")
                root.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            protectNavigation(root)
            insets
        }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            protectNavigation(root)
            applyBars()
        }
        if (underlay == null) setContentView(root)
        else setContentView(FrameLayout(this).apply { addView(underlay); addView(root) })
        root.post { applyBars() }
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyBars()
    }
    private fun protectNavigation(root: FrameLayout) {
        // Opaque protection keeps Android's three-button controls legible at all SDK levels.
        root.overlay.clear()
        if (fullBleed) return
        val shade = getColor(if (photoBackdrop) R.color.viewer_canvas else R.color.canvas)
        root.overlay.add(ColorDrawable(shade).apply { setBounds(0, 0, root.width, root.paddingTop) })
        root.overlay.add(ColorDrawable(shade).apply { setBounds(0, root.height - root.paddingBottom, root.width, root.height) })
        root.overlay.add(ColorDrawable(shade).apply { setBounds(0, 0, root.paddingLeft, root.height) })
        root.overlay.add(ColorDrawable(shade).apply { setBounds(root.width - root.paddingRight, 0, root.width, root.height) })
    }
    private fun applyBars() {
        val light = !photoBackdrop && (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES
        @Suppress("DEPRECATION")
        window.isNavigationBarContrastEnforced = false
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (light) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
        if (Build.VERSION.SDK_INT >= 30) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (light) mask else 0, mask)
        }
    }
}

internal fun Context.photoCheck():android.widget.CheckBox = object : android.widget.CheckBox(this) {
            private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                canvas.save()
                canvas.translate(width / 2f, height / 2f)
                val density = resources.displayMetrics.density
                canvas.scale(density, density)
                pen.style = Paint.Style.FILL
                pen.color = context.getColor(R.color.canvas)
                canvas.drawCircle(0f, 0f, 13f, pen)
                pen.color = context.getColor(if (isChecked) R.color.accent else R.color.secondary)
                pen.style = if (isChecked) Paint.Style.FILL else Paint.Style.STROKE
                pen.strokeWidth = 1.5f
                canvas.drawCircle(0f, 0f, 10.5f, pen)
                if (isChecked) {
                    pen.color = context.getColor(R.color.canvas)
                    pen.style = Paint.Style.STROKE
                    pen.strokeWidth = 2f
                    canvas.drawLine(-5f, 0f, -1.5f, 3.5f, pen)
                    canvas.drawLine(-1.5f, 3.5f, 5f, -3.5f, pen)
                }
                canvas.restore()
            }
        }.apply {
    buttonDrawable=null
    isSaveEnabled=false
    background=pressable(radius=24)
}
