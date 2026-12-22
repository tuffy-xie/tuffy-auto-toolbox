package com.anapocket.auto

/**
 * ANA Pocket 真实 UI 文案候选集。
 * 说明：日文为主，英文为广告 SDK 兜底；所有匹配均为包含匹配（忽略大小写）。
 */
object Sel {
    val BOTTOM_EARN = listOf("ためる")

    // 注意：不能包含裸 "視聴"，否则会命中顶部标签 "広告視聴"
    val WATCH_AD = listOf(
        "視聴する", "広告を見る", "動画を見る", "広告を視聴", "動画を再生",
        "Watch Ad", "Watch Video", "View Ad", "Play Ad"
    )
}
