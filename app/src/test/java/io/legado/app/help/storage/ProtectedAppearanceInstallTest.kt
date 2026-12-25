package io.legado.app.help.storage

import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProtectedAppearanceInstallTest {
    @get:Rule val temporary=TemporaryFolder()
    private val font get()=File("src/main/assets/font/number.ttf").readBytes()
    private val another get()=File("src/main/res/mipmap-hdpi/ic_launcher.png").readBytes()
    private val shared="shareReadConfig.json"
    private data class Fixture(val inner:File,val stage:File,val source:File,val managed:File,val receipts:File)
    private fun fixture()=Fixture(temporary.newFolder("inner").canonicalFile,temporary.newFolder("stage").canonicalFile,
        temporary.newFolder("source").canonicalFile,temporary.newFolder("managed").canonicalFile,
        File(temporary.newFolder("private").canonicalFile,ProtectedAppearanceInstall.RECEIPTS_DIRECTORY))
    private fun snap(textFont:String?=null)=ProtectedAppearanceRestore.Snapshot(linkedMapOf(
        "readConfig.json" to "[]","shareReadConfig.json" to if(textFont==null) "{}" else """{"textFont":"$textFont"}""",
        "epubReadConfig.json" to "[]","epubShareReadConfig.json" to "{}"),"[]",emptyMap<String,String>())
    private fun plan(f:Fixture, reuse:Boolean=false):ProtectedAppearanceRestore.Result.Prepared {
        val source=File(File(f.source,"font").apply{mkdir()},"asset.ttf").apply{writeBytes(font)}
        val src=snap(source.path)
        val export=ProtectedAppearanceAssets.exportForSdk(26,f.source,f.inner,src.layouts,src.themes,src.preferences,reserve=0)
        assertTrue(export is ProtectedAppearanceAssets.Result.Complete)
        if(reuse) File(File(f.managed,"font").apply{mkdir()},export.manifest.references.single().sha256+".ttf").writeBytes(font)
        return ProtectedAppearanceRestore.prepareForSdk(26,f.inner,f.stage,f.managed,src,snap(),reserve=0) as ProtectedAppearanceRestore.Result.Prepared
    }
    private fun generation()=UUID.randomUUID().toString()
    private suspend fun install(op:AppearanceRestoreOwnership.Operation,f:Fixture,g:String,p:ProtectedAppearanceRestore.Result.Prepared,
                                approved:Set<String> = setOf(shared),fresh:suspend()->ProtectedAppearanceRestore.Snapshot={snap()},
                                commit:suspend(List<ProtectedAppearanceRestore.Rewrite>)->Unit={},
                                cancel:()->Unit={}, renderer:(File,ProtectedAppearanceInstall.Asset)->Boolean={file,_->file.isFile},
                                sdk:Int=26)=ProtectedAppearanceInstall.installForSdk(sdk,op,g,f.receipts,f.managed,f.stage,p,
        approved,fresh,commit,cancel,renderer,reserve=0)

    @Test fun actualCreatedBytesAndReceiptProtectedThroughConfirmedValidation()=runBlocking {
        val f=fixture();val p=plan(f);val g=generation()
        val rewrite=p.rewrites.single();val dest=File(rewrite.replacementValue)
        var callbacks=0
        AppearanceRestoreOwnership.withOperation { op ->
            val out=install(op,f,g,p,commit={
                assertArrayEquals(font,dest.readBytes())
                assertTrue(ProtectedAppearanceInstall.protection(f.receipts).protects("font",dest.name))
                assertEquals(p.rewrites,it);callbacks++
            })
            assertTrue(out is ProtectedAppearanceInstall.Result.Applied)
            assertEquals(1,callbacks)
            assertTrue(ProtectedAppearanceInstall.markPendingForSdk(26,op,g))
            // Cleanup cannot run while active owner holds operation.
            var cleanupCalled=false
            AppearanceRestoreOwnership.cleanup(f.receipts){cleanupCalled=true}
            assertFalse(cleanupCalled)
            assertTrue(ProtectedAppearanceInstall.protection(f.receipts).protects("font",dest.name))
            ProtectedAppearanceInstall.releaseStableForSdk(26,op,f.receipts,generation())
            assertTrue(ProtectedAppearanceInstall.protection(f.receipts).protects("font",dest.name))
            ProtectedAppearanceInstall.releaseStableForSdk(26,op,f.receipts,g)
            assertFalse(ProtectedAppearanceInstall.protection(f.receipts).protects("font",dest.name))
            assertArrayEquals(font,dest.readBytes())
        }
    }

    @Test fun actualRollbackAfterCallbackFailureDeletesOnlyVerifiedCreatedFile()=runBlocking {
        val f=fixture();val p=plan(f);val g=generation()
        val dest=File(p.rewrites.single().replacementValue)
        val other=File(File(f.managed,"font").apply{mkdir()},"other.ttf").apply{writeBytes(another)}
        AppearanceRestoreOwnership.withOperation { op ->
            try { install(op,f,g,p,commit={error("actual config callback fault fixture")});fail("Expected fault") }
            catch(_:IllegalStateException){}
            assertArrayEquals(font,dest.readBytes())
            // Fixture's actual reference state is unchanged. Positive false only after modeled rollback.
            assertTrue(ProtectedAppearanceInstall.rollbackForSdk(26,op,g){false})
            assertFalse(dest.exists())
            assertArrayEquals(another,other.readBytes())
            assertFalse(ProtectedAppearanceInstall.protection(f.receipts).protects("font",dest.name))
        }
    }

    @Test fun ambiguousPartialFileAndRestartRetainedNoUnsafeDeletion()=runBlocking {
        val f=fixture();val p=plan(f);val g=generation()
        val dest=File(p.rewrites.single().replacementValue)
        AppearanceRestoreOwnership.withOperation { op ->
            try {
                install(op,f,g,p,cancel={if(dest.exists())throw CancellationException("after exclusive create")})
                fail("Expected cancellation")
            } catch(_:CancellationException){}
            assertTrue(dest.exists())
            assertTrue(ProtectedAppearanceInstall.protection(f.receipts).protects("font",dest.name))
            assertFalse(ProtectedAppearanceInstall.rollbackForSdk(26,op,g){false})
        }
        // New operation models loss of in-memory actual fileKey proof on process death.
        AppearanceRestoreOwnership.withOperation { op ->
            assertFalse(ProtectedAppearanceInstall.rollbackForSdk(26,op,g){false})
            ProtectedAppearanceInstall.releaseStableForSdk(26,op,f.receipts,g)
            assertTrue(ProtectedAppearanceInstall.protection(f.receipts).protects("font",dest.name))
            assertTrue(dest.exists())
        }
    }

    @Test fun sameBytesForeignReplacementAndUnknownReferencesNeverDeleted()=runBlocking {
        val f=fixture();val p=plan(f);val g=generation()
        val dest=File(p.rewrites.single().replacementValue)
        AppearanceRestoreOwnership.withOperation { op ->
            install(op,f,g,p)
            assertFalse(ProtectedAppearanceInstall.rollbackForSdk(26,op,g){null})
            val original=File(dest.parentFile,"original-owned.ttf")
            Files.move(dest.toPath(),original.toPath())
            dest.writeBytes(font)
            assertFalse(ProtectedAppearanceInstall.rollbackForSdk(26,op,g){false})
            assertArrayEquals(font,dest.readBytes())
            assertArrayEquals(font,original.readBytes())
        }
    }

    @Test fun reuseNoNewAssetAndStaleDestinationPrecheckPreservesOtherBytes()=runBlocking {
        val f=fixture();val p=plan(f,reuse=true);val g=generation()
        val dest=File(p.rewrites.single().replacementValue)
        assertTrue(p.rewrites.single().destination.reused)
        AppearanceRestoreOwnership.withOperation { op ->
            install(op,f,g,p)
            assertTrue(ProtectedAppearanceInstall.rollbackForSdk(26,op,g){false})
            assertArrayEquals(font,dest.readBytes())
        }
    }

    @Test fun noApprovalStaleSnapshotUnsupportedAndRendererRejectionNeverActivate()=runBlocking {
        val f=fixture();val p=plan(f);val g=generation()
        val dest=File(p.rewrites.single().replacementValue)
        AppearanceRestoreOwnership.withOperation { op ->
            assertTrue(install(op,f,g,p,approved=emptySet()) is ProtectedAppearanceInstall.Result.Pending)
            assertSame(ProtectedAppearanceInstall.Result.UnsupportedPlatform,install(op,f,g,p,sdk=24))
            assertSame(ProtectedAppearanceInstall.Result.UnsupportedPlatform,install(op,f,g,p,sdk=25))
            assertFalse(dest.exists())
            try {install(op,f,g,p,fresh={snap("manual.ttf")});fail("Expected stale CAS gate")}catch(_:IllegalStateException){}
            assertFalse(dest.exists())
            try {install(op,f,g,p,renderer={_,_->false},commit={fail("No activation without renderer")});fail("Expected renderer rejection")}
            catch(_:IllegalArgumentException){}
            assertTrue(dest.exists())
            assertTrue(ProtectedAppearanceInstall.rollbackForSdk(26,op,g){false})
            assertFalse(dest.exists())
        }
    }

    @Test fun realOwnerSerializesCleanupAndMalformedReceiptFailsClosed()=runBlocking {
        val f=fixture()
        val entered=CompletableDeferred<Unit>()
        val release=CompletableDeferred<Unit>()
        var nextEntered=false
        val first=launch { AppearanceRestoreOwnership.withOperation { entered.complete(Unit);release.await() } }
        entered.await()
        var cleanup=false
        AppearanceRestoreOwnership.cleanup(f.receipts){cleanup=true}
        assertFalse(cleanup)
        val next=launch { AppearanceRestoreOwnership.withOperation { nextEntered=true } }
        yield()
        assertFalse(nextEntered)
        release.complete(Unit)
        first.join();next.join()
        assertTrue(nextEntered)
        f.receipts.mkdir()
        File(f.receipts,generation()).mkdir() // crash before complete durable intent
        AppearanceRestoreOwnership.cleanup(f.receipts) { protection ->
            assertSame(ProtectedAppearanceInstall.Protection.Uncertain,protection)
            assertTrue(protection.protects("bg","any.png"))
        }
    }

    @Test fun actualDestinationRaceNeverOverwritesForeignFileAndNoFalseStable()=runBlocking {
        val f=fixture();val p=plan(f);val g=generation()
        val dest=File(p.rewrites.single().replacementValue)
        AppearanceRestoreOwnership.withOperation { op ->
            try {
                install(op,f,g,p,cancel={
                    if(File(File(f.receipts,g),"intent").isFile && !dest.exists()) {
                        dest.parentFile?.mkdirs()
                        dest.writeBytes(another)
                    }
                },commit={fail("No activation of conflicting destination")})
                fail("Expected actual CREATE_NEW conflict")
            } catch(_:IllegalStateException){}
            assertArrayEquals(another,dest.readBytes())
            assertTrue(ProtectedAppearanceInstall.rollbackForSdk(26,op,g){false})
            assertArrayEquals(another,dest.readBytes())
        }
        assertNull(ProtectedAppearanceInstall.confirmedStableGeneration(null,g)) // no eligible pending/expired
        assertNull(ProtectedAppearanceInstall.confirmedStableGeneration(g,null)) // crash/failed clear
        assertNull(ProtectedAppearanceInstall.confirmedStableGeneration(g,generation())) // changed owner
        assertEquals(g,ProtectedAppearanceInstall.confirmedStableGeneration(g,g))
    }

    @Test fun postJournalMarkerFaultRetainsProtectionAndNoFalseRelease()=runBlocking {
        val f=fixture();val p=plan(f);val g=generation()
        val dest=File(p.rewrites.single().replacementValue)
        AppearanceRestoreOwnership.withOperation { op ->
            install(op,f,g,p)
            File(File(f.receipts,g),"journal-pending").writeText("interrupted")
            assertFalse(ProtectedAppearanceInstall.markPendingForSdk(26,op,g))
            ProtectedAppearanceInstall.releaseStableForSdk(26,op,f.receipts,g)
            assertTrue(ProtectedAppearanceInstall.protection(f.receipts).protects("font",dest.name))
            assertArrayEquals(font,dest.readBytes())
        }
    }

    @Test fun ordinarySharedBackgroundNeverPublishedAndFontOnlyPlannerDoesNotStageIt()=runBlocking {
        val f=fixture()
        val image=File("src/main/res/mipmap-mdpi/ic_launcher.png").readBytes()
        File(File(f.source,"bg").apply{mkdir()},"asset.png").writeBytes(image)
        val fontFile=File(File(f.source,"font").apply{mkdir()},"voice.ttf").apply{writeBytes(font)}
        val src=ProtectedAppearanceRestore.Snapshot(snap().layouts + (shared to """{"bgType":2,"bgStr":"asset.png","textFont":"${fontFile.path}"}"""),"[]",emptyMap<String,String>())
        ProtectedAppearanceAssets.exportForSdk(26,f.source,f.inner,src.layouts,src.themes,src.preferences,reserve=0)
        val p=ProtectedAppearanceRestore.prepareForSdk(26,f.inner,f.stage,f.managed,src,snap(),reserve=0,
            sharedFontOwners=setOf(shared)) as ProtectedAppearanceRestore.Result.Prepared
        assertEquals(listOf("textFont"),p.rewrites.map{it.field})
        assertEquals(1,p.stagedSha256.size)
        assertEquals("bgStr",p.pending.single().source.field)
        AppearanceRestoreOwnership.withOperation { op ->
            val out=install(op,f,generation(),p,commit={ assertEquals(listOf("textFont"),it.map{r->r.field}) })
            assertTrue(out is ProtectedAppearanceInstall.Result.Applied)
            assertEquals(1,(out as ProtectedAppearanceInstall.Result.Applied).pending)
            assertFalse(File(f.managed,"bg").exists())
        }
    }

    @Test fun genericPreparedSharedBackgroundOnlyCannotBeActivatedEvenWithOwnerApproval()=runBlocking {
        val f=fixture()
        val image=File("src/main/res/mipmap-mdpi/ic_launcher.png").readBytes()
        File(File(f.source,"bg").apply{mkdir()},"asset.png").writeBytes(image)
        val src=ProtectedAppearanceRestore.Snapshot(snap().layouts + (shared to """{"bgType":2,"bgStr":"asset.png"}"""),"[]",emptyMap<String,String>())
        ProtectedAppearanceAssets.exportForSdk(26,f.source,f.inner,src.layouts,src.themes,src.preferences,reserve=0)
        val p=ProtectedAppearanceRestore.prepareForSdk(26,f.inner,f.stage,f.managed,src,snap(),reserve=0) as ProtectedAppearanceRestore.Result.Prepared
        assertEquals("bgStr",p.rewrites.single().field)
        AppearanceRestoreOwnership.withOperation { op ->
            val out=install(op,f,generation(),p,commit={fail("Inactive shared background must never activate")})
            assertEquals(ProtectedAppearanceInstall.Result.Pending(1),out)
            assertTrue(f.managed.list()!!.isEmpty())
        }
    }

    @Test fun ninePatchIdentifierExplicitlyPendingNoNormalPngRewrite() {
        val f=fixture()
        val image=File("src/main/res/mipmap-mdpi/ic_launcher.png").readBytes()
        File(File(f.source,"bg").apply{mkdir()},"actual.9.png").writeBytes(image)
        val src=ProtectedAppearanceRestore.Snapshot(snap().layouts + (shared to """{"bgType":2,"bgStr":"actual.9.png"}"""),"[]",emptyMap<String,String>())
        ProtectedAppearanceAssets.exportForSdk(26,f.source,f.inner,src.layouts,src.themes,src.preferences,reserve=0)
        val p=ProtectedAppearanceRestore.prepareForSdk(26,f.inner,f.stage,f.managed,src,snap(),reserve=0) as ProtectedAppearanceRestore.Result.Prepared
        assertTrue(p.rewrites.isEmpty())
        assertEquals(ProtectedAppearanceRestore.PendingReason.RENDERER_UNSUPPORTED,p.pending.single().reason)
        assertTrue(f.managed.list()!!.isEmpty())
    }
}
