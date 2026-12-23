package io.legado.app.ui.book.read.page.provider

import io.legado.app.ui.book.read.page.entities.TextPage
import kotlinx.coroutines.channels.Channel

interface LayoutProgressListener {

    /**
     * 单页排版完成
     */
    fun onLayoutPageCompleted(index: Int, page: TextPage) {}

    /**
     * 全部排版完成
     */
    fun onLayoutCompleted() {}

    /**
     * 排版出现异常
     */
    fun onLayoutException(e: Throwable) {}

}

/** Publish the final chapter state before readers can observe end-of-layout. */
internal fun completeChapterLayout(channel: Channel<TextPage>, listener: LayoutProgressListener?) {
    try {
        listener?.onLayoutCompleted()
    } finally {
        channel.close()
    }
}
