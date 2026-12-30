package com.vpnautoswitch.module.system

import android.content.Context
import com.vpnautoswitch.module.ui.L10n

/**
 * 模块侧（system_server）的提示文案翻译。
 *
 * 模块读不到 App 的 ui_prefs，语言选择通过 [Config] 同步过来（[Config.language]）。
 * 只用于用户可见的 Toast 之类的短提示；运行日志仍保持中文，便于排查。
 */
internal fun moduleText(ctx: Context, zh: String): String =
    L10n.textFor(ConfigRepo.get(ctx).language, zh)

internal fun moduleFormat(ctx: Context, zh: String, vararg args: Any?): String =
    L10n.formatFor(ConfigRepo.get(ctx).language, zh, *args)
