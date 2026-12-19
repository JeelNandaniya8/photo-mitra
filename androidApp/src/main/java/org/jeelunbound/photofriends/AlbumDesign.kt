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

internal val settle = PathInterpolator(.18f,.82f,.28f,1f)
internal fun View.appear(distance: Int = 10, duration: Long = 260) {
    if (!ValueAnimator.areAnimatorsEnabled()) return
    animate().cancel()
    alpha = .45f
    translationY = context.px(distance).toFloat()
    animate().alpha(1f).translationY(0f).setInterpolator(settle).setDuration(duration).start()
}

internal fun View.confirmTap() {
    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    if (ValueAnimator.areAnimatorsEnabled()) {
        animate().cancel()
        scaleX = .88f
        scaleY = .88f
        animate().scaleX(1f).scaleY(1f).setDuration(165).setInterpolator(settle).start()
    }
}

internal fun Context.wordmark() = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    addView(ImageView(context).apply {
        setImageResource(R.drawable.ic_app)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    },LinearLayout.LayoutParams(px(33),px(33)))
    addView(text(getString(R.string.app_name),19f,true).apply {
        typeface = Typeface.create(Typeface.DEFAULT,760,false)
        letterSpacing = -.045f
    },LinearLayout.LayoutParams(-2,-2).apply { marginStart=px(9) })
}

internal fun Context.albumHeading(label:String) = text(label,13f,true,R.color.accent).apply {
    letterSpacing = .045f
    isAccessibilityHeading = true
}

// Only the bundled landscape samples enter this illustration, even when gallery access exists.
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
internal fun Context.prints(folder: Boolean = false, compact: Boolean = false): FrameLayout {
    val span = minOf(360,resources.configuration.screenWidthDp-48)
    val height = if (compact) 126 else (span * if (folder) .59 else .78).toInt()
    val panel = FrameLayout(this).apply {
        layoutParams = block(context).apply { this.height=px(height) }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    val side = (height * .72).toInt()
    val width = minOf((span*.52).toInt(), (side*1.38).toInt())
    listOf(4, 3, 2).forEachIndexed { index, sample ->
        val turn = floatArrayOf(-14f,13f,-4f)[index]
        val offset = intArrayOf(-1,1,0)[index]*width/3
        val frame = FrameLayout(this).apply {
            background = fill(R.color.viewer_ink,10)
            setPadding(px(5),px(5),px(5),px(10))
            rotation = turn
            elevation = px(3).toFloat()
        }
        val picture = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = fill(R.color.outline,6)
            clipToOutline = true
        }
        frame.addView(picture)
        panel.addView(frame,FrameLayout.LayoutParams(px(width),px(side),Gravity.CENTER).apply {
            leftMargin=px(maxOf(offset,0)); rightMargin=px(maxOf(-offset,0))
            topMargin=if(index==2) px(9) else 0
        })
        val app = applicationContext
        val cached=printsCache.get(sample)
        if(cached!=null) picture.setImageBitmap(cached)
        else artworkWorker.execute {
            val bitmap=runCatching { app.samplePrint(sample) }.getOrNull()
            picture.post { picture.setImageBitmap(bitmap) }
        }
        if (ValueAnimator.areAnimatorsEnabled()) {
            frame.rotation=0f
            frame.translationX = -offset * resources.displayMetrics.density
            frame.animate().rotation(turn).translationX(0f).setDuration(390).setInterpolator(settle).start()
        }
    }
    if (folder) panel.addView(PhotoMark(this,Mark.FINDER,R.color.canvas).apply {
        background=fill(R.color.accent,25)
        elevation=px(5).toFloat()
    },FrameLayout.LayoutParams(px(50),px(50),Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply {bottomMargin=px(4)})
    return panel
}

internal fun Context.albumDock(current: Mark, previous: Mark?, move: (Mark) -> Unit) =
    LinearLayout(this).apply {
        val compact = resources.configuration.screenHeightDp < 480
        val stack = !compact && (resources.configuration.fontScale > 1.2f || resources.configuration.screenWidthDp < 370)
        val outer = maxOf(14,(resources.configuration.screenWidthDp-454)/2)
        layoutParams = block(context).apply {
            setMargins(px(outer),px(if(compact) 1 else 6),px(outer),px(if(compact) 1 else 9))
        }
        background=fill(R.color.dock,34)
        setPadding(px(5),px(if (compact) 2 else 5),px(5),px(if (compact) 2 else 5))
        elevation=px(3).toFloat()
        val marks = listOf(Mark.PHOTOS,Mark.PEOPLE,Mark.FINDER)
        marks.forEachIndexed { i,mark ->
            val active = mark==current
            val label = getString(listOf(R.string.photos_tab,R.string.people_tab,R.string.finder_short)[i])
            val item = FrameLayout(context).apply {
                id = listOf(R.id.photos_tab,R.id.people_tab,R.id.finder_tab)[i]
                isFocusable=true
                isSelected=active
                minimumHeight=px(50)
                contentDescription=if(mark==Mark.FINDER) getString(R.string.finder_title) else label
                if (active) {
                    val highlight = FrameLayout(context).apply { background=fill(R.color.dock_active,30) }
                    addView(highlight,FrameLayout.LayoutParams(-1,-1))
                    if(previous!=null && previous!=current && ValueAnimator.areAnimatorsEnabled()) highlight.post {
                        highlight.translationX=(marks.indexOf(previous)-i)*highlight.width.toFloat()*
                            (if (layoutDirection==View.LAYOUT_DIRECTION_RTL) -1 else 1)
                        highlight.animate().translationX(0f).setDuration(240).setInterpolator(settle).start()
                    }
                }
                val color = if(active) R.color.dock else R.color.viewer_ink
                val line = LinearLayout(context).apply {
                    gravity=Gravity.CENTER
                    orientation=if(stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                    setPadding(0,px(4),0,px(4))
                    addView(PhotoMark(context,mark,color),LinearLayout.LayoutParams(px(26),px(26)))
                    if(!compact || resources.configuration.fontScale<1.55f)
                        addView(text(label,14f,true,color).apply {
                            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            gravity=Gravity.CENTER
                        },LinearLayout.LayoutParams(-2,-2).apply { marginStart=if(stack) 0 else px(6) })
                }
                addView(line,FrameLayout.LayoutParams(-1,-2,Gravity.CENTER))
                setOnClickListener { if(!active) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);move(mark) } }
            }
            addView(item,LinearLayout.LayoutParams(0,-2,1f))
        }
    }

