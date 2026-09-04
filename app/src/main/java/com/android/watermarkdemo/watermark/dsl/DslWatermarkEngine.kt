package com.android.watermarkdemo.watermark.dsl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Typeface
import android.media.ExifInterface
import android.text.TextUtils
import android.util.Log
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * DSL 水印渲染引擎
 * 是整个 DSL 水印系统的核心。
 * 负责解析 DSL 配置、提取 EXIF 数据、计算坐标、绘制水印。
 */
class DslWatermarkEngine(
    private val context: Context,
    private val exifUseEnglish: Boolean = false
) {

    companion object {
        private const val TAG = "DslWatermarkEngine"

        /**
         * EXIF 字段列表
         */
        val EXIF_FIELD_LIST = listOf(
            "FNumber", "ApertureValue", "Artist", "BitsPerSample", "BrightnessValue",
            "ColorSpace", "Contrast", "Copyright", "DateTime", "DateTimeDigitized",
            "DateTimeOriginal", "DigitalZoomRatio", "ExposureBiasValue", "ExposureMode",
            "ExposureProgram", "ExposureTime", "Flash", "FocalLength", "FocalLengthIn35mmFilm",
            "GPSAltitude", "GPSAltitudeRef", "GPSLatitude", "GPSLatitudeRef",
            "GPSLongitude", "GPSLongitudeRef", "ImageDescription", "ImageLength",
            "ImageWidth", "ISOSpeedRatings", "Make", "MaxApertureValue", "MeteringMode",
            "Model", "Orientation", "Saturation", "SceneCaptureType", "Sharpness",
            "ShutterSpeedValue", "Software", "WhiteBalance"
        )
    }

    /** 已绘制元素的坐标信息 {id -> [x, y, w, h]} */
    private val geometryMap = HashMap<String, IntArray>()

    /** GPS 地址信息缓存 */
    private var gpsLocationCache: DslJSONObject? = null

    // ===== 公开 API =====

    /**
     * 使用 DSL 配置渲染水印
     *
     * @param bitmap 原始照片 Bitmap
     * @param conf DSL 水印配置
     * @return 渲染后的 Bitmap（调用方需回收原 bitmap），失败返回原 bitmap
     */
    fun render(bitmap: Bitmap, conf: DslJSONObject): Bitmap {
        return render(bitmap, conf, null)
    }

    /**
     * 使用 DSL 配置渲染水印（带 EXIF 数据）
     *
     * @param bitmap 原始照片 Bitmap
     * @param conf DSL 水印配置
     * @param exif EXIF 数据（可选）
     * @return 渲染后的 Bitmap（调用方需回收原 bitmap），失败返回原 bitmap
     */
    fun render(bitmap: Bitmap, conf: DslJSONObject, exif: ExifInterface?): Bitmap {
        return try {
            val waterMark = getWaterMarkBitmap(bitmap, exif, conf) ?: return bitmap

            val onlyWaterMark = conf.getInt("onlyWaterMark", conf.getInt("onlywatermark", 0)) == 1
            if (onlyWaterMark) {
                waterMark
            } else {
                val isInner = conf.getInt("isInner", conf.getInt("isinner", 0)) == 1
                val paddingBottom = conf.getInt("paddingBottom", conf.getInt("paddingbottom", 0)) ?: 0
                mergeBitmap(bitmap, waterMark, isInner, paddingBottom)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to render DSL watermark", e)
            bitmap
        }
    }

    /**
     * 使用 DSL 配置渲染水印（带 ExifData）
     *
     * @param bitmap 原始照片 Bitmap
     * @param conf DSL 水印配置
     * @param exifData EXIF 数据对象
     * @return 渲染后的 Bitmap（调用方需回收原 bitmap），失败返回原 bitmap
     */
    fun renderWithExifData(bitmap: Bitmap, conf: DslJSONObject, exifData: com.android.watermarkdemo.utils.ExifData?): Bitmap {
        if (exifData == null) return render(bitmap, conf, null)

        // 从 ExifData 创建 ExifInterface
        val exif = createExifInterfaceFromData(exifData)
        return render(bitmap, conf, exif)
    }

    /**
     * 从 ExifData 创建 ExifInterface
     */
    private fun createExifInterfaceFromData(exifData: com.android.watermarkdemo.utils.ExifData): ExifInterface? {
        return try {
            // 创建临时文件来初始化 ExifInterface
            val tempFile = java.io.File.createTempFile("exif_temp", ".jpg", context.cacheDir)
            try {
                // 写入有效的最小 JPEG 文件（包含 SOI 和 EOI 标记）
                val outputStream = java.io.FileOutputStream(tempFile)
                // JPEG SOI (Start of Image)
                outputStream.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
                // JPEG EOI (End of Image)
                outputStream.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
                outputStream.close()

                val exif = ExifInterface(tempFile.absolutePath)

                // 设置 EXIF 属性（使用字符串 tag 名，确保 DSL 引擎能正确读取）
                exifData.focalLength?.let {
                    exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "${it}/1")
                    // 35mm 等效焦距（假设裁切系数为 1）
                    exif.setAttribute("FocalLengthIn35mmFilm", "${it.toInt()}")
                }
                exifData.aperture?.let {
                    exif.setAttribute(ExifInterface.TAG_F_NUMBER, it.toString())
                }
                exifData.iso?.let {
                    exif.setAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS, it.toString())
                }
                exifData.exposureTime?.let {
                    // 纳秒转秒
                    val seconds = it / 1_000_000_000.0
                    exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, seconds.toString())
                }
                exifData.gpsLatitude?.let { lat ->
                    exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, convertToDMS(lat))
                    exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, if (lat >= 0) "N" else "S")
                }
                exifData.gpsLongitude?.let { lon ->
                    exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, convertToDMS(lon))
                    exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, if (lon >= 0) "E" else "W")
                }
                exifData.gpsAltitude?.let { alt ->
                    exif.setAttribute(ExifInterface.TAG_GPS_ALTITUDE, "${alt.toInt()}/1")
                    exif.setAttribute(ExifInterface.TAG_GPS_ALTITUDE_REF, if (alt >= 0) "0" else "1")
                }

                exif.saveAttributes()

                // 验证 EXIF 属性是否正确保存
                Log.d(TAG, "EXIF created: FocalLengthIn35mmFilm=${exif.getAttribute("FocalLengthIn35mmFilm")}, " +
                    "FNumber=${exif.getAttribute("FNumber")}, " +
                    "ExposureTime=${exif.getAttribute("ExposureTime")}, " +
                    "ISOSpeedRatings=${exif.getAttribute("ISOSpeedRatings")}")

                exif
            } finally {
                tempFile.delete()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create ExifInterface from data", e)
            null
        }
    }

    /**
     * 将十进制坐标转换为度分秒格式
     */
    private fun convertToDMS(decimal: Double): String {
        val absDecimal = Math.abs(decimal)
        val degree = absDecimal.toInt()
        val minuteFloat = (absDecimal - degree) * 60
        val minute = minuteFloat.toInt()
        val second = ((minuteFloat - minute) * 60 * 10000).toInt()
        return "$degree/1,$minute/1,$second/10000"
    }

    /**
     * 使用 DSL 配置渲染水印（从文件路径）
     *
     * @param picPath 照片文件路径
     * @param conf DSL 水印配置
     * @return 渲染后的 Bitmap，失败返回 null
     */
    fun renderFromPath(picPath: String, conf: DslJSONObject): Bitmap? {
        val picBit = BitmapFactory.decodeFile(picPath) ?: return null
        val exif = try { ExifInterface(picPath) } catch (_: Exception) { null }
        return getWaterMarkBitmap(picBit, exif, conf)
    }

    // ===== 核心渲染 =====

    /**
     * 根据 DSL 配置生成水印 Bitmap
     */
    private fun getWaterMarkBitmap(picBit: Bitmap, picExi: ExifInterface?, conf: DslJSONObject): Bitmap? {
        try {
            // 检查是否启用虚化边框
            val blurBorder = conf.getInt("blurBorder", conf.getInt("blurborder", 0)) == 1
            if (blurBorder) {
                return renderBlurBorder(picBit, picExi, conf)
            }

            geometryMap.clear()
            gpsLocationCache = null

            var width = picBit.width
            var height = 500 // 默认高度

            // 计算画布尺寸
            if (conf.has("width")) {
                val ww = conf.getString("width", "${picBit.width}") ?: "${picBit.width}"
                width = evaluateExpression(ww, 0, 0, picBit.width, picBit.height, 0, 0)
            }
            if (conf.has("height")) {
                val wh = conf.getString("height", "${picBit.height}") ?: "${picBit.height}"
                height = evaluateExpression(wh, 0, 0, picBit.width, picBit.height, 0, 0)
            }

            var isInner = false
            if (height < 0 && !conf.hasIgnoreCase("isInner")) {
                conf.put("isInner", 1)
            }
            val absHeight = Math.abs(height)
            if (conf.hasIgnoreCase("isInner")) {
                isInner = conf.getInt("isInner", conf.getInt("isinner", 0)) == 1
            }

            // 创建画布
            val createBitmap = Bitmap.createBitmap(width, absHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(createBitmap)

            Log.d(TAG, "Canvas size: ${width}x${absHeight}, picBit size: ${picBit.width}x${picBit.height}")

            // 绘制背景
            val bgPaintObj = conf.getJSONObject("bgpaint")
            val bgPaint = if (bgPaintObj != null) {
                getPaintByConf(bgPaintObj)
            } else {
                Paint().apply {
                    color = if (isInner) Color.TRANSPARENT else Color.WHITE
                    isDither = true
                    isFilterBitmap = true
                }
            }
            val rect = Rect(0, 0, width, absHeight)
            canvas.drawRect(rect, bgPaint)

            // 获取绘制列表
            val list = conf.getJSONArray("list")
            if (list == null) {
                Log.w(TAG, "No list found in config, keys: ${conf.keys}")
                return createBitmap
            }
            if (list.length() <= 0) {
                Log.w(TAG, "List is empty")
                return createBitmap
            }
            Log.d(TAG, "List has ${list.length()} items")

            // 初始化文本和图片
            val initializedList = initTextAndImages(list, conf, picExi, picBit)
            // 初始化可见性
            val visibleList = initVisibles(initializedList)
            Log.d(TAG, "visibleList has ${visibleList.length()} items")

            // 遍历绘制
            val zx = width / 2
            val zy = absHeight / 2
            Log.d(TAG, "Starting to draw ${visibleList.length()} items, zx=$zx, zy=$zy")

            for (i in 0 until visibleList.length()) {
                val drawConf = visibleList.getJSONObject(i) ?: continue
                if (drawConf.isEmpty()) continue
                if (drawConf.getInt("visible", 1) == 0) continue

                val id = (drawConf.getString("id") ?: drawConf.getString("ID") ?: "").trim()
                val drawType = (drawConf.getString("drawType") ?: drawConf.getString("drawtype") ?: "text").lowercase()
                val paint = getPaintByConf(drawConf)

                Log.d(TAG, "Drawing item $i: type=$drawType, id=$id")

                var geometry: IntArray? = null

                when (drawType) {
                    "text" -> {
                        val text = drawConf.getString("text") ?: continue
                        val txtRect = Rect()
                        paint.getTextBounds(text, 0, text.length, txtRect)
                        val p = getPoint(drawConf, width, absHeight, picBit.width, picBit.height, txtRect.width(), txtRect.height(), "x", "y", paint)
                        val x = (p.x + zx).toFloat()
                        val y = (p.y + zy).toFloat()
                        Log.d(TAG, "Drawing text '$text' at ($x, $y), color=${Integer.toHexString(paint.color)}, textSize=${paint.textSize}")
                        canvas.drawText(text, x, y, paint)
                        geometry = intArrayOf(p.x, p.y, txtRect.width(), txtRect.height())
                    }
                    "image" -> {
                        val bitmap = drawConf.get("bitmap") as? Bitmap
                        if (bitmap == null) {
                            Log.w(TAG, "Image item $i has no bitmap")
                            continue
                        }
                        val p = getPoint(drawConf, width, absHeight, picBit.width, picBit.height, bitmap.width, bitmap.height, "x", "y", paint)
                        val x = (p.x + zx).toFloat()
                        val y = (p.y + zy).toFloat()
                        Log.d(TAG, "Drawing image at ($x, $y), size=${bitmap.width}x${bitmap.height}, isOriginal=${bitmap === picBit}")
                        canvas.drawBitmap(bitmap, x, y, paint)
                        geometry = intArrayOf(p.x, p.y, bitmap.width, bitmap.height)
                    }
                    "line" -> {
                        val p2 = getPoint(drawConf, width, absHeight, picBit.width, picBit.height, 1, 1, "x2", "y2", paint)
                        val x2 = p2.x + zx
                        val y2 = p2.y + zy
                        val p1 = getPoint(drawConf, width, absHeight, picBit.width, picBit.height, 1, 1, "x", "y", paint)
                        canvas.drawLine((p1.x + zx).toFloat(), (p1.y + zy).toFloat(), x2.toFloat(), y2.toFloat(), paint)
                        geometry = intArrayOf(p1.x, p1.y, Math.abs(x2 - (p1.x + zx)), Math.abs(y2 - (p1.y + zy)))
                    }
                    "rect" -> {
                        val p2 = getPoint(drawConf, width, absHeight, picBit.width, picBit.height, 1, 1, "x2", "y2", paint)
                        val x2 = p2.x + zx
                        val y2 = p2.y + zy
                        val p1 = getPoint(drawConf, width, absHeight, picBit.width, picBit.height, 1, 1, "x", "y", paint)
                        canvas.drawRect((p1.x + zx).toFloat(), (p1.y + zy).toFloat(), x2.toFloat(), y2.toFloat(), paint)
                        geometry = intArrayOf(p1.x, p1.y, Math.abs(x2 - (p1.x + zx)), Math.abs(y2 - (p1.y + zy)))
                    }
                    "circle" -> {
                        val radius = if (drawConf.has("radius")) drawConf.getInt("radius", 0) ?: 0 else drawConf.getInt("RADIUS", 0) ?: 0
                        val p = getPoint(drawConf, width, absHeight, picBit.width, picBit.height, 1, 1, "x", "y", paint)
                        canvas.drawCircle((p.x + zx).toFloat(), (p.y + zy).toFloat(), radius.toFloat(), paint)
                        geometry = intArrayOf(p.x, p.y, radius, radius)
                    }
                }

                if (geometry == null) geometry = intArrayOf(0, 0, 0, 0)
                if (id.isNotEmpty()) {
                    geometryMap[id] = geometry
                }
            }

            return createBitmap
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create watermark bitmap", e)
            return null
        }
    }

    /**
     * 渲染虚化透明边框
     *
     * 将原图进行高斯模糊作为边框背景，在中心绘制清晰原图，
     * 边框区域添加半透明遮罩，营造毛玻璃效果。
     * 支持照片圆角效果和上下边框分别设置。
     */
    private fun renderBlurBorder(picBit: Bitmap, picExi: ExifInterface?, conf: DslJSONObject): Bitmap? {
        try {
            geometryMap.clear()
            gpsLocationCache = null

            // 获取配置参数
            val blurRadius = conf.getInt("blurRadius", conf.getInt("blurradius", 25)) ?: 25
            val borderAlpha = conf.getInt("borderAlpha", conf.getInt("borderalpha", 180)) ?: 180
            val borderRatio = conf.getDouble("borderRatio", conf.getDouble("borderratio", 0.08)) ?: 0.08
            val topBorderRatio = conf.getDouble("topBorderRatio", conf.getDouble("topborderratio", borderRatio)) ?: borderRatio
            val bottomBorderRatio = conf.getDouble("bottomBorderRatio", conf.getDouble("bottomborderratio", borderRatio)) ?: borderRatio
            val cornerRadius = conf.getInt("cornerRadius", conf.getInt("cornerradius", 0)) ?: 0

            // 计算边框宽度和最终尺寸
            val leftBorder = (picBit.width * borderRatio).toInt()
            val rightBorder = leftBorder
            val topBorder = (picBit.height * topBorderRatio).toInt()
            val bottomBorder = (picBit.height * bottomBorderRatio).toInt()
            val fullWidth = picBit.width + leftBorder + rightBorder
            val fullHeight = picBit.height + topBorder + bottomBorder

            Log.d(TAG, "Blur border: radius=$blurRadius, alpha=$borderAlpha, " +
                "left=$leftBorder, top=$topBorder, bottom=$bottomBorder, corner=$cornerRadius, " +
                "fullSize=${fullWidth}x${fullHeight}")

            // 1. 创建模糊背景（先缩小模糊，再放大）
            val blurredSmall = blurBitmap(picBit, blurRadius)
            val scaledBlurred = Bitmap.createScaledBitmap(blurredSmall, fullWidth, fullHeight, true)
            if (blurredSmall !== picBit) {
                blurredSmall.recycle()
            }

            // 2. 创建最终画布
            val result = Bitmap.createBitmap(fullWidth, fullHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(result)

            // 3. 绘制模糊背景
            canvas.drawBitmap(scaledBlurred, 0f, 0f, null)

            // 4. 添加半透明遮罩（让边框区域更暗，突出水印文字）
            val overlayPaint = Paint().apply {
                color = Color.BLACK
                alpha = borderAlpha
            }
            canvas.drawRect(0f, 0f, fullWidth.toFloat(), fullHeight.toFloat(), overlayPaint)

            // 5. 绘制清晰原图（带圆角效果）
            val imageLeft = leftBorder.toFloat()
            val imageTop = topBorder.toFloat()
            val imageRight = (leftBorder + picBit.width).toFloat()
            val imageBottom = (topBorder + picBit.height).toFloat()

            if (cornerRadius > 0) {
                // 使用圆角裁剪
                val clipPath = android.graphics.Path()
                val rect = android.graphics.RectF(imageLeft, imageTop, imageRight, imageBottom)
                clipPath.addRoundRect(rect, cornerRadius.toFloat(), cornerRadius.toFloat(), android.graphics.Path.Direction.CW)
                canvas.save()
                canvas.clipPath(clipPath)
                canvas.drawBitmap(picBit, imageLeft, imageTop, null)
                canvas.restore()
            } else {
                // 无圆角
                canvas.drawBitmap(picBit, imageLeft, imageTop, null)
            }

            // 6. 绘制水印元素
            val list = conf.getJSONArray("list")
            if (list != null && list.length() > 0) {
                val initializedList = initTextAndImages(list, conf, picExi, picBit)
                val visibleList = initVisibles(initializedList)

                val zx = fullWidth / 2
                val zy = fullHeight / 2

                for (i in 0 until visibleList.length()) {
                    val drawConf = visibleList.getJSONObject(i) ?: continue
                    if (drawConf.isEmpty()) continue
                    if (drawConf.getInt("visible", 1) == 0) continue

                    val id = (drawConf.getString("id") ?: drawConf.getString("ID") ?: "").trim()
                    val drawType = (drawConf.getString("drawType") ?: drawConf.getString("drawtype") ?: "text").lowercase()
                    val paint = getPaintByConf(drawConf)

                    var geometry: IntArray? = null

                    when (drawType) {
                        "text" -> {
                            val text = drawConf.getString("text") ?: continue
                            val txtRect = Rect()
                            paint.getTextBounds(text, 0, text.length, txtRect)
                            val p = getPoint(drawConf, fullWidth, fullHeight, picBit.width, picBit.height,
                                txtRect.width(), txtRect.height(), "x", "y", paint)
                            val x = (p.x + zx).toFloat()
                            val y = (p.y + zy).toFloat()
                            canvas.drawText(text, x, y, paint)
                            geometry = intArrayOf(p.x, p.y, txtRect.width(), txtRect.height())
                        }
                        "image" -> {
                            val bitmap = drawConf.get("bitmap") as? Bitmap ?: continue
                            val p = getPoint(drawConf, fullWidth, fullHeight, picBit.width, picBit.height,
                                bitmap.width, bitmap.height, "x", "y", paint)
                            val x = (p.x + zx).toFloat()
                            val y = (p.y + zy).toFloat()
                            canvas.drawBitmap(bitmap, x, y, paint)
                            geometry = intArrayOf(p.x, p.y, bitmap.width, bitmap.height)
                        }
                        "line" -> {
                            val p2 = getPoint(drawConf, fullWidth, fullHeight, picBit.width, picBit.height, 1, 1, "x2", "y2", paint)
                            val x2 = p2.x + zx
                            val y2 = p2.y + zy
                            val p1 = getPoint(drawConf, fullWidth, fullHeight, picBit.width, picBit.height, 1, 1, "x", "y", paint)
                            canvas.drawLine((p1.x + zx).toFloat(), (p1.y + zy).toFloat(), x2.toFloat(), y2.toFloat(), paint)
                            geometry = intArrayOf(p1.x, p1.y, Math.abs(x2 - (p1.x + zx)), Math.abs(y2 - (p1.y + zy)))
                        }
                        "rect" -> {
                            val p2 = getPoint(drawConf, fullWidth, fullHeight, picBit.width, picBit.height, 1, 1, "x2", "y2", paint)
                            val x2 = p2.x + zx
                            val y2 = p2.y + zy
                            val p1 = getPoint(drawConf, fullWidth, fullHeight, picBit.width, picBit.height, 1, 1, "x", "y", paint)
                            canvas.drawRect((p1.x + zx).toFloat(), (p1.y + zy).toFloat(), x2.toFloat(), y2.toFloat(), paint)
                            geometry = intArrayOf(p1.x, p1.y, Math.abs(x2 - (p1.x + zx)), Math.abs(y2 - (p1.y + zy)))
                        }
                    }

                    if (geometry == null) geometry = intArrayOf(0, 0, 0, 0)
                    if (id.isNotEmpty()) {
                        geometryMap[id] = geometry
                    }
                }
            }

            // 清理资源
            scaledBlurred.recycle()

            return result
        } catch (e: Exception) {
            Log.e(TAG, "Failed to render blur border", e)
            return null
        }
    }

    /**
     * 高斯模糊
     *
     * 先缩小图片再模糊，减少内存使用。
     */
    private fun blurBitmap(bitmap: Bitmap, radius: Int): Bitmap {
        if (radius < 1) return bitmap.copy(bitmap.config ?: Bitmap.Config.ARGB_8888, true)

        // 缩小图片以减少内存使用（最大边长不超过 512）
        val maxSize = 512
        val scale = Math.min(maxSize.toFloat() / bitmap.width, maxSize.toFloat() / bitmap.height)
        val scaledWidth: Int
        val scaledHeight: Int
        if (scale < 1f) {
            scaledWidth = (bitmap.width * scale).toInt()
            scaledHeight = (bitmap.height * scale).toInt()
        } else {
            scaledWidth = bitmap.width
            scaledHeight = bitmap.height
        }

        val scaledBitmap = Bitmap.createScaledBitmap(bitmap, scaledWidth, scaledHeight, true)
        val config = scaledBitmap.config ?: Bitmap.Config.ARGB_8888
        val blurred = scaledBitmap.copy(config, true)

        if (scaledBitmap !== bitmap) {
            scaledBitmap.recycle()
        }

        val w = blurred.width
        val h = blurred.height
        val pixels = IntArray(w * h)
        blurred.getPixels(pixels, 0, w, 0, 0, w, h)

        // 调整模糊半径
        val scaledRadius = Math.max(1, (radius * scale).toInt())

        // 使用简单的 Box Blur（比 Stack Blur 内存占用更少）
        boxBlur(pixels, w, h, scaledRadius)

        blurred.setPixels(pixels, 0, w, 0, 0, w, h)
        return blurred
    }

    /**
     * Box Blur 算法实现
     *
     * 内存占用小，适合大图模糊。
     */
    private fun boxBlur(pixels: IntArray, w: Int, h: Int, radius: Int) {
        val div = radius + radius + 1
        val half = div / 2

        // 水平模糊
        val temp = IntArray(w * h)
        for (y in 0 until h) {
            var rSum = 0
            var gSum = 0
            var bSum = 0

            // 初始化窗口
            for (i in -radius..radius) {
                val x = Math.min(Math.max(i, 0), w - 1)
                val pixel = pixels[y * w + x]
                rSum += (pixel shr 16) and 0xFF
                gSum += (pixel shr 8) and 0xFF
                bSum += pixel and 0xFF
            }

            for (x in 0 until w) {
                temp[y * w + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)

                // 移除左边，添加右边
                val outX = Math.max(x - radius, 0)
                val inX = Math.min(x + radius + 1, w - 1)

                val outPixel = pixels[y * w + outX]
                val inPixel = pixels[y * w + inX]

                rSum += ((inPixel shr 16) and 0xFF) - ((outPixel shr 16) and 0xFF)
                gSum += ((inPixel shr 8) and 0xFF) - ((outPixel shr 8) and 0xFF)
                bSum += (inPixel and 0xFF) - (outPixel and 0xFF)
            }
        }

        // 垂直模糊
        for (x in 0 until w) {
            var rSum = 0
            var gSum = 0
            var bSum = 0

            // 初始化窗口
            for (i in -radius..radius) {
                val y = Math.min(Math.max(i, 0), h - 1)
                val pixel = temp[y * w + x]
                rSum += (pixel shr 16) and 0xFF
                gSum += (pixel shr 8) and 0xFF
                bSum += pixel and 0xFF
            }

            for (y in 0 until h) {
                pixels[y * w + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)

                // 移除上边，添加下边
                val outY = Math.max(y - radius, 0)
                val inY = Math.min(y + radius + 1, h - 1)

                val outPixel = temp[outY * w + x]
                val inPixel = temp[inY * w + x]

                rSum += ((inPixel shr 16) and 0xFF) - ((outPixel shr 16) and 0xFF)
                gSum += ((inPixel shr 8) and 0xFF) - ((outPixel shr 8) and 0xFF)
                bSum += (inPixel and 0xFF) - (outPixel and 0xFF)
            }
        }
    }

    // ===== 坐标计算 =====

    /**
     * 解析坐标表达式
     *
     * 支持的格式：
     * - |100: 从左边距 100px
     * - 100|: 从右边距 100px
     * - 0-w/2: 水平居中
     * - h+135|: 从底部向上 135px
     * - {a.y}: 引用元素 a 的 y 坐标
     * - $w, $h: 图片宽高
     */
    private fun getPoint(
        conf: DslJSONObject, W: Int, H: Int, pw: Int, ph: Int,
        w: Int, h: Int, xKey: String, yKey: String, paint: Paint
    ): Point {
        val point = Point()

        // X 坐标
        var xStr = conf.getString(xKey.lowercase()) ?: conf.getString(xKey.uppercase()) ?: "0"
        var xAlign = 0 // 0=默认, 1=左对齐, -1=右对齐

        if (xStr.startsWith("|")) {
            xStr = xStr.substring(1)
            xAlign = 1
        } else if (xStr.endsWith("|")) {
            xStr = xStr.substring(0, xStr.length - 1)
            xAlign = -1
        }

        if (xStr != "0" && xStr.isNotBlank()) {
            point.x = evaluateExpression(replaceVars(xStr, W, H, pw, ph, w, h))
        }

        when {
            xAlign == 0 -> {} // 保持原值
            xAlign > 0 -> point.x = -(W / 2) + point.x // 左对齐
            else -> point.x = (W / 2) - point.x // 右对齐
        }

        // Y 坐标
        var yStr = conf.getString(yKey.lowercase()) ?: conf.getString(yKey.uppercase()) ?: "0"
        var yAlign = 0

        if (yStr.startsWith("|")) {
            yStr = yStr.substring(1)
            yAlign = 1
        } else if (yStr.endsWith("|")) {
            yStr = yStr.substring(0, yStr.length - 1)
            yAlign = -1
        }

        if (yStr != "0" && yStr.isNotBlank()) {
            point.y = evaluateExpression(replaceVars(yStr, W, H, pw, ph, w, h))
        }

        when {
            yAlign == 0 -> {}
            yAlign > 0 -> point.y = -(H / 2) + point.y // 顶部对齐
            else -> point.y = (H / 2) - point.y // 底部对齐
        }

        return point
    }

    /**
     * 替换表达式中的变量
     */
    private fun replaceVars(expr: String, W: Int, H: Int, pw: Int, ph: Int, w: Int, h: Int): String {
        var result = expr

        // 替换已绘制元素的坐标 {id.x}, {id.y}, {id.w}, {id.h}
        for ((id, xywh) in geometryMap) {
            result = result
                .replace("{$id.x}", "${xywh[0]}")
                .replace("{$id.y}", "${xywh[1]}")
                .replace("{$id.w}", "${xywh[2]}")
                .replace("{$id.h}", "${xywh[3]}")
        }

        // 替换尺寸变量
        return result
            .replace("\$w", pw.toString())
            .replace("\$h", ph.toString())
            .replace("H", H.toString())
            .replace("h", h.toString())
            .replace("W", W.toString())
            .replace("w", w.toString())
    }

    /**
     * 计算表达式的值
     */
    private fun evaluateExpression(expr: String): Int {
        return try {
            DslExpressionEvaluator.evaluate(expr).toInt()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to evaluate expression: $expr")
            0
        }
    }

    /**
     * 计算表达式的值（带变量替换）
     */
    private fun evaluateExpression(
        expr: String, W: Int, H: Int, pw: Int, ph: Int, w: Int, h: Int
    ): Int {
        return evaluateExpression(replaceVars(expr, W, H, pw, ph, w, h))
    }

    // ===== Paint 配置 =====

    /**
     * 从配置对象创建 Paint
     *
     * 移植自 WaterMarkUtil.getPaintByConf，支持的属性：
     * - color, TextSize, Typeface, StrokeWidth, Style
     * - ShadowLayer, Dither, FilterBitmap, AntiAlias
     * - setMaskFilter (Blur), setPathEffect (Dash, Corner)
     */
    private fun getPaintByConf(conf: DslJSONObject): Paint {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // 颜色
        conf.getString("color")?.let {
            try { paint.color = Color.parseColor(it) } catch (_: Exception) {}
        }

        // 文字大小
        conf.getString("TextSize")?.let {
            try { paint.textSize = it.toFloat() } catch (_: Exception) {}
        }

        // 字体
        conf.getString("Typeface")?.let { tf ->
            try {
                val parts = tf.split(",")
                val fontName = parts[0].trim()
                val styleStr = if (parts.size > 1) parts[1].trim().uppercase() else "NORMAL"

                val style = when (styleStr) {
                    "BOLD" -> Typeface.BOLD
                    "ITALIC" -> Typeface.ITALIC
                    "BOLD_ITALIC" -> Typeface.BOLD_ITALIC
                    else -> Typeface.NORMAL
                }

                paint.typeface = when {
                    fontName.equals("DEFAULT", ignoreCase = true) -> Typeface.create(Typeface.DEFAULT, style)
                    fontName.equals("MONOSPACE", ignoreCase = true) -> Typeface.create(Typeface.MONOSPACE, style)
                    fontName.equals("SANS_SERIF", ignoreCase = true) -> Typeface.create(Typeface.SANS_SERIF, style)
                    fontName.equals("SERIF", ignoreCase = true) -> Typeface.create(Typeface.SERIF, style)
                    fontName.lowercase().endsWith(".ttf") -> {
                        // 尝试从文件加载字体
                        try {
                            val fontFile = File(DslImageLoader.baseConfigPath, fontName)
                            if (fontFile.exists()) {
                                Typeface.create(Typeface.createFromFile(fontFile), style)
                            } else {
                                Typeface.create(Typeface.DEFAULT, style)
                            }
                        } catch (_: Exception) {
                            Typeface.create(Typeface.DEFAULT, style)
                        }
                    }
                    else -> Typeface.create(Typeface.DEFAULT, style)
                }
            } catch (_: Exception) {}
        }

        // 描边宽度
        conf.getString("StrokeWidth")?.let {
            try { paint.strokeWidth = it.toFloat() } catch (_: Exception) {}
        }

        // 样式
        conf.getString("style")?.let {
            paint.style = when (it.uppercase()) {
                "STROKE" -> Paint.Style.STROKE
                "FILL_AND_STROKE" -> Paint.Style.FILL_AND_STROKE
                else -> Paint.Style.FILL
            }
        }

        // 阴影
        conf.getString("ShadowLayer")?.let { shadow ->
            try {
                val parts = shadow.split(",")
                if (parts.size >= 4) {
                    val radius = parts[0].trim().toFloat()
                    val dx = parts[1].trim().toFloat()
                    val dy = parts[2].trim().toFloat()
                    val colorStr = parts[3].trim()
                    val color = if (colorStr.startsWith("#")) {
                        Color.parseColor(colorStr)
                    } else {
                        colorStr.toInt()
                    }
                    paint.setShadowLayer(radius, dx, dy, color)
                }
            } catch (_: Exception) {}
        }

        // Dither
        conf.getString("Dither")?.let {
            paint.isDither = it == "1" || it.equals("true", ignoreCase = true)
        }

        // FilterBitmap
        conf.getString("FilterBitmap")?.let {
            paint.isFilterBitmap = it == "1" || it.equals("true", ignoreCase = true)
        }

        // AntiAlias
        conf.getString("AntiAlias")?.let {
            paint.isAntiAlias = it == "1" || it.equals("true", ignoreCase = true)
        }

        // FakeBoldText
        conf.getString("FakeBoldText")?.let {
            paint.isFakeBoldText = it == "1" || it.equals("true", ignoreCase = true)
        }

        // TextAlign
        conf.getString("TextAlign")?.let {
            paint.textAlign = when (it.uppercase()) {
                "CENTER" -> Paint.Align.CENTER
                "RIGHT" -> Paint.Align.RIGHT
                else -> Paint.Align.LEFT
            }
        }

        // LetterSpacing
        conf.getString("LetterSpacing")?.let {
            try { paint.letterSpacing = it.toFloat() } catch (_: Exception) {}
        }

        // MaskFilter (模糊效果)
        conf.getString("MaskFilter")?.let { maskStr ->
            try {
                val lower = maskStr.lowercase().replace(" ", "")
                if (lower.startsWith("blurm")) {
                    val parts = lower.split(",")
                    if (parts.size > 2) {
                        val blurRadius = parts[1].toFloat()
                        val blurType = when (parts[2].uppercase()) {
                            "SOLID", "1" -> BlurMaskFilter.Blur.SOLID
                            "OUTER", "2" -> BlurMaskFilter.Blur.OUTER
                            "INNER", "3" -> BlurMaskFilter.Blur.INNER
                            else -> BlurMaskFilter.Blur.NORMAL
                        }
                        paint.maskFilter = BlurMaskFilter(blurRadius, blurType)
                    }
                }
            } catch (_: Exception) {}
        }

        // PathEffect (虚线效果)
        conf.getString("PathEffect")?.let { pathStr ->
            try {
                val lower = pathStr.lowercase().replace(" ", "")
                if (lower.startsWith("dash")) {
                    val v1Start = lower.indexOf("[") + 1
                    val v1End = lower.indexOf("]")
                    val v1 = lower.substring(v1Start, v1End)
                    val v2 = lower.substring(lower.indexOf("]") + 2)
                    val intervals = v1.split(",").map { it.trim().toFloat() }.toFloatArray()
                    paint.pathEffect = DashPathEffect(intervals, v2.toFloat())
                } else if (lower.startsWith("corner")) {
                    val radius = lower.split(",")[1].toFloat()
                    paint.pathEffect = CornerPathEffect(radius)
                }
            } catch (_: Exception) {}
        }

        return paint
    }

    // ===== 文本和图片初始化 =====

    /**
     * 初始化文本和图片数据
     *
     * 移植自 WaterMarkUtil.initTextAndImages
     */
    private fun initTextAndImages(
        list: DslJSONArray, wmConfJson: DslJSONObject, picExi: ExifInterface?, picBit: Bitmap
    ): DslJSONArray {
        for (i in 0 until list.length()) {
            val conf = list.getJSONObject(i) ?: continue
            val drawType = (conf.getString("drawType") ?: conf.getString("drawtype") ?: "text").lowercase()

            if (drawType == "text") {
                val txt = conf.getString("text")
                val format = conf.getString("format")
                val txtFormat = getTextByFormat(txt, format, picExi)
                Log.d(TAG, "Text item: txt=$txt, format=$format, txtFormat=$txtFormat, isBlank=${txtFormat.isNullOrBlank()}")
                if (txtFormat.isNullOrBlank()) {
                    conf.put("visible", 0)
                } else {
                    conf.put("text", txtFormat.trim())
                }
            } else if (drawType == "image") {
                var image = conf.getString("image")
                if (image.isNullOrBlank()) {
                    conf.put("visible", 0)
                } else {
                    image = image.trim()
                    val bitmap = if (image == "$") {
                        picBit
                    } else {
                        val resolvedImage = getTextByFormat(image, null, picExi) ?: image
                        if (resolvedImage.contains("/")) {
                            val path = if (resolvedImage.startsWith("/")) resolvedImage
                            else "${DslImageLoader.baseConfigPath}/$resolvedImage"
                            DslImageLoader.getBitmap(path)
                        } else {
                            DslImageLoader.getMyLogo(context, resolvedImage)
                        }
                    }

                    if (bitmap == null) {
                        conf.put("visible", 0)
                    } else {
                        // 处理缩放
                        val sizeStr = conf.getString("size") ?: conf.getString("SIZE")
                        if (!sizeStr.isNullOrBlank()) {
                            val sizeArr = sizeStr.split(if (sizeStr.contains("x")) "x" else "X")
                            if (sizeArr.size == 2) {
                                val targetW = sizeArr[0].trim().toIntOrNull() ?: 0
                                val targetH = sizeArr[1].trim().toIntOrNull() ?: 0
                                if (targetW > 0 || targetH > 0) {
                                    conf.put("bitmap", DslImageLoader.scaleBitmap(bitmap, targetW, targetH))
                                } else {
                                    conf.put("bitmap", bitmap)
                                }
                            } else {
                                conf.put("bitmap", bitmap)
                            }
                        } else {
                            conf.put("bitmap", bitmap)
                        }
                    }
                }
            }

            list[i] = conf
        }
        return list
    }

    /**
     * 初始化可见性
     *
     * 移植自 WaterMarkUtil.initVisibles
     */
    private fun initVisibles(list: DslJSONArray): DslJSONArray {
        val visibilityMap = HashMap<String, Boolean>()
        val pendingIndices = mutableListOf<Int>()

        for (i in 0 until list.length()) {
            pendingIndices.add(i)
        }

        // 最多处理 6 轮（处理依赖关系）
        for (round in 0 until 6) {
            if (pendingIndices.isEmpty()) break
            val currentIndices = pendingIndices.toList()
            pendingIndices.clear()

            for (i in currentIndices) {
                val conf = list.getJSONObject(i) ?: continue
                if (!conf.has("visible")) {
                    conf.put("visible", 1)
                }

                var visibleStr = conf.getString("visible") ?: "0"
                var negate = false
                if (visibleStr.startsWith("!")) {
                    visibleStr = visibleStr.substring(1)
                    negate = true
                }

                val visibleValue: Int? = when {
                    visibleStr.equals("true", ignoreCase = true) || visibleStr == "1" -> 1
                    visibleStr.equals("false", ignoreCase = true) || visibleStr == "0" -> 0
                    visibilityMap.containsKey(visibleStr) -> if (visibilityMap[visibleStr] == true) 1 else 0
                    else -> {
                        pendingIndices.add(i)
                        null
                    }
                }

                if (visibleValue != null) {
                    val finalValue = if (negate) visibleValue xor 1 else visibleValue
                    conf.put("visible", finalValue)
                    if (conf.has("id")) {
                        visibilityMap[conf.getString("id")!!] = finalValue == 1
                    }
                }

                list[i] = conf
            }
        }

        return list
    }

    // ===== EXIF 数据提取 =====

    /**
     * 根据格式字符串从 EXIF 提取数据
     *
     * 移植自 WaterMarkUtil.getTextByFormat
     */
    private fun getTextByFormat(text: String?, format: String?, exi: ExifInterface?): String? {
        if (text.isNullOrBlank()) {
            return format?.trim()
        }
        val values = getTextArray(text, exi)
        if (format.isNullOrBlank()) {
            return values.joinToString(",") { it?.toString() ?: "" }
        }

        // 检查是否包含 GPS 相关字段且值为空
        if (text.contains("gpslong") || text.contains("gpslat") || text.contains("gpsalt")) {
            // 检查 GPS 值是否为空
            val hasEmptyGps = values.any { it == null || it.toString().isBlank() || it.toString() == "0" }
            if (hasEmptyGps) {
                return ""
            }
        }

        // 将中文格式转换成英文格式
        val englishFormat = convertChineseFormatToEnglish(format)
        // 根据语言设置选择 Locale（影响日期格式的星期、上午/下午等）
        val locale = if (exifUseEnglish) Locale.ENGLISH else Locale.CHINA
        return try {
            String.format(locale, englishFormat, *values)
        } catch (e: Exception) {
            Log.w(TAG, "String.format failed: format=$englishFormat, error=${e.message}")
            values.joinToString(",") { it?.toString() ?: "" }
        }
    }

    /**
     * 将中文格式转换成英文格式（根据用户设置）
     *
     * 支持的转换：
     * - 焦距 %smm  光圈 f/%s  曝光 %ss  ISO %s → %smm f/%s %ss ISO %s
     * - 20%ty年%tm月%td日 %tA %tp → 20%ty.%tm.%td %tA %tp
     */
    private fun convertChineseFormatToEnglish(format: String): String {
        // 如果用户选择中文，直接返回原格式
        if (!exifUseEnglish) {
            return format
        }

        var result = format

        // EXIF 参数格式
        result = result.replace("焦距 %smm  光圈 f/%s  曝光 %ss  ISO %s", "%smm f/%s %ss ISO %s")
        result = result.replace("焦距 %smm 光圈 f/%s 曝光 %ss ISO %s", "%smm f/%s %ss ISO %s")

        // 日期格式
        result = result.replace("%ty年%tm月%td日 %tA %tp", "%ty.%tm.%td %tA %tp")
        result = result.replace("%ty年%tm月%td日", "%ty.%tm.%td")

        return result
    }

    /**
     * 从 EXIF 提取数据数组
     *
     * 移植自 WaterMarkUtil.getTextArray，支持：
     * - EXIF 字段名（如 FocalLengthIn35mmFilm, FNumber, ExposureTime 等）
     * - $gpslong, $gpslat: GPS 坐标
     * - $gpsalt: 海拔
     * - $gpsaddress, $gpsprovince, $gpscity 等: 地理编码
     * - $pref_xxx: 用户偏好设置
     * - $os.xxx: 系统属性
     * - DateTime 相关字段
     */
    private fun getTextArray(text: String, exi: ExifInterface?): Array<Any?> {
        val textArr = text.trim().split(",")
        val valueArr = arrayOfNulls<Any>(textArr.size)

        for (i in textArr.indices) {
            var attr = textArr[i].trim()
            var value: Any? = attr

            try {
                if (attr.startsWith("$")) {
                    val attrKey = attr

                    when {
                        // DateTime 处理
                        attrKey.startsWith("\$DateTime") -> {
                            value = exi?.getAttribute("DateTime")?.let {
                                try {
                                    SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT).parse(it)
                                } catch (_: Exception) {
                                    Date()
                                }
                            } ?: Date()
                        }

                        // ExposureTime 处理
                        attrKey.equals("\$ExposureTime") -> {
                            val et = exi?.getAttribute("ExposureTime")
                            if (!et.isNullOrBlank()) {
                                value = try {
                                    val d = et.toDouble()
                                    when {
                                        d > 1.0 -> String.format(Locale.ROOT, "%.2f", d)
                                        d >= 0.1 -> "1/${DecimalFormat("#").format(1.0 / d)}"
                                        else -> "1/${(1.0 / d).toInt()}"
                                    }
                                } catch (_: Exception) { "0" }
                            } else {
                                value = "0"
                            }
                        }

                        // GPS 海拔
                        attrKey.equals("\$GPSAltitude", ignoreCase = true) -> {
                            value = exi?.getAltitude(0.0) ?: 0.0
                        }

                        // GPS 经纬度（度分秒格式）
                        attrKey.lowercase().startsWith("\$gpslong") -> {
                            val gpsLong = exi?.getAttribute("GPSLongitude")
                            value = if (!gpsLong.isNullOrBlank()) {
                                toDmsString(gpsLong)
                            } else ""
                        }

                        attrKey.lowercase().startsWith("\$gpslat") -> {
                            val gpsLat = exi?.getAttribute("GPSLatitude")
                            value = if (!gpsLat.isNullOrBlank()) {
                                toDmsString(gpsLat)
                            } else ""
                        }

                        // GPS 海拔（米）
                        attrKey.lowercase().startsWith("\$gpsalt") -> {
                            val alt = exi?.getAltitude(0.0) ?: 0.0
                            value = if (attrKey.lowercase().endsWith("cn")) "${alt.toInt()}米" else alt.toInt()
                        }

                        // GPS 地理编码
                        attrKey.equals("\$gpsaddress", ignoreCase = true) -> {
                            value = getGpsField(exi, "address")
                        }
                        attrKey.equals("\$gpsprovince", ignoreCase = true) -> {
                            value = getGpsField(exi, "province")
                        }
                        attrKey.equals("\$gpscity", ignoreCase = true) -> {
                            value = getGpsField(exi, "city")
                        }
                        attrKey.equals("\$gpsdistrict", ignoreCase = true) -> {
                            value = getGpsField(exi, "district")
                        }
                        attrKey.equals("\$gpsstreet", ignoreCase = true) -> {
                            value = getGpsField(exi, "street")
                        }

                        // 拍摄参数汇总
                        attrKey.lowercase().startsWith("\$picinfo") -> {
                            value = getPicInfo(exi)
                        }

                        // 用户偏好设置
                        attrKey.startsWith("\$pref_") -> {
                            val prefKey = attrKey.substring(1)
                            value = getPreferenceValue(prefKey)
                            // 如果读不到值，使用默认值避免 text 被过滤
                            if (value.toString().isBlank()) {
                                value = when {
                                    prefKey.contains("title") -> android.os.Build.MODEL
                                    prefKey.contains("logo") -> "agc.png"
                                    else -> prefKey
                                }
                            }
                        }

                        // 系统属性
                        attrKey.lowercase().startsWith("\$os.") -> {
                            value = getSystemProperty(attrKey.substring(4))
                        }

                        // 通用 EXIF 字段
                        else -> {
                            val exifKey = attrKey.substring(1) // 去掉 $
                            value = exi?.getAttribute(exifKey) ?: attrKey
                        }
                    }
                } else if (EXIF_FIELD_LIST.any { it.equals(attr, ignoreCase = true) }) {
                    // 不带 $ 前缀的 EXIF 字段
                    // DateTime 特殊处理：返回 Date 对象以支持日期格式化
                    if (attr.equals("DateTime", ignoreCase = true)) {
                        val dateTimeStr = exi?.getAttribute(attr)
                        value = dateTimeStr?.let {
                            try {
                                SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT).parse(it)
                            } catch (_: Exception) {
                                Date()
                            }
                        } ?: Date()
                    } else {
                        value = exi?.getAttribute(attr)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to get text for: $attr", e)
            }

            valueArr[i] = value ?: ""
        }

        return valueArr
    }

    /**
     * 获取拍摄参数汇总信息
     */
    private fun getPicInfo(exi: ExifInterface?): String {
        if (exi == null) return ""
        return try {
            val sb = StringBuilder()
            val fl = exi.getAttribute("FocalLengthIn35mmFilm")
            if (!fl.isNullOrBlank()) {
                sb.append(fl)
            } else {
                val fl2 = exi.getAttribute("FocalLength")
                if (!fl2.isNullOrBlank()) {
                    val parts = fl2.split("/")
                    if (parts.size >= 2) {
                        sb.append(String.format(Locale.ROOT, "%.2f", parts[0].toFloat() / parts[1].toFloat()))
                    }
                }
            }
            sb.append("mm f/").append(exi.getAttribute("FNumber") ?: "")
            sb.append(" ")

            val ept = exi.getAttribute("ExposureTime")
            if (!ept.isNullOrBlank()) {
                try {
                    val d = ept.toDouble()
                    when {
                        d > 1.0 -> sb.append(String.format(Locale.ROOT, "%.2f", d))
                        d >= 0.1 -> sb.append("1/").append(DecimalFormat("#").format(1.0 / d))
                        else -> sb.append("1/").append((1.0 / d).toInt())
                    }
                } catch (_: Exception) {}
            }

            sb.append(" ISO").append(exi.getAttribute("ISOSpeedRatings") ?: "")
            sb.toString()
        } catch (e: Exception) {
            ""
        }
    }

    /**
     * GPS 坐标转度分秒格式
     */
    private fun toDmsString(str: String): String {
        if (str.isBlank()) return ""
        return try {
            val parts = str.split("/")
            val parts2 = parts[1].split(",")
            val parts3 = parts[2].split(",")
            val degree = parts[0].toInt()
            val minute = parts2[1].toInt()
            val secondFrac = parts3[1].toDouble() / parts[3].toDouble()
            val secondStr = secondFrac.toString().split(".")
            var second = secondStr[0].toInt()
            if (secondStr.size > 1 && secondStr[1].toInt() >= 5000) {
                second++
            }
            "${degree}°${minute}'${second}\""
        } catch (_: Exception) {
            str
        }
    }

    /**
     * 获取 GPS 地理编码字段
     */
    private fun getGpsField(exi: ExifInterface?, field: String): String {
        if (exi == null) return ""
        // 地理编码需要网络请求，这里返回空字符串
        // 实际使用时可以通过回调或异步方式获取
        return ""
    }

    /**
     * 获取用户偏好设置值
     */
    private fun getPreferenceValue(key: String): String {
        // 从 SharedPreferences 读取
        return try {
            val prefs = context.getSharedPreferences("watermark_prefs", Context.MODE_PRIVATE)
            prefs.getString(key, "") ?: ""
        } catch (_: Exception) { "" }
    }

    /**
     * 获取系统属性
     */
    private fun getSystemProperty(key: String): String {
        return try {
            val clazz = Class.forName("android.os.SystemProperties")
            val method = clazz.getMethod("get", String::class.java, String::class.java)
            method.invoke(null, key, "") as String
        } catch (_: Exception) { "" }
    }

    // ===== 图片合并 =====

    /**
     * 合并原始图片和水印
     *
     * 移植自 WaterMarkUtil.mergeBitmap
     */
    private fun mergeBitmap(topBitmap: Bitmap, bottomBitmap: Bitmap, isInner: Boolean, paddingBottom: Int = 0): Bitmap {
        val width = maxOf(topBitmap.width, bottomBitmap.width)

        var tempTop = topBitmap
        var tempBottom = bottomBitmap

        if (topBitmap.width != width) {
            tempTop = Bitmap.createScaledBitmap(topBitmap, width, (topBitmap.height.toFloat() / topBitmap.width * width).toInt(), false)
        } else if (bottomBitmap.width != width) {
            tempBottom = Bitmap.createScaledBitmap(bottomBitmap, width, (bottomBitmap.height.toFloat() / bottomBitmap.width * width).toInt(), false)
        }

        val height = if (isInner) tempTop.height else tempTop.height + tempBottom.height
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawBitmap(tempTop, 0f, 0f, null)
        canvas.drawBitmap(tempBottom, 0f, (height - tempBottom.height - paddingBottom).toFloat(), null)
        return bitmap
    }

    // ===== 工具方法 =====

}
