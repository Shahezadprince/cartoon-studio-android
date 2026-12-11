package org.open.cartoonstudio

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.util.Log
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.io.FileOutputStream
import java.nio.FloatBuffer
import java.util.Locale

class VideoCartoonizer(private val context: Context) {
    companion object {
        private const val FPS = 12
        private const val MODEL_SIZE = 512
        private const val TAG = "CartoonStudio"
    }

    fun convert(
        uri: Uri,
        mode: String,
        style: String,
        onStage: (String) -> Unit,
        onProgress: (Int, Int) -> Unit
    ): String {
        onStage("Copying selected video…")
        val work = File(context.cacheDir, "cartoon_${System.currentTimeMillis()}").apply { mkdirs() }
        val input = File(work, "input.mp4")
        context.contentResolver.openInputStream(uri)?.use { source ->
            input.outputStream().use { target -> source.copyTo(target) }
        } ?: error("Cannot read selected video.")
        require(input.length() > 0L) { "Selected video is empty or inaccessible." }

        onStage("Reading video information…")
        val (sourceW, sourceH) = videoSize(input)
        // Preserve the source aspect ratio while capping the longest edge.
        val scale = 1280.0 / maxOf(sourceW, sourceH)
        val outW = ((sourceW * scale).toInt().coerceAtLeast(2) / 2) * 2
        val outH = ((sourceH * scale).toInt().coerceAtLeast(2) / 2) * 2
        val framesDir = File(work, "frames").apply { mkdirs() }
        val outputDir = File(work, "styled").apply { mkdirs() }

        onStage("Extracting video frames with FFmpeg…")
        val extract = "-y -i ${q(input)} -vf \"fps=$FPS,scale=$outW:$outH:force_original_aspect_ratio=decrease\" -vsync 0 ${q(File(framesDir, "frame_%06d.png"))}"
        runFfmpeg(extract)
        val frames = framesDir.listFiles { f -> f.extension.lowercase(Locale.US) == "png" }
            ?.sortedBy { it.name } ?: emptyList()
        require(frames.isNotEmpty()) { "No video frames could be extracted." }

        val aiMode = mode == "AI Driven"
        var env: OrtEnvironment? = null
        var options: OrtSession.SessionOptions? = null
        var session: OrtSession? = null
        if (aiMode) {
            require(style == "Hayao Anime") { "This AI style is not installed yet." }
            onStage("Loading Hayao AI model…")
            env = OrtEnvironment.getEnvironment()
            val model = File(context.cacheDir, "hayao.onnx")
            if (!model.exists()) context.assets.open("hayao.onnx").use { src ->
                model.outputStream().use { dst -> src.copyTo(dst) }
            }
            options = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setInterOpNumThreads(1)
            }
            onStage("Initialising AI inference engine…")
            session = env.createSession(model.absolutePath, options)
        } else {
            onStage("Preparing offline $style filter…")
        }
        try {
            frames.forEachIndexed { index, frameFile ->
                if (index == 0 && aiMode) onStage("Hayao AI model is running on the first frame…")
                val bitmap = BitmapFactory.decodeFile(frameFile.absolutePath)
                    ?: error("Cannot decode frame ${frameFile.name}")
                val stylised = if (aiMode) {
                    runHayaoPreservingAspect(env!!, session!!, bitmap)
                } else {
                    applyOfflineStyle(bitmap, style)
                }
                val full = if (stylised.width == outW && stylised.height == outH) stylised
                    else Bitmap.createScaledBitmap(stylised, outW, outH, true)
                FileOutputStream(File(outputDir, frameFile.name)).use {
                    full.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                bitmap.recycle()
                if (full !== stylised) full.recycle()
                stylised.recycle()
                onProgress(index + 1, frames.size)
            }
        } finally {
            session?.close()
            options?.close()
            env?.close()
        }

        onStage("Encoding stylised video…")
        val silent = File(work, "silent.mp4")
        val encode = "-y -framerate $FPS -i ${q(File(outputDir, "frame_%06d.png"))} -c:v mpeg4 -q:v 3 -pix_fmt yuv420p ${q(silent)}"
        runFfmpeg(encode)

        onStage("Restoring original audio…")
        val final = File(work, "final.mp4")
        val mux = "-y -i ${q(silent)} -i ${q(input)} -map 0:v:0 -map 1:a? -c:v copy -c:a aac -b:a 128k -shortest -movflags +faststart ${q(final)}"
        runFfmpeg(mux)

        onStage("Saving result to Movies/CartoonStudio…")
        return saveToMovies(final)
    }

