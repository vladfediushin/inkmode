package app.inkmode.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import app.inkmode.model.Position
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "books", indices = [Index(value = ["sha256"], unique = true)])
internal data class BookEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val authors: List<String>,
    val language: String?,
    val format: BookFormat,
    val fileName: String,
    val fileSize: Long,
    /** Hex SHA-256 of the file content: the same book imported twice is found by it. */
    val sha256: String,
    val addedAt: Long,
    val lastOpenedAt: Long?,
    val position: Position,
    val progress: Float?,
)

@Dao
internal interface BookDao {

    /** Last opened first; books never opened go after them, newest first. */
    @Query("SELECT * FROM books ORDER BY lastOpenedAt IS NULL, lastOpenedAt DESC, addedAt DESC, id DESC")
    fun observeAll(): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE lastOpenedAt IS NOT NULL ORDER BY lastOpenedAt DESC, id DESC LIMIT 1")
    suspend fun current(): BookEntity?

    @Query("SELECT * FROM books WHERE id = :id")
    suspend fun get(id: Long): BookEntity?

    @Query("SELECT * FROM books WHERE sha256 = :sha256")
    suspend fun findBySha256(sha256: String): BookEntity?

    @Insert
    suspend fun insert(book: BookEntity): Long

    @Query("UPDATE books SET position = :position, progress = :progress WHERE id = :id")
    suspend fun updatePosition(id: Long, position: Position, progress: Float)

    /** A book that has been opened shows a percent, even before the first page turn. */
    @Query("UPDATE books SET title = :title WHERE id = :id")
    suspend fun updateTitle(id: Long, title: String)

    @Query("UPDATE books SET lastOpenedAt = :at, progress = COALESCE(progress, 0) WHERE id = :id")
    suspend fun markOpened(id: Long, at: Long)

    /** A write that changes nothing, so observers of the list see files that came back without a row change. */
    @Query("UPDATE books SET id = id WHERE id = :id")
    suspend fun touch(id: Long)

    @Query("DELETE FROM books WHERE id = :id")
    suspend fun delete(id: Long)
}

/** A place the reader marked in a book; removed with the book. */
@Entity(
    tableName = "bookmarks",
    foreignKeys = [ForeignKey(entity = BookEntity::class, parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("bookId")],
)
internal data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: Long,
    val position: Position,
    /** The first words at the mark, to recognise it in the list. */
    val snippet: String,
    val createdAt: Long,
)

@Dao
internal interface BookmarkDao {

    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId")
    fun observe(bookId: Long): Flow<List<BookmarkEntity>>

    @Insert
    suspend fun insert(bookmark: BookmarkEntity): Long

    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId")
    suspend fun list(bookId: Long): List<BookmarkEntity>

    @Query("UPDATE bookmarks SET position = :position WHERE id = :id")
    suspend fun updatePosition(id: Long, position: Position)

    @Query("DELETE FROM bookmarks WHERE id IN (:ids)")
    suspend fun delete(ids: List<Long>)
}

internal class Converters {
    @TypeConverter
    fun fromPosition(position: Position): String = position.serialize()

    @TypeConverter
    fun toPosition(value: String): Position = Position.parse(value) ?: Position.START

    /** One author per line; a line break inside a name would split it, so it becomes a space. */
    @TypeConverter
    fun fromAuthors(authors: List<String>): String = authors.joinToString("\n") { it.replace('\n', ' ') }

    @TypeConverter
    fun toAuthors(value: String): List<String> = if (value.isEmpty()) emptyList() else value.split('\n')
}

@Database(
    entities = [BookEntity::class, BookmarkEntity::class],
    version = 2,
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
@TypeConverters(Converters::class)
internal abstract class LibraryDatabase : RoomDatabase() {

    abstract fun books(): BookDao

    abstract fun bookmarks(): BookmarkDao

    companion object {
        const val NAME = "library.db"

        fun open(context: Context): LibraryDatabase =
            Room.databaseBuilder(context, LibraryDatabase::class.java, NAME).build()
    }
}
