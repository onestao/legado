package io.legado.app.help.readaloud.speech

import android.app.Application
import androidx.room.Room
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.ReadAloudSpeakerGroup
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BookScopedCastingTest {
    private fun voice(id: String, tone: String = "same", name: String = "同名") =
        SpeechRoute(engineType = "http", engineValue = id, toneID = tone, speakerName = name)
    private fun group(name: String, gender: String, vararg voices: SpeechRoute, enabled: Boolean = true) =
        ManagedSpeechVoiceGroup(ReadAloudSpeakerGroup(name = name, castingGender = gender, enabled = enabled),
            emptyList(), voices.toList())
    private fun role(name: String, book: String = "a", age: String = "青年") =
        BookCharacter(bookUrl = book, name = name, gender = "male", attributes = "年龄：$age")

    @Test fun realRoomFreshRoleTransactionsUseAllBookOccupancyAndKeepOldBindings() {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val dao = db.bookCharacterDao
            val first = voice("11")
            val second = voice("12")
            val third = voice("13")
            val groups = listOf(group("微软男", "male", first),
                group("大模型男", "male", second, third), group("重复成员男", "male", first),
                group("女声", "female", voice("14")), group("禁用男", "male", voice("15"), enabled = false),
                group("老年男", "male", voice("16")))
            val manual = role("手动").copy(speechRouteJson = first.copy(source = SpeechRoute.SOURCE_MANUAL).toJson())
            val old = role("未知旧绑").copy(speechRouteJson = "legacy unknown format")
            dao.insertCharacter(manual); dao.insertCharacter(old)
            fun cast(name: String, book: String = "a"): SpeechRoute = db.runInTransaction(Callable {
                val profile = role(name, book)
                val route = SpeechVoiceAssigner.selectRoute(profile, groups, dao.characters(book))
                dao.insertCharacter(profile.copy(speechRouteJson = route.toJson(),autoCreated = true))
                route
            })
            val a = cast("甲")
            val b = cast("乙")
            assertEquals(setOf("12","13"), setOf(a.engineValue,b.engineValue))
            assertNotEquals(a.engineValue,b.engineValue)
            repeat(5) { cast("角色$it") }
            val used = dao.characters("a").map { SpeechRoute.fromJson(it.speechRouteJson) }
                .filter { it.isConfigured }.groupingBy { it.engineValue }.eachCount()
            assertEquals(setOf("11","12","13"),used.keys)
            assertTrue(used.values.maxOrNull()!! - used.values.minOrNull()!! <= 1)
            assertEquals(manual.speechRouteJson,dao.getCharacter("a","手动")!!.speechRouteJson)
            assertEquals(old.speechRouteJson,dao.getCharacter("a","未知旧绑")!!.speechRouteJson)
            val freshOther = role("异书", "b")
            val expected = SpeechVoiceAssigner.selectRoute(freshOther, groups)
            assertEquals(expected.engineValue,cast("异书","b").engineValue)
        } finally { db.close() }
    }

    @Test fun twoConcurrentWritersReadOccupancyInsideTheRoomTransaction() {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        val executor = Executors.newFixedThreadPool(2)
        try {
            val ready = CountDownLatch(2)
            val start = CountDownLatch(1)
            val groups = listOf(group("男声","male",voice("1"),voice("2")))
            val futures = listOf("alpha","beta").map { name ->
                executor.submit(Callable {
                    ready.countDown()
                    check(start.await(5, TimeUnit.SECONDS))
                    db.runInTransaction(Callable {
                        val row = role(name)
                        val route = SpeechVoiceAssigner.selectRoute(row,groups,db.bookCharacterDao.characters("a"))
                        db.bookCharacterDao.insertCharacter(row.copy(speechRouteJson=route.toJson()))
                        route.engineValue
                    })
                })
            }
            assertTrue(ready.await(5,TimeUnit.SECONDS))
            start.countDown()
            assertEquals(setOf("1","2"), futures.map { it.get(10,TimeUnit.SECONDS) }.toSet())
            assertEquals(2,db.bookCharacterDao.characters("a").size)
        } finally {
            executor.shutdownNow()
            db.close()
        }
    }

    @Test fun exactAgeBeforeAvailabilityAndNoCrossGenderOrContraryAge() {
        val young = voice("1")
        val generic = voice("2")
        val old = voice("3")
        val female = voice("4")
        val profile = role("青年").copy(biography = "帮助一个孩子和老年人")
        val existing = role("已绑定").copy(speechRouteJson = young.toJson())
        val groups = listOf(group("青年男","male",young), group("男","male",generic),
            group("老年男","male",old),group("青年女","female",female))
        assertEquals("1",SpeechVoiceAssigner.selectRoute(profile,groups,listOf(existing)).engineValue)
        assertEquals("2",SpeechVoiceAssigner.selectRoute(profile,groups.drop(1)).engineValue)
        assertFalse(SpeechVoiceAssigner.selectRoute(profile,groups.drop(2)).isConfigured)
    }

    @Test fun previewOccupancyIncludesManualRowsAndOnlySelectedEntriesReserve() {
        val voices = listOf(voice("1"),voice("2"))
        val groups = listOf(group("男声","male",*voices.toTypedArray()))
        val manual = role("manual").copy(id = 1,speechRouteJson = voices[0].toJson())
        val blank = role("blank").copy(id = 2,autoCreated = true)
        val later = role("later").copy(id = 3,autoCreated = true)
        val occupied = mutableListOf(manual)
        var reservations = 0
        val rev = CharacterCastingBatch.occupancyFingerprint(listOf(manual,blank,later))
        val plan = CharacterCastingBatch.plan("a",listOf(blank,later),1,rev,onSelected={ row,route ->
            reservations++; occupied += row.copy(speechRouteJson=route.toJson())
        }) { row -> SpeechVoiceAssigner.selectRoute(row,groups,occupied) }
        assertEquals(1,reservations)
        assertEquals("2",plan.entries.single().route.engineValue)
        assertEquals(1,plan.remaining)
        val changed = manual.copy(speechRouteJson=voices[1].toJson())
        val newRevision = CharacterCastingBatch.occupancyFingerprint(listOf(changed,blank,later))
        assertNotEquals(rev,newRevision)
        val newer = CharacterCastingBatch.plan("a",listOf(blank,later),1,newRevision) { row ->
            SpeechVoiceAssigner.selectRoute(row,groups,listOf(changed))
        }
        assertNotEquals(plan.token,newer.token)
        // Explicitly reassign oneself does not reserve the character's own previous voice.
        assertEquals(SpeechVoiceAssigner.selectRoute(manual,groups).engineValue,
            SpeechVoiceAssigner.selectRoute(manual,groups,listOf(manual)).engineValue)
    }

    @Test fun exactStableIdAndNamedDefaultDistinguishVoicesButNotRename() {
        val a = voice("1")
        assertEquals(SpeechVoiceAssigner.stableRouteKey(a),SpeechVoiceAssigner.stableRouteKey(a.copy(speakerName="新名")))
        assertNotEquals(SpeechVoiceAssigner.stableRouteKey(a),SpeechVoiceAssigner.stableRouteKey(voice("2")))
        val blank = a.copy(toneID="")
        assertNotEquals(SpeechVoiceAssigner.stableRouteKey(blank),SpeechVoiceAssigner.stableRouteKey(blank.copy(speakerName="另一音色")))
    }
}
