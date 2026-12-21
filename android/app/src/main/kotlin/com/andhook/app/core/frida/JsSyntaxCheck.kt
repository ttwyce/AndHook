package com.andhook.app.core.frida

/**
 * Fast, dependency-free JavaScript pre-flight check for Frida scripts.
 *
 * It catches the most common authoring mistakes before saving/hot-reloading:
 * unbalanced `{}`/`()`/`[]`, unterminated strings, template literals, block
 * comments and regular expressions, plus a missing final expression terminator
 * is left to Frida during a test run. The scanner understands strings, comments,
 * template literals (`${...}`) and regex literals so braces inside them do not
 * produce false positives.
 */
object JsSyntaxCheck {
    data class Result(val ok: Boolean, val error: String = "", val line: Int = 0, val column: Int = 0)

    private data class Open(val ch: Char, val line: Int, val col: Int)
    private val OPEN_TO_CLOSE = mapOf('{' to '}', '(' to ')', '[' to ']')
    private val CLOSE_TO_OPEN = mapOf('}' to '{', ')' to '(', ']' to '[')
    private val REGEX_PREFIX_WORDS = setOf(
        "return", "typeof", "instanceof", "in", "of", "new", "delete", "void",
        "case", "do", "else", "yield", "await", "throw",
    )

    fun check(source: String): Result {
        if (source.isBlank()) return Result(false, "脚本内容为空", 1, 1)
        val text = source.replace("\r\n", "\n").replace('\r', '\n')
        val stack = ArrayDeque<Open>()
        var i = 0
        var line = 1
        var col = 1
        var regexAllowed = true

        fun loc() = line to col
        fun err(msg: String, l: Int = line, c: Int = col): Result = Result(false, msg, l, c)
        fun advanceNewline() {
            i++
            line++
            col = 1
        }
        fun advance() {
            i++
            col++
        }

        while (i < text.length) {
            val top = stack.lastOrNull()
            if (top != null && top.ch == '`') {
                // Template literal text mode.
                val c = text[i]
                when {
                    c == '\\' -> {
                        if (i + 1 >= text.length) return err("模板字符串未闭合", top.line, top.col)
                        if (text[i + 1] == '\n') {
                            i += 2
                            line++
                            col = 1
                        } else {
                            i += 2
                            col += 2
                        }
                    }
                    c == '\n' -> advanceNewline()
                    c == '`' -> {
                        advance()
                        stack.removeLast()
                        regexAllowed = false
                    }
                    c == '$' && i + 1 < text.length && text[i + 1] == '{' -> {
                        val l = line
                        val cc = col
                        advance(); advance()
                        stack.addLast(Open('{', l, cc))
                        regexAllowed = true
                    }
                    else -> advance()
                }
                continue
            }

            val c = text[i]
            // Whitespace / newlines
            if (c == '\n') { advanceNewline(); continue }
            if (c == ' ' || c == '\t' || c == '\uFEFF') { advance(); continue }

            // Comments
            if (c == '/' && i + 1 < text.length && text[i + 1] == '/') {
                while (i < text.length && text[i] != '\n') advance()
                continue
            }
            if (c == '/' && i + 1 < text.length && text[i + 1] == '*') {
                val sl = line
                val sc = col
                advance(); advance()
                var closed = false
                while (i < text.length) {
                    if (text[i] == '*' && i + 1 < text.length && text[i + 1] == '/') {
                        advance(); advance()
                        closed = true
                        break
                    }
                    if (text[i] == '\n') advanceNewline() else advance()
                }
                if (!closed) return err("块注释未闭合", sl, sc)
                continue
            }

            // Quoted strings
            if (c == '\'' || c == '"') {
                val quote = c
                val sl = line
                val sc = col
                advance()
                var closed = false
                while (i < text.length) {
                    val ch = text[i]
                    if (ch == '\\') {
                        if (i + 1 >= text.length) return err("字符串未闭合", sl, sc)
                        if (text[i + 1] == '\n') {
                            i += 2; line++; col = 1
                        } else {
                            i += 2; col += 2
                        }
                        continue
                    }
                    if (ch == '\n') return err("字符串未闭合", sl, sc)
                    if (ch == quote) {
                        advance()
                        closed = true
                        break
                    }
                    advance()
                }
                if (!closed) return err("字符串未闭合", sl, sc)
                regexAllowed = false
                continue
            }

            // Template literal start
            if (c == '`') {
                stack.addLast(Open('`', line, col))
                advance()
                continue
            }

            // Regex literal vs division
            if (c == '/') {
                if (regexAllowed) {
                    val sl = line
                    val sc = col
                    advance()
                    var inClass = false
                    var closed = false
                    while (i < text.length) {
                        val ch = text[i]
                        if (ch == '\n') return err("正则表达式未闭合", sl, sc)
                        if (ch == '\\') {
                            if (i + 1 >= text.length || text[i + 1] == '\n') return err("正则表达式未闭合", sl, sc)
                            i += 2; col += 2
                            continue
                        }
                        if (ch == '[') inClass = true
                        else if (ch == ']') inClass = false
                        else if (ch == '/' && !inClass) {
                            advance()
                            while (i < text.length && Character.isLetter(text[i])) advance()
                            closed = true
                            break
                        }
                        advance()
                    }
                    if (!closed) return err("正则表达式未闭合", sl, sc)
                    regexAllowed = false
                    continue
                }
                advance()
                if (i < text.length && text[i] == '=') advance()
                regexAllowed = true
                continue
            }

            // Brackets
            if (c in OPEN_TO_CLOSE) {
                stack.addLast(Open(c, line, col))
                advance()
                regexAllowed = true
                if (c == '{') {
                    // `{` may be a block or object literal; regex is still allowed after it.
                    regexAllowed = true
                }
                continue
            }
            if (c in CLOSE_TO_OPEN) {
                val want = CLOSE_TO_OPEN.getValue(c)
                if (stack.isEmpty() || stack.last().ch != want) {
                    return err("意外的 '$c'，没有匹配的 '$want'")
                }
                advance()
                stack.removeLast()
                regexAllowed = false
                continue
            }

            // Identifiers / keywords
            if (Character.isJavaIdentifierStart(c) || c == '$') {
                val start = i
                while (i < text.length && (Character.isJavaIdentifierPart(text[i]) || text[i] == '$')) advance()
                val word = text.substring(start, i)
                regexAllowed = word in REGEX_PREFIX_WORDS
                continue
            }

            // Numbers
            if (c.isDigit()) {
                while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '.' || text[i] == '_')) {
                    // exponent sign: 1e-3
                    if ((text[i] == 'e' || text[i] == 'E') && i + 1 < text.length && (text[i + 1] == '+' || text[i + 1] == '-')) {
                        advance(); advance()
                    } else advance()
                }
                regexAllowed = false
                continue
            }

