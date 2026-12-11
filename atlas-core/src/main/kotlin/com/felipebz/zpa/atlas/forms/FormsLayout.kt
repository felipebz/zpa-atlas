//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.forms

import com.felipebz.zpa.metadata.Block
import com.felipebz.zpa.metadata.FormsMetadata
import com.felipebz.zpa.metadata.FormsParameter
import com.felipebz.zpa.metadata.FormsItem as ZpaFormsItem

/**
 * What the walk of a module's text needs of the module besides the text: its name, blocks (with their items and data
 * properties), parameters, attached libraries, its notes, and the lines and path of each unit of the text. The code
 * itself is in the text only, so the code of the model can be let go once the text is built.
 */
internal class FormsLayout(
    /** The name the module is known by, the one its reader gives it ([FormsModuleReader.moduleName]): by default its file's. */
    val name: String,
    /** The module's `Name` property, its internal name. */
    val internalName: String,
    val blocks: List<FormsBlock>,
    val libraries: List<String>,
    val units: List<Unit>,
    val notes: List<FormsNote>,
    /** The module's parameters. */
    val parameters: List<FormsModuleParameter> = emptyList()
) {
    enum class Kind { TRIGGER, PROGRAM_UNIT, RECORD_GROUP_QUERY, ITEM_COLUMN_EXPRESSION }

    /**
     * One unit of the text: its [kind], [path] and [name], the objects it is on below the module ([owner], a trigger's),
     * a trigger's [level], a program unit's [programUnitKind], its lines (the header line first) and the lines of its own
     * text ([FormsModuleText.Unit.codeFirstLine]); an item's Column Name, its block's and its own indexes.
     */
    class Unit(
        val kind: Kind, val path: String, val name: String, val owner: List<String>, val level: FormsTriggerLevel?,
        val programUnitKind: FormsProgramUnitKind?, val firstLine: Int, val lastLine: Int, val codeFirstLine: Int, val codeLastLine: Int,
        val blockIndex: Int = -1, val itemIndex: Int = -1
    )

    fun metadata(): FormsMetadata = FormsMetadata().also { metadata ->
        metadata.blocks = blocks.map { block ->
            Block(block.name.value, block.items.map { ZpaFormsItem(it.name.value, it.dataType.formsName, it.maximumLength) })
        }
        metadata.parameters = parameters.map { FormsParameter(it.name.value, it.dataType.formsName, it.maximumLength) }
    }

    /** The unit of the text whose lines hold [line], or null (a blank line between two units). */
    fun unitAt(line: Int): Unit? {
        var low = 0
        var high = units.size - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val unit = units[middle]
            when {
                line < unit.firstLine -> high = middle - 1
                line > unit.lastLine -> low = middle + 1
                else -> return unit
            }
        }
        return null
    }

    companion object {
        fun of(module: FormsModule, name: String, text: FormsModuleText): FormsLayout = FormsLayout(
            name,
            module.name.value,
            module.blocks,
            module.libraries.map { it.name.value },
            text.units.map { unit ->
                if (unit.codeIndex < 0) {
                    val block = module.blocks[unit.blockIndex]
                    val item = block.items[unit.itemIndex]
                    return@map Unit(Kind.ITEM_COLUMN_EXPRESSION, unit.path, item.name.value, listOf(block.name.value, item.name.value), null, null,
                        unit.firstLine, unit.lastLine, unit.codeFirstLine, unit.codeLastLine, unit.blockIndex, unit.itemIndex)
                }
                when (val code = module.code[unit.codeIndex]) {
                    is FormsTrigger -> Unit(Kind.TRIGGER, unit.path, code.name.value, code.owner, code.level, null, unit.firstLine, unit.lastLine,
                        unit.codeFirstLine, unit.codeLastLine)
                    is FormsProgramUnit -> Unit(Kind.PROGRAM_UNIT, unit.path, code.name.value, emptyList(), null, code.kind, unit.firstLine, unit.lastLine,
                        unit.codeFirstLine, unit.codeLastLine)
                    is FormsRecordGroup -> Unit(Kind.RECORD_GROUP_QUERY, unit.path, code.name.value, emptyList(), null, null, unit.firstLine, unit.lastLine,
                        unit.codeFirstLine, unit.codeLastLine)
                }
            },
            module.notes,
            module.parameters
        )
    }
}
