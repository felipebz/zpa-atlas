//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.cli.oracle

import com.felipebz.zpa.atlas.cli.CliExecutionException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.sql.*
import java.util.*
import java.util.logging.Logger

/** Whether a run would load the very dictionary the index was written with: the check of the database that decides on the kept one. */
class KeptDictionaryDifferenceTest {
    @TempDir
    lateinit var temp: Path

    private val index get() = temp.resolve("shop.db")

    /** A database whose every query gives one row of [answer], or fails when it is null. */
    private var answer: String? = "1"
    private val driver = object : Driver {
        override fun connect(url: String, info: Properties): Connection = stub()
        override fun acceptsURL(url: String) = true
        override fun getPropertyInfo(url: String, info: Properties) = emptyArray<DriverPropertyInfo>()
        override fun getMajorVersion() = 1
        override fun getMinorVersion() = 0
        override fun jdbcCompliant() = false
        override fun getParentLogger(): Logger = Logger.getGlobal()
    }

    private inline fun <reified T> proxy(crossinline call: (String) -> Any?): T =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(T::class.java)) { _, method, _ -> call(method.name) } as T

    private fun rows(): ResultSet {
        var left = 1
        return proxy { if (it == "next") left-- > 0 else if (it == "getString") answer else null }
    }

    private fun stub(): Connection = proxy { name ->
        if (name != "prepareStatement") null
        else proxy<PreparedStatement> { if (it == "executeQuery") { if (answer == null) throw SQLException("no answer"); rows() } else null }
    }

    private fun settings(schema: String = "SHOP") = OracleSettings("jdbc:oracle:thin:@//db.example.com:1521/shop", "reader", "", listOf(schema), emptyList())

    private val database = OracleMetadataLoader.ConnectedDatabase(driver, JdbcDriverDataSource(driver, "jdbc:shop", "reader", ""))
    private lateinit var kept: KeptDictionary.Kept

    @BeforeEach
    fun keep() {
        val state = DatabaseCheck.state(database.dataSource, setOf("SHOP"))
        kept = KeptDictionary.Kept(KeptDictionary.inputs(settings(), "SHOP", driver), state.fingerprint, sortedSetOf("SHOP"), 0L, ByteArray(3))
        KeptDictionary.write(KeptDictionary.pathFor(index), kept)
    }

    private fun difference(identity: String = kept.identity, settings: OracleSettings = settings()) =
        KeptDictionary.difference(identity, settings, "SHOP", database, index) {}

    @Test
    fun `the kept dictionary is the same while the database did not change`() {
        assertThat(difference()).isNull()
        answer = "2"
        assertThat(difference()).isEqualTo("the database changed")
    }

    @Test
    fun `a database that cannot be checked is a failure, not the same dictionary`() {
        answer = null
        assertThatThrownBy { difference() }.isInstanceOf(CliExecutionException::class.java).hasMessageContaining("Checking the Oracle dictionary failed")
    }

    @Test
    fun `another kept dictionary, or other Oracle options, are a difference`() {
        val other = KeptDictionary.Kept(kept.inputs, kept.fingerprint, kept.owners, 0L, ByteArray(4))
        assertThat(difference(other.identity)).isEqualTo("the kept dictionary is not the one the index was written with")
        assertThat(difference(settings = settings("YARD"))).isEqualTo("the kept dictionary was loaded with another schemas")
        assertThat(KeptDictionary.difference(kept.identity, KeptDictionary.offline(settings(), "SHOP", index))).isNull()
        assertThat(KeptDictionary.difference(other.identity, KeptDictionary.offline(settings(), "SHOP", index))).isNotNull()
    }
}
