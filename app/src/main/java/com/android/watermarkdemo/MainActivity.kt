package com.android.watermarkdemo

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import android.media.ExifInterface
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.android.watermarkdemo.data.MediaRepository
import com.android.watermarkdemo.segmentation.RmbgSegmenter
import com.android.watermarkdemo.segmentation.SegmenterModel
import com.android.watermarkdemo.utils.ExifData
import com.android.watermarkdemo.watermark.ForegroundFrameComposer
import com.android.watermarkdemo.watermark.dsl.DslConfigParser
import com.android.watermarkdemo.watermark.dsl.DslJSONObject
import com.android.watermarkdemo.watermark.dsl.DslWatermarkEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 边框水印 Demo 主界面（Compose）
 *
 * 演示三种边框水印功能：
 * 1. [WatermarkMode.FOREGROUND]：前景边框水印（白色拍立得相框 + 主体穿透白框）
 *    - 调用 [RmbgSegmenter] 抠图得到主体 alpha mask
 *    - 调用 [ForegroundFrameComposer] 用 4 层 Canvas 渲染合成
 * 2. [WatermarkMode.BLUR]：虚化透明边框（高斯模糊背景 + 圆角照片 + 底部参数）
 *    - 由 [DslWatermarkEngine.renderBlurBorder] 实现
 *    - 配置来自 assets/watermark/watermark.conf 中的"虚化透明边框"样式
 * 3. [WatermarkMode.DSL]：DSL 相框水印（哈苏/徕卡/佳能等 35+ 种相框）
 *    - 由 [DslWatermarkEngine] 解析 watermark.conf 渲染
 */
class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    WatermarkDemoScreen()
                }
            }
        }
    }
}

/** 三种边框水印模式 */
enum class WatermarkMode(val displayName: String) {
    FOREGROUND("前景边框"),
    BLUR("虚化边框"),
    DSL("DSL 相框")
}

