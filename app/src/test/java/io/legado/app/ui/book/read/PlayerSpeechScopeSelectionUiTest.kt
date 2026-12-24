package io.legado.app.ui.book.read

import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechSelectionScope
import io.legado.app.help.readaloud.speech.SpeechVoiceEngineGroup
import org.junit.Assert.*
import org.junit.Test

class PlayerSpeechScopeSelectionUiTest {
    @Test fun sameDisplayNameHighlightsExactProviderForSelectedScope() {
        val book=SpeechRoute(engineType=SpeechRoute.ENGINE_HTTP,engineValue="10",speakerName="Same",toneID="same-voice")
        val global=book.copy(engineValue="20")
        fun engine(id:String,selected:Boolean):ReadAloudPlayerPanel.TtsEngineUi {
            val group=SpeechVoiceEngineGroup("http:$id","Same","",SpeechRoute.ENGINE_HTTP,id,emptyList())
            return ReadAloudPlayerPanel.TtsEngineUi("Same","",id,selected,group.key,group)
        }
        val a=engine("10",true);val b=engine("20",false)
        val engines=listOf(a,b)
        assertEquals(listOf(true,false),engines.map{engineForSpeechScope(it,book,global,SpeechSelectionScope.CURRENT_BOOK).selected})
        assertEquals(listOf(false,true),engines.map{engineForSpeechScope(it,book,global,SpeechSelectionScope.GLOBAL_DEFAULT).selected})
        assertEquals(listOf(true,false),engines.map{it.selected})
    }
}
