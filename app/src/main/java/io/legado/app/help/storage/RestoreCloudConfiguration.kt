package io.legado.app.help.storage

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.legado.app.constant.PreferKey
import io.legado.app.help.book.library.LibraryContainerConfig
import io.legado.app.help.book.library.LibraryContainerManager
import io.legado.app.help.book.library.LibraryCloudPaths
import io.legado.app.lib.cloud.CloudTargetPolicy
import io.legado.app.lib.cloud.S3Config
import io.legado.app.lib.cloud.S3Container
import io.legado.app.lib.cloud.S3ContainerManager
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.CancellationException
import splitties.init.appCtx
import java.io.StringReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.security.DigestOutputStream
import java.math.BigDecimal
import java.net.URI
import java.security.MessageDigest
import java.util.UUID

/**
 * Explicit, dormant account-definition restoration. No ordinary manager
 * upsert/select, connection test, network, export, credentials in UI or
 * activation. Existing local raw rows (including their unknown fields and
 * usage counters), active choices and library source bindings are preserved.
 */
internal object RestoreCloudConfiguration {
    enum class Kind { S3_ACCOUNT, LIBRARY_ACCOUNT }
    data class Row(
        val token:String,val kind:Kind,val stableKey:String,val label:String,
        val sourceValue:String?,val currentValue:String?,val available:Boolean,
        val completionProof:String?
    ) { override fun toString()="CloudAccountRestoreRow(${kind.name})" }
    data class Preview(val rows:List<Row>,val fingerprint:String) {
        override fun toString()="CloudAccountRestorePreview(${rows.size})"
    }
    data class Outcome(val applied:Map<String,String>,val pendingReasons:Set<String>) {
        override fun toString()="CloudAccountRestoreOutcome(${applied.size})"
    }

    private val gson=GsonBuilder().setStrictness(Strictness.STRICT).disableHtmlEscaping().create()
    private const val MAX_ROWS=512
    private const val MAX_JSON=16*1024*1024
    private const val MAX_SECRET=64*1024
    private val scopeKeys=setOf(PreferKey.s3ContainerSelections,PreferKey.libraryS3ContainerSelections)
    private val legacyKeys=setOf(PreferKey.s3Endpoint,PreferKey.s3Region,PreferKey.s3Bucket,PreferKey.s3Prefix,
        PreferKey.s3AccessKey,PreferKey.s3SecretKey,PreferKey.s3SessionToken,PreferKey.s3PathStyle)
    private val observed=legacyKeys+scopeKeys+setOf(PreferKey.s3Containers,PreferKey.libraryS3Containers,
        PreferKey.cloudStorageType,PreferKey.autoSwitchS3Container,
        PreferKey.syncBookProgress,PreferKey.syncBookProgressPlus,PreferKey.exportToWebDav,
        PreferKey.autoCheckNewBackup,PreferKey.syncThemePackages,
        PreferKey.webDavUrl,PreferKey.webDavAccount,PreferKey.webDavPassword,PreferKey.webDavDir)
    private val s3Fields=setOf("id","name","endpoint","bucket","prefix","region","pathStyle","accessKey","secretKey",
        "sessionToken","capacityMb","usedBytes","lastRefreshTime","isFull","enabled")
    private val libraryFields=setOf("container","password","sourceUrls","minUploadChars","dailyUploadLimit","lockedImported")
    private val usageFields=setOf("usedBytes","lastRefreshTime","isFull")

    private data class Stored(val kind:Kind,val raw:JsonObject,val container:S3Container,
                              val library:LibraryContainerConfig?=null) {
        override fun toString()="StoredCloudDefinition"
    }
    private data class Incoming(val kind:Kind,val ordinal:Int,val stableKey:String,val value:Stored?,
                                val problem:String?=null) {override fun toString()="IncomingCloudDefinition"}
    private data class Current(val s3:List<Stored>,val library:List<Stored>,val s3DanglingIds:Set<String>,
                               val libraryDanglingIds:Set<String>,val legacyMaterialized:Boolean) {
        override fun toString()="CurrentCloudDefinitions"
    }
    private data class Addition(val stored:Stored,val proof:String) {override fun toString()="DormantCloudAddition"}
    private data class Plan(val preview:Preview,val current:Current?,val additions:Map<String,Addition>)

