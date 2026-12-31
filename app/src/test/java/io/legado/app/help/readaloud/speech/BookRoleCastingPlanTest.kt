package io.legado.app.help.readaloud.speech

import android.app.Application
import io.legado.app.data.entities.BookCharacter
import io.legado.app.help.knowledge.KnowledgeCastingCatalogScope
import io.legado.app.help.knowledge.KnowledgeCastingGroup
import io.legado.app.help.knowledge.KnowledgeCastingMode
import io.legado.app.help.knowledge.KnowledgeLocalVoice
import io.legado.app.help.knowledge.KnowledgeVoiceAssignment
import io.legado.app.help.knowledge.KnowledgeVoiceCatalog
import io.legado.app.help.knowledge.KnowledgeVoiceHint
import io.legado.app.help.knowledge.KnowledgeVoiceWorkflow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BookRoleCastingPlanTest {
    private val book = "offline-fixture-book"
    private fun row(id: Long, name: String = "role$id", gender: String = "male") =
        BookCharacter(id=id,bookUrl=book,name=name,gender=gender,entityUuid=id.toString().padStart(32,'0'))

    private fun voice(instance: String, name: String, tone: String = "tone",
                      groups: List<KnowledgeCastingGroup> = emptyList(), available: Boolean = true): KnowledgeVoiceCatalog.Entry {
        val option = SpeechVoiceOption("fixture:$instance:$name",SpeechRoute.ENGINE_HTTP,instance,
            "Fixture",name,tone,explicitSpeaker=tone.isNotBlank())
        val route = option.toRoute()
        val key = SpeechVoiceGroupRepository.optionKey(option)
        return KnowledgeVoiceCatalog.Entry(KnowledgeLocalVoice(key,
            KnowledgeVoiceHint(engine="fixture",voiceId=tone,displayName=name),
            gender="male",available=available,enabledGroups=groups,
            physicalAllocationId=KnowledgeVoiceCatalog.physicalAllocationId(route)),option,route)
    }

    @Test fun ungroupedDefaultReservesWholeBookAndNeverTouchesProtectedOrUntargetedRoles() {
        val occupied = voice("1","occupied")
        val free = voice("2","ungrouped")
        val manual = row(1).withManualVoiceRoute(occupied.route.toJson())
        val manualDefault = row(2).withManualVoiceRoute("")
        val unknown = row(3).copy(speechRouteJson="unrecognized old binding")
        val invalidIdentity = row(4).copy(entityUuid="")
        val target = row(5)
        val untargeted = row(6)
        val roles = listOf(manual,manualDefault,unknown,invalidIdentity,target,untargeted)
        val catalog = listOf(occupied,free)
        val result = BookRoleCastingPlan.fill(book,roles,setOf("1","2","3","4","5"),catalog,emptyMap())
        assertEquals(listOf(target.id),result.assignments.map { it.row.id })
        assertEquals(free.route.copy(source=SpeechRoute.SOURCE_AUTO),result.assignments.single().route)
        assertEquals(listOf(manual.speechRouteJson,"","unrecognized old binding","","",""),
            roles.map { it.speechRouteJson })
        assertEquals(listOf(target.id),result.plan.changed.map { it.roleKey.toLong() })
    }

    @Test fun groupPriorityIsNotScopeAndPhysicalAliasExclusionCannotWidenGroupOnly() {
        val group=KnowledgeCastingGroup("9","Preferred","male")
        val aliasA=voice("10","A","",listOf(group))
        val aliasB=voice("10","B","",listOf(group))
        val free=voice("11","Ungrouped")
        val unavailable=voice("12","Unavailable","tone",listOf(group),false)
        val catalog=listOf(aliasA,aliasB,free,unavailable)
        val role=row(1)
        val priority=BookRoleCastingPlan.Request(selectedGroupIds=setOf("9"),preferSelectedGroups=true)
        fun plan(req:BookRoleCastingPlan.Request) = BookRoleCastingPlan.fill(book,listOf(role),setOf("1"),
            catalog,emptyMap(),BookRoleCastingPlan.options(catalog,req))
        assertEquals("10",plan(priority).assignments.single().route.engineValue)
        val excluded=priority.copy(excludedVoiceKeys=setOf(aliasA.voice.key))
        assertEquals("11",plan(excluded).assignments.single().route.engineValue)
        assertTrue(plan(excluded.copy(selectedGroupsOnly=true)).assignments.isEmpty())
        assertEquals(KnowledgeCastingCatalogScope.SELECTED_GROUPS_ONLY,
            BookRoleCastingPlan.options(catalog,BookRoleCastingPlan.Request(selectedGroupsOnly=true)).catalogScope)
        assertTrue(plan(BookRoleCastingPlan.Request(selectedGroupsOnly=true)).assignments.isEmpty())
        assertTrue(runCatching { plan(priority.copy(selectedGroupIds=setOf("not-present"))) }.isFailure)
        assertTrue(runCatching { plan(priority.copy(excludedVoiceKeys=setOf("unknown"))) }.isFailure)
    }

    @Test fun reuseIsOptInAndSameUiInputsProduceSameWholeBookPlan() {
        val first=voice("21","First")
        val second=voice("22","Second")
        val held=row(1).copy(speechRouteJson=first.route.copy(source=SpeechRoute.SOURCE_AUTO).toJson())
        val target=row(2)
        val another=row(3)
        val roles=listOf(held,target,another)
        val catalog=listOf(first,second)
        val options=BookRoleCastingPlan.options(catalog)
        val shared=BookRoleCastingPlan.fill(book,roles,roles.map(BookRoleCastingPlan::roleKey).toSet(),
            catalog,emptyMap(),options)
        val uiInputs=roles.map {
            val access=KnowledgeVoiceWorkflow.castAccess(it,it.id==1L,KnowledgeCastingMode.FILL_BLANKS)
            BookRoleCastingPlan.input(it,null,access.editable,access.label)
        }
        assertEquals(KnowledgeVoiceAssignment.plan(uiInputs,catalog.map { it.voice },options),shared.plan)
        assertEquals(1,shared.assignments.size)
        val reuse=BookRoleCastingPlan.fill(book,roles,roles.map(BookRoleCastingPlan::roleKey).toSet(),
            catalog,emptyMap(),BookRoleCastingPlan.options(catalog,BookRoleCastingPlan.Request(allowReuse=true)))
        assertEquals(2,reuse.assignments.size)
        assertEquals(shared,BookRoleCastingPlan.fill(book,roles,roles.map(BookRoleCastingPlan::roleKey).toSet(),catalog.reversed(),emptyMap(),options))
    }

    @Test fun draftKeysIndependentAndNeverInventPersistedIdentityOrCrossBookScope() {
        val a=BookCharacter(bookUrl=book,name="draft A",gender="male")
        val b=a.copy(name="draft B")
        val catalog=listOf(voice("31","One"),voice("32","Two"))
        val keys=listOf(a,b).map(BookRoleCastingPlan::roleKey).toSet()
        assertEquals(2,keys.size)
        val result=BookRoleCastingPlan.fill(book,listOf(a,b),keys,catalog,emptyMap(),allowDrafts=true)
        assertEquals(2,result.assignments.size)
        assertTrue(result.assignments.all { it.row.id==0L && it.row.entityUuid.isBlank() })
        assertTrue(a.speechRouteJson.isBlank() && b.speechRouteJson.isBlank())
        assertTrue(runCatching { BookRoleCastingPlan.fill(book,listOf(a,b),keys,catalog,emptyMap()) }.isFailure)
        assertTrue(runCatching { BookRoleCastingPlan.fill(book,listOf(a.copy(entityUuid="1".padStart(32,'0')),b),
            keys,catalog,emptyMap(),allowDrafts=true) }.isFailure)
        assertTrue(runCatching { BookRoleCastingPlan.fill(book,listOf(a,b.copy(bookUrl="other")),keys,catalog,emptyMap(),allowDrafts=true) }.isFailure)
    }

    @Test fun pluginSourcePlaceholderIsNotAVoiceButConcreteBuiltinIsAdmitted() {
        fun plugin(name:String,tone:String,explicit:Boolean):KnowledgeVoiceCatalog.Entry {
            val option=SpeechVoiceOption("fixture:$name",SpeechRoute.ENGINE_PLUGIN,"preset-fixture",
                "Fixture plugin",name,tone,explicitSpeaker=explicit)
            val route=option.toRoute()
            return KnowledgeVoiceCatalog.Entry(KnowledgeLocalVoice(SpeechVoiceGroupRepository.optionKey(option),
                KnowledgeVoiceHint(engine="fixture",voiceId=tone,displayName=name),gender="male",
                physicalAllocationId=KnowledgeVoiceCatalog.physicalAllocationId(route)),option,route)
        }
        val placeholder=plugin("source without voices","",false)
        val builtin=plugin("concrete built-in","speaker-1",true)
        val missingReference=row(1).copy(speechRouteJson=placeholder.route.toJson())
        val target=row(2)
        val roles=listOf(missingReference,target)
        val empty=BookRoleCastingPlan.fill(book,roles,setOf("1","2"),listOf(placeholder),emptyMap())
        assertTrue(empty.assignments.isEmpty())
        val full=BookRoleCastingPlan.fill(book,roles,setOf("1","2"),listOf(placeholder,builtin),emptyMap())
        assertEquals(listOf(target.id),full.assignments.map { it.row.id })
        assertEquals("speaker-1",full.assignments.single().route.toneID)
        assertEquals(placeholder.route.toJson(),missingReference.speechRouteJson)
        assertFalse(BookRoleCastingPlan.isAdmittedVoice(placeholder))
        assertTrue(BookRoleCastingPlan.isAdmittedVoice(builtin))

        val httpDefault=voice("13","HTTP actual default","")
        val systemOption=SpeechVoiceOption("system:default",SpeechRoute.ENGINE_SYSTEM,"",
            "System","System default")
        val systemRoute=systemOption.toRoute()
        val systemDefault=KnowledgeVoiceCatalog.Entry(KnowledgeLocalVoice(
            SpeechVoiceGroupRepository.optionKey(systemOption),KnowledgeVoiceHint(engine="system"),
            physicalAllocationId=KnowledgeVoiceCatalog.physicalAllocationId(systemRoute)),systemOption,systemRoute)
        val observed=listOf(placeholder,builtin,httpDefault,systemDefault)
        val fullGuardKeys=observed.map { it.voice.key }.toSet()
        val effective=BookRoleCastingPlan.projectGuarded(observed,fullGuardKeys)
        assertEquals(fullGuardKeys,effective.map { it.voice.key }.toSet())
        assertEquals(setOf(builtin.voice.key,httpDefault.voice.key,systemDefault.voice.key),
            effective.filter { it.voice.available }.map { it.voice.key }.toSet())
        assertTrue(runCatching { BookRoleCastingPlan.projectGuarded(observed,fullGuardKeys+"missing") }.isFailure)
    }

    @Test fun unavailableGuardedPoolFailsClosedWithoutDiscovery() {
        val failure=runCatching { BookRoleCastingPlan.authorizedPool("never-opened-fixture-book") }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(BookRoleCastingPlan.HOLD_MESSAGE,failure!!.message)
    }
}
