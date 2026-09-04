package com.android.watermarkdemo.watermark.dsl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.VectorDrawable
import android.util.Log
import java.io.File

/**
 * DSL 水印系统的图片加载器
 * 负责加载 Logo 和水印图片。
 */
object DslImageLoader {

    private const val TAG = "DslImageLoader"

    /** 水印配置文件所在的基础目录 */
    var baseConfigPath: String = ""

    /** Logo 搜索目录列表 */
    private val logoSearchDirs = mutableListOf<String>()

    /**
     * 添加 Logo 搜索目录
     */
    fun addLogoSearchDir(dir: String) {
        if (dir !in logoSearchDirs) {
            logoSearchDirs.add(dir)
        }
    }

    /**
     * 获取 Logo 图片的完整路径
     *
     * @param fileName Logo 文件名
     * @return 完整路径，未找到返回 null
     */
    fun getMyLogoPath(fileName: String?): String? {
        if (fileName.isNullOrBlank()) return null
        val name = fileName.trim()

        // 绝对路径直接返回
        if (name.startsWith("/")) {
            return if (File(name).exists()) name else null
        }

        // 在搜索目录中查找
        for (dir in logoSearchDirs) {
            val path = "$dir/$name"
            if (File(path).exists()) return path
        }

        // 在 baseConfigPath/logos/ 下查找
        if (baseConfigPath.isNotEmpty()) {
            val path = "$baseConfigPath/logos/$name"
            if (File(path).exists()) return path
        }

        return null
    }

    /**
     * 加载 Logo 图片
     *
     * @param context 上下文（用于加载 assets）
     * @param fileName Logo 文件名
     * @return Bitmap，加载失败返回 null
     */
    fun getMyLogo(context: Context, fileName: String?): Bitmap? {
        if (fileName.isNullOrBlank()) return null

        try {
            val path = getMyLogoPath(fileName)
            if (path != null) {
                return getBitmap(path)
            }

            // 尝试从 assets 加载
            return try {
                val inputStream = context.assets.open("watermark/logos/$fileName")
                val bitmap = BitmapFactory.decodeStream(inputStream)
                inputStream.close()
                bitmap?.copy(Bitmap.Config.ARGB_8888, true)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to load logo from assets: $fileName")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load logo: $fileName", e)
            return null
        }
    }

    /**
     * 从文件路径加载 Bitmap
     *
     * @param path 文件路径
     * @return Bitmap，加载失败返回 null
     */
    fun getBitmap(path: String?): Bitmap? {
        if (path.isNullOrBlank()) return null
        return try {
            val bitmap = BitmapFactory.decodeFile(path)
            bitmap?.copy(Bitmap.Config.ARGB_8888, true)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load bitmap: $path", e)
            null
        }
    }

    /**
     * 从 assets 加载 Bitmap
     *
     * @param context 上下文
     * @param assetPath assets 内路径
     * @return Bitmap，加载失败返回 null
     */
    fun getBitmapFromAssets(context: Context, assetPath: String): Bitmap? {
        return try {
            val inputStream = context.assets.open(assetPath)
            val bitmap = BitmapFactory.decodeStream(inputStream)
            inputStream.close()
            bitmap?.copy(Bitmap.Config.ARGB_8888, true)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load bitmap from assets: $assetPath")
            null
        }
    }

    /**
     * 缩放 Bitmap 到指定尺寸
     *
     * @param bitmap 原始 Bitmap
     * @param width 目标宽度，-1 表示按高度等比缩放
     * @param height 目标高度，-1 表示按宽度等比缩放
     * @return 缩放后的 Bitmap
     */
    fun scaleBitmap(bitmap: Bitmap, width: Int, height: Int): Bitmap {
        var w = width
        var h = height
        if (w < 1) {
            w = (bitmap.width * h) / bitmap.height
        }
        if (h < 1) {
            h = (bitmap.height * w) / bitmap.width
        }
        return Bitmap.createScaledBitmap(bitmap, w, h, false)
    }
}
