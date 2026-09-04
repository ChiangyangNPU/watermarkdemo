package com.android.watermarkdemo.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.ByteArrayOutputStream

/**
 * 媒体数据仓库
 *
 * 封装将渲染后的水印照片保存到 MediaStore 的逻辑。
 *
 * 权限说明：本工程 minSdk=35（Android 15+），在分区存储下，应用通过
 * [MediaStore] 写入自己创建的图片记录无需任何存储权限，因此 AndroidManifest
 * 不必声明 WRITE_EXTERNAL_STORAGE / READ_MEDIA_IMAGES 等权限。
 *
 * @author chiangyang
 */
class MediaRepository(private val context: Context) {

    /**
     * 将 [bitmap] 以 JPEG 形式保存到 MediaStore 的 Pictures/WatermarkDemo 目录
     *
     * @param bitmap 待保存的水印渲染结果
     * @param quality JPEG 压缩质量（0-100），默认 100
     * @return Uri? 保存成功返回新建记录的 Uri，失败返回 null
     */
    fun saveBitmapToMediaStore(bitmap: Bitmap, quality: Int = 100): Uri? {
        val bytes = bitmapToJpegBytes(bitmap, quality) ?: return null

        val values = ContentValues().apply {
            put(
                MediaStore.Images.Media.DISPLAY_NAME,
                "WatermarkDemo_${System.currentTimeMillis()}.jpg"
            )
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.WIDTH, bitmap.width)
            put(MediaStore.Images.Media.HEIGHT, bitmap.height)
            put(
                MediaStore.Images.Media.RELATIVE_PATH,
                Environment.DIRECTORY_PICTURES + "/WatermarkDemo"
            )
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val uri = context.contentResolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ) ?: return null

        return try {
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            uri
        } catch (e: Exception) {
            Log.w(TAG, "Failed to save photo", e)
            context.contentResolver.delete(uri, null, null)
            null
        }
    }

    /**
     * 将 [bitmap] 压缩为 JPEG 字节数组
     *
     * @param bitmap 待压缩的位图
     * @param quality JPEG 压缩质量（0-100）
     * @return ByteArray? 压缩成功返回字节数组，失败返回 null
     */
    private fun bitmapToJpegBytes(bitmap: Bitmap, quality: Int): ByteArray? {
        return try {
            val baos = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            baos.toByteArray()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to compress bitmap", e)
            null
        }
    }

    companion object {
        private const val TAG = "MediaRepository"
    }
}