@Composable
fun WatermarkDemoScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var originalBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var resultBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var savedUri by remember { mutableStateOf<Uri?>(null) }
    var mode by remember { mutableStateOf(WatermarkMode.FOREGROUND) }
    var segmenterModel by remember { mutableStateOf(SegmenterModel.RMBG_14) }
    var dslConfigName by remember { mutableStateOf("") }
    var dslConfigs by remember { mutableStateOf<Map<String, DslJSONObject>>(emptyMap()) }
    var isLoading by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("请先选图，再点应用渲染") }

    // 懒加载 DSL 配置（首次进入界面时从 assets 读取 watermark.conf）
    LaunchedEffect(Unit) {
        dslConfigs = withContext(Dispatchers.IO) {
            DslConfigParser.loadConfigsFromAssets(context)
        }
        if (dslConfigName.isEmpty() && dslConfigs.isNotEmpty()) {
            // 默认选哈苏相框（标准），找不到则用第一个
            dslConfigName = dslConfigs.keys.firstOrNull { it.contains("哈苏") }
                ?: dslConfigs.keys.first()
        }
    }

    // 单例的抠图器和合成器（去 Hilt 后手动持有，全 Activity 共享）
    val segmenter = remember { RmbgSegmenter(context.applicationContext) }
    val composer = remember { ForegroundFrameComposer() }
    val mediaRepository = remember { MediaRepository(context.applicationContext) }

    // 系统相册 Photo Picker（minSdk=35，无需 READ_MEDIA_IMAGES 权限）
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                decodeWithExifOrientation(context, uri)
            }
            originalBitmap = bmp
            resultBitmap = null
            statusText = if (bmp != null)
                "已选图 ${bmp.width}x${bmp.height}，点「应用」渲染"
            else "图片加载失败"
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text("边框水印 Demo", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(4.dp))
        Text(
            "三种边框水印功能演示",
            style = MaterialTheme.typography.bodySmall
        )

        Spacer(Modifier.height(16.dp))
        Text("模式选择", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth()) {
            WatermarkMode.values().forEach { m ->
                FilterChip(
                    selected = mode == m,
                    onClick = { mode = m },
                    label = { Text(m.displayName) }
                )
                Spacer(Modifier.width(8.dp))
            }
        }

        // DSL 模式：下拉菜单直接选样式（35+ 种，菜单内部可滚动）
        if (mode == WatermarkMode.DSL && dslConfigs.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            var dslMenuExpanded by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { dslMenuExpanded = true }) {
                    Text("DSL 样式：$dslConfigName")
                    Icon(
                        imageVector = Icons.Filled.ArrowDropDown,
                        contentDescription = null
                    )
                }
                DropdownMenu(
                    expanded = dslMenuExpanded,
                    onDismissRequest = { dslMenuExpanded = false },
                    scrollState = rememberScrollState()
                ) {
                    dslConfigs.keys.forEach { name ->
                        DropdownMenuItem(
                            text = { Text(name) },
                            onClick = {
                                dslConfigName = name
                                dslMenuExpanded = false
                            }
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        // 图片预览区域（原图优先，渲染结果出来后覆盖）
        Box(
            Modifier
                .fillMaxWidth()
                .height(360.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            val bmp = resultBitmap ?: originalBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "预览图",
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text("尚未选图")
            }
        }

        Spacer(Modifier.height(12.dp))
        Text(statusText, style = MaterialTheme.typography.bodyMedium)

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.Start) {
            Button(onClick = {
                imagePicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            }) { Text("选图") }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = {
                    val orig = originalBitmap
                    if (orig == null) {
                        statusText = "请先选图"
                        return@Button
                    }
                    isLoading = true
                    statusText = "渲染中..."
                    scope.launch {
                        val result = withContext(Dispatchers.Default) {
                            try {
                                when (mode) {
                                    WatermarkMode.FOREGROUND -> {
                                        // 首次会从 assets 加载模型（RMBG 约 42MB，1~3s；
                                        // u2netp 仅 4.5MB，加载更快）
                                        segmenter.switchModel(segmenterModel)
                                        val mask = segmenter.segment(orig)
                                        if (mask == null) null
                                        else composer.compose(
                                            original = orig,
                                            mask = mask,
                                            config = ForegroundFrameComposer.FrameConfig(),
                                            exif = buildSampleExif()
                                        )
                                    }
                                    WatermarkMode.BLUR -> {
                                        val engine = DslWatermarkEngine(context)
                                        val blurConf = dslConfigs.entries
                                            .firstOrNull { it.key.contains("虚化") }?.value
                                        if (blurConf == null) null
                                        else {
                                            val isLandscape = orig.width > orig.height
                                            val oriented = DslConfigParser
                                                .getConfByOrientation(blurConf, isLandscape)
                                            engine.renderWithExifData(
                                                orig, oriented, buildSampleExif()
                                            )
                                        }
                                    }
                                    WatermarkMode.DSL -> {
                                        val engine = DslWatermarkEngine(context)
                                        val conf = dslConfigs[dslConfigName]
                                        if (conf == null) null
                                        else {
                                            val isLandscape = orig.width > orig.height
                                            val oriented = DslConfigParser
                                                .getConfByOrientation(conf, isLandscape)
                                            engine.renderWithExifData(
                                                orig, oriented, buildSampleExif()
                                            )
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                Log.e("WatermarkDemo", "Render failed", e)
                                null
                            }
                        }
                        resultBitmap = result
                        statusText = if (result != null) "渲染完成" else "渲染失败，看 logcat"
                        isLoading = false
                    }
                },
                enabled = !isLoading && originalBitmap != null
            ) { Text(if (isLoading) "渲染中..." else "应用") }
            Spacer(Modifier.width(8.dp))
            // 保存：将渲染结果 resultBitmap 以 JPEG 写入 MediaStore 的 Pictures/WatermarkDemo
            // minSdk=35，分区存储下写入应用自建的 MediaStore 记录无需存储权限
            Button(
                onClick = {
                    val result = resultBitmap
                    if (result == null) {
                        statusText = "请先渲染再保存"
                        return@Button
                    }
                    scope.launch {
                        val saved = withContext(Dispatchers.IO) {
                            mediaRepository.saveBitmapToMediaStore(result)
                        }
                        savedUri = saved
                        statusText = if (saved != null) "已保存到相册" else "保存失败，看 logcat"
                    }
                },
                enabled = resultBitmap != null
            ) { Text("保存") }
            Spacer(Modifier.width(8.dp))
            // 查看：用保存返回的 Uri 拉起系统图库，授予临时读权限
            Button(
                onClick = {
                    val uri = savedUri
                    if (uri == null) {
                        statusText = "请先保存"
                        return@Button
                    }
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "image/jpeg")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    try {
                        context.startActivity(intent)
                    } catch (e: Exception) {
                        statusText = "没有可查看图片的应用"
                    }
                },
                enabled = savedUri != null
            ) { Text("查看") }
        }

        // 抠图模型选择：切换时会先释放上一个模型再加载新模型（仅前景边框模式使用）
        if (mode == WatermarkMode.FOREGROUND) {
            Spacer(Modifier.height(12.dp))
            var modelMenuExpanded by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { modelMenuExpanded = true }) {
                    Text("抠图模型：${segmenterModel.displayName}")
                    Icon(
                        imageVector = Icons.Filled.ArrowDropDown,
                        contentDescription = null
                    )
                }
                DropdownMenu(
                    expanded = modelMenuExpanded,
                    onDismissRequest = { modelMenuExpanded = false }
                ) {
                    SegmenterModel.entries.forEach { m ->
                        DropdownMenuItem(
                            text = { Text("${m.displayName}（输入 ${m.inputSize}）") },
                            onClick = {
                                modelMenuExpanded = false
                                if (m != segmenterModel) {
                                    segmenterModel = m
                                    isLoading = true
                                    statusText = "正在切换模型：${m.displayName}（释放旧模型并加载）..."
                                    scope.launch {
                                        val ok = segmenter.switchModel(m)
                                        statusText = if (ok) "已切换到 ${m.displayName}"
                                        else "模型切换失败，看 logcat"
                                        isLoading = false
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

/**
 * 构造一份示例 EXIF 数据（演示用，实际工程从相机采集）
 */
private fun buildSampleExif(): ExifData {
    return ExifData(
        timestamp = System.currentTimeMillis(),
        orientation = 0,
        focalLength = 26f,
        aperture = 1.8f,
        iso = 100,
        exposureTime = 8_000_000L,
        make = Build.MANUFACTURER,
        model = Build.MODEL,
        gpsLatitude = 39.9042,
        gpsLongitude = 116.4074,
        gpsAltitude = 50.0
    )
}

/**
 * 解码指定 [uri] 的图片并按 EXIF orientation 旋转至正确显示方向。
 *
 * BitmapFactory.decodeStream 不读取 EXIF orientation 标签，竖拍照片解码后会"躺着"显示，
 * 且不同手机存储方向策略不同，导致同一界面下图片方向不一致。这里在解码后用
 * android.media.ExifInterface 读出 orientation，再用 Matrix 旋转 Bitmap。
 */
private fun decodeWithExifOrientation(context: android.content.Context, uri: Uri): Bitmap? {
    // 1. 解码原始像素（流会被消费，需重新开流读 EXIF）
    val raw = context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it)?.copy(Bitmap.Config.ARGB_8888, true)
    } ?: return null

    // 2. 读取 EXIF orientation（系统相机竖拍常为 6=90°，部分机型为 8=270°）
    val orientation = context.contentResolver.openInputStream(uri)?.use { input ->
        try {
            ExifInterface(input).getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
            )
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
    } ?: ExifInterface.ORIENTATION_NORMAL

    // 3. 换算为旋转角度
    val rotation = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
    if (rotation == 0f) return raw

    // 4. 旋转
    val matrix = Matrix().apply { postRotate(rotation) }
    return Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
}
