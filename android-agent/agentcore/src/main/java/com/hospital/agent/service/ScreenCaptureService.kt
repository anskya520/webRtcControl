package com.hospital.agent.service

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * 屏幕捕获服务
 * 使用MediaProjection + MediaCodec进行H.264硬编码屏幕推送
 * 支持截图和实时视频流
 */
class ScreenCaptureService {

    companion object {
        private const val TAG = "ScreenCaptureService"
        private const val VIDEO_BITRATE = 2_000_000 // 2Mbps
        private const val VIDEO_FRAME_RATE = 30
        private const val I_FRAME_INTERVAL = 1 // 每秒一个I帧

        /**
         * 检测 SurfaceControl.screenshot() 是否存在（方法签名是否存在）
         * 仅检测方法存在性，不代表有权限调用——实际可用性在 startCaptureSilently() 中通过测试调用确定
         */
        fun isSilentCaptureSupported(): Boolean {
            return try {
                val clazz = Class.forName("android.view.SurfaceControl")
                clazz.getDeclaredMethod("screenshot", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                true
            } catch (e: Exception) {
                false
            }
        }
    }

    // 是否使用静默截图模式（SurfaceControl.screenshot，无需MediaProjection弹窗）
    private var useSilentCapture = false

    // 是否使用DisplayManager直连模式（CAPTURE_VIDEO_OUTPUT权限，绕过MediaProjection）
    private var useDisplayManagerCapture = false

    // 屏幕实际捕获尺寸（在startCapture时根据真实分辨率设置）
    private var captureWidth = 0
    private var captureHeight = 0

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mediaCodec: MediaCodec? = null
    private var imageReader: ImageReader? = null

    private val captureScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var isStreaming = false
    private var isEncoding = false

    // 缓存上一帧——VirtualDisplay的AUTO_MIRROR模式只在屏幕变化时才产生新帧，
    // 屏幕静止时acquireLatestImage()返回null，此时重发上一帧确保Web端不黑屏
    @Volatile
    private var lastFrameData: ByteArray? = null

    private val encodeHandler = Handler(Looper.getMainLooper())
    private val screenFrameListeners = mutableListOf<(ByteArray) -> Unit>()
    private val screenshotListeners = mutableListOf<(ByteArray) -> Unit>()

    /**
     * 启动屏幕捕获（需要MediaProjection授权）
     */
    fun startCapture(context: Context, resultCode: Int, data: Intent) {
        try {
            val projectionManager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = projectionManager.getMediaProjection(resultCode, data)

            // 获取屏幕实际尺寸（1:1真实分辨率，不做缩放）
            val metrics = DisplayMetrics()
            val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            windowManager.defaultDisplay.getRealMetrics(metrics)

            captureWidth = metrics.widthPixels
            captureHeight = metrics.heightPixels

            // 创建ImageReader用于截图——直接用真实分辨率
            imageReader = ImageReader.newInstance(captureWidth, captureHeight, android.graphics.PixelFormat.RGBA_8888, 2)
            // 不设置onImageAvailableListener——如果设置，它会不断获取并关闭图片，
            // 导致takeScreenshot调用acquireLatestImage()时队列已空，返回null。
            // takeScreenshot方法中的acquireLatestImage()会自动处理图片获取和关闭。

            // 创建VirtualDisplay——直接用真实分辨率，无缩放
            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "ScreenCapture",
                captureWidth, captureHeight, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface, null, null
            )

            Log.i(TAG, "屏幕捕获初始化完成: ${captureWidth}x${captureHeight} (真实分辨率)")
        } catch (e: Exception) {
            Log.e(TAG, "屏幕捕获启动失败", e)
        }
    }

    /**
     * 静默启动屏幕捕获（系统签名应用，无需MediaProjection弹窗）
     * 通过 SurfaceControl.screenshot() 反射调用直接截取屏幕
     *
     * @param context 上下文
     * @return true=静默截图可用，false=权限不足需降级到MediaProjection
     */
    fun startCaptureSilently(context: Context): Boolean {
        return try {
            val metrics = DisplayMetrics()
            val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            windowManager.defaultDisplay.getRealMetrics(metrics)
            captureWidth = metrics.widthPixels
            captureHeight = metrics.heightPixels

            // 测试调用——实际截一帧看能不能拿到Bitmap
            val testBitmap = screenshotViaSurfaceControl(captureWidth, captureHeight)
            if (testBitmap != null) {
                testBitmap.recycle()
                useSilentCapture = true
                Log.i(TAG, "静默截图模式启用 (SurfaceControl): ${captureWidth}x${captureHeight}")
                true
            } else {
                Log.w(TAG, "SurfaceControl.screenshot() 返回null，可能缺少 READ_FRAME_BUFFER 权限")
                false
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "无 READ_FRAME_BUFFER 权限，无法静默截屏", e)
            false
        } catch (e: Exception) {
            Log.e(TAG, "静默截图初始化失败", e)
            false
        }
    }

