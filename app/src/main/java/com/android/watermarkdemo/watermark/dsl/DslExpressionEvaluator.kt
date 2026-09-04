package com.android.watermarkdemo.watermark.dsl

import java.math.BigDecimal
import java.util.Stack
import java.util.regex.Pattern

/**
 * DSL 水印系统的表达式计算器
 *
 * 用于计算坐标表达式，如 `$w+200`, `{a.y}-h-102` 等。
 */
object DslExpressionEvaluator {

    private val EXPRESSION_PATTERN = Pattern.compile("[0-9\\.+-/*()= ]+")

    private val OPT_PRIORITY_MAP = mapOf(
        "(" to 0,
        "+" to 2,
        "-" to 2,
        "*" to 3,
        "/" to 3,
        ")" to 7,
        "=" to 20
    )

    /**
     * 执行表达式计算
     *
     * @param expression 表达式字符串
     * @return 计算结果
     */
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
            val c = expr[i]
            if (c == ' ') {
                i++
                continue
            }

            if ((c in '0'..'9') || c == '.' || (curNumBuilder.isEmpty() && c == '-')) {
                curNumBuilder.append(c)
            } else {
                if (curNumBuilder.isNotEmpty()) {
                    numStack.push(BigDecimal(curNumBuilder.toString()))
                    curNumBuilder.clear()
                }
                val curOpt = c.toString()
                if (optStack.empty()) {
                    optStack.push(curOpt)
                } else if (curOpt == "(") {
                    optStack.push(curOpt)
                } else if (curOpt == ")") {
                    directCalc(optStack, numStack, true)
                } else {
                    if (curOpt == "=") {
                        directCalc(optStack, numStack, false)
                        return numStack.pop().toDouble()
                    }
                    compareAndCalc(optStack, numStack, curOpt)
                }
            }
            i++
        }

        if (curNumBuilder.isNotEmpty()) {
            numStack.push(BigDecimal(curNumBuilder.toString()))
        }
        directCalc(optStack, numStack, false)
        return numStack.pop().toDouble()
    }

    private fun compareAndCalc(optStack: Stack<String>, numStack: Stack<BigDecimal>, curOpt: String) {
        val peekOpt = optStack.peek()
        val priority = getPriority(peekOpt, curOpt)
        if (priority == -1 || priority == 0) {
            val opt = optStack.pop()
            val num2 = numStack.pop()
            val num1 = numStack.pop()
            numStack.push(floatingPointCalc(opt, num1, num2))
            if (optStack.empty()) {
                optStack.push(curOpt)
            } else {
                compareAndCalc(optStack, numStack, curOpt)
            }
        } else {
            optStack.push(curOpt)
        }
    }

    private fun directCalc(optStack: Stack<String>, numStack: Stack<BigDecimal>, isBracket: Boolean) {
        val opt = optStack.pop()
        val num2 = numStack.pop()
        val num1 = numStack.pop()
        numStack.push(floatingPointCalc(opt, num1, num2))
        if (isBracket) {
            if (optStack.peek() == "(") {
                optStack.pop()
                return
            } else {
                directCalc(optStack, numStack, isBracket)
                return
            }
        }
        if (!optStack.empty()) {
            directCalc(optStack, numStack, isBracket)
        }
    }

    private fun floatingPointCalc(opt: String, num1: BigDecimal, num2: BigDecimal): BigDecimal {
        return when (opt) {
            "+" -> num1.add(num2)
            "-" -> num1.subtract(num2)
            "*" -> num1.multiply(num2)
            "/" -> num1.divide(num2, 10, 5)
            else -> BigDecimal.ZERO
        }
    }

    private fun getPriority(opt1: String, opt2: String): Int {
        val p1 = OPT_PRIORITY_MAP[opt1] ?: 0
        val p2 = OPT_PRIORITY_MAP[opt2] ?: 0
        return p2 - p1
    }
}
