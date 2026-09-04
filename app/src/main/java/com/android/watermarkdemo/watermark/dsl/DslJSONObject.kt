package com.android.watermarkdemo.watermark.dsl

import org.json.JSONObject as AndroidJSONObject

/**
 * DSL 水印系统的自定义 JSON 对象
 * 使用内部 HashMap 存储数据，
 * 提供便捷的类型安全访问方法。
 */
class DslJSONObject(private val data: HashMap<String, Any?> = HashMap()) {

    constructor(json: String) : this(HashMap()) {
        try {
            val jo = AndroidJSONObject(json)
            val keys = jo.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val o = jo.opt(k)
                if (o != null) {
                    data[k] = DslJsonUtil.toDslObject(o)
                }
            }
        } catch (ex: Exception) {
            ex.printStackTrace()
        }
    }

    fun put(key: String, value: Any?): DslJSONObject {
        data[key] = value
        return this
    }

    fun get(key: String): Any? = data[key]

    val keys: Set<String> get() = data.keys

    fun isEmpty(): Boolean = data.isEmpty()

    fun isNotEmpty(): Boolean = data.isNotEmpty()

    fun addAll(addObj: DslJSONObject?): DslJSONObject {
        return addAll(addObj, true)
    }

    fun addAll(addObj: DslJSONObject?, overFlow: Boolean): DslJSONObject {
        if (addObj == null || addObj.isEmpty()) return this
        for (k in addObj.keys) {
            if (overFlow || !hasIgnoreCase(k)) {
                put(k, addObj.get(k))
            }
        }
        return this
    }

    fun isNull(key: String): Boolean {
        return !data.containsKey(key) || data[key] == null
    }

    fun getString(k: String, dv: String? = null): String? {
        val o = data[k] ?: return dv
        return o.toString()
    }

    fun getDouble(k: String, dv: Double? = null): Double? {
        val o = data[k] ?: return dv
        return (o as? Double) ?: o.toString().toDoubleOrNull()
    }

    fun getInt(k: String, dv: Int? = null): Int? {
        val o = data[k] ?: return dv
        return (o as? Int) ?: o.toString().toIntOrNull()
    }

    fun getJSONObject(k: String): DslJSONObject? {
        val o = data[k] ?: return null
        return if (o is DslJSONObject) o else DslJsonUtil.toDslObject(o) as? DslJSONObject
    }

    fun getJSONArray(k: String): DslJSONArray? {
        val o = data[k] ?: return null
        return if (o is DslJSONArray) o else DslJsonUtil.toDslObject(o) as? DslJSONArray
    }

    fun has(key: String): Boolean {
        return data.containsKey(key)
    }

    fun hasIgnoreCase(key: String): Boolean {
        if (data.containsKey(key)) return true
        for (k in data.keys) {
            if (k.equals(key, ignoreCase = true)) return true
        }
        return false
    }

    override fun toString(): String {
        return try {
            val jo = AndroidJSONObject()
            for ((k, v) in data) {
                jo.put(k, v)
            }
            jo.toString()
        } catch (e: Exception) {
            super.toString()
        }
    }
}
