package com.simplestarter.rustrover.aop.i18n

import com.intellij.AbstractBundle

object SimpleStarterAopBundle : AbstractBundle("messages.SimpleStarterAopBundle") {
    fun text(key: String, vararg params: Any): String = getMessage(key, *params)
}
