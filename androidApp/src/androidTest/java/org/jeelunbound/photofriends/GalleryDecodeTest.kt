package org.jeelunbound.photofriends

import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import org.jeelunbound.photofriends.gallery.EncodedMediaImage
import org.jeelunbound.photofriends.gallery.GalleryMatchJob
import org.jeelunbound.photofriends.gallery.MediaStorePhotoGuard
import org.junit.Assert.*
import org.junit.Test

class GalleryDecodeTest {
    @Test fun rejectsCorruptDataAndBoundsLargeFrames() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val guard = MediaStorePhotoGuard(runner.targetContext)
        val job = GalleryMatchJob()
        fun decode(data: ByteArray) = guard.decode(EncodedMediaImage(data.size, "unused"), job, data)
        assertThrows(java.io.IOException::class.java) { decode(byteArrayOf(0, 1, 2, 3)) }
        val source = Bitmap.createBitmap(4096, 2048, Bitmap.Config.RGB_565)
        val bytes = try {
            ByteArrayOutputStream().use {
                check(source.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally { source.recycle() }
        val start = SystemClock.elapsedRealtime()
        val result = decode(bytes)
        try {
            assertEquals(2048, result.width)
            assertEquals(1024, result.height)
            runner.sendStatus(2, Bundle().apply {
                putString("decode_probe", "ms=${SystemClock.elapsedRealtime()-start} bytes=${result.allocationByteCount}")
            })
        } finally { result.recycle() }
        job.cancel()
        assertThrows(org.jeelunbound.photofriends.gallery.GalleryScanAbort::class.java) { decode(bytes) }
    }
}
