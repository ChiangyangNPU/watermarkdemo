package com.android.watermarkdemo.utils

/**
 * EXIF 数据模型
 *
 * 封装拍照时需要写入 JPEG 文件的所有 EXIF 字段。
 * 数据来自多个来源：系统时间、Build 信息、CameraCharacteristics、
 * TotalCaptureResult、GPS 定位。
 *
 * @author chiangyang
 * @property timestamp 拍摄时间戳（System.currentTimeMillis()）
 * @property orientation 方向角度（0/90/180/270）
 * @property focalLength 焦距（mm），如 4.0
 * @property aperture 光圈 f 值，如 1.8
 * @property iso ISO 感光度
 * @property exposureTime 曝光时间（纳秒）
 * @property make 设备制造商（Build.MANUFACTURER）
 * @property model 设备型号（Build.MODEL）
 * @property gpsLatitude GPS 纬度
 * @property gpsLongitude GPS 经度
 * @property gpsAltitude GPS 海拔（米）
 */
data class ExifData(
    val timestamp: Long,
    val orientation: Int,
    val focalLength: Float? = null,
    val aperture: Float? = null,
    val iso: Int? = null,
    val exposureTime: Long? = null,
    val whiteBalance: Int? = null,
    val flash: Int? = null,
    val make: String = android.os.Build.MANUFACTURER,
    val model: String = android.os.Build.MODEL,
    val gpsLatitude: Double? = null,
    val gpsLongitude: Double? = null,
    val gpsAltitude: Double? = null,
)
