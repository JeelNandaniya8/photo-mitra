package org.jeelunbound.photofriends

import android.animation.ValueAnimator
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.ImageView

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
    private var drag: PhotoDrag? = null
    private val photo = android.graphics.RectF()

    private fun transform(scale:Float,x:Float,y:Float,smooth:Boolean) {
        zoom=scale.coerceIn(1f,5f)
        val drawable = image.drawable
        if (drawable == null) photo.setEmpty() else {
            photo.set(drawable.bounds)
            image.imageMatrix.mapRect(photo)
        }
        val dx = maxOf(0f, (photo.width() * zoom - surface.width) / 2)
        val dy = maxOf(0f, (photo.height() * zoom - surface.height) / 2)
        set(zoom,x.coerceIn(-dx,dx),y.coerceIn(-dy,dy),smooth)
    }
    private fun set(s:Float,x:Float,y:Float,smooth:Boolean) {
        surface.animate().cancel()
        if(smooth && ValueAnimator.areAnimatorsEnabled()) {
            surface.animate().scaleX(s).scaleY(s).translationX(x).translationY(y)
                .setDuration(PageMotion).setInterpolator(settle).start()
        } else {
            surface.scaleX=s; surface.scaleY=s
            surface.translationX=x; surface.translationY=y
        }
    }
    fun reset() {
        drag = null
        transform(1f, 0f, 0f, false)
    }

    fun pageIn(direction: Int) {
        if (!ValueAnimator.areAnimatorsEnabled() || surface.width == 0) return
        set(1f, direction * surface.width * .08f, 0f, false)
        transform(1f, 0f, 0f, true)
    }
    fun enter(origin:IntArray?) {
        if (origin?.size != 4 || !ValueAnimator.areAnimatorsEnabled() || surface.width == 0 || surface.height == 0) return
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
                if (drag == null) drag = PhotoDrag.start(dx, dy)
                if (drag == PhotoDrag.PAGE) set(1f,dx*.8f,0f,false)
                else {
                    val pull = dy.coerceAtLeast(0f)
                    set(1f - .15f * (pull / surface.height.coerceAtLeast(1)).coerceAtMost(1f), 0f, pull * .78f, false)
                }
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
                drag = null
                pinch=false;speedX=0f;speedY=0f
                downX=event.x;downY=event.y
            }
            if (event.pointerCount > 1 && !pinch) {
                if (drag != null) reset()
                pinch = true
            }
            scale.onTouchEvent(event)
            taps.onTouchEvent(event)
            val axis = drag
            if (axis != null && !pinch && zoom == 1f && event.actionMasked == MotionEvent.ACTION_UP) {
                drag = null
                val result = axis.release(event.x - downX, event.y - downY, speedX, speedY,
                    surface.width, surface.height, context.px(36), context.px(740))
                val handled = when (result) {
                    PhotoDrag.Result.DISMISS -> { close(); true }
                    PhotoDrag.Result.NEXT -> page(1)
                    PhotoDrag.Result.PREVIOUS -> page(-1)
                    PhotoDrag.Result.RETURN -> false
                }
                if (!handled) transform(1f,0f,0f,true)
            }
            if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                drag = null
                if (zoom == 1f) reset()
            }
            true
        }
        image.isClickable=false
        image.isFocusable=true
        image.accessibilityDelegate=object:View.AccessibilityDelegate(){
            override fun onInitializeAccessibilityNodeInfo(host:View,info:android.view.accessibility.AccessibilityNodeInfo){
                super.onInitializeAccessibilityNodeInfo(host,info)
                info.isClickable=true
                if (image.drawable != null) {
                    info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                        R.id.preview_zoom,context.getString(if(zoom > 1f) R.string.preview_reset else R.string.preview_magnify)))
                }
                info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK,"Toggle controls"))
            }
            override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                if(action==android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) return host.performClick()
                if (action == R.id.preview_zoom && image.drawable != null) {
                    transform(if (zoom > 1f) 1f else 2.5f,0f,0f,true)
                    image.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
                    return true
                }
                return super.performAccessibilityAction(host,action,args)
            }
        }
    }
}
