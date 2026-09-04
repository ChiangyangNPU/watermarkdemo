# DSL 相框水印系统实现方案

## 1. 概述

### 1.1 什么是 DSL 相框水印

DSL 相框水印系统是一套**数据驱动**的相机水印渲染框架。所谓"DSL"（Domain Specific Language），在这里特指一套以 JavaScript 对象语法编写、保存在 `assets/watermark/watermark.conf` 中的配置语言。开发者只需修改这一个配置文件，即可定义新的相框样式、调整字体颜色、改变 Logo 大小、增删显示的 EXIF 字段（焦距、光圈、快门、ISO、GPS 坐标等），无需重新编译 APK。

源码包路径为 `com.android.watermarkdemo.watermark.dsl`，共包含 9 个核心类，分布在配置解析、表达式求值、图片加载、JSON 模型、渲染引擎五大职责模块。

### 1.2 解决的问题

| 传统硬编码水印 | DSL 相框水印 |
| --- | --- |
| 样式写在 Java/Kotlin 代码里，每改一个像素都要发版 | 样式写在 `watermark.conf` 文件里，热更新/动态下发 |
| 一种相框对应一个类，复用度低 | 一个引擎 + N 套配置，配置即样式 |
| 新增 EXIF 字段要改渲染逻辑 | 配置里写 `text:'FocalLengthIn35mmFilm,...'` 即可 |
| 坐标硬算 | 表达式引擎支持 `$w+600`、`{a.y}-h-70`、`0-w/2` 等动态坐标 |
| 多机型适配困难 | 通过 `custom`/`param` 参数表 + `{key}` 占位符实现参数化 |

### 1.3 核心能力一览

- 支持 `text`、`image`、`line`、`rect`、`circle` 五种绘制元素
- 支持 EXIF 字段提取（焦距、光圈、快门、ISO、GPS、DateTime 等 40+ 字段）
- 支持横竖屏独立配置（`Horizontal`/`Vertical` 子对象）
- 支持自定义参数表（`custom` 数组 + `{key}` 占位符）
- 支持虚化边框（毛玻璃背景 + 圆角原图）
- 支持阴影、虚线、圆角、模糊等高级 Paint 效果
- 支持表达式四则运算（BigDecimal 精度）

---

## 2. 整体架构

### 2.1 模块分层

系统采用经典的"配置 → 解析 → 渲染"三层流水线：

```mermaid
graph TB
    subgraph 配置层[配置层 assets/watermark]
        CONF[watermark.conf<br/>JS 对象语法 + 注释]
        LOGOS[logos/<br/>Logo 图片资源]
    end

    subgraph 解析层[解析层 dsl 包]
        PARSER[DslConfigParser<br/>配置加载/预处理/方向选择]
        JSON[DslJSONObject / DslJSONArray<br/>DslJsonUtil / DslObjectUtil<br/>JSON 数据模型]
    end

    subgraph 渲染层[渲染层 dsl 包]
        ENGINE[DslWatermarkEngine<br/>核心渲染引擎]
        EVAL[DslExpressionEvaluator<br/>表达式求值]
        IMG[DslImageLoader<br/>图片/Logo 加载]
    end

    subgraph 数据源[数据源]
        EXIF[ExifInterface<br/>Android 系统 EXIF]
        EXIFDATA[ExifData<br/>应用层数据模型]
        PREFS[SharedPreferences<br/>用户偏好]
    end

    subgraph 调用方[调用方]
        UI[MainActivity / 相机模块]
    end

    CONF --> PARSER
    PARSER --> JSON
    JSON --> ENGINE
    LOGOS --> IMG
    IMG --> ENGINE
    EVAL --> ENGINE
    EXIFDATA --> ENGINE
    EXIF --> ENGINE
    PREFS --> ENGINE
    ENGINE --> UI
    UI --> PARSER
```

### 2.2 模块职责

| 模块 | 职责 | 主要入口 |
| --- | --- | --- |
| `DslConfigParser` | 加载 `watermark.conf`，预处理注释/尾逗号，按方向选取子配置，递归替换 `{key}` 参数 | `loadConfigsFromAssets` / `getConfByOrientation` |
| `DslJSONObject` / `DslJSONArray` | 基于 `HashMap`/`ArrayList` 的轻量 JSON 容器，提供类型安全访问与忽略大小写查询 | `getString` / `getInt` / `hasIgnoreCase` |
| `DslJsonUtil` | 将 Android `org.json` 类型转换为 DSL 自定义类型 | `toDslObject` |
| `DslObjectUtil` | 对象判空、字符串化工具 | `isEmpty` / `stringOf` |
| `DslExpressionEvaluator` | 四则运算 + 括号表达式求值，BigDecimal 精度 | `evaluate` |
| `DslImageLoader` | Logo/图片加载与缩放，支持多目录搜索 | `getMyLogo` / `getBitmap` / `scaleBitmap` |
| `DslWatermarkEngine` | 渲染流水线核心：EXIF 提取、坐标计算、Paint 构建、Canvas 绘制 | `renderWithExifData` |
| `ExifData` | 应用层 EXIF 数据传输对象 | data class |

---

## 3. 核心类设计

### 3.1 类图