    private fun hash(value:Any?):String {
        val digest=MessageDigest.getInstance("SHA-256")
        val discard=object:OutputStream(){
            override fun write(b:Int)=Unit
            override fun write(b:ByteArray,off:Int,len:Int)=Unit
        }
        OutputStreamWriter(DigestOutputStream(discard,digest),Charsets.UTF_8).use{gson.toJson(value,it)}
        return digest.digest().joinToString(""){"%02x".format(it)}
    }
    /** Count without allocating another multi-megabyte UTF-8 copy. */
    private fun checkUtf8(value:String,max:Int){
        require(value.length<=max)
        var bytes=0L;var index=0
        while(index<value.length){
            val c=value[index++]
            bytes+=when{
                Character.isHighSurrogate(c)->{
                    require(index<value.length&&Character.isLowSurrogate(value[index]))
                    index++;4
                }
                Character.isLowSurrogate(c)->error("Invalid Unicode")
                c.code<=0x7f->1
                c.code<=0x7ff->2
                else->3
            }
            require(bytes<=max)
        }
    }
    private fun checkedText(value:String,max:Int,blank:Boolean=false):String {
        checkUtf8(value,max)
        require((blank||value.isNotBlank())&&value==value.trim()&&
            value.none{it.isISOControl()||it=='\ufffd'})
        return value
    }
    private fun id(value:String):String=checkedText(value,256).also{require('/' !in it&&'\\' !in it)}
    private fun secret(value:String,decode:((String)->String)?):String {
        val source=checkedText(value,MAX_SECRET,true)
        if(source.isEmpty()||decode==null)return source
        val decoded=checkedText(decode(source),MAX_SECRET,true)
        require(decoded!=source) // a failed credential decode is never plaintext fallback
        return decoded
    }

    /** Strict JSON with duplicate keys rejected before tree insertion; never
     * let a permissive Gson adapter coerce strings/numbers/booleans. */
    private fun readJson(raw:String):JsonElement {
        checkUtf8(raw,MAX_JSON)
        JsonReader(StringReader(raw)).use{reader->
            reader.strictness=Strictness.STRICT
            var nodes=0
            fun read(depth:Int):JsonElement {
                require(depth<=8&&++nodes<=200_000)
                return when(reader.peek()){
                    JsonToken.BEGIN_OBJECT->JsonObject().also{obj->
                        reader.beginObject()
                        while(reader.hasNext()){
                            val name=reader.nextName()
                            checkUtf8(name,512);require(!obj.has(name))
                            obj.add(name,read(depth+1))
                        }
                        reader.endObject()
                    }
                    JsonToken.BEGIN_ARRAY->JsonArray().also{array->
                        reader.beginArray()
                        while(reader.hasNext())array.add(read(depth+1))
                        reader.endArray()
                    }
                    JsonToken.STRING->JsonPrimitive(reader.nextString().also{checkUtf8(it,MAX_JSON)})
                    JsonToken.BOOLEAN->JsonPrimitive(reader.nextBoolean())
                    JsonToken.NUMBER->JsonPrimitive(BigDecimal(reader.nextString().also{require(it.length<=64)}))
                    JsonToken.NULL->{reader.nextNull();JsonNull.INSTANCE}
                    else->error("Invalid cloud configuration JSON")
                }
            }
            val value=read(0)
            require(reader.peek()==JsonToken.END_DOCUMENT)
            return value
        }
    }

    private fun string(obj:JsonObject,key:String,default:String?=null):String? {
        val value=obj.get(key) ?: return default
        if(value.isJsonNull)return null
        require(value.isJsonPrimitive&&value.asJsonPrimitive.isString)
        return value.asString
    }
    private fun bool(obj:JsonObject,key:String,default:Boolean?=null):Boolean? {
        val value=obj.get(key) ?: return default
        if(value.isJsonNull)return null
        require(value.isJsonPrimitive&&value.asJsonPrimitive.isBoolean)
        return value.asBoolean
    }
    private fun number(obj:JsonObject,key:String,default:Long=0L):Long {
        val value=obj.get(key) ?: return default
        require(value.isJsonPrimitive&&value.asJsonPrimitive.isNumber)
        val decimal=value.asBigDecimal.stripTrailingZeros()
        require(decimal.signum()>=0&&decimal.scale()<=0&&
            decimal.precision().toLong()-decimal.scale().toLong()<=19L)
        val integer=decimal.toBigIntegerExact()
        require(integer.bitLength()<=63)
        return integer.toLong()
    }
    private fun rawString(map:Map<String,*>,key:String):String?{
        if(!map.containsKey(key))return null
        return requireNotNull(map[key] as? String)
    }
    private fun rawBoolean(map:Map<String,*>,key:String):Boolean?{
        if(!map.containsKey(key))return null
        return requireNotNull(map[key] as? Boolean)
    }

