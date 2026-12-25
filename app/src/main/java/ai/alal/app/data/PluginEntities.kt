package ai.alal.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * An installed plugin: its skills, commands and sub-agent definitions as text ([content], JSON).
 * Lives in the encrypted database. A plugin does nothing until [enabled].
 */
@Entity(tableName = "plugins", indices = [Index(value = ["name"], unique = true)])
data class PluginEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String,
    val version: String,
    val content: String,
    val enabled: Boolean,
    val builtIn: Boolean,
    val createdAt: Long
)

@Dao
interface PluginDao {
    @Query("SELECT * FROM plugins ORDER BY builtIn DESC, name")
    fun plugins(): Flow<List<PluginEntity>>

    @Query("SELECT * FROM plugins ORDER BY builtIn DESC, name")
    suspend fun allPlugins(): List<PluginEntity>

    @Insert
    suspend fun insertPlugin(plugin: PluginEntity): Long

    @Update
    suspend fun updatePlugin(plugin: PluginEntity)

    @Query("UPDATE plugins SET enabled = :enabled WHERE id = :id")
    suspend fun setPluginEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM plugins WHERE id = :id AND builtIn = 0")
    suspend fun deletePlugin(id: Long)
}