```mermaid
classDiagram
    class DslWatermarkEngine {
        -Context context
        -Boolean exifUseEnglish
        -HashMap~String,IntArray~ geometryMap
        -DslJSONObject gpsLocationCache
        +List~String~ EXIF_FIELD_LIST
        +render(bitmap, conf) Bitmap
        +render(bitmap, conf, exif) Bitmap
        +renderWithExifData(bitmap, conf, exifData) Bitmap
        +renderFromPath(picPath, conf) Bitmap
        -getWaterMarkBitmap(picBit, picExi, conf) Bitmap?
        -renderBlurBorder(picBit, picExi, conf) Bitmap?
        -blurBitmap(bitmap, radius) Bitmap
        -boxBlur(pixels, w, h, radius)
        -getPoint(conf, W, H, pw, ph, w, h, xKey, yKey, paint) Point
        -replaceVars(expr, W, H, pw, ph, w, h) String
        -evaluateExpression(expr) Int
        -getPaintByConf(conf) Paint
        -initTextAndImages(list, wmConfJson, picExi, picBit) DslJSONArray
        -initVisibles(list) DslJSONArray
        -getTextByFormat(text, format, exi) String?
        -getTextArray(text, exi) Array~Any?~
        -mergeBitmap(top, bottom, isInner, paddingBottom) Bitmap
        -createExifInterfaceFromData(exifData) ExifInterface?
    }

    class DslConfigParser {
        +loadConfigsFromAssets(context) Map~String,DslJSONObject~
        +loadConfigsFromDir(context, configDir) Map~String,DslJSONObject~
        +parseConfigString(content) List~DslJSONObject~
        +getConfByOrientation(conf, isLandscape) DslJSONObject
        +initConfigCustomAndParams(mainConf, parentConf) DslJSONObject
        -preprocessConfig(content) String
        -replaceParams(obj, replacements) Any?
    }

    class DslExpressionEvaluator {
        -Pattern EXPRESSION_PATTERN
        -Map~String,Int~ OPT_PRIORITY_MAP
        +evaluate(expression) Double
        -compareAndCalc(optStack, numStack, curOpt)
        -directCalc(optStack, numStack, isBracket)
        -floatingPointCalc(opt, num1, num2) BigDecimal
        -getPriority(opt1, opt2) Int
    }

    class DslImageLoader {
        -String TAG
        +String baseConfigPath
        -List~String~ logoSearchDirs
        +addLogoSearchDir(dir)
        +getMyLogoPath(fileName) String?
        +getMyLogo(context, fileName) Bitmap?
        +getBitmap(path) Bitmap?
        +getBitmapFromAssets(context, assetPath) Bitmap?
        +scaleBitmap(bitmap, width, height) Bitmap
    }

    class DslJSONObject {
        -HashMap~String,Any?~ data
        +DslJSONObject(json: String)
        +put(key, value) DslJSONObject
        +get(key) Any?
        +keys Set~String~
        +getString(k, dv) String?
        +getInt(k, dv) Int?
        +getDouble(k, dv) Double?
        +getJSONObject(k) DslJSONObject?
        +getJSONArray(k) DslJSONArray?
        +has(key) Boolean
        +hasIgnoreCase(key) Boolean
        +addAll(addObj, overFlow) DslJSONObject
    }

    class DslJSONArray {
        -ArrayList~Any?~ data
        +DslJSONArray(json: String)
        +length() Int
        +add(element) Boolean
        +get(index) Any?
        +set(index, element)
        +getJSONObject(k) DslJSONObject?
        +getJSONArray(k) DslJSONArray?
    }

    class DslJsonUtil {
        +toDslObject(obj) Any?
        +parseArray(json) DslJSONArray?
        +parseObject(json) DslJSONObject?
    }

    class DslObjectUtil {
        +stringOf(o, def) String
        +isEmpty(o) Boolean
    }

    class ExifData {
        +Long timestamp
        +Int orientation
        +Float? focalLength
        +Float? aperture
        +Int? iso
        +Long? exposureTime
        +Int? whiteBalance
        +Int? flash
        +String make
        +String model
        +Double? gpsLatitude
        +Double? gpsLongitude
        +Double? gpsAltitude
    }

    DslWatermarkEngine ..> DslJSONObject : 依赖
    DslWatermarkEngine ..> DslJSONArray : 依赖
    DslWatermarkEngine ..> DslImageLoader : 调用
    DslWatermarkEngine ..> DslExpressionEvaluator : 调用
    DslWatermarkEngine ..> ExifData : 使用
    DslConfigParser ..> DslJSONObject : 产出
    DslConfigParser ..> DslJSONArray : 产出
    DslConfigParser ..> DslJsonUtil : 调用
    DslJSONObject ..> DslJsonUtil : 转换
    DslJSONArray ..> DslJsonUtil : 转换
    DslObjectUtil ..> DslJSONObject : 判空
    DslObjectUtil ..> DslJSONArray : 判空
    DslWatermarkEngine ..> ExifInterface : 读取 EXIF (android.media)
```

### 3.2 设计要点说明

**1) 全 `object` 单例的工具族**
`DslConfigParser`、`DslExpressionEvaluator`、`DslImageLoader`、`DslJsonUtil`、`DslObjectUtil` 均为 Kotlin `object`，无状态可全局直接调用；只有 `DslImageLoader` 持有可变 `baseConfigPath` 与 `logoSearchDirs`，需要在 App 启动时初始化。

