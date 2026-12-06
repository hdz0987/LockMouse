package com.mouselock.app

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.*
import android.widget.ImageButton
import android.widget.FrameLayout
import androidx.core.app.NotificationCompat
import java.io.DataOutputStream

/**
 * Foreground service chạy overlay và xử lý chuột OTG.
 *
 * Cách hoạt động (cần root):
 *  - Dùng WindowManager để tạo overlay nổi trên tất cả app.
 *  - Lắng nghe sự kiện chuột qua GenericMotionEvent / KeyEvent trên overlay view.
 *  - Khi RIGHT_BUTTON xuống: ẩn con trỏ (qua shell su), bắt đầu tích lũy delta chuột.
 *  - Mỗi frame chuột di chuyển: inject MotionEvent TYPE_TOUCH vào tọa độ trên màn hình
 *    để Roblox nhận như vuốt tay thật.
 *  - Khi RIGHT_BUTTON lên: hiện lại con trỏ, dừng inject.
 *
 * Inject touch dùng lệnh shell:
 *   su -c "input touchscreen swipe x1 y1 x2 y2 duration"
 * hoặc /dev/input/eventX nếu cần độ trễ thấp hơn.
 */
class MouseLockService : Service() {

    companion object {
        const val TAG = "MouseLockService"
        const val CHANNEL_ID = "mouselock_channel"
        const val NOTIF_ID = 1
        const val ACTION_STOP = "com.mouselock.app.STOP"

        // Điểm neo của "ngón tay ảo" khi bắt đầu drag
        // Đặt giữa màn hình để còn chỗ vuốt sang 2 phía
        var anchorX = 540f
        var anchorY = 960f

        // Độ nhạy: pixels chuột → pixels swipe trên màn
        const val SENSITIVITY = 1.5f

        // Giới hạn swipe tính từ anchor trước khi reset
        const val SWIPE_MAX = 300f
    }

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: View
    private var screenWidth = 1080
    private var screenHeight = 1920

    // Trạng thái
    private var isLocked = false       // đang giữ chuột phải
    private var accX = 0f             // tích lũy delta X từ lần anchor cuối
    private var accY = 0f
    private var currentAnchorX = 0f  // vị trí ngón tay ảo đang đặt
    private var currentAnchorY = 0f

