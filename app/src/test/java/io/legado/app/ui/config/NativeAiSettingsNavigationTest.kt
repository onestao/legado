package io.legado.app.ui.config

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.graphics.ColorUtils
import androidx.fragment.app.DialogFragment
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.ui.config.compose.SettingPageSpec
import io.legado.app.ui.config.compose.compactSettingEntries
import io.legado.app.ui.config.compose.findSettingTargetIndex
import io.legado.app.ui.main.ai.AiMcpServerConfig
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiProviderConfig
import io.legado.app.ui.main.ai.AiSkillConfig
import io.legado.app.ui.widget.compose.ComposeChoiceListDialog
import io.legado.app.ui.widget.compose.ComposeConfirmDialog
import io.legado.app.ui.widget.compose.ComposeTextFormDialog
import io.legado.app.ui.widget.compose.ComposeTextInputDialog
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.xmlpull.v1.XmlPullParser
import splitties.init.injectAsAppCtx
import java.io.File
import java.time.Duration

/** Actual ConfigActivity, real setting rows, direct native modal and persistent AppConfig.
 * Only synthetic fixture objects; no requests to MCP, providers or search engines. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], application=Application::class, manifest=Config.NONE, qualifiers="zh-rCN-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAiSettingsNavigationTest {
    @Test fun materialLightActualHierarchyAndRouting() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE,false,390,844,10)
    @Test fun miuixLightActualHierarchyAndRouting() = verify(UiDesignEngine.MIUIX,false,390,844,10)
    @Config(qualifiers="zh-rCN-w280dp-h720dp-night-mdpi")
    @Test fun materialDarkNarrowActualManagement() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE,true,280,720,14)
    @Config(qualifiers="zh-rCN-w280dp-h720dp-night-mdpi")
    @Test fun miuixDarkNarrowActualManagement() = verify(UiDesignEngine.MIUIX,true,280,720,14)

    private fun verify(engine:UiDesignEngine, dark:Boolean, width:Int, height:Int, scale:Int) {
        assertEquals("Dedicated native resources required","true",System.getProperty("native.qa.resources.enabled"))
        val app=RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty()) info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        assertTrue(!app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        assertEquals("各功能模型",app.getString(R.string.ai_nav_feature_models))
        val prefs=app.defaultSharedPreferences
        // Robolectric synthetic preference storage, not user data.
        val saved=prefs.all
        val oldThemeMode=AppConfig.themeMode; val oldInk=AppConfig.isEInkMode
        val mode=if(dark)"2" else "1"
        prefs.edit().clear().putString(PreferKey.themeMode,mode).commit()
        AppConfig.themeMode=mode;AppConfig.isEInkMode=false
        UiDesignPreferences.write(app,UiDesignSettings(engine=engine,colorMode=UiDesignColorMode.SEED,
            seedArgb=0xff983b42.toInt(),uiFontScale=scale,glass=false))
        AppConfig.aiProviderList=listOf(AiProviderConfig("a","FixtureA","https://a.invalid/v1"),
            AiProviderConfig("b","FixtureB","https://b.invalid/v1"))
        AppConfig.aiModelConfigList=listOf(AiModelConfig("a1","a","alpha"),AiModelConfig("b1","b","beta"))
        assertTrue(AppConfig.setDefaultAiProvider("a","a1"))
        AppConfig.aiAskModelId=null
        AppConfig.aiSummaryModelId="b1"
        AppConfig.aiReadAloudRoleModelId="a1"
        AppConfig.aiMcpServerList=listOf(AiMcpServerConfig("m1","Fixture MCP","https://mcp.invalid",enabled=false),
            AiMcpServerConfig("m2","Fixture MCP","https://other.invalid",enabled=false))
        AppConfig.aiSkillList=listOf(AiSkillConfig("s1","Fixture skill",content="synthetic",enabled=false),
            AiSkillConfig("s2","Fixture skill",content="other",enabled=false))
        AppConfig.aiFreeSearchEnabled=false
        AppConfig.aiTavilyEnabled=false
        AppConfig.aiTavilyApiKey="fixture-only-not-real-key"
        val frame=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(frame)
        val previews=File(System.getProperty("native.qa.preview.dir") ?: "build/reports/native-ai-settings").apply{mkdirs()}
        var pending=false
        val observedKeys=mutableSetOf<String>()

        fun checkpoint(label:String) {
            println("AI-SETTINGS-NATIVE $engine dark=$dark width=$width $label")
            System.out.flush()
        }
        fun fragment(activity:ConfigActivity)=activity.supportFragmentManager.findFragmentByTag(ConfigTag.AI_CONFIG) as? AiConfigFragment
        fun content(activity:ConfigActivity)=activity.findViewById<View>(R.id.settings_fullpage_content_compose)
        fun page(activity:ConfigActivity):SettingPageSpec {
            val f=checkNotNull(fragment(activity))
            return f.javaClass.getDeclaredMethod("buildPageSpec").apply{isAccessible=true}.invoke(f) as SettingPageSpec
        }
        fun dialogs(activity:ConfigActivity)=fragment(activity)?.childFragmentManager?.fragments
            ?.filterIsInstance<DialogFragment>().orEmpty()
        fun dialog(activity:ConfigActivity)=dialogs(activity).lastOrNull{it.dialog?.isShowing==true}
        fun dialogView(activity:ConfigActivity)=dialog(activity)?.dialog?.window?.decorView?.takeIf(View::isAttachedToWindow)
        fun popupViews():List<View> {
            val cls=Class.forName("android.view.WindowManagerGlobal")
            val global=cls.getMethod("getInstance").invoke(null)
            return (cls.getDeclaredField("mViews").apply{isAccessible=true}.get(global) as List<*>).filterIsInstance<View>()
                .filter { it.isAttachedToWindow && it.javaClass.name=="androidx.compose.ui.window.PopupLayout" }
        }
        fun draw(view:View) {
            if(view.width>0 && view.height>0&&view.isAttachedToWindow) {
                frame.eraseColor(Color.TRANSPARENT);view.draw(canvas)
            }
        }
        fun pump(activity:ConfigActivity, iteration:Int) {
            Snapshot.sendApplyNotifications()
            val looper=shadowOf(Looper.getMainLooper())
            if(pending||dialogView(activity)!=null||popupViews().isNotEmpty()) looper.runOneTask()
            else looper.idleFor(Duration.ofMillis(16))
            activity.supportFragmentManager.executePendingTransactions()
            fragment(activity)?.childFragmentManager?.executePendingTransactions()
            val root=activity.window.decorView
            root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
            root.layout(0,0,width,height)
            if(iteration%8==0) draw(root)
            dialogView(activity)?.let{view->
                val requested=dialog(activity)?.dialog?.window?.attributes?.width ?: -1
                val w=if(requested>0)requested.coerceAtMost(width) else (width*.88f).toInt()
                view.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height-40,View.MeasureSpec.AT_MOST))
                view.layout(0,0,view.measuredWidth,view.measuredHeight)
                if(iteration%8==0)draw(view)
            }
            if(iteration%8==0)popupViews().forEach(::draw)
            Snapshot.sendApplyNotifications()
        }
        fun nodes(view:View?,merged:Boolean=true)=view?.let(::roots).orEmpty()
            .flatMap{it.semanticsOwner.getAllSemanticsNodes(merged)}
        fun text(n:SemanticsNode)=n.config.getOrNull(SemanticsProperties.Text).orEmpty().map{it.text}
        fun action(view:View?,label:String)=nodes(view).firstOrNull{
            label in text(it)&&SemanticsActions.OnClick in it.config && it.boundsInRoot.height>0f
        }
        fun await(activity:ConfigActivity,label:String,condition:()->Boolean) {
            checkpoint(label)
            repeat(650){i->
                pump(activity,i)
                if(condition()){pending=false;return}
                Thread.sleep(4)
            }
            fail("Missing $label; actual UI=${nodes(content(activity),false).flatMap(::text)}, dialog=${nodes(dialogView(activity),false).flatMap(::text)}")
        }
        fun click(n:SemanticsNode, opens:Boolean=false, minHeight:Float=47f) {
            if(opens)pending=true
            assertTrue(n.boundsInRoot.width>0 && n.touchBoundsInRoot.height>=minHeight)
            assertTrue(checkNotNull(n.config.getOrNull(SemanticsActions.OnClick)?.action)())
        }
        fun locate(activity:ConfigActivity,key:String):SemanticsNode {
            val spec=page(activity)
            val label=spec.sections.flatMap{it.items}.single{it.key==key}.title.toString()
            if(action(content(activity),label)==null) {
                val index=findSettingTargetIndex(compactSettingEntries(spec),key)
                assertTrue(index>=0)
                val scroll=nodes(content(activity),false).firstOrNull{SemanticsActions.ScrollToIndex in it.config}
                assertNotNull("Actual LazyColumn scrolling action",scroll)
                assertTrue(checkNotNull(scroll!!.config.getOrNull(SemanticsActions.ScrollToIndex)?.action)(index))
                await(activity,"scrolled to $key"){action(content(activity),label)!=null}
            }
            return checkNotNull(action(content(activity),label))
        }
        fun launch(intent:Intent):ActivityController<ConfigActivity> =
            Robolectric.buildActivity(ConfigActivity::class.java,intent).setup().also{
                await(it.get(),"actual section attached"){fragment(it.get())!=null && nodes(content(it.get())).isNotEmpty()}
            }
        fun intent(section:AiSettingsSection?=null,target:String?=null)=Intent(app,ConfigActivity::class.java)
            .putExtra("configTag",ConfigTag.AI_CONFIG).apply{
                section?.let{putExtra(AiSettingsRoutes.EXTRA_SECTION,it.id)}
                target?.let{putExtra("targetKey",it);putExtra("settingsSearchOrigin",true)}
            }
        fun screenshot(activity:ConfigActivity,label:String) {
            val root=activity.window.decorView
            pump(activity,0)
            val image=Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888)
            try{
                root.draw(Canvas(image));File(previews,"$engine-$dark-$label.png").outputStream().use{
                    assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))
                }
                val owner=checkNotNull(content(activity)?.let(::roots)?.firstOrNull())
                val view=owner.view
                val textNode=owner.semanticsOwner.getAllSemanticsNodes(false).firstOrNull {
                    text(it).any{label->label.isNotBlank()}&&it.boundsInRoot.width>12&&
                        it.boundsInRoot.top>=0 && it.boundsInRoot.bottom<=view.height &&
                        it.boundsInRoot.left>=0 && it.boundsInRoot.right<=view.width
                }
                val bounds=checkNotNull(textNode){"No actually visible label"}.boundsInRoot
                val pageBitmap=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
                try {
                    pageBitmap.eraseColor(if(dark)Color.BLACK else Color.WHITE)
                    view.draw(Canvas(pageBitmap))
                    val colors=HashMap<Int,Int>()
                    for(y in bounds.top.toInt() until bounds.bottom.toInt())
                        for(x in bounds.left.toInt() until bounds.right.toInt()) {
                            val pixel=pageBitmap.getPixel(x,y)
                            if(Color.alpha(pixel)==255)colors[pixel]=(colors[pixel]?:0)+1
                        }
                    val bg=checkNotNull(colors.maxByOrNull{it.value}).key
                    assertEquals("Actual light/dark surface",!dark,ColorUtils.calculateLuminance(bg)>0.5)
                    assertTrue("Visible text pixels meet AA",
                        colors.filter{ColorUtils.calculateContrast(it.key,bg)>=4.5}.values.sum()>=5)
                }finally{pageBitmap.recycle()}
            }finally{image.recycle()}
        }
        fun close(owner:ActivityController<ConfigActivity>) {
            owner.pause().stop().destroy()
        }
        fun child(rootOwner:ActivityController<ConfigActivity>,key:String,section:AiSettingsSection,
            body:(ConfigActivity)->Unit) {
            val main=rootOwner.get()
            val original=checkNotNull(content(main))
            click(locate(main,key))
            val route=checkNotNull(shadowOf(main).nextStartedActivity)
            assertEquals(ConfigActivity::class.java.name,route.component?.className)
            assertEquals(section.id,route.getStringExtra(AiSettingsRoutes.EXTRA_SECTION))
            rootOwner.pause()
            val nested=launch(route)
            try {
                assertEquals(section.titleRes,page(nested.get()).titleRes)
                observedKeys+=page(nested.get()).sections.flatMap{it.items}.map{it.key}
                assertTrue(nested.get().title.toString().isNotBlank())
                screenshot(nested.get(),section.id)
                body(nested.get())
                nested.get().onBackPressedDispatcher.onBackPressed()
                assertTrue("System Back returns from section",nested.get().isFinishing)
            } finally {
                close(nested); rootOwner.resume()
                await(main,"same root host after Back"){content(main)===original && action(content(main),
                    page(main).sections.flatMap{it.items}.single{it.key==key}.title.toString())!=null}
            }
        }
        fun cancelDialog(activity:ConfigActivity,clazz:Class<out DialogFragment>) {
            await(activity,"actual direct ${clazz.simpleName}"){
                clazz.isInstance(dialog(activity)) && action(dialogView(activity),app.getString(R.string.cancel))!=null
            }
            click(checkNotNull(action(dialogView(activity),app.getString(R.string.cancel))),true)
            await(activity,"dismissed ${clazz.simpleName}"){dialogs(activity).isEmpty()}
        }
        fun row(activity:ConfigActivity,tag:String)=nodes(content(activity),false).firstOrNull{
            it.config.getOrNull(SemanticsProperties.TestTag)==tag&&it.boundsInRoot.height>0
        }
        fun control(activity:ConfigActivity,tag:String, predicate:(SemanticsNode)->Boolean):SemanticsNode {
            val selected=checkNotNull(row(activity,tag)).boundsInRoot
            return checkNotNull(nodes(content(activity),false).firstOrNull{
                it.boundsInRoot.top>=selected.top-1 && it.boundsInRoot.bottom<=selected.bottom+1 &&
                    SemanticsActions.OnClick in it.config && predicate(it)
            })
        }
        // The real three-dot icon owns the description, while its Material/Miuix
        // button ancestor owns OnClick. Resolve the nearest accessible action from
        // the exact tagged row, never the outer edit card or another same-name row.
        fun moreControl(activity:ConfigActivity,tag:String):SemanticsNode {
            val label=app.getString(R.string.more_menu)
            val unmerged=nodes(content(activity),false)
            val tagged=unmerged.filter{it.config.getOrNull(SemanticsProperties.TestTag)==tag}
            fun ancestry(node:SemanticsNode)=generateSequence(node){it.parent}
            fun inside(node:SemanticsNode,owner:SemanticsNode)=
                ancestry(node).any{it.id==owner.id}
            fun contained(bounds:androidx.compose.ui.geometry.Rect,outer:androidx.compose.ui.geometry.Rect)=
                bounds.width>0f && bounds.height>0f &&
                    bounds.left>=outer.left-1f && bounds.right<=outer.right+1f &&
                    bounds.top>=outer.top-1f && bounds.bottom<=outer.bottom+1f
            try {
                check(tagged.size==1){"Expected unique actual management row $tag, found ${tagged.size}"}
                val selected=tagged.single()
                val bounds=selected.boundsInRoot
                check(bounds.width>0f && bounds.height>0f){"Actual tagged row not visible: $tag"}
                val labels=unmerged.filter{node->
                    node.id!=selected.id && inside(node,selected) &&
                        node.config.getOrNull(SemanticsProperties.ContentDescription)==listOf(label) &&
                        contained(node.boundsInRoot,bounds)
                }
                check(labels.size==1){"Expected one real more icon inside $tag, found ${labels.size}"}
                val owner=checkNotNull(ancestry(labels.single()).takeWhile{it.id!=selected.id}
                    .firstOrNull{SemanticsActions.OnClick in it.config}) {
                    "More icon has no clickable ancestor strictly inside $tag"
                }
                check(inside(owner,selected) && owner.id!=selected.id &&
                    SemanticsProperties.Disabled !in owner.config &&
                    SemanticsProperties.ToggleableState !in owner.config &&
                    contained(owner.boundsInRoot,bounds) &&
                    contained(owner.touchBoundsInRoot,bounds) &&
                    owner.touchBoundsInRoot.width>=47f && owner.touchBoundsInRoot.height>=47f) {
                    "Actual more owner is disabled, ambiguous, clipped or too small: $tag"
                }
                return owner
            }catch(failure:IllegalStateException){
                // Synthetic fixture only: bounded owner/role/action/geometry data,
                // no arbitrary provider URLs, keys, prompt or record contents.
                fun describe(node:SemanticsNode)=
                    "id=${node.id} parent=${node.parent?.id} "+
                        "tag=${node.config.getOrNull(SemanticsProperties.TestTag)} "+
                        "description=${node.config.getOrNull(SemanticsProperties.ContentDescription)?.take(2)} "+
                        "role=${node.config.getOrNull(SemanticsProperties.Role)} "+
                        "click=${SemanticsActions.OnClick in node.config} "+
                        "disabled=${SemanticsProperties.Disabled in node.config} "+
                        "bounds=${node.boundsInRoot} touch=${node.touchBoundsInRoot}"
                val selected=tagged.singleOrNull()
                fun diagnostic(tree:List<SemanticsNode>)=tree.filter{node->
                    selected==null || inside(node,selected) ||
                        contained(node.boundsInRoot,selected.boundsInRoot)
                }.take(40).joinToString("\n",transform=::describe)
                println("AI-SETTINGS-MORE $tag unmerged:\n${diagnostic(unmerged)}")
                println("AI-SETTINGS-MORE $tag merged:\n${diagnostic(nodes(content(activity),true))}")
                System.out.flush()
                // Preserve the real post-toggle frame without replacing the assertion.
                try { screenshot(activity,"more-failure-${tag.replace(':','-')}") }
                catch(diagnosticFailure:Exception){failure.addSuppressed(diagnosticFailure)}
                throw failure
            }
        }
        fun verifyManaged(activity:ConfigActivity,isSkill:Boolean) {
            val tag=if(isSkill)"skill:s1" else "mcp:m1"
            val name=if(isSkill)"Fixture skill" else "Fixture MCP"
            await(activity,"actual direct management row"){row(activity,tag)!=null}
            fun state()=if(isSkill)AppConfig.aiSkillList.first{it.id=="s1"}.enabled
                else AppConfig.aiMcpServerList.first{it.id=="m1"}.enabled
            fun other()=if(isSkill)AppConfig.aiSkillList.first{it.id=="s2"}.enabled
                else AppConfig.aiMcpServerList.first{it.id=="m2"}.enabled
            // Direct edit, not an intermediary list/operation popup.
            val bound=checkNotNull(row(activity,tag)).boundsInRoot
            val edit=checkNotNull(nodes(content(activity)).firstOrNull{
                name in text(it)&&SemanticsActions.OnClick in it.config&&
                    it.boundsInRoot.top>=bound.top-1 && it.boundsInRoot.bottom<=bound.bottom+1
            })
            click(edit,true)
            cancelDialog(activity,if(isSkill)ComposeTextInputDialog::class.java else ComposeTextFormDialog::class.java)
            assertFalse(state());assertFalse(other())
            val toggle=control(activity,tag){SemanticsProperties.ToggleableState in it.config}
            click(toggle)
            await(activity,"real persisted enable"){state() && !other()}
            click(control(activity,tag){SemanticsProperties.ToggleableState in it.config})
            await(activity,"real persisted disable"){!state() && !other()}
            fun chooseDelete() {
                click(moreControl(activity,tag),true)
                val label=app.getString(if(isSkill)R.string.delete else R.string.ai_remove_mcp_server)
                // Popup rows can be published before the animated menu has a
                // measurable hit area. Use only its own actual visible action.
                fun candidates()=popupViews().flatMap { popup ->
                    nodes(popup).filter { node ->
                        label in text(node) && SemanticsActions.OnClick in node.config &&
                            SemanticsProperties.Disabled !in node.config
                    }.map { popup to it }
                }
                data class DeleteFrame(val popup:View,val id:Int,
                    val bounds:androidx.compose.ui.geometry.Rect,
                    val touch:androidx.compose.ui.geometry.Rect,val width:Int,val height:Int)
                var previous:DeleteFrame?=null
                var ready:Pair<View,SemanticsNode>?=null
                var iteration=0
                try {
                    await(activity,"native menu delete action with stable measured hit area") {
                        // Existing pump draws the actual popup every eighth
                        // iteration. Compare two consecutive drawn frames.
                        if(iteration++%8!=0) return@await false
                        val candidate=candidates().singleOrNull()
                        val popup=candidate?.first
                        val node=candidate?.second
                        val measured=if(popup!=null && node!=null && popup.isLaidOut &&
                            popup.width>0 && popup.height>0 &&
                            node.boundsInRoot.width>0f && node.boundsInRoot.height>0f &&
                            node.touchBoundsInRoot.width>=43f && node.touchBoundsInRoot.height>=43f) {
                            DeleteFrame(popup,node.id,node.boundsInRoot,node.touchBoundsInRoot,
                                popup.width,popup.height)
                        } else null
                        val stable=measured!=null && measured==previous
                        previous=measured
                        ready=if(stable)candidate else null
                        stable
                    }
                    val (popup,node)=checkNotNull(ready)
                    // Recheck uniqueness and identity immediately before the
                    // real action; no outer/other popup fallback or small hitbox.
                    val current=checkNotNull(candidates().singleOrNull())
                    check(current.first===popup && current.second.id==node.id &&
                        current.second.boundsInRoot==previous?.bounds &&
                        current.second.touchBoundsInRoot==previous?.touch)
                    click(current.second,true,minHeight=43f)
                } catch(failure:Throwable) {
                    if(failure !is AssertionError && failure !is IllegalStateException)throw failure
                    // Keep the actual menu geometry and frame on failure; the
                    // synthetic fixture remains failed and no assertion is swallowed.
                    try {
                        val actualPopups=popupViews()
                        println("AI-SETTINGS-DELETE actual attached popups=${actualPopups.size}")
                        actualPopups.take(4).forEachIndexed { index,popup ->
                            println("AI-SETTINGS-DELETE popup[$index] size=${popup.width}x${popup.height} laidOut=${popup.isLaidOut}")
                            for(merged in listOf(true,false)) {
                                val summary=nodes(popup,merged).take(40).joinToString("\n") { node ->
                                    "id=${node.id} parent=${node.parent?.id} label=${text(node).take(2)} " +
                                        "click=${SemanticsActions.OnClick in node.config} " +
                                        "disabled=${SemanticsProperties.Disabled in node.config} " +
                                        "bounds=${node.boundsInRoot} touch=${node.touchBoundsInRoot}"
                                }
                                println("AI-SETTINGS-DELETE merged=$merged\n$summary")
                            }
                            if(popup.width in 1..width && popup.height in 1..height) {
                                val screenshot=Bitmap.createBitmap(popup.width,popup.height,Bitmap.Config.ARGB_8888)
                                try {
                                    popup.draw(Canvas(screenshot))
                                    File(previews,"${engine.name}-$dark-delete-failure-${tag.replace(':','-')}-$index.png")
                                        .outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG,100,it) }
                                } finally { screenshot.recycle() }
                            }
                        }
                    } catch(diagnosticFailure:Exception) { failure.addSuppressed(diagnosticFailure) }
                    System.out.flush()
                    throw failure
                }
            }
            chooseDelete()
            cancelDialog(activity,ComposeConfirmDialog::class.java)
            assertFalse(state());assertFalse(other())
            chooseDelete()
            await(activity,"actual confirmation for delete"){
                dialog(activity) is ComposeConfirmDialog && action(dialogView(activity),app.getString(android.R.string.ok))!=null
            }
            click(checkNotNull(action(dialogView(activity),app.getString(android.R.string.ok))),true)
            await(activity,"only selected ID removed"){
                dialogs(activity).isEmpty() && (if(isSkill)AppConfig.aiSkillList.map{it.id}==listOf("s2")
                    else AppConfig.aiMcpServerList.map{it.id}==listOf("m2"))
            }
        }

        try {
            // Every search XML key routes to a real page. Preserve the old
            // index plus all actual free-search / per-feature / context controls.
            val keys=mutableSetOf<String>()
            app.resources.getXml(R.xml.pref_config_ai).use{xml->
                while(xml.eventType!=XmlPullParser.END_DOCUMENT) {
                    if(xml.eventType==XmlPullParser.START_TAG)xml.getAttributeValue("http://schemas.android.com/apk/res/android","key")?.let{
                        assertTrue("Duplicate search key $it",keys.add(it))
                    }
                    xml.next()
                }
            }
            assertEquals(AiSettingsRoutes.indexedKeys,keys)
            val rootOwner=launch(intent())
            try {
                val main=rootOwner.get()
                val expected=listOf(PreferKey.aiAssistantEnabled,"aiManageProviders","aiDefaultModelSettings",AiSettingsRoutes.IMAGE,
                    AiSettingsRoutes.WEB,AiSettingsRoutes.TOOLS,"aiManageMcpServers","aiWorldBookManage",PreferKey.aiSkillPrompt,"aiWorkspace",AiSettingsRoutes.ADVANCED)
                assertEquals(expected,page(main).sections.flatMap{it.items}.map{it.key})
                observedKeys+=expected
                screenshot(main,"root")
                child(rootOwner,"aiDefaultModelSettings",AiSettingsSection.MODELS){activity->
                    assertEquals(listOf(PreferKey.aiAskModelId,PreferKey.aiSummaryModelId,PreferKey.aiReadAloudRoleModelId),
                        page(activity).sections.flatMap{it.items}.map{it.key})
                    click(locate(activity,PreferKey.aiAskModelId),true)
                    await(activity,"direct feature model dialog"){dialog(activity) is ComposeChoiceListDialog && action(dialogView(activity),"beta - FixtureB")!=null}
                    click(checkNotNull(action(dialogView(activity),"beta - FixtureB")),true)
                    await(activity,"persist explicit feature without changing others/default"){
                        dialogs(activity).isEmpty() && AppConfig.aiExplicitSceneModelId(PreferKey.aiAskModelId)=="b1"
                    }
                    assertEquals("b1",AppConfig.aiExplicitSceneModelId(PreferKey.aiSummaryModelId))
                    assertEquals("a1",AppConfig.aiExplicitSceneModelId(PreferKey.aiReadAloudRoleModelId))
                    assertEquals("a1",AppConfig.aiCurrentModelId)
                }
                child(rootOwner,AiSettingsRoutes.WEB,AiSettingsSection.WEB){activity->
                    assertEquals(12,page(activity).sections.flatMap{it.items}.size)
                    click(locate(activity,PreferKey.aiFreeSearchEnabled))
                    await(activity,"persist real free search switch"){AppConfig.aiFreeSearchEnabled}
                    assertFalse(AppConfig.aiTavilyEnabled)
                    click(locate(activity,PreferKey.aiTavilyApiKey),true)
                    await(activity,"actual masked Tavily input"){
                        dialog(activity) is ComposeTextFormDialog && nodes(dialogView(activity),false)
                            .any{SemanticsProperties.Password in it.config}
                    }
                    cancelDialog(activity,ComposeTextFormDialog::class.java)
                    assertEquals("fixture-only-not-real-key",AppConfig.aiTavilyApiKey)
                }
                child(rootOwner,AiSettingsRoutes.TOOLS,AiSettingsSection.TOOLS){activity->
                    assertEquals(setOf("aiManageNativeTools",PreferKey.aiReadToolMode,PreferKey.aiAgentMaxToolRounds),
                        page(activity).sections.flatMap{it.items}.map{it.key}.toSet())
                }
                child(rootOwner,AiSettingsRoutes.IMAGE,AiSettingsSection.IMAGE){activity->
                    assertEquals(setOf(PreferKey.aiCurrentImageProviderId,"aiImageProviderManage","aiImageGallery"),
                        page(activity).sections.flatMap{it.items}.map{it.key}.toSet())
                }
                child(rootOwner,"aiManageMcpServers",AiSettingsSection.MCP){verifyManaged(it,false)}
                child(rootOwner,PreferKey.aiSkillPrompt,AiSettingsSection.SKILLS){verifyManaged(it,true)}
                child(rootOwner,AiSettingsRoutes.ADVANCED,AiSettingsSection.ADVANCED){activity->
                    val previous=AppConfig.aiContextCompressionEnabled
                    click(locate(activity,PreferKey.aiContextCompressionEnabled))
                    await(activity,"persist real compression toggle"){AppConfig.aiContextCompressionEnabled!=previous}
                }
                assertEquals(AiSettingsRoutes.indexedKeys.minus("aiContextCompression"), observedKeys.filterNot {
                    it.startsWith("mcp:") || it.startsWith("skill:")
                }.toSet())
            }finally{close(rootOwner)}

            // Search opens the real leaf section and consumes only the target,
            // preserving the selected section across reconstruction.
            val searched=launch(intent(target="aiFreeSearchTest"))
            val repeatIntent=searched.get().intent
            try {
                assertEquals(AiSettingsSection.WEB.id,repeatIntent.getStringExtra(AiSettingsRoutes.EXTRA_SECTION))
                await(searched.get(),"safe search leaf visible without executing test"){
                    action(content(searched.get()),app.getString(R.string.ai_free_search_test))!=null &&
                        !repeatIntent.hasExtra("targetKey")
                }
                assertTrue(dialogs(searched.get()).isEmpty())
            }finally{close(searched)}
            val compressionBefore=AppConfig.aiContextCompressionEnabled
            val oldLink=launch(intent(target="aiContextCompression").apply { removeExtra("settingsSearchOrigin") })
            try {
                await(oldLink.get(),"legacy compression link lands on real setting without toggle"){
                    !oldLink.get().intent.hasExtra("targetKey")
                }
                assertEquals(compressionBefore,AppConfig.aiContextCompressionEnabled)
                assertTrue(dialogs(oldLink.get()).isEmpty())
            }finally{close(oldLink)}
            val reopened=launch(repeatIntent)
            try{assertEquals(AiSettingsSection.WEB.titleRes,page(reopened.get()).titleRes)}
            finally{close(reopened)}
        }finally{
            frame.recycle()
            AppConfig.themeMode=oldThemeMode;AppConfig.isEInkMode=oldInk
            prefs.edit().clear().also{editor->saved.forEach{(k,v)->when(v){
                is String->editor.putString(k,v);is Boolean->editor.putBoolean(k,v)
                is Int->editor.putInt(k,v);is Long->editor.putLong(k,v);is Float->editor.putFloat(k,v)
                is Set<*>->editor.putStringSet(k,v.filterIsInstance<String>().toSet())
            }}}.commit()
        }
    }

    private fun roots(view:View):List<ViewRootForTest> = buildList {
        if(view is ViewRootForTest)add(view)
        if(view is ViewGroup)for(i in 0 until view.childCount)addAll(roots(view.getChildAt(i)))
    }
}
