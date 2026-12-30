package org.jeelunbound.photofriends

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import java.util.concurrent.Executors

internal const val PrintGap = 2
internal const val ControlRadius = 23
internal const val AlbumInset = 22
internal const val IconSlot = 28
internal const val StateMotion = 165L
internal const val PageMotion = 245L
internal val settle = PathInterpolator(.18f,.82f,.28f,1f)
internal fun View.appear(distance: Int = 10, duration: Long = PageMotion) {
    if (!ValueAnimator.areAnimatorsEnabled()) return
    animate().cancel()
    alpha = .78f
    translationY = context.px(distance).toFloat()
    animate().alpha(1f).translationY(0f).setInterpolator(settle).setDuration(duration).start()
}

internal fun View.confirmTap() {
    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    if (ValueAnimator.areAnimatorsEnabled()) {
        animate().cancel()
        scaleX = .88f
        scaleY = .88f
        animate().scaleX(1f).scaleY(1f).setDuration(StateMotion).setInterpolator(settle).start()
    }
}

internal fun Context.wordmark() = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    addView(ImageView(context).apply {
        setImageResource(R.drawable.ic_app)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    },LinearLayout.LayoutParams(px(33),px(33)))
    addView(text(getString(R.string.app_name),21f,true,R.color.viewer_ink).apply {
        typeface = Typeface.create(Typeface.DEFAULT,590,false)
        letterSpacing = -.025f
    },LinearLayout.LayoutParams(-2,-2).apply { marginStart=px(9) })
}

internal fun Context.albumHeading(label:String) = text(label,15f,true,R.color.accent).apply {
    letterSpacing = 0f
    isAccessibilityHeading = true
}

// Artwork is limited to bundled fictional prints. Never use personal photos or face references here.
private val artworkWorker = Executors.newFixedThreadPool(2)
private val printsCache = object:android.util.LruCache<Int,android.graphics.Bitmap>(6*1024*1024) {
    override fun sizeOf(key:Int,value:android.graphics.Bitmap)=value.allocationByteCount
}
internal fun Context.samplePrint(number:Int):android.graphics.Bitmap {
    require(number in 1..5)
    printsCache.get(number)?.let { return it }
    val bitmap=ImageDecoder.decodeBitmap(ImageDecoder.createSource(assets,"samples/photo$number.jpg")) { decoder,_,_ ->
        decoder.setTargetSampleSize(if(number==1 || number==4) 8 else 4)
    }
    printsCache.put(number,bitmap)
    return bitmap
}
internal fun Context.printImage(resource: Int) = ImageView(this).apply {
    scaleType = ImageView.ScaleType.CENTER_CROP
    setBackgroundColor(getColor(R.color.surface))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    val app = applicationContext
    val cached = printsCache.get(resource)
    if (cached != null) setImageBitmap(cached)
    else artworkWorker.execute {
        val bitmap = printsCache.get(resource) ?: ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.resources, resource))
        printsCache.put(resource, bitmap)
        post { setImageBitmap(bitmap) }
    }
}

internal fun Context.contactStrip(lead: Int, upper: Int, lower: Int, compact: Boolean = false) =
    LinearLayout(this).apply {
        val span = minOf(520, resources.configuration.screenWidthDp - 2 * AlbumInset)
        layoutParams = block(context).apply { height = px(if (compact) 144 else span * 2 / 3) }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(printImage(lead), LinearLayout.LayoutParams(0,-1,2f))
        addView(column(context).apply {
            addView(printImage(upper), LinearLayout.LayoutParams(-1,0,1f))
            addView(printImage(lower), LinearLayout.LayoutParams(-1,0,1f).apply { topMargin = px(4) })
        }, LinearLayout.LayoutParams(0,-1,1f).apply { marginStart = px(4) })
        appear(6)
    }

internal fun Context.albumDock(current: Mark, previous: Mark?, move: (Mark) -> Unit) =
    LinearLayout(this).apply {
        val compact = resources.configuration.screenHeightDp < 480
        val stack = !compact || resources.configuration.screenWidthDp < 460
        val inset = maxOf(if(compact) 4 else 20,(resources.configuration.screenWidthDp-440)/2)
        layoutParams = block(context).apply {
            setMargins(px(inset),px(if(compact) 1 else 8),px(inset),px(if(compact) 1 else 12))
        }
        setPadding(px(8),0,px(8),0)
        background = glass(38)
        elevation = px(4).toFloat()
        listOf(Mark.PHOTOS,Mark.PEOPLE,Mark.FINDER).forEachIndexed { i,mark ->
            val active = mark == current
            val label = getString(listOf(R.string.photos_tab,R.string.people_tab,R.string.finder_short)[i])
            val color = if (active) R.color.accent else R.color.secondary
            val item = LinearLayout(context).apply {
                id = listOf(R.id.photos_tab,R.id.people_tab,R.id.finder_tab)[i]
                isFocusable = true
                isSelected = active
                background = pressable(radius=32)
                minimumHeight = px(if (compact) 48 else 66)
                contentDescription = if(mark==Mark.FINDER) getString(R.string.finder_title) else label
                gravity = Gravity.CENTER
                orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                addView(PhotoMark(context,mark,color).apply {
                    if(active && previous != null && previous != current) appear(3, StateMotion)
                }, LinearLayout.LayoutParams(px(IconSlot),px(IconSlot)))
                addView(text(label,13f,active,color).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    gravity = Gravity.CENTER
                    if (active) typeface = Typeface.DEFAULT_BOLD
                },LinearLayout.LayoutParams(-2,-2).apply { marginStart = if(stack) 0 else px(6) })
                if (active && stack) addView(View(context).apply {
                    background=fill(color,2)
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },LinearLayout.LayoutParams(px(14),px(2)).apply { topMargin=px(3) })
                setOnClickListener { if (!active) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); move(mark) } }
            }
            addView(item,LinearLayout.LayoutParams(0,-2,1f))
        }
    }

internal fun android.widget.EditText.albumInput() {
    backgroundTintList=null
    background=android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused),context.fill(R.color.surface,ControlRadius).apply {
            setStroke(context.px(2),context.getColor(R.color.accent))
        })
        addState(intArrayOf(),context.fill(R.color.surface,ControlRadius).apply {
            setStroke(context.px(1),context.getColor(R.color.secondary))
        })
    }
    minimumHeight=context.px(56)
    setPaddingRelative(context.px(16),context.px(12),context.px(16),context.px(12))
}

internal fun Context.emblem(mark:Mark) = PhotoMark(this,mark).apply {
    layoutParams=LinearLayout.LayoutParams(px(62),px(62)).apply {bottomMargin=px(18)}
    background=fill(if(mark==Mark.PEOPLE) R.color.sky else R.color.tint,ControlRadius)
}

internal fun Context.together() = contactStrip(R.drawable.print_5, R.drawable.print_1,
    R.drawable.print_2, resources.configuration.screenHeightDp < 500).apply {
    (layoutParams as LinearLayout.LayoutParams).bottomMargin = px(20)
}
