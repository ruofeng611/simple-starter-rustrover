package com.simplestarter.rustrover.core.event.registry

import com.simplestarter.rustrover.core.base.api.InjectionRules
import com.simplestarter.rustrover.core.base.registry.FileRecord
import com.simplestarter.rustrover.core.base.registry.ProjectRegistry
import com.simplestarter.rustrover.core.event.model.EventRegistryFragment
import com.simplestarter.rustrover.core.event.model.EventSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class EventRegistryFeatureTest {

    private val feature = EventRegistryFeature()

    @Test
    fun `contributes listener and publish summaries`() {
        val listener = FileRecord.parse(
            "src/event/listeners.rs",
            """
                #[event_listener]
                impl EventListener<UserLoginEvent> for LoginAuditListener {
                    async fn on_event(&self, event: &UserLoginEvent) {}
                }

                #[event_listener]
                impl EventListener<UserLoginEvent> for LoginEmailNotifier {
                    async fn on_event(&self, event: &UserLoginEvent) {}
                }
            """.trimIndent(),
            features = listOf(feature),
        )
        val publisher = FileRecord.parse(
            "src/controller/user_controller.rs",
            """
                impl UserController {
                    async fn login(&self, publisher: &EventPublisher, event: &UserLoginEvent) {
                        publisher.publish_event(event).await;
                    }
                }
            """.trimIndent(),
            features = listOf(feature),
        )
        val plain = FileRecord.parse("src/plain.rs", "fn main() {}\n", features = listOf(feature))

        assertTrue(plain.features.isEmpty())
        val listenerFragment = assertNotNull(
            listener.features[EventRegistryFeature.ID] as? EventRegistryFragment,
        )
        assertEquals(
            listOf("UserLoginEvent", "UserLoginEvent"),
            listenerFragment.listeners.map { it.eventType },
        )

        val snapshot = ProjectRegistry(listOf(listener, publisher, plain), features = listOf(feature)).snapshot()
        val events = assertNotNull(snapshot.feature<EventSnapshot>(EventRegistryFeature.ID))
        assertEquals(
            listOf(
                "src/event/listeners.rs" to "LoginAuditListener",
                "src/event/listeners.rs" to "LoginEmailNotifier",
            ),
            events.listeners.map { it.filePath to it.listenerType },
        )
        assertEquals(listOf(0, 1), events.listeners.map { it.index })
        assertEquals(listOf("src/controller/user_controller.rs"), events.publishSites.map { it.filePath })
        assertEquals(listOf("UserLoginEvent"), events.publishSites.map { it.eventType })
        assertEquals(listOf(0), events.publishSites.map { it.index })
    }

    @Test
    fun `stores fragment and reuses snapshot on position-only edits`() {
        val source = """
            #[event_listener]
            impl EventListener<OrderCreatedEvent> for OrderAuditListener {
                async fn on_event(&self, event: &OrderCreatedEvent) {}
            }

            fn notify(publisher: &EventPublisher, event: &OrderCreatedEvent) {
                publisher.publish_event(event).await;
            }
        """.trimIndent()
        val shiftedSource = "\n\n$source"

        val first = FileRecord.parse("src/event.rs", source, features = listOf(feature))
        val fragment = assertNotNull(first.features[EventRegistryFeature.ID] as? EventRegistryFragment)
        assertEquals(listOf("OrderCreatedEvent"), fragment.listeners.map { it.eventType })
        assertEquals(listOf("OrderCreatedEvent"), fragment.publishSites.map { it.eventType })

        val shifted = FileRecord.parse("src/event.rs", shiftedSource, features = listOf(feature))
        val shiftedFragment = assertNotNull(shifted.features[EventRegistryFeature.ID] as? EventRegistryFragment)
        assertTrue(fragment.listeners.single().eventTypeStart != shiftedFragment.listeners.single().eventTypeStart)
        assertEquals(feature.structuralKey(fragment), feature.structuralKey(shiftedFragment))

        val registry = ProjectRegistry(listOf(first), features = listOf(feature))
        val before = registry.snapshot()
        val beforeEvents = assertNotNull(before.feature<EventSnapshot>(EventRegistryFeature.ID))

        assertTrue(registry.put(shifted))
        val afterShift = registry.snapshot()
        assertEquals(before.structureVersion, afterShift.structureVersion)
        assertSame(beforeEvents, afterShift.feature<EventSnapshot>(EventRegistryFeature.ID))

        val addedPublish = FileRecord.parse(
            "src/event.rs",
            shiftedSource.replace(
                "publisher.publish_event(event).await;",
                "publisher.publish_event(event).await;\n    publisher.publish(event).await;",
            ),
            features = listOf(feature),
        )
        assertTrue(registry.put(addedPublish))
        val afterChange = registry.snapshot()
        assertEquals(before.structureVersion + 1, afterChange.structureVersion)
        val changedEvents = assertNotNull(afterChange.feature<EventSnapshot>(EventRegistryFeature.ID))
        assertEquals(2, changedEvents.publishSites.size)
    }

    @Test
    fun `preserves duplicate event summaries with fragment indices`() {
        val source = """
            async fn publishBoth(a: &EventPublisher, event: &PaymentReceivedEvent) {
                a.publish_event(event).await;
                a.publish_event(event).await;
            }
        """.trimIndent()
        val record = FileRecord.parse("src/publish.rs", source, features = listOf(feature))
        val snapshot = ProjectRegistry(listOf(record), features = listOf(feature)).snapshot()
        val events = assertNotNull(snapshot.feature<EventSnapshot>(EventRegistryFeature.ID))

        assertEquals(listOf(0, 1), events.publishSites.map { it.index })
        assertEquals(listOf("PaymentReceivedEvent", "PaymentReceivedEvent"), events.publishSites.map { it.eventType })
    }

    @Test
    fun `produces no snapshot or injection rules without event data`() {
        assertEquals(false, feature.mayHaveData("fn main() {}\n"))
        assertNull(feature.parse("fn main() {}\n"))
        assertNull(feature.buildSnapshot(emptyMap()))
        assertEquals(InjectionRules.NONE, feature.injectionRules(null))
        assertEquals(InjectionRules.NONE, feature.injectionRules("unexpected"))
    }
}