**2) 自定义 JSON 容器而非 `org.json`**
`DslJSONObject` 用 `HashMap<String, Any?>` 存储，`DslJSONArray` 用 `ArrayList<Any?>` 存储，相比 Android `org.json` 多了三个能力：
- `hasIgnoreCase(key)`：忽略大小写查 key（水印配置大小写不敏感）
- `addAll(addObj, overFlow)`：可控制是否覆盖的批量合并
- 内部值可以是任意 `Any?`（包括 `Bitmap`），便于在 `list` 数组中临时塞入 `bitmap` 字段

**3) `ExifData` 与 `ExifInterface` 双轨**
`ExifData` 是纯数据传输对象（来自 Camera2 / 系统时间 / Build），`ExifInterface` 是 Android 标准 EXIF 接口。`DslWatermarkEngine.renderWithExifData` 通过 `createExifInterfaceFromData` 把 `ExifData` 写入临时 JPEG 文件再构造 `ExifInterface`，让渲染主流程只需面对一种 EXIF 接口。

---

## 4. watermark.conf 配置文件格式

### 4.1 文件总体结构

`watermark.conf` 是一个**顶层 JSON 数组**，每个元素描述一种相框水印样式。文件采用 JavaScript 对象语法（非严格 JSON），允许单引号字符串、无引号的 key、尾逗号与注释。预处理由 `DslConfigParser.preprocessConfig` 完成：

```kotlin
// 预处理：将 JavaScript 对象语法转换为标准 JSON
// 1. 移除注释（单行 // 和多行块注释）
// 2. 为无引号的 key 添加引号
// 3. 处理尾逗号
```

> 注释 2 的"添加引号"实际由 Android `org.json` 的宽松解析器完成，预处理只负责剥离 `//` 和 `/* */` 以及尾逗号。

### 4.2 注释语法

```javascript
[
    //nan_ren02//
    //沐忱Eric//
    //zhylovegame//
    {
        name: '橙色相框',
        //by：zhylovegame//
        width:'$w+150',
        bgpaint: {
            color:'#FFFFD401',
            //水印背景颜色//
            Dither:1,
            FilterBitmap:1
        },
        list: [
            {drawType:'text', format:'➢', /* 坐标符号 */ },
        ]
    }
]
```

支持两种注释：
- 单行：`// ... //` 或 `// ...` 至行尾
- 多行：`/* ... */`

### 4.3 单个相框配置字段

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `name` | String | 相框名称，作为 Map key 与 UI 显示 |
| `width` | String | 画布宽度表达式，如 `'$w+600'` |
| `height` | String | 画布高度表达式，负值会自动启用 `isInner` |
| `onlyWaterMark` | Int | `1` 时只返回水印 Bitmap，不合并原图 |
| `isInner` | Int | `1` 时水印叠加在原图内部（不增加高度） |
| `paddingBottom` | Int | 合并时底部留白 |
| `bgpaint` | Object | 背景画笔配置（color/Dither/FilterBitmap） |
| `list` | Array | 绘制元素数组，顺序绘制 |
| `custom` | Array | 用户可调参数表（定义 `{key}` 占位符） |
| `param` | Object | 静态参数表（同上，但用对象语法） |
| `Horizontal` | Object | 横屏专用子配置（可选） |
| `Vertical` | Object | 竖屏专用子配置（可选） |
| `blurBorder` | Int | `1` 启用毛玻璃虚化边框模式 |
| `blurRadius` / `borderAlpha` / `borderRatio` / `cornerRadius` | Int/Double | 虚化边框参数 |

### 4.4 横竖屏配置

一个相框可同时定义横竖两套布局，由 `DslConfigParser.getConfByOrientation` 选取：

```kotlin
fun getConfByOrientation(conf: DslJSONObject, isLandscape: Boolean): DslJSONObject {
    val result: DslJSONObject?
    if (isLandscape) {
        result = conf.getJSONObject("Horizontal") ?: conf.getJSONObject("horizontal")
        if (result != null) {
            result.put("name", conf.getString("name"))
            return initConfigCustomAndParams(result, conf)
        }
    } else {
        result = conf.getJSONObject("Vertical") ?: conf.getJSONObject("vertical")
        ...
    }
    return initConfigCustomAndParams(conf, conf)
}
```

选取规则：
- 横屏优先取 `Horizontal`，找不到再取 `horizontal`；竖屏同理取 `Vertical`/`vertical`
- 子配置必须带上父配置的 `name`，否则 UI 显示异常
- 任何分支最终都会走 `initConfigCustomAndParams`，保证 `custom`/`param` 参数注入到子配置
- 若没有任何方向子对象，整个 `conf` 直接作为最终配置

### 4.5 自定义参数表与占位符

`custom` 数组定义可由用户调节的参数（在 UI 上展示）：

```javascript
custom:[
    {title:'背景颜色',  key:'bgc', def:FFFFFFFF},
    {title:'阴影颜色',  key:'yyc', def:ffa0a0a0},
    {title:'阴影范围',  key:'yyz', def:'100,0,-70'},
    {title:'主字体字号', key:'zfs', def:120},
    {title:'主字体颜色', key:'zfc', def:ff000000},
    {title:'副字体颜色', key:'ffc', def:ff4c4c4c},
    {title:'LOGOS大小', key:'tbs', def:250}
]
```

`param` 对象则是静态参数。两者都通过 `initConfigCustomAndParams` 收集到一张 `replacements` 表，对整个配置树做**递归字符串替换**：