    private fun strictEndpoint(raw:String) {
        val endpoint=checkedText(raw,4096)
        val value=if(endpoint.startsWith("http://",true)||endpoint.startsWith("https://",true))endpoint else "https://$endpoint"
        val uri=URI(value)
        require(uri.scheme.equals("https",true)||uri.scheme.equals("http",true))
        require(!uri.host.isNullOrBlank()&&uri.rawUserInfo==null&&uri.rawQuery==null&&uri.rawFragment==null)
        require(uri.port==-1||uri.port in 1..65535)
        require(uri.rawPath.orEmpty().split('/').none{segment->
            val dot=segment.replace(Regex("%2e",RegexOption.IGNORE_CASE),".")
            dot=="."||dot==".."||'\\' in segment||Regex("%2f|%5c",RegexOption.IGNORE_CASE).containsMatchIn(segment)
        })
    }

    private fun parseContainer(obj:JsonObject,decode:((String)->String)?,archived:Boolean,
                               library:Boolean=false):S3Container{
        if(archived)require(obj.keySet().all{it in s3Fields})
        val rawId=id(requireNotNull(string(obj,"id")))
        val endpoint=requireNotNull(string(obj,"endpoint"))
        strictEndpoint(endpoint)
        val bucket=checkedText(string(obj,"bucket","").orEmpty(),1024,true)
        val rawPrefix=checkedText(string(obj,"prefix","legado").orEmpty(),4096,true)
        val region=checkedText(string(obj,"region","us-east-1").orEmpty(),256,true)
        val access=checkedText(requireNotNull(string(obj,"accessKey")),MAX_SECRET)
        val key=secret(requireNotNull(string(obj,"secretKey")),decode).also{require(it.isNotBlank())}
        val token=string(obj,"sessionToken")?.let{secret(it,decode)}?.takeIf{it.isNotBlank()}
        val capacity=number(obj,"capacityMb")
        require(capacity<=Long.MAX_VALUE/(1024L*1024))
        val name=string(obj,"name","").orEmpty().also{require(it.length<=4096)}
        val row=S3Container(rawId,name,endpoint,bucket,
            if(library)rawPrefix.trim('/').ifBlank{LibraryCloudPaths.ROOT_DIR}else rawPrefix,
            region,bool(obj,"pathStyle"),access,key,token,capacity,number(obj,"usedBytes"),
            number(obj,"lastRefreshTime"),bool(obj,"isFull",false)==true,requireNotNull(bool(obj,"enabled",true))).normalized()
        // Pasted path-style/virtual URLs are accepted only when their actual
        // normalized bucket doesn't contradict an explicit archived bucket.
        require(bucket.isBlank()||row.bucket==bucket.trim('/'))
        require(CloudTargetPolicy.target(row.toConfig())!=null)
        row.requireValid()
        return row
    }

    private fun parseLibrary(obj:JsonObject,archived:Boolean,protectedArchive:Boolean):Stored {
        if(archived){
            require(protectedArchive) // historical raw library credentials have no authenticated envelope
            require(obj.keySet().all{it in libraryFields})
        }
        val nested=obj.get("container")?.asJsonObject?:error("Missing library container")
        val row=parseContainer(nested,null,archived,library=true)
        val password=string(obj,"password")?.let{checkedText(it,MAX_SECRET,true)}?.takeIf{it.isNotBlank()}
        val sources=obj.get("sourceUrls")?.let{source->
            require(source.isJsonArray&&source.asJsonArray.size()<=10_000)
            source.asJsonArray.map{
                require(it.isJsonPrimitive&&it.asJsonPrimitive.isString)
                checkedText(it.asString,8192)
            }.also{require(it.distinct().size==it.size)}.toSet()
        }.orEmpty()
        val min=number(obj,"minUploadChars",1500).also{require(it<=Int.MAX_VALUE)}.toInt()
        val daily=number(obj,"dailyUploadLimit").also{require(it<=Int.MAX_VALUE)}.toInt()
        val config=LibraryContainerConfig(row,password,sources,min,daily,requireNotNull(bool(obj,"lockedImported",false)))
        return Stored(Kind.LIBRARY_ACCOUNT,obj,row,config)
    }

