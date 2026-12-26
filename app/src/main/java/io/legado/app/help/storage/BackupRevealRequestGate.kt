package io.legado.app.help.storage

import android.app.Activity
import android.os.SystemClock

/**
 * Ephemeral UI authorization, not a replacement for Android's credential challenge or
 * a cryptographic key policy. Only the real ActivityResult callback may feed production.
 * Neither a pending request nor an authorization is saved across process/fragment recreation.
 */
internal class BackupRevealRequestGate(
    private val nowMillis:()->Long={SystemClock.elapsedRealtime()}
) {
    private var outstanding=false
    private var discardResult=false
    private var startedAt=0L
    private var grant:Grant?=null

    @Synchronized fun begin():Boolean {
        if(outstanding||grant!=null)return false
        outstanding=true
        discardResult=false
        startedAt=nowMillis()
        return true
    }

    @Synchronized fun acceptDeviceResult(resultCode:Int):Boolean {
        if(!outstanding)return false
        outstanding=false
        val elapsed=nowMillis()-startedAt
        if(discardResult||resultCode!=Activity.RESULT_OK||elapsed !in 0..120_000L){
            discardResult=false
            return false
        }
        grant=Grant(nowMillis(),nowMillis)
        return true
    }

    @Synchronized fun takeGrant():Grant?=grant.also{grant=null}

    /** Call only when launch failed synchronously, before any OS result can arrive. */
    @Synchronized fun launchFailed(){
        outstanding=false
        discardResult=false
        cancelAuthorized()
    }

    @Synchronized fun cancelAuthorized(){
        grant?.revoke()
        grant=null
    }

    /** Invalidated view must not be revived by a late OS result. Keep the pending
     * slot reserved so a late result cannot be confused with a new request. */
    @Synchronized fun invalidateView(){
        if(outstanding)discardResult=true
        cancelAuthorized()
    }

    internal class Grant internal constructor(
        private val issuedAt:Long,
        private val nowMillis:()->Long
    ){
        private var used=false
        @Synchronized internal fun consume():Boolean{
            if(used)return false
            used=true
            return nowMillis()-issuedAt in 0..15_000L
        }
        @Synchronized internal fun revoke(){used=true}
    }
}
