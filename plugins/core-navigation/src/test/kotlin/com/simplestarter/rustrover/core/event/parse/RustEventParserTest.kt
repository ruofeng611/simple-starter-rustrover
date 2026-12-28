package com.simplestarter.rustrover.core.event.parse

import com.simplestarter.rustrover.core.event.EventMacros
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RustEventParserTest {

    @Test
    fun `parses event listener impl with async trait attribute`() {
        val text = """
            #[event_listener]
            #[async_trait::async_trait]
            impl EventListener<UserLoginEvent> for LoginAuditListener {
                async fn on_event(&self, event: &UserLoginEvent) {}
            }
        """.trimIndent()

        val source = RustEventParser.parse(text)

        val listener = source.listeners.single()
        assertEquals("UserLoginEvent", listener.eventType)
        assertEquals("LoginAuditListener", listener.listenerType)
        assertEquals("UserLoginEvent", text.substring(listener.eventTypeStart, listener.eventTypeEnd))
        assertEquals(text.indexOf("LoginAuditListener"), listener.listenerTypeOffset)
        assertEquals(text.indexOf("on_event"), listener.onEventOffset)
        assertTrue(source.publishSites.isEmpty())
    }

    @Test
    fun `parses qualified listener trait and event type`() {
        val text = """
            #[event_listener]
            impl simple_starter_core::EventListener<crate::event::events::OrderCreatedEvent>
                for crate::event::listeners::OrderAuditListener
            {
                async fn on_event(&self, event: &OrderCreatedEvent) {}
            }
        """.trimIndent()

        val listener = RustEventParser.parse(text).listeners.single()

        assertEquals("OrderCreatedEvent", listener.eventType)
        assertEquals("OrderAuditListener", listener.listenerType)
        assertEquals(
            "crate::event::events::OrderCreatedEvent",
            text.substring(listener.eventTypeStart, listener.eventTypeEnd),
        )
        assertEquals(text.indexOf("OrderAuditListener"), listener.listenerTypeOffset)
    }

    @Test
    fun `parses direct struct literal publish call`() {
        val text = """
            impl UserController {
                async fn login(&self) {
                    self.event_publisher
                        .publish_event(&UserLoginEvent { user_id: 10010 })
                        .await
                        .unwrap();
                }
            }
        """.trimIndent()

        val site = RustEventParser.parse(text).publishSites.single()

        assertEquals("UserLoginEvent", site.eventType)
        assertEquals("publish_event", site.callName)
        assertEquals("UserController.login", site.ownerName)
        assertEquals(text.indexOf("publish_event"), site.callOffset)
        assertEquals("UserLoginEvent", text.substring(site.eventTypeStart, site.eventTypeEnd))
    }

    @Test
    fun `parses publish calls inside function-like macro invocation`() {
        val text = """
            impl FileParserController {
                async fn parse(&self) {
                    json_response_wrap!(BasicResponse, {
                        self.event_publisher
                            .publish_event(&UserLoginEvent { user_id: 1 })
                            .await
                            .unwrap();
                    })
                }
            }
        """.trimIndent()

        val site = RustEventParser.parse(text).publishSites.single()

        assertEquals("UserLoginEvent", site.eventType)
        assertEquals("FileParserController.parse", site.ownerName)
        assertEquals("UserLoginEvent", text.substring(site.eventTypeStart, site.eventTypeEnd))
    }

    @Test
    fun `parses local variable parameter and turbofish event types`() {
        val text = """
            async fn publish(event: &OrderCreatedEvent) {
                publisher.publish(event).await;
                let local = &PaymentReceivedEvent { id: 1 };
                publisher.publish_event(local).await;
                publisher.publish_event::<UserLoginEvent>(&other).await;
            }
        """.trimIndent()

        val sites = RustEventParser.parse(text).publishSites

        assertEquals(listOf("OrderCreatedEvent", "PaymentReceivedEvent", "UserLoginEvent"), sites.map { it.eventType })
        assertEquals(listOf("publish", "publish_event", "publish_event"), sites.map { it.callName })
        assertEquals(-1, sites[0].eventTypeStart)
        assertEquals(-1, sites[1].eventTypeStart)
        assertEquals("UserLoginEvent", text.substring(sites[2].eventTypeStart, sites[2].eventTypeEnd))
    }

    @Test
    fun `skips unresolved generic field and cross-function return types`() {
        val text = """
            fn generic<E: AppEvent>(publisher: &EventPublisher, event: &E) {
                publisher.publish_event(event).await;
            }

            impl Service {
                async fn from_field(&self, publisher: &EventPublisher) {
                    let local = self.event.clone();
                    publisher.publish_event(&local).await;
                    publisher.publish_event(&make_event()).await;
                    publisher.publish_event(&self.event).await;
                }
            }
        """.trimIndent()

        assertTrue(RustEventParser.parse(text).publishSites.isEmpty())
    }

    @Test
    fun `ignores event macro names in comments strings and macro definitions`() {
        val text = """
            // #[event_listener] impl EventListener<FakeEvent> for FakeListener {}
            macro_rules! fake {
                () => {
                    publisher.publish_event(&FakeEvent {});
                };
            }

            fn demo() {
                let _ = "#[event_listener] .publish_event(&FakeEvent {})";
                let _ = r#".publish_event(&FakeEvent {})"#;
            }
        """.trimIndent()

        val source = RustEventParser.parse(text)

        assertTrue(source.listeners.isEmpty())
        assertTrue(source.publishSites.isEmpty())
    }

    @Test
    fun `skips macro_rules definitions inside function bodies`() {
        val text = """
            fn demo() {
                macro_rules! fake {
                    () => {
                        publisher.publish_event(&FakeEvent {});
                    };
                }
                publisher.publish_event(&RealEvent {});
            }
        """.trimIndent()

        val sites = RustEventParser.parse(text).publishSites

        assertEquals(listOf("RealEvent"), sites.map { it.eventType })
    }

    @Test
    fun `restores shadowed variables after leaving inner block`() {
        val text = """
            fn publish(publisher: &EventPublisher, event: &UserLoginEvent) {
                {
                    let event = OrderCreatedEvent { id: 1 };
                    publisher.publish_event(event);
                }
                publisher.publish_event(event);
            }
        """.trimIndent()

        val sites = RustEventParser.parse(text).publishSites

        assertEquals(listOf("OrderCreatedEvent", "UserLoginEvent"), sites.map { it.eventType })
    }

    @Test
    fun `skips listener and publish declarations that depend on generic parameters`() {
        val text = """
            #[event_listener]
            impl<E: AppEvent> EventListener<E> for GenericListener {
                async fn on_event(&self, event: &E) {}
            }

            #[event_listener]
            impl<E: AppEvent> EventListener<OrderCreatedEvent> for GenericTypedListener<E> {
                async fn on_event(&self, event: &OrderCreatedEvent) {}
            }

            impl<T: AppEvent> Service<T> {
                async fn emit(&self, publisher: &EventPublisher, event: &T) {
                    publisher.publish_event(event);
                }
            }

            trait Handler<T: AppEvent> {
                fn handle(&self, publisher: &EventPublisher, event: &T) {
                    publisher.publish_event(event);
                }
            }
        """.trimIndent()

        val source = RustEventParser.parse(text)

        assertTrue(source.listeners.isEmpty())
        assertTrue(source.publishSites.isEmpty())
    }

    @Test
    fun `infers root event type for enum variants and associated constructors`() {
        val text = """
            fn publish(publisher: &EventPublisher) {
                publisher.publish_event(&OrderEvent::Created { id: 1 });
                publisher.publish_event(&OrderEvent::Updated(1));
                let local = OrderEvent::Cancelled { id: 2 };
                publisher.publish_event(local);
            }
        """.trimIndent()

        val sites = RustEventParser.parse(text).publishSites

        assertEquals(listOf("OrderEvent", "OrderEvent", "OrderEvent"), sites.map { it.eventType })
        assertEquals("OrderEvent", text.substring(sites[0].eventTypeStart, sites[0].eventTypeEnd))
        assertEquals(-1, sites[2].eventTypeStart)
    }

    @Test
    fun `handles comments around event types and publish calls`() {
        val text = """
            #[event_listener]
            impl EventListener<OrderCreatedEvent /* event */> for AuditListener {
                async fn on_event(&self, event: &OrderCreatedEvent) {}
            }

            fn publish(publisher: &EventPublisher, event: &OrderCreatedEvent) {
                publisher
                    . /* publish */ publish_event(event);
                let local: PaymentReceivedEvent /* type */ = make_event();
                publisher
                    . // line comment
                    publish(local);
            }
        """.trimIndent()

        val source = RustEventParser.parse(text)

        val listener = source.listeners.single()
        assertEquals("OrderCreatedEvent", listener.eventType)
        assertEquals("OrderCreatedEvent", text.substring(listener.eventTypeStart, listener.eventTypeEnd))
        assertEquals(listOf("OrderCreatedEvent", "PaymentReceivedEvent"), source.publishSites.map { it.eventType })
        assertEquals(listOf("publish_event", "publish"), source.publishSites.map { it.callName })
        assertTrue(EventMacros.sourceMayContainEventData(text))
        assertTrue(EventMacros.sourceMayContainEventData("publisher\n  . /* c */ publish(event);"))
        assertFalse(EventMacros.sourceMayContainEventData("fn main() { let publisher = 1; }"))
    }
}
