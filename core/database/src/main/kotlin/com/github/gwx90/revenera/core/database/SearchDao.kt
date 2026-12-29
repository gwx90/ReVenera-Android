package com.github.gwx90.revenera.core.database

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import com.github.gwx90.revenera.core.common.text.OpenCcConverter
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Entity(tableName = "search_docs", indices = [Index("kind", "source", "comic", "folder", unique = true)])
data class SearchDocument(
    @PrimaryKey(autoGenerate = true) val id: Long,
    val kind: String,
    val source: String,
    val comic: String,
    val folder: String,
)

@Fts4
@Entity(tableName = "search_fts")
data class SearchFts(val tokens: String)

@Dao
interface SearchDao {
    @Query(
        "SELECT d.* FROM search_docs d JOIN search_fts ON search_fts.rowid = d.id " +
            "WHERE search_fts MATCH :phrase AND (:kind IS NULL OR d.kind = :kind) ORDER BY d.id LIMIT :limit",
    )
    suspend fun match(phrase: String, kind: String?, limit: Int): List<SearchDocument>
}

/** kind is the source table name. One hex token per code point preserves infix and literal punctuation. */
class LibrarySearch @Inject constructor(
    private val database: ReVeneraDatabase,
    private val converter: dagger.Lazy<OpenCcConverter>,
) {
    suspend fun search(text: String, kind: String? = null, limit: Int = 100) = withContext(Dispatchers.IO) {
        if (text.isBlank() || limit <= 0) return@withContext emptyList<SearchDocument>()
        val normalized = converter.get().normalizeSearch(text.trim())
        val phrase = normalized.codePoints().toArray().joinToString(" ", "\"", "\"") {
            (if (it in 65..90) it + 32 else it).toString(16)
        }
        database.searchDao().match(phrase, kind, limit)
    }
}