    private fun legacyScalar(map:Map<String,*>,decode:((String)->String)?,archived:Boolean):Stored? {
        val endpoint=rawString(map,PreferKey.s3Endpoint)
        val access=rawString(map,PreferKey.s3AccessKey)
        val key=rawString(map,PreferKey.s3SecretKey)
        if(endpoint.isNullOrBlank()&&access.isNullOrBlank()){
            if(key.isNullOrBlank()||archived&&decode!=null&&secret(key,decode).isEmpty())return null
        }
        require(!endpoint.isNullOrBlank()&&!access.isNullOrBlank()&&!key.isNullOrBlank())
        val source=JsonObject().apply{
            addProperty("id",S3Container.LEGACY_DEFAULT_ID)
            addProperty("endpoint",endpoint)
            addProperty("bucket",rawString(map,PreferKey.s3Bucket).orEmpty())
            addProperty("region",rawString(map,PreferKey.s3Region).orEmpty())
            addProperty("prefix",rawString(map,PreferKey.s3Prefix)?:"legado")
            addProperty("accessKey",access);addProperty("secretKey",key)
            rawString(map,PreferKey.s3SessionToken)?.let{addProperty("sessionToken",it)}
            rawBoolean(map,PreferKey.s3PathStyle)?.let{addProperty("pathStyle",it)}
            addProperty("enabled",true)
        }
        val parsed=parseContainer(source,decode,archived).let{it.copy(name=it.bucket.ifBlank{"Default"})}
        // Manager's actual legacy materialization produces this same typed row.
        return Stored(Kind.S3_ACCOUNT,gson.toJsonTree(parsed).asJsonObject,parsed)
    }

    private fun array(raw:String?):List<JsonObject> =
        if(raw.isNullOrBlank())emptyList() else readJson(raw).asJsonArray.also{require(it.size()<=MAX_ROWS)}.map{it.asJsonObject}

    private fun selectors(current:Map<String,*>,key:String):Set<String> {
        val raw=rawString(current,key)
        return if(raw.isNullOrBlank())emptySet() else readJson(raw).asJsonObject.entrySet().map{
            require(it.value.isJsonPrimitive&&it.value.asJsonPrimitive.isString);id(it.value.asString)
        }.toSet()
    }

    private fun current(map:Map<String,*>):Current {
        val ordinary=array(rawString(map,PreferKey.s3Containers))
        val legacy=if(ordinary.isEmpty())legacyScalar(map,null,false) else null
        val s3=if(legacy!=null)listOf(legacy) else ordinary.map{Stored(Kind.S3_ACCOUNT,it,parseContainer(it,null,false))}
        val library=array(rawString(map,PreferKey.libraryS3Containers)).map{parseLibrary(it,false,true)}
        require(s3.map{it.container.id}.distinct().size==s3.size&&library.map{it.container.id}.distinct().size==library.size)
        val s3Dangling=selectors(map,PreferKey.s3ContainerSelections)-s3.map{it.container.id}.toSet()
        val libraryDangling=selectors(map,PreferKey.libraryS3ContainerSelections)-library.map{it.container.id}.toSet()
        return Current(s3,library,s3Dangling,libraryDangling,legacy!=null)
    }