    private fun applyOfflineStyle(source: Bitmap, style: String): Bitmap {
        if (style == "Pixel Art") {
            val tiny = Bitmap.createScaledBitmap(source, (source.width / 12).coerceAtLeast(1), (source.height / 12).coerceAtLeast(1), false)
            return Bitmap.createScaledBitmap(tiny, source.width, source.height, false).also { tiny.recycle() }
        }
        val width = source.width
        val height = source.height
        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, 0, 0, width, height)
        val original = pixels.copyOf()
        fun channel(v: Int, levels: Int): Int {
            val step = 255f / (levels - 1)
            return (kotlin.math.round(v / step) * step).toInt().coerceIn(0, 255)
        }
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                val c = original[i]
                var r = (c shr 16) and 255
                var g = (c shr 8) and 255
                var b = c and 255
                val lum = (0.299f * r + 0.587f * g + 0.114f * b).toInt()
                when (style) {
                    "Classic Cartoon" -> {
                        r = channel(r, 5); g = channel(g, 5); b = channel(b, 5)
                        val edge = if (x > 0 && y > 0) {
                            val left = original[i - 1]; val up = original[i - width]
                            kotlin.math.abs(lum - (0.299f * ((left shr 16) and 255) + 0.587f * ((left shr 8) and 255) + 0.114f * (left and 255)).toInt()) +
                            kotlin.math.abs(lum - (0.299f * ((up shr 16) and 255) + 0.587f * ((up shr 8) and 255) + 0.114f * (up and 255)).toInt())
                        } else 0
                        if (edge > 55) { r = 20; g = 20; b = 25 }
                    }
                    "Comic Book" -> {
                        r = channel((r * 1.18f).toInt().coerceIn(0,255), 4)
                        g = channel((g * 1.12f).toInt().coerceIn(0,255), 4)
                        b = channel((b * 1.08f).toInt().coerceIn(0,255), 4)
                        if (x > 0 && y > 0 && kotlin.math.abs(lum - (0.299f * ((original[i-1] shr 16) and 255) + 0.587f * ((original[i-1] shr 8) and 255) + 0.114f * (original[i-1] and 255)).toInt()) > 42) { r/=3; g/=3; b/=3 }
                    }
                    "Watercolor" -> {
                        r = ((r + g) / 2 + 35).coerceIn(0,255)
                        g = ((g + b) / 2 + 25).coerceIn(0,255)
                        b = ((b + r) / 2 + 20).coerceIn(0,255)
                    }
                    "Pencil Sketch" -> {
                        val shade = (255 - lum).coerceIn(0,255)
                        val next = if (x + 1 < width) original[i + 1] else c
                        val nextLum = (0.299f * ((next shr 16) and 255) + 0.587f * ((next shr 8) and 255) + 0.114f * (next and 255)).toInt()
                        val edge = kotlin.math.abs(lum - nextLum)
                        val v = (255 - (shade * (1f - edge / 255f) * 0.75f)).toInt().coerceIn(0,255)
                        r = v; g = v; b = v
                    }
                    "Retro Cartoon" -> {
                        r = channel((r * 1.12f + 18).toInt().coerceIn(0,255), 5)
                        g = channel((g * 1.02f + 12).toInt().coerceIn(0,255), 5)
                        b = channel((b * 0.88f + 8).toInt().coerceIn(0,255), 4)
                    }
                    "Flat Vector" -> {
                        r = channel(r, 3); g = channel(g, 3); b = channel(b, 3)
                    }
                }
                pixels[i] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    // Letterbox for the square AI tensor instead of distorting the source frame.
    private fun runHayaoPreservingAspect(env: OrtEnvironment, session: OrtSession, source: Bitmap): Bitmap {
        val scale = minOf(MODEL_SIZE.toFloat() / source.width, MODEL_SIZE.toFloat() / source.height)
        val scaledW = (source.width * scale).toInt().coerceAtLeast(1)
        val scaledH = (source.height * scale).toInt().coerceAtLeast(1)
        val left = (MODEL_SIZE - scaledW) / 2
        val top = (MODEL_SIZE - scaledH) / 2
        val resized = Bitmap.createScaledBitmap(source, scaledW, scaledH, true)
        val square = Bitmap.createBitmap(MODEL_SIZE, MODEL_SIZE, Bitmap.Config.ARGB_8888)
        Canvas(square).apply {
            drawColor(android.graphics.Color.BLACK)
            drawBitmap(resized, left.toFloat(), top.toFloat(), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        resized.recycle()
        val inferred = try { runModel(env, session, square) } finally { square.recycle() }
        val content = Bitmap.createBitmap(inferred, left, top, scaledW, scaledH)
        inferred.recycle()
        return if (content.width == source.width && content.height == source.height) content
            else Bitmap.createScaledBitmap(content, source.width, source.height, true).also { content.recycle() }
    }

    private fun runModel(env: OrtEnvironment, session: OrtSession, bitmap: Bitmap): Bitmap {
        val width = MODEL_SIZE
        val height = MODEL_SIZE
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val data = FloatArray(width * height * 3)
        var offset = 0
        for (pixel in pixels) {
            data[offset++] = (((pixel shr 16) and 0xff) / 127.5f) - 1f
            data[offset++] = (((pixel shr 8) and 0xff) / 127.5f) - 1f
            data[offset++] = ((pixel and 0xff) / 127.5f) - 1f
        }

        val inputName = session.inputNames.first()
        OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(data),
            longArrayOf(1, height.toLong(), width.toLong(), 3)
        ).use { inputTensor ->
            session.run(mapOf(inputName to inputTensor)).use { result ->
                val outputTensor = result[0] as? OnnxTensor
                    ?: error("Hayao model returned an unsupported output tensor.")
                val output = outputTensor.floatBuffer
                val expectedValues = width * height * 3
                require(output.remaining() >= expectedValues) {
                    "Unexpected Hayao output size: expected $expectedValues values, got ${output.remaining()}."
                }
                val outputPixels = IntArray(width * height)
                for (i in outputPixels.indices) {
                    val r = (((output.get(i * 3) + 1f) * 127.5f).toInt()).coerceIn(0, 255)
                    val g = (((output.get(i * 3 + 1) + 1f) * 127.5f).toInt()).coerceIn(0, 255)
                    val b = (((output.get(i * 3 + 2) + 1f) * 127.5f).toInt()).coerceIn(0, 255)
                    outputPixels[i] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
                }
                return Bitmap.createBitmap(outputPixels, width, height, Bitmap.Config.ARGB_8888)
            }
        }
    }

    private fun videoSize(file: File): Pair<Int, Int> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1280
            val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 720
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rotation == 90 || rotation == 270) rawH to rawW else rawW to rawH
        } finally {
            retriever.release()
        }
    }

    private fun saveToMovies(source: File): String {
        require(source.exists() && source.length() > 0L) { "Encoded output video is missing or empty." }
        val displayName = "CartoonStudio_${System.currentTimeMillis()}.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/CartoonStudio")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create output video in gallery.")
        try {
            context.contentResolver.openOutputStream(uri)?.use { output ->
                source.inputStream().use { it.copyTo(output) }
            } ?: error("Could not write output video.")
            if (Build.VERSION.SDK_INT >= 29) {
                val completed = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                context.contentResolver.update(uri, completed, null, null)
            }
        } catch (t: Throwable) {
            context.contentResolver.delete(uri, null, null)
            throw t
        }
        return displayName
    }

    private fun q(file: File): String = "'" + file.absolutePath.replace("'", "'\\''") + "'"

    private fun runFfmpeg(command: String) {
        Log.i(TAG, "FFmpeg command started")
        val session = FFmpegKit.execute(command)
        if (!ReturnCode.isSuccess(session.returnCode)) {
            error("FFmpeg failed: ${session.failStackTrace ?: session.allLogsAsString.takeLast(1200)}")
        }
    }
}
