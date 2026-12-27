# WatermarkDemo

## 1. 项目简介

WatermarkDemo 是一个边框水印 Demo，专注于演示三种边框水印效果的渲染流程，只保留与水印渲染相关的最小可运行集合。

工程通过 Jetpack Compose 构建单 Activity 界面，用户从相册选图后，可在前景边框、虚化透明边框、DSL 相框三种模式间切换并预览渲染结果。其中前景边框依赖 RMBG-1.4 ONNX 抠图模型（通过 C++ JNI + ONNX Runtime 推理），DSL 相框通过解析 `watermark.conf` 配置文件渲染 35+ 种相框样式（哈苏、徕卡、佳能等）。

## 2. 功能特性

工程演示三种边框水印效果：

| 模式 | 名称 | 实现入口 | 说明 |
|------|------|----------|------|
| `FOREGROUND` | 前景边框 | `ForegroundFrameComposer` | 白色拍立得相框 + 主体穿透白框，使用 RMBG-1.4 抠图得到主体 alpha mask，再用 4 层 Canvas 合成 |
| `BLUR` | 虚化透明边框 | `DslWatermarkEngine.renderBlurBorder` | 高斯模糊背景 + 圆角照片 + 底部拍摄参数，配置来自 `watermark.conf` 中的"虚化透明边框"样式 |
| `DSL` | DSL 相框 | `DslWatermarkEngine` | 解析 `watermark.conf` 渲染哈苏/徕卡/佳能等 35+ 种相框样式，支持下拉菜单选择 |

### 效果示例

| 前景边框（FOREGROUND） | 虚化透明边框（BLUR） |
|:---:|:---:|
| ![前景边框：白色拍立得相框，树干穿透白框延伸到底部，底部白条显示 26mm f/1.8 1/124s ISO100](docs/images/foreground-frame.jpg) | ![虚化透明边框：高斯模糊背景 + 圆角照片，底部显示机型、拍摄时间与焦距/光圈/曝光/ISO](docs/images/blur-border.jpg) |

其他特性：

- 内置 RMBG-1.4 ONNX 抠图模型（`assets/models/rmbg14.onnx`，约 42MB），通过 C++ JNI 调用 ONNX Runtime 推理
- 使用 Android Photo Picker 选图，`minSdk=35` 无需 `READ_MEDIA_IMAGES` 权限
- DSL 引擎移植自 `WaterMarkUtil`，支持坐标表达式、EXIF 字段、GPS 度分秒、可见性依赖等高级特性
- 纯 Jetpack Compose UI，单 Activity 架构，去 Hilt 改为手动构造单例
- 渲染结果可一键保存到相册（`MediaStore` 写入 `Pictures/WatermarkDemo`，`minSdk=35` 无需存储权限）
- 保存后可点击「查看」拉起系统图库预览最新保存的水印照片

## 3. 工程架构

```mermaid
graph TD
    subgraph UI["UI 层"]
        MA["MainActivity<br/>(Compose 单 Activity)"]
        MR["MediaRepository<br/>(保存到相册)"]
    end

    subgraph Renderers["渲染层 (Kotlin)"]
        FFC["ForegroundFrameComposer<br/>(前景边框)"]
        RS["RmbgSegmenter<br/>(RMBG 抠图)"]
        DWE["DslWatermarkEngine<br/>(虚化边框 / DSL 相框)"]
        DCP["DslConfigParser<br/>(解析 watermark.conf)"]
    end

    subgraph Native["Native 层 (C++)"]
        JNI["rmbg_engine_jni.cpp<br/>(librmbg_engine.so)"]
        ORT["ONNX Runtime<br/>(libonnxruntime.so)"]
    end

    subgraph Assets["Assets 资源"]
        CONF["watermark/watermark.conf<br/>(DSL 配置 + 35+ 样式)"]
        ONNX["models/rmbg14.onnx<br/>(RMBG-1.4 抠图模型)"]
        LOGO["watermark/logos/agc.png<br/>(水印 Logo)"]
    end

    subgraph System["系统 MediaStore"]
        MS["Pictures/WatermarkDemo<br/>(保存的 JPEG)"]
    end

    MA -->|"FOREGROUND 模式"| FFC
    MA -->|"FOREGROUND 模式"| RS
    MA -->|"BLUR / DSL 模式"| DWE
    MA -->|"启动加载"| DCP

    FFC --> RS
    RS -->|"JNI 调用"| JNI
    JNI --> ORT
    RS -.->|"加载模型"| ONNX

    DWE --> DCP
    DCP -.->|"读取"| CONF
    DWE -.->|"读取 Logo"| LOGO

    MA -->|"保存"| MR
    MR -->|"写入 JPEG"| MS
    MA -->|"查看"| MS
```