```kotlin
// 同时替换 #{key} 格式（带 # 前缀，用于颜色值）
replacements["{$key}"] = defValue
replacements["#{$key}"] = defValue
```

占位符两种形态：
- `{key}`：通用替换，如 `TextSize:'{zfs}'` → `TextSize:'120'`
- `#{key}`：颜色值替换，如 `color:'#{bgc}'` → `color:'#FFFFFFFF'`（自动补 `#` 前缀）

### 4.6 坐标表达式语法

`list` 元素的 `x`/`y`/`x2`/`y2` 字段是字符串表达式，支持如下语法（由 `getPoint` + `replaceVars` + `evaluateExpression` 协同解析）：

| 语法 | 含义 | 示例 |
| --- | --- | --- |
| `\|100` | 左/上边距对齐，距左 100px | `x:'\|300'` |
| `100\|` | 右/下边距对齐，距右 100px | `x:'270\|'` |
| `0-w/2` | 数学表达式，水平居中 | `x:'0-w/2'` |
| `$w` `$h` | 原图宽/高（变量替换） | `width:'$w+600'` |
| `W` `H` | 画布宽/高 | `x:'W/2-w-100'` |
| `w` `h` | 当前元素宽/高（文本/图片自身） | `x:'0-w/2'` |
| `{a.x}` `{a.y}` `{a.w}` `{a.h}` | 引用已绘制元素 `a` 的几何信息 | `y:'{a.y}-h-70'` |
| `h+60\|` | 表达式 + 对齐标记组合 | `y:'h+60\|'` |

### 4.7 EXIF 字段引用语法

文本元素的 EXIF 显示采用 **`text` + `format` 双字段**配合，而非 `{focalLength}mm` 这种直接占位：

```javascript
{
    id:'a',
    drawType:"text",
    x:'0-w/2',
    y:'h+135|',
    text:'FocalLengthIn35mmFilm,FNumber,ExposureTime,ISOSpeedRatings',
    format:'%smm f/%s %ss ISO %s',
    TextSize:75,
    color:'#ff4c4c4c',
    Typeface:"DEFAULT,BOLD"
}
```

`text` 是逗号分隔的 EXIF 字段名列表，`format` 是 `String.format` 格式串。`getTextArray` 按顺序从 `ExifInterface` 取值，再由 `getTextByFormat` 用 `String.format` 拼装。`format` 中的占位符与 `java.util.Formatter` 一致：
- `%s` 字符串
- `%ty` `%tm` `%td` `%tA` `%tp` 日期/时间（针对 `Date` 对象）

特殊前缀的取值变量：
- `$DateTime`：解析为 `Date` 对象（支持 `%t` 格式化）
- `$ExposureTime`：自动转分数快门（如 `1/250`）
- `$GPSAltitude` / `$gpsalt`：海拔（米）
- `$gpslong` / `$gpslat`：经纬度（度分秒字符串）
- `$gpsaddress` / `$gpsprovince` / `$gpscity` / `$gpsdistrict` / `$gpsstreet`：地理编码（**当前实现返回空，需自行接入**）
- `$picinfo`：拍摄参数汇总字符串
- `$pref_xxx`：从 `SharedPreferences` 读取
- `$os.xxx`：反射调用 `android.os.SystemProperties.get`
- 任何其它 `$Xxx`：作为通用 EXIF 字段名读取
- 不带 `$` 的 EXIF 字段名（如 `FocalLengthIn35mmFilm`）：直接读取

### 4.8 绘制元素类型

`list` 中每个对象的 `drawType` 字段决定绘制方式：

| drawType | 必填字段 | 绘制方法 |
| --- | --- | --- |
| `text` | `text`/`format` | `canvas.drawText` |
| `image` | `image`（`$` 表示原图，或文件名/路径） + 可选 `size` | `canvas.drawBitmap` |
| `line` | `x`,`y`,`x2`,`y2` | `canvas.drawLine` |
| `rect` | `x`,`y`,`x2`,`y2` | `canvas.drawRect` |
| `circle` | `x`,`y`,`radius` | `canvas.drawCircle` |

---

## 5. 渲染流程

### 5.1 端到端时序图