    /**
     * 通过 DisplayManager 直接创建 VirtualDisplay 镜像屏幕
     * 需要 CAPTURE_VIDEO_OUTPUT 权限（系统签名应用自动获得）
     *
     * 与 MediaProjection 的区别：
     * - MediaProjection 需要用户授权弹窗（Android 10+ 强制要求）
     * - DisplayManager + CAPTURE_VIDEO_OUTPUT 无需弹窗，系统签名即自动获得权限
     * - 创建的 VirtualDisplay 效果完全一致，都能镜像屏幕
     *
     * @param context 上下文
     * @return true=成功创建VirtualDisplay，false=权限不足或不支持
     */
    fun startCaptureWithDisplayManager(context: Context): Boolean {
        return try {
            val metrics = DisplayMetrics()
            val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            windowManager.defaultDisplay.getRealMetrics(metrics)
            captureWidth = metrics.widthPixels
            captureHeight = metrics.heightPixels

            // 创建 ImageReader 接收屏幕帧
            imageReader = ImageReader.newInstance(captureWidth, captureHeight, android.graphics.PixelFormat.RGBA_8888, 2)

            // 直接通过 DisplayManager 创建 VirtualDisplay（绕过 MediaProjection）
            val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            virtualDisplay = displayManager.createVirtualDisplay(
                "ScreenCapture",
                captureWidth, captureHeight, metrics.densityDpi,
                imageReader?.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
            )

            if (virtualDisplay == null) {
                Log.w(TAG, "DisplayManager.createVirtualDisplay 返回null，可能缺少 CAPTURE_VIDEO_OUTPUT 权限")
                imageReader?.close()
                imageReader = null
                return false
            }

            useDisplayManagerCapture = true
            Log.i(TAG, "DisplayManager直连模式启用: ${captureWidth}x${captureHeight} (绕过MediaProjection)")
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "无 CAPTURE_VIDEO_OUTPUT 权限，无法通过DisplayManager直连", e)
            // 清理已创建的资源
            try {
                imageReader?.close()
                imageReader = null
                virtualDisplay?.release()
                virtualDisplay = null
            } catch (_: Exception) {}
            false
        } catch (e: Exception) {
            Log.e(TAG, "DisplayManager直连初始化失败", e)
            try {
                imageReader?.close()
                imageReader = null
                virtualDisplay?.release()
                virtualDisplay = null
            } catch (_: Exception) {}
            false
        }
    }

    /**
     * 通过反射调用 SurfaceControl.screenshot(int width, int height) 截图
     * 需要 READ_FRAME_BUFFER 权限（系统签名应用自动获得）
     *
     * @param width 截图宽度
     * @param height 截图高度
     * @return Bitmap 或 null（权限不足或方法不存在时）
     */
    private fun screenshotViaSurfaceControl(width: Int, height: Int): Bitmap? {
        return try {
            val clazz = Class.forName("android.view.SurfaceControl")
            val method = clazz.getDeclaredMethod(
                "screenshot",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            method.invoke(null, width, height) as? Bitmap
        } catch (e: NoSuchMethodException) {
            // 某些Android版本可能只有无参版本 screenshot()，尝试一下
            try {
                val clazz = Class.forName("android.view.SurfaceControl")
                val method = clazz.getDeclaredMethod("screenshot")
                val bitmap = method.invoke(null) as? Bitmap
                // 无参版本返回全屏Bitmap，需要缩放到目标尺寸
                bitmap?.let {
                    if (it.width != width || it.height != height) {
                        val scaled = Bitmap.createScaledBitmap(it, width, height, true)
                        it.recycle()
                        scaled
                    } else {
                        it
                    }
                }
            } catch (e2: Exception) {
                Log.e(TAG, "SurfaceControl.screenshot() 反射失败", e2)
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "SurfaceControl.screenshot() 调用失败", e)
            null
        }
    }

    /**
     * 初始化H.264硬编码器
     */
    private fun initEncoder(width: Int, height: Int) {
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BITRATE)
                setInteger(MediaFormat.KEY_FRAME_RATE, VIDEO_FRAME_RATE)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL)
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31)
            }

            mediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                // 创建输入Surface
                val inputSurface = createInputSurface()
                // 这里可以绑定到VirtualDisplay的Surface
                // virtualDisplay?.surface = inputSurface
                start()
            }

            Log.i(TAG, "H.264编码器初始化完成")
        } catch (e: Exception) {
            Log.e(TAG, "编码器初始化失败", e)
        }
    }

    /**
     * 开始屏幕流推送
     * 定期发送JPEG截图帧（兼容前端直接显示，无需H.264解码）
     */
    fun startStream(quality: String = "medium"): Boolean {
        if (isStreaming) return true

        try {
            isStreaming = true
            // 根据质量设置帧率和压缩率
            val (intervalMs, jpegQuality) = when (quality) {
                "low" -> Pair(500L, 50)
                "high" -> Pair(100L, 90)
                else -> Pair(200L, 70) // medium
            }
            captureScope.launch {
                startScreenshotLoop(intervalMs, jpegQuality)
            }
            Log.i(TAG, "屏幕流推送开始, 质量: $quality, 间隔: ${intervalMs}ms")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "启动屏幕流失败", e)
            return false
        }
    }

    /**
     * 截图循环 - 定期截取屏幕并通过frameListeners推送JPEG数据
     * 
     * VirtualDisplay的AUTO_MIRROR模式只在屏幕内容变化时产生新帧，
     * 屏幕静止时acquireLatestImage()返回null。此时需要重发上一帧，
     * 否则Web端在屏幕不变化时会黑屏。
     */
    private fun startScreenshotLoop(intervalMs: Long, jpegQuality: Int) {
        isEncoding = true
        var frameCount = 0
        var nullCount = 0
        Log.i(TAG, "截图循环启动: interval=${intervalMs}ms, quality=$jpegQuality, silent=$useSilentCapture, displayManager=$useDisplayManagerCapture")

        // MediaProjection 和 DisplayManager 模式需要等待VirtualDisplay完成第一帧渲染
        // 静默模式(SurfaceControl)不需要等待——每次调用直接返回当前画面
        if (!useSilentCapture) {
            try {
                Thread.sleep(500)
            } catch (e: InterruptedException) {
                return
            }
        }

        while (isEncoding && isStreaming) {
            try {
                val frameData = takeScreenshot(jpegQuality)
                if (frameData != null && frameData.isNotEmpty()) {
                    if (!useSilentCapture) {
                        lastFrameData = frameData
                    }
                    frameCount++
                    if (frameCount == 1 || frameCount % 50 == 0) {
                        Log.i(TAG, "已生成 ${frameCount} 帧, 最新帧大小: ${frameData.size} bytes")
                    }
                    screenFrameListeners.forEach { it(frameData) }
                } else {
                    nullCount++
                    if (!useSilentCapture) {
                        // MediaProjection模式：屏幕无变化时重发上一帧
                        if (nullCount == 1 || nullCount % 30 == 0) {
                            Log.i(TAG, "无新帧 (累计${nullCount}次) - 屏幕未变化, 重发上一帧")
                        }
                        lastFrameData?.let { cached ->
                            screenFrameListeners.forEach { it(cached) }
                        }
                    } else {
                        // 静默模式：screenshot() 不应该返回null，出现null说明有问题
                        if (nullCount == 1 || nullCount % 30 == 0) {
                            Log.w(TAG, "静默截图返回null (累计${nullCount}次)")
                        }
                    }
                }
                Thread.sleep(intervalMs)
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                Log.e(TAG, "截图循环异常", e)
            }
        }
        Log.i(TAG, "截图循环结束: 共生成 ${frameCount} 帧, null ${nullCount} 次")
    }

    /**
     * 停止屏幕流推送
     */
    fun stopStream() {
        isStreaming = false
        isEncoding = false
        lastFrameData = null
    }

    /**
     * 获取屏幕截图（JPEG格式）
     * 静默模式：通过 SurfaceControl.screenshot() 直接截图
     * MediaProjection模式：通过 ImageReader.acquireLatestImage() 获取帧
     *
     * @param quality JPEG压缩质量 1-100
     */
    fun takeScreenshot(quality: Int = 85): ByteArray? {
        return if (useSilentCapture) {
            takeScreenshotViaSurfaceControl(quality)
        } else {
            // MediaProjection 模式 和 DisplayManager 直连模式 都通过 ImageReader 截图
            takeScreenshotViaImageReader(quality)
        }
    }

    /**
     * 静默模式截图：SurfaceControl.screenshot() → Bitmap → JPEG
     * 每次调用都返回当前屏幕画面，不需要缓存上一帧
     */
    private fun takeScreenshotViaSurfaceControl(quality: Int): ByteArray? {
        return try {
            val bitmap = screenshotViaSurfaceControl(captureWidth, captureHeight) ?: return null
            val outputStream = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, outputStream)
            bitmap.recycle()
            outputStream.toByteArray()
        } catch (e: Exception) {
            Log.e(TAG, "SurfaceControl截图失败", e)
            null
        }
    }

    /**
     * MediaProjection模式截图：ImageReader.acquireLatestImage() → Bitmap → JPEG
     */
    private fun takeScreenshotViaImageReader(quality: Int): ByteArray? {
        return try {
            imageReader?.acquireLatestImage()?.use { image ->
                val planes = image.planes
                val buffer = planes[0].buffer
                val pixelStride = planes[0].pixelStride
                val rowStride = planes[0].rowStride
                val width = image.width
                val height = image.height

                // 处理rowStride填充：ImageReader的rowStride通常按64字节对齐，
                // 可能大于 width * pixelStride，需要裁剪掉填充部分
                val rowPadding = rowStride - width * pixelStride
                val bitmap: android.graphics.Bitmap

                if (rowPadding == 0) {
                    // 无填充，直接复制
                    bitmap = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
                    bitmap.copyPixelsFromBuffer(buffer)
                } else {
                    // 有填充，需要逐行复制去掉padding
                    val paddedWidth = width + rowPadding / pixelStride
                    bitmap = android.graphics.Bitmap.createBitmap(paddedWidth, height, android.graphics.Bitmap.Config.ARGB_8888)
                    bitmap.copyPixelsFromBuffer(buffer)
                    // 裁剪到实际尺寸
                    val cropped = android.graphics.Bitmap.createBitmap(bitmap, 0, 0, width, height)
                    bitmap.recycle()
                    // 压缩为JPEG
                    val outputStream = ByteArrayOutputStream()
                    cropped.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, outputStream)
                    cropped.recycle()
                    return outputStream.toByteArray()
                }

                // 压缩为JPEG
                val outputStream = ByteArrayOutputStream()
                bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, outputStream)
                bitmap.recycle()

                outputStream.toByteArray()
            }
        } catch (e: Exception) {
            Log.e(TAG, "截图失败", e)
            null
        }
    }

    /**
     * 添加屏幕帧监听器
     */
    fun addFrameListener(listener: (ByteArray) -> Unit) {
        screenFrameListeners.add(listener)
    }

    fun removeFrameListener(listener: (ByteArray) -> Unit) {
        screenFrameListeners.remove(listener)
    }

    /**
     * 停止屏幕捕获
     */
    fun stopCapture() {
        isStreaming = false
        isEncoding = false
        lastFrameData = null

        // 静默模式(SurfaceControl)无资源需要释放
        // MediaProjection模式 和 DisplayManager直连模式 需要释放 VirtualDisplay + ImageReader
        if (!useSilentCapture) {
            try {
                virtualDisplay?.release()
                imageReader?.close()
                mediaCodec?.stop()
                mediaCodec?.release()
                // mediaProjection 只在 MediaProjection 模式下存在，DisplayManager 模式为 null
                mediaProjection?.stop()
            } catch (e: Exception) {
                Log.e(TAG, "停止捕获异常", e)
            }
        }

        virtualDisplay = null
        imageReader = null
        mediaCodec = null
        mediaProjection = null
        useSilentCapture = false
        useDisplayManagerCapture = false
        captureScope.cancel()
    }

    // ===== 编码循环 =====

    private fun startEncodingLoop() {
        isEncoding = true
        while (isEncoding && isStreaming) {
            try {
                val bufferInfo = MediaCodec.BufferInfo()
                val outputBufferIndex = mediaCodec?.dequeueOutputBuffer(bufferInfo, 10000) ?: -1

                if (outputBufferIndex >= 0) {
                    val outputBuffer = mediaCodec?.getOutputBuffer(outputBufferIndex)
                    val encodedData = ByteArray(bufferInfo.size)
                    outputBuffer?.get(encodedData)
                    outputBuffer?.clear()

                    // 推送到所有监听器（WebSocket/WebRTC）
                    screenFrameListeners.forEach { it(encodedData) }

                    mediaCodec?.releaseOutputBuffer(outputBufferIndex, false)
                }
            } catch (e: Exception) {
                Log.e(TAG, "编码循环异常", e)
            }
        }
    }
}
