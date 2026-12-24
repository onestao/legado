package io.legado.app.help.knowledge

import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookCharacterRelation
import org.junit.Assert.*
import org.junit.Test

class KnowledgeRolePlannerTest {
    private fun role(id:Long,name:String,book:String="book") =
        BookCharacter(id=id,bookUrl=book,name=name,identity="manual",speechRouteJson="existing-route")

    @Test fun importsOnlyCurrentBookAndRetainsManualRouteAndFields() {
        val local=role(1,"甲")
        val draft=KnowledgeDraft(roles=listOf(KnowledgeRole("external","甲",identity="manual",description="新增简介"),
            KnowledgeRole("other","乙")))
        val p=KnowledgeRolePlanner.plan("book",draft,listOf(local,role(22,"乙","other")),emptyList())
        assertEquals(KnowledgeRolePlanner.Status.MERGE,p.roles[0].status)
        assertEquals("existing-route",p.roles[0].proposed!!.speechRouteJson)
        assertEquals("manual",p.roles[0].proposed!!.identity)
        assertEquals("新增简介",p.roles[0].proposed!!.biography)
        assertEquals(KnowledgeRolePlanner.Status.ADD,p.roles[1].status)
        assertEquals("book",p.roles[1].proposed!!.bookUrl)
    }

    @Test fun ambiguousAliasOrDuplicateSourceCannotCollapseDifferentPeople() {
        val local=listOf(role(1,"甲"),role(2,"乙"))
        val p=KnowledgeRolePlanner.plan("book",KnowledgeDraft(
            roles=listOf(KnowledgeRole(name="老师"),KnowledgeRole(name="丙",aliases=listOf("某人")),
                KnowledgeRole(name="丁",aliases=listOf("某人"))),
            relations=listOf(KnowledgeRelation("某人","甲","认识"))),local,emptyList(),
            confirmedAliases=mapOf(1L to listOf("老师"),2L to listOf("老师")))
        assertEquals(KnowledgeRolePlanner.Status.CONFLICT,p.roles[0].status)
        assertEquals(setOf(1L,2L),p.roles[0].candidateIds.toSet())
        assertEquals(KnowledgeRolePlanner.Status.UNRESOLVED,p.relations[0].status)
    }

    @Test fun noUnknownEndpointOrDuplicateEdgeAndConflictingFieldNotOverwritten() {
        val local=listOf(role(1,"甲"),role(2,"乙"))
        val edge=BookCharacterRelation(id=9,bookUrl="book",fromCharacterId=1,toCharacterId=2,relationName="朋友")
        val p=KnowledgeRolePlanner.plan("book",KnowledgeDraft(
            roles=listOf(KnowledgeRole(name="甲",identity="不同身份")),
            relations=listOf(KnowledgeRelation("乙","陌生人","朋友"))),local,listOf(edge))
        assertEquals(KnowledgeRolePlanner.Status.CONFLICT,p.roles[0].status)
        assertEquals("manual",p.roles[0].proposed!!.identity)
        assertEquals(KnowledgeRolePlanner.Status.UNRESOLVED,p.relations[0].status)
        val e=KnowledgeRelation("甲","乙","朋友")
        val q=KnowledgeRolePlanner.plan("book",KnowledgeDraft(relations=listOf(e,e)),local,listOf(edge))
        assertTrue(q.relations.all { it.status == KnowledgeRolePlanner.Status.UNCHANGED })
    }

    @Test fun bookMismatchRequiresExplicitConfirmation() {
        val draft=KnowledgeDraft(book=KnowledgeBook(title="另一本"),roles=listOf(KnowledgeRole(name="甲")))
        val p=KnowledgeRolePlanner.plan("book",draft,emptyList(),emptyList(),targetBook=KnowledgeBook(title="本书"))
        assertEquals(KnowledgeRolePlanner.Status.CONFLICT,p.roles.single().status)
    }
}
