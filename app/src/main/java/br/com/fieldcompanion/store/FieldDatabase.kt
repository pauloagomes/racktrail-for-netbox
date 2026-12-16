package br.com.fieldcompanion.store

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * The encrypted local database (SQLCipher). Version 1: the first schema. Later changes need a
 * Room migration; the data is a cache of NetBox plus the work list, so a destructive migration
 * would only cost the work list and the downloaded sites.
 */
@Database(
    entities = [
        WorkItemEntity::class, SiteEntity::class, DeviceEntity::class, DeviceIpEntity::class,
        RackEntity::class, FloorPlanEntity::class, TileEntity::class,
        LocationEntity::class, PortEntity::class, CableEntity::class, CableTerminationEntity::class,
        PortMappingEntity::class, IpAddressEntity::class,
    ],
    // 2: (site_id, id) keys. 3: full site copies (issue #4), added by MIGRATION_2_3 without
    // touching the saved copies or the work list. 4: where an imported copy came from (issue #16),
    // MIGRATION_3_4. Schemas are exported to app/schemas.
    version = 4,
    exportSchema = true,
)
internal abstract class FieldDatabase : RoomDatabase() {
    abstract fun dao(): StoreDao
}