    private fun stable(archive:String,kind:Kind,key:String)=hash(listOf("cloud-account-v1",archive,kind.name,key))
    private fun archived(archive:String,map:Map<String,*>,decrypt:(String)->String,protectedArchive:Boolean):List<Incoming> {
        val result=mutableListOf<Incoming>()
        fun add(kind:Kind,key:String,ordinal:Int,value:Stored?,problem:String?=null){
            result+=Incoming(kind,ordinal,stable(archive,kind,key),value,problem)
        }
        fun collect(kind:Kind,key:String,parse:(JsonObject)->Stored){
            try{
                val rows=array(rawString(map,key))
                if(kind==Kind.S3_ACCOUNT&&rows.isEmpty()){
                    val scalar=legacyScalar(map,decrypt,true)
                    if(scalar!=null)add(kind,scalar.container.id,1,scalar)
                    return
                }
                val parsed=rows.mapIndexed{index,obj->
                    try{parse(obj)}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
                }
                val duplicates=parsed.filterNotNull().groupingBy{it.container.id}.eachCount().filterValues{it>1}.keys
                parsed.forEachIndexed{index,row->
                    if(row==null)add(kind,"invalid-$index",index+1,null,
                        if(kind==Kind.LIBRARY_ACCOUNT&&!protectedArchive)"旧版书库账户需重新核验配置" else "归档账户无法核验")
                    else if(row.container.id in duplicates)add(kind,"duplicate-$index",index+1,null,"归档账户标识重复")
                    else add(kind,row.container.id,index+1,row)
                }
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){add(kind,"invalid-list",1,null,"归档账户目录无法核验")}
        }
        // Ignore policy is applied by the actual Restore caller to the raw map.
        collect(Kind.S3_ACCOUNT,PreferKey.s3Containers){obj->Stored(Kind.S3_ACCOUNT,obj,parseContainer(obj,decrypt,true))}
        collect(Kind.LIBRARY_ACCOUNT,PreferKey.libraryS3Containers){obj->parseLibrary(obj,true,protectedArchive)}
        return result
    }

    private fun accountMatches(a:Stored,b:Stored):Boolean =
        a.kind==b.kind&&a.container.toConfig()==b.container.toConfig()&&a.library?.password==b.library?.password

    private fun proof(row:Stored):String {
        val raw=row.raw.deepCopy()
        val actual=if(row.kind==Kind.S3_ACCOUNT)raw else raw.getAsJsonObject("container")
        usageFields.forEach(actual::remove)
        return hash(listOf(row.kind.name,raw))
    }
    private fun currentFingerprint(local:Current?,map:Map<String,*>):String =
        hash(listOf(observed.filterNot{it==PreferKey.s3Containers||it==PreferKey.libraryS3Containers}
            .sorted().map{listOf(it,map.containsKey(it),map[it])},
            if(local==null)listOf(map[PreferKey.s3Containers],map[PreferKey.libraryS3Containers])
            else listOf(local.s3.map(::proof),local.library.map(::proof),local.legacyMaterialized)))
    private fun safeLabel(value:Stored?,ordinal:Int,kind:Kind):String {
        val fallback=if(kind==Kind.S3_ACCOUNT)"S3 容器 $ordinal" else "书库容器 $ordinal"
        if(value==null)return fallback
        val name=value.container.name.trim()
        val secrets=listOfNotNull(value.container.accessKey,value.container.secretKey,value.container.sessionToken,value.library?.password)
            .filter{it.isNotBlank()}
        if(name.isBlank()||name.length>80||name.any{!it.isLetterOrDigit()&&it !in " -_.()[]·"}||
            secrets.any{secret->name==secret||secret.length>=4&&name.contains(secret)})return fallback
        return name
    }
    private fun target(row:Stored)=checkNotNull(CloudTargetPolicy.target(row.container.toConfig()))
    private fun dormant(source:Stored,id:String):Stored {
        val container=source.container.copy(id=id,enabled=false,usedBytes=0,lastRefreshTime=0,isFull=false)
        val library=source.library?.copy(container=container,sourceUrls=emptySet())
        return Stored(source.kind,gson.toJsonTree(library?:container).asJsonObject,container,library)
    }

