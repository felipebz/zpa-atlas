//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.forms

import java.io.IOException
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.*
import java.util.jar.JarFile
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile

/**
 * The module readers of a run: which reads a file, by the end of its name. No two readers may claim the same files:
 * an ending of one that ends with an ending of another (`_fmb.xml` and `.xml`) is refused when the set is made.
 *
 * Readers loaded from JARs ([load]) keep their JARs open, so that they can load their classes as they need them, until
 * [close]: close the set once the run that uses it ends (an open file cannot be deleted on Windows).
 */
class FormsModuleReaders private constructor(
    val readers: List<FormsModuleReader>,
    /** The providers in the readers folder that could not be loaded (a broken or incompatible JAR), skipped. */
    val unloadable: Int,
    /** The class loader of the readers folder's JARs the [readers] come from; null when none does. */
    private val loader: URLClassLoader? = null,
    /** What tells each reader's code apart, by reader ([fingerprint]); a reader not in it is told by its name and class. */
    private val fingerprints: Map<FormsModuleReader, String> = emptyMap()
) : AutoCloseable {
    /** The reader of [fileName], or null when no reader reads it. */
    fun readerOf(fileName: String): FormsModuleReader? {
        val name = fileName.lowercase(Locale.ROOT)
        return readers.firstOrNull { reader -> reader.fileNameEndings.any { name.endsWith(it.lowercase(Locale.ROOT)) } }
    }

    /**
     * The identity of the module in [fileName], as the reader that reads it says ([FormsModuleReader.moduleName]): the
     * name the form is called by. Null when no reader reads [fileName], or its reader gives a blank name.
     */
    fun moduleName(fileName: String): String? = readerOf(fileName)?.moduleName(fileName)?.takeIf { it.isNotBlank() }

    /** The module text of the file [fileName] holding [bytes], as the indexer builds it; null when no reader reads a module in it. */
    fun text(fileName: String, bytes: ByteArray): String? {
        val name = moduleName(fileName) ?: return null
        val module = readerOf(fileName)?.read(fileName, bytes) ?: return null
        return FormsModuleText.of(module, name).text
    }

    /** What [fileName] is when a reader knows its format but does not index it (`object library`), else null. */
    fun skipped(fileName: String): String? {
        val name = fileName.lowercase(Locale.ROOT)
        for (reader in readers) for ((ending, what) in reader.skippedFileNameEndings) if (name.endsWith(ending.lowercase(Locale.ROOT))) return what
        return null
    }

    /**
     * What tells apart the code of the reader of [fileName], for the facts cache: its name and class, and for a reader
     * of the readers folder, the checksum of the JAR that registers it, so that another build of the same reader is
     * another reader. Null when no reader reads [fileName]. The built-in reader is part of the atlas's own build.
     */
    fun fingerprint(fileName: String): String? = readerOf(fileName)?.let { fingerprints[it] ?: "${it.name}=${it.javaClass.name}" }

    /** The [fingerprint] of every reader; null when the JAR of one could not be read, so that another build of it would not be told apart. */
    internal val fingerprint: String?
        get() = readers.map { fingerprints[it] ?: "${it.name}=${it.javaClass.name}" }.takeIf { all -> all.none { it.endsWith("@$UNKNOWN_JAR") } }?.joinToString(",")

    /** Closes the JARs the readers were loaded from: no reader of the set may be used after. Without such JARs, nothing. */
    override fun close() {
        loader?.close()
    }

    companion object {
        private const val UNKNOWN_JAR = "?"

        /** The built-in reader only. */
        val BUILT_IN = of(listOf(Frmf2xmlReader))

        /** [readers], checked: no two claim the same files. */
        fun of(readers: List<FormsModuleReader>, unloadable: Int = 0): FormsModuleReaders = of(readers, unloadable, null)

        private fun of(
            readers: List<FormsModuleReader>, unloadable: Int, loader: URLClassLoader?, fingerprints: Map<FormsModuleReader, String> = emptyMap()
        ): FormsModuleReaders {
            val endings = readers.flatMap { reader -> (reader.fileNameEndings + reader.skippedFileNameEndings.keys).map { it.lowercase(Locale.ROOT) to reader } }
            for ((ending, reader) in endings) {
                require(ending.isNotEmpty()) { "The module reader ${reader.name} claims an empty file name ending" }
                for ((other, otherReader) in endings) {
                    require(otherReader === reader || !ending.endsWith(other)) {
                        "The module readers ${reader.name} and ${otherReader.name} both read the files whose name ends with '$ending'"
                    }
                }
            }
            return FormsModuleReaders(readers, unloadable, loader, fingerprints)
        }

        /**
         * The built-in reader, then the readers the JARs of [folder] register for [ServiceLoader] under
         * [FormsModuleReader] (`META-INF/services/com.felipebz.zpa.atlas.forms.FormsModuleReader`), in the order of the
         * JARs' names. A provider that cannot be loaded is skipped and counted ([unloadable]); a missing folder has none.
         * The JARs stay open until the set is closed; they are closed at once when none gives a reader, or the readers clash.
         * Each reader is fingerprinted with the checksum of the JAR that registers it ([fingerprint]).
         *
         * @throws IllegalArgumentException when two readers claim the same files
         */
        fun load(folder: Path?): FormsModuleReaders {
            val jars = folder?.takeIf { Files.isDirectory(it) }?.let { directory ->
                Files.list(directory).use { paths -> paths.filter { it.isRegularFile() && it.extension.equals("jar", ignoreCase = true) }.sorted().toList() }
            }.orEmpty()
            if (jars.isEmpty()) return BUILT_IN
            val loader = URLClassLoader(jars.map { it.toUri().toURL() }.toTypedArray(), FormsModuleReaders::class.java.classLoader)
            try {
                val found = ArrayList<FormsModuleReader>()
                var unloadable = 0
                val providers = ServiceLoader.load(FormsModuleReader::class.java, loader).iterator()
                while (true) {
                    val reader = try {
                        if (!providers.hasNext()) break
                        providers.next()
                    } catch (_: ServiceConfigurationError) {
                        unloadable++
                        continue
                    }
                    if (found.none { it.javaClass == reader.javaClass }) found += reader
                }
                if (found.isEmpty()) {
                    loader.close()
                    return of(listOf(Frmf2xmlReader), unloadable)
                }
                val jarOf = registeringJars(jars)
                val fingerprints = IdentityHashMap<FormsModuleReader, String>()
                for (reader in found) fingerprints[reader] = "${reader.name}=${reader.javaClass.name}@" + (jarOf[reader.javaClass.name] ?: UNKNOWN_JAR)
                return of(listOf(Frmf2xmlReader) + found, unloadable, loader, fingerprints)
            } catch (e: Throwable) {
                loader.close()
                throw e
            }
        }

        /**
         * The checksum of the JAR that registers each provider class of [jars] (the first by name, as the class loader
         * finds them), from the JARs' own `META-INF/services` entries for [FormsModuleReader]; a JAR that cannot be read
         * registers nothing.
         */
        private fun registeringJars(jars: List<Path>): Map<String, String> {
            val result = HashMap<String, String>()
            for (jar in jars) {
                val providers = try {
                    JarFile(jar.toFile()).use { file ->
                        val entry = file.getJarEntry("META-INF/services/${FormsModuleReader::class.java.name}") ?: return@use emptyList()
                        file.getInputStream(entry).bufferedReader().readLines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }
                    }
                } catch (_: IOException) {
                    continue
                }
                if (providers.isEmpty()) continue
                val digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)).joinToString("") { "%02x".format(it) }
                for (provider in providers) result.putIfAbsent(provider, digest)
            }
            return result
        }
    }
}
