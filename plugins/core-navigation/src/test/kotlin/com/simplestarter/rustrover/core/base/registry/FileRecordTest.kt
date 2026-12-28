package com.simplestarter.rustrover.core.base.registry

import com.simplestarter.rustrover.core.base.model.ConfigStructBinding
import com.simplestarter.rustrover.core.base.model.RegistrationKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class FileRecordTest {

    @Test
    fun `parses config structs bindings and injection from one source`() {
        val text = """
            #[configuration("database")]
            struct DbConfig {
                path: String,
            }

            #[component]
            struct Controller {
                #[inject]
                db: Arc<DbConfig>,
            }

            fn load() {
                let cfg: WebConfig = get_config_to_struct(config, "web")?;
            }
        """.trimIndent()

        val record = FileRecord.parse("src/lib.rs", text)

        assertEquals("src/lib.rs", record.path)
        assertEquals(listOf("DbConfig", "Controller"), record.structs.map { it.name })
        assertEquals("database", record.structs.first().configurationPrefix)
        assertEquals(listOf(ConfigStructBinding("WebConfig", "web")), record.bindings)

        assertEquals(listOf("DbConfig", "Controller"), record.injection.registrations.map { it.typeName })
        assertEquals(RegistrationKind.CONFIGURATION, record.injection.registrations.first().kind)
        val registration = record.injection.registrations.single { it.kind == RegistrationKind.COMPONENT }
        assertEquals("Controller", registration.typeName)
        assertEquals("db", record.injection.sites.single().fieldName)
        assertNotNull(record.injection.sites.single().type)
    }

    @Test
    fun `skips injection parsing when source has no macro keywords`() {
        val record = FileRecord.parse("src/plain.rs", "fn main() {}\n")

        assertEquals("src/plain.rs", record.path)
        assertEquals(emptyList(), record.structs)
        assertEquals(emptyList(), record.bindings)
        assertEquals(emptyList(), record.injection.registrations)
        assertEquals(emptyList(), record.injection.sites)
    }
}
