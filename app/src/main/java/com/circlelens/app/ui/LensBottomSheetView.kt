package com.circlelens.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Draggable Material-style bottom sheet hosted directly inside the VoiceInteractionSession.
 * Slides up with Google Lens results and slides smoothly back down on swipe-down or Back,
 * so the user never switches away from their current app.
 */
@SuppressLint("SetJavaScriptEnabled")
class LensBottomSheetView(
    context: Context,
    private val onDismissed: () -> Unit,
    private val onOpenExternal: () -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private val sheetContainer: LinearLayout
    private val progressBar: ProgressBar
    private val webView: WebView

    private var dragStartY = 0f
    private var isDismissing = false

    init {
        visibility = GONE
        setBackgroundColor(Color.argb(90, 0, 0, 0))

        // Tapping the dimmed space above the sheet slides it down
        setOnClickListener { slideDownAndDismiss() }

        val sheetHeight = (resources.displayMetrics.heightPixels * 0.72f).toInt()
        sheetContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E1F22"))
                val r = 24f * density
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            elevation = 16f * density
            isClickable = true
        }

        // Top drag handle bar + "Open in Lens" action
        val header = FrameLayout(context).apply {
            setPadding(
                (16 * density).toInt(),
                (10 * density).toInt(),
                (16 * density).toInt(),
                (10 * density).toInt()
            )
        }

        val handlePill = View(context).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#6E7278"))
                cornerRadius = 3f * density
            }
        }
        header.addView(
            handlePill,
            LayoutParams((40 * density).toInt(), (4 * density).toInt(), Gravity.CENTER)
        )

        val externalBtn = TextView(context).apply {
            text = "Lens ↗"
            textSize = 13f
            setTextColor(Color.parseColor("#8AB4F8"))
            setPadding(
                (10 * density).toInt(),
                (4 * density).toInt(),
                (10 * density).toInt(),
                (4 * density).toInt()
            )
            setOnClickListener { onOpenExternal() }
        }
        header.addView(
            externalBtn,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL)
        )

        setupDragGesture(header)

        progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (3 * density).toInt()
            )
        }

        webView = WebView(context).apply {
            setBackgroundColor(Color.parseColor("#1E1F22"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString =
                "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean = false

                override fun onPageFinished(view: WebView?, url: String?) {
                    progressBar.visibility = GONE
                }
            }
            webChromeClient = WebChromeClient()
        }

        sheetContainer.addView(
            header,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (44 * density).toInt()
            )
        )
        sheetContainer.addView(progressBar)
        sheetContainer.addView(
            webView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        addView(
            sheetContainer,
            LayoutParams(LayoutParams.MATCH_PARENT, sheetHeight, Gravity.BOTTOM)
        )
    }

    private fun setupDragGesture(dragHandle: View) {
        dragHandle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartY = event.rawY
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - dragStartY).coerceAtLeast(0f)
                    sheetContainer.translationY = dy
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (sheetContainer.translationY > 110f * density) {
                        slideDownAndDismiss()
                    } else {
                        sheetContainer.animate()
                            .translationY(0f)
                            .setDuration(160)
                            .setInterpolator(DecelerateInterpolator())
                            .start()
                    }
                    true
                }

                else -> false
            }
        }
    }

    fun showAndSearch(croppedBitmap: Bitmap, onFallbackExternal: () -> Unit) {
        isDismissing = false
        visibility = VISIBLE
        progressBar.visibility = VISIBLE
        webView.loadUrl("about:blank")

        // Slide up smoothly from the bottom
        val startOffset = (resources.displayMetrics.heightPixels * 0.75f)
        sheetContainer.translationY = startOffset
        alpha = 0f
        animate().alpha(1f).setDuration(180).start()
        sheetContainer.animate()
            .translationY(0f)
            .setDuration(220)
            .setInterpolator(DecelerateInterpolator())
            .start()

        val jpegBytes = ByteArrayOutputStream().use { out ->
            croppedBitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            out.toByteArray()
        }

        executor.execute {
            val resultUrl = uploadToGoogleLens(jpegBytes)
            mainHandler.post {
                if (isDismissing) return@post
                if (resultUrl != null) {
                    webView.loadUrl(resultUrl)
                } else {
                    onFallbackExternal()
                }
            }
        }
    }

    fun handleBack(): Boolean {
        if (visibility != VISIBLE) return false
        if (webView.canGoBack()) {
            webView.goBack()
            return true
        }
        slideDownAndDismiss()
        return true
    }

    fun slideDownAndDismiss() {
        if (isDismissing) return
        isDismissing = true
        val targetY = sheetContainer.height.toFloat().coerceAtLeast(600f * density)
        animate().alpha(0f).setDuration(180).start()
        sheetContainer.animate()
            .translationY(targetY)
            .setDuration(200)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                visibility = GONE
                webView.loadUrl("about:blank")
                onDismissed()
            }
            .start()
    }

    fun resetImmediate() {
        isDismissing = true
        visibility = GONE
        sheetContainer.translationY = 0f
        webView.loadUrl("about:blank")
    }

    private fun uploadToGoogleLens(jpegBytes: ByteArray): String? {
        val boundary = "----CircleLens${UUID.randomUUID()}"
        val endpoint = "https://lens.google.com/v3/upload?hl=en&st=${System.currentTimeMillis()}"
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                instanceFollowRedirects = false
                doOutput = true
                connectTimeout = 8000
                readTimeout = 10000
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                )
            }

            DataOutputStream(conn.outputStream).use { out ->
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"encoded_image\"; filename=\"crop.jpg\"\r\n")
                out.writeBytes("Content-Type: image/jpeg\r\n\r\n")
                out.write(jpegBytes)
                out.writeBytes("\r\n--$boundary--\r\n")
                out.flush()
            }

            val code = conn.responseCode
            val location = conn.getHeaderField("Location")
            if (code in 300..399 && !location.isNullOrBlank()) {
                location
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
