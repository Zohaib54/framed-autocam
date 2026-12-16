package com.framed.autocam

import android.Manifest
import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var overlayView: FramingOverlayView
    private lateinit var btnScan: Button
    private lateinit var btnCapture: Button
    private lateinit var btnFilmLook: Button

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private lateinit var cameraExecutor: ExecutorService

    private var isAutoScanning = false
    private var activeTarget: FramingTarget? = null
    private var lockedFramesCount = 0
    private val requiredLockFrames = 14 // ~0.5 sec steady alignment triggers auto-shutter
    private var filmPresetIndex = 0
    private val filmPresets = listOf("NATURAL", "KODAK GOLD", "PORTRA 400", "MONO FILM")

    private val objectDetector by lazy {
        val options = ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .enableMultipleObjects()
            .build()
        ObjectDetection.getClient(options)
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera()
        else Toast.makeText(this, "Camera permission required", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        overlayView = findViewById(R.id.overlayView)
        btnScan = findViewById(R.id.btnScan)
        btnCapture = findViewById(R.id.btnCapture)
        btnFilmLook = findViewById(R.id.btnFilmLook)

        cameraExecutor = Executors.newSingleThreadExecutor()

        btnScan.setOnClickListener {
            isAutoScanning = !isAutoScanning
            lockedFramesCount = 0
            if (isAutoScanning) {
                btnScan.text = "STOP SCAN"
                overlayView.updateTarget(null, false, 0f, "Scanning scene for best shot...")
            } else {
                btnScan.text = "AUTO FRAME"
                activeTarget = null
                animateZoomTo(1.0f)
                overlayView.updateTarget(null, false, 0f, "Point at a scene & tap AUTO FRAME")
            }
        }

        btnCapture.setOnClickListener {
            capturePhoto()
        }

        btnFilmLook.setOnClickListener {
            filmPresetIndex = (filmPresetIndex + 1) % filmPresets.size
            btnFilmLook.text = "FILM: ${filmPresets[filmPresetIndex]}"
        }

        overlayView.onCustomFrameDrawn = { customRect ->
            val zoom = (1f / maxOf(customRect.width(), customRect.height())).coerceIn(1.0f, 3.5f)
            activeTarget = FramingTarget(
                normalizedBox = customRect,
                targetZoomRatio = zoom,
                panOffsetX = customRect.centerX() - 0.5f,
                panOffsetY = customRect.centerY() - 0.5f,
                aestheticScore = 90f
            )
            isAutoScanning = true
            btnScan.text = "STOP SCAN"
            animateZoomTo(zoom)
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .build()

            val imageAnalyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { analysis ->
                    analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                        processFrame(imageProxy)
                    }
                }

            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
            cameraProvider.unbindAll()
            camera = cameraProvider.bindToLifecycle(
                this, cameraSelector, preview, imageCapture, imageAnalyzer
            )
        }, ContextCompat.getMainExecutor(this))
    }

    @androidx.annotation.OptIn(ExperimentalGetImage::class)
    private fun processFrame(imageProxy: ImageProxy) {
        if (!isAutoScanning) {
            imageProxy.close()
            return
        }

        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            imageProxy.close()
            return
        }

        val rotation = imageProxy.imageInfo.rotationDegrees
        val inputImage = InputImage.fromMediaImage(mediaImage, rotation)

        objectDetector.process(inputImage)
            .addOnSuccessListener { detectedObjects ->
                val bmp = imageProxy.toBitmap()
                val maxZoom = camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 4.0f

                val normalizedBoxes = detectedObjects.map { obj ->
                    RectF(
                        obj.boundingBox.left.toFloat() / inputImage.width,
                        obj.boundingBox.top.toFloat() / inputImage.height,
                        obj.boundingBox.right.toFloat() / inputImage.width,
                        obj.boundingBox.bottom.toFloat() / inputImage.height
                    )
                }

                if (activeTarget == null) {
                    val target = CompositionAnalyzer.analyzeScene(bmp, normalizedBoxes, maxZoom)
                    activeTarget = target
                    runOnUiThread {
                        animateZoomTo(target.targetZoomRatio)
                    }
                }

                val target = activeTarget!!
                val offsetDist = hypot(target.panOffsetX, target.panOffsetY)

                val currentSubjectCenter = normalizedBoxes.firstOrNull()?.let {
                    Pair(it.centerX(), it.centerY())
                } ?: Pair(0.5f, 0.5f)

                val alignmentError = hypot(
                    currentSubjectCenter.first - target.normalizedBox.centerX(),
                    currentSubjectCenter.second - target.normalizedBox.centerY()
                )

                val isAligned = alignmentError < 0.14f || offsetDist < 0.08f
                if (isAligned) {
                    lockedFramesCount++
                } else {
                    lockedFramesCount = maxOf(0, lockedFramesCount - 1)
                }

                val progress = (lockedFramesCount.toFloat() / requiredLockFrames).coerceIn(0f, 1f)
                val directionHint = when {
                    isAligned -> "Hold steady... Capturing!"
                    target.panOffsetX < -0.06f -> "Move camera slightly LEFT ←"
                    target.panOffsetX > 0.06f -> "Move camera slightly RIGHT →"
                    target.panOffsetY < -0.06f -> "Tilt camera slightly UP ↑"
                    else -> "Tilt camera slightly DOWN ↓"
                }

                runOnUiThread {
                    overlayView.updateTarget(target.normalizedBox, isAligned, progress, directionHint)
                    if (lockedFramesCount >= requiredLockFrames) {
                        lockedFramesCount = 0
                        isAutoScanning = false
                        btnScan.text = "AUTO FRAME"
                        capturePhoto()
                    }
                }
            }
            .addOnCompleteListener {
                imageProxy.close()
            }
    }

    private fun animateZoomTo(targetZoom: Float) {
        val camControl: CameraControl = camera?.cameraControl ?: return
        val currentZoom = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1.0f
        if (abs(currentZoom - targetZoom) < 0.05f) return

        ValueAnimator.ofFloat(currentZoom, targetZoom).apply {
            duration = 650L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                camControl.setZoomRatio(anim.animatedValue as Float)
            }
            start()
        }
    }

    private fun capturePhoto() {
        val capture = imageCapture ?: return
        capture.takePicture(
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val rawBitmap = image.toBitmap()
                    image.close()

                    val styledBitmap = applyFilmLook(rawBitmap, filmPresets[filmPresetIndex])
                    saveBitmapToGallery(styledBitmap)

                    overlayView.updateTarget(null, false, 0f, "Shot saved! Tap AUTO FRAME for next")
                    Toast.makeText(this@MainActivity, "Aesthetic photo saved!", Toast.LENGTH_SHORT).show()
                }

                override fun onError(exception: ImageCaptureException) {
                    Toast.makeText(this@MainActivity, "Capture failed: ${exception.message}", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    private fun applyFilmLook(src: Bitmap, preset: String): Bitmap {
        if (preset == "NATURAL") return src
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val cm = ColorMatrix()

        when (preset) {
            "KODAK GOLD" -> {
                cm.set(floatArrayOf(
                    1.12f, 0.04f, 0f, 0f, 10f,
                    0f, 1.05f, 0.02f, 0f, 6f,
                    0f, 0f, 0.88f, 0f, -4f,
                    0f, 0f, 0f, 1f, 0f
                ))
            }
            "PORTRA 400" -> {
                cm.set(floatArrayOf(
                    1.05f, 0.03f, 0.02f, 0f, 12f,
                    0.02f, 1.03f, 0.02f, 0f, 10f,
                    0.01f, 0.02f, 0.98f, 0f, 8f,
                    0f, 0f, 0f, 1f, 0f
                ))
            }
            "MONO FILM" -> {
                cm.setSaturation(0f)
            }
        }
        paint.colorFilter = ColorMatrixColorFilter(cm)
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    private fun saveBitmapToGallery(bitmap: Bitmap) {
        val filename = "FRAMED_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FramedAutoCam")
            }
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
        contentResolver.openOutputStream(uri)?.use { out ->
            val stream = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)
            out.write(stream.toByteArray())
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}
