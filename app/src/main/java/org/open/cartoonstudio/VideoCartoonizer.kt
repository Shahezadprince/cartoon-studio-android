package org.open.cartoonstudio

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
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
    }

    fun convert(uri: Uri, onProgress: (Int, Int) -> Unit): String {
        val work = File(context.cacheDir, "cartoon_${System.currentTimeMillis()}").apply { mkdirs() }
        val input = File(work, "input.mp4")
        context.contentResolver.openInputStream(uri)?.use { source ->
            input.outputStream().use { target -> source.copyTo(target) }
        } ?: error("Cannot read selected video.")

        val (sourceW, sourceH) = videoSize(input)
        val outW = if (sourceW >= sourceH) 1280 else 720
        val outH = if (sourceW >= sourceH) 720 else 1280
        val framesDir = File(work, "frames").apply { mkdirs() }
        val outputDir = File(work, "styled").apply { mkdirs() }

        val extract = "-y -i ${q(input)} -vf \"fps=$FPS,scale=$outW:$outH:force_original_aspect_ratio=decrease,pad=$outW:$outH:(ow-iw)/2:(oh-ih)/2\" -vsync 0 ${q(File(framesDir, "frame_%06d.png"))}"
        runFfmpeg(extract)
        val frames = framesDir.listFiles { f -> f.extension.lowercase(Locale.US) == "png" }
            ?.sortedBy { it.name } ?: emptyList()
        require(frames.isNotEmpty()) { "No video frames could be extracted." }

        val env = OrtEnvironment.getEnvironment()
        val model = File(context.cacheDir, "hayao.onnx")
        if (!model.exists()) context.assets.open("hayao.onnx").use { src ->
            model.outputStream().use { dst -> src.copyTo(dst) }
        }
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(3)
            setInterOpNumThreads(1)
        }
        val session = env.createSession(model.absolutePath, options)
        try {
            frames.forEachIndexed { index, frameFile ->
                val bitmap = BitmapFactory.decodeFile(frameFile.absolutePath)
                    ?: error("Cannot decode frame ${frameFile.name}")
                // The bundled Hayao model is trained/exported for a fixed 512x512 NHWC tensor.
                // Do not pass variable portrait/landscape tensor dimensions to this model.
                val small = Bitmap.createScaledBitmap(bitmap, MODEL_SIZE, MODEL_SIZE, true)
                val stylised = runModel(env, session, small)
                val full = Bitmap.createScaledBitmap(stylised, outW, outH, true)
                FileOutputStream(File(outputDir, frameFile.name)).use {
                    full.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                bitmap.recycle()
                if (small !== bitmap) small.recycle()
                stylised.recycle()
                full.recycle()
                onProgress(index + 1, frames.size)
            }
        } finally {
            session.close()
            options.close()
            env.close()
        }

        val silent = File(work, "silent.mp4")
        val encode = "-y -framerate $FPS -i ${q(File(outputDir, "frame_%06d.png"))} -c:v mpeg4 -q:v 3 -pix_fmt yuv420p ${q(silent)}"
        runFfmpeg(encode)

        val final = File(work, "final.mp4")
        val mux = "-y -i ${q(silent)} -i ${q(input)} -map 0:v:0 -map 1:a? -c:v copy -c:a aac -b:a 128k -shortest -movflags +faststart ${q(final)}"
        runFfmpeg(mux)
        return saveToMovies(final)
    }

    private fun runModel(env: OrtEnvironment, session: OrtSession, bitmap: Bitmap): Bitmap {
        val width = MODEL_SIZE
        val height = MODEL_SIZE
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        // AnimeGANv2 Hayao expects RGB, NHWC, float32 values normalised to [-1, 1].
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
                    "Unexpected Hayao output size: expected $expectedValues float values, got ${output.remaining()}."
                }

                // Read the flat NHWC output buffer, matching the reference Android processor.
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
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1280
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 720
            w to h
        } finally { retriever.release() }
    }

    private fun saveToMovies(source: File): String {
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
        context.contentResolver.openOutputStream(uri)?.use { output ->
            source.inputStream().use { it.copyTo(output) }
        } ?: error("Could not write output video.")
        if (Build.VERSION.SDK_INT >= 29) {
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
        }
        return displayName
    }

    private fun q(file: File): String = "'" + file.absolutePath.replace("'", "'\\''") + "'"

    private fun runFfmpeg(command: String) {
        val session = FFmpegKit.execute(command)
        if (!ReturnCode.isSuccess(session.returnCode)) {
            error("FFmpeg failed: ${session.failStackTrace ?: session.allLogsAsString.takeLast(1200)}")
        }
    }
}
