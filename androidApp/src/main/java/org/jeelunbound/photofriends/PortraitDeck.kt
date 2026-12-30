package org.jeelunbound.photofriends

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.*
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.*
import kotlin.math.*

// Display identity contains no reference, recognition result, or gallery URI.
internal data class Portrait(val id:String,val name:String,val print:Int?)

internal fun Context.identityPortrait(name:String, image:Int?,size:Int):View {
    if(image==null) return friendInitial(name,size)
    return FrameLayout(this).apply {
        layoutParams=LinearLayout.LayoutParams(px(size),px(size))
        background=fill(R.color.surface,size)
        clipToOutline=true
        addView(printImage(image))
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
}

internal fun Context.portrait(person:Portrait, small:Boolean=false): View {
    person.print?.let { return printImage(it) }
    val shades = when (Math.floorMod(person.name.hashCode(),4)) {
        0 -> intArrayOf(0xFF60777D.toInt(),0xFF11232D.toInt())
        1 -> intArrayOf(0xFF926C53.toInt(),0xFF271F24.toInt())
        2 -> intArrayOf(0xFF585972.toInt(),0xFF141522.toInt())
        else -> intArrayOf(0xFF376F67.toInt(),0xFF051E24.toInt())
    }
    return FrameLayout(this).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,shades)
        val initial = friendInitial(person.name,if(small) 40 else 120).apply {
            background=null
            textSize=if(small) 20f else 82f
            typeface=Typeface.create("serif",Typeface.ITALIC)
            setTextColor(context.getColor(R.color.champagne))
        }
        addView(initial,FrameLayout.LayoutParams(-1,-1))
    }
}

internal fun Context.roundPortrait(person: Portrait, selected:Boolean) = FrameLayout(this).apply {
    background=fill(R.color.canvas,60).apply {
        setStroke(px(if(selected) 2 else 1),getColor(if(selected) R.color.accent else R.color.rim))
    }
    setPadding(px(4),px(4),px(4),px(4))
    addView(FrameLayout(context).apply {
        background=fill(R.color.surface,60)
        clipToOutline=true
        addView(portrait(person,true))
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    })
    foreground=pressable(radius=60)
}