```mermaid
sequenceDiagram
    autonumber
    participant UI as MainActivity
    participant Parser as DslConfigParser
    participant Engine as DslWatermarkEngine
    participant Eval as DslExpressionEvaluator
    participant Img as DslImageLoader
    participant Exif as ExifInterface
    participant Canvas as Canvas/Bitmap

    UI->>Parser: loadConfigsFromAssets(context)
    Parser->>Parser: preprocessConfig<br/>(剥离注释/尾逗号)
    Parser->>Parser: parseConfigString<br/>→ List<DslJSONObject>
    Parser-->>UI: Map<name, conf>

    UI->>Parser: getConfByOrientation(conf, isLandscape)
    Parser->>Parser: 选取 Horizontal/Vertical 子对象
    Parser->>Parser: initConfigCustomAndParams<br/>(收集 custom/param, 递归替换 {key})
    Parser-->>UI: orientedConf

    UI->>Engine: renderWithExifData(bitmap, orientedConf, exifData)
    alt exifData == null
        Engine->>Engine: render(bitmap, conf, null)
    else exifData != null
        Engine->>Engine: createExifInterfaceFromData(exifData)
        Engine->>Canvas: 写入临时 JPEG(SOI/EOI)
        Engine->>Exif: setAttribute(FocalLength/FNumber/ISO/ExposureTime/GPS...)
        Engine->>Exif: saveAttributes()
        Engine-->>Engine: ExifInterface 实例
        Engine->>Engine: render(bitmap, conf, exif)
    end

    Engine->>Engine: getWaterMarkBitmap(picBit, exif, conf)
    alt conf.blurBorder == 1
        Engine->>Engine: renderBlurBorder(...)
        Engine->>Img: blurBitmap(picBit, radius)<br/>boxBlur 算法
        Engine->>Canvas: 绘制模糊背景 + 半透明遮罩
        Engine->>Canvas: 绘制圆角原图(可选)
    else 普通模式
        Engine->>Eval: evaluateExpression(width/height)
        Engine->>Canvas: createBitmap(w, h) + drawRect(bgpaint)
    end

    Engine->>Engine: initTextAndImages(list, conf, exif, picBit)
    loop 每个 list 元素
        alt drawType == text
            Engine->>Exif: getTextByFormat(text, format, exif)
            Note over Engine: 空文本 → visible=0
        else drawType == image
            Engine->>Img: getMyLogo / getBitmap / scaleBitmap
            Note over Engine: 加载失败 → visible=0
        end
    end

    Engine->>Engine: initVisibles(list)
    Note over Engine: 最多 6 轮迭代<br/>解析 visible:!id 依赖

    loop 每个 visible 元素
        Engine->>Engine: getPoint(conf, ...)<br/>replaceVars / evaluateExpression
        Engine->>Engine: getPaintByConf(conf)
        alt text
            Engine->>Canvas: drawText
        else image
            Engine->>Canvas: drawBitmap
        else line/rect/circle
            Engine->>Canvas: drawLine/drawRect/drawCircle
        end
        Engine->>Engine: geometryMap[id] = [x,y,w,h]
    end

    Engine-->>Engine: waterMark Bitmap
    alt onlyWaterMark == 1
        Engine-->>UI: waterMark
    else 需合并原图
        Engine->>Canvas: mergeBitmap(top=原图, bottom=水印, isInner, paddingBottom)
        Engine-->>UI: 合并后 Bitmap
    end
```

### 5.2 关键步骤说明

**步骤 1-4：配置加载与方向选取**
`MainActivity` 在启动时调用 `loadConfigsFromAssets` 拿到全量配置 Map，渲染前再根据当前照片方向调用 `getConfByOrientation` 取出对应子配置，并完成 `{key}` 参数注入。

**步骤 5-12：ExifData → ExifInterface 适配**
`ExifData` 来自 Camera2 回调，无法直接被 `ExifInterface` 读取。引擎创建一个仅含 SOI/EOI 两字节的最小 JPEG 临时文件，再通过 `setAttribute` 把焦距、光圈、ISO、曝光时间、GPS（含十进制转度分秒 `convertToDMS`）写入，`saveAttributes` 后即得到可被渲染主流程消费的 `ExifInterface`。临时文件在 `finally` 中删除。

**步骤 13-21：水印 Bitmap 生成**
分两条路径：
- **虚化边框路径**（`blurBorder==1`）：先 `blurBitmap`（先缩到 512px 以内再 Box Blur）→ 放大铺满 → 半透明黑色遮罩 → 圆角裁剪绘制原图 → 绘制 list 元素
- **普通路径**：按 `width`/`height` 表达式算尺寸 → `createBitmap` → `drawRect` 背景 → 绘制 list 元素

**步骤 22-29：文本与图片初始化**
`initTextAndImages` 遍历 `list`，对 `text` 元素用 `getTextByFormat` 取 EXIF 值并写入 `text` 字段，空值则置 `visible=0`；对 `image` 元素用 `DslImageLoader` 加载 Bitmap，按 `size:'WxH'` 缩放后塞回 `bitmap` 字段。

**步骤 30-33：可见性依赖解析**
`initVisibles` 支持 `visible:'!otherId'` 这种引用其它元素可见性的写法，最多迭代 6 轮以解决依赖链。

**步骤 34-43：逐元素绘制与坐标引用记录**
每个元素绘制后，若声明了 `id`，其 `[x, y, w, h]` 几何信息会写入 `geometryMap`，供后续元素通过 `{id.x}` 等占位符引用，实现相对定位。

**步骤 44-50：合并与返回**
`onlyWaterMark==1` 时直接返回水印 Bitmap；否则 `mergeBitmap` 把原图（top）与水印（bottom）垂直拼接（`isInner==1` 时水印叠加在原图底部不增高），返回最终 Bitmap。

---

## 6. 表达式求值机制

### 6.1 表达式的两层处理

表达式求值由"变量替换"与"算术运算"两阶段组成，分别由 `DslWatermarkEngine.replaceVars` 和 `DslExpressionEvaluator.evaluate` 承担。

**第一阶段：变量替换**（`replaceVars`）

```kotlin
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
        .replace("\$w", pw.toString())   // 原图宽
        .replace("\$h", ph.toString())   // 原图高
        .replace("H", H.toString())       // 画布高
        .replace("h", h.toString())       // 元素高
        .replace("W", W.toString())       // 画布宽
        .replace("w", w.toString())       // 元素宽
}
```

注意替换顺序：先替换 `{id.x}` 等带花括号的引用，再替换单字母变量，避免变量名相互污染。`$w` 必须在 `W`/`w` 之前替换，否则 `$w` 中的 `w` 会被误替换。

