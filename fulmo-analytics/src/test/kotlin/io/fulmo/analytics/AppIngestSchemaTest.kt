package io.fulmo.analytics

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Proves the validator setup: every example validates, every invalid example fails. */
class AppIngestSchemaTest {
    private val examples = File(AppIngestSchemas.directory, "examples")

    @Test
    fun everySchemaIsPresent() {
        val names =
            AppIngestSchemas.directory
                .listFiles { f -> f.name.endsWith(".schema.json") }
                .orEmpty()
                .map { it.name.removeSuffix(".schema.json") }
                .sorted()
        assertEquals(
            listOf("batch", "forwarded-event", "headers", "response-accepted", "response-error"),
            names,
        )
    }

    @Test
    fun everyValidExampleValidates() {
        val files = jsonFiles(examples)
        assertTrue("no examples found in $examples", files.isNotEmpty())
        files.forEach { file ->
            val errors = AppIngestSchemas.errors(schemaOf(file), file.readText())
            assertTrue("${file.name} should validate: $errors", errors.isEmpty())
        }
    }

    @Test
    fun everyInvalidExampleFails() {
        val files = jsonFiles(File(examples, "invalid"))
        assertTrue("no invalid examples found", files.isNotEmpty())
        files.forEach { file ->
            val errors = AppIngestSchemas.errors(schemaOf(file), file.readText())
            assertTrue("${file.name} should fail its schema", errors.isNotEmpty())
        }
    }

    private fun jsonFiles(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }

    /** `{schema}.{case}.json` or `{schema}.json`. */
    private fun schemaOf(file: File): String = file.name.substringBefore('.')
}
