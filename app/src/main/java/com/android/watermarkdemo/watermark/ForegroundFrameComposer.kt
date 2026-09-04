package com.android.watermarkdemo.watermark

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Log
import com.android.watermarkdemo.utils.ExifData

/**
 * 前景边框合成器
 *
 * 将原始照片、白色边框、主体遮罩合成为最终照片。
 * 使用策略模式，支持不同的边框定位方式：
 * - [GuidedFrameStrategy]：预览引导模式（思路 A），边框居中
 * - 预留：智能定位模式（思路 B），根据主体位置自动放置边框
 *
 * @author chiangyang
 */
class ForegroundFrameComposer {

    companion object {
        private const val TAG = "ForegroundFrameComposer"
    }

    /**
     * 边框配置
     *
     * @param marginRatio 白框竖矩形距画布左/右/上边缘的比例（0~1，默认 0.1 = 10%）
     * @param borderWidthPx 白色边框可见宽度（px），即 Layer 2 原图裁剪缩进量（默认 15px）
     * @param cornerRadiusDp 白色边框圆角半径（dp），拍立得风格通常为直角 0
     * @param infoHeightRatio 底部白条（信息区域）占白框总高度的比例（默认 0.15）
     * @param subjectScale 主体缩放比例（默认 1.0 = 不缩放，保持与原图一致）
     * @param showInfo 是否显示拍摄参数信息
     * @param customInfoText 自定义信息文字（为空则使用 EXIF 参数）
     */
    data class FrameConfig(
        val marginRatio: Float = 0.15f,
        val borderWidthPx: Float = 15f,
        val cornerRadiusDp: Float = 0f,
        val infoHeightRatio: Float = 0.15f,
        val subjectScale: Float = 1.0f,
        val showInfo: Boolean = true,
        val customInfoText: String = "",
    )

    /**
     * 前景边框策略接口
     */
    interface ForegroundFrameStrategy {
        /**
         * 合成最终照片
         *
         * @param original 原始照片
         * @param mask alpha mask（同尺寸，0=背景, 255=主体）
         * @param config 边框配置
         * @param exif EXIF 信息（用于显示拍摄参数）
         * @return 合成后的照片
         */
        fun compose(
            original: Bitmap,
            mask: Bitmap,
            config: FrameConfig,
            exif: ExifData? = null
        ): Bitmap
    }

