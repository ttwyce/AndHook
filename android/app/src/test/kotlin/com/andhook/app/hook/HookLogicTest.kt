package com.andhook.app.hook

import com.andhook.app.core.hook.JsGenerator
import com.andhook.app.core.hook.SmaliParser
import com.andhook.app.core.hook.ValueSyntax
import com.andhook.app.core.model.HookConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ValueSyntaxTest {

    @Test fun primitivesAndSuffixes() {
        assertEquals("true", ValueSyntax.toJs("true"))
        assertEquals("false", ValueSyntax.toJs("false"))
        assertEquals("42", ValueSyntax.toJs("42"))
        assertEquals("-1", ValueSyntax.toJs("-1"))
        assertEquals("42", ValueSyntax.toJs("42L"))
        assertEquals("3.14", ValueSyntax.toJs("3.14f"))
        assertEquals("3.14", ValueSyntax.toJs("3.14d"))
        assertEquals("7", ValueSyntax.toJs("7b"))
        assertEquals("12", ValueSyntax.toJs("12short"))
        assertEquals("'a'", ValueSyntax.toJs("ac"))
        assertEquals("null", ValueSyntax.toJs("null"))
        assertEquals("''", ValueSyntax.toJs("empty"))
    }

    @Test fun strings() {
        assertEquals("'premium'", ValueSyntax.toJs("premium"))
        assertEquals("'10086'", ValueSyntax.toJs("10086s"))
        assertEquals("'true'", ValueSyntax.toJs("trues"))
        assertEquals("'false'", ValueSyntax.toJs("falses"))
        assertEquals("'null'", ValueSyntax.toJs("nulls"))
        assertEquals("'it\\'s'", ValueSyntax.toJs("it's"))
        assertEquals("__ah_emptyList()", ValueSyntax.toJs("empty_list_string"))
    }

    @Test fun typeHintForcesStringOrNumber() {
        assertEquals("'123'", ValueSyntax.toJs("123", "java.lang.String"))
        assertEquals("'premium'", ValueSyntax.toJs("premium", "java.lang.String"))
        assertEquals("'10086'", ValueSyntax.toJs("10086s", "java.lang.String"))
        assertEquals("42.0", ValueSyntax.toJs("42", "double"))
        assertEquals("42", ValueSyntax.toJs("42", "long"))
        assertEquals("3", ValueSyntax.toJs("3.14", "int"))
    }

    @Test fun randomStringJson() {
        val js = ValueSyntax.toJs("""{"random":"abcdefgh123456789","length":9,"key":"session-id","updateTime":60,"defaultValue":""}""")
        assertEquals("__ah_randomString('abcdefgh123456789', 9, 'session-id', 60, '')", js)
    }

    @Test fun jsonObjectIsEmbedded() {
        assertEquals("{\"a\":1}", ValueSyntax.toJs("{\"a\":1}"))
    }

    @Test fun splitTopLevelKeepsEmptySlotsAndNestedCommas() {
        assertEquals(listOf("", "hello", "99"), ValueSyntax.splitTopLevel(",hello,99"))
        assertEquals(listOf("", "", "99"), ValueSyntax.splitTopLevel(",,99"))
        assertEquals(listOf("{\"a\":1,\"b\":2}", "x"), ValueSyntax.splitTopLevel("{\"a\":1,\"b\":2},x"))
        assertEquals(listOf("\"a,b\"", "c"), ValueSyntax.splitTopLevel("\"a,b\",c"))
    }

    @Test fun splitTypes() {
        assertEquals(listOf("java.lang.String", "int", "byte[]"), ValueSyntax.splitTypes("java.lang.String,int,byte[]"))
        assertEquals(emptyList<String>(), ValueSyntax.splitTypes(""))
    }
}

class JsGeneratorTest {

    private fun hook(mode: Int, block: HookConfig.() -> HookConfig = { this }): HookConfig =
        HookConfig(className = "com.example.Account", methodName = "isVip").copy(mode = mode).block()

    @Test fun mode0ReturnsValue() {
        val js = JsGenerator.generateOne(hook(0) { copy(resultValues = "true") })
        assertTrue(js.contains("Java.use('com.example.Account')"))
        assertTrue(js.contains("__ah_hookOverloads(C, 'isVip', '', function (m, name)"))
        assertTrue(js.contains("var __v = true;"))
        assertTrue(js.contains("return __v;"))
        assertTrue(js.contains("'HOOK_RESULT'"))
        assertTrue(js.contains("var __orig = m.implementation;"))
    }

