package org.jeelunbound.photofriends

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

// Bounded optical highlights. No window captures or backdrop blurring.
internal fun Context.glass(radius: Int, night: Boolean = false): GradientDrawable {
    val stops = if (night) intArrayOf(0x99585E5F.toInt(),0xB52C373B.toInt(),0xD31B272C.toInt())
        else intArrayOf(getColor(R.color.glass_top), getColor(R.color.glass_bottom))
    return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,stops).apply {
        cornerRadius = px(radius).toFloat()
        setStroke(px(1),if(night) 0x8EFFF8E9.toInt() else getColor(R.color.rim))
    }
}

internal fun Context.glassAction(night:Boolean = false): RippleDrawable {
    val base = if (night) glass(32,true) else {
        val dark = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            if (dark) intArrayOf(0xFFFFE7BD.toInt(),0xFFE5BE83.toInt())
            else intArrayOf(0xFF765228.toInt(),0xFF523519.toInt())).apply {
            cornerRadius = px(30).toFloat()
            setStroke(px(1),getColor(R.color.rim))
        }
    }
    return RippleDrawable(ColorStateList.valueOf(0x38FFFFFF),base,null)
}

// Focal bias is set by the artwork layout, independent of face detection.
internal fun android.widget.ImageView.framePrint(bias:Float) {
    scaleType=android.widget.ImageView.ScaleType.MATRIX
    addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ ->
        val d=drawable ?: return@addOnLayoutChangeListener
        val scale=maxOf(width.toFloat()/d.intrinsicWidth,height.toFloat()/d.intrinsicHeight)
        imageMatrix=android.graphics.Matrix().apply {
            setScale(scale,scale)
            postTranslate((width-scale*d.intrinsicWidth)/2f,(height-scale*d.intrinsicHeight)*bias)
        }
    }
}

internal fun Context.coverPhoto() = FrameLayout(this).apply {
    setBackgroundColor(getColor(R.color.viewer_canvas))
    addView(printImage(R.drawable.blue_hour).apply {
        setBackgroundColor(Color.TRANSPARENT)
        if(resources.configuration.run { screenWidthDp > screenHeightDp }) framePrint(.31f)
        if(ValueAnimator.areAnimatorsEnabled()) {
            scaleX = 1.04f
            scaleY = 1.04f
            animate().scaleX(1f).scaleY(1f).setInterpolator(settle).setDuration(1350).start()
        }
    })
    val short = resources.configuration.run {screenHeightDp < 690 || fontScale > 1.3f}
    addView(View(context).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(
            0x84041419.toInt(),0x00041419,0x00041419,0x40021218,0xCD041115.toInt(),0xF6040C0F.toInt(),0xFF040D11.toInt()))
        if (short) foreground = android.graphics.drawable.ColorDrawable(0x78030C11)
    })
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
}

internal fun Context.openingActions(find:()->Unit,browse:()->Unit,sample:()->Unit,people:()->Unit): View {
    val landscape = resources.configuration.screenHeightDp < 480
    val width = resources.configuration.screenWidthDp
    val panel = formColumn().apply {
        gravity = Gravity.BOTTOM
        val side = px(maxOf(26,(width-480)/2))
        setPadding(side,px(12),side,px(12))
    }
    val headline = getString(R.string.welcome_title)
    val titleSize = if(landscape) 40f else (width*.164f).coerceIn(42f,72f)
    panel.addView(text(headline,titleSize,true,R.color.viewer_ink).apply {
        typeface = Typeface.create(Typeface.DEFAULT,540,false)
        letterSpacing = -.052f
        setLineSpacing(0f,.92f)
        text = SpannableString(headline).apply {
            val i = headline.lastIndexOf("too.")
            if (i>=0) {
                setSpan(TypefaceSpan(Typeface.create("serif",Typeface.ITALIC)),i,length,33)
                setSpan(ForegroundColorSpan(getColor(R.color.champagne)),i,length,33)
            }
        }
    },block(this))
    panel.addView(button(getString(R.string.welcome_find),false,find).apply {
        background = glassAction(true)
        setTextColor(getColor(R.color.viewer_ink))
        textSize = 19f
        minimumHeight = px(62)
    },block(this,if(landscape) 14 else 32))
    panel.addView(button(getString(R.string.welcome_browse),false,browse).apply {
        id = R.id.photo_access
        setTextColor(getColor(R.color.viewer_ink))
    },block(this,6))
    val links = LinearLayout(this).apply {
        gravity=Gravity.CENTER
        if (resources.configuration.fontScale>1.35f) orientation=LinearLayout.VERTICAL
    }
    fun link(label:Int, target:Int, action:()->Unit) {
        links.addView(button(getString(label),false,action).apply {
            id=target
            setPadding(px(9),px(6),px(9),px(6))
            setTextColor(getColor(R.color.viewer_secondary))
            textSize=14f
        })
    }
    link(R.string.explore_sample,R.id.sample_action,sample)
    link(R.string.welcome_people,R.id.welcome_people_action,people)
    panel.addView(links,block(this,6))
    return ScrollView(this).apply { isFillViewport=true; addView(panel) }
}

internal fun Context.focusFrame():View = object:View(this) {
    private val stroke=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color=context.getColor(R.color.champagne)
        style=android.graphics.Paint.Style.STROKE
        strokeWidth=context.px(2).toFloat()
        strokeCap=android.graphics.Paint.Cap.ROUND
    }
    private val corner=android.graphics.Path().apply {
        val u=context.px(2).toFloat()
        moveTo(u,u*14)
        lineTo(u,u*6)
        quadTo(u,u,u*6,u)
        lineTo(u*14,u)
    }
    override fun onDraw(canvas:android.graphics.Canvas) {
        super.onDraw(canvas)
        for(i in 0..3) {
            canvas.save()
            canvas.scale(if(i%2==0) 1f else -1f,if(i<2) 1f else -1f,width/2f,height/2f)
            canvas.drawPath(corner,stroke)
            canvas.restore()
        }
    }
}