    // Pointer ID giả (dùng cho inject shell)
    private val POINTER_ID = 0

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification())

        val dm = DisplayMetrics()
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm.defaultDisplay.getRealMetrics(dm)
        screenWidth = dm.widthPixels
        screenHeight = dm.heightPixels
        anchorX = screenWidth / 2f
        anchorY = screenHeight / 2f

        this.windowManager = wm
        setupOverlay()
        Log.i(TAG, "MouseLockService started. Screen: ${screenWidth}x${screenHeight}")
    }

    // ─── Overlay ────────────────────────────────────────────────────────────

    private fun setupOverlay() {
        val inflater = LayoutInflater.from(this)
        overlayView = inflater.inflate(R.layout.overlay, null)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                WindowManager.LayoutParams.TYPE_SYSTEM_ALERT,
            // FLAG_NOT_FOCUSABLE: overlay không ăn focus bàn phím/chuột của game
            // FLAG_WATCH_OUTSIDE_TOUCH: nhận event ngoài vùng overlay
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.START
        params.x = 16
        params.y = 100

        // Bắt sự kiện chuột/generic motion trên toàn màn hình
        // Trick: tạo thêm một transparent full-screen view chỉ để nhận mouse event
        setupMouseCaptureView()

        windowManager.addView(overlayView, params)

        overlayView.findViewById<ImageButton>(R.id.btnClose)?.setOnClickListener {
            stopSelf()
        }
    }

    /**
     * Full-screen transparent view chỉ để bắt GenericMotionEvent và KeyEvent từ chuột.
     * FLAG_NOT_TOUCH_MODAL + FLAG_WATCH_OUTSIDE_TOUCH cho phép game vẫn nhận touch thường,
     * còn mouse event (source = SOURCE_MOUSE) được xử lý ở đây rồi chặn lại khi đang locked.
     */
    private fun setupMouseCaptureView() {
        val captureView = object : View(this) {
            override fun onGenericMotionEvent(event: MotionEvent): Boolean {
                return handleMouseMotion(event)
            }

            override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
                if (keyCode == KeyEvent.KEYCODE_BACK) return false
                return handleKeyDown(keyCode, event)
            }

            override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
                return handleKeyUp(keyCode, event)
            }
        }
        captureView.isFocusable = true
        captureView.isFocusableInTouchMode = true

        val captureParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                WindowManager.LayoutParams.TYPE_SYSTEM_ALERT,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSPARENT
        )
        windowManager.addView(captureView, captureParams)
        captureView.requestFocus()
    }

    // ─── Xử lý chuột ────────────────────────────────────────────────────────

    private fun handleMouseMotion(event: MotionEvent): Boolean {
        if (!isFromMouse(event)) return false

        when (event.action) {
            MotionEvent.ACTION_BUTTON_PRESS -> {
                if (event.actionButton == MotionEvent.BUTTON_SECONDARY) {
                    onRightButtonDown()
                    return true
                }
            }
            MotionEvent.ACTION_BUTTON_RELEASE -> {
                if (event.actionButton == MotionEvent.BUTTON_SECONDARY) {
                    onRightButtonUp()
                    return true
                }
            }
            MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_MOVE -> {
                if (isLocked) {
                    val dx = event.getAxisValue(MotionEvent.AXIS_RELATIVE_X)
                    val dy = event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y)
                    if (dx != 0f || dy != 0f) {
                        onMouseMove(dx, dy)
                        return true
                    }
                }
            }
        }
        // Khi đang locked, nuốt tất cả mouse event để con trỏ không hiện
        return isLocked
    }

    private fun handleKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // Một số driver chuột gửi RIGHT_BUTTON qua KeyEvent
        if (keyCode == KeyEvent.KEYCODE_BUTTON_2 || keyCode == KeyEvent.KEYCODE_FORWARD) {
            onRightButtonDown()
            return true
        }
        return false
    }

    private fun handleKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BUTTON_2 || keyCode == KeyEvent.KEYCODE_FORWARD) {
            onRightButtonUp()
            return true
        }
        return false
    }

    private fun isFromMouse(event: MotionEvent): Boolean {
        return event.source and InputDevice.SOURCE_MOUSE != 0 ||
                event.source and InputDevice.SOURCE_MOUSE_RELATIVE != 0
    }

    // ─── Logic khóa chuột ───────────────────────────────────────────────────

    private fun onRightButtonDown() {
        if (isLocked) return
        isLocked = true
        accX = 0f
        accY = 0f
        currentAnchorX = anchorX
        currentAnchorY = anchorY

        // Ẩn con trỏ chuột (cần root)
        runAsRoot("input mouse hide 2>/dev/null || true")
        // Bắt đầu "đặt ngón tay" xuống màn hình tại anchor
        injectTouchDown(currentAnchorX, currentAnchorY)
        Log.d(TAG, "Mouse locked at anchor (${currentAnchorX}, ${currentAnchorY})")
    }

    private fun onRightButtonUp() {
        if (!isLocked) return
        isLocked = false

        // Nhấc ngón tay ảo
        injectTouchUp(currentAnchorX + accX * SENSITIVITY,
            currentAnchorY + accY * SENSITIVITY)

        // Hiện lại con trỏ
        runAsRoot("input mouse show 2>/dev/null || true")
        Log.d(TAG, "Mouse unlocked")
    }

    private fun onMouseMove(dx: Float, dy: Float) {
        accX += dx
        accY += dy

        val touchX = (currentAnchorX + accX * SENSITIVITY).coerceIn(0f, screenWidth.toFloat())
        val touchY = (currentAnchorY + accY * SENSITIVITY).coerceIn(0f, screenHeight.toFloat())

        // Nếu ngón tay ảo sắp ra khỏi màn hình → reset anchor
        if (Math.abs(accX * SENSITIVITY) > SWIPE_MAX || Math.abs(accY * SENSITIVITY) > SWIPE_MAX) {
            // Nhấc rồi đặt lại ở giữa (nhanh, game không nhận khoảng trống)
            injectTouchUp(touchX, touchY)
            currentAnchorX = anchorX
            currentAnchorY = anchorY
            accX = 0f
            accY = 0f
            injectTouchDown(currentAnchorX, currentAnchorY)
            return
        }

        injectTouchMove(touchX, touchY)
    }

    // ─── Inject touch qua shell (root) ──────────────────────────────────────

    /**
     * Dùng lệnh "input touchscreen" vì nó không cần quyền inject qua API.
     * Với root, lệnh này chạy không bị chặn và Roblox nhận như touch thật.
     *
     * Hạn chế: có độ trễ ~5-10ms mỗi lệnh shell. Nếu cần độ trễ thấp hơn,
     * hãy dùng /dev/input/eventX trực tiếp (xem injectViaDev).
     */
    private fun injectTouchDown(x: Float, y: Float) {
        val xi = x.toInt()
        val yi = y.toInt()
        // swipe từ chính điểm đó sang chính điểm đó trong 1ms = touch down
        runAsRoot("input touchscreen swipe $xi $yi $xi $yi 1")
    }

    private fun injectTouchMove(x: Float, y: Float) {
        // Di chuyển từ anchor hiện tại đến vị trí mới
        val ax = currentAnchorX.toInt()
        val ay = currentAnchorY.toInt()
        val xi = x.toInt()
        val yi = y.toInt()
        runAsRoot("input touchscreen swipe $ax $ay $xi $yi 16")
    }

    private fun injectTouchUp(x: Float, y: Float) {
        // tap nhanh rồi nhấc = touch up
        val xi = x.toInt()
        val yi = y.toInt()
        runAsRoot("input touchscreen tap $xi $yi")
    }

    // ─── Root shell ─────────────────────────────────────────────────────────

    private var suProcess: Process? = null
    private var suOut: DataOutputStream? = null

    private fun runAsRoot(cmd: String) {
        try {
            if (suProcess == null || suOut == null) {
                suProcess = Runtime.getRuntime().exec("su")
                suOut = DataOutputStream(suProcess!!.outputStream)
            }
            suOut!!.writeBytes("$cmd\n")
            suOut!!.flush()
        } catch (e: Exception) {
            Log.e(TAG, "runAsRoot failed: $cmd", e)
            // Nếu process chết thì reset để lần sau tạo lại
            suProcess = null
            suOut = null
        }
    }

    // ─── Lifecycle ──────────────────────────────────────────────────────────

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) stopSelf()
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isLocked) onRightButtonUp()
        try { windowManager.removeView(overlayView) } catch (_: Exception) {}
        try { suOut?.writeBytes("exit\n"); suOut?.flush() } catch (_: Exception) {}
        try { suProcess?.destroy() } catch (_: Exception) {}
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ─── Notification ───────────────────────────────────────────────────────

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Mouse Lock", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Mouse Lock đang chạy")
            .setContentText("Giữ chuột phải để xoay camera")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
    }
}
