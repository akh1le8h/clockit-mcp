package dev.clockit.core

/** Minutes. [depends] is what neither the owner's choice nor the agent has decided. */
data class Sum(val productive: Int = 0, val personal: Int = 0, val wasted: Int = 0, val depends: Int = 0)

/** What time counts as, exactly as in docs/PROTOCOL.md, Totals. [apps] are the owner's choices by package; what isn't in it depends. */
object Totals {
    fun day(facts: DayFacts?, routine: Routine?, apps: Map<String, Category>): Sum = dayMs(facts, routine, apps).minutes()

    fun block(block: Routine.Block, facts: DayFacts?, apps: Map<String, Category>): Sum =
        blockMs(block, phone(facts, block.from, block.to, apps)).minutes()

    /** For the timeline of a day without blocks. */
    fun session(session: DayFacts.Session, apps: Map<String, Category>): Sum =
        Ms().also { sum -> session.apps.forEach { sum.add(category(it.pkg, apps), it.ms) } }.minutes()

    /** Milliseconds per category, and what is open. Everything is added up in these, and only the result is rounded. */
    internal class Ms(var productive: Long = 0, var personal: Long = 0, var wasted: Long = 0, var depends: Long = 0) {
        val decided get() = productive + personal + wasted

        fun add(category: Category?, ms: Long) {
            when (category) {
                Category.PRODUCTIVE -> productive += ms
                Category.PERSONAL -> personal += ms
                Category.WASTED -> wasted += ms
                null -> depends += ms
            }
        }

        operator fun plusAssign(other: Ms) {
            productive += other.productive
            personal += other.personal
            wasted += other.wasted
            depends += other.depends
        }

        fun minutes() = Sum(round(productive), round(personal), round(wasted), round(depends))
        private fun round(ms: Long) = ((ms + MINUTE / 2) / MINUTE).toInt()
    }

    internal fun dayMs(facts: DayFacts?, routine: Routine?, apps: Map<String, Category>): Ms {
        val sum = Ms()
        val inside = Ms()
        for (block in routine?.blocks.orEmpty()) {
            val phone = phone(facts, block.from, block.to, apps)
            sum += blockMs(block, phone)
            inside += phone
        }
        val all = Ms()
        for (app in facts?.apps.orEmpty()) all.add(category(app.pkg, apps), app.ms)
        sum += Ms(
            (all.productive - inside.productive).coerceAtLeast(0),
            (all.personal - inside.personal).coerceAtLeast(0),
            (all.wasted - inside.wasted).coerceAtLeast(0),
            (all.depends - inside.depends).coerceAtLeast(0),
        )
        return sum
    }

    /** Many small apps added up can't have a choice of their own. */
    internal fun category(pkg: String, apps: Map<String, Category>): Category? = if (pkg == "other") null else apps[pkg]

    /** App time between two moments. A session doesn't say when in it an app was used, so each app counts by the session's share. */
    private fun phone(facts: DayFacts?, from: Long, to: Long, apps: Map<String, Category>): Ms {
        val sum = Ms()
        for (session in facts?.sessions.orEmpty()) {
            val length = session.to - session.from
            val overlap = overlap(Interval(session.from, session.to), from, to)
            if (length <= 0 || overlap <= 0) continue
            for (app in session.apps) sum.add(category(app.pkg, apps), app.ms * overlap / length)
        }
        return sum
    }

    private fun blockMs(block: Routine.Block, phone: Ms): Ms {
        val split = Ms(block.split.productive * MINUTE, block.split.personal * MINUTE, block.split.wasted * MINUTE)
        // A correction beats the app choices
        if (block.by == Routine.By.USER) return split
        val wanted = split.decided
        val room = (block.to - block.from - phone.decided).coerceAtLeast(0)
        val judged = if (wanted <= room) split else Ms(split.productive * room / wanted, split.personal * room / wanted, split.wasted * room / wanted)
        return Ms(
            phone.productive + judged.productive,
            phone.personal + judged.personal,
            phone.wasted + judged.wasted,
            (phone.depends - judged.decided).coerceAtLeast(0),
        )
    }
}