    private fun plan(archive:String,incoming:List<Incoming>,map:Map<String,*>):Plan {
        val local=try{current(map)}catch(_:Exception){null}
        val fingerprint=currentFingerprint(local,map)
        val additions=linkedMapOf<String,Addition>()
        val rows=incoming.map{incomingRow->
            val source=incomingRow.value
            val label=safeLabel(source,incomingRow.ordinal,incomingRow.kind)
            // Opaque token binds both archive representation and the actual
            // decoded normalized account, not a decryption guess.
            val token=hash(listOf(archive,incomingRow.stableKey,fingerprint,source?.let{hash(listOf(it.raw,it.library?:it.container))}))
            fun row(sourceText:String?,currentText:String?,available:Boolean=false,completion:String?=null)=
                Row(token,incomingRow.kind,incomingRow.stableKey,label,sourceText,currentText,available,completion)
            if(source==null)return@map row(incomingRow.problem,null)
            if(local==null)return@map row("归档账户已识别","本机目录或选择无法核验")
            val existing=if(source.kind==Kind.S3_ACCOUNT)local.s3 else local.library
            val duplicates=incoming.count{other->other.value?.let{accountMatches(source,it)}==true}
            if(duplicates>1)return@map row("归档账户重复","须明确整理原备份")
            val exact=existing.filter{accountMatches(source,it)}
            // Matching exact credentials and normalized route is not selection
            // authority if multiple current rows satisfy the same account.
            if(exact.size>1)return@map row("归档账户已识别","本机匹配位置不唯一")
            if(exact.size==1){
                val matched=exact.single()
                return@map row("同一账户已在本机保存",
                    if(matched.container.enabled)"保留当前启用与路由状态；关联与归档启用选项待核验"
                    else "保留当前停用状态；关联与归档启用选项待核验",completion=proof(matched))
            }
            if(existing.size>=MAX_ROWS)return@map row("归档账户","本机容器目录已满")
            val conflict=existing.any{it.container.id==source.container.id||CloudTargetPolicy.overlaps(target(it),target(source))} ||
                incoming.any{other->other.stableKey!=incomingRow.stableKey&&other.value?.let{
                    it.kind==source.kind&&CloudTargetPolicy.overlaps(target(it),target(source))
                }==true}||
                source.container.id in (if(source.kind==Kind.S3_ACCOUNT)local.s3DanglingIds else local.libraryDanglingIds)
            val chosenId=if(conflict)UUID.nameUUIDFromBytes(("legado-cloud-dormant:"+incomingRow.stableKey).toByteArray()).toString()
                else source.container.id
            if(existing.any{it.container.id==chosenId})return@map row("归档账户","此前保留副本已变化，不重新创建")
            if(source.kind==Kind.LIBRARY_ACCOUNT){
                val newTarget=target(source)
                // A disabled library boundary still protects private backup
                // routing in the actual C0 guard. Do not newly block an
                // already-configured ordinary target by restoring this copy.
                if(local.s3.any{ordinary->
                    CloudTargetPolicy.overlaps(target(ordinary),newTarget)&&
                        local.library.none{CloudTargetPolicy.overlaps(target(ordinary),target(it))}
                })return@map row("归档书库位置","会改变现有私密备份保护边界，保持待处理")
            }
            val saved=dormant(source,chosenId)
            additions[token]=Addition(saved,proof(saved))
            row(if(source.kind==Kind.LIBRARY_ACCOUNT)"保存为停用副本；书源关联待核验" else "保存为停用账户",
                if(conflict)"存在标识或位置冲突；保留现有账户" else "不改变本机启用、默认或同步设置",true)
        }
        return Plan(Preview(rows,hash(listOf(fingerprint,rows.map{listOf(it.token,it.available,it.completionProof)}))),local,additions)
    }

    fun preview(archiveDigest:String,values:Map<String,*>,current:Map<String,*>,
                archiveDecrypt:(String)->String,protectedArchive:Boolean):Preview {
        require(archiveDigest.matches(Regex("[0-9a-f]{64}")))
        return plan(archiveDigest,archived(archiveDigest,values,archiveDecrypt,protectedArchive),current).preview
    }

