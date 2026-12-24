package dev.clockit.app.data

import dev.clockit.core.Category
import dev.clockit.core.ToServer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * What the owner says each app counts as. The phone's list works without a server. With one, the server's list takes
 * its place, once it has got the choices that were made here before.
 */
class AppChoices(history: HistoryDb, private val store: Store, private val name: (String) -> String) {
    private val dao = history.dao()
    private val lock = Mutex()

    val flow: Flow<Map<String, Category>> = dao.appCategoriesFlow().map(::read).distinctUntilChanged()
    suspend fun all(): Map<String, Category> = read(dao.appCategories())

    private fun read(records: List<AppCategory>): Map<String, Category> =
        records.mapNotNull { record -> category(record.category)?.let { record.pkg to it } }.toMap()

    /** Null means that it depends. */
    suspend fun set(pkg: String, name: String, category: Category?) = lock.withLock {
        // Many small apps added up can't count as one thing.
        if (pkg == OTHER) return@withLock
        store.queueAppCategory(pkg, name, category)
        if (category == null) dao.deleteAppCategory(pkg) else dao.putAppCategories(listOf(AppCategory(pkg, category.name.lowercase())))
    }

    /** The server's list. The first one after pairing doesn't have the phone's choices yet, so they're added to it, and win. */
    suspend fun received(theirs: Map<String, Category>) = lock.withLock {
        var list = theirs
        if (!store.appCategoriesShared()) {
            val mine = all()
            val waiting = store.waitingAppCategories().mapNotNull(::pkg).toSet()
            for ((pkg, category) in mine) if (theirs[pkg] != category && pkg !in waiting) store.queueAppCategory(pkg, name(pkg), category)
            store.setAppCategoriesShared(true)
            list = theirs + mine
        }
        val all = lay(list, store.waitingAppCategories())
        dao.replaceAppCategories(all.map { (pkg, category) -> AppCategory(pkg, category.name.lowercase()) })
    }

    /** The server is too old to keep choices. They stay here, and it gets them all when it has been updated. */
    suspend fun refused(op: ToServer.Op?, error: String?) {
        if (op?.op == Store.APP_CATEGORY && error == "unknown_op") store.setAppCategoriesShared(false)
    }

    private fun lay(list: Map<String, Category>, waiting: List<ToServer.Op>): Map<String, Category> = waiting.fold(list) { now, op ->
        val pkg = pkg(op) ?: return@fold now
        val category = category(op.data["category"]?.jsonPrimitive?.contentOrNull)
        if (category == null) now - pkg else now + (pkg to category)
    }

    private fun pkg(op: ToServer.Op): String? = op.data["pkg"]?.jsonPrimitive?.contentOrNull
    private fun category(name: String?): Category? = Category.entries.find { it.name.lowercase() == name }

    private companion object { const val OTHER = "other" }
}
