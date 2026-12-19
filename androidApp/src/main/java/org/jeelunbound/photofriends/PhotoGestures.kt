package org.jeelunbound.photofriends

import android.animation.ValueAnimator
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.ImageView
import kotlin.math.abs

/** Transform the photo and optional detection overlay together. No second bitmap or window snapshot. */
internal class PhotoGestures(
    private val surface: View, private val image: ImageView,
    private val close: () -> Unit, private val page: (Int)->Boolean = { false },
    private val toggle: ()->Unit
) {
    private val context=surface.context
    private var zoom=1f
    private var pinch=false
    private var speedX=0f
    private var speedY=0f
    private var downX=0f
    private var downY=0f

    private fun transform(scale:Float,x:Float,y:Float,smooth:Boolean) {
        zoom=scale.coerceIn(1f,5f)
        val photo=image.drawable?.bounds?.let { android.graphics.RectF(it) }
        if(photo!=null) image.imageMatrix.mapRect(photo)
        val dx=maxOf(0f,((photo?.width() ?: 0f)*zoom-surface.width)/2)
        val dy=maxOf(0f,((photo?.height() ?: 0f)*zoom-surface.height)/2)
        set(zoom,x.coerceIn(-dx,dx),y.coerceIn(-dy,dy),smooth)
    }
    private fun set(s:Float,x:Float,y:Float,smooth:Boolean) {
        surface.animate().cancel()
        if(smooth && ValueAnimator.areAnimatorsEnabled()) {
            surface.animate().scaleX(s).scaleY(s).translationX(x).translationY(y)
                .setDuration(210).setInterpolator(settle).start()
        } else {
            surface.scaleX=s; surface.scaleY=s
            surface.translationX=x; surface.translationY=y
        }
    }
    fun reset() = transform(1f,0f,0f,false)
    fun enter(origin:IntArray?) {
        if(origin?.size!=4 || !ValueAnimator.areAnimatorsEnabled() || surface.width==0) return
        val here=IntArray(2)
        surface.getLocationOnScreen(here)
        val ratio=minOf(origin[2].toFloat()/surface.width,origin[3].toFloat()/surface.height)
        set(ratio,(origin[0]-here[0])+(origin[2]-surface.width)/2f,
            (origin[1]-here[1])+(origin[3]-surface.height)/2f,false)
        transform(1f,0f,0f,true)
    }
    private val scale = ScaleGestureDetector(context,object:ScaleGestureDetector.SimpleOnScaleGestureListener(){
        override fun onScale(detector:ScaleGestureDetector):Boolean {
            val s=(zoom*detector.scaleFactor).coerceIn(1f,5f)
            val d=1-s/zoom
            transform(s,surface.translationX+(detector.focusX-surface.width/2f-surface.translationX)*d,
                surface.translationY+(detector.focusY-surface.height/2f-surface.translationY)*d,false)
            return true
        }
    }).apply { isQuickScaleEnabled=false }
    private val taps=GestureDetector(context,object:GestureDetector.SimpleOnGestureListener(){
        override fun onDown(e:MotionEvent)=true
        override fun onSingleTapConfirmed(e:MotionEvent)=image.performClick()
        override fun onDoubleTap(e:MotionEvent):Boolean {
            pinch=true
            if(zoom>1f) transform(1f,0f,0f,true)
            else transform(2.5f,(surface.width/2f-e.x)*1.5f,(surface.height/2f-e.y)*1.5f,true)
            return true
        }
        override fun onFling(e1:MotionEvent?,e2:MotionEvent,velocityX:Float,velocityY:Float):Boolean {
            speedX=velocityX;speedY=velocityY
            return true
        }
        override fun onScroll(e1:MotionEvent?,e2:MotionEvent,distanceX:Float,distanceY:Float):Boolean {
            if(scale.isInProgress || pinch) return false
            if(zoom>1f) transform(zoom,surface.translationX-distanceX,surface.translationY-distanceY,false)
            else {
                val dx=e2.x-downX
                val dy=e2.y-downY
                if(abs(dx)>abs(dy)) set(1f,dx*.8f,0f,false)
                else if(dy>0f) set(1f-.15f*(dy/surface.height).coerceAtMost(1f),0f,dy*.78f,false)
            }
            return true
        }
    })
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun bind(host:View) {
        image.setOnClickListener { toggle() }
        // The stationary parent receives gestures even while the photograph moves.
        host.setOnTouchListener { _,event ->
            if(image.drawable==null) return@setOnTouchListener false
            if(event.actionMasked==MotionEvent.ACTION_DOWN) {
                pinch=false;speedX=0f;speedY=0f
                downX=event.x;downY=event.y
            }
            if(event.pointerCount>1) pinch=true
            scale.onTouchEvent(event)
            taps.onTouchEvent(event)
            if(!pinch && zoom==1f && event.actionMasked==MotionEvent.ACTION_UP) {
                val dx=event.x-downX
                val dy=event.y-downY
                val min=context.px(36)
                val fast=context.px(740)
                when {
                    dy>maxOf(min.toFloat(),abs(dx)) && (dy>surface.height*.17f || speedY>fast) -> close()
                    abs(dx)>maxOf(min.toFloat(),abs(dy)) && (abs(dx)>surface.width*.2f || abs(speedX)>fast)
                        && page(if(dx<0) 1 else -1) -> Unit
                    else -> transform(1f,0f,0f,true)
                }
            }
            if(event.actionMasked==MotionEvent.ACTION_CANCEL) reset()
            true
        }
        image.isClickable=false
        image.isFocusable=true
        image.accessibilityDelegate=object:View.AccessibilityDelegate(){
            override fun onInitializeAccessibilityNodeInfo(host:View,info:android.view.accessibility.AccessibilityNodeInfo){
                super.onInitializeAccessibilityNodeInfo(host,info)
                info.isClickable=true
                info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK,"Toggle controls"))
            }
            override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                if(action==android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) return host.performClick()
                return super.performAccessibilityAction(host,action,args)
            }
        }
    }
}