    /** Actual verified commit, same manager locks as normal writers in the
     * existing S3 -> library order. Only catalog keys are written; no selector,
     * account activation, event, remote validation or usage accounting. */
    fun apply(archiveDigest:String,values:Map<String,*>,expected:Map<String,*>,approved:Set<String>,
              archiveDecrypt:(String)->String,protectedArchive:Boolean,beforeWrite:()->Unit={},busy:()->Boolean):Outcome {
        require(archiveDigest.matches(Regex("[0-9a-f]{64}")))
        if(approved.isEmpty())return Outcome(emptyMap(),emptySet())
        // Decode only within the already authenticated restore operation and
        // never under both manager locks.
        val incoming=archived(archiveDigest,values,archiveDecrypt,protectedArchive)
        val before=plan(archiveDigest,incoming,expected)
        require(approved.all{it in before.additions}){"云账户恢复选择已变化"}
        check(!busy()){"请先结束正在进行的任务"}
        val prefs=appCtx.defaultSharedPreferences
        return S3ContainerManager.withRestoreWriteLock {
            LibraryContainerManager.withRestoreWriteLock libraryLock@ {
                val exactBefore=prefs.all
                val live=plan(archiveDigest,incoming,exactBefore)
                require(live.preview.fingerprint==before.preview.fingerprint&&approved.all{it in live.additions}){"云账户配置已变化，请重新预览"}
                val local=checkNotNull(live.current)
                val additions=approved.map{live.additions.getValue(it).stored}
                val s3New=additions.filter{it.kind==Kind.S3_ACCOUNT}
                val libraryNew=additions.filter{it.kind==Kind.LIBRARY_ACCOUNT}
                require(local.s3.size+s3New.size<=MAX_ROWS&&local.library.size+libraryNew.size<=MAX_ROWS)
                require((local.s3+s3New).map{it.container.id}.distinct().size==local.s3.size+s3New.size&&
                    (local.library+libraryNew).map{it.container.id}.distinct().size==local.library.size+libraryNew.size)
                require(libraryNew.none{lib->s3New.any{ordinary->CloudTargetPolicy.overlaps(target(lib),target(ordinary))}}){
                    "选择的账户存在私密与共享边界冲突，请分别审阅"
                }
                require(libraryNew.none{lib->local.s3.any{ordinary->
                    CloudTargetPolicy.overlaps(target(lib),target(ordinary))&&
                        local.library.none{CloudTargetPolicy.overlaps(target(ordinary),target(it))}
                }}){"书库位置会改变现有私密备份保护边界"}
                fun json(items:List<Stored>):String=gson.toJson(items.map{it.raw}).also{checkUtf8(it,MAX_JSON)}
                val edit=prefs.edit()
                val ordinaryJson=if(s3New.isEmpty())null else json(local.s3+s3New)
                val libraryJson=if(libraryNew.isEmpty())null else json(local.library+libraryNew)
                ordinaryJson?.let{edit.putString(PreferKey.s3Containers,it)}
                libraryJson?.let{edit.putString(PreferKey.libraryS3Containers,it)}
                // Write durable operation intent only after the actual manager-CAS
                // and combined-boundary preconditions pass. The callback is file-only
                // (no Room queries, manager locks, or network).
                beforeWrite()
                // Manager locks serialize ordinary account/selection writers.
                // Independent authority (for example active WebDAV settings)
                // can still change during marker IO. Recheck exact observed
                // raw values immediately before committing the dormant copies.
                // An already-written marker is intentionally left ambiguous.
                val exactNow=prefs.all
                require(observed.all{key->exactBefore.containsKey(key)==exactNow.containsKey(key)&&
                    exactBefore[key]==exactNow[key]}){"云账户配置已变化，请重新预览"}
                BackupConfigurationOwner.invalidate()
                if(!edit.commit())return@libraryLock Outcome(emptyMap(),setOf("本机云账户保存未确认，未改变选择或启用设置"))
                val actual=prefs.all
                if(ordinaryJson!=null&&actual[PreferKey.s3Containers]!=ordinaryJson||
                    libraryJson!=null&&actual[PreferKey.libraryS3Containers]!=libraryJson)
                    return@libraryLock Outcome(emptyMap(),setOf("本机云账户保存结果已变化，请重新审阅"))
                val after=plan(archiveDigest,incoming,actual)
                val applied=linkedMapOf<String,String>()
                before.preview.rows.filter{it.token in approved}.forEach{row->
                    val wanted=live.additions.getValue(row.token).proof
                    val verified=after.preview.rows.singleOrNull{it.stableKey==row.stableKey}?.completionProof
                    if(verified==wanted)applied[row.stableKey]=wanted
                }
                Outcome(applied,buildSet{
                    if(applied.size!=approved.size)add("部分已保存账户的身份仍待核验")
                    add("新账户以停用副本保存；启用、默认位置、同步开关及书源关联尚未变更")
                })
            }
        }
    }
}
