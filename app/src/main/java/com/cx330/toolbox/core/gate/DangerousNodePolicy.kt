package com.cx330.toolbox.core.gate

import com.cx330.toolbox.core.snapshot.NodeSnapshot

/**
 * 危险节点否决：不管哪条规则命中，这些节点一律不点。
 *
 * 2026-12-05 引入：B 站搜索框的「清除查询」（viewId=search_close_btn）
 * 被旧通用规则误点，导致搜索词被清空；同类误点还可能把 App 直接退出。
 * 这里用一组「导航/隐私/交易类」词做最后一道保险，正常开屏的「跳过/关闭广告」不会被拦。
 */
object DangerousNodePolicy {

    private val VETO_WORDS = listOf(
        "搜索", "清除", "查询", "输入", "登录", "注册",
        "同意", "允许", "拒绝", "退出", "返回", "首页",
        "关注", "点赞", "收藏", "分享", "下载", "安装",
        "更新", "升级", "购买", "支付", "充值",
    )

    fun reason(node: NodeSnapshot): String? {
        val haystack = listOf(node.text, node.contentDescription, node.viewId)
            .filterNotNull()
            .joinToString(" ")
        if (haystack.isBlank()) return null
        return VETO_WORDS.firstOrNull { haystack.contains(it) }
    }

    fun isDangerous(node: NodeSnapshot): Boolean = reason(node) != null
}
