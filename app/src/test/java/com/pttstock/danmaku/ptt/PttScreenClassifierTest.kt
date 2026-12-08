package com.pttstock.danmaku.ptt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PttScreenClassifierTest {

    @Test
    fun `Stock board list with response and push hints is NOT misclassified as article viewer`() {
        val boardScreen = """
            【板主:modA/modB/modC】[股票] 測試看板
            [→]閱讀 [z]精華區 [Tab]文摘 [s]選擇看板 [b]進板 [i]看板設定
              編號    日期 作  者      文  章  標  題
             212626 +  112/08 userA       □ [標的] 範例標的測試
            ●12627 +   12/08 userB       □ [情報] 範例營收測試
                 ★ =爆12/08 hostBot     □ [閒聊] 2026/12/08 盤後
             文章列表  (^P)發表 (y)回應 (X)推文 (d)刪除 (→)閱讀 (b)進板
        """.trimIndent()

        assertTrue(PttWebSocketClient.isBoardListScreen(boardScreen))
        assertFalse(PttWebSocketClient.isArticleViewerScreen(boardScreen))
        assertFalse(PttWebSocketClient.isLiveModePrompt(boardScreen))
    }

    @Test
    fun `live mode confirmation prompt takes precedence over board list`() {
        val promptScreen = """
            【板主:modA/modB/modC】[股票] 測試看板
            [→]閱讀 [z]精華區 [Tab]文摘 [s]選擇看板 [b]進板 [i]看板設定
            ● 2125 m爆12/08 hostBot     □ [閒聊] 2026/12/08 盤中
            要直接進入實況模式看新推文嗎？ [Y/n]:
        """.trimIndent()

        assertTrue(PttWebSocketClient.isLiveModePrompt(promptScreen))
        assertFalse(PttWebSocketClient.isBoardListScreen(promptScreen))
        assertFalse(PttWebSocketClient.isArticleViewerScreen(promptScreen))
    }

    @Test
    fun `normal article viewer screen is classified accurately`() {
        val articleScreen = """
            推 traderA     : 衝啊！                                          12/08 21:55
            → traderB     : 準備起飛                                        12/08 21:56
             瀏覽 第 98/98 頁 (100%)  目前顯示: 第 1200~1222 行  (y)回應(X%)推文(h)說明(←)離開
        """.trimIndent()

        assertTrue(PttWebSocketClient.isArticleViewerScreen(articleScreen))
        assertFalse(PttWebSocketClient.isBoardListScreen(articleScreen))
        assertFalse(PttWebSocketClient.isNativeLiveModeStatusBar(articleScreen.lines().last()))
    }

    @Test
    fun `native live mode article viewer is recognized as both article viewer and live status`() {
        val liveArticleScreen = """
            推 traderA     : 實況模式超順！                                  12/08 21:57
             實況 第 98/98 頁 (100%)  目前顯示: 第 1201~1223 行  (y)回應(X%)推文(h)說明(←)離開
        """.trimIndent()

        assertTrue(PttWebSocketClient.isArticleViewerScreen(liveArticleScreen))
        assertTrue(PttWebSocketClient.isNativeLiveModeStatusBar(liveArticleScreen.lines().last()))
        assertFalse(PttWebSocketClient.isBoardListScreen(liveArticleScreen))
    }
}
