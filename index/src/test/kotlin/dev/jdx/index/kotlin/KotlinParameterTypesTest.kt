package dev.jdx.index.kotlin

import dev.jdx.core.model.typeNameFromBinaryName
import dev.jdx.index.asm.AsmClassReader
import dev.jdx.index.asm.ClassReadResult
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * One function per built-in name, called after its parameter type (`_` for `.`), so the
 * compiler itself says what each name is on the JVM.
 */
@Suppress("unused", "FunctionName", "UNUSED_PARAMETER", "PLATFORM_CLASS_MAPPED_TO_KOTLIN")
private class BuiltInParameters {
    fun kotlin_Any(p: kotlin.Any) = Unit
    fun kotlin_String(p: kotlin.String) = Unit
    fun kotlin_CharSequence(p: kotlin.CharSequence) = Unit
    fun kotlin_Number(p: kotlin.Number) = Unit
    fun kotlin_Throwable(p: kotlin.Throwable) = Unit
    fun kotlin_Annotation(p: kotlin.Annotation) = Unit
    fun kotlin_Cloneable(p: kotlin.Cloneable) = Unit
    fun kotlin_Comparable(p: kotlin.Comparable<*>) = Unit
    fun kotlin_Enum(p: kotlin.Enum<*>) = Unit
    fun kotlin_Comparator(p: kotlin.Comparator<*>) = Unit
    fun kotlin_NoSuchElementException(p: kotlin.NoSuchElementException) = Unit
    fun kotlin_ConcurrentModificationException(p: kotlin.ConcurrentModificationException) = Unit
    fun kotlin_ArithmeticException(p: kotlin.ArithmeticException) = Unit
    fun kotlin_AssertionError(p: kotlin.AssertionError) = Unit
    fun kotlin_ClassCastException(p: kotlin.ClassCastException) = Unit
    fun kotlin_Error(p: kotlin.Error) = Unit
    fun kotlin_Exception(p: kotlin.Exception) = Unit
    fun kotlin_IllegalArgumentException(p: kotlin.IllegalArgumentException) = Unit
    fun kotlin_IllegalStateException(p: kotlin.IllegalStateException) = Unit
    fun kotlin_IndexOutOfBoundsException(p: kotlin.IndexOutOfBoundsException) = Unit
    fun kotlin_NullPointerException(p: kotlin.NullPointerException) = Unit
    fun kotlin_NumberFormatException(p: kotlin.NumberFormatException) = Unit
    fun kotlin_RuntimeException(p: kotlin.RuntimeException) = Unit
    fun kotlin_UnsupportedOperationException(p: kotlin.UnsupportedOperationException) = Unit
    fun kotlin_Boolean(p: kotlin.Boolean) = Unit
    fun kotlin_Byte(p: kotlin.Byte) = Unit
    fun kotlin_Char(p: kotlin.Char) = Unit
    fun kotlin_Short(p: kotlin.Short) = Unit
    fun kotlin_Int(p: kotlin.Int) = Unit
    fun kotlin_Long(p: kotlin.Long) = Unit
    fun kotlin_Float(p: kotlin.Float) = Unit
    fun kotlin_Double(p: kotlin.Double) = Unit
    fun kotlin_BooleanArray(p: kotlin.BooleanArray) = Unit
    fun kotlin_ByteArray(p: kotlin.ByteArray) = Unit
    fun kotlin_CharArray(p: kotlin.CharArray) = Unit
    fun kotlin_ShortArray(p: kotlin.ShortArray) = Unit
    fun kotlin_IntArray(p: kotlin.IntArray) = Unit
    fun kotlin_LongArray(p: kotlin.LongArray) = Unit
    fun kotlin_FloatArray(p: kotlin.FloatArray) = Unit
    fun kotlin_DoubleArray(p: kotlin.DoubleArray) = Unit
    fun kotlin_collections_List(p: kotlin.collections.List<*>) = Unit
    fun kotlin_collections_MutableList(p: kotlin.collections.MutableList<*>) = Unit
    fun kotlin_collections_Map(p: kotlin.collections.Map<*, *>) = Unit
    fun kotlin_collections_MutableMap(p: kotlin.collections.MutableMap<*, *>) = Unit
    fun kotlin_collections_Set(p: kotlin.collections.Set<*>) = Unit
    fun kotlin_collections_MutableSet(p: kotlin.collections.MutableSet<*>) = Unit
    fun kotlin_collections_Collection(p: kotlin.collections.Collection<*>) = Unit
    fun kotlin_collections_MutableCollection(p: kotlin.collections.MutableCollection<*>) = Unit
    fun kotlin_collections_Iterable(p: kotlin.collections.Iterable<*>) = Unit
    fun kotlin_collections_MutableIterable(p: kotlin.collections.MutableIterable<*>) = Unit
    fun kotlin_collections_Iterator(p: kotlin.collections.Iterator<*>) = Unit
    fun kotlin_collections_MutableIterator(p: kotlin.collections.MutableIterator<*>) = Unit
    fun kotlin_collections_ListIterator(p: kotlin.collections.ListIterator<*>) = Unit
    fun kotlin_collections_MutableListIterator(p: kotlin.collections.MutableListIterator<*>) = Unit
    fun kotlin_collections_Map_Entry(p: kotlin.collections.Map.Entry<*, *>) = Unit
    fun kotlin_collections_MutableMap_MutableEntry(p: kotlin.collections.MutableMap.MutableEntry<*, *>) = Unit
    fun kotlin_collections_ArrayList(p: kotlin.collections.ArrayList<*>) = Unit
    fun kotlin_collections_HashMap(p: kotlin.collections.HashMap<*, *>) = Unit
    fun kotlin_collections_HashSet(p: kotlin.collections.HashSet<*>) = Unit
    fun kotlin_collections_LinkedHashMap(p: kotlin.collections.LinkedHashMap<*, *>) = Unit
    fun kotlin_collections_LinkedHashSet(p: kotlin.collections.LinkedHashSet<*>) = Unit
    fun kotlin_collections_RandomAccess(p: kotlin.collections.RandomAccess) = Unit
    fun kotlin_text_Appendable(p: kotlin.text.Appendable) = Unit
    fun kotlin_text_CharacterCodingException(p: kotlin.text.CharacterCodingException) = Unit
    fun kotlin_text_StringBuilder(p: kotlin.text.StringBuilder) = Unit
    fun kotlin_Boolean__nullable(p: kotlin.Boolean?) = Unit
    fun kotlin_Byte__nullable(p: kotlin.Byte?) = Unit
    fun kotlin_Char__nullable(p: kotlin.Char?) = Unit
    fun kotlin_Short__nullable(p: kotlin.Short?) = Unit
    fun kotlin_Int__nullable(p: kotlin.Int?) = Unit
    fun kotlin_Long__nullable(p: kotlin.Long?) = Unit
    fun kotlin_Float__nullable(p: kotlin.Float?) = Unit
    fun kotlin_Double__nullable(p: kotlin.Double?) = Unit
    fun kotlin_Function2(p: (Any, Any) -> Any) = Unit
}

