package dev.gate.m3d
import androidx.compose.runtime.Composable
import androidx.compose.material3.Text
import androidx.room.*
import com.bumptech.glide.annotation.GlideModule
import com.bumptech.glide.module.AppGlideModule
import dev.chrisbanes.haze.HazeState
import com.kyant.backdrop.backdrops.LayerBackdrop
@Composable fun Gate() { Text("smoke") }
fun probe(h:HazeState,b:LayerBackdrop)=h to b
@Entity(tableName="gate_rows") data class Row(@PrimaryKey val id:Int)
@Dao interface RowDao { @Query("SELECT * FROM gate_rows") fun rows():List<Row> }
@Database(entities=[Row::class],version=1,exportSchema=false) abstract class Db:RoomDatabase(){abstract fun dao():RowDao}
@GlideModule class GateGlide:AppGlideModule()