    /**
     * 思路 A：预览引导模式
     *
     * 4 层级 Canvas 渲染（从底层到顶层）：
     *   Layer 1: 完整原始照片铺满画布（消除所有透明区域）
     *   Layer 2: 白色拍立得相框覆盖（Path 带孔洞 = 白边 + 底部白条）
     *   Layer 3: 抠图透明树木（树枝穿透白框）
     *   Layer 4: 相机参数水印文字（底部白条上，最顶层）
     *
     * 顺序不可调换。白框必须在原图之后绘制，通过 Path 孔洞露出照片中央区域。
     */
    inner class GuidedFrameStrategy : ForegroundFrameStrategy {

        override fun compose(
            original: Bitmap,
            mask: Bitmap,
            config: FrameConfig,
            exif: ExifData?
        ): Bitmap {
            val width = original.width
            val height = original.height

            // 创建合成画布（尺寸 = 原图尺寸，不拓展）
            val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(result)

            // ---- 布局计算 ----
            val marginX = width * config.marginRatio
            val marginYTop = height * config.marginRatio  // 仅顶部边距
            val frameHeight = height - marginYTop          // 白框总高度（含底部白条）
            val infoHeight = if (config.showInfo) frameHeight * config.infoHeightRatio else 0f
            val borderWidth = config.borderWidthPx

            // 竖长白矩形区域：左/右/上有 margin，底部与白条连通
            val frameLeft = marginX
            val frameTop = marginYTop
            val frameRight = width - marginX
            val frameBottom = height - infoHeight

            // ============================================
            // Layer 1（最底层）：完整原始照片铺满画布
            // 填充画布所有像素，确保白框外缘有照片背景（蓝天）
            // 而不是透明/黑色
            // ============================================
            canvas.drawBitmap(original, 0f, 0f, null)

            // ============================================
            // Layer 2：白色拍立得相框（Path 带孔洞，覆盖在照片上方）
            //
            // Path 结构：
            //   外层 CW 矩形 = 白框外边界（frame 区域 + 底部白条）
            //   内层 CCW 矩形 = 照片视窗孔洞（照片从这里露出）
            //
            // 效果：白框覆盖照片边缘 → 左/右/上白边 + 底部白条
            //       照片从中间孔洞露出
            // ============================================
            val whiteFramePath = android.graphics.Path().apply {
                // 外层：覆盖整个白框区域（竖矩形 + 底部白条，全宽）
                // 底部白条扩展到画布全宽，消除左右黑色区域
                addRect(frameLeft, frameTop, frameRight, height.toFloat(),
                    android.graphics.Path.Direction.CW)
                // 内层孔洞：照片视窗（竖矩形向内缩进 borderWidth）
                // 孔洞下边界停在 frameBottom，底部白条保持完整白色
                addRect(frameLeft + borderWidth, frameTop + borderWidth,
                    frameRight - borderWidth, frameBottom,
                    android.graphics.Path.Direction.CCW)
            }
            val whiteFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }
            canvas.drawPath(whiteFramePath, whiteFillPaint)

            // ============================================
            // Layer 3（图像顶层）：抠图透明树木
            // 树枝覆盖白框边缘 → "树枝穿透相框"视觉
            // 裁剪到底部白条上沿，防止抠图噪点污染文字区
            // ============================================
            canvas.save()
            if (infoHeight > 0f) {
                canvas.clipRect(0f, 0f, width.toFloat(), height - infoHeight)
            }
            drawSubjectBitmap(canvas, original, mask, config.subjectScale, width, height)
            canvas.restore()

            // ============================================
            // Layer 4（最顶层）：相机参数水印文字
            // 绘制在底部白条上，全局最顶层，不被任何画面遮挡
            // ============================================
            if (config.showInfo && infoHeight > 0f) {
                // 底部白条矩形（全宽）
                val stripRect = RectF(
                    0f,
                    height - infoHeight,
                    width.toFloat(),
                    height.toFloat()
                )
                drawInfoText(canvas, stripRect, exif, config)
            }

            Log.d(TAG, "Composed: ${width}x${height}, " +
                    "marginRatio=${config.marginRatio}, borderWidth=$borderWidth, infoHeight=$infoHeight")
            return result
        }
    }

    /** 当前使用的策略 */
    private var strategy: ForegroundFrameStrategy = GuidedFrameStrategy()

    /**
     * 设置边框策略
     */
    fun setStrategy(strategy: ForegroundFrameStrategy) {
        this.strategy = strategy
    }

    /**
     * 合成前景边框照片
     *
     * @param original 原始照片
     * @param mask alpha mask（同尺寸）
     * @param config 边框配置
     * @param exif EXIF 信息
     * @return 合成后的照片
     */
    fun compose(
        original: Bitmap,
        mask: Bitmap,
        config: FrameConfig = FrameConfig(),
        exif: ExifData? = null
    ): Bitmap {
        Log.d(TAG, "Composing: ${original.width}x${original.height}, " +
                "margin=${config.marginRatio}, strategy=${strategy::class.simpleName}")
        return strategy.compose(original, mask, config, exif)
    }

    /**
     * 绘制拍摄参数信息
     */
    private fun drawInfoText(
        canvas: Canvas,
        infoRect: RectF,
        exif: ExifData?,
        config: FrameConfig
    ) {
        val text = if (config.customInfoText.isNotEmpty()) {
            config.customInfoText
        } else {
            buildExifInfoText(exif)
        }

        if (text.isEmpty()) return

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#333333")
            textSize = infoRect.height() * 0.2f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
        }

        val textX = infoRect.centerX()
        val textY = infoRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
        canvas.drawText(text, textX, textY, textPaint)
    }

    /**
     * 从 EXIF 构建信息文字
     */
    private fun buildExifInfoText(exif: ExifData?): String {
        if (exif == null) return ""

        val parts = mutableListOf<String>()

        // 焦距（35mm 等效）
        exif.focalLength?.let {
            parts.add("${it.toInt()}mm")
        }
        // 光圈
        exif.aperture?.let {
            parts.add("f/$it")
        }
        // 快门（纳秒转换为秒）
        exif.exposureTime?.let {
            val seconds = it / 1_000_000_000f
            parts.add(if (seconds < 1f) "1/${(1f / seconds).toInt()}s" else "${seconds}s")
        }
        // ISO
        exif.iso?.let {
            parts.add("ISO$it")
        }

        return parts.joinToString("  ")
    }

    /**
     * 绘制抠图主体 Bitmap（不带边框裁剪）
     *
     * 先画原图，再用 mask 以 [PorterDuff.Mode.DST_IN] 混合：
     * 结果 alpha = 原图 alpha(255) × mask alpha = mask alpha，
     * 与"逐像素替换 alpha 通道"数学等价，但不分配全尺寸像素数组，
     * 内存和耗时都显著更低（1200 万像素照片约省 96MB 数组 + 数百毫秒遍历）。
     * 调用者负责设置 canvas clip（可选：排除底部白条区域）。
     * 主体不裁剪到边框内，允许树枝延伸到白框上方形成"穿透"效果。
     */
    private fun drawSubjectBitmap(
        canvas: Canvas,
        original: Bitmap,
        mask: Bitmap,
        subjectScale: Float,
        imageWidth: Int,
        imageHeight: Int
    ) {
        val subjectBitmap = Bitmap.createBitmap(imageWidth, imageHeight, Bitmap.Config.ARGB_8888)
        val subjectCanvas = Canvas(subjectBitmap)

        subjectCanvas.drawBitmap(original, 0f, 0f, null)

        val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        subjectCanvas.drawBitmap(mask, 0f, 0f, maskPaint)

        // 绘制主体（调用者已设置好 clip，如排除底部白条）
        if (subjectScale != 1.0f) {
            val scaledWidth = (imageWidth * subjectScale).toInt()
            val scaledHeight = (imageHeight * subjectScale).toInt()
            val offsetX = ((imageWidth - scaledWidth) / 2).toFloat()
            val offsetY = ((imageHeight - scaledHeight) / 2).toFloat()

            val scaledSubject = Bitmap.createScaledBitmap(subjectBitmap, scaledWidth, scaledHeight, true)
            canvas.drawBitmap(scaledSubject, offsetX, offsetY, null)
            scaledSubject.recycle()
        } else {
            canvas.drawBitmap(subjectBitmap, 0f, 0f, null)
        }

        subjectBitmap.recycle()
    }
}