## 4. 工程结构

| 目录 | 说明 |
|------|------|
| `app/src/main/cpp/` | C++ JNI 源码与 ONNX Runtime 头文件、预编译库 |
| `app/src/main/cpp/CMakeLists.txt` | CMake 构建脚本，编译 `librmbg_engine.so` |
| `app/src/main/cpp/rmbg/rmbg_engine_jni.cpp` | RMBG 抠图 JNI 实现（模型加载、推理、mask 返回） |
| `app/src/main/cpp/onnxruntime/include/` | ONNX Runtime C++ API 头文件（需单独下载放置） |
| `app/src/main/cpp/onnxruntime/lib/arm64-v8a/` | ONNX Runtime 预编译 `.so`（`libonnxruntime.so` 等） |
| `app/src/main/assets/models/rmbg14.onnx` | RMBG-1.4 抠图模型文件（约 42MB） |
| `app/src/main/assets/watermark/watermark.conf` | DSL 水印配置文件，包含 35+ 种相框样式与虚化边框样式 |
| `app/src/main/assets/watermark/logos/` | DSL 水印用到的 Logo 图片（如 `agc.png`） |
| `app/src/main/java/com/android/watermarkdemo/` | Kotlin 源码根包 |
| `app/src/main/java/com/android/watermarkdemo/MainActivity.kt` | Compose 主界面，选图、渲染、保存、查看 |
| `app/src/main/java/com/android/watermarkdemo/data/` | 数据层（`MediaRepository`：保存水印照片到 MediaStore） |
| `app/src/main/java/com/android/watermarkdemo/segmentation/` | 抠图相关类（`RmbgSegmenter`） |
| `app/src/main/java/com/android/watermarkdemo/watermark/` | 水印合成器（`ForegroundFrameComposer`） |
| `app/src/main/java/com/android/watermarkdemo/watermark/dsl/` | DSL 水印引擎及配套工具类 |
| `app/src/main/java/com/android/watermarkdemo/utils/` | 工具类（`ExifData` 等） |
| `app/src/main/AndroidManifest.xml` | 清单文件，仅声明 `MainActivity`，无任何运行时权限 |
| `gradle/libs.versions.toml` | 版本目录（AGP、Kotlin、Compose BOM、ONNX Runtime 等） |
| `settings.gradle.kts` | 工程设置，`rootProject.name = "WatermarkDemo"` |

## 5. 关键模块说明

| 类 / 文件 | 职责 |
|-----------|------|
| `MainActivity` | Compose 单 Activity 入口，持有 `RmbgSegmenter`、`ForegroundFrameComposer`、`MediaRepository` 单例，负责选图、模式切换、调度渲染、保存与查看 |
| `MediaRepository` | 媒体数据仓库，将渲染结果 Bitmap 压缩为 JPEG 写入 `MediaStore` 的 `Pictures/WatermarkDemo`，返回 Uri 供「查看」使用 |
| `ForegroundFrameComposer` | 前景边框合成器，策略模式实现 4 层 Canvas 渲染（原图 → 白色相框 Path 孔洞 → 抠图主体 → EXIF 文字） |
| `ForegroundFrameComposer.FrameConfig` | 前景边框配置数据类，包含 `marginRatio`、`borderWidthPx`、`cornerRadiusDp`、`infoHeightRatio`、`subjectScale`、`showInfo`、`customInfoText` |
| `ForegroundFrameComposer.GuidedFrameStrategy` | 思路 A 预览引导模式策略，白框居中、4 层顺序不可调换 |
| `RmbgSegmenter` | RMBG-1.4 抠图器，通过 JNI 调用 C++ 推理，输入 Bitmap 返回同尺寸 alpha mask（0=背景, 255=主体） |
| `DslWatermarkEngine` | DSL 水印渲染引擎，移植自 `WaterMarkUtil`，负责解析配置、提取 EXIF、计算坐标、绘制水印；同时实现 `renderBlurBorder` 虚化边框 |
| `DslConfigParser` | 从 `assets/watermark/watermark.conf` 加载多套 DSL 配置，并按横竖屏选择对应配置 |
| `DslJSONObject` / `DslJSONArray` | DSL 配置使用的 JSON 对象/数组封装，支持大小写忽略的 `getXxx` 访问 |
| `DslExpressionEvaluator` | DSL 坐标表达式求值器（支持 `\|100`、`100\|`、`0-w/2`、`{a.y}`、`$w`/`$h` 等） |
| `DslImageLoader` | DSL 图片加载器，负责从配置路径或 Logo 资源加载 Bitmap 并按 `size` 缩放 |
| `ExifData` | 拍摄参数数据类（焦距、光圈、ISO、曝光时间、GPS 等），Demo 中由 `buildSampleExif()` 构造示例值 |
| `rmbg_engine_jni.cpp` | C++ JNI 实现，使用 ONNX Runtime C++ API 加载 `rmbg14.onnx`、做预处理/推理/后处理，返回 alpha mask `byte[]` |
| `CMakeLists.txt` | CMake 构建 `librmbg_engine.so`，链接 `onnxruntime`、`jnigraphics`、`android`、`log` |