            // Operators / punctuation
            advance()
            when (c) {
                ')', ']' -> regexAllowed = false
                '+', '-' -> {
                    // postfix ++ / -- is not a regex prefix; prefix is.
                    if (i < text.length && text[i] == c && !regexAllowed) advance()
                    regexAllowed = true
                }
                '.', '?' -> {
                    if (c == '?' && i < text.length && text[i] == '.' && i + 1 < text.length && text[i + 1].isDigit()) {
                        // ?.5 is not valid, but keep simple
                    }
                    regexAllowed = c == '?'
                }
                '=' -> {
                    if (i < text.length && text[i] == '=') advance()
                    if (i < text.length && text[i] == '=') advance()
                    regexAllowed = true
                }
                '!', '~', '*', '%', '^', '&', '|', '<', '>', ',', ';', ':', '(', '[', '{' -> regexAllowed = true
                else -> regexAllowed = true
            }
            // `)`/`]` were handled above as brackets.
            if (c == ')' || c == ']') regexAllowed = false
        }

        val dangling = stack.lastOrNull()
        if (dangling != null) {
            if (dangling.ch == '`') return err("模板字符串未闭合", dangling.line, dangling.col)
            val close = OPEN_TO_CLOSE.getValue(dangling.ch)
            return err("缺少匹配的 '$close'（第 ${dangling.line} 行第 ${dangling.col} 列开启）", dangling.line, dangling.col)
        }
        return Result(true)
    }
}
