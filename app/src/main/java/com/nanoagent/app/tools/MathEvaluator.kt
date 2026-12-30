package com.nanoagent.app.tools

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Pure Kotlin recursive-descent math expression evaluator for local on-device calculations.
 * Supports +, -, *, /, %, ^, parentheses, pi, e, and sqrt/sin/cos/tan/abs/ln/log functions.
 */
object MathEvaluator {

    fun evaluate(expression: String): Double {
        val cleaned = expression.trim()
        require(cleaned.isNotEmpty()) { "Expression is empty" }
        val parser = Parser(cleaned)
        val result = parser.parseExpression()
        parser.skipWhitespace()
        require(parser.isAtEnd()) { "Unexpected token at position ${parser.pos}" }
        require(!result.isNaN() && !result.isInfinite()) { "Result is undefined or infinite" }
        return result
    }

    private class Parser(private val input: String) {
        var pos = 0

        fun isAtEnd(): Boolean = pos >= input.length

        fun skipWhitespace() {
            while (pos < input.length && input[pos].isWhitespace()) pos++
        }

        private fun consume(char: Char): Boolean {
            skipWhitespace()
            if (pos < input.length && input[pos] == char) {
                pos++
                return true
            }
            return false
        }

        fun parseExpression(): Double {
            var x = parseTerm()
            while (true) {
                x = when {
                    consume('+') -> x + parseTerm()
                    consume('-') -> x - parseTerm()
                    else -> return x
                }
            }
        }

        private fun parseTerm(): Double {
            var x = parsePower()
            while (true) {
                x = when {
                    consume('*') -> x * parsePower()
                    consume('/') -> {
                        val denom = parsePower()
                        require(denom != 0.0) { "Division by zero" }
                        x / denom
                    }
                    consume('%') -> {
                        val denom = parsePower()
                        require(denom != 0.0) { "Modulo by zero" }
                        x % denom
                    }
                    else -> return x
                }
            }
        }

        private fun parsePower(): Double {
            val base = parseUnary()
            return if (consume('^')) {
                base.pow(parsePower())
            } else {
                base
            }
        }

        private fun parseUnary(): Double {
            return when {
                consume('+') -> parseUnary()
                consume('-') -> -parseUnary()
                else -> parsePrimary()
            }
        }

        private fun parsePrimary(): Double {
            skipWhitespace()
            if (consume('(')) {
                val x = parseExpression()
                require(consume(')')) { "Missing closing parenthesis" }
                return x
            }

            val start = pos
            if (pos < input.length && (input[pos].isDigit() || input[pos] == '.')) {
                while (pos < input.length && (input[pos].isDigit() || input[pos] == '.')) pos++
                return input.substring(start, pos).toDoubleOrNull()
                    ?: throw IllegalArgumentException("Invalid number")
            }

            if (pos < input.length && input[pos].isLetter()) {
                while (pos < input.length && input[pos].isLetterOrDigit()) pos++
                val ident = input.substring(start, pos).lowercase()
                return when (ident) {
                    "pi" -> Math.PI
                    "e" -> Math.E
                    "sqrt" -> sqrt(parseFuncArg())
                    "abs" -> abs(parseFuncArg())
                    "sin" -> sin(Math.toRadians(parseFuncArg()))
                    "cos" -> cos(Math.toRadians(parseFuncArg()))
                    "tan" -> tan(Math.toRadians(parseFuncArg()))
                    "ln" -> ln(parseFuncArg())
                    "log" -> log10(parseFuncArg())
                    else -> throw IllegalArgumentException("Unknown identifier: $ident")
                }
            }

            throw IllegalArgumentException("Unexpected character at position $pos")
        }

        private fun parseFuncArg(): Double {
            require(consume('(')) { "Expected '(' after function name" }
            val arg = parseExpression()
            require(consume(')')) { "Expected ')' after function argument" }
            return arg
        }
    }
}
