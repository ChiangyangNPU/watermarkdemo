package com.android.watermarkdemo.watermark.dsl

import android.content.Context
import android.util.Log
import org.json.JSONArray as AndroidJSONArray
import org.json.JSONObject as AndroidJSONObject
import java.io.File

/**
 * DSL 水印配置解析器
 *
 * 移植自 WaterMarkUtil 的配置加载部分，
 * 负责解析 watermark.conf 文件并转换为 DslJSONObject。
 */
object DslConfigParser {

    private const val TAG = "DslConfigParser"

    /**
     * 从 assets 加载所有水印配置
     *
     * @param context 上下文
     * @return 水印配置列表（name -> DslJSONObject）
     */
    fun loadConfigsFromAssets(context: Context): Map<String, DslJSONObject> {
        val configMap = linkedMapOf<String, DslJSONObject>()
        try {
            val configStr = context.assets.open("watermark/watermark.conf")
                .bufferedReader().use { it.readText() }
            Log.d(TAG, "Loaded watermark.conf, length: ${configStr.length}")
            val configs = parseConfigString(configStr)
            Log.d(TAG, "Parsed ${configs.size} DSL configs")
            for (config in configs) {
                val name = config.getString("name")
                if (name != null) {
                    configMap[name] = config
//                    Log.d(TAG, "Added DSL config: $name")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load watermark.conf from assets", e)
        }
        return configMap
    }

    /**
     * 从文件路径加载所有水印配置
     *
     * @param context 上下文
     * @param configDir 配置文件目录
     * @return 水印配置列表（name -> DslJSONObject）
     */
    fun loadConfigsFromDir(context: Context, configDir: String): Map<String, DslJSONObject> {
        val configMap = linkedMapOf<String, DslJSONObject>()

        // 加载主配置文件
        val mainConfFile = File(configDir, "watermark.conf")
        if (mainConfFile.exists()) {
            val configs = parseConfigFile(mainConfFile)
            for (config in configs) {
                val name = config.getString("name") ?: continue
                configMap[name] = config
            }
        }

        // 加载目录下的其他 .conf 文件
        val dir = File(configDir)
        if (dir.exists() && dir.isDirectory) {
            dir.listFiles()?.filter {
                it.isFile && it.name.lowercase().endsWith(".conf") && it.name != "watermark.conf"
            }?.sortedBy { it.name }?.forEach { file ->
                val configs = parseConfigFile(file)
                for (config in configs) {
                    val name = config.getString("name") ?: continue
                    configMap[name] = config
                }
            }
        }

        return configMap
    }

    /**
     * 解析配置文件
     */
    private fun parseConfigFile(file: File): List<DslJSONObject> {
        return try {
            val content = file.readText()
            parseConfigString(content)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse config file: ${file.name}", e)
            emptyList()
        }
    }

    /**
     * 解析配置字符串
     *
     * watermark.conf 使用 JavaScript 对象语法（非标准 JSON），需要预处理：
     * 1. 移除注释（单行 // 和多行块注释）
     * 2. 为无引号的 key 添加引号
     * 3. 处理尾逗号
     */
    fun parseConfigString(content: String): List<DslJSONObject> {
        val result = mutableListOf<DslJSONObject>()
        try {
            // 预处理：将 JavaScript 对象语法转换为标准 JSON
            val jsonStr = preprocessConfig(content)
//            Log.d(TAG, "Preprocessed JSON length: ${jsonStr.length}")
//            Log.d(TAG, "Preprocessed JSON (first 1000 chars): ${jsonStr.take(1000)}")

            // 解析为标准 JSON 数组
            val ja = AndroidJSONArray(jsonStr)
//            Log.d(TAG, "JSONArray length: ${ja.length()}")

            for (i in 0 until ja.length()) {
                try {
                    val jo = ja.optJSONObject(i)
                    if (jo == null) {
                        Log.w(TAG, "Item $i is null or not a JSONObject")
                        continue
                    }
                    val dslObj = DslJsonUtil.toDslObject(jo) as? DslJSONObject
                    if (dslObj == null) {
                        Log.w(TAG, "Failed to convert item $i to DslJSONObject")
                        continue
                    }

                    // 确保有 name 字段
                    if (dslObj.getString("name").isNullOrBlank()) {
                        dslObj.put("name", "watermark-$i")
                    }
                    result.add(dslObj)
//                    Log.d(TAG, "Parsed config $i: ${dslObj.getString("name")}")
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to parse item $i", e)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse config string", e)
        }
        Log.d(TAG, "Total parsed configs: ${result.size}")
        return result
    }

    /**
     * 预处理配置字符串，移除注释
     *
     * Android 的 org.json 可以处理 JavaScript 对象语法（单引号、无引号的 key 等），
     * 所以只需要移除注释即可。
     */
    private fun preprocessConfig(content: String): String {
        val sb = StringBuilder()
        var i = 0

        while (i < content.length) {
            val c = content[i]

            // 处理注释
            if (c == '/' && i + 1 < content.length) {
                if (content[i + 1] == '/') {
                    // 单行注释，跳到行尾
                    val newLine = content.indexOf('\n', i)
                    if (newLine == -1) break
                    i = newLine + 1
                    continue
                }
                if (content[i + 1] == '*') {
                    // 多行注释，跳到 */
                    val end = content.indexOf("*/", i + 2)
                    if (end == -1) break
                    i = end + 2
                    continue
                }
            }

            // 处理尾逗号（在 } 或 ] 之前的逗号）
            if (c == ',') {
                var j = i + 1
                while (j < content.length && (content[j] == ' ' || content[j] == '\n' || content[j] == '\r' || content[j] == '\t')) j++
                if (j < content.length && (content[j] == '}' || content[j] == ']')) {
                    // 尾逗号，跳过
                    i++
                    continue
                }
            }

            sb.append(c)
            i++
        }

        return sb.toString()
    }

    /**
     * 根据图片方向获取对应的水印配置
     *
     * @param conf 完整的水印配置
     * @param isLandscape 是否横屏
     * @return 对应方向的配置
     */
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
            if (result != null) {
                result.put("name", conf.getString("name"))
                return initConfigCustomAndParams(result, conf)
            }
        }
        return initConfigCustomAndParams(conf, conf)
    }

    /**
     * 初始化自定义参数
     *
     * 移植自 WaterMarkUtil.initConfigCustomAndParams
     */
    fun initConfigCustomAndParams(mainConf: DslJSONObject, parentConf: DslJSONObject): DslJSONObject {
        if (mainConf.isEmpty()) return mainConf

        // 收集需要替换的参数
        val replacements = mutableMapOf<String, String>()

        // 处理 custom 数组中的参数
        val customArr = parentConf.getJSONArray("custom")
        if (customArr != null) {
            for (i in 0 until customArr.length()) {
                val customObj = customArr.getJSONObject(i) ?: continue
                val key = customObj.getString("key")
                if (!key.isNullOrBlank()) {
                    val defValue = customObj.getString("def") ?: ""
                    replacements["{$key}"] = defValue
                    // 同时替换 #{key} 格式（带 # 前缀，用于颜色值）
                    replacements["#{$key}"] = defValue
                }
            }
        }

        // 处理 param 对象中的参数
        var paramObj = parentConf.getJSONObject("param")
        val mainParamObj = mainConf.getJSONObject("param")
        if (mainParamObj != null) {
            if (paramObj == null) {
                paramObj = mainParamObj
            } else {
                paramObj.addAll(mainParamObj)
            }
        }
        if (paramObj != null) {
            for (key in paramObj.keys) {
                val value = paramObj.getString(key) ?: continue
                replacements["{$key}"] = value
                replacements["#{$key}"] = value
            }
        }

        // 如果没有需要替换的参数，直接返回
        if (replacements.isEmpty()) return mainConf

        // 递归替换所有字符串值
        return replaceParams(mainConf, replacements) as? DslJSONObject ?: mainConf
    }

    /**
     * 递归替换 DslJSONObject/DslJSONArray 中的参数
     */
    private fun replaceParams(obj: Any?, replacements: Map<String, String>): Any? {
        when (obj) {
            is DslJSONObject -> {
                val result = DslJSONObject()
                for (key in obj.keys) {
                    val value = obj.get(key)
                    result.put(key, replaceParams(value, replacements))
                }
                return result
            }
            is DslJSONArray -> {
                val result = DslJSONArray()
                for (i in 0 until obj.length()) {
                    val item = obj[i]
                    result.add(replaceParams(item, replacements))
                }
                return result
            }
            is String -> {
                var result: String = obj
                for ((pattern, replacement) in replacements) {
                    result = result.replace(pattern, replacement)
                }
                return result
            }
            else -> return obj
        }
    }
}
