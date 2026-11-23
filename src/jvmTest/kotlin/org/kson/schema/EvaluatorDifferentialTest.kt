package org.kson.schema

import org.junit.After
import org.junit.Before
import org.junit.Ignore
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.validation.SourceContext
import org.kson.validation.ValidationMode
import org.kson.value.KsonValue
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Checks that reading a [SchemaEvaluator] record reports what the validators report: the same messages, at the same
 * locations, in the same order, in [ValidationMode.FULL] and [ValidationMode.PARTIAL].  The pairs compared are every
 * validation that core's other JVM tests make, recorded while running them, and every schema those tests validate
 * against every value validated in the same test class.
 */
class EvaluatorDifferentialTest {
    private enum class Group(val label: String) {
        DRAFT_7_SUITE("Draft 7 suite"),
        DRAFT_2020_12_SUITE("Draft 2020-12 suite"),
        OTHER("other core tests");

        companion object {
            fun of(testClass: Class<*>): Group = when {
                testClass.simpleName.startsWith("SchemaDraft7SuiteTest_") -> DRAFT_7_SUITE
                testClass.simpleName.startsWith("SchemaDraft2020_12SuiteTest_") -> DRAFT_2020_12_SUITE
                else -> OTHER
            }
        }
    }

    /** The validations one test class made, with each schema and value told apart by identity */
    private class Validations(val group: Group) {
        var count = 0
            private set

        /** Each schema validated, with the values validated against it */
        private val valuesBySchema = IdentityHashMap<JsonSchema, IdentityHashMap<KsonValue, Unit>>()
        private val values = IdentityHashMap<KsonValue, Unit>()

        fun add(schema: JsonSchema, value: KsonValue) {
            count++
            valuesBySchema.getOrPut(schema) { IdentityHashMap() }[value] = Unit
            values[value] = Unit
        }

        /** The pairs validated, each once */
        fun recordedPairs(): Sequence<Pair<JsonSchema, KsonValue>> =
            valuesBySchema.asSequence().flatMap { (schema, validated) -> validated.keys.asSequence().map { schema to it } }

        /** Every schema against every value, except the pairs validated */
        fun crossPairs(): Sequence<Pair<JsonSchema, KsonValue>> =
            valuesBySchema.asSequence().flatMap { (schema, validated) ->
                values.keys.asSequence().filter { it !in validated }.map { schema to it }
            }
    }

    private class Tally {
        var validations = 0
        var recordedPairs = 0
        var crossPairs = 0
        val mismatches = mutableListOf<String>()
    }

    @Test
    fun readingTheRecordReportsWhatTheValidatorsReport() {
        val tallies = Group.entries.associateWith { Tally() }
        for ((testClass, validations) in recordValidations()) {
            val tally = tallies.getValue(validations.group)
            tally.validations += validations.count
            for ((schema, value) in validations.recordedPairs()) {
                tally.recordedPairs++
                tally.mismatches += mismatches(schema, value).map { "$testClass: $it" }
            }
            for ((schema, value) in validations.crossPairs()) {
                tally.crossPairs++
                tally.mismatches += mismatches(schema, value).map { "$testClass (cross): $it" }
            }
        }

        val summary = tallies.entries.joinToString("\n") { (group, tally) ->
            "${group.label}: ${tally.validations} validations recorded, ${tally.recordedPairs} recorded pairs and " +
                "${tally.crossPairs} cross pairs compared, ${tally.mismatches.size} mismatches"
        }
        println(summary)
        tallies.forEach { (group, tally) -> assertTrue(tally.recordedPairs > 0, "No ${group.label} pair was recorded") }
        assertEquals(emptyList(), tallies.values.flatMap { it.mismatches }.take(MISMATCHES_SHOWN), summary)
    }

    /** How reading the record of [value] against [schema] differs from validating it with the validators */
    private fun mismatches(schema: JsonSchema, value: KsonValue): List<String> {
        val evaluation = runCatching { SchemaEvaluator.evaluate(schema, value) }
        return ValidationMode.entries.flatMap { mode ->
            val validators = runCatching { reported { schema.validate(value, it, SourceContext(mode = mode)) } }
            val reading = evaluation.mapCatching { record -> reported { record.report(it, mode) } }
            val passes = evaluation.mapCatching { it.passes(mode) }
            listOfNotNull(
                "$mode: validators ${describe(validators)}, record ${describe(reading)}"
                    .takeIf { validators != reading },
                "$mode: the record passes is ${passes.getOrNull()}, but it reports ${describe(reading)}"
                    .takeIf { passes.getOrNull() != reading.getOrNull()?.isEmpty() }
            )
        }
    }

    private fun reported(validate: (MessageSink) -> Unit): List<LoggedMessage> =
        MessageSink().also(validate).loggedMessages()

    private fun describe(outcome: Result<List<LoggedMessage>>): String = outcome.fold(
        onSuccess = { messages ->
            messages.joinToString(prefix = "[", postfix = "]") { "${it.location} ${it.message.type}: ${it.message}" }
        },
        onFailure = { "threw $it" }
    )

    /** Runs every test of core's other JVM test classes and returns the validations each class made */
    private fun recordValidations(): Map<String, Validations> {
        val byClass = linkedMapOf<String, Validations>()
        var current = Validations(Group.OTHER)
        ValidationRecorder.record = { schema, value -> current.add(schema, value) }
        try {
            for (testClass in testClasses()) {
                current = byClass.getOrPut(testClass.name) { Validations(Group.of(testClass)) }
                testMethods(testClass).forEach { runTest(testClass, it) }
            }
        } finally {
            ValidationRecorder.record = null
        }
        return byClass
    }

    /** Runs [method] on a new instance of [testClass], between its before and after methods */
    private fun runTest(testClass: Class<*>, method: Method) {
        val instance = testClass.getDeclaredConstructor().newInstance()
        val afters = testClass.methods.filter { it.isAnnotationPresent(After::class.java) }
        try {
            testClass.methods.filter { it.isAnnotationPresent(Before::class.java) }.forEach { it.invoke(instance) }
            method.invoke(instance)
        } catch (_: InvocationTargetException) {
            // a failing test still made the validations recorded before it failed
        } finally {
            afters.forEach { runCatching { it.invoke(instance) } }
        }
    }

    private fun testMethods(testClass: Class<*>): List<Method> = testClass.methods
        .filter { it.isAnnotationPresent(org.junit.Test::class.java) && !it.isAnnotationPresent(Ignore::class.java) }
        .sortedBy { it.name }

    /** The test classes of core's JVM tests, except this one */
    private fun testClasses(): List<Class<*>> {
        val loader = javaClass.classLoader
        val roots = loader.getResources("org/kson").toList()
            .filter { it.protocol == "file" }
            .map { File(it.toURI()).parentFile.parentFile }
            .filter { "/test" in it.path }
        return roots.flatMap { root ->
            root.walkTopDown()
                .filter { it.isFile && it.extension == "class" && '$' !in it.name }
                .map { it.relativeTo(root).path.removeSuffix(".class").replace(File.separatorChar, '.') }
                .map { Class.forName(it, false, loader) }
                .filter { it != javaClass && isTestClass(it) }
                .toList()
        }.sortedBy { it.name }
    }

    private fun isTestClass(candidate: Class<*>): Boolean =
        !candidate.isInterface && !Modifier.isAbstract(candidate.modifiers) && testMethods(candidate).isNotEmpty()

    private companion object {
        const val MISMATCHES_SHOWN = 20
    }
}
