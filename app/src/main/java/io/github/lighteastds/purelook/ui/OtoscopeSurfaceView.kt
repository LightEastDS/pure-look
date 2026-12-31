package io.github.lighteastds.purelook.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.SurfaceHolder
import android.view.SurfaceView
import kotlin.math.min

/**
 * Low-latency SurfaceView for rendering otoscope MJPEG frames with circular/full masking,
 * smooth gyroscope rotation, horizontal left/right ear mirroring, pinch zoom, and pan.
 */
class OtoscopeSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : SurfaceView(context, attrs), SurfaceHolder.Callback {

    private val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.argb(90, 56, 189, 248)
    }
    private val clipPath = Path()

    @Volatile
    private var surfaceReady = false

    @Volatile
    var circularMode: Boolean = true
        set(value) {
            field = value
            redrawLatest()
        }

    @Volatile
    var mirrored: Boolean = false
        set(value) {
            field = value
            redrawLatest()
        }

    @Volatile
    var rotationDeg: Float = 0f

    @Volatile
    private var zoomScale: Float = 1.0f

    @Volatile
    private var panX: Float = 0f

    @Volatile
    private var panY: Float = 0f

    @Volatile
    private var latestBitmap: Bitmap? = null

    private val renderLock = Any()

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomScale = (zoomScale * detector.scaleFactor).coerceIn(1.0f, 3.0f)
                if (zoomScale <= 1.01f) {
                    panX = 0f
                    panY = 0f
                }
                redrawLatest()
                return true
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                zoomScale = 1.0f
                panX = 0f
                panY = 0f
                redrawLatest()
                return true
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                if (zoomScale > 1.01f) {
                    val maxPan = min(width, height) * (zoomScale - 1f) * 0.5f
                    panX = (panX - distanceX).coerceIn(-maxPan, maxPan)
                    panY = (panY - distanceY).coerceIn(-maxPan, maxPan)
                    redrawLatest()
                }
                return true
            }
        }
    )

    init {
        holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        redrawLatest()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        surfaceReady = true
        redrawLatest()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val scaled = scaleDetector.onTouchEvent(event)
        val gestured = gestureDetector.onTouchEvent(event)
        return scaled || gestured || super.onTouchEvent(event)
    }

    fun submitFrame(bitmap: Bitmap, angleDeg: Float) {
        rotationDeg = angleDeg
        latestBitmap = bitmap
        renderBitmap(bitmap)
    }

    fun getLatestRawBitmap(): Bitmap? = latestBitmap

    fun redrawLatest() {
        val bmp = latestBitmap ?: return
        renderBitmap(bmp)
    }

    private fun renderBitmap(bitmap: Bitmap) {
        if (!surfaceReady || bitmap.isRecycled) return
        synchronized(renderLock) {
            val canvas = try {
                holder.lockCanvas()
            } catch (_: Throwable) {
                null
            } ?: return

            try {
                drawOntoCanvas(canvas, canvas.width.toFloat(), canvas.height.toFloat(), bitmap, drawRing = true)
            } finally {
                try {
                    holder.unlockCanvasAndPost(canvas)
                } catch (_: Throwable) {
                }
            }
        }
    }

    /**
     * Renders a transformed snapshot matching the current rotation, mirror, and circular mask
     * for photo capture and MP4 video recording.
     */
    fun renderSnapshot(source: Bitmap, outWidth: Int, outHeight: Int): Bitmap {
        val out = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        drawOntoCanvas(canvas, outWidth.toFloat(), outHeight.toFloat(), source, drawRing = false)
        return out
    }

    private fun drawOntoCanvas(
        canvas: Canvas,
        viewW: Float,
        viewH: Float,
        bitmap: Bitmap,
        drawRing: Boolean
    ) {
        canvas.drawColor(Color.BLACK)
        if (viewW <= 0f || viewH <= 0f || bitmap.width <= 0 || bitmap.height <= 0) return

        val cx = viewW / 2f
        val cy = viewH / 2f
        val radius = min(viewW, viewH) * 0.46f

        canvas.save()
        if (circularMode) {
            clipPath.reset()
            clipPath.addCircle(cx, cy, radius, Path.Direction.CW)
            canvas.clipPath(clipPath)
        }

        // Apply pan, zoom, horizontal mirror, and gyroscope rotation around center
        canvas.translate(cx + panX, cy + panY)
        val scaleX = if (mirrored) -zoomScale else zoomScale
        canvas.scale(scaleX, zoomScale)
        canvas.rotate(rotationDeg)

        val bmpW = bitmap.width.toFloat()
        val bmpH = bitmap.height.toFloat()
        val baseScale = if (circularMode) {
            // Cover the circle nicely
            (radius * 2f) / min(bmpW, bmpH)
        } else {
            // Fit inside viewport
            min(viewW / bmpW, viewH / bmpH)
        }

        val drawW = bmpW * baseScale
        val drawH = bmpH * baseScale
        val dst = RectF(-drawW / 2f, -drawH / 2f, drawW / 2f, drawH / 2f)
        canvas.drawBitmap(bitmap, null, dst, drawPaint)
        canvas.restore()

        if (circularMode && drawRing) {
            canvas.drawCircle(cx, cy, radius, ringPaint)
        }
    }
}