## 6. 类图

```mermaid
classDiagram
    class MainActivity {
        +onCreate(savedInstanceState: Bundle)
        -segmenter: RmbgSegmenter
        -composer: ForegroundFrameComposer
        -mediaRepository: MediaRepository
        -buildSampleExif(): ExifData
    }

    class WatermarkMode {
        <<enumeration>>
        FOREGROUND
        BLUR
        DSL
        +displayName: String
    }

    class RmbgSegmenter {
        -context: Context
        -isInitialized: Boolean
        +initialize(): Boolean
        +segment(image: Bitmap, threshold: Float): Bitmap?
        +segmentRaw(image: Bitmap, threshold: Float): ByteArray?
        +release()
        -external loadNativeModel(assetManager: Any, name: String): Boolean
        -external segmentNative(bitmap: Bitmap, threshold: Float): ByteArray
        -external releaseNativeModel()
    }

    class ForegroundFrameComposer {
        -strategy: ForegroundFrameStrategy
        +compose(original, mask, config, exif): Bitmap
        +setStrategy(strategy: ForegroundFrameStrategy)
    }

    class FrameConfig {
        +marginRatio: Float
        +borderWidthPx: Float
        +cornerRadiusDp: Float
        +infoHeightRatio: Float
        +subjectScale: Float
        +showInfo: Boolean
        +customInfoText: String
    }

    class ForegroundFrameStrategy {
        <<interface>>
        +compose(original, mask, config, exif): Bitmap
    }

    class GuidedFrameStrategy {
        +compose(original, mask, config, exif): Bitmap
    }

    class DslWatermarkEngine {
        -context: Context
        -geometryMap: HashMap
        +render(bitmap, conf): Bitmap
        +render(bitmap, conf, exif): Bitmap
        +renderWithExifData(bitmap, conf, exifData): Bitmap
        +renderFromPath(picPath, conf): Bitmap?
        -renderBlurBorder(picBit, exif, conf): Bitmap?
    }

    class ExifData {
        +timestamp: Long
        +orientation: Int
        +focalLength: Float
        +aperture: Float
        +iso: Int
        +exposureTime: Long
        +make: String
        +model: String
        +gpsLatitude: Double
        +gpsLongitude: Double
        +gpsAltitude: Double
    }

    class MediaRepository {
        -context: Context
        +saveBitmapToMediaStore(bitmap, quality): Uri?
    }

    MainActivity --> RmbgSegmenter : 持有
    MainActivity --> ForegroundFrameComposer : 持有
    MainActivity --> MediaRepository : 持有
    MainActivity --> DslWatermarkEngine : 按需创建
    MainActivity ..> WatermarkMode : 切换
    MainActivity ..> ExifData : buildSampleExif()
    ForegroundFrameComposer --> ForegroundFrameStrategy : 使用
    ForegroundFrameComposer *-- FrameConfig : 内部数据类
    ForegroundFrameStrategy <|-- GuidedFrameStrategy
    RmbgSegmenter ..> ExifData : 间接（由 composer 传入）
```

## 7. 三种水印的使用流程