**第二阶段：算术运算**（`DslExpressionEvaluator.evaluate`）

替换后的纯数字 + 运算符字符串交给 `DslExpressionEvaluator` 求值。

### 6.2 算术运算算法

`DslExpressionEvaluator` 采用**双栈法**（操作符栈 + 操作数栈）实现，运算符优先级表如下：

```kotlin
private val OPT_PRIORITY_MAP = mapOf(
    "(" to 0,
    "+" to 2,
    "-" to 2,
    "*" to 3,
    "/" to 3,
    ")" to 7,
    "=" to 20
)
```

求值主流程：

```kotlin
fun evaluate(expression: String): Double {
    val expr = expression.trim()
    if (expr.isEmpty()) {
        throw IllegalArgumentException("表达式不能为空！")
    }

    // 尝试直接解析为数字
    try {
        return expr.toDouble()
    } catch (_: Exception) {
    }

    // 检查表达式是否合法
    val matcher = EXPRESSION_PATTERN.matcher(expr)
    if (!matcher.matches()) {
        throw IllegalArgumentException("表达式含有非法字符: $expr")
    }

    val optStack = Stack<String>()
    val numStack = Stack<BigDecimal>()
    val curNumBuilder = StringBuilder(16)

    var i = 0
    while (i < expr.length) {
        // ... 逐字符扫描，数字入 numStack，运算符按优先级触发计算
    }
    directCalc(optStack, numStack, false)
    return numStack.pop().toDouble()
}
```

### 6.3 BigDecimal 精度

所有运算都用 `BigDecimal`，避免 `Double` 浮点误差：

```kotlin
private fun floatingPointCalc(opt: String, num1: BigDecimal, num2: BigDecimal): BigDecimal {
    return when (opt) {
        "+" -> num1.add(num2)
        "-" -> num1.subtract(num2)
        "*" -> num1.multiply(num2)
        "/" -> num1.divide(num2, 10, 5)   // 保留 10 位小数，四舍五入
        else -> BigDecimal.ZERO
    }
}
```

除法显式指定 `scale=10` 与 `RoundingMode.HALF_EVEN`（5），避免无限循环小数抛 `ArithmeticException`。最终结果 `toDouble()` 后由 `evaluateExpression` 转为 `Int` 用于像素坐标。

### 6.4 表达式合法性校验

```kotlin
private val EXPRESSION_PATTERN = Pattern.compile("[0-9\\.+-/*()= ]+")
```

只允许数字、小数点、四则运算符、括号、等号与空格，其它字符直接抛 `IllegalArgumentException`，由上层 `evaluateExpression` 捕获后返回 `0`，避免渲染崩溃。

### 6.5 求值示例

以 `{a.y}-h-70` 为例（设 `a` 元素 `y=1350`，当前元素 `h=91`）：

1. `replaceVars` 把 `{a.y}` 替换为 `1350`，`h` 替换为 `91` → `1350-91-70`
2. `evaluate("1350-91-70")`：
   - `1350` 入 numStack
   - `-` 入 optStack
   - `91` 入 numStack
   - 遇到下一个 `-`，优先级相等（`compareAndCalc` 返回 0），先算 `1350-91=1259`，再把新 `-` 入栈
   - `70` 入 numStack
   - 末尾 `directCalc` 算 `1259-70=1189`
3. 返回 `1189.0`，转 `Int` 得 `1189`

---

## 7. 图片/Logo 加载

### 7.1 加载入口与优先级

`DslImageLoader` 是 `object` 单例，提供多级 Logo 查找：

```kotlin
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
```

查找优先级（高 → 低）：

1. 绝对路径（`/` 开头）直接命中
2. `logoSearchDirs` 列表中的目录（通过 `addLogoSearchDir` 注册，按注册顺序）
3. `baseConfigPath/logos/<fileName>`
4. 都未命中时，回退到 `assets/watermark/logos/<fileName>`

### 7.2 加载流程

```mermaid
flowchart TD
    A[getMyLogo context, fileName] --> B{getMyLogoPath 命中文件?}
    B -- 是 --> C[getBitmap path<br/>BitmapFactory.decodeFile]
    B -- 否 --> D[context.assets.open<br/>watermark/logos/fileName]
    D --> E[BitmapFactory.decodeStream]
    C --> F[copy ARGB_8888<br/>可变 Bitmap]
    E --> F
    F --> G[返回 Bitmap?]
```

所有加载结果都通过 `bitmap.copy(Bitmap.Config.ARGB_8888, true)` 转为**可变** Bitmap，否则后续 `Canvas.drawBitmap` 时无法被修改像素。

### 7.3 图片缩放

`list` 中 `image` 元素可用 `size:'WxH'` 指定目标尺寸，`-1` 表示按另一边等比缩放：

```kotlin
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
```

典型用法：
- `size:'-1x250'`：固定高度 250，宽度等比
- `size:'250x-1'`：固定宽度 250，高度等比
- `size:'100x100'`：强制拉伸到 100x100（会变形）

### 7.4 特殊 image 值 `$`

`image:'$'` 是占位符，表示直接使用原图 `picBit`，不经过 `DslImageLoader`：

```kotlin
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
```

