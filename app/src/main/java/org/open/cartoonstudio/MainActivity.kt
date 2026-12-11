package org.open.cartoonstudio

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var convert: Button
    private var selectedVideo: Uri? = null

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            selectedVideo = uri
            status.text = "Selected: ${uri.lastPathSegment ?: "video"}"
            convert.isEnabled = true
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            catch (_: Exception) { /* temporary grant remains valid for this run */ }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 48, 36, 32)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val title = TextView(this).apply {
            text = "Cartoon Studio"
            textSize = 27f
            setPadding(0, 0, 0, 12)
        }
        val subtitle = TextView(this).apply {
            text = "Offline video → Hayao-inspired 2D stylisation\\n720p canvas · 12 FPS · original audio"
            textSize = 15f
            setPadding(0, 0, 0, 28)
        }
        val choose = Button(this).apply {
            text = "Choose video"
            setOnClickListener { picker.launch(arrayOf("video/*")) }
        }
        convert = Button(this).apply {
            text = "Convert to Hayao 2D"
            isEnabled = false
            setOnClickListener { startConversion() }
        }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = ProgressBar.GONE
        }
        status = TextView(this).apply {
            text = "Choose a video to begin."
            textSize = 14f
            setPadding(0, 24, 0, 0)
        }
        listOf(title, subtitle, choose, convert, progress, status).forEach {
            layout.addView(it, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 12 })
        }
        setContentView(layout)
    }

    private fun startConversion() {
        val uri = selectedVideo ?: return
        convert.isEnabled = false
        progress.visibility = ProgressBar.VISIBLE
        progress.progress = 0
        status.text = "Preparing video… Keep this app open."
        lifecycleScope.launch {
            try {
                val output = withContext(Dispatchers.IO) {
                    VideoCartoonizer(this@MainActivity).convert(uri) { done, total ->
                        runOnUiThread {
                            progress.progress = if (total > 0) (done * 100 / total) else 0
                            status.text = "Stylising frame $done of $total…"
                        }
                    }
                }
                status.text = "Finished. Saved to Movies/CartoonStudio/${output}"
            } catch (e: OutOfMemoryError) {
                Log.e("CartoonStudio", "Not enough memory while converting video", e)
                status.text = "Not enough memory. Try a shorter video and close other apps."
            } catch (e: Exception) {
                Log.e("CartoonStudio", "Video conversion failed", e)
                status.text = "Conversion failed: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                progress.visibility = ProgressBar.GONE
                convert.isEnabled = selectedVideo != null
            }
        }
    }
}
