package org.jeelunbound.photofriends

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.jeelunbound.photofriends.core.FaceDecision
import org.jeelunbound.photofriends.core.FaceMatchingPolicy
import org.jeelunbound.photofriends.core.FriendReference
import org.jeelunbound.photofriends.vision.FaceAnalysisException
import org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer
import org.jeelunbound.photofriends.vision.canAlignIdentity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Artificial portraits test actual inference wiring, not accuracy on real people. */
@RunWith(AndroidJUnit4::class)
class FaceRuntimeTest {
    @Test fun alignmentRejectsOffImageOrCollapsedLandmarks() {
        val face = floatArrayOf(0f, 0f, 40f, 40f, 10f, 10f, 28f, 10f, 18f, 20f, 12f, 30f, 28f, 30f, .95f)
        assertTrue(canAlignIdentity(face, 40, 40))
        assertFalse(canAlignIdentity(face.copyOf().apply { this[12] = 40f }, 40, 40))
        assertFalse(canAlignIdentity(face.copyOf().apply { this[6] = this[4]; this[7] = this[5] }, 40, 40))
    }

    @Test fun fictionalPortraitVariantsKeepEvaluationSeparateFromAccuracyClaims() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val group = instrumentation.context.assets.open("fictional_faces.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        val left = Bitmap.createBitmap(group, 0, 0, group.width / 2, group.height)
        val right = Bitmap.createBitmap(group, group.width / 2, 0, group.width / 2, group.height)
        fun canvasVariant(draw: (Canvas) -> Unit) = Bitmap.createBitmap(left.width, left.height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.DKGRAY)
            draw(Canvas(this))
        }
        val reduced = Bitmap.createScaledBitmap(left, left.width / 40, left.height / 40, true)
        val variants = linkedMapOf(
            "small" to canvasVariant { canvas ->
                val x = left.width / 2
                val y = left.height / 2
                canvas.drawBitmap(left, null, Rect(x - x / 6, y - y / 6, x + x / 6, y + y / 6), Paint(Paint.FILTER_BITMAP_FLAG))
            },
            "partial crop" to Bitmap.createBitmap(left, 0, 0, left.width / 2, left.height),
            "dim" to canvasVariant { canvas ->
                canvas.drawBitmap(left, 0f, 0f, Paint().apply {
                    colorFilter = ColorMatrixColorFilter(floatArrayOf(
                        .25f, 0f, 0f, 0f, 0f, 0f, .25f, 0f, 0f, 0f,
                        0f, 0f, .25f, 0f, 0f, 0f, 0f, 0f, 1f, 0f,
                    ))
                })
            },
            "softened" to Bitmap.createScaledBitmap(reduced, left.width, left.height, true),
            "in-plane rotation" to Bitmap.createBitmap(left, 0, 0, left.width, left.height, Matrix().apply { setRotate(30f) }, true),
        )
        try {
            val engine = OpenCvFaceAnalyzer.get(instrumentation.targetContext)
            val references = listOf(
                FriendReference("expected", requireNotNull(engine.analyzeSingleFace(left)).embedding),
                FriendReference("other", requireNotNull(engine.analyzeSingleFace(right)).embedding),
            )
            val policy = FaceMatchingPolicy(.70, .08)
            val results = variants.map { (name, image) ->
                val decisions = engine.analyze(image).map { policy.identify(it.embedding, references) }
                val suggested = decisions.filterIsInstance<FaceDecision.Match>()
                assertTrue("The fictional $name fixture must not be suggested for the other reference", suggested.none { it.friendId == "other" })
                val outcome = when {
                    suggested.isNotEmpty() -> "suggested"
                    decisions.any { it is FaceDecision.ReviewRequired } -> "needs review"
                    else -> "no suggestion"
                }
                "$name=$outcome"
            }
            instrumentation.sendStatus(2, Bundle().apply { putString("synthetic_variants", results.joinToString(", ")) })
        } finally {
            variants.values.forEach(Bitmap::recycle)
            reduced.recycle()
            left.recycle()
            right.recycle()
            group.recycle()
        }
    }

    @Test fun selfReferenceRejectsGroupBeforeExtractingIdentityFeatures() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val group = instrumentation.context.assets.open("fictional_faces.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        val one = Bitmap.createBitmap(group, 0, 0, group.width / 2, group.height)
        try {
            val engine = OpenCvFaceAnalyzer.get(instrumentation.targetContext)
            assertNull(engine.analyzeSingleFace(group))
            assertNotNull(engine.analyzeSingleFace(one))
        } finally { one.recycle(); group.recycle() }
    }
    @Test fun nativeDetectorAndRecognizerProduceDistinctRepeatableFeatures() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.context.assets.open("fictional_faces.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        try {
            val engine = OpenCvFaceAnalyzer.get(instrumentation.targetContext)
            val first = engine.analyze(bitmap).sortedBy { it.left }
            val again = engine.analyze(bitmap).sortedBy { it.left }
            assertEquals("Fixture has exactly two fictional portrait faces", 2, first.size)
            assertEquals(2, again.size)
            assertTrue(first.all { it.confidence >= .9f && it.left < it.right && it.top < it.bottom })
            val references = listOf(FriendReference("fictional-left", first[0].embedding), FriendReference("fictional-right", first[1].embedding))
            // Deliberately strict smoke-test threshold, not a calibrated app default.
            val policy = FaceMatchingPolicy(.99, .001)
            assertEquals("fictional-left", (policy.identify(again[0].embedding, references) as FaceDecision.Match).friendId)
            assertEquals("fictional-right", (policy.identify(again[1].embedding, references) as FaceDecision.Match).friendId)
            assertEquals("FaceObservation(redacted)", first[0].toString())
        } finally { bitmap.recycle() }
    }
    @Test fun detectorOnlySupportsBoundedSoftwareColourConversion() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val source = instrumentation.context.assets.open("fictional_faces.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        val reducedColour = requireNotNull(source.copy(Bitmap.Config.RGB_565, false))
        try {
            val regions = OpenCvFaceAnalyzer.get(instrumentation.targetContext).detect(reducedColour)
            assertEquals(2, regions.size)
            assertEquals("FaceRegion(redacted)", regions[0].toString())
        } finally { reducedColour.recycle(); source.recycle() }
    }
    @Test fun noFaceAndRecycledImageHaveExplicitOutcomes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        val engine = OpenCvFaceAnalyzer.get(context)
        try { assertTrue(engine.analyze(bitmap).isEmpty()) } finally { bitmap.recycle() }
        val error = assertThrows(FaceAnalysisException::class.java) { engine.analyze(bitmap) }
        assertEquals(FaceAnalysisException.Reason.INVALID_IMAGE, error.reason)
    }
}
