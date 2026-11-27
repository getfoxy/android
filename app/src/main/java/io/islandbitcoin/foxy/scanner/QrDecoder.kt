package io.islandbitcoin.foxy.scanner

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.camera.core.ImageProxy
import zxingcpp.BarcodeReader

/**
 * The one QR decoder (docs/ANDROID-MAPPING.md): zxing-cpp, which reads the
 * camera's luminance plane as CameraX hands it over, rotation included. QR
 * codes only, and the text only (iOS's `stringValue`): what it says is the
 * page's to decide, as for any scan. One per scanner, used from its analysis
 * thread.
 */
class QrDecoder {
    private val reader = BarcodeReader().apply {
        options.formats = setOf(BarcodeReader.Format.QR_CODE)
        options.tryHarder = true
        options.tryRotate = true
        options.tryInvert = true
        // the first code found is the one read (PERF-APP-09)
        options.maxNumberOfSymbols = 1
    }
    private var frame = 0L

    /**
     * The first QR code's text in a camera frame, or null. Three frames in four
     * are read in their middle square alone, dark-on-light only; the fourth
     * whole, light-on-dark as well ([ScanFrames], PERF-APP-09), so a code
     * anywhere in the frame, or an inverted one, is still read within four
     * frames.
     */
    fun decode(image: ImageProxy): String? {
        val plan = ScanFrames.plan(frame++, image.width, image.height)
        reader.options.tryInvert = plan.invert
        image.setCropRect(Rect(plan.left, plan.top, plan.right, plan.bottom))
        return first(reader.read(image))
    }

    /** The first QR code's text in a picture (the instrumented tests' fixtures), or null. */
    fun decode(bitmap: Bitmap, rotation: Int = 0): String? = first(reader.read(bitmap, Rect(0, 0, bitmap.width, bitmap.height), rotation))

    private fun first(results: List<BarcodeReader.Result>): String? =
        results.firstNotNullOfOrNull { r -> r.text?.takeIf { it.isNotEmpty() && r.error == null } }
}

/**
 * Which part of a camera frame the decoder reads, and whether it looks for a
 * light-on-dark code as well (PERF-APP-09). zxing-cpp reads on the CPU: a whole
 * frame with the inverted search costs about twice a frame without it, and the
 * middle square three quarters of the shorter side is a third of a 1080p frame.
 * The person points the camera at the code, so the middle is where it is; every
 * fourth frame is read whole and inverted too, so nothing a whole frame read
 * before goes unread for more than three frames.
 */
object ScanFrames {
    /** The middle square's side, as a share of the frame's shorter side. */
    const val MIDDLE = 0.75
    /** One frame in this many is read whole, with the inverted search. */
    const val WHOLE_EVERY = 4

    data class Plan(val left: Int, val top: Int, val right: Int, val bottom: Int, val invert: Boolean)

    fun plan(frame: Long, width: Int, height: Int): Plan {
        if (frame % WHOLE_EVERY == 0L || width <= 0 || height <= 0) return Plan(0, 0, maxOf(width, 0), maxOf(height, 0), true)
        val side = (minOf(width, height) * MIDDLE).toInt()
        val left = (width - side) / 2
        val top = (height - side) / 2
        return Plan(left, top, left + side, top + side, false)
    }
}
