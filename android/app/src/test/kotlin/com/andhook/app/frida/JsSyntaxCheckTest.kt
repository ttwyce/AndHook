package com.andhook.app.frida

import com.andhook.app.core.frida.JsSyntaxCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JsSyntaxCheckTest {
    @Test
    fun acceptsTypicalFridaScriptsWithStringsRegexTemplatesAndComments() {
        val code = """
            // comment with unbalanced { [ (
            /* block comment with } ) ] */
            Java.perform(function () {
              var url = "https://example.com/a?b={c}";
              var t = `hello ${'$'}{ {a: 1}.a } and ${'$'}{`nested ${'$'}{x}`}`;
              var re = /[{][a-z]+[/)]/gi;
              var ratio = (10 + 2) / 3;
              if (re.test(url) && t.length > 0) {
                send({type: 'LOG', message: "ok } ' \" \\\\"});
              }
            });
        """.trimIndent()
        val r = JsSyntaxCheck.check(code)
        assertTrue(r.error, r.ok)
    }

    @Test
    fun detectsMissingClosingBraceWithOpeningLocation() {
        val r = JsSyntaxCheck.check("Java.perform(function () {\n  console.log('x');\n")
        assertFalse(r.ok)
        assertTrue(r.error.contains("缺少匹配的 '}'"))
        assertEquals(1, r.line)
        assertEquals(26, r.column)
    }

    @Test
    fun detectsMismatchedClosingBracket() {
        val r = JsSyntaxCheck.check("function f() {\n  if (true) {\n    return;\n  )\n}")
        assertFalse(r.ok)
        assertTrue(r.error.contains("意外的 ')'"))
        assertEquals(4, r.line)
        assertEquals(3, r.column)
    }

    @Test
    fun detectsUnterminatedStringAndComment() {
        val s = JsSyntaxCheck.check("var a = 'hello;\nvar b = 1;")
        assertFalse(s.ok)
        assertTrue(s.error.contains("字符串未闭合"))
        assertEquals(1, s.line)
        assertEquals(9, s.column)

        val c = JsSyntaxCheck.check("var a = 1;\n/* never closed")
        assertFalse(c.ok)
        assertTrue(c.error.contains("块注释未闭合"))
        assertEquals(2, c.line)
    }

    @Test
    fun detectsUnterminatedTemplateAndRegex() {
        val t = JsSyntaxCheck.check("const s = `abc ${'$'}{x + 1};")
        assertFalse(t.ok)
        assertTrue(t.error.contains("模板字符串未闭合"))

        val r = JsSyntaxCheck.check("const re = /abc[0-9/;")
        assertFalse(r.ok)
        assertTrue(r.error.contains("正则表达式未闭合"))
    }

    @Test
    fun templateExpressionTracksNestedBraces() {
        val ok = JsSyntaxCheck.check("const x = `a ${'$'}{ {b: [1,2,3]}.b.length } z`;")
        assertTrue(ok.error, ok.ok)
        val bad = JsSyntaxCheck.check("const x = `a ${'$'}{ foo( } z`;")
        assertFalse(bad.ok)
    }

    @Test
    fun rejectsEmptyScript() {
        val r = JsSyntaxCheck.check("   \n\t")
        assertFalse(r.ok)
        assertTrue(r.error.contains("为空"))
    }
}
