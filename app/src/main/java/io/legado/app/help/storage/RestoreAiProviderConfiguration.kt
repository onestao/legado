package io.legado.app.help.storage

import com.google.gson.JsonElement
import io.legado.app.constant.PreferKey
import io.legado.app.data.AppDatabase
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.main.ai.AiProviderConfig
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AI_API_MODE_CHAT_COMPLETIONS
import io.legado.app.ui.main.ai.AI_API_MODE_RESPONSES
import io.legado.app.utils.GSON
import io.legado.app.utils.GSONStrict
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Callable
import kotlinx.coroutines.CancellationException

/** No network, generic preference write, model guessing, or provider migration.
 * Explicit pending catalogue / route selections use actual stable IDs and CAS. */
internal object RestoreAiProviderConfiguration {
    val catalogueKeys=setOf(PreferKey.aiProviderList,PreferKey.aiModelConfigList)
    private val defaultKeys=setOf(PreferKey.aiCurrentProviderId,PreferKey.aiCurrentModelId)
    private val requiredScenes=setOf(PreferKey.aiAskModelId,PreferKey.aiSummaryModelId,PreferKey.aiReadAloudRoleModelId)
    private val optionalScenes=setOf(PreferKey.aiReadAloudRoleBackupModelId,PreferKey.aiReadAloudAudioModelId,
        PreferKey.aiReadAloudAudioBackupModelId)
    val routeKeys=defaultKeys+requiredScenes+optionalScenes
    val keys=catalogueKeys+routeKeys
    private val legacyKeys=setOf(PreferKey.aiBaseUrl,PreferKey.aiApiKey,PreferKey.aiModelList,PreferKey.aiCurrentModel)
    val observedKeys=keys+legacyKeys
    internal data class Preview(val cataloguePresent:Boolean,val routesPresent:Boolean,val valid:Boolean,
        val catalogueToken:String,val routesToken:String,val fingerprint:String)
    internal data class Result(val catalogueComplete:Boolean,val routesComplete:Boolean,val changed:Int,
        val catalogueProof:String?=null,val routesProof:String?=null)
    private data class Catalog(val providers:List<AiProviderConfig>,val models:List<AiModelConfig>)
    private fun proof(value:Any?)=MessageDigest.getInstance("SHA-256").digest(GSON.toJson(value).toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it)}
    fun completionProof(values:Map<String,*>,catalogue:Boolean)=proof((if(catalogue)catalogueKeys else keys).sorted().map{listOf(it,values[it])})
    private fun snapshot(values:Map<String,*>)=observedKeys.sorted().associateWith{key->listOf(key in values,values[key])}
    private fun <T> rows(value:Any?,type:Class<T>):List<T> {
        if(value==null)return emptyList()
        require(value is String && value.toByteArray(Charsets.UTF_8).size<=16*1024*1024)
        val array=requireNotNull(GSONStrict.fromJson(value,JsonElement::class.java)).asJsonArray
        require(array.size()<=4000)
        return array.map{requireNotNull(GSON.fromJson(it,type))}
    }
    private fun catalog(values:Map<String,*>):Catalog {
        val providers=rows(values[PreferKey.aiProviderList],AiProviderConfig::class.java)
        val models=rows(values[PreferKey.aiModelConfigList],AiModelConfig::class.java)
        require(providers.all{p->p.id.isNotBlank()&&p.id==p.id.trim()&&p.id.length<=256&&
            p.name.isNotBlank()&&p.name==p.name.trim()&&p.name.length<=512&&p.baseUrl==p.baseUrl.trim()&&
            p.apiKey==p.apiKey.trim()&&p.apiMode in setOf(AI_API_MODE_CHAT_COMPLETIONS,AI_API_MODE_RESPONSES)&&
            (p.headers.orEmpty()==p.headers.orEmpty().trim())})
        require(providers.map{it.id}.distinct().size==providers.size)
        val ids=providers.mapTo(hashSetOf()){it.id}
        require(models.all{m->m.id.isNotBlank()&&m.id==m.id.trim()&&m.id.length<=256&&
            m.providerId in ids&&m.modelId.isNotBlank()&&m.modelId==m.modelId.trim()&&m.modelId.length<=1024})
        require(models.map{it.id}.distinct().size==models.size&&models.map{it.providerId to it.modelId}.distinct().size==models.size)
        return Catalog(providers,models)
    }
    private fun filtered(values:Map<String,*>)=values.filterKeys{it in keys&&BackupConfig.keyIsNotIgnore(it)}
    fun preview(archive:String,values:Map<String,*>,current:Map<String,*>):Preview {
        val input=filtered(values)
        val fingerprint=proof(listOf(archive,snapshot(input),snapshot(current)))
        val valid=runCatching{
            catalog(input);catalog(current)
            require(!hasUnmigratedLocal(current))
            input.filterKeys{it in routeKeys}.values.all{it is String}
        }.getOrDefault(false)
        return Preview(input.keys.any{it in catalogueKeys},input.keys.any{it in routeKeys},valid,
            proof(listOf(fingerprint,"catalogue")),proof(listOf(fingerprint,"routes")),fingerprint)
    }

    private fun hasUnmigratedLocal(values:Map<String,*>):Boolean =
        catalogueKeys.all{(values[it] as? String).isNullOrBlank()}&&legacyKeys.any{!(values[it] as? String).isNullOrBlank()}

    fun apply(db:AppDatabase,q:File,archive:String,values:Map<String,*>,expected:Map<String,*>,
              catalogueApproved:Boolean,routesApproved:Boolean,
              encrypt:(String)->String,decrypt:(String)->String,current:()->Map<String,*>,busy:()->Boolean):Result {
        if(!catalogueApproved&&!routesApproved)return Result(true,true,0)
        val incoming=filtered(values)
        var catalogueOk=true;var routesOk=true
        try {
            check(!busy()&&snapshot(current())==snapshot(expected)&&!hasUnmigratedLocal(expected))
            val old=catalog(incoming);val local=catalog(expected)
            val providers=local.providers.associateByTo(linkedMapOf()){it.id}
            val models=local.models.associateByTo(linkedMapOf()){it.id}
            val verifiedProviders=hashSetOf<String>();val verifiedModels=hashSetOf<String>()
            val receipts=db.runInTransaction(Callable {RestoreIdentityReceipt(db,q,archive,encrypt,decrypt,"ai-provider")})
            val updates=linkedMapOf<String,String>()
            old.providers.forEach{p->
                val currentProvider=providers[p.id]
                val valid=receipts.allows("provider",p.id,currentProvider?.id,currentProvider?.let(::proof))
                if(!valid || currentProvider!=null && currentProvider!=p){catalogueOk=false;return@forEach}
                if(currentProvider==p){verifiedProviders+=p.id;return@forEach}
                if(!catalogueApproved){catalogueOk=false;return@forEach}
                providers[p.id]=p;verifiedProviders+=p.id
                receipts.record("provider",p.id,p.id,proof(p))
            }
            old.models.forEach{m->
                val currentModel=models[m.id]
                if(m.providerId !in verifiedProviders ||
                    !receipts.allows("model",m.id,currentModel?.id,currentModel?.let(::proof)) ||
                    currentModel!=null&&currentModel!=m ||
                    models.values.any{it.id!=m.id&&it.providerId==m.providerId&&it.modelId==m.modelId}){
                    catalogueOk=false;return@forEach
                }
                if(currentModel==m){verifiedModels+=m.id;return@forEach}
                if(!catalogueApproved){catalogueOk=false;return@forEach}
                models[m.id]=m;verifiedModels+=m.id
                receipts.record("model",m.id,m.id,proof(m))
            }
            if(catalogueApproved){
                fun reorder(oldIds:List<String>,localIds:List<String>,available:Set<String>,key:String):List<String>{
                    // Never reorder conflicting local catalogue; preserve untouched extra rows.
                    val appendOnly=localIds+available.filter{it !in localIds}
                    if(!catalogueOk)return appendOnly
                    val candidate=oldIds.filter{it in available}+available.filter{it !in oldIds}
                    if(candidate==localIds)return candidate
                    if(receipts.hasMarker("order",key)){
                        // Earlier order is not a new authorization to replace a manual
                        // reorder. New rows may append only; retain pending archived order.
                        catalogueOk=false
                        return appendOnly
                    }
                    if(!receipts.allows("order",key,key,proof(localIds))){catalogueOk=false;return appendOnly}
                    receipts.record("order",key,key,proof(candidate))
                    return candidate
                }
                val pOrder=reorder(old.providers.map{it.id},local.providers.map{it.id},providers.keys,PreferKey.aiProviderList)
                val mOrder=reorder(old.models.map{it.id},local.models.map{it.id},models.keys,PreferKey.aiModelConfigList)
                val pRows=pOrder.map{providers.getValue(it)}
                val mRows=mOrder.map{models.getValue(it)}
                if(pRows!=local.providers)updates[PreferKey.aiProviderList]=GSON.toJson(pRows)
                if(mRows!=local.models)updates[PreferKey.aiModelConfigList]=GSON.toJson(mRows)
            }
            if(routesApproved){
                fun proven(id:String):AiModelConfig?=models[id]?.takeIf{it.id in verifiedModels&&it.providerId in verifiedProviders&&
                    providers[it.providerId]?.baseUrl?.isNotBlank()==true}
                fun stage(key:String,valString:String):Boolean {
                    val before=expected[key] as? String
                    if(before==valString)return true
                    if(!receipts.allows("route",key,before?.let{key},before?.let(::proof)))return false
                    receipts.record("route",key,key,proof(valString));updates[key]=valString
                    return true
                }
                var followAllowed=(expected[PreferKey.aiCurrentModelId] as? String)?.let(::proven)
                    ?.providerId==expected[PreferKey.aiCurrentProviderId] && expected[PreferKey.aiCurrentModelId]!=null
                if(defaultKeys.any{it in incoming}){
                    val p=incoming[PreferKey.aiCurrentProviderId] as? String
                    val m=incoming[PreferKey.aiCurrentModelId] as? String
                    val model=m?.let(::proven)
                    val safe=p!=null&&model?.providerId==p
                    // Both keys must be authorized and committed together; no half-pair.
                    val allowed=safe && defaultKeys.all{key->
                        val before=expected[key] as? String
                        before==incoming[key] || receipts.allows("route",key,before?.let{key},before?.let(::proof))
                    }
                    followAllowed=allowed
                    if(allowed){check(stage(PreferKey.aiCurrentProviderId,checkNotNull(p)));check(stage(PreferKey.aiCurrentModelId,checkNotNull(m)))}
                    else routesOk=false
                }
                (requiredScenes+optionalScenes).filter{it in incoming}.forEach{key->
                    val value=incoming[key] as? String
                    val valid=value!=null && (key in requiredScenes&&value==AppConfig.AI_FOLLOW_DEFAULT&&followAllowed || proven(value)!=null)
                    if(!valid || !stage(key,checkNotNull(value)))routesOk=false
                }
            }
            if(updates.isEmpty()){
                val actual=current()
                check(!busy()&&snapshot(actual)==snapshot(expected))
                return Result(!catalogueApproved||catalogueOk,!routesApproved||routesOk,0,
                    completionProof(actual,true),completionProof(actual,false))
            }
            check(!busy()&&snapshot(current())==snapshot(expected))
            receipts.prepareMarker()
            val expectedKeys=observedKeys.associateWith{expected[it]}
            if(busy()||!AppConfig.commitRestoredAiProviderPreferences(expectedKeys,updates))
                return Result(!catalogueApproved,!routesApproved,0)
            val actual=current()
            if(observedKeys.any{actual[it]!=(updates[it]?:expected[it])})return Result(!catalogueApproved,!routesApproved,0)
            db.runInTransaction(Callable{check(snapshot(current())==snapshot(actual));receipts.commitRows()})
            return Result(!catalogueApproved||catalogueOk,!routesApproved||routesOk,updates.size,
                completionProof(actual,true),completionProof(actual,false))
        }catch(e:CancellationException){throw e}
        catch(_:Exception){return Result(!catalogueApproved,!routesApproved,0)}
    }
}
