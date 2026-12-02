package com.quick.stealthtutor

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.util.Base64
import android.view.*
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class BubbleOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var bubbleRoot: FrameLayout
    private lateinit var tvAnswer: TextView
    private lateinit var params: WindowManager.LayoutParams

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var apiKey: String = ""
    private var isRunning = false
    private var screenW = 720
    private var screenH = 1280
    private var screenDpi = 320

    private val autoScanRunnable = object : Runnable {
        override fun run() {
            if (!isRunning) return
            captureAndSolve()
            handler.postDelayed(this, 5000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()
        apiKey = intent?.getStringExtra("API_KEY") ?: ""
        val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra("DATA", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("DATA")
        }

        if (resultCode == Activity.RESULT_OK && data != null) {
            setupProjection(resultCode, data)
            createStealthBubble()
            isRunning = true
            handler.postDelayed(autoScanRunnable, 1500L)
        }
        return START_NOT_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "stealth_bubble_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "Background Sync", NotificationManager.IMPORTANCE_MIN)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("System Service")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
        startForeground(101, notification)
    }

    private fun setupProjection(resultCode: Int, data: Intent) {
        val metrics = resources.displayMetrics
        screenW = metrics.widthPixels / 2
        screenH = metrics.heightPixels / 2
        screenDpi = metrics.densityDpi

        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mgr.getMediaProjection(resultCode, data)
        imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "ScreenScan", screenW, screenH, screenDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface, null, null
        )
    }

    private fun createStealthBubble() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        bubbleRoot = FrameLayout(this).apply {
            alpha = 0.28f
        }

        val boxBg = GradientDrawable().apply {
            setColor(Color.parseColor("#E6F2F4F8"))
            cornerRadius = dp(10).toFloat()
            setStroke(dp(1), Color.parseColor("#8064748B"))
        }

        tvAnswer = TextView(this).apply {
            text = "·"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#0F172A"))
            gravity = Gravity.CENTER
            background = boxBg
        }

        val boxParams = FrameLayout.LayoutParams(dp(42), dp(28)).apply {
            topMargin = dp(4)
            marginEnd = dp(4)
        }
        bubbleRoot.addView(tvAnswer, boxParams)

        val dotBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#94A3B8"))
        }
        val dotView = View(this).apply { background = dotBg }
        val dotParams = FrameLayout.LayoutParams(dp(9), dp(9)).apply {
            gravity = Gravity.TOP or Gravity.END
        }
        bubbleRoot.addView(dotView, dotParams)

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        params = WindowManager.LayoutParams(
            dp(46), dp(32), layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - dp(50)
            y = resources.displayMetrics.heightPixels / 3
        }

        bubbleRoot.setOnTouchListener(object : View.OnTouchListener {
            private var initX = 0
            private var initY = 0
            private var touchX = 0f
            private var touchY = 0f

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initX = params.x; initY = params.y
                        touchX = event.rawX; touchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = initX + (event.rawX - touchX).toInt()
                        params.y = initY + (event.rawY - touchY).toInt()
                        windowManager.updateViewLayout(bubbleRoot, params)
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (Math.abs(event.rawX - touchX) < 10 && Math.abs(event.rawY - touchY) < 10) {
                            captureAndSolve()
                        }
                        return true
                    }
                }
                return false
            }
        })

        windowManager.addView(bubbleRoot, params)
    }

    private fun captureAndSolve() {
        val image = imageReader?.acquireLatestImage() ?: return
        val planes = image.planes
        val buffer = planes[0].buffer
        val pixelStride = planes[0].pixelStride
        val rowStride = planes[0].rowStride
        val rowPadding = rowStride - pixelStride * screenW

        val bitmap = Bitmap.createBitmap(screenW + rowPadding / pixelStride, screenH, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(buffer)
        image.close()

        val cropped = Bitmap.createBitmap(bitmap, 0, 0, screenW, screenH)
        val out = ByteArrayOutputStream()
        cropped.compress(Bitmap.CompressFormat.JPEG, 60, out)
        val base64Img = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)

        val startTime = System.currentTimeMillis()
        handler.post { tvAnswer.text = "•••" }

        executor.execute {
            val letter = queryGeminiForSingleLetter(base64Img)
            val elapsed = System.currentTimeMillis() - startTime
            val waitMore = (3000L - elapsed).coerceAtLeast(0L)

            handler.postDelayed({
                if (letter.isNotEmpty()) {
                    tvAnswer.text = letter
                    handler.postDelayed({
                        if (tvAnswer.text == letter) tvAnswer.text = "·"
                    }, 3000L)
                } else {
                    tvAnswer.text = "·"
                }
            }, waitMore)
        }
    }

    private fun queryGeminiForSingleLetter(base64Image: String): String {
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                doOutput = true
                connectTimeout = 8000
                readTimeout = 8000
            }

            val prompt = "Nhìn câu hỏi trắc nghiệm trên màn hình. Chỉ trả về DUY NHẤT 1 chữ cái in thường của đáp án đúng (a, b, c, d hoặc e). Không giải thích, không số thứ tự, không dấu chấm."
            val payload = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", prompt))
                        put(JSONObject().put("inline_data", JSONObject().apply {
                            put("mime_type", "image/jpeg")
                            put("data", base64Image)
                        }))
                    })
                }))
            }

            conn.outputStream.use { it.write(payload.toString().toByteArray()) }
            val respText = conn.inputStream.bufferedReader().readText()
            val text = JSONObject(respText)
                .getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts")
                .getJSONObject(0).getString("text")
                .trim().lowercase()

            Regex("[a-e]").find(text)?.value ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacksAndMessages(null)
        virtualDisplay?.release()
        mediaProjection?.stop()
        if (::bubbleRoot.isInitialized) windowManager.removeView(bubbleRoot)
        super.onDestroy()
    }
}
