package cinecloud.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** L'IA qui regarde les aperçus, sur le téléphone. Une image à la fois, depuis un seul fil. */
class Eye(context: Context) : AutoCloseable {
    private val net = Interpreter(
        context.assets.open("nsfw.tflite").use { it.readBytes() }.let { ByteBuffer.allocateDirect(it.size).order(ByteOrder.nativeOrder()).put(it) },
        Interpreter.Options().setNumThreads(2),
    )
    private val input = ByteBuffer.allocateDirect(SIDE * SIDE * 3 * 4).order(ByteOrder.nativeOrder())
    private val pixels = IntArray(SIDE * SIDE)

    /** Parts de : dessin, hentai, ordinaire, porno, sexy. */
    fun scores(image: Bitmap): FloatArray {
        Bitmap.createScaledBitmap(image, SIDE, SIDE, true).getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE)
        input.rewind()
        for (p in pixels) for (shift in intArrayOf(16, 8, 0)) input.putFloat((p shr shift and 255) / 255f)
        input.rewind()
        return Array(1) { FloatArray(5) }.also { net.run(input, it) }[0]
    }

    fun nsfw(jpeg: ByteArray): Boolean {
        val s = scores(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return false)
        return s[1] + s[3] + s[4] >= 0.5f
    }

    override fun close() = net.close()

    private companion object { const val SIDE = 224 }
}