internal fun android.widget.EditText.albumInput() {
    backgroundTintList=null
    background=android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused),context.fill(R.color.surface,16).apply {
            setStroke(context.px(2),context.getColor(R.color.accent))
        })
        addState(intArrayOf(),context.fill(R.color.surface,16).apply {
            setStroke(context.px(1),context.getColor(R.color.secondary))
        })
    }
    minimumHeight=context.px(56)
    setPaddingRelative(context.px(16),context.px(12),context.px(16),context.px(12))
}

internal fun Context.emblem(mark:Mark) = PhotoMark(this,mark).apply {
    layoutParams=LinearLayout.LayoutParams(px(62),px(62)).apply {bottomMargin=px(18)}
    background=fill(if(mark==Mark.PEOPLE) R.color.sky else R.color.sun,23)
}

// Two overlapping print silhouettes. Never populated with reference portraits.
internal fun Context.together() = FrameLayout(this).apply {
    layoutParams=block(context).apply { height=px(if(resources.configuration.screenHeightDp<500) 106 else 168) }
    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    listOf(R.color.sun,R.color.sky).forEachIndexed { i,paper ->
        val direction=if(i==0) -1 else 1
        val print=FrameLayout(context).apply {
            background=fill(paper,36)
            val mark=PhotoMark(context,if(i==0) Mark.PHOTOS else Mark.PEOPLE)
            mark.scaleX=1.85f;mark.scaleY=1.85f
            addView(mark,FrameLayout.LayoutParams(px(48),px(48),Gravity.CENTER))
            rotation=direction*11f
            if(ValueAnimator.areAnimatorsEnabled()){
                translationX=-direction*px(38).toFloat()
                animate().translationX(0f).setDuration(330).setInterpolator(settle).start()
            }
        }
        addView(print,FrameLayout.LayoutParams(px(96),px(96),Gravity.CENTER).apply {
            if(i==0) rightMargin=px(66) else leftMargin=px(66)
        })
    }
}

internal fun Context.welcomeTitle() = pageTitle(getString(R.string.welcome_title),36f).apply {
    val split=text.indexOf('\n')+1
    if(split>0) text=android.text.SpannableString(text).apply {
        setSpan(android.text.style.ForegroundColorSpan(getColor(R.color.accent)),split,length,33)
        setSpan(android.text.style.TypefaceSpan(Typeface.create("serif",Typeface.ITALIC)),split,length,33)
    }
}
