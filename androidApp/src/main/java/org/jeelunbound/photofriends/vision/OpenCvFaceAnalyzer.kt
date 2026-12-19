package org.jeelunbound.photofriends.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Looper
import android.util.AtomicFile
import org.jeelunbound.photofriends.core.FaceEmbedding
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.core.Scalar
import org.opencv.dnn.Dnn
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.FaceDetectorYN
import org.opencv.objdetect.FaceRecognizerSF
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import kotlin.math.max
import kotlin.math.roundToInt

class FaceAnalysisException(val reason: Reason) : IllegalStateException("Face analysis unavailable") {
    enum class Reason { INVALID_IMAGE, MODEL_UNAVAILABLE, TOO_MANY_FACES, INFERENCE_FAILED }
}

class FaceRegion internal constructor(
    val left: Float, val top: Float, val right: Float, val bottom: Float, val confidence: Float,
) {
    override fun toString(): String = "FaceRegion(redacted)"
}

class FaceObservation internal constructor(val region: FaceRegion, val embedding: FaceEmbedding) {
    val left get() = region.left
    val top get() = region.top
    val right get() = region.right
    val bottom get() = region.bottom
    val confidence get() = region.confidence
    override fun toString(): String = "FaceObservation(redacted)"
}

private class WorkObservation(val region: FaceRegion, val embedding: FaceEmbedding?)

/** SFace alignment needs image pixels at all five landmarks and two distinct eye locations. */
internal fun canAlignIdentity(detection: FloatArray, width: Int, height: Int): Boolean {
    for (index in 4..12 step 2) {
        val x = detection[index]
        val y = detection[index + 1]
        if (!(x >= 0f && x < width && y >= 0f && y < height)) return false
    }
    val dx = detection[4] - detection[6]
    val dy = detection[5] - detection[7]
    return dx * dx + dy * dy >= 1f
}

/** Real native inference. Outputs remain transient; this does not establish identity or consent. */
class OpenCvFaceAnalyzer private constructor(private val application: Context) {
    private var detector: FaceDetectorYN? = null
    private var recognizer: FaceRecognizerSF? = null

    fun detect(bitmap: Bitmap): List<FaceRegion> =
        Collections.unmodifiableList(process(bitmap, false).map { it.region })

    fun analyze(bitmap: Bitmap): List<FaceObservation> =
        Collections.unmodifiableList(process(bitmap, true).map { FaceObservation(it.region, requireNotNull(it.embedding)) })

    /** Reject group photos before creating any identity features. No identity/liveness assertion. */
    fun analyzeSingleFace(bitmap: Bitmap): FaceObservation? = process(bitmap, true, singleFaceOnly = true)
        .singleOrNull()?.let { FaceObservation(it.region, requireNotNull(it.embedding)) }

    @Synchronized
    private fun process(bitmap: Bitmap, identityFeatures: Boolean, singleFaceOnly: Boolean = false): List<WorkObservation> {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Run face analysis on its worker" }
        if (bitmap.isRecycled || bitmap.config == Bitmap.Config.HARDWARE || bitmap.width <= 0 || bitmap.height <= 0 || bitmap.width.toLong() * bitmap.height > MAX_INPUT_PIXELS) {
            throw FaceAnalysisException(FaceAnalysisException.Reason.INVALID_IMAGE)
        }
        ensureModels(false)
        var ownedInput: Bitmap? = null
        val rgba = Mat(); val bgr = Mat(); val detections = Mat()
        try {
            val edge = max(bitmap.width, bitmap.height)
            val ratio = minOf(1.0, MAX_EDGE.toDouble() / edge)
            val width = max(1, (bitmap.width * ratio).roundToInt())
            val height = max(1, (bitmap.height * ratio).roundToInt())
            val input = if (bitmap.config == Bitmap.Config.ARGB_8888 && ratio == 1.0 && !bitmap.hasAlpha() && bitmap.colorSpace?.isSrgb == true) bitmap else {
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                    ownedInput = it
                    // Composite transparency consistently and convert wide-gamut sources to sRGB.
                    it.eraseColor(android.graphics.Color.BLACK)
                    Canvas(it).drawBitmap(bitmap, null, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
                    it.setHasAlpha(false)
                }
            }
            Utils.bitmapToMat(input, rgba)
            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
            val activeDetector = requireNotNull(detector)
            activeDetector.setInputSize(Size(bgr.cols().toDouble(), bgr.rows().toDouble()))
            activeDetector.detect(bgr, detections)
            if (detections.rows() > MAX_FACES) throw FaceAnalysisException(FaceAnalysisException.Reason.TOO_MANY_FACES)
            if (singleFaceOnly && detections.rows() != 1) return emptyList()
            if (identityFeatures && detections.rows() > 0) ensureModels(true)
            val found = mutableListOf<WorkObservation>()
            for (index in 0 until detections.rows()) {
                require(detections.cols() >= 15 && detections.depth() == CvType.CV_32F)
                val values = FloatArray(15) { Float.NaN }
                detections.get(index, 0, values)
                require(values.all(Float::isFinite) && values[2] > 0 && values[3] > 0 && values[14] in 0f..1f)
                val left = (values[0] / bgr.cols()).coerceIn(0f, 1f)
                val top = (values[1] / bgr.rows()).coerceIn(0f, 1f)
                val right = ((values[0] + values[2]) / bgr.cols()).coerceIn(0f, 1f)
                val bottom = ((values[1] + values[3]) / bgr.rows()).coerceIn(0f, 1f)
                if (right <= left || bottom <= top) continue
                if (identityFeatures && !canAlignIdentity(values, bgr.cols(), bgr.rows())) continue
                val region = FaceRegion(left, top, right, bottom, values[14])
                var embedding: FaceEmbedding? = null
                if (identityFeatures) {
                    val row = detections.row(index); val aligned = Mat(); val feature = Mat()
                    try {
                        requireNotNull(recognizer).alignCrop(bgr, row, aligned)
                        requireNotNull(recognizer).feature(aligned, feature)
                        require(feature.depth() == CvType.CV_32F && feature.channels() == 1 && feature.total() == 128L)
                        val vector = FloatArray(128) { Float.NaN }
                        try {
                            feature.get(0, 0, vector)
                            require(vector.all(Float::isFinite))
                            embedding = FaceEmbedding(MODEL_VERSION, vector)
                        } finally { vector.fill(0f) }
                    } finally {
                        try { if (!feature.empty()) feature.setTo(Scalar.all(0.0)) }
                        finally { feature.release(); aligned.release(); row.release() }
                    }
                }
                found.add(WorkObservation(region, embedding))
            }
            return Collections.unmodifiableList(found)
        } catch (error: FaceAnalysisException) {
            throw error
        } catch (_: Exception) {
            // Do not propagate native messages, photo contents or feature arrays.
            throw FaceAnalysisException(FaceAnalysisException.Reason.INFERENCE_FAILED)
        } finally {
            detections.release(); bgr.release(); rgba.release()
            ownedInput?.recycle()
        }
    }

