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
        private const val FPS = 10
        private const val MODEL_SIZE = 512
        private const val TAG = "Kalakar"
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
        val scale = 960.0 / maxOf(sourceW, sourceH)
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
            onStage("Loading Hayao AI model…")
            env = OrtEnvironment.getEnvironment()
            val model = File(context.cacheDir, "hayao.onnx")
            if (!model.exists()) context.assets.open("hayao.onnx").use { src ->
                model.outputStream().use { dst -> src.copyTo(dst) }
            }
            options = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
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
                    val aiOutput = runHayaoPreservingAspect(env!!, session!!, bitmap)
                    val treatment = when (style) {
                        "Hayao Anime" -> null
                        "2D Anime", "Realistic Anime", "3D Cartoon", "Pixar-like 3D", "Disney-inspired",
                        "Comic Illustration", "Watercolor AI", "Clay Animation", "Manga" -> style
                        else -> error("Unsupported AI style: $style")
                    }
                    if (treatment == null) aiOutput else applyOfflineStyle(aiOutput, treatment).also { aiOutput.recycle() }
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
        val encode = "-y -threads 0 -framerate $FPS -i ${q(File(outputDir, "frame_%06d.png"))} -c:v mpeg4 -threads 0 -q:v 3 -pix_fmt yuv420p ${q(silent)}"
        runFfmpeg(encode)

        onStage("Restoring original audio…")
        val final = File(work, "final.mp4")
        val mux = "-y -i ${q(silent)} -i ${q(input)} -map 0:v:0 -map 1:a? -c:v copy -c:a aac -b:a 128k -shortest -movflags +faststart ${q(final)}"
        runFfmpeg(mux)

        onStage("Saving result to Movies/Kalakar…")
        return saveToMovies(final)
    }

    private fun applyOfflineStyle(source: Bitmap, style: String): Bitmap {
        if (style == "Pixel Art") {
            val small = Bitmap.createScaledBitmap(source, (source.width / 12).coerceAtLeast(1), (source.height / 12).coerceAtLeast(1), false)
            return Bitmap.createScaledBitmap(small, source.width, source.height, false).also { small.recycle() }
        }
        val w = source.width
        val h = source.height
        val p = IntArray(w * h)
        source.getPixels(p, 0, w, 0, 0, w, h)
        val original = p.copyOf()
        fun q(v: Int, levels: Int): Int {
            val step = 255f / (levels - 1)
            return (kotlin.math.round(v / step) * step).toInt().coerceIn(0, 255)
        }
        fun lum(c: Int) = (0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)).toInt()
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val c = original[i]
            var r = (c shr 16) and 255
            var g = (c shr 8) and 255
            var bl = c and 255
            val l = lum(c)
            val edge = kotlin.math.abs(l - lum(if (x > 0) original[i - 1] else c)) +
                kotlin.math.abs(l - lum(if (y > 0) original[i - w] else c))
            when (style) {
                "Classic Cartoon", "2D Anime", "Realistic Anime" -> {
                    val levels = if (style == "Realistic Anime") 8 else 5
                    r = q(r, levels); g = q(g, levels); bl = q(bl, levels)
                    if (edge > 55) { r = 18; g = 18; bl = 22 }
                }
                "Comic Book", "Comic Illustration" -> {
                    r = q((r * 1.15f).toInt().coerceIn(0,255), 4)
                    g = q((g * 1.12f).toInt().coerceIn(0,255), 4)
                    bl = q((bl * 1.08f).toInt().coerceIn(0,255), 4)
                    if (edge > 40) { r /= 3; g /= 3; bl /= 3 }
                }
                "Watercolor", "Watercolor AI" -> {
                    r = ((r * .72f + g * .20f + 22).toInt()).coerceIn(0,255)
                    g = ((g * .70f + bl * .18f + 25).toInt()).coerceIn(0,255)
                    bl = ((bl * .72f + r * .16f + 28).toInt()).coerceIn(0,255)
                }
                "Pencil Sketch", "Charcoal Drawing" -> {
                    val v = if (style == "Charcoal Drawing") (l * .55f + (255 - edge) * .45f).toInt() else (255 - (255 - l) * (1f - edge / 255f) * .78f).toInt()
                    r = v.coerceIn(0,255); g = r; bl = r
                }
                "Retro Cartoon" -> { r = q((r * 1.12f + 18).toInt().coerceIn(0,255),5); g = q((g * 1.02f + 12).toInt().coerceIn(0,255),5); bl = q((bl * .88f + 8).toInt().coerceIn(0,255),4) }
                "Flat Vector", "3D Cartoon", "Pixar-like 3D", "Disney-inspired", "Clay Animation" -> {
                    r = q((r * 1.06f).toInt().coerceIn(0,255),6); g = q((g * 1.06f).toInt().coerceIn(0,255),6); bl = q((bl * 1.06f).toInt().coerceIn(0,255),6)
                    if (style == "Clay Animation" && edge > 55) { r = (r*.7f).toInt(); g = (g*.7f).toInt(); bl = (bl*.7f).toInt() }
                }
                "Oil Painting" -> { r=q(r,7); g=q(g,7); bl=q(bl,7); if(edge>70){r=(r*.72f).toInt();g=(g*.72f).toInt();bl=(bl*.72f).toInt()} }
                "Neon Cartoon" -> { r=(r*1.35f+25).toInt().coerceIn(0,255); g=(g*1.18f+8).toInt().coerceIn(0,255); bl=(bl*1.45f+35).toInt().coerceIn(0,255); if(edge>38){r=20;g=245;bl=255} }
                "Vintage Film" -> { val nr=(.393f*r+.769f*g+.189f*bl).toInt(); val ng=(.349f*r+.686f*g+.168f*bl).toInt(); val nb=(.272f*r+.534f*g+.131f*bl).toInt(); r=(nr*.82f+24).toInt().coerceIn(0,255); g=(ng*.82f+18).toInt().coerceIn(0,255); bl=(nb*.72f+10).toInt().coerceIn(0,255) }
                "Ink Outline", "Manga" -> { val v=if(edge>30) 12 else if(l>185) 250 else 220; r=v;g=v;bl=v }
                "Pop Art" -> { r=if(l>160) 255 else 235; g=if(l>120) 45 else 35; bl=if((x/24+y/24)%2==0)170 else 35 }
                "Low-Poly Art" -> { r=q(r,4);g=q(g,4);bl=q(bl,4);if(edge>48){r=(r*.72f).toInt();g=(g*.72f).toInt();bl=(bl*.72f).toInt()} }
                "Sepia Cartoon" -> { r=(l*1.05f+35).toInt().coerceIn(0,255);g=(l*.88f+18).toInt().coerceIn(0,255);bl=(l*.62f+5).toInt().coerceIn(0,255);if(edge>52){r/=2;g/=2;bl/=2} }
                "Duotone" -> { val t=l/255f;r=(35+210*t).toInt();g=(18+115*t).toInt();bl=(95+145*t).toInt() }
                "Mosaic" -> { val sx=(x/10)*10;val sy=(y/10)*10;val sample=original[sy*w+sx];r=(sample shr 16)and 255;g=(sample shr 8)and 255;bl=sample and 255 }
                else -> error("Unsupported style: $style")
            }
            p[i] = (0xff shl 24) or (r shl 16) or (g shl 8) or bl
        }
        return Bitmap.createBitmap(p, w, h, Bitmap.Config.ARGB_8888)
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
        val displayName = "Kalakar_${System.currentTimeMillis()}.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Kalakar")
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
