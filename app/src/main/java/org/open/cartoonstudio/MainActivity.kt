package org.open.cartoonstudio

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.RadioGroup
import android.widget.RadioButton
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var convert: Button
    private lateinit var choose: Button
    private var selectedVideo: Uri? = null
    private var selectedMode = "AI Driven"
    private var selectedStyle = "Hayao Anime"
    private lateinit var aiModeButton: Button
    private lateinit var offlineModeButton: Button
    private lateinit var styleChoices: RadioGroup
    private val bg = Color.rgb(12, 15, 23)
    private val surface = Color.rgb(23, 28, 40)
    private val muted = Color.rgb(155, 164, 182)
    private val accent = Color.rgb(164, 143, 255)

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            selectedVideo = uri
            status.text = "Video selected. Ready to convert."
            choose.text = "Choose another video"
            convert.isEnabled = true
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) { }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        window.decorView.systemUiVisibility = 0

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(dp(20), dp(22), dp(20), dp(28))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val eyebrow = label("VIDEO STYLISATION STUDIO", 11f, accent, true).apply {
            letterSpacing = 0.12f
        }
        content.addView(eyebrow, matchWrap(bottom = 10))

        val title = label("Kalakar", 31f, Color.WHITE, true)
        content.addView(title, matchWrap(bottom = 5))
        content.addView(label("Turn your videos into animated artwork.", 14f, muted), matchWrap(bottom = 22))

        val hero = card()
        hero.setPadding(dp(18), dp(18), dp(18), dp(18))
        hero.addView(label("YOUR WORKSPACE", 11f, muted, true), matchWrap(bottom = 12))
        hero.addView(label("Hayao-inspired 2D", 21f, Color.WHITE, true), matchWrap(bottom = 5))
        hero.addView(label("AI-powered stylisation · Processed on your device", 13f, muted), matchWrap(bottom = 16))
        val modeTitle = label("PROCESSING MODE", 11f, muted, true)
        hero.addView(modeTitle, matchWrap(bottom = 8))
        val modes = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        aiModeButton = Button(this).apply {
            text = "AI DRIVEN"
            isAllCaps = false
            textSize = 11f
            setOnClickListener { selectMode("AI Driven") }
        }
        offlineModeButton = Button(this).apply {
            text = "OFFLINE"
            isAllCaps = false
            textSize = 11f
            setOnClickListener { selectMode("Offline") }
        }
        modes.addView(aiModeButton, LinearLayout.LayoutParams(0, dp(44), 1f))
        modes.addView(offlineModeButton, LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(8) })
        hero.addView(modes, matchWrap(bottom = 12))
        hero.addView(label("SELECT A STYLE", 11f, muted, true), matchWrap(bottom = 8))
        styleChoices = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
        }
        hero.addView(styleChoices, matchWrap())
        selectMode(selectedMode)
        content.addView(hero, matchWrap(bottom = 16))

        val settings = card()
        settings.setPadding(dp(18), dp(16), dp(18), dp(16))
        settings.addView(label("TARGET EXPORT PROFILE · NEXT ENGINE UPDATE", 10f, muted, true), matchWrap(bottom = 12))
        settings.addView(settingRow("Output resolution", "1080p · planned"))
        settings.addView(settingRow("Frame rate", "30 FPS · planned"))
        settings.addView(settingRow("Quality profile", "Balanced · planned"))
        settings.addView(settingRow("Audio", "Preserve original"))
        content.addView(settings, matchWrap(bottom = 18))

        choose = Button(this).apply {
            text = "Choose video"
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.WHITE)
            background = rounded(accent, 16f)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener { picker.launch(arrayOf("video/*")) }
        }
        content.addView(choose, matchWrap(bottom = 10))

        convert = Button(this).apply {
            text = "Start conversion"
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(48, 55, 72), 16f)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isEnabled = false
            alpha = 0.55f
            setOnClickListener { startConversion() }
        }
        content.addView(convert, matchWrap(bottom = 16))

        val activity = card()
        activity.setPadding(dp(16), dp(15), dp(16), dp(15))
        activity.addView(label("CONVERSION STATUS", 11f, muted, true), matchWrap(bottom = 9))
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(48, 55, 72))
            visibility = View.GONE
        }
        activity.addView(progress, matchWrap(bottom = 8))
        status = label("Choose a video to get started.", 13f, Color.WHITE)
        activity.addView(status)
        content.addView(activity, matchWrap(bottom = 18))

        content.addView(label("Private by design · Videos are processed locally", 12f, muted).apply {
            gravity = Gravity.CENTER
        }, matchWrap())

        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        // One-shot entrance motion only: no looping animations or background effects.
        content.alpha = 0f
        content.translationY = dp(8).toFloat()
        content.animate().alpha(1f).translationY(0f).setDuration(220)
            .setInterpolator(DecelerateInterpolator()).start()
    }

    private fun startConversion() {
        val uri = selectedVideo ?: return
        convert.isEnabled = false
        convert.alpha = 0.55f
        convert.text = "Converting…"
        progress.visibility = View.VISIBLE
        progress.progress = 0
        status.text = "Preparing your video…"

        lifecycleScope.launch {
            try {
                val output = withContext(Dispatchers.IO) {
                    VideoCartoonizer(this@MainActivity).convert(
                        uri,
                        mode = selectedMode,
                        style = selectedStyle,
                        onStage = { stage -> runOnUiThread { status.text = stage } },
                        onProgress = { done, total ->
                            runOnUiThread {
                                progress.progress = if (total > 0) done * 100 / total else 0
                                status.text = "Processing frame $done of $total"
                            }
                        }
                    )
                }
                status.text = "Complete. Saved in Movies/Kalakar/$output"
            } catch (t: Throwable) {
                android.util.Log.e("Kalakar", "Conversion failed", t)
                status.text = "Could not complete: ${t.message ?: t.javaClass.simpleName}"
            } finally {
                progress.visibility = View.GONE
                convert.text = "Start conversion"
                convert.isEnabled = selectedVideo != null
                convert.alpha = if (selectedVideo != null) 1f else 0.55f
            }
        }
    }

    private fun selectMode(mode: String) {
        selectedMode = mode
        val active = Color.rgb(164, 143, 255)
        val inactive = Color.rgb(39, 43, 59)
        aiModeButton.background = rounded(if (mode == "AI Driven") active else inactive, 12f)
        offlineModeButton.background = rounded(if (mode == "Offline") active else inactive, 12f)
        aiModeButton.setTextColor(if (mode == "AI Driven") Color.BLACK else Color.WHITE)
        offlineModeButton.setTextColor(if (mode == "Offline") Color.BLACK else Color.WHITE)

        // AI styles use the installed Hayao model with distinct post-processing treatments; offline styles use local filters.
        val styles = if (mode == "AI Driven") {
            listOf("Hayao Anime", "2D Anime", "3D Cartoon", "Pixar-like 3D", "Disney-inspired", "Comic Illustration", "Realistic Anime", "Watercolor AI", "Clay Animation", "Manga")
        } else {
            listOf("Classic Cartoon", "Comic Book", "Watercolor", "Pencil Sketch", "Retro Cartoon", "Flat Vector", "Pixel Art", "Oil Painting", "Neon Cartoon", "Vintage Film", "Charcoal Drawing", "Ink Outline", "Pop Art", "Low-Poly Art", "Sepia Cartoon", "Duotone", "Mosaic")
        }
        styleChoices.setOnCheckedChangeListener(null)
        styleChoices.removeAllViews()
        styles.forEachIndexed { index, style ->
            val option = RadioButton(this).apply {
                id = View.generateViewId()
                text = style
                textSize = 14f
                setTextColor(Color.WHITE)
                buttonTintList = android.content.res.ColorStateList.valueOf(active)
                setPadding(dp(8), dp(9), dp(8), dp(9))
                background = rounded(Color.rgb(31, 37, 51), 10f)
                layoutParams = RadioGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
                tag = style
            }
            styleChoices.addView(option)
            if (index == 0) option.isChecked = true
        }
        selectedStyle = styles.first()
        styleChoices.setOnCheckedChangeListener { group, checkedId ->
            val selected = group.findViewById<RadioButton>(checkedId)
            if (selected != null) selectedStyle = selected.tag as String
        }
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(surface, 20f)
        elevation = dp(2).toFloat()
    }

    private fun label(textValue: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = textValue
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        }

    private fun settingRow(name: String, value: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, dp(7))
        }
        row.addView(label(name, 13f, muted), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(label(value, 13f, Color.WHITE, true))
        return row
    }

    private fun chip(textValue: String, color: Int) = TextView(this).apply {
        text = textValue
        textSize = 10f
        setTextColor(color)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(10), 0, dp(10), 0)
        background = rounded(Color.rgb(39, 43, 59), 30f)
    }

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius.toInt()).toFloat()
    }

    private fun matchWrap(bottom: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(bottom) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).toInt()
}