```mermaid
sequenceDiagram
    participant User as 用户
    participant MA as MainActivity
    participant Picker as Photo Picker
    participant RS as RmbgSegmenter
    participant FFC as ForegroundFrameComposer
    participant DWE as DslWatermarkEngine
    participant JNI as rmbg_engine (C++)
    participant Assets as Assets (onnx/conf)
    participant MR as MediaRepository
    participant MS as MediaStore

    User->>MA: 点击「选图」
    MA->>Picker: launch(ImageOnly)
    Picker-->>MA: 返回 uri
    MA->>MA: BitmapFactory.decodeStream<br/>copy(ARGB_8888)
    MA-->>User: 显示原图预览

    User->>MA: 选择模式 + 点击「应用」

    alt FOREGROUND 前景边框
        MA->>RS: initialize()
        RS->>JNI: loadNativeModel(assets, "rmbg14.onnx")
        JNI->>Assets: 读取 rmbg14.onnx (~1-3s)
        Assets-->>JNI: 模型字节
        JNI-->>RS: true
        MA->>RS: segment(original)
        RS->>JNI: segmentNative(bitmap, 0.5)
        JNI-->>RS: alphaMask byte[]
        RS-->>MA: mask Bitmap
        MA->>FFC: compose(original, mask, FrameConfig(), exif)
        FFC->>FFC: Layer1 原图 + Layer2 白框 + Layer3 主体 + Layer4 文字
        FFC-->>MA: 合成 Bitmap
    else BLUR 虚化边框
        MA->>DWE: renderWithExifData(original, blurConf, exif)
        DWE->>DWE: renderBlurBorder()
        DWE->>DWE: boxBlur 缩小模糊 + 圆角裁剪 + 半透明遮罩 + 文字
        DWE-->>MA: 渲染 Bitmap
    else DSL 相框
        MA->>DWE: renderWithExifData(original, dslConf, exif)
        DWE->>DWE: 解析 list + initTextAndImages + initVisibles
        DWE->>DWE: 按 drawType 绘制 text/image/line/rect/circle
        DWE->>DWE: mergeBitmap 合并原图与水印
        DWE-->>MA: 渲染 Bitmap
    end

    MA-->>User: 预览区刷新为结果 Bitmap

    User->>MA: 点击「保存」
    MA->>MR: saveBitmapToMediaStore(result)
    MR->>MS: insert + openOutputStream + write JPEG
    MS-->>MR: Uri
    MR-->>MA: savedUri
    MA-->>User: 提示「已保存到相册」

    User->>MA: 点击「查看」
    MA->>MA: Intent(ACTION_VIEW, savedUri)
    MA->>MS: startActivity + FLAG_GRANT_READ_URI_PERMISSION
    MS-->>User: 系统图库预览照片
```

## 8. 环境要求

| 项 | 要求 |
|----|------|
| Android Studio | 推荐 Ladybug 及以上（支持 AGP 8.13.2） |
| JDK | Java 11（`sourceCompatibility` / `targetCompatibility = 11`，`jvmTarget = "11"`） |
| Kotlin | 2.0.21（带 `org.jetbrains.kotlin.plugin.compose` 编译器插件） |
| NDK | 27.0.12077973（RMBG JNI 用该版本编译） |
| CMake | 3.22.1（`externalNativeBuild` 指定） |
| minSdk | 35（仅支持 Android 15+ 真机） |
| targetSdk / compileSdk | 36 |
| ABI | 仅 `arm64-v8a`（RMBG 模型只量过该 ABI） |
| STL | `c++_shared`（ONNX Runtime C++ API 需要） |
| Compose BOM | 2024.12.01 |
| Activity Compose | 1.9.3 |
| Lifecycle | 2.8.7 |
| ONNX Runtime | 1.17.0（`com.microsoft.onnxruntime:onnxruntime-android`） |
| 协程 | 1.8.1（`RmbgSegmenter.segment` 是 suspend） |
| ExifInterface | 1.3.7（DSL 引擎写入拍摄参数到 JPEG EXIF） |
| AGP | 8.13.2 |

## 9. 集成步骤

从零搭建运行 WatermarkDemo 的步骤：

1. **clone 工程**
   ```bash
   git clone <仓库地址> WatermarkDemo
   cd WatermarkDemo
   ```

2. **用 Android Studio 打开**
   - 启动 Android Studio，选择 `Open`，定位到 `WatermarkDemo` 根目录
   - Android Studio 会自动识别 `settings.gradle.kts` 与 `app/build.gradle.kts`

3. **等待 Gradle 同步**
   - 首次同步会从 `google()` 与 `mavenCentral()` 下载 AGP、Kotlin、Compose BOM、ONNX Runtime 等依赖
   - 同步过程中会触发 CMake 构建 `librmbg_engine.so`，需要本地存在 NDK 27.0.12077973
   - 若 CMake 找不到 `libonnxruntime.so`，可从 ONNX Runtime AAR 解压并把 `.so` 放到 `app/src/main/cpp/onnxruntime/lib/arm64-v8a/`（工程已自带该路径下的库文件）
   - ONNX Runtime C++ 头文件需放在 `app/src/main/cpp/onnxruntime/include/`（工程已自带）

