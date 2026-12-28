package com.simplestarter.rustrover.core.event

import com.simplestarter.rustrover.core.base.parse.matchesWord
import com.simplestarter.rustrover.core.base.parse.skipTriviaForward

/** simple-starter 事件监听与发布相关标识。 */
object EventMacros {
    const val EVENT_LISTENER = "event_listener"
    const val LISTENER_TRAIT = "EventListener"
    const val ON_EVENT = "on_event"
    const val PUBLISH_EVENT = "publish_event"
    const val PUBLISH = "publish"

    fun sourceMayContainEventData(text: String): Boolean {
        if (text.contains(EVENT_LISTENER) || text.contains(PUBLISH_EVENT)) return true
        var dot = text.indexOf('.')
        while (dot >= 0) {
            if (dot + 1 < text.length && text[dot + 1] != '.') {
                val next = skipTriviaForward(text, dot + 1, text.length)
                if (matchesWord(text, next, text.length, PUBLISH) ||
                    matchesWord(text, next, text.length, PUBLISH_EVENT)
                ) {
                    return true
                }
            }
            dot = text.indexOf('.', dot + 1)
        }
        return false
    }
}
