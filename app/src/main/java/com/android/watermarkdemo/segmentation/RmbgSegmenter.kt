package com.android.watermarkdemo.segmentation

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 抠图模型定义
 *
 * 每个模型的输入尺寸与预处理方式不同，JNI 侧按这些参数分支处理：
 * - RMBG-1.4: 1024 输入、letterbox 加黑边、仅 /255 归一化（套 ImageNet 会整图误判前景）
 * - u2netp:   320 输入、直接压扁、需要 ImageNet mean/std 归一化
 *
 * @author chiangyang
 */
enum class SegmenterModel(
    val assetFile: String,
    val inputSize: Int,
    val letterbox: Boolean,
    val imagenetNorm: Boolean,
    val displayName: String
) {
    RMBG_14("rmbg14.onnx", 1024, letterbox = true, imagenetNorm = false, displayName = "RMBG-1.4"),
    U2NETP("u2netp.onnx", 320, letterbox = false, imagenetNorm = true, displayName = "u²-netp 轻量")
}

/**
 * 多模型抠图器
 *
 * 通过 JNI 调用 C++ ONNX Runtime 推理，支持 [SegmenterModel] 中定义的多个模型：
 * [switchModel] 会先释放当前已加载的模型、再从 assets 加载新模型。
 * 输入任意尺寸 Bitmap，返回同尺寸的 alpha mask（0=背景, 255=主体）。
 *
 * @param context 应用上下文
 *
 * @author chiangyang
 */
class RmbgSegmenter(private val context: Context) {
    companion object {
        private const val TAG = "RmbgSegmenter"
        private const val NATIVE_LIB_NAME = "rmbg_engine"
        private const val DEFAULT_MASK_THRESHOLD = 0.5f

        /**
         * 调试开关：true 时每次 segment() 都把蒙版转成灰度可视化 PNG
         * 保存到相册 Pictures/WatermarkDemo_Mask，用于检查蒙版 alpha
         * 是否干净（背景应为纯黑，灰色雾状区域即软边缘/背景误判）。
         * 验证完成后改回 false 即可。
         */
        private const val DEBUG_SAVE_MASK = false

        private var nativeLibraryLoaded = false

        init {
            try {
                System.loadLibrary("onnxruntime")
                System.loadLibrary(NATIVE_LIB_NAME)
                nativeLibraryLoaded = true
                Log.d(TAG, "Native library loaded successfully")
            } catch (e: UnsatisfiedLinkError) {
                nativeLibraryLoaded = false
                Log.e(TAG, "Failed to load native library", e)
            }
        }
    }

    @Volatile
    private var isInitialized = false

    @Volatile
    private var currentModel: SegmenterModel = SegmenterModel.RMBG_14

    /** 当前已加载（或待加载）的模型 */
    fun currentModelType(): SegmenterModel = currentModel

    /**
     * 初始化当前模型（兼容旧调用），等价于 [switchModel]（当前模型）
     */
    suspend fun initialize(): Boolean = switchModel(currentModel)

    /**
     * 切换模型
     *
     * 若目标模型与当前一致且已初始化则直接返回；否则先释放已加载的
     * 模型（显存/内存立即归还），再从 assets 加载新模型（约 1~3s）。
     * 加载失败时 isInitialized 置 false，下次调用会重试。
     *
     * @param model 目标模型
     * @return 是否切换（加载）成功
     */
    suspend fun switchModel(model: SegmenterModel): Boolean {
        if (isInitialized && model == currentModel) return true
        if (!nativeLibraryLoaded) {
            Log.e(TAG, "Native library not loaded, cannot switch model")
            return false
        }

        return withContext(Dispatchers.IO) {
            synchronized(this@RmbgSegmenter) {
                if (isInitialized && model == currentModel) return@withContext true
                try {
                    if (isInitialized) {
                        Log.d(TAG, "Releasing current model ${currentModel.assetFile}")
                        releaseNativeModel()
                        isInitialized = false
                    }
                    currentModel = model
                    Log.d(TAG, "Loading model ${model.assetFile} (inputSize=${model.inputSize})")
                    val success = loadNativeModel(context.assets, model.assetFile)
                    isInitialized = success
                    if (success) {
                        Log.d(TAG, "Model ${model.assetFile} loaded successfully")
                    } else {
                        Log.e(TAG, "Failed to load model ${model.assetFile}")
                    }
                    success
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to switch model to ${model.assetFile}", e)
                    isInitialized = false
                    false
                }
            }
        }
    }

