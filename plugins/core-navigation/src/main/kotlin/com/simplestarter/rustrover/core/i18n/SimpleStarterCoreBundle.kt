package com.simplestarter.rustrover.core.i18n

import com.intellij.AbstractBundle

object SimpleStarterCoreBundle : AbstractBundle("messages.SimpleStarterCoreBundle") {
    fun text(key: String, vararg params: Any): String = getMessage(key, *params)
}
