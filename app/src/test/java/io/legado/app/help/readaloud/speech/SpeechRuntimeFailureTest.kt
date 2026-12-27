package io.legado.app.help.readaloud.speech

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

import org.junit.Test

/** Diagnostic classification only; no durable health, network or provider fixture. */
class SpeechRuntimeFailureTest {
    private fun eq(a:SpeechRuntimeFailure,b:SpeechRuntimeFailure,why:String){check(a==b){"$why: expected=$b actual=$a"}}
    private fun classify(error:Throwable?=null,status:Int?=null,prefetch:Boolean=false,attempted:Boolean=true,local:Boolean=false)=
        classifySpeechRuntimeFailure(prefetch,attempted,error,status,local)
    @Test fun testUnattempted(){
        eq(classify(attempted=false),SpeechRuntimeFailure.NOT_ATTEMPTED,"no provider execution")
        eq(classify(SocketTimeoutException(),attempted=false),SpeechRuntimeFailure.NOT_ATTEMPTED,"unattempted cannot blame provider")
        eq(classify(prefetch=true),SpeechRuntimeFailure.PREFETCH,"prefetch has no runtime health authority")
        eq(classify(SocketTimeoutException(),prefetch=true),SpeechRuntimeFailure.PREFETCH,"prefetch failure remains scoped")
    }
    @Test fun testCancel(){
        eq(classify(CancellationException()),SpeechRuntimeFailure.CANCELLED,"typed cancellation")
        eq(classify(InterruptedException()),SpeechRuntimeFailure.CANCELLED,"typed thread interruption")
    }
    @Test fun testTimeoutNetwork(){
        eq(classify(SocketTimeoutException()),SpeechRuntimeFailure.TIMEOUT,"typed timeout")
        eq(classify(ConnectException()),SpeechRuntimeFailure.NETWORK,"typed connection")
        eq(classify(UnknownHostException()),SpeechRuntimeFailure.NETWORK,"typed DNS")
    }
    @Test fun testStatuses(){
        eq(classify(status=429),SpeechRuntimeFailure.RATE_LIMITED,"structured rate limit")
        eq(classify(status=401),SpeechRuntimeFailure.AUTH_OR_CONFIG_REVIEW,"auth review not archive")
        eq(classify(status=403),SpeechRuntimeFailure.AUTH_OR_CONFIG_REVIEW,"403 review not permanent identity proof")
        eq(classify(status=408),SpeechRuntimeFailure.TIMEOUT,"typed HTTP timeout")
        eq(classify(status=503),SpeechRuntimeFailure.TEMPORARY_HTTP,"5xx temporary")
    }
    @Test fun testLocalAndUnknown(){
        eq(classify(local=true),SpeechRuntimeFailure.LOCAL_VALIDATION,"explicit local validation")
        val regex=java.util.regex.PatternSyntaxException("bad","[",0)
        eq(classify(regex),SpeechRuntimeFailure.LOCAL_VALIDATION,"typed regex local")
        eq(classify(RuntimeException(regex)),SpeechRuntimeFailure.LOCAL_VALIDATION,"wrapped regex local")
        eq(classify(IOException("write failed")),SpeechRuntimeFailure.UNKNOWN,"generic IO cannot prove provider")
        eq(classify(SSLException("TLS")),SpeechRuntimeFailure.UNKNOWN,"SSL unknown route evidence")
        eq(classify(IllegalStateException("401 invalid 429 timeout")),SpeechRuntimeFailure.UNKNOWN,"text keywords are not typed evidence")
        eq(classify(status=404),SpeechRuntimeFailure.UNKNOWN,"404 alone cannot establish permanent invalid voice")
        eq(classify(),SpeechRuntimeFailure.UNKNOWN,"missing reason unknown")
    }
    @Test fun testNoDurableAuthority(){
        // The diagnostic helper cannot return an archival command or carry a RouteId/config/request.
        // Repeat unknown and typed failure under concurrent arrivals: classification is deterministic
        // and cannot create identity evidence. This is not a production dedup/health-state test.
        val pool=Executors.newFixedThreadPool(8);val start=CountDownLatch(1)
        try{
            val rs=(0 until 32).map{i->pool.submit<SpeechRuntimeFailure>{start.await()
                if(i%2==0)classify(status=429) else classify(IllegalStateException("same message/different attempt"))
            }}
            start.countDown();val actual=rs.map{it.get(5,TimeUnit.SECONDS)}
            check(actual.count{it==SpeechRuntimeFailure.RATE_LIMITED}==16)
            check(actual.count{it==SpeechRuntimeFailure.UNKNOWN}==16)
            check(SpeechRuntimeFailure.entries.none { "ARCHIVE" in it.name || "PERMANENT" in it.name || "WRIT" in it.name })
        }finally{pool.shutdownNow()}
    }
}
