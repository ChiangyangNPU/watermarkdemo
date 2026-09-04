package com.android.watermarkdemo.watermark.dsl

import org.json.JSONArray as AndroidJSONArray
import org.json.JSONObject as AndroidJSONObject

/**
 * DSL 水印系统的 JSON 转换工具
 * 负责将 Android 标准 JSON 类型
 * 转换为 DSL 自定义类型。
 */
object DslJsonUtil {

    /**
     * 将任意对象转换为 DSL JSON 对象
     */
    fun toDslObject(obj: Any?): Any? {
        if (obj == null) return null
        if (obj is DslJSONObject || obj is DslJSONArray) return obj

        if (obj is AndroidJSONObject) {
            val result = DslJSONObject()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                result.put(key, toDslObject(obj.opt(key)))
            }
            return result
        }

        if (obj is AndroidJSONArray) {
            val result = DslJSONArray()
            for (i in 0 until obj.length()) {
                val o = obj.opt(i)
                if (o != null) {
                    result.add(toDslObject(o))
                }
            }
            return result
        }

        // 基本类型直接返回
        if (obj is String || obj is Number || obj is Boolean) {
            return obj
        }

        // Map 类型
        if (obj is Map<*, *>) {
            val result = DslJSONObject()
            for ((key, value) in obj) {
                result.put(key.toString(), toDslObject(value))
            }
            return result
        }

        // List 类型
        if (obj is List<*>) {
            val result = DslJSONArray()
            for (item in obj) {
                result.add(toDslObject(item))
            }
            return result
        }

        return obj
    }

    /**
     * 将标准 JSON 字符串解析为 DslJSONArray
     */
    fun parseArray(json: String): DslJSONArray? {
        return try {
            val ja = AndroidJSONArray(json)
            toDslObject(ja) as? DslJSONArray
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 将标准 JSON 字符串解析为 DslJSONObject
     */
    fun parseObject(json: String): DslJSONObject? {
        return try {
            val jo = AndroidJSONObject(json)
            toDslObject(jo) as? DslJSONObject
        } catch (e: Exception) {
            null
        }
    }
}