/** [KotlinMembers.jvmParameterTypes] against what kotlinc really emits. */
class KotlinParameterTypesTest {

    private val compiled: Map<String, dev.jdx.core.model.TypeName> = run {
        val type = BuiltInParameters::class.java
        val bytes = type.getResourceAsStream("${type.simpleName}.class")!!.use { it.readBytes() }
        val info = (AsmClassReader.read(bytes) as ClassReadResult.Ok).info
        info.methods.filter { it.name.startsWith("kotlin_") }.associate { it.name to it.descriptor.parameters.single() }
    }

    private fun kotlinName(function: String) = function.substringBefore("__").replace('_', '.')

    @Test
    fun `every built-in maps to the type the compiler gives it`() {
        for ((function, jvm) in compiled) {
            withClue(function) { KotlinMembers.jvmParameterTypes(kotlinName(function)) shouldContain jvm }
        }
    }

    @Test
    fun `the table holds nothing the compiler does not confirm`() {
        val confirmed = compiled.entries.groupBy({ kotlinName(it.key) }, { it.value })
        KotlinMembers.parameterTypeNames shouldBe confirmed.keys - "kotlin.Function2"
        for (name in KotlinMembers.parameterTypeNames) {
            withClue(name) { KotlinMembers.jvmParameterTypes(name).toSet() shouldBe confirmed.getValue(name).toSet() }
        }
    }

    @Test
    fun `names that are no built-in map to nothing`() {
        for (name in listOf("String", "List", "java.lang.String", "kotlin.Unit", "kotlin.Pair", "kotlin.FunctionX", "a.kotlin.String")) {
            withClue(name) { KotlinMembers.jvmParameterTypes(name) shouldBe emptyList() }
        }
        KotlinMembers.jvmParameterTypes("kotlin.collections.List") shouldBe listOf(typeNameFromBinaryName("java.util.List"))
    }
}