`image` 字段还支持经 `getTextByFormat` 解析（例如 `$pref_watermark_logo_key` 从 SharedPreferences 读出实际文件名），解析后若含 `/` 视为路径，否则视为 Logo 文件名。

### 7.5 Logo 资源目录约定

默认从 `assets/watermark/logos/` 加载，例如项目内置的 `agc.png`：

```
app/src/main/assets/watermark/
├── watermark.conf
└── logos/
    └── agc.png
```

若需要从外部存储加载（如用户自定义 Logo），App 启动时调用：

```kotlin
DslImageLoader.baseConfigPath = context.getExternalFilesDir("watermark")?.absolutePath ?: ""
DslImageLoader.addLogoSearchDir("/sdcard/MyWatermarks")
```

### 7.6 缓存说明

`DslImageLoader` 当前**没有显式内存缓存**，每次 `getMyLogo` / `getBitmap` 都会重新 `decode`。同一 Logo 在一次渲染中通常只加载一次（因为 `initTextAndImages` 只遍历一遍 `list`），但跨多次渲染会重复加载。若遇性能问题，可在该对象内增加 `LruCache<String, Bitmap>`。

---

## 8. 扩展性

### 8.1 新增一个相框样式

只需在 `watermark.conf` 顶层数组末尾追加一个对象，无需改任何 Kotlin 代码。以下是一个最小可用样例：

```javascript
[
    // ... 已有相框 ...

    {
        // 自定义参数表（可选，UI 上可调节）
        custom:[
            {title:'背景颜色', key:'bgc', def:FF4285F4},
            {title:'标题字号', key:'zfs', def:100}
        ],
        name: '我的蓝色相框',                  // 必填，作为唯一标识
        width:'$w+200',                       // 画布宽 = 原图宽 + 200
        height:'$h+800',                      // 画布高 = 原图高 + 800
        onlyWaterMark:1,                      // 只返回水印，由调用方自行合并
        bgpaint: {
            color:'#{bgc}',                    // 引用 custom 参数
            Dither:1,
            FilterBitmap:1
        },
        list: [
            // 1. 原图
            {drawType:"image", x:'|100', y:'|100', image:'$'},

            // 2. 拍摄参数
            {
                id:'a',
                drawType:"text",
                x:'0-w/2',                     // 水平居中
                y:'h+120|',                    // 距底部 120px
                text:'FocalLengthIn35mmFilm,FNumber,ExposureTime,ISOSpeedRatings',
                format:'%smm f/%s %ss ISO %s',
                TextSize:66,
                color:'#FFFFFFFF',
                Typeface:"DEFAULT,BOLD"
            },

            // 3. 自定义标题（相对 a 定位）
            {
                id:'b',
                drawType:'text',
                x:'0-w/2',
                y:'{a.y}-h-60',               // 引用 a 的 y，再上移 (自身高+60)
                text:'$pref_watermark_title_key',
                color:'#FFFFFFFF',
                TextSize:'{zfs}',              // 引用 custom 参数
                Typeface:"DEFAULT,BOLD"
            },

            // 4. Logo
            {
                id:'c',
                drawType:"image",
                x:'0-w/2',
                y:'{a.y}-h-300',
                size:'-1x250',
                image:'$pref_watermark_logo_key'
            }
        ]
    }
]
```

### 8.2 新增横竖屏适配

在上述对象里加上 `Horizontal`/`Vertical` 子对象即可，父对象的 `custom`/`param` 会自动注入到子对象：

```javascript
{
    name: '我的相框',
    custom:[{title:'背景色', key:'bgc', def:FFFFFFFF}],
    Horizontal: {
        width:'$h+200',                       // 横屏用图高做宽
        height:'$w+800',
        list: [ /* 横屏布局 */ ]
    },
    Vertical: {
        width:'$w+200',
        height:'$h+800',
        list: [ /* 竖屏布局 */ ]
    }
}
```

### 8.3 新增 EXIF 字段显示

直接在 `text` 字段里加上 EXIF 字段名（逗号分隔），并在 `format` 里加上对应 `%s`：

```javascript
{
    drawType:"text",
    text:'FocalLengthIn35mmFilm,ExposureTime,ISOSpeedRatings,GPSLatitude,GPSLongitude',
    format:'%smm %ss ISO%s @ %s,%s',
    ...
}
```

支持的字段见 `DslWatermarkEngine.EXIF_FIELD_LIST`（40+ 标准 EXIF 字段）以及所有 `$` 前缀的特殊变量。无需改引擎代码。

### 8.4 新增绘制元素类型

若五种 `drawType` 不够用，需要在 `DslWatermarkEngine.getWaterMarkBitmap` 与 `renderBlurBorder` 的 `when (drawType)` 分支里同步新增 case。这是少数需要改 Kotlin 代码的扩展场景。

### 8.5 新增 Paint 效果

`getPaintByConf` 已支持 `color`/`TextSize`/`Typeface`/`StrokeWidth`/`style`/`ShadowLayer`/`MaskFilter`/`PathEffect` 等。新增效果只需在该方法内追加一个 `conf.getString("新字段")?.let { ... }` 分支，配置侧即可使用。

### 8.6 从外部存储加载配置

`DslConfigParser.loadConfigsFromDir(context, configDir)` 支持从任意目录加载：
- 主配置文件 `watermark.conf`
- 同目录下其它 `.conf` 文件（按文件名排序，可拆分多个文件管理）

