package com.simplestarter.rustrover.core.event.model

/** `#[event_listener] impl EventListener<E> for Listener` 的声明与实现位置。 */
data class EventListenerImpl(
    val eventType: String,
    val listenerType: String,
    val eventTypeStart: Int,
    val eventTypeEnd: Int,
    val listenerTypeOffset: Int,
    val onEventOffset: Int?,
)

/** 一处事件发布调用；显式事件类型引用时才记录类型区间。 */
data class EventPublishSite(
    val eventType: String,
    val callOffset: Int,
    val callName: String,
    val eventTypeStart: Int,
    val eventTypeEnd: Int,
    val ownerName: String,
)

/** 单文件的事件解析结果。 */
data class EventSource(
    val listeners: List<EventListenerImpl> = emptyList(),
    val publishSites: List<EventPublishSite> = emptyList(),
)

/** 一个事件监听器实现的结构摘要；偏移在查询时从当前文件片段解析。 */
data class EventListenerSummary(
    val filePath: String,
    val eventType: String,
    val listenerType: String,
    val index: Int,
)

/** 一处事件发布的结构摘要；偏移在查询时从当前文件片段解析。 */
data class EventPublishSummary(
    val filePath: String,
    val eventType: String,
    val index: Int,
)

/** 单文件贡献给统一注册表的事件片段。 */
data class EventRegistryFragment(
    val listeners: List<EventListenerImpl>,
    val publishSites: List<EventPublishSite>,
)

/** 项目级事件快照，由各文件的 [EventRegistryFragment] 聚合得到。 */
data class EventSnapshot(
    val listeners: List<EventListenerSummary> = emptyList(),
    val publishSites: List<EventPublishSummary> = emptyList(),
)
