package com.android.watermarkdemo.watermark.dsl

/**
 * DSL 水印系统的对象工具类
 *
 */
object DslObjectUtil {

    fun stringOf(o: Any?, def: String = ""): String {
        return o?.toString()?.trim() ?: def
    }

    fun isEmpty(o: Any?): Boolean {
        if (o == null) return true
        return when (o) {
            is Map<*, *> -> o.isEmpty()
            is List<*> -> o.isEmpty()
            is DslJSONObject -> o.isEmpty()
            is DslJSONArray -> o.length() == 0
            else -> stringOf(o).isEmpty()
        }
    }
}
