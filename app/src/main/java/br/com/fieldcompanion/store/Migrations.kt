package br.com.fieldcompanion.store

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Schema 2 → 3 (issue #4, full site copies). Additive only: new tables for locations, ports,
 * cables, terminations, port mappings and every IP, and three nullable or defaulted columns. Saved
 * copies and the work list stay; old copies are marked `full_copy = 0` (no connections) until the
 * next refresh. The SQL matches app/schemas/br.com.fieldcompanion.store.FieldDatabase/3.json.
 */
internal val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `sites` ADD COLUMN `full_copy` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `devices` ADD COLUMN `location_id` INTEGER")
        db.execSQL("ALTER TABLE `racks` ADD COLUMN `location_id` INTEGER")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `locations` (`id` INTEGER NOT NULL, `site_id` INTEGER NOT NULL, `name` TEXT NOT NULL, " +
                "`parent_id` INTEGER, PRIMARY KEY(`site_id`, `id`))",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `ports` (`site_id` INTEGER NOT NULL, `kind` TEXT NOT NULL, `id` INTEGER NOT NULL, " +
                "`device_id` INTEGER NOT NULL, `name` TEXT NOT NULL, `sort_index` INTEGER NOT NULL, `cable_id` INTEGER, " +
                "`cable_end` TEXT, `peer_label` TEXT, `via_label` TEXT, PRIMARY KEY(`site_id`, `kind`, `id`))",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_ports_site_id_device_id` ON `ports` (`site_id`, `device_id`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `cables` (`site_id` INTEGER NOT NULL, `id` INTEGER NOT NULL, `label` TEXT, `type` TEXT, " +
                "`color` TEXT, `length` REAL, `length_unit` TEXT, `description` TEXT, PRIMARY KEY(`site_id`, `id`))",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `cable_terminations` (`site_id` INTEGER NOT NULL, `cable_id` INTEGER NOT NULL, " +
                "`cable_end` TEXT NOT NULL, `term_kind` TEXT NOT NULL, `object_id` INTEGER NOT NULL, `device_id` INTEGER, " +
                "`device_name` TEXT, `port_name` TEXT, PRIMARY KEY(`site_id`, `cable_id`, `cable_end`, `term_kind`, `object_id`))",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `port_mappings` (`site_id` INTEGER NOT NULL, `front_port_id` INTEGER NOT NULL, " +
                "`front_position` INTEGER NOT NULL, `rear_port_id` INTEGER NOT NULL, `rear_position` INTEGER NOT NULL, " +
                "PRIMARY KEY(`site_id`, `front_port_id`, `front_position`, `rear_port_id`, `rear_position`))",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_port_mappings_site_id_rear_port_id` ON `port_mappings` (`site_id`, `rear_port_id`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `ip_addresses` (`site_id` INTEGER NOT NULL, `id` INTEGER NOT NULL, `device_id` INTEGER NOT NULL, " +
                "`interface_id` INTEGER, `address` TEXT NOT NULL, `vrf_id` INTEGER, `vrf_name` TEXT, `dns_name` TEXT, " +
                "PRIMARY KEY(`site_id`, `id`))",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_ip_addresses_site_id_device_id` ON `ip_addresses` (`site_id`, `device_id`)")
    }
}

/**
 * Schema 3 → 4 (issue #16, site packages). Three nullable columns on `sites`: when a copy was
 * imported from a package, who exported it and when the package expires, so the screen can label it
 * and packages-only mode can delete it. Existing copies are downloads and
 * stay as they are (null). The SQL matches app/schemas/br.com.fieldcompanion.store.FieldDatabase/4.json.
 */
internal val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `sites` ADD COLUMN `imported_at` INTEGER")
        db.execSQL("ALTER TABLE `sites` ADD COLUMN `exported_by` TEXT")
        db.execSQL("ALTER TABLE `sites` ADD COLUMN `package_expires_at` INTEGER")
    }
}
