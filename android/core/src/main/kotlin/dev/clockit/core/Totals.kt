package dev.clockit.core

/** Minutes. [depends] is what neither the owner's choice nor the agent has decided. */
data class Sum(val productive: Int = 0, val personal: Int = 0, val wasted: Int = 0, val depends: Int = 0)

/** What time counts as, exactly as in docs/PROTOCOL.md, Totals. [apps] are the owner's choices by package; what isn't in it depends. */
object Totals {
    fun day(facts: DayFacts?, routine: Routine?, apps: Map<String, Category>): Sum = TODO()
    fun block(block: Routine.Block, facts: DayFacts?, apps: Map<String, Category>): Sum = TODO()
    /** For the timeline of a day without blocks. */
    fun session(session: DayFacts.Session, apps: Map<String, Category>): Sum = TODO()
}