    /**
     * 执行抠图
     *
     * 输入任意尺寸 Bitmap，返回同尺寸的 alpha mask。
     * mask 中 0 = 背景，255 = 主体。
     *
     * @param image 输入图片
     * @param maskThreshold 遮罩阈值 (0~1，默认 0.5)
     * @return alpha mask Bitmap (ARGB_8888)，失败返回 null
     */
    suspend fun segment(
        image: Bitmap,
        maskThreshold: Float = DEFAULT_MASK_THRESHOLD
    ): Bitmap? {
        if (!isInitialized) {
            val success = switchModel(currentModel)
            if (!success) {
                Log.w(TAG, "Model not initialized, returning null")
                return null
            }
        }

        if (!nativeLibraryLoaded) {
            Log.w(TAG, "Native library not loaded")
            return null
        }

        return withContext(Dispatchers.Default) {
            try {
                val startTime = System.currentTimeMillis()

                // 执行原生推理，返回 alpha mask byte[]（预处理参数按当前模型传入）
                val m = currentModel
                val alphaMask = segmentNative(
                    image, maskThreshold,
                    m.inputSize, m.letterbox, m.imagenetNorm
                )

                if (alphaMask.isEmpty()) {
                    Log.e(TAG, "Segmentation returned empty mask")
                    return@withContext null
                }

                // 转换为 Bitmap
                val width = image.width
                val height = image.height
                val maskBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)

                val pixels = IntArray(width * height)
                for (i in pixels.indices) {
                    val alpha = alphaMask[i].toInt() and 0xFF
                    pixels[i] = (alpha shl 24) or 0x00FFFFFF  // ARGB: alpha + white
                }
                maskBitmap.setPixels(pixels, 0, width, 0, 0, width, height)

                val elapsed = System.currentTimeMillis() - startTime
                Log.d(TAG, "Segmented ${width}x${height} in ${elapsed}ms")

                if (DEBUG_SAVE_MASK) {
                    saveMaskForDebug(maskBitmap)
                }

                maskBitmap
            } catch (e: Exception) {
                Log.e(TAG, "Segmentation error", e)
                null
            }
        }
    }

    /**
     * 执行抠图，返回原始 byte[] mask
     *
     * @param image 输入图片
     * @param maskThreshold 遮罩阈值
     * @return alpha mask byte[]，0=背景, 255=主体
     */
    suspend fun segmentRaw(
        image: Bitmap,
        maskThreshold: Float = DEFAULT_MASK_THRESHOLD
    ): ByteArray? {
        if (!isInitialized) {
            val success = switchModel(currentModel)
            if (!success) return null
        }

        return withContext(Dispatchers.Default) {
            try {
                val m = currentModel
                segmentNative(image, maskThreshold, m.inputSize, m.letterbox, m.imagenetNorm)
            } catch (e: Exception) {
                Log.e(TAG, "Segmentation error", e)
                null
            }
        }
    }

    fun release() {
        if (isInitialized) {
            releaseNativeModel()
            isInitialized = false
            Log.d(TAG, "Resources released")
        }
    }

    fun isReady(): Boolean = isInitialized

    /**
     * 调试用：把蒙版转成灰度可视化 PNG 保存到相册
     *
     * 蒙版本身是"白色 RGB + alpha 通道"，直接存进相册后透明区域
     * 的显示效果取决于查看器（黑底/棋盘格），不好判读；这里转为
     * RGB = alpha 的不透明灰度图：背景纯黑、主体纯白、软边缘呈
     * 中间灰，便于直接观察蒙版是否干净。
     *
     * 保存失败只打日志，不影响正常抠图流程。
     */
    private fun saveMaskForDebug(maskBitmap: Bitmap) {
        try {
            val width = maskBitmap.width
            val height = maskBitmap.height

            // alpha -> 灰度 RGB
            val src = IntArray(width * height)
            maskBitmap.getPixels(src, 0, width, 0, 0, width, height)
            for (i in src.indices) {
                val a = (src[i] ushr 24) and 0xFF
                src[i] = -0x1000000 or (a shl 16) or (a shl 8) or a
            }
            val gray = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            gray.setPixels(src, 0, width, 0, 0, width, height)

            val bytes = java.io.ByteArrayOutputStream().use { baos ->
                gray.compress(Bitmap.CompressFormat.PNG, 100, baos)
                baos.toByteArray()
            }
            gray.recycle()

            // 分区存储下应用自建记录无需存储权限（同 MediaRepository 的做法）
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME,
                    "RMBG_Mask_${System.currentTimeMillis()}.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.WIDTH, width)
                put(MediaStore.Images.Media.HEIGHT, height)
                put(MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/WatermarkDemo_Mask")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
            )
            if (uri == null) {
                Log.w(TAG, "Failed to insert mask record to MediaStore")
                return
            }
            try {
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
                Log.d(TAG, "Debug mask saved: $uri")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to write mask png", e)
                context.contentResolver.delete(uri, null, null)
            }
        } catch (e: Exception) {
            Log.w(TAG, "saveMaskForDebug failed", e)
        }
    }

    // ── Native 方法 ──

    private external fun loadNativeModel(assetManager: Any, modelFileName: String): Boolean

    private external fun segmentNative(
        inputBitmap: Bitmap,
        maskThreshold: Float,
        inputSize: Int,
        letterbox: Boolean,
        imagenetNorm: Boolean
    ): ByteArray

    private external fun releaseNativeModel()
}
