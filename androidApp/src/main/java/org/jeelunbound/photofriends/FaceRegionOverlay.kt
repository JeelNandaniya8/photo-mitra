package org.jeelunbound.photofriends

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.widget.ImageView
import org.jeelunbound.photofriends.vision.FaceRegion

// Programmatic overlay shares the image matrix; never inflated from XML.
@android.annotation.SuppressLint("ViewConstructor")
internal class FaceRegionOverlay(context: Context, private val image: ImageView) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val display = RectF()
    private val face = RectF()
    var regions: List<FaceRegion> = emptyList()
        set(value) { field = value; invalidate() }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val drawable = image.drawable ?: return
        display.set(drawable.bounds)
        image.imageMatrix.mapRect(display)
        display.offset(image.paddingLeft.toFloat(), image.paddingTop.toFloat())
        canvas.save(); canvas.clipRect(display)
        for (region in regions) {
            face.set(display.left + region.left * display.width(), display.top + region.top * display.height(),
                display.left + region.right * display.width(), display.top + region.bottom * display.height())
            paint.color = Color.argb(180, 0, 0, 0); paint.strokeWidth = context.px(4).toFloat()
            canvas.drawRoundRect(face, context.px(4).toFloat(), context.px(4).toFloat(), paint)
            paint.color = Color.WHITE; paint.strokeWidth = context.px(2).toFloat()
            canvas.drawRoundRect(face, context.px(4).toFloat(), context.px(4).toFloat(), paint)
        }
        canvas.restore()
    }
}
