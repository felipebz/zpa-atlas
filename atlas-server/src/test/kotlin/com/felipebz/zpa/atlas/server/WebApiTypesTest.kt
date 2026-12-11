//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.serializer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The page reads the JSON API through the types of `web/src/shared/api.ts`: each interface there has the fields that
 * the Kotlin class of its name writes, no more and no fewer, so that a field added to an answer is added to the page's
 * types too. An interface with no Kotlin class of its name (a request the page builds) is not compared.
 */
class WebApiTypesTest {
    @Test
    fun `each interface of api ts has the fields of the Kotlin class of its name`() {
        val interfaces = interfaces(File("web/src/shared/api.ts").readText())
        val compared = ArrayList<String>()
        val differences = ArrayList<String>()
        for (name in interfaces.keys) {
            val descriptor = descriptorOf(name) ?: continue
            compared += name
            val kotlin = (0 until descriptor.elementsCount).mapTo(sortedSetOf()) { descriptor.getElementName(it) }
            val page = fieldsOf(name, interfaces).toSortedSet()
            if (kotlin != page) differences += "$name: only in Kotlin ${kotlin - page}, only in api.ts ${page - kotlin}"
        }
        assertThat(compared).describedAs("interfaces of api.ts with a Kotlin class of their name").isNotEmpty()
        assertThat(differences).isEmpty()
    }

    private class Interface(val parents: List<String>, val fields: List<String>)

    private fun fieldsOf(name: String, interfaces: Map<String, Interface>): List<String> {
        val type = interfaces.getValue(name)
        return type.parents.flatMap { parent -> interfaces[parent]?.let { fieldsOf(parent, interfaces) }.orEmpty() } + type.fields
    }

    private fun interfaces(text: String): Map<String, Interface> {
        val result = LinkedHashMap<String, Interface>()
        for (header in HEADER.findAll(text)) {
            val parents = header.groupValues[2].replace(GENERICS, "").split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val fields = ArrayList<String>()
            var depth = 1
            var index = header.range.last + 1
            while (depth > 0) {
                when (text[index]) {
                    '{' -> depth++
                    '}' -> depth--
                    // A line that starts at the interface's own level: one of its fields.
                    '\n' -> if (depth == 1) FIELD.find(text.substring(index + 1, text.indexOf('\n', index + 1).takeIf { it >= 0 } ?: text.length))
                        ?.let { fields += it.groupValues[1] }
                }
                index++
            }
            result[header.groupValues[1]] = Interface(parents, fields)
        }
        return result
    }

    private fun descriptorOf(name: String): SerialDescriptor? {
        val type = PACKAGES.firstNotNullOfOrNull { runCatching { Class.forName("$it.$name") }.getOrNull() } ?: return null
        if (type.typeParameters.isEmpty()) return runCatching { serializer(type).descriptor }.getOrNull()
        // A generic class: its companion's serializer of as many type arguments, any of them.
        val companion = runCatching { type.getField("Companion").get(null) }.getOrNull() ?: return null
        val method = companion.javaClass.methods.firstOrNull { it.name == "serializer" && it.parameterCount == type.typeParameters.size } ?: return null
        val arguments = Array<Any>(method.parameterCount) { String.serializer() }
        return (method.invoke(companion, *arguments) as KSerializer<*>).descriptor
    }

    private companion object {
        val HEADER = Regex("""^export interface (\w+)(?:<[^>]*>)?(?:\s+extends\s+([^{]+))?\s*\{""", RegexOption.MULTILINE)
        val GENERICS = Regex("<[^>]*>")
        val FIELD = Regex("""^\s*(?:readonly\s+)?(\w+)\??\s*:""")
        val PACKAGES = listOf(
            "com.felipebz.zpa.atlas.query", "com.felipebz.zpa.atlas.server", "com.felipebz.zpa.atlas.compare", "com.felipebz.zpa.atlas.forms"
        )
    }
}
