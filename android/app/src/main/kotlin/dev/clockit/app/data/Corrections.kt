package dev.clockit.app.data

import dev.clockit.core.BlockKind
import dev.clockit.core.Category
import dev.clockit.core.Routine
import dev.clockit.core.Split

/** Shows a correction at once, until the server's own version of the day arrives. */
object Corrections {
    fun lay(routine: Routine, corrections: List<Routine.Correction>): Routine {
        val fresh = corrections.filter { new -> routine.corrections.none { it.id == new.id } }
        if (fresh.isEmpty()) return routine
        val blocks = fresh.fold(routine.blocks, ::lay)
        return routine.copy(
            blocks = blocks,
            totals = Split(blocks.sumOf { it.split.productive }, blocks.sumOf { it.split.personal }, blocks.sumOf { it.split.wasted }),
            corrections = routine.corrections + fresh,
        )
    }

    private fun lay(blocks: List<Routine.Block>, correction: Routine.Correction): List<Routine.Block> {
        val minutes = ((correction.to - correction.from) / 60_000).toInt()
        val covered = blocks.find { it.from == correction.from && it.to == correction.to }
        val corrected = (covered ?: Routine.Block(correction.id, correction.from, correction.to, correction.title, kind = BlockKind.OTHER)).copy(
            title = correction.title,
            split = when (correction.category) {
                Category.PRODUCTIVE -> Split(productive = minutes)
                Category.PERSONAL -> Split(personal = minutes)
                Category.WASTED -> Split(wasted = minutes)
            },
            by = Routine.By.USER,
        )
        val rest = blocks.flatMap { block ->
            listOfNotNull(
                cut(block, block.from, minOf(block.to, correction.from), block.id),
                // A block that is cut in two needs a second name.
                cut(block, maxOf(block.from, correction.to), block.to, if (block.from < correction.from) block.id + "_2" else block.id),
            )
        }
        return (rest + corrected).sortedBy { it.from }
    }

    /** The minutes of a shortened block shrink in proportion. */
    private fun cut(block: Routine.Block, from: Long, to: Long, id: String): Routine.Block? {
        if (to <= from) return null
        if (from == block.from && to == block.to) return block
        val part = (to - from).toDouble() / (block.to - block.from)
        fun of(minutes: Int) = (minutes * part).toInt()
        return block.copy(id = id, from = from, to = to, split = Split(of(block.split.productive), of(block.split.personal), of(block.split.wasted)))
    }
}