4. **Run 'app'**
   - 连接 Android 15+ 的 `arm64-v8a` 真机
   - 点击 Run 按钮，等待安装并启动
   - 首次点击「应用」前景边框模式时，会从 assets 加载约 42MB 的 RMBG 模型，耗时约 1~3 秒

## 10. 关键决策

| 决策点 | 选择 | 原因 |
|--------|------|------|
| RMBG 推理实现 | 保持 C++ JNI 而非 Java API | 复用已验证的 C++ 推理代码；ONNX Runtime C++ API 性能更可控 |
| 依赖注入 | 去 Hilt 改手动构造 | Demo 工程类少，手动 `remember { RmbgSegmenter(context.applicationContext) }` 单例即可，减少构建配置复杂度 |
| UI 框架 | Jetpack Compose | 单 Activity + Compose，模式切换用 `FilterChip`、样式选择用 `DropdownMenu`，代码量小 |
| 选图方式 | Photo Picker (`PickVisualMedia`) | `minSdk=35` 时系统 Photo Picker 无需 `READ_MEDIA_IMAGES` 权限，清单更干净 |
| 状态栏处理 | `Modifier.statusBarsPadding()` | 让顶部内容避开状态栏区域，避免与系统 UI 重叠 |
| ABI 过滤 | 仅 `arm64-v8a` | RMBG 模型只在该 ABI 上量过精度与性能，且可减小 APK 体积 |
| 模型打包 | 放 `assets/models/` 而非下载 | 离线可用，首次推理无需联网；代价是 APK 增大约 42MB |
| ONNX Runtime 头文件 | 工程自带 `cpp/onnxruntime/include/` | Maven 依赖只提供 `.so` 与 Java API，C++ 头文件需单独下载 |
| 保存方式 | `MediaStore` 写入而非直接文件 | `minSdk=35` 分区存储下，写入应用自建的 MediaStore 记录无需任何存储权限；保存返回 Uri 可直接拉起图库「查看」 |
| DSL 配置 | `watermark.conf` 单文件多样式 | 与源工程一致，便于在 35+ 种相框间切换；横竖屏通过 `getConfByOrientation` 选择 |
| EXIF 写入 | `androidx.exifinterface` | DSL 引擎原始接口基于 `ExifInterface`，Demo 用 `ExifData` 构造示例值后写入临时 JPEG 再交给引擎读取 |

## 11. 文档导航

| 文档 | 路径 | 简要说明 |
|------|------|----------|
| DSL 实现方案 | `docs/DSL实现方案.md` | 介绍 DSL 水印引擎的配置格式、坐标表达式语法、可见性依赖、EXIF 字段提取等实现细节 |
| 虚化边框实现方案 | `docs/虚化透明边框实现方案.md` | 介绍虚化透明边框的 Box Blur 算法、圆角裁剪、半透明遮罩、上下边框比例等参数调优 |

## 12. 已知限制

- `minSdk=35`：仅可在 Android 15 及以上真机运行，低版本系统无法安装
- 单 ABI：只编译 `arm64-v8a`，x86/x86_64 模拟器无法运行 RMBG 抠图（JNI 会 `UnsatisfiedLinkError`）
- APK 体积：`rmbg14.onnx` 约 42MB 打入 assets，导致 release APK 体积明显增大
- 首次推理耗时：第一次点击「应用」前景边框时需要从 assets 加载模型并初始化 ONNX Runtime Session，约 1~3 秒（之后推理变快）
- 抠图模型精度：RMBG-1.4 对毛发、半透明等细节区域可能存在噪点，前景边框策略通过 `clipRect` 裁剪到底部白条上沿避免污染文字区
- GPS 地理编码：DSL 引擎中 `$gpsaddress`/`$gpsprovince`/`$gpscity` 等字段需要网络请求，Demo 中返回空字符串
- DSL 配置来源：35+ 种相框样式全部来自 `watermark.conf`，新增样式需手工编辑该文件
- EXIF 数据：Demo 中由 `buildSampleExif()` 构造示例值（焦距 26mm、光圈 f/1.8、ISO 100 等），实际工程需从相机采集

---

> 时间：2026-08-26　作者：chiangyang

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=ChiangyangNPU/watermarkdemo&type=Date&theme=dark" />
  <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/svg?repos=ChiangyangNPU/watermarkdemo&type=Date" />
  <img alt="Star History Chart" src="https://api.star-history.com/svg?repos=ChiangyangNPU/watermarkdemo&type=Date" />
</picture>
