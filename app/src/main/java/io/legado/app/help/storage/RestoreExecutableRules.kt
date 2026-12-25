package io.legado.app.help.storage

import com.google.gson.JsonElement
import io.legado.app.constant.PreferKey
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookParagraphRule
import io.legado.app.data.entities.ParagraphRule
import io.legado.app.data.entities.ParagraphRuleVar
import io.legado.app.data.entities.ReadMenuCustomButton
import io.legado.app.help.book.BookIdentity
import io.legado.app.help.book.isLocal
import io.legado.app.help.config.AtomicByteFileStore
import io.legado.app.ui.book.read.ReadMenuButtonConfig
import io.legado.app.utils.GSON
import io.legado.app.utils.GSONStrict
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Callable

/** Restore only inert definitions/metadata. No script instance, login, execution or reader refresh. */
internal object RestoreExecutableRules {
    const val PARAGRAPH_V1="restoreParagraphRulesV1.json"
    const val BUTTONS_V1="restoreReadMenuButtonsV1.json"
    const val LAYOUT_V1="restoreReadMenuLayoutV1.json"
    const val RUNTIME_V2="restoreSourceRuntimeV2.json"
    const val OLD_RUNTIME="sourceRuntime.json"
    private const val MAX_PLAIN=11L*1024*1024
    private const val MAX_ROWS=20_000
    private data class Envelope(val version:Int=1,val family:String,val data:JsonElement)
    private data class Domain(val names:Set<String>,val value:JsonElement?,val legacy:Boolean,val valid:Boolean)
    data class Preview(val executablePresent:Boolean,val executableValid:Boolean,val executableLegacy:Boolean,
        val runtimePresent:Boolean,val runtimeValid:Boolean,val runtimeLegacy:Boolean,
        val executableToken:String,val runtimeToken:String,val fingerprint:String,val runtimeFingerprint:String)
    data class Ref(val oldId:Long,val targetId:Long,val contract:String,val inserted:Boolean)
    data class Result(val pendingFiles:Set<String>,val paragraphs:Map<Long,Ref>,val buttons:Map<Long,Ref>,val applied:Int)
    data class RuntimeInput(val names:Set<String>,val snapshot:SourceRuntimeBackup?,val valid:Boolean,
        val originalNamespaces:Map<String,Int> = emptyMap())
    private fun hash(raw:String)=MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it)}
    private fun proof(value:Any)=hash(GSON.toJson(value))
    fun ruleContract(value:ParagraphRule)=proof(listOf(value.script,value.jsLib,value.loginUrl,value.loginUi,
        value.enabledCookieJar,value.timeoutMillisecond))
    fun buttonContract(value:ReadMenuCustomButton)=proof(listOf(value.script,value.jsLib,value.loginUrl,value.loginUi,
        value.enabledCookieJar,value.timeoutMillisecond))

    fun export(dir:File,name:String,data:JsonElement,encrypt:(String)->String,decrypt:(String)->String) {
        require(name in setOf(PARAGRAPH_V1,BUTTONS_V1,LAYOUT_V1,RUNTIME_V2))
        val raw=GSON.toJson(Envelope(family=name,data=data))
        require(raw.toByteArray(Charsets.UTF_8).size<=MAX_PLAIN){"脚本或运行资料超限，未生成新备份"}
        val bytes=ExtendedFeatureBackup.encryptVerified(raw,encrypt,decrypt).toByteArray(Charsets.UTF_8)
        AtomicByteFileStore(File(dir,name)).writeVerified(bytes){decrypt(RestoreIdentityPlan.readBounded(it,24L*1024*1024))==raw}
        val legacy=when(name){
            PARAGRAPH_V1->ExtendedFeatureBackup.PARAGRAPH_RULES_FILE
            BUTTONS_V1->ExtendedFeatureBackup.READ_MENU_BUTTONS_FILE
            RUNTIME_V2->OLD_RUNTIME
            else->null
        }
        legacy?.let{File(dir,it)}?.let{check(!it.exists()||it.delete())}
    }
    private fun readCipher(file:File,name:String,decrypt:(String)->String):JsonElement {
        val raw=decrypt(RestoreIdentityPlan.readBounded(file,24L*1024*1024))
        require(raw.toByteArray(Charsets.UTF_8).size<=MAX_PLAIN)
        val envelope=requireNotNull(GSONStrict.fromJson(raw,Envelope::class.java))
        require(envelope.version==1 && envelope.family==name)
        return envelope.data
    }
    private fun domain(dir:File,name:String,old:String,decrypt:(String)->String):Domain {
        val names=setOf(name,old).filter{File(dir,it).exists()}.toSet()
        if(names.isEmpty())return Domain(emptySet(),null,false,true)
        return try{
            require(names.size==1)
            val legacy=old in names
            val data=if(legacy)requireNotNull(GSONStrict.fromJson(RestoreIdentityPlan.readBounded(File(dir,old),MAX_PLAIN),JsonElement::class.java))
                else readCipher(File(dir,name),name,decrypt)
            when(name){
                PARAGRAPH_V1->paragraphs(data)
                BUTTONS_V1->buttons(data)
                RUNTIME_V2->runtime(data,if(legacy)1 else 2)
            }
            Domain(names,data,legacy,true)
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){Domain(names,null,old in names,false)}
    }
    private fun layoutDomain(dir:File,decrypt:(String)->String):Domain {
        val oldFile=File(dir,"config.xml")
        val cipher=File(dir,LAYOUT_V1)
        var oldPresent=false
        return try{
            val old=BackupPreferenceXml.read(oldFile,setOf(PreferKey.readMenuButtonLayout))
            oldPresent=old.containsKey(PreferKey.readMenuButtonLayout)
            require(!oldPresent||!cipher.exists())
            val raw=if(cipher.exists())readCipher(cipher,LAYOUT_V1,decrypt).asString else old[PreferKey.readMenuButtonLayout] as? String
            if(raw==null){require(!oldPresent);Domain(emptySet(),null,false,true)}
            else if(raw.isBlank()&&!cipher.exists())Domain(emptySet(),null,false,true)
            else {
                parseLayout(raw)
                Domain(setOf(if(cipher.exists())LAYOUT_V1 else "config.xml"),GSON.toJsonTree(raw),oldPresent,true)
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){Domain(setOfNotNull(LAYOUT_V1.takeIf{cipher.exists()},"config.xml".takeIf{oldFile.exists()}),null,oldPresent,false)}
    }
    private fun <T> rows(data:JsonElement,type:Class<T>):List<T> {
        val values=data.asJsonArray
        require(values.size()<=MAX_ROWS)
        val fields=type.declaredFields.filterNot{java.lang.reflect.Modifier.isStatic(it.modifiers)}.associateBy{it.name}
        return values.map{node->
            val obj=node.asJsonObject
            require(obj.keySet()==fields.keys && obj.entrySet().all{(name,value)->
                value.isJsonPrimitive&&when(fields.getValue(name).type){
                    String::class.java->value.asJsonPrimitive.isString
                    Boolean::class.javaPrimitiveType->value.asJsonPrimitive.isBoolean
                    Int::class.javaPrimitiveType->value.asJsonPrimitive.isNumber&&value.asString.toIntOrNull()!=null
                    Long::class.javaPrimitiveType->value.asJsonPrimitive.isNumber&&value.asString.toLongOrNull()!=null
                    else->false
                }
            })
            requireNotNull(GSON.fromJson(node,type))
        }
    }
    private fun paragraphs(data:JsonElement):ExtendedFeatureBackup.ParagraphRuleBackupSnapshot {
        val obj=data.asJsonObject
        require(obj.keySet()==setOf("rules","bookRules","vars"))
        val rules=rows(obj.get("rules"),ParagraphRule::class.java)
        val bindings=rows(obj.get("bookRules"),BookParagraphRule::class.java)
        val vars=rows(obj.get("vars"),ParagraphRuleVar::class.java)
        require(rules.all{it.id>0}&&rules.map{it.id}.distinct().size==rules.size)
        require(bindings.all{it.ruleId>0&&it.bookUrl.isNotBlank()}&&bindings.map{it.bookUrl to it.ruleId}.distinct().size==bindings.size)
        require(vars.all{it.ruleId>0&&it.name.isNotBlank()}&&vars.map{it.ruleId to it.name}.distinct().size==vars.size)
        return ExtendedFeatureBackup.ParagraphRuleBackupSnapshot(rules,bindings,vars)
    }
    private fun buttons(data:JsonElement)=rows(data,ReadMenuCustomButton::class.java).also{values->
        require(values.all{it.id>0}&&values.map{it.id}.distinct().size==values.size)
    }
    private fun parseLayout(raw:String):ReadMenuButtonConfig.ButtonLayout {
        require(raw.toByteArray(Charsets.UTF_8).size<=MAX_PLAIN)
        val obj=requireNotNull(GSONStrict.fromJson(raw,JsonElement::class.java)).asJsonObject
        require(obj.keySet()==setOf("firstRow","secondRow"))
        fun refs(key:String):List<ReadMenuButtonConfig.ButtonRef> =
            rows(obj.get(key),ReadMenuButtonConfig.ButtonRef::class.java).also{require(it.size<=64)}
        val layout=ReadMenuButtonConfig.ButtonLayout(refs("firstRow"),refs("secondRow"))
        require((layout.firstRow+layout.secondRow).all{
            when(it.type){
                ReadMenuButtonConfig.TYPE_BUILTIN->it.id in ReadMenuButtonConfig.Builtin.ids
                ReadMenuButtonConfig.TYPE_CUSTOM->it.id.toLongOrNull()?.let{id->id>0 && id.toString()==it.id}==true
                else->false
            }
        })
        return layout
    }
    private fun runtime(data:JsonElement,version:Int):SourceRuntimeBackup {
        val obj=data.asJsonObject
        require(obj.keySet()==setOf("version","items")&&obj.get("version").asInt==version)
        val arr=obj.getAsJsonArray("items")
        require(arr.size()<=10_000)
        arr.forEach{node->
            val item=node.asJsonObject
            require(item.keySet().all{it in setOf("sourceType","sourceKey","loginInfo","sourceVariable","sourceValues")} &&
                item.has("sourceType")&&item.has("sourceKey"))
            for(key in listOf("sourceType","sourceKey","sourceVariable"))item.get(key)?.takeUnless{it.isJsonNull}?.let{
                require(it.isJsonPrimitive&&it.asJsonPrimitive.isString)
            }
            for(key in listOf("loginInfo","sourceValues"))item.get(key)?.takeUnless{it.isJsonNull}?.let{
                require(it.asJsonObject.entrySet().all{entry->entry.key.isNotBlank()&&entry.value.isJsonPrimitive&&entry.value.asJsonPrimitive.isString})
            }
        }
        val input=requireNotNull(GSON.fromJson(data,SourceRuntimeBackup::class.java))
        require(input.items.all{it.sourceType in (setOf("bookSource","rssSource","httpTts")+
            if(version==2)setOf("paragraphRule","readMenuButton")else emptySet())&&it.sourceKey.isNotBlank()})
        require(input.items.map{it.sourceType to it.sourceKey}.distinct().size==input.items.size)
        return input
    }
    private fun originalNamespaces(dir:File,decrypt:(String)->String):Map<String,Int>{
        val keys=mutableListOf<String>()
        fun sourceRows(fileName:String,keyName:String,prefix:String=""){
            val file=File(dir,fileName)
            if(!file.exists())return
            val arr=requireNotNull(GSONStrict.fromJson(RestoreIdentityPlan.readBounded(file),JsonElement::class.java)).asJsonArray
            require(arr.size()<=MAX_ROWS)
            arr.forEach{node->
                val field=node.asJsonObject.get(keyName)
                require(field.isJsonPrimitive)
                if(prefix.isNotBlank())require(field.asJsonPrimitive.isNumber&&field.asString.toLongOrNull()?.let{it!=0L}==true)
                else require(field.asJsonPrimitive.isString&&field.asString.isNotBlank())
                keys+=prefix+field.asString
            }
        }
        sourceRows(RestoreIdentityPlan.HTTP_FILE,"id","httpTts:")
        sourceRows("bookSource.json","bookSourceUrl");sourceRows("rssSources.json","sourceUrl")
        val para=domain(dir,PARAGRAPH_V1,ExtendedFeatureBackup.PARAGRAPH_RULES_FILE,decrypt)
        val buttonDomain=domain(dir,BUTTONS_V1,ExtendedFeatureBackup.READ_MENU_BUTTONS_FILE,decrypt)
        require(para.valid&&buttonDomain.valid)
        para.value?.let{keys+=paragraphs(it).rules.map{"paragraph_rule_${it.id}"}}
        buttonDomain.value?.let{keys+=buttons(it).map{"read_menu_button_${it.id}"}}
        return keys.groupingBy{it}.eachCount()
    }
    fun loadRuntime(dir:File,decrypt:(String)->String):RuntimeInput {
        val value=domain(dir,RUNTIME_V2,OLD_RUNTIME,decrypt)
        if(!value.valid||value.value==null)return RuntimeInput(value.names,null,value.valid)
        return try{RuntimeInput(value.names,runtime(value.value,if(value.legacy)1 else 2),true,originalNamespaces(dir,decrypt))}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){RuntimeInput(value.names,null,false)}
    }
    internal fun checkRuntimeBounds(db:AppDatabase){
        db.query("SELECT count(*),coalesce(sum(length(cast(value AS blob))),0) FROM caches WHERE key LIKE 'userInfo_%' OR key LIKE 'sourceVariable_%' OR key LIKE 'v_%' OR substr(key,1,12)='loginHeader_' OR substr(key,1,8)='infoMap_'",
            emptyArray()).use{require(it.moveToFirst()&&it.getLong(0)<=100_000&&it.getLong(1)<=32L*1024*1024)}
    }
    internal fun runtimeFingerprint(db:AppDatabase,memory:(String)->Any?):String {
        checkRuntimeBounds(db)
        val rows=db.cacheDao.getSourceRuntimeCaches()
        require(rows.size<=100_000)
        val protected=mutableListOf<List<Any?>>()
        var memoryBytes=0L
        fun memoryProof(key:String):String?{
            val value=memory(key)?:return null
            require(value is String);memoryBytes+=value.toByteArray(Charsets.UTF_8).size
            require(memoryBytes<=32L*1024*1024)
            return proof(value)
        }
        // Local active login headers/info maps are proof only; never exported.
        db.query("SELECT key,value,deadline FROM caches WHERE substr(key,1,12)='loginHeader_' OR substr(key,1,8)='infoMap_' ORDER BY key LIMIT 100001",
            emptyArray()).use{cursor->while(cursor.moveToNext()){
            require(protected.size<100_000)
            val key=cursor.getString(0)
            protected.add(listOf(key,cursor.getString(1)?.let(::proof),cursor.getLong(2),memoryProof(key)))
        }}
        return proof(listOf(rows.sortedBy{it.key}.map{listOf(it.key,proof(it),memoryProof(it.key))},protected))
    }
    fun snapshot(db:AppDatabase,local:Map<String,*>,runtimeProof:String):String=db.runInTransaction(Callable{
        var bytes=0L
        listOf(
            "SELECT count(*),coalesce(sum(length(cast(name AS blob))+length(cast(script AS blob))+length(cast(jsLib AS blob))+length(cast(loginUrl AS blob))+length(cast(loginUi AS blob))),0) FROM paragraph_rules",
            "SELECT count(*),coalesce(sum(length(cast(name AS blob))+length(cast(value AS blob))),0) FROM paragraph_rule_vars",
            "SELECT count(*),coalesce(sum(length(cast(bookUrl AS blob))),0) FROM book_paragraph_rules",
            "SELECT count(*),coalesce(sum(length(cast(name AS blob))+length(cast(script AS blob))+length(cast(jsLib AS blob))+length(cast(loginUrl AS blob))+length(cast(loginUi AS blob))+length(cast(iconPath AS blob))),0) FROM read_menu_custom_buttons"
        ).forEach{sql->db.query(sql,emptyArray()).use{
            require(it.moveToFirst()&&it.getLong(0)<=MAX_ROWS)
            bytes+=it.getLong(1);require(bytes<=32L*1024*1024)
        }}
        proof(listOf(db.paragraphRuleDao.all(),db.paragraphRuleDao.allBookRules(),db.paragraphRuleDao.allVars(),
            db.readMenuCustomButtonDao.all(),local[PreferKey.readMenuButtonLayout],runtimeProof))
    })
    fun preview(db:AppDatabase,dir:File,archive:String,local:Map<String,*>,decrypt:(String)->String,memory:(String)->Any?):Preview {
        val para=domain(dir,PARAGRAPH_V1,ExtendedFeatureBackup.PARAGRAPH_RULES_FILE,decrypt)
        val buttons=domain(dir,BUTTONS_V1,ExtendedFeatureBackup.READ_MENU_BUTTONS_FILE,decrypt)
        val layout=layoutDomain(dir,decrypt)
        val rt=domain(dir,RUNTIME_V2,OLD_RUNTIME,decrypt)
        val runtimeValidated=if(rt.names.isEmpty())true else loadRuntime(dir,decrypt).valid
        val hasVars=para.value?.let{paragraphs(it).vars.isNotEmpty()}==true
        val runtimeProof=if(rt.names.isNotEmpty()||hasVars)
            runCatching{db.runInTransaction(Callable{runtimeFingerprint(db,memory)})}.getOrNull()
            else hash("empty")
        val targetProof=if(para.names.isNotEmpty()||buttons.names.isNotEmpty()||layout.names.isNotEmpty()||rt.names.isNotEmpty())
            runCatching{snapshot(db,local,runtimeProof?:hash("blocked"))}.getOrNull() else hash("empty")
        return Preview(para.names.isNotEmpty()||buttons.names.isNotEmpty()||layout.names.isNotEmpty(),
            para.valid&&buttons.valid&&layout.valid&&targetProof!=null,para.legacy||buttons.legacy||layout.legacy,
            !BackupConfig.ignoreSourceRuntime&&(rt.names.isNotEmpty()||hasVars),rt.valid&&runtimeValidated&&(para.valid||!hasVars)&&runtimeProof!=null&&targetProof!=null,rt.legacy||hasVars&&para.legacy,
            "executable-"+hash(archive),"runtime-"+hash(archive),
            targetProof?:hash("blocked"),runtimeProof?:hash("blocked"))
    }
    private fun sequence(db:AppDatabase,table:String,values:Collection<Long>):Long=
        db.query("SELECT seq FROM sqlite_sequence WHERE name=?",arrayOf(table)).use{
            maxOf(values.maxOrNull()?:0L,if(it.moveToFirst())it.getLong(0)else 0L)
        }
    private fun reserved(db:AppDatabase,old:Set<Long>,local:Map<String,*>,paragraph:Boolean):Set<Long>{
        val ids=old.toMutableSet()
        val stem=if(paragraph)"paragraph_rule_" else "read_menu_button_"
        val regex=Regex("^(?:userInfo_|sourceVariable_|v_|loginHeader_|infoMap_)"+stem+"([0-9]+)(?:_|$)")
        fun reserveKey(key:String){regex.find(key)?.groupValues?.get(1)?.let{ids.add(requireNotNull(it.toLongOrNull()))}}
        db.cacheDao.restoreRuntimeKeys().also{require(it.size<=100_000)}.forEach(::reserveKey)
        // Active local login headers/info maps are explicitly NOT portable;
        // their orphan numeric keys must nevertheless never attach to a new rule.
        db.query("SELECT key FROM caches WHERE substr(key,1,12)='loginHeader_' OR substr(key,1,8)='infoMap_' LIMIT 100001",
            emptyArray()).use{cursor->
            var count=0
            while(cursor.moveToNext()){require(++count<=100_000);reserveKey(cursor.getString(0))}
        }
        if(paragraph) {
            ids+=db.paragraphRuleDao.allBookRules().map{it.ruleId}
            ids+=db.paragraphRuleDao.allVars().map{it.ruleId}
        }else {
            val raw=local[PreferKey.readMenuButtonLayout]
            require(raw==null||raw is String)
            if(raw is String&&raw.isNotBlank()){
                val layout=parseLayout(raw)
                ids+=(layout.firstRow+layout.secondRow).filter{it.type==ReadMenuButtonConfig.TYPE_CUSTOM}.map{it.id.toLong()}
            }
        }
        require(ids.size<=200_000)
        return ids
    }
    /** Same-ID exact contract first; only unique unclaimed candidates may map.
     * Do not select an arbitrary identical target or merge two archived identities. */
    private fun <T> match(old:List<T>,local:List<T>,id:(T)->Long,contract:(T)->String):Map<Long,T> {
        val result=linkedMapOf<Long,T>();val used=hashSetOf<Long>()
        val localById=local.associateBy(id)
        old.forEach{row->localById[id(row)]?.takeIf{contract(it)==contract(row)}?.let{result[id(row)]=it;used.add(id(it))}}
        val restOld=old.filter{id(it) !in result}.groupBy(contract)
        val restLocal=local.filter{id(it) !in used}.groupBy(contract)
        restOld.forEach{(key,rows)->
            if(rows.size==1&&restLocal[key]?.size==1)result[id(rows.single())]=restLocal.getValue(key).single()
        }
        return result
    }
    private fun verifiedBook(db:AppDatabase,dir:File,knowledge:RestoreKnowledgeReferences.Result,
        source:RestoreSourceApproval.Result):Map<String,String>{
        val file=File(dir,"bookshelf.json")
        if(!file.exists())return emptyMap()
        val array=requireNotNull(GSONStrict.fromJson(RestoreIdentityPlan.readBounded(file),JsonElement::class.java)).asJsonArray
        require(array.size()<=25_000)
        return array.map{requireNotNull(GSON.fromJson(it,Book::class.java))}.groupBy{it.bookUrl}.mapNotNull{(url,rows)->
            val old=rows.singleOrNull()?:return@mapNotNull null
            val target=knowledge.provenScopes[url]?.let(db.bookDao::getBook)?:return@mapNotNull null
            if(old.isLocal||target.isLocal||old.origin!=target.origin||BookIdentity.key(old)!=BookIdentity.key(target)||
                source.bookProofs[old.origin]!=db.bookSourceDao.getBookSource(target.origin)?.let{RestoreSourceApproval.contract(it)}||
                source.bookProofs[old.origin]==null)return@mapNotNull null
            url to target.bookUrl
        }.toMap()
    }

    fun restore(db:AppDatabase,dir:File,q:File,source:RestoreSourceApproval.Result,
        knowledge:RestoreKnowledgeReferences.Result,approved:Boolean,runtimeApproved:Boolean,
        expected:Map<String,*>,encrypt:(String)->String,decrypt:(String)->String,
        current:()->Map<String,*>,commitLayout:(Any?,ReadMenuButtonConfig.ButtonLayout)->Boolean,
        busy:()->Boolean):Result = restoreWithArchive(db,dir,q,source,knowledge,approved,runtimeApproved,
            expected,decrypt,encrypt,decrypt,current,commitLayout,busy)

    /** Runtime records for ordinary HTTP/book/RSS sources do not authorize or
     * require unrelated executable definitions. Only actual script namespaces
     * or paragraph variable data require a second independent definition approval. */
    fun runtimeNeedsDefinitions(dir:File,decrypt:(String)->String):Boolean = try{
        val pa=domain(dir,PARAGRAPH_V1,ExtendedFeatureBackup.PARAGRAPH_RULES_FILE,decrypt)
        if(!pa.valid)true else{
            val hasVars=pa.value?.let{paragraphs(it).vars.isNotEmpty()}==true
            val runtime=loadRuntime(dir,decrypt)
            !runtime.valid||hasVars||runtime.snapshot?.items.orEmpty().any{it.sourceType in setOf("paragraphRule","readMenuButton")}
        }
    }catch(e:kotlinx.coroutines.CancellationException){throw e}
    catch(_:Exception){true}

    /** Read-only runtime target inventory after an explicitly completed definition
     * restore. No script definition, binding, variable or layout is written. */
    fun proveExistingWithArchive(db:AppDatabase,dir:File,q:File,archive:String,
        archiveDecrypt:(String)->String,localEncrypt:(String)->String,localDecrypt:(String)->String):Result {
        val pd=domain(dir,PARAGRAPH_V1,ExtendedFeatureBackup.PARAGRAPH_RULES_FILE,archiveDecrypt)
        val bd=domain(dir,BUTTONS_V1,ExtendedFeatureBackup.READ_MENU_BUTTONS_FILE,archiveDecrypt)
        if(!pd.valid||!bd.valid)return Result(pd.names+bd.names,emptyMap(),emptyMap(),0)
        return try{db.runInTransaction(Callable{
            val oldRules=pd.value?.let(::paragraphs)?.rules.orEmpty()
            val oldButtons=bd.value?.let(::buttons).orEmpty()
            val rules=match(oldRules,db.paragraphRuleDao.all(),{it.id},::ruleContract)
            val buttons=match(oldButtons,db.readMenuCustomButtonDao.all(),{it.id},::buttonContract)
            val receipts=RestoreIdentityReceipt(db,q,archive,localEncrypt,localDecrypt,"executable")
            val p=oldRules.mapNotNull{old->
                val row=rules[old.id]?:return@mapNotNull null
                if(!receipts.allows("rule",old.id.toString(),row.id.toString(),proof(row)))return@mapNotNull null
                old.id to Ref(old.id,row.id,ruleContract(row),receipts.hasMarker("rule",old.id.toString()))
            }.toMap()
            val b=oldButtons.mapNotNull{old->
                val row=buttons[old.id]?:return@mapNotNull null
                if(!receipts.allows("button",old.id.toString(),row.id.toString(),proof(row)))return@mapNotNull null
                old.id to Ref(old.id,row.id,buttonContract(row),receipts.hasMarker("button",old.id.toString()))
            }.toMap()
            Result((if(p.size!=oldRules.size)pd.names else emptySet())+
                (if(b.size!=oldButtons.size)bd.names else emptySet()),p,b,0)
        })}catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){Result(pd.names+bd.names,emptyMap(),emptyMap(),0)}
    }

    fun restoreWithArchive(db:AppDatabase,dir:File,q:File,source:RestoreSourceApproval.Result,
        knowledge:RestoreKnowledgeReferences.Result,approved:Boolean,runtimeApproved:Boolean,
        expected:Map<String,*>,archiveDecrypt:(String)->String,
        localEncrypt:(String)->String,localDecrypt:(String)->String,
        current:()->Map<String,*>,commitLayout:(Any?,ReadMenuButtonConfig.ButtonLayout)->Boolean,
        busy:()->Boolean):Result {
        val pd=domain(dir,PARAGRAPH_V1,ExtendedFeatureBackup.PARAGRAPH_RULES_FILE,archiveDecrypt)
        val bd=domain(dir,BUTTONS_V1,ExtendedFeatureBackup.READ_MENU_BUTTONS_FILE,archiveDecrypt)
        val ld=layoutDomain(dir,archiveDecrypt)
        val pending=linkedSetOf<String>()
        val all=pd.names+bd.names+ld.names
        if(!approved||busy()||!pd.valid||!bd.valid||!ld.valid)return Result(all,emptyMap(),emptyMap(),0)
        if(all.isEmpty())return Result(emptySet(),emptyMap(),emptyMap(),0)
        val paragraphMap=linkedMapOf<Long,Ref>();val buttonMap=linkedMapOf<Long,Ref>()
        var applied=0
        try {
            db.runInTransaction(Callable{
                check(!busy())
                val pa=pd.value?.let(::paragraphs)?:ExtendedFeatureBackup.ParagraphRuleBackupSnapshot()
                val bu=bd.value?.let(::buttons).orEmpty()
                val rd=db.paragraphRuleDao;val md=db.readMenuCustomButtonDao
                val targetRules=rd.all();val targetButtons=md.all()
                val receipts=RestoreIdentityReceipt(db,q,source.archiveDigest,localEncrypt,localDecrypt,"executable")
                val oldParaIds=(pa.rules.map{it.id}+pa.bookRules.map{it.ruleId}+pa.vars.map{it.ruleId}).toSet()
                val oldButtonIds=bu.map{it.id}.toSet()
                val pReserved=runCatching{reserved(db,oldParaIds,current(),true)}.getOrNull()
                val bReserved=runCatching{reserved(db,oldButtonIds,current(),false)}.getOrNull()
                var seqP=sequence(db,"paragraph_rules",targetRules.map{it.id}+pReserved.orEmpty())
                var seqB=sequence(db,"read_menu_custom_buttons",targetButtons.map{it.id}+bReserved.orEmpty())
                var pOrder=targetRules.maxOfOrNull{it.order}?:-1
                var bOrder=targetButtons.maxOfOrNull{it.order}?:-1
                val pm=match(pa.rules,targetRules,{it.id},::ruleContract)
                val bm=match(bu,targetButtons,{it.id},::buttonContract)
                val pCount=pa.rules.groupingBy(::ruleContract).eachCount()
                val bCount=bu.groupingBy(::buttonContract).eachCount()
                pa.rules.sortedBy{it.order}.forEach{old->
                    val existing=pm[old.id]
                    if(!receipts.allows("rule",old.id.toString(),existing?.id?.toString(),existing?.let(::proof))){
                        pending+=pd.names;return@forEach
                    }
                    if(existing!=null){paragraphMap[old.id]=Ref(old.id,existing.id,ruleContract(existing),receipts.hasMarker("rule",old.id.toString()))}
                    else if(pReserved!=null&&seqP<Long.MAX_VALUE&&pOrder<Int.MAX_VALUE&&pCount[ruleContract(old)]==1&&
                        targetRules.none{ruleContract(it)==ruleContract(old)}){
                        val row=old.copy(id=++seqP,order=++pOrder)
                        check(rd.insertRestoredRule(row)==row.id)
                        paragraphMap[old.id]=Ref(old.id,row.id,ruleContract(row),true)
                        receipts.record("rule",old.id.toString(),row.id.toString(),proof(row));applied++
                    }else pending+=pd.names
                }
                bu.sortedBy{it.order}.forEach{old->
                    val existing=bm[old.id]
                    if(!receipts.allows("button",old.id.toString(),existing?.id?.toString(),existing?.let(::proof))){
                        pending+=bd.names;return@forEach
                    }
                    if(existing!=null)buttonMap[old.id]=Ref(old.id,existing.id,buttonContract(existing),receipts.hasMarker("button",old.id.toString()))
                    else if(bReserved!=null&&seqB<Long.MAX_VALUE&&bOrder<Int.MAX_VALUE&&bCount[buttonContract(old)]==1&&
                        targetButtons.none{buttonContract(it)==buttonContract(old)}){
                        val row=old.copy(id=++seqB,order=++bOrder,iconPath="")
                        check(md.insertRestoredButton(row)==row.id)
                        buttonMap[old.id]=Ref(old.id,row.id,buttonContract(row),true)
                        receipts.record("button",old.id.toString(),row.id.toString(),proof(row));applied++
                    }else pending+=bd.names
                    if(old.iconPath.isNotBlank()&&existing?.iconPath!=old.iconPath)pending+=bd.names
                }
                val books=verifiedBook(db,dir,knowledge,source)
                pa.bookRules.forEach{old->
                    val mapped=paragraphMap[old.ruleId];val url=books[old.bookUrl]
                    if(mapped==null||url==null){pending+=pd.names;return@forEach}
                    val current=rd.bookRules(url).firstOrNull{it.ruleId==mapped.targetId}
                    val key=GSON.toJson(listOf(old.bookUrl,old.ruleId))
                    val identity=proof(listOf(url,mapped.targetId))
                    if(!receipts.allows("binding",key,current?.let{identity},current?.let(::proof))){pending+=pd.names;return@forEach}
                    if(current!=null){
                        if(current.enabled!=old.enabled||current.order!=old.order)pending+=pd.names
                    }else{
                        val row=old.copy(bookUrl=url,ruleId=mapped.targetId,enabled=false)
                        rd.insertRestoredBookRule(row)
                        receipts.record("binding",key,identity,proof(row));applied++
                        if(old.enabled)pending+=pd.names
                    }
                }
                pa.vars.forEach{old->
                    val ref=paragraphMap[old.ruleId]
                    if(BackupConfig.ignoreSourceRuntime)return@forEach
                    if(!runtimeApproved||ref==null){pending+=pd.names;return@forEach}
                    val local=rd.varValue(ref.targetId,old.name)
                    val key=GSON.toJson(listOf(old.ruleId,old.name))
                    val target=proof(listOf(ref.targetId,old.name))
                    if(!receipts.allows("var",key,local?.let{target},local?.let(::proof))||local!=null&&local!=old.value){
                        pending+=pd.names;return@forEach
                    }
                    if(local==null){rd.insertRestoredVar(old.copy(ruleId=ref.targetId))
                        receipts.record("var",key,target,proof(old.value));applied++}
                }
                check(!busy());receipts.finish()
            })
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){return Result(all,emptyMap(),emptyMap(),0)}
        // New buttons remain inventory only. Existing explicit local layouts are
        // never replaced; absent layout may be set only to a fully proven old layout.
        if(ld.value!=null&&BackupConfig.keyIsNotIgnore(PreferKey.readMenuButtonLayout)) {
            try{
                val old=parseLayout(ld.value.asString)
                fun mapRef(ref:ReadMenuButtonConfig.ButtonRef):ReadMenuButtonConfig.ButtonRef? {
                    if(ref.iconPath.isNotBlank()||ref.nightIconPath.isNotBlank())return null
                    if(ref.type==ReadMenuButtonConfig.TYPE_BUILTIN)return ref
                    val id=ref.id.toLong()
                    val mapped=buttonMap[id]?:return null
                    // No newly allocated executable button is activated by importing a layout.
                    if(mapped.inserted||db.readMenuCustomButtonDao.get(mapped.targetId)?.let(::buttonContract)!=mapped.contract)return null
                    return ref.copy(id=mapped.targetId.toString())
                }
                val first=old.firstRow.mapNotNull(::mapRef);val second=old.secondRow.mapNotNull(::mapRef)
                require(first.size==old.firstRow.size&&second.size==old.secondRow.size)
                val layout=ReadMenuButtonConfig.ButtonLayout(first,second)
                require(ReadMenuButtonConfig.validRestoredLayout(layout))
                val key=PreferKey.readMenuButtonLayout
                val expectedRaw=expected[key];val actual=current()[key]
                require(actual==expectedRaw && !busy())
                val receipt=RestoreIdentityReceipt(db,q,source.archiveDigest,localEncrypt,localDecrypt,"executable-layout")
                require(receipt.allows("layout",key,actual?.let{key},actual?.let(::proof)))
                if(actual==null){
                    val saved=GSON.toJson(layout)
                    receipt.record("layout",key,key,proof(saved));receipt.prepareMarker()
                    require(!busy()&&commitLayout(expectedRaw,layout)&&current()[key]==saved)
                    db.runInTransaction(Callable{require(current()[key]==saved);receipt.commitRows()})
                    applied++
                }else require(actual is String&&parseLayout(actual)==layout)
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){pending+=ld.names}
        }
        return Result(pending,paragraphMap,buttonMap,applied)
    }
}
