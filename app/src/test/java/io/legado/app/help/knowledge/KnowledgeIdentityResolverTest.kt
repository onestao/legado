package io.legado.app.help.knowledge

import io.legado.app.data.entities.BookCharacter
import org.junit.Assert.*
import org.junit.Test

class KnowledgeIdentityResolverTest {
    private val e1 = KnowledgeEvidence(source="正文", chapter="1", excerpt="林舟是捕快，与赵宁相识")
    private val e2 = KnowledgeEvidence(source="正文", chapter="2", excerpt="林舟升任县尉，昔日捕快就是他")
    private fun role(id:String, name:String, identity:String="", evidence:KnowledgeEvidence=e1) =
        KnowledgeRole(externalId=id,name=name,identity=identity,evidence=listOf(evidence))
    private fun link(a:String,b:String,kind:String="same",verified:Boolean=true) =
        KnowledgeIdentityLink(from=a,to=b,kind=kind,evidence=listOf(e2),verified=verified)
    private fun draft(roles:List<KnowledgeRole>,links:List<KnowledgeIdentityLink> = emptyList(),
                      relations:List<KnowledgeRelation> = emptyList()) =
        KnowledgeDraft(roles=roles,identityLinks=links,relations=relations,analysisKind="chapter_ai")

    @Test fun verifiedSameAggregatesEvolvingIdentityAndRemapsEdges() {
        val source=draft(listOf(role("c1:a","林舟","捕快"),role("c2:a","林舟","县尉",e2),role("c1:b","赵宁")),
            listOf(link("c1:a","c2:a")),listOf(
                KnowledgeRelation("c1:a","c1:b","朋友",evidence=listOf(e1)),
                KnowledgeRelation("c2:a","c1:b","朋友",evidence=listOf(e2))))
        val result=KnowledgeIdentityResolver.resolve(source)
        val person=result.roles.single { it.name=="林舟" }
        assertEquals(2,result.roles.size)
        assertEquals("捕快；县尉",person.identity)
        assertEquals(listOf(e1,e2),person.evidence)
        assertEquals(person.externalId,result.relations.single().from)
        assertEquals(listOf(e1,e2),result.relations.single().evidence)
        assertEquals(result,KnowledgeIdentityResolver.resolve(result))
        val local=BookCharacter(id=1,bookUrl="book",name="林舟",identity="手工备注",speechRouteJson="manual-route")
        val noEvidence=KnowledgeRolePlanner.plan("book",result,listOf(local),emptyList())
        assertEquals(KnowledgeRolePlanner.Status.CONFLICT,noEvidence.roles.first().status)
        val p=KnowledgeRolePlanner.plan("book",result,listOf(local),emptyList(),
            confirmedEvidenceMatches=mapOf(person.externalId to setOf(local.id)))
        assertEquals(KnowledgeRolePlanner.Status.UNCHANGED,p.roles.first().status)
        assertEquals("手工备注",p.roles.first().proposed!!.identity)
        assertEquals("manual-route",p.roles.first().proposed!!.speechRouteJson)
        assertEquals(KnowledgeRolePlanner.Status.ADD,p.relations.single().status)
    }

    @Test fun sameNameWithoutVerifiedLinkFailsClosedAndSharedTitleDoesNotBind() {
        val result=KnowledgeIdentityResolver.resolve(draft(listOf(
            role("c1:a","李明"),role("c2:a","李明"),role("c3:b","老师")),
            listOf(link("c1:a","c2:a",verified=false))))
        assertEquals(3,result.roles.size)
        val p=KnowledgeRolePlanner.plan("book",result,emptyList(),emptyList())
        assertTrue(p.roles.all { it.status == KnowledgeRolePlanner.Status.CONFLICT })
    }

    @Test fun differentProhibitsTransitiveSameEvenWithDistinctNames() {
        val result=KnowledgeIdentityResolver.resolve(draft(listOf(role("a","甲"),role("b","乙"),role("c","丙")),
            listOf(link("a","b"),link("b","c"),link("a","c","different"))))
        assertEquals(3,result.roles.size)
        val p=KnowledgeRolePlanner.plan("book",result,emptyList(),emptyList())
        assertTrue(p.roles.all { it.status == KnowledgeRolePlanner.Status.CONFLICT })
    }

    @Test fun attestedAliasCanMatchLocalButUnverifiedAliasCannot() {
        val result=KnowledgeIdentityResolver.resolve(draft(listOf(
            role("a","林舟"),role("b","林子舟"),
            role("c","赵宁").copy(aliases=listOf("冒称"))),listOf(link("a","b"))))
        assertEquals(listOf("林子舟"),result.roles.first().aliases)
        assertTrue(result.roles.last().aliases.isEmpty())
        val p=KnowledgeRolePlanner.plan("book",result,listOf(BookCharacter(id=1,bookUrl="book",name="林子舟")),emptyList())
        assertEquals("local:1",p.roles.first().key)
    }
}
