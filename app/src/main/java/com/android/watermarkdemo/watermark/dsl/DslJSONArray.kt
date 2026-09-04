package com.android.watermarkdemo.watermark.dsl

import org.json.JSONArray as AndroidJSONArray

/**
 * DSL 水印系统的自定义 JSON 数组
 * 使用内部 ArrayList 存储数据。
 */
class DslJSONArray(private val data: ArrayList<Any?> = ArrayList()) {

    constructor(json: String) : this(ArrayList()) {
        try {
            val ja = AndroidJSONArray(json)
            for (i in 0 until ja.length()) {
                val o = ja.opt(i)
                if (o != null) {
                    data.add(o)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun length(): Int = data.size

    fun add(element: Any?): Boolean = data.add(element)

    operator fun get(index: Int): Any? = data[index]

    operator fun set(index: Int, element: Any?) {
        data[index] = element
    }

    fun getJSONObject(k: Int): DslJSONObject? {
        val o = data[k] ?: return null
        return if (o is DslJSONObject) o else DslJsonUtil.toDslObject(o) as? DslJSONObject
    }

    fun getJSONArray(k: Int): DslJSONArray? {
        val o = data[k] ?: return null
        return if (o is DslJSONArray) o else DslJsonUtil.toDslObject(o) as? DslJSONArray
    }

    override fun toString(): String {
        return try {
            val ja = AndroidJSONArray()
            for (item in data) {
                ja.put(item)
            }
            ja.toString()
        } catch (e: Exception) {
            super.toString()
        }
    }
}
