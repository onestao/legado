package io.legado.app.lib.cloud

import io.legado.app.constant.PreferKey
import io.legado.app.help.book.CacheCloudIndex
import io.legado.app.help.book.CacheCloudIndexItem
import io.legado.app.help.book.CacheCloudIndexStore
import io.legado.app.help.book.CacheIndexCodec
import io.legado.app.help.book.library.LibraryContainerManager
import io.legado.app.help.http.syncHttpClient
import io.legado.app.lib.webdav.DefaultWebDavAuthority
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.GSONStrict
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.UrlUtil
import io.legado.app.utils.normalizeFileName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import splitties.init.appCtx
import java.io.File
import java.io.IOException

internal sealed interface CacheIndexRead {
    data class Found(val index:CacheCloudIndex):CacheIndexRead
    object Missing:CacheIndexRead
}

internal class CacheHttpFailure(val status:Int):IOException("云端缓存请求失败（HTTP $status）")

/** A CACHE-only session captures one actual selected route. No mid-operation
 * provider/selection fallback and no ordinary WebDAV auth-clearing side effect.
 * The same guard is checked before dispatch, body IO and after acknowledgement. */
internal class CacheCloudSession private constructor(
    private val backendSetting:String?,
    private val s3:S3Container?,
    private val selectionRaw:String?,
    private val dav:DefaultWebDavAuthority.Snapshot?,
    private val protection:Set<CloudTargetPolicy.Target>?
) {
    private val cfg=s3?.toConfig()
    private val physical=cfg?.let{requireNotNull(CloudTargetPolicy.target(it))}
    private val client by lazy { privateBackupS3Client(syncHttpClient) }
    private val prefs get()=appCtx.defaultSharedPreferences

    // Physical boundary plus account identity, not merely display/logical ID.
    // No raw credential or URL is persisted in the local mirror name.
    val mirrorKey:String="cache-v2:"+S3Signer.sha256Hex(
        (if(dav!=null) listOf("DAV",dav.rootUrl,dav.account)
        else checkNotNull(cfg).let{config->listOf("S3",checkNotNull(s3).id,config.normalizedEndpoint,
            config.normalizedBucket,config.normalizedPrefix,config.normalizedRegion,config.usePathStyle.toString(),
            config.accessKey)}).joinToString("\u0000").toByteArray())

    fun guard() {
        require(backendSetting==prefs.getString(PreferKey.cloudStorageType,null)){"云端缓存目标已变化，请重新选择"}
        if(dav!=null) dav.requireCurrent()
        else require(selectionRaw==prefs.getString(PreferKey.s3ContainerSelections,null)&&
            CloudTargetPolicy.sameRoute(s3,S3ContainerManager.fixedContainerForOperation(s3!!.id))){
            "云端缓存目标已变化，请重新选择"
        }
    }

    private fun guardWrite() {
        guard()
        if(s3!=null){
            val target=checkNotNull(physical)
            val protected=protection?:throw IOException("共享书库边界无法核验，未写入缓存")
            require(protected==LibraryContainerManager.privateBackupProtection()&&
                protected.none{CloudTargetPolicy.overlaps(target.copy(prefix=target.prefix+"books"),it)}){
                "缓存目标与共享书库重叠或无法核验，未写入"
            }
        }
    }

    private fun url(name:String?,directory:Boolean=false):HttpUrl {
        if(name!=null)require(CacheIndexCodec.safeName(name)){"缓存对象名称无效"}
        if(dav!=null){
            val builder=dav.root.newBuilder().addPathSegment("books")
            if(directory)builder.addPathSegment("")
            else builder.addEncodedPathSegment(checkNotNull(name)) // preserve legacy DAV encoded filenames
            return builder.build().also{url->
                dav.requireRequest(url)
                val prefix=dav.root.pathSegments.dropLast(1)+"books"
                val child=url.pathSegments.drop(prefix.size)
                // Encoded dot segments are normalized by HttpUrl. Verify the
                // resulting decoded namespace, never allow a collection/root
                // to become the alleged file target.
                require(url.pathSegments.take(prefix.size)==prefix&&child.size==1 &&
                    (if(directory)child.single().isEmpty()else CacheIndexCodec.safeName(child.single())))
            }
        }
        val config=checkNotNull(cfg)
        val base=config.normalizedEndpoint.toHttpUrl()
        val builder=if(config.usePathStyle)base.newBuilder().addPathSegment(config.normalizedBucket)
            else base.newBuilder().host("${config.normalizedBucket}.${base.host}")
        config.normalizedPrefix.split('/').filter{it.isNotEmpty()}.forEach{
            require(CacheIndexCodec.safeName(it));builder.addPathSegment(it)
        }
        builder.addPathSegment("books").addPathSegment(checkNotNull(name))
        return builder.build()
    }

    private suspend fun <T> request(method:String,target:HttpUrl,payload:S3PreparedPayload?=null,
        contentType:String="application/octet-stream",write:Boolean=false,ifAbsent:Boolean=false,consume:(Response,()->Unit)->T):T {
        val context=currentCoroutineContext()
        fun verify(){context.ensureActive();if(write)guardWrite()else guard();dav?.requireRequest(target)}
        verify()
        val builder=Request.Builder().url(target).header("Accept-Encoding","identity")
        if(dav!=null)builder.header("Authorization",Credentials.basic(dav.account,dav.password))
        when(method){
            "GET"->builder.get()
            "HEAD"->builder.head()
            "DELETE"->builder.delete()
            "MKCOL"->builder.method("MKCOL",null)
            "PUT"->{
                val body=checkNotNull(payload)
                if(cfg!=null)S3Signer.signPrepared(builder,cfg,target,body,contentType.toMediaType(),::verify,ifAbsent)
                else {
                    if(ifAbsent)builder.header("If-None-Match","*")
                    builder.put(object:RequestBody(){
                    override fun contentType()=contentType.toMediaType()
                    override fun contentLength()=body.size
                    override fun isOneShot()=true
                    override fun writeTo(sink:BufferedSink)=body.writeTo(sink.outputStream(),::verify)
                    })
                }
            }
            else->error("Unsupported CACHE method")
        }
        if(cfg!=null&&method!="PUT")S3Signer.sign(builder,cfg,method,target,S3Signer.sha256Hex(ByteArray(0)))
        verify()
        return consumePrivateBackupResponse(client.newCall(builder.build()),::verify){response->consume(response,::verify)}
    }

    private fun status(response:Response,vararg allowed:Int){
        if(response.code !in allowed)throw CacheHttpFailure(response.code)
    }

    suspend fun readIndex():CacheIndexRead=request("GET",url(CacheCloudIndexStore.remoteFileName())){response,verify->
        if(response.code==404)CacheIndexRead.Missing else {
            status(response,200)
            require(response.header("Content-Encoding").let{it==null||it.equals("identity",true)})
            val length=response.body.contentLength()
            require(length<=CacheIndexCodec.MAX_BYTES)
            val src=response.body.source()
            require(!src.request(CacheIndexCodec.MAX_BYTES+1)){"云端缓存索引过大"}
            verify()
            val bytes=src.readByteArray()
            require(length<0||length==bytes.size.toLong()){"云端缓存索引不完整"}
            val index=CacheIndexCodec.decode(bytes)
            // Validate actual backend URL semantics before any mirror update:
            // encoded traversal, collection and reserved-index aliases fail.
            index.items.forEach{verify();candidates(it.zipFileName)}
            CacheIndexRead.Found(index)
        }
    }

    suspend fun refreshMirror():CacheIndexRead=MUTATIONS.withLock {
        val result=readIndex()
        val context=currentCoroutineContext()
        fun verify(){context.ensureActive();guard()}
        verify()
        if(result is CacheIndexRead.Found)CacheCloudIndexStore.writeLocal(result.index.items,mirrorKey,::verify)
        result
    }

    /** True absence is the only empty starting state, and even then do not
     * overwrite a retained nonempty/corrupt mirror of this exact route. */
    suspend fun readIndexForMutation():CacheIndexRead {
        guardWrite()
        val state=readIndex()
        if(state==CacheIndexRead.Missing)
            require(CacheCloudIndexStore.readLocalStrict(mirrorKey).isEmpty()){"云端索引缺失，已保留本机记录；请核查云端文件"}
        guardWrite()
        return state
    }

    internal fun rows(state:CacheIndexRead):List<CacheCloudIndexItem> =when(state){
        is CacheIndexRead.Found->state.index.items
        CacheIndexRead.Missing->emptyList()
    }

    private fun canonicalName(raw:String):String {
        require(CacheIndexCodec.safePackageName(raw))
        val safe=UrlUtil.replaceReservedChar(raw.removeSuffix(".zip").normalizeFileName())
        require(safe.isNotBlank())
        return "$safe.zip".also{require(CacheIndexCodec.safeName(it))}
    }
    private fun candidates(raw:String):List<HttpUrl> {
        require(CacheIndexCodec.safePackageName(raw))
        val withZip=if(raw.endsWith(".zip",true))raw else "$raw.zip"
        val values=linkedSetOf(withZip,raw,canonicalName(raw),canonicalName(withZip))
            .map{url(it)}.distinctBy(::objectIdentity)
        val reserved=objectIdentity(url(CacheCloudIndexStore.remoteFileName()))
        require(values.none{objectIdentity(it)==reserved}){"缓存对象名称与索引冲突"}
        return values
    }

    private fun objectIdentity(url:HttpUrl):List<String> =
        listOf(url.scheme,url.host,url.port.toString())+url.pathSegments

    suspend fun downloadPackage(raw:String,target:File)=withContext(IO){
        val context=currentCoroutineContext()
        val parent=checkNotNull(target.parentFile)
        require(parent.isDirectory&&parent.absoluteFile==parent.canonicalFile&&
            !target.exists()&&target.absoluteFile==target.canonicalFile)
        val published=java.util.concurrent.atomic.AtomicBoolean(false)
        try{
        for(candidate in candidates(raw)){
            val missing=request("GET",candidate){response,verify->
                if(response.code==404)true else {
                    status(response,200)
                    require(response.header("Content-Encoding").let{it==null||it.equals("identity",true)})
                    val length=response.body.contentLength()
                    require(length<=MAX_PACKAGE)
                    if(length>=0)require(length>0&&length<=parent.usableSpace-RESERVE){"缓存下载空间不足"}
                    val part=File.createTempFile("cache-part-",".tmp",parent)
                    var copied=false
                    try{
                        var total=0L
                        part.outputStream().buffered().use{out->
                            val input=response.body.byteStream();val buffer=ByteArray(64*1024)
                            while(true){verify();val n=input.read(buffer);if(n<0)break
                                require(n>0&&n.toLong()<=MAX_PACKAGE-total&&parent.usableSpace>=RESERVE+n)
                                out.write(buffer,0,n);total+=n
                            }
                        }
                        require(total>0&&(length<0||length==total)&&part.length()==total)
                        verify();require(!target.exists())
                        require(total<=parent.usableSpace-RESERVE){"缓存下载空间不足"}
                        // Caller owns the unused private destination; never replace.
                        require(target.createNewFile())
                        published.set(true)
                        try{part.inputStream().use{input->target.outputStream().use{out->
                            val b=ByteArray(64*1024)
                            while(true){verify();val n=input.read(b);if(n<0)break
                                require(n>0&&parent.usableSpace>=RESERVE+n)
                                out.write(b,0,n)
                            }
                        }}
                            require(target.length()==total);verify();copied=true
                        }finally{if(!copied){target.delete();published.set(false)}}
                    }finally{part.delete()}
                    false
                }
            }
            if(!missing){
                try{context.ensureActive();guard();return@withContext}
                catch(e:Throwable){target.delete();throw e}
            }
        }
        throw CacheHttpFailure(404)
        }catch(error:Throwable){
            if(published.get())target.delete()
            throw error
        }
    }

    private suspend fun head(target:HttpUrl):Long?=request("HEAD",target,write=true){response,_->
        if(response.code==404)null else{
            status(response,200,204)
            val size=response.header("Content-Length")?.toLongOrNull()
            if(s3!=null)require(size!=null&&size>=0){"缓存对象大小无法核验"}
            size?.takeIf{it>=0}?:0L
        }
    }

    private suspend fun ensureBooksDirectory(){
        if(dav==null)return
        request("MKCOL",url(null,directory=true),write=true){response,_->status(response,201,405)}
    }

    private fun stageDirectory():File=File(appCtx.cacheDir.canonicalFile,"cache-cloud-payload").apply{
        require(absoluteFile==canonicalFile)
        check(isDirectory||mkdirs())
    }

    private suspend fun put(target:HttpUrl,payload:S3PreparedPayload,oldSize:Long,contentType:String,ifAbsent:Boolean=false){
        request("PUT",target,payload,contentType,write=true,ifAbsent=ifAbsent){response,_->status(response,200,201,204)}
        if(s3!=null)try{
            S3ContainerManager.finishUploadIfCurrent(::guardWrite,emptyList(),s3,payload.size-oldSize)
        }catch(e:CancellationException){throw e}
        catch(_:Exception){throw IOException("缓存对象请求已确认，但目标或用量记录未完成；请重新核验")}
    }

    private fun requireCapacity(delta:Long){
        if(s3==null)return
        guardWrite()
        val current=checkNotNull(S3ContainerManager.fixedContainerForOperation(s3.id))
        val limit=current.capacityBytes()
        if(limit!=null)require(current.usedBytes<=limit&&delta<=limit-current.usedBytes){"缓存目标容量不足，请选择其他目标"}
    }

    private suspend fun objectFor(raw:String):Pair<HttpUrl,Long>?{
        val existing=mutableListOf<Pair<HttpUrl,Long>>()
        candidates(raw).forEach{target->head(target)?.let{existing.add(target to it)}}
        require(existing.size<=1){"存在多个缓存对象别名，未覆盖或删除"}
        return existing.singleOrNull()
    }

    private fun requireUnshared(targets:List<HttpUrl>,items:List<CacheCloudIndexItem>,key:String){
        val identities=targets.mapTo(hashSetOf(),::objectIdentity)
        require(items.none{it.cacheKey!=key&&candidates(it.zipFileName).any{candidate->objectIdentity(candidate) in identities}}){
            "缓存对象仍被其他索引项引用，未覆盖或删除"
        }
    }

    /** No implicit switch; check known index and package identity again before
     * writing either object. Not a cross-device CAS: a new unreferenced generation can remain
     * acknowledged when the later index PUT or local publication fails. */
    suspend fun publish(indexItem:CacheCloudIndexItem,file:File,expected:CacheIndexRead)=MUTATIONS.withLock{
        withContext(IO){
            guardWrite();require(readIndexForMutation()==expected){"云端缓存索引已变化，请重新加载"}
            val existing=rows(expected)
            // Every publish gets a new opaque, immutable-generation name.
            // The existing index and package remain untouched until its new
            // pointer is acknowledged. Old generation/orphan cleanup is a
            // separate, deliberately unimplemented ownership/revalidation task.
            val generation="cache-generation-${java.util.UUID.randomUUID()}.zip"
            val targets=candidates(generation)
            requireUnshared(targets,existing,indexItem.cacheKey)
            require(existing.none{it.cacheKey==indexItem.cacheKey &&
                candidates(it.zipFileName).any{old->targets.any{objectIdentity(it)==objectIdentity(old)}}})
            val target=url(generation)
            require(objectFor(generation)==null){"缓存生成名称已存在，未覆盖"}
            val result=indexItem.copy(zipFileName=generation)
            val next=CacheCloudIndex(items=(existing.filterNot{it.cacheKey==result.cacheKey}+result).sortedByDescending{it.updatedAt})
            val bytes=CacheIndexCodec.encode(next)
            val indexTarget=url(CacheCloudIndexStore.remoteFileName())
            val oldIndexSize=if(expected==CacheIndexRead.Missing)0L else head(indexTarget)
                ?:throw IOException("云端缓存索引已变化")
            // No HEAD is necessary when a true GET 404 was observed; reread
            // before writes and never auto-switch to a different account.
            require(file.isFile&&file.length() in 1..MAX_PACKAGE)
            val size=file.length()
            val context=currentCoroutineContext()
            fun verify(){context.ensureActive();guardWrite()}
            requireCapacity(Math.addExact(size,(bytes.size.toLong()-oldIndexSize).coerceAtLeast(0L)))
            val stage=stageDirectory()
            S3PreparedPayload.fromStream(size,stage,RESERVE,MAX_PACKAGE,::verify){file.inputStream()}.use{packagePayload->
                S3PreparedPayload.fromBytes(bytes,stage,RESERVE,CacheIndexCodec.MAX_BYTES,::verify).use{indexPayload->
                    verify()
                    require(readIndexForMutation()==expected){"云端缓存索引已变化，请重新加载"}
                    ensureBooksDirectory()
                    require(objectFor(generation)==null){"缓存生成名称已存在，未覆盖"}
                    put(target,packagePayload,0L,"application/zip",ifAbsent=true)
                    try{
                        require(readIndex()==expected){"云端缓存索引已变化"}
                        put(indexTarget,indexPayload,oldIndexSize,"application/json")
                        verify();CacheCloudIndexStore.writeLocal(next.items,mirrorKey,::verify)
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){throw IOException("缓存包请求已确认，但索引或本机记录未完成；请重新核验，不要换目标重试")}
                }
            }
        }
    }

    /** An exact selected row, not a stale display name. Delete only if no
     * other index row can refer to the physical object. A real 404 is absent;
     * every other failure retains index and mirror. */
    suspend fun delete(key:String,raw:String,updated:Long):Boolean=MUTATIONS.withLock{
        withContext(IO){
            guardWrite()
            val state=readIndexForMutation()
            val existing=rows(state)
            val row=existing.singleOrNull{it.cacheKey==key}
            require(row!=null&&row.zipFileName==raw&&row.updatedAt==updated){"云端缓存索引已变化，请重新加载"}
            requireUnshared(candidates(raw),existing,key)
            val actual=objectFor(raw)
            val next=CacheCloudIndex(items=existing.filterNot{it.cacheKey==key})
            val bytes=CacheIndexCodec.encode(next)
            val indexTarget=url(CacheCloudIndexStore.remoteFileName())
            val oldIndexSize=head(indexTarget)?:throw IOException("云端缓存索引已变化")
            require(readIndex()==state){"云端缓存索引已变化"}
            val context=currentCoroutineContext()
            fun verify(){context.ensureActive();guardWrite()}
            val stage=stageDirectory()
            S3PreparedPayload.fromBytes(bytes,stage,RESERVE,CacheIndexCodec.MAX_BYTES,::verify).use{payload->
                if(actual!=null){
                    val removed=request("DELETE",actual.first,write=true){response,_->
                        status(response,200,204,404);response.code!=404
                    }
                    if(removed&&s3!=null)S3ContainerManager.finishUploadIfCurrent(::guardWrite,emptyList(),s3,-actual.second)
                }
                try{
                    require(readIndex()==state){"云端缓存索引已变化"}
                    put(indexTarget,payload,oldIndexSize,"application/json")
                    verify();CacheCloudIndexStore.writeLocal(next.items,mirrorKey,::verify)
                }catch(e:CancellationException){throw e}
                catch(_:Exception){throw IOException("缓存包删除状态已确认，但索引或本机记录未完成；请重新核验")}
            }
            true
        }
    }

    companion object {
        private val MUTATIONS=Mutex()
        private const val MAX_PACKAGE=5L*1024*1024*1024
        private const val RESERVE=256L*1024*1024

        fun capture(requireNetwork:Boolean=true):CacheCloudSession {
            if(requireNetwork&&!NetworkUtils.isAvailable())throw IOException("网络不可用")
            val prefs=appCtx.defaultSharedPreferences
            val setting=prefs.getString(PreferKey.cloudStorageType,null)
            require(setting.isNullOrBlank()||CloudStorageType.entries.any{it.name.equals(setting,true)}){
                "云端缓存类型无法核验"
            }
            if(CloudStorageType.from(setting)==CloudStorageType.WEBDAV){
                val dav=DefaultWebDavAuthority.current()?:throw IOException("WebDAV 未配置")
                return CacheCloudSession(setting,null,null,dav,null).also{it.guard()}
            }
            val raw=prefs.getString(PreferKey.s3Containers,null)
            val selection=prefs.getString(PreferKey.s3ContainerSelections,null)
            val configured=if(raw.isNullOrBlank())emptyList()else
                requireNotNull(GSONStrict.fromJson(raw,Array<S3Container>::class.java)).map{
                    require(it.id.isNotBlank());it.normalized()
                }
            require(configured.map{it.id}.distinct().size==configured.size)
            val selections=if(selection.isNullOrBlank())emptyMap()else
                requireNotNull(GSONStrict.fromJson(selection,com.google.gson.JsonObject::class.java)).entrySet().associate{
                    require(it.value.isJsonPrimitive&&it.value.asJsonPrimitive.isString);it.key to it.value.asString
                }
            val chosenId=selections[S3ContainerScope.CACHE.key]?:selections[S3ContainerScope.DEFAULT.key]
            val enabled=configured.filter{it.enabled}
            val s3=if(configured.isEmpty())S3ContainerManager.fixedContainerForOperation(chosenId?:S3Container.LEGACY_DEFAULT_ID)
                else if(chosenId!=null)enabled.singleOrNull{it.id==chosenId}
                else enabled.firstOrNull{!it.isFull}?:enabled.firstOrNull()
            require(s3!=null&&s3.enabled){"S3 缓存目标未配置或已停用"}
            s3.requireValid()
            val protection=runCatching{LibraryContainerManager.privateBackupProtection()}.getOrNull()
            return CacheCloudSession(setting,s3,selection,null,protection).also{it.guard()}
        }

        fun mirrorKeyOrUnavailable():String=runCatching{capture(requireNetwork=false).mirrorKey}.getOrDefault("cache-unavailable")
    }
}