/** A fixed number of mounted covers and rail items, regardless of library size. */
@android.annotation.SuppressLint("ViewConstructor")
internal class PortraitDeck(
    context:Context, private val people:List<Portrait>, initial:String?,
    private val description:(String)->String, private val moved:(String)->Unit,
    private val open:(String)->Unit,
) : FrameLayout(context) {
    private val cardWidth = context.px(minOf(348,(resources.configuration.screenWidthDp*.72f).toInt()))
    private val cardHeight = minOf((cardWidth*1.39f).toInt(),context.px(maxOf(270,(resources.configuration.screenHeightDp*.49f).toInt())))
    private val center = context.px(12)
    private val step = cardWidth*.91f
    private val rtl = if (resources.configuration.layoutDirection==LAYOUT_DIRECTION_RTL) -1 else 1
    private var index = people.indexOfFirst { it.id==initial }.coerceAtLeast(0)
    private var offset = index.toFloat()
    private var target = index
    private var speed = 0f
    private var settling=false
    private var lastTime = 0L
    private val railSize = context.px(60)
    private val track = context.px(67)
    private val railTop = cardHeight+context.px(42)
    private val cards = Array(5) { FrameLayout(context) }
    private val rail = Array(11) { FrameLayout(context) }
    private val labels=arrayOfNulls<View>(5)
    private val captions = arrayOfNulls<TextView>(5)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var down = 0f
    private var initialOffset = 0f
    private var stride = step
    private var dragging = false
    private var tracker:VelocityTracker?=null

    init {
        require(people.isNotEmpty())
        layoutParams=LinearLayout.LayoutParams(-1,railTop+railSize+context.px(8))
        importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_YES
        cards.forEach { card ->
            card.background=context.fill(R.color.surface,32)
            card.clipToOutline=true
            card.isFocusable=true
            card.setOnClickListener {
                val i=card.tag as Int
                if(i==index) open(people[i].id) else snap(i)
            }
            addView(card,LayoutParams(cardWidth,cardHeight,Gravity.CENTER_HORIZONTAL).apply { topMargin=center })
        }
        rail.forEach { thumb ->
            thumb.isFocusable=true
            thumb.setOnClickListener { snap(thumb.tag as Int) }
            addView(thumb,LayoutParams(railSize,railSize,Gravity.CENTER_HORIZONTAL).apply {topMargin=railTop})
        }
        place()
        moved(people[index].id)
    }

    private fun mount(slot:Int,i:Int) {
        val card=cards[slot]
        val person=people[i]
        card.tag=i
        card.removeAllViews()
        val print=context.portrait(person)
        print.importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        card.addView(print)
        val shade=GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,intArrayOf(
            0xEE01090D.toInt(),0x7F030F15,0x00000000))
        card.addView(View(context).apply { background=shade },LayoutParams(-1,cardHeight/2,Gravity.BOTTOM))
        val row=LinearLayout(context).apply {
            gravity=Gravity.CENTER_VERTICAL
            setPadding(context.px(19),0,context.px(15),context.px(19))
            importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        row.addView(column(context).apply {
            addView(context.text(person.name,if(person.name.length>18) 22f else 31f,true,R.color.viewer_ink).apply {
                letterSpacing=-.035f
                maxLines=2
                ellipsize=android.text.TextUtils.TruncateAt.END
            })
            val status=context.text("",14f,false,R.color.champagne)
            captions[slot]=status
            addView(status,block(context,5))
        },LinearLayout.LayoutParams(0,-2,1f))
        row.addView(PhotoMark(context,Mark.NEXT,R.color.viewer_ink).apply {
            background=context.glass(28,true)
        },LinearLayout.LayoutParams(context.px(46),context.px(46)))
        labels[slot]=row
        card.addView(row,LayoutParams(-1,-2,Gravity.BOTTOM))
        card.foreground=context.pressable(radius=32)
        updateCaption(slot,i)
    }

    private fun updateCaption(slot:Int,i:Int) {
        val friend=people[i]
        val value=description(friend.id)
        captions[slot]?.text=value
        cards[slot].contentDescription=friend.name+", "+value
    }

    fun refresh() {
        cards.forEachIndexed { slot,card -> (card.tag as? Int)?.let { updateCaption(slot,it) } }
    }

    private fun place() {
        val next=offset.roundToInt().coerceIn(people.indices)
        if(index!=next) {
            index=next
            moved(people[index].id)
        }
        for (i in index-2..index+2) {
            val slot=Math.floorMod(i,cards.size)
            val card=cards[slot]
            if (i !in people.indices) { card.visibility=INVISIBLE;continue }
            card.visibility=VISIBLE
            if(card.tag!=i) mount(slot,i)
            val distance=(i-offset)*rtl
            val depth=min(1f,abs(distance))
            labels[slot]?.alpha=(1f-depth*1.8f).coerceAtLeast(0f)
            card.translationX=distance*step
            card.translationY=depth*context.px(12)
            card.scaleX=1f-.11f*depth
            card.scaleY=card.scaleX
            card.rotation=distance.coerceIn(-1f,1f)*6
            card.rotationY=-distance.coerceIn(-1f,1f)*5
            card.translationZ=(1f-depth)*context.px(5)
            card.isFocusable=i==index
            card.importantForAccessibility=if(i==index) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        for (i in index-5..index+5) {
            val thumb=rail[Math.floorMod(i,rail.size)]
            if (i !in people.indices) { thumb.visibility=INVISIBLE;continue }
            thumb.visibility=VISIBLE
            val selected=i==index
            if (thumb.tag!=i) {
                thumb.tag=i
                thumb.removeAllViews()
                thumb.addView(context.roundPortrait(people[i],selected))
                thumb.contentDescription=people[i].name
            }
            if (thumb.isSelected!=selected) {
                thumb.isSelected=selected
                val rim=thumb.getChildAt(0).background as GradientDrawable
                rim.setStroke(context.px(if(selected) 2 else 1),context.getColor(if(selected) R.color.accent else R.color.rim))
            }
            thumb.translationX=(i-offset)*track*rtl
        }
    }

    private val spring = object: Runnable {
        override fun run() {
            val now=System.nanoTime()
            val dt=((now-lastTime)/1e9f).coerceIn(.001f,.05f)
            lastTime=now
            // Exact critically damped response in page coordinates.
            val x=offset-target
            val c=speed+23f*x
            val decay=exp(-23f*dt)
            offset=target+(x+c*dt)*decay
            speed=(speed-23f*c*dt)*decay
            if(abs(offset-target)<.001f && abs(speed)<.05f) offset=target.toFloat()
            else postOnAnimation(this)
            place()
        }
    }
    private fun snap(to:Int,velocity:Float=0f) {
        removeCallbacks(spring)
        settling=true
        target=to.coerceIn(people.indices)
        if (target!=index) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        if(!ValueAnimator.areAnimatorsEnabled()) { offset=target.toFloat();place();return }
        lastTime=System.nanoTime()
        speed=velocity.coerceIn(-5f,5f)
        postOnAnimation(spring)
    }
    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(spring)
                settling=false
                dragging=false
                down=event.x
                initialOffset=offset
                stride=if(event.y>=railTop) track.toFloat() else step
                tracker?.recycle()
                tracker=VelocityTracker.obtain()
            }
            MotionEvent.ACTION_MOVE -> {
                if(abs(event.x-down)>slop) {
                    dragging=true
                    parent.requestDisallowInterceptTouchEvent(true)
                }
            }
        }
        tracker?.addMovement(event)
        val handled=super.dispatchTouchEvent(event)
        if(event.actionMasked==MotionEvent.ACTION_UP || event.actionMasked==MotionEvent.ACTION_CANCEL) {
            if(dragging || event.actionMasked==MotionEvent.ACTION_CANCEL) {
                tracker?.computeCurrentVelocity(1000)
                val v=-(tracker?.xVelocity ?: 0f)*rtl/stride
                val end=if(event.actionMasked==MotionEvent.ACTION_CANCEL) initialOffset else offset+(v*.145f).coerceIn(-1f,1f)
                snap(end.roundToInt(),if(event.actionMasked==MotionEvent.ACTION_CANCEL) 0f else v)
            } else if (offset!=index.toFloat() && !settling) snap(index)
            tracker?.recycle()
            tracker=null
            dragging=false
        }
        return handled
    }
    override fun onInterceptTouchEvent(ev:MotionEvent)=dragging
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event:MotionEvent):Boolean {
        if (event.actionMasked==MotionEvent.ACTION_MOVE && dragging) {
            offset=(initialOffset-(event.x-down)*rtl/stride).coerceIn(0f,people.lastIndex.toFloat())
            place()
        }
        return true
    }
    override fun onInitializeAccessibilityNodeInfo(info:AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable=people.size>1
        if(index>0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        if(index<people.lastIndex) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
    }
    override fun performAccessibilityAction(action:Int, args:Bundle?):Boolean = when(action) {
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> { snap(index+1);true }
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> { snap(index-1);true }
        else -> super.performAccessibilityAction(action,args)
    }
    override fun onDetachedFromWindow() {
        removeCallbacks(spring)
        tracker?.recycle()
        tracker=null
        super.onDetachedFromWindow()
    }
}