    private fun ensureModels(identityFeatures: Boolean) {
        if (detector != null && (!identityFeatures || recognizer != null)) return
        try {
            check(OpenCVLoader.initLocal())
            if (detector == null) {
                val file = verifiedModel("face_detection_yunet_2023mar.onnx", DETECTOR_SHA, 232_589)
                detector = FaceDetectorYN.create(file.absolutePath, "", Size(320.0, 320.0), .9f, .3f, 1000, Dnn.DNN_BACKEND_OPENCV, Dnn.DNN_TARGET_CPU)
            }
            if (identityFeatures && recognizer == null) {
                val file = verifiedModel("face_recognition_sface_2021dec.onnx", RECOGNIZER_SHA, 38_696_353)
                recognizer = FaceRecognizerSF.create(file.absolutePath, "", Dnn.DNN_BACKEND_OPENCV, Dnn.DNN_TARGET_CPU)
            }
        } catch (_: LinkageError) {
            throw FaceAnalysisException(FaceAnalysisException.Reason.MODEL_UNAVAILABLE)
        } catch (_: Exception) {
            throw FaceAnalysisException(FaceAnalysisException.Reason.MODEL_UNAVAILABLE)
        }
    }

    private fun verifiedModel(name: String, sha: String, expectedBytes: Long): File {
        val directory = File(application.noBackupFilesDir, "face-models-v1")
        check(directory.isDirectory || directory.mkdirs())
        val file = File(directory, name)
        fun digestFile(): Boolean = file.isFile && file.length() == expectedBytes && file.inputStream().use { stream ->
            val digest = MessageDigest.getInstance("SHA-256"); val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = stream.read(buffer); if (read < 0) break
                total += read
                if (total > expectedBytes) return@use false
                digest.update(buffer, 0, read)
            }
            total == expectedBytes && digest.digest().joinToString("") { "%02x".format(it) } == sha
        }
        if (digestFile()) return file
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            val digest = MessageDigest.getInstance("SHA-256"); var total = 0L
            application.assets.open("models/$name").use { source ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = source.read(buffer); if (read < 0) break
                    total += read; check(total <= expectedBytes)
                    digest.update(buffer, 0, read); output.write(buffer, 0, read)
                }
            }
            check(total == expectedBytes && digest.digest().joinToString("") { "%02x".format(it) } == sha)
            atomic.finishWrite(output)
        } catch (error: Exception) { atomic.failWrite(output); throw error }
        return file
    }

    companion object {
        const val MODEL_VERSION = "ocv413-sface1-0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79"
        const val DETECTOR_SHA = "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4"
        const val RECOGNIZER_SHA = "0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79"
        const val MAX_EDGE = 1280
        const val MAX_FACES = 32
        const val MAX_INPUT_PIXELS = 4_500_000L
        private var shared: OpenCvFaceAnalyzer? = null
        @Synchronized fun get(context: Context): OpenCvFaceAnalyzer = shared ?: OpenCvFaceAnalyzer(context.applicationContext).also { shared = it }
    }
}