    @Test fun mode1ReplacesOnlyNonEmptyArgSlots() {
        val c = HookConfig(
            className = "com.example.Api", methodName = "login",
            params = "android.content.Context,java.lang.String,int",
            mode = 1, resultValues = ",hello,99",
        )
        val js = JsGenerator.generateOne(c)
        assertTrue(js.contains("__args[1] = 'hello';"))
        assertTrue(js.contains("__args[2] = 99;"))
        assertFalse(js.contains("__args[0] ="))
        assertTrue(js.contains("return __orig.apply(this, __args);"))
        assertTrue(js.contains("'HOOK_PARAM'"))
    }

    @Test fun mode2InterceptReturnsDefault() {
        val js = JsGenerator.generateOne(hook(2))
        assertTrue(js.contains("__ah_defaultValue(m.returnType.className)"))
        assertTrue(js.contains("return __v;"))
    }

    @Test fun mode3StaticFieldWithoutTrigger() {
        val c = HookConfig(mode = 3, fieldClassName = "com.example.Outer", fieldName = "COUNT", resultValues = "42L")
        val js = JsGenerator.generateOne(c)
        assertTrue(js.contains("Java.use('com.example.Outer')"))
        assertTrue(js.contains("C['COUNT'].value = 42;"))
        assertTrue(js.contains("'HOOK_FIELD'"))
    }

    @Test fun mode3StaticFieldWithTriggerAfter() {
        val c = HookConfig(
            mode = 3, fieldClassName = "com.example.Outer", fieldName = "COUNT", resultValues = "7",
            className = "com.example.Api", methodName = "refresh", hookPoint = "after",
        )
        val js = JsGenerator.generateOne(c)
        assertTrue(js.contains("__ah_hookOverloads(C, 'refresh', '', function (m, name)"))
        assertTrue(js.contains("var __r = __orig.apply(this, arguments);"))
        val afterIdx = js.indexOf("F['COUNT'].value = 7;")
        assertTrue(afterIdx > 0)
        assertTrue(js.contains("__ah_record({ type: 'HOOK_FIELD'"))
    }

    @Test fun mode4InstanceFieldBeforeAndAfter() {
        val before = JsGenerator.generateOne(HookConfig(mode = 4, className = "com.example.Account", methodName = "login", fieldName = "level", fieldType = "int", resultValues = "9", hookPoint = "before"))
        assertTrue(before.contains("this['level'].value = 9;"))
        assertTrue(before.indexOf("this['level'].value = 9;") < before.indexOf("var __r = __orig.apply(this, arguments);"))

        val after = JsGenerator.generateOne(HookConfig(mode = 4, className = "com.example.Account", methodName = "login", fieldName = "level", fieldType = "int", resultValues = "9", hookPoint = "after"))
        assertTrue(after.indexOf("this['level'].value = 9;") > after.indexOf("var __r = __orig.apply(this, arguments);"))
    }

    @Test fun modes5to9Record() {
        val m5 = JsGenerator.generateOne(hook(5))
        assertTrue(m5.contains("'RECORD_RETURN'"))
        assertTrue(m5.contains("__ah_repr(__r)"))

        val m6 = JsGenerator.generateOne(hook(6))
        assertTrue(m6.contains("'RECORD_PARAM'"))
        assertTrue(m6.contains("__ah_args(arguments)"))

        val m7 = JsGenerator.generateOne(hook(7))
        assertTrue(m7.contains("'RECORD_PARAM'"))
        assertTrue(m7.contains("'RECORD_PARAM_RESULT'"))

        val m8 = JsGenerator.generateOne(HookConfig(mode = 8, fieldClassName = "com.example.Cfg", fieldName = "TOKEN"))
        assertTrue(m8.contains("'RECORD_FIELD'"))
        assertTrue(m8.contains("__ah_readStatic(C, 'TOKEN')"))

        val m9 = JsGenerator.generateOne(HookConfig(mode = 9, className = "com.example.Account", methodName = "getLevel", fieldName = "level"))
        assertTrue(m9.contains("'RECORD_FIELD'"))
        assertTrue(m9.contains("__ah_readField(this, 'level')"))
    }

    @Test fun mode10ConstructsReturnClassViaGson() {
        val c = HookConfig(
            mode = 10, className = "com.example.Account", methodName = "me",
            returnClassName = "com.example.User", resultValues = "{\"vip\":true,\"name\":\"tester\"}",
        )
        val js = JsGenerator.generateOne(c)
        assertTrue(js.contains("com.google.gson.Gson"))
        assertTrue(js.contains("Java.use('com.example.User').class"))
        assertTrue(js.contains("{\"vip\":true,\"name\":\"tester\"}"))
        assertTrue(js.contains("__ah_assign"))
    }