可用于实现"下载水印包 → 热加载"的动态下发能力。

---

## 9. 性能与限制

### 9.1 API 兼容性

| 特性 | 最低 API | 说明 |
| --- | --- | --- |
| `ExifInterface(String path)` | 24+ | 低于 24 需用 `android.support:exifinterface` 兼容包 |
| `Bitmap.Config.ARGB_8888` | 1+ | 全版本可用 |
| `BlurMaskFilter` / `CornerPathEffect` / `DashPathEffect` | 1+ | 全版本可用 |
| `Path.addRoundRect` | 21+ | 虚化边框圆角需 Lollipop |
| `android.os.SystemProperties` 反射 | 全版本 | 非公开 API，部分 ROM 可能受限 |
| `Typeface.createFromFile` | 1+ | 全版本可用 |

### 9.2 性能特征

**内存优化点：**

- **Box Blur 缩放策略**：模糊前先缩到最大边长 512px，再 Box Blur，再放大。对 4000x3000 的原图，模糊阶段只处理约 512x384 像素，内存占用从 ~48MB 降到 ~0.75MB。

```kotlin
// 缩小图片以减少内存使用（最大边长不超过 512）
val maxSize = 512
val scale = Math.min(maxSize.toFloat() / bitmap.width, maxSize.toFloat() / bitmap.height)
```

- **Box Blur 原地算法**：水平/垂直两遍各用一个 `IntArray(w*h)`，无额外递归分配。
- **Bitmap 可变拷贝**：加载后立即 `copy(ARGB_8888, true)`，避免 `Immutable Bitmap` 异常。
- **临时 ExifInterface 文件**：仅在 `cacheDir` 下创建，`finally` 块立即删除。

**性能数据（基于源码逻辑估算，未实测）：**

| 场景 | 耗时量级 | 主要开销 |
| --- | --- | --- |
| 解析 `watermark.conf`（含预处理） | 1-5ms | 字符串扫描 + JSON 解析 |
| `initConfigCustomAndParams` 递归替换 | <1ms | 配置树深度通常 < 5 |
| 单次 `DslExpressionEvaluator.evaluate` | <0.1ms | BigDecimal 运算 |
| Logo 加载（assets 50KB PNG） | 5-15ms | `BitmapFactory.decodeStream` |
| Box Blur（512x384） | 5-10ms | 两遍像素遍历 |
| 4000x3000 原图虚化边框渲染 | 50-150ms | 模糊 + 放大 + 绘制 |
| 普通相框渲染（无模糊） | 20-60ms | Canvas 绘制 |

### 9.3 已知限制

**1) GPS 地理编码未实现**
`DslWatermarkEngine.getGpsField` 始终返回空字符串：

```kotlin
private fun getGpsField(exi: ExifInterface?, field: String): String {
    if (exi == null) return ""
    // 地理编码需要网络请求，这里返回空字符串
    // 实际使用时可以通过回调或异步方式获取
    return ""
}
```

`$gpsaddress` / `$gpsprovince` / `$gpscity` / `$gpsdistrict` / `$gpsstreet` 均无效，需自行接入逆地理编码服务。

**2) 表达式仅支持四则运算**
`DslExpressionEvaluator` 不支持函数（`sin`/`cos`/`min`/`max`）、不支持位运算、不支持比较运算。需要这些能力时只能预处理阶段算好。

**3) 字体加载仅支持 `.ttf`**
`getPaintByConf` 中字体文件后缀硬编码 `.ttf`：

```kotlin
fontName.lowercase().endsWith(".ttf") -> {
    val fontFile = File(DslImageLoader.baseConfigPath, fontName)
    ...
}
```

`.otf` / `.ttc` 需改代码支持。`Typeface` 字段格式为 `"<字体名>,<样式>"`，内置字体名仅识别 `DEFAULT`/`MONOSPACE`/`SANS_SERIF`/`SERIF`。

**4) 无 Bitmap 内存缓存**
`DslImageLoader` 每次都重新 `decode`，连续渲染多张照片时会有重复 I/O 开销。

**5) `visible` 依赖最多 6 轮**
`initVisibles` 的依赖解析硬编码 6 轮上限：

```kotlin
// 最多处理 6 轮（处理依赖关系）
for (round in 0 until 6) {
    if (pendingIndices.isEmpty()) break
    ...
}
```

超过 6 层嵌套依赖的元素会被强制置 `visible=0`。

**6) 临时 ExifInterface 文件 I/O**
每次 `renderWithExifData` 都会创建临时 JPEG 文件并写盘，频繁调用会有磁盘 I/O 开销。可考虑用 `ExifInterface(InputStream)` 重构（API 24+）。

**7) 模糊边框的 `cornerRadius` 使用 `clipPath`**
`Path.addRoundRect` + `Canvas.clipPath` 在某些 GPU 上可能走软件层，关闭硬件加速可避免渲染异常。

**8) 中英文格式转换硬编码**
`convertChineseFormatToEnglish` 中的格式串是写死的字符串匹配，仅支持少数几种格式组合。自定义格式若不匹配，英文模式下会原样输出中文。

**9) 配置文件大小写敏感性**
`DslJSONObject.hasIgnoreCase` 与 `getString` 的大小写 fallback 逻辑分散在各调用点，配置文件混用大小写时行为可能不一致，建议同一配置内统一大小写风格。

---

> 时间：2026-08-26　作者：chiangyang
