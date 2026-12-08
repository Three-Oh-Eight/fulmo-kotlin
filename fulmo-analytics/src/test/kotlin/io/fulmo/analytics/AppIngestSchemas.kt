package io.fulmo.analytics

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.networknt.schema.JsonSchema
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.SpecVersion
import java.io.File

/**
 * The canonical app ingest JSON Schemas (fulmo `docs/schemas/app-ingest/`, copied byte-identical to
 * `src/test/resources/schemas/app-ingest/`), loaded once per test run.
 */
internal object AppIngestSchemas {
    /** Gradle runs unit tests with the module directory as the working directory. */
    val directory = File("src/test/resources/schemas/app-ingest")

    private val mapper = ObjectMapper()
    private val factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
    private val schemas = mutableMapOf<String, JsonSchema>()

    fun schema(name: String): JsonSchema =
        schemas.getOrPut(name) {
            File(directory, "$name.schema.json").inputStream().use { factory.getSchema(it) }
        }

    /** Validation messages for [json] against schema [name]; empty means valid. */
    fun errors(name: String, json: String): List<String> = errors(name, mapper.readTree(json))

    fun errors(name: String, node: JsonNode): List<String> =
        schema(name).validate(node).map { it.message }

    fun headerErrors(headers: Map<String, String>): List<String> =
        errors("headers", mapper.valueToTree<JsonNode>(headers))
}