    @Test fun wildcardsConstructorInnerClassAndRandomValue() {
        val star = JsGenerator.generateOne(HookConfig(mode = 0, className = "com.example.Account", methodName = "*", params = "*", resultValues = "false"))
        assertTrue(star.contains("__ah_hookOverloads(C, '*', '*',"))
        assertTrue(star.contains("C.class.getDeclaredMethods()"))

        val init = JsGenerator.generateOne(HookConfig(mode = 6, className = "com.x.Outer\$Inner", methodName = "<init>", params = "java.lang.String"))
        assertTrue(init.contains("Java.use('com.x.Outer\$Inner')"))
        assertTrue(init.contains("__ah_hookOverloads(C, '\$init', 'java.lang.String'"))

        val rnd = JsGenerator.generateOne(HookConfig(mode = 0, className = "a.B", methodName = "m", resultValues = "{\"random\":\"abc\",\"length\":5,\"key\":\"k\",\"updateTime\":-1}"))
        assertTrue(rnd.contains("__ah_randomString('abc', 5, 'k', -1, '')"))

        val full = HookConfig(
            mode = 1, className = "a.B", methodName = "m", params = "java.lang.String",
            resultValues = "it's", desc = "quote",
        )
        val js = JsGenerator.generateOne(full)
        assertTrue(js.contains("__args[0] = 'it\\'s';"))
    }

    @Test fun generatedScriptProbesJavaBridgeAndReportsNoOverloadMatch() {
        val js = JsGenerator.generateOne(hook(0) { copy(resultValues = "true") })
        assertTrue(js.contains("type: '__AH_READY'"))
        assertTrue(js.contains("__ahFailed"))
        assertTrue(js.contains("no matching overload: ' + methodName"))
        assertTrue(js.contains("hooks installed"))
        assertTrue(js.contains("Java bridge unavailable"))
    }

    @Test fun disabledHooksAreSkipped() {
        val js = JsGenerator.generate(listOf(
            HookConfig(mode = 0, className = "a.B", methodName = "on", resultValues = "true", enable = true),
            HookConfig(mode = 0, className = "a.C", methodName = "off", resultValues = "false", enable = false),
        ))
        assertTrue(js.contains("Java.use('a.B')"))
        assertFalse(js.contains("Java.use('a.C')"))
        assertTrue(js.trimEnd().endsWith("})();"))
        assertTrue(js.contains("0 hook(s)") || js.contains("1 hook(s)"))
    }
}

class SmaliParserTest {

    @Test fun parsesMethodReference() {
        val c = SmaliParser.parse("Lme/a/B;->f(Ljava/lang/String;I)Z")
        assertNotNull(c)
        assertEquals("me.a.B", c!!.className)
        assertEquals("f", c.methodName)
        assertEquals("java.lang.String,int", c.params)
        assertEquals(0, c.mode)
        assertTrue(c.desc.contains("boolean"))
    }

    @Test fun parsesInvokeStatement() {
        val c = SmaliParser.parse("    invoke-virtual {v0, v1}, Lme/a/B;->f(Ljava/lang/String;I)Z")
        assertNotNull(c)
        assertEquals("me.a.B", c!!.className)
        assertEquals("f", c.methodName)
        assertEquals("java.lang.String,int", c.params)
    }

    @Test fun parsesConstructorAndInnerClass() {
        val c = SmaliParser.parse("invoke-static {}, Lcom/x/Outer\$Inner;-><init>()V")!!
        assertEquals("com.x.Outer\$Inner", c.className)
        assertEquals("<init>", c.methodName)
        assertEquals("", c.params)
    }

    @Test fun parsesArrayParamsAndPrimitives() {
        val c = SmaliParser.parse("Lcom/x/A;->m([[B[JZDF)V")!!
        assertEquals("byte[][],long[],boolean,double,float", c.params)
        assertEquals("void", SmaliParser.parseType("V"))
        assertEquals("java.lang.String[][]", SmaliParser.parseType("[[Ljava/lang/String;"))
    }

    @Test fun parsesFieldReference() {
        val c = SmaliParser.parse("Lcom/x/Outer;->INSTANCE:Lcom/x/Outer;")!!
        assertEquals(3, c.mode)
        assertEquals("com.x.Outer", c.className)
        assertEquals("com.x.Outer", c.fieldClassName)
        assertEquals("INSTANCE", c.fieldName)
        assertEquals("com.x.Outer", c.fieldType)
    }

    @Test fun rejectsGarbage() {
        assertNull(SmaliParser.parse("just some random text"))
        assertNull(SmaliParser.parse(""))
    }
}