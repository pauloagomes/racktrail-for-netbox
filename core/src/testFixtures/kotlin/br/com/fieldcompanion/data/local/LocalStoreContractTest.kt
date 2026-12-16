package br.com.fieldcompanion.data.local

import br.com.fieldcompanion.data.model.Device
import br.com.fieldcompanion.data.model.DeviceFilters
import br.com.fieldcompanion.data.model.DeviceRole
import br.com.fieldcompanion.data.model.FloorPlan
import br.com.fieldcompanion.data.model.FloorPlanTile
import br.com.fieldcompanion.data.model.PlanBackground
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.data.model.Rack
import br.com.fieldcompanion.data.model.RackFace
import br.com.fieldcompanion.data.model.Site
import br.com.fieldcompanion.data.model.SiteImportOrigin
import br.com.fieldcompanion.data.model.TileStatus
import br.com.fieldcompanion.data.model.TileTarget
import br.com.fieldcompanion.data.model.TileType
import br.com.fieldcompanion.data.model.WorkItem
import br.com.fieldcompanion.data.model.WorkItemSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Behaviour every [LocalStore] must have. Subclass it and return a new, empty store from
 * [newStore]: `InMemoryLocalStore` runs it in `:core:test`, `RoomLocalStore` in `app/src/androidTest`.
 * Fictitious data only.
 */
abstract class LocalStoreContractTest {

    /** A new, empty store. Called once per test. */
    protected abstract fun newStore(): LocalStore

    /** Optional clean-up after each test (close files, delete databases). */
    protected open fun disposeStore(store: LocalStore) {}

    protected lateinit var store: LocalStore

    @Before fun createStore() { store = newStore() }

    @After fun disposeAfter() { disposeStore(store) }

    /* ---------- work list ---------- */

    @Test fun newStoreIsEmpty() = runTest {
        assertTrue(store.workList().isEmpty())
        assertTrue(store.downloads().isEmpty())
        assertNull(store.site(Samples.SITE_A))
        assertTrue(store.searchDevices("", DeviceFilters(siteId = Samples.SITE_A), 50, 0).items.isEmpty())
    }

    @Test fun workListKeepsOrderCheckedFlagAndSnapshot() = runTest {
        val items = listOf(Samples.work(3, checked = true), Samples.work(1), Samples.work(2))
        store.saveWorkList(items)
        assertEquals(items, store.workList())
    }

    @Test fun savingTheWorkListReplacesThePreviousOne() = runTest {
        store.saveWorkList(listOf(Samples.work(1), Samples.work(2)))
        store.saveWorkList(listOf(Samples.work(2, checked = true)))
        assertEquals(listOf(Samples.work(2, checked = true)), store.workList())
        store.saveWorkList(emptyList())
        assertTrue(store.workList().isEmpty())
    }

    @Test fun workListSnapshotKeepsNulls() = runTest {
        val unracked = WorkItem(9, false, WorkItemSnapshot("AP-X", Samples.SITE_A, "Site A", null, null, 1))
        store.saveWorkList(listOf(unracked))
        assertEquals(listOf(unracked), store.workList())
    }

    /* ---------- sites ---------- */

    @Test fun aSavedSiteReadsBackTheSame() = runTest {
        val a = Samples.siteA(syncedAt = 1_000)
        store.replaceSite(a)
        assertEquals(a.normalized(), store.site(Samples.SITE_A))
        assertEquals(listOf(a.download), store.downloads())
    }

    @Test fun replacingASiteSwapsTheWholeCopy() = runTest {
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        val smaller = Samples.siteA(syncedAt = 2_000).let { s ->
            s.copy(
                devices = s.devices.filter { it.id != Samples.SWITCH_A }, searchIps = s.searchIps - Samples.SWITCH_A,
                tiles = s.tiles.filter { it.target != TileTarget.DeviceTarget(Samples.SWITCH_A) },
            )
        }
        store.replaceSite(smaller)
        assertEquals(smaller.normalized(), store.site(Samples.SITE_A))
        assertEquals(2_000L, store.downloads().single().syncedAtMillis)
        // Nothing of the old copy is left behind, search included.
        assertTrue(store.searchDevices("SW-A", DeviceFilters(), 50, 0).items.isEmpty())
    }

    @Test fun anInvalidSnapshotIsRejectedAndThePreviousCopyStays() = runTest {
        val good = Samples.siteA(syncedAt = 1_000)
        store.replaceSite(good)
        val broken = Samples.siteA(syncedAt = 5_000).let { it.copy(devices = it.devices + it.devices.first()) } // duplicate id
        assertTrue(runCatching { store.replaceSite(broken) }.isFailure)
        assertEquals(good.normalized(), store.site(Samples.SITE_A))
        assertEquals(1_000L, store.downloads().single().syncedAtMillis)
    }

    @Test fun sitesAreIndependent() = runTest {
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        store.replaceSite(Samples.siteB(syncedAt = 3_000))
        store.replaceSite(Samples.siteA(syncedAt = 4_000))
        assertEquals(Samples.siteB(syncedAt = 3_000).normalized(), store.site(Samples.SITE_B))
        assertEquals(mapOf(Samples.SITE_A to 4_000L, Samples.SITE_B to 3_000L), store.downloads().associate { it.siteId to it.syncedAtMillis })
    }

    @Test fun removingASiteDeletesItsCopyOnly() = runTest {
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        store.replaceSite(Samples.siteB(syncedAt = 3_000))
        store.saveWorkList(listOf(Samples.work(Samples.ROUTER_A)))
        store.removeSite(Samples.SITE_A)
        assertNull(store.site(Samples.SITE_A))
        assertEquals(listOf(Samples.SITE_B), store.downloads().map { it.siteId })
        assertTrue(store.searchDevices("RT-A", DeviceFilters(), 50, 0).items.isEmpty())
        assertEquals(1, store.workList().size) // the work list is not touched (FR-13)
        store.removeSite(999) // unknown site: no error
    }

    /* ---------- light reads ---------- */

    @Test fun lightReadsListSitesRolesAndPlansWithoutLoadingACopy() = runTest {
        assertTrue(store.sites().isEmpty())
        assertTrue(store.deviceRoles().isEmpty())
        assertTrue(store.floorPlans().isEmpty())
        store.replaceSite(Samples.siteB(syncedAt = 3_000))
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        assertEquals(listOf(Samples.siteA(1).site, Samples.siteB(1).site), store.sites())
        assertEquals(listOf(Samples.AP, Samples.PANEL, Samples.ROUTER, Samples.SWITCH), store.deviceRoles())
        assertEquals(Samples.siteA(1).normalized().floorPlans, store.floorPlans())
    }

    @Test fun backgroundFilesListsWhatTheSavedCopiesReferTo() = runTest {
        assertTrue(store.backgroundFiles().isEmpty())
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        store.replaceSite(Samples.siteB(syncedAt = 3_000))
        assertEquals(setOf("/data/files/plans/22.png"), store.backgroundFiles())
        store.removeSite(Samples.SITE_A)
        assertTrue(store.backgroundFiles().isEmpty())
    }

    @Test fun siteOfLocatesDevicesRacksAndPlansByKind() = runTest {
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        store.replaceSite(Samples.siteB(syncedAt = 3_000))
        assertEquals(Samples.SITE_A, store.siteOf(StoredObject.DEVICE, Samples.ROUTER_A))
        assertEquals(Samples.SITE_B, store.siteOf(StoredObject.DEVICE, Samples.SWITCH_B))
        assertEquals(Samples.SITE_A, store.siteOf(StoredObject.RACK, 11))
        assertEquals(Samples.SITE_A, store.siteOf(StoredObject.FLOOR_PLAN, 22))
        assertNull(store.siteOf(StoredObject.RACK, Samples.ROUTER_A)) // ids are per kind
        assertNull(store.siteOf(StoredObject.DEVICE, 999))
        store.removeSite(Samples.SITE_A)
        assertNull(store.siteOf(StoredObject.DEVICE, Samples.ROUTER_A))
        assertEquals(listOf(Samples.siteB(1).site), store.sites())
        assertTrue(store.floorPlans().isEmpty())
    }

    @Test fun aDeviceThatMovedSiteIsInBothCopiesAndFoundOnce() = runTest {
        // Download A, then the router moves to B in NetBox (same id, same rack id reused), then B.
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        val router = Samples.siteA(1).devices.first { it.id == Samples.ROUTER_A }
        val b = Samples.siteB(syncedAt = 5_000).let { s ->
            s.copy(
                devices = s.devices + router.copy(siteId = Samples.SITE_B, rackId = 11, position = 10),
                searchIps = mapOf(Samples.ROUTER_A to listOf("198.51.100.200")),
                racks = listOf(Rack(11, "Rack B1", Samples.SITE_B, 42)),
            )
        }
        store.replaceSite(b)                                                  // used to roll back on the global key
        assertEquals(Samples.siteA(syncedAt = 1_000).normalized(), store.site(Samples.SITE_A)) // A still readable
        assertEquals(b.normalized(), store.site(Samples.SITE_B))
        assertEquals(Samples.SITE_B, store.siteOf(StoredObject.DEVICE, Samples.ROUTER_A)) // newest copy
        assertEquals(Samples.SITE_B, store.siteOf(StoredObject.RACK, 11))
        val found = store.searchDevices("RT-A", DeviceFilters(), 50, 0)
        assertEquals(1, found.total)
        val item = found.items.single()
        assertEquals("Site B", item.siteName)
        assertEquals("Rack B1", item.rackName)
        assertEquals(listOf(Samples.ROUTER_A), store.searchDevices("198.51.100.200", DeviceFilters(), 50, 0).items.map { it.device.id })
        assertTrue(store.searchDevices("", DeviceFilters(siteId = Samples.SITE_A), 50, 0).items.none { it.device.id == Samples.ROUTER_A })
        store.removeSite(Samples.SITE_B)
        assertEquals(Samples.SITE_A, store.siteOf(StoredObject.DEVICE, Samples.ROUTER_A)) // back to the old copy
    }

    @Test fun aPlanInTwoCopiesIsListedOnceAndEachCopyKeepsItsTiles() = runTest {
        // Plan 21 moved from A to B (same id, other size and tiles).
        val a = Samples.siteA(syncedAt = 1_000)
        val planB = a.floorPlans.first { it.id == 21L }.copy(siteId = Samples.SITE_B, gridWidth = 40, name = "Moved")
        val tileB = a.tiles.first { it.floorPlanId == 21L }.copy(id = 99, label = "In B", target = null)
        val b = Samples.siteB(syncedAt = 5_000).copy(floorPlans = listOf(planB), tiles = listOf(tileB))
        store.replaceSite(a)
        store.replaceSite(b)
        val listed = store.floorPlans().filter { it.id == 21L }
        assertEquals(listOf(planB), listed)                           // once, from the newest copy
        assertEquals(Samples.SITE_B, store.siteOf(StoredObject.FLOOR_PLAN, 21)) // same precedence
        assertEquals(listOf(99L), store.site(Samples.SITE_B)!!.tiles.filter { it.floorPlanId == 21L }.map { it.id })
        assertTrue(store.site(Samples.SITE_A)!!.tiles.filter { it.floorPlanId == 21L }.none { it.id == 99L })
        assertEquals(listOf(planB), SnapshotIndex(listOf(store.site(Samples.SITE_A)!!, store.site(Samples.SITE_B)!!)).floorPlans().filter { it.id == 21L })
    }

    /* ---------- offline search ---------- */

    @Test fun searchMatchesNameAssetTagAndIPsWithoutCase() = runTest {
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        suspend fun ids(q: String) = store.searchDevices(q, DeviceFilters(), 50, 0).items.map { it.device.id }
        assertEquals(listOf(Samples.ROUTER_A), ids("rt-a"))
        assertEquals(listOf(Samples.ROUTER_A), ids("tag-0001"))
        assertEquals(listOf(Samples.AP_A), ids("192.0.2.10"))         // primary IP
        assertEquals(listOf(Samples.AP_A, Samples.ROUTER_A), ids("192.0.2.1")) // substring: .1 and .10, by name
        assertEquals(listOf(Samples.SWITCH_A), ids("198.51.100.7"))   // extra IP from ipam
        assertTrue(ids("no-such-thing").isEmpty())
    }

    @Test fun searchTreatsWildcardCharactersLiterally() = runTest {
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        // No name has a '%'; only "AP_A-1" has a '_'. As SQL wildcards they would match everything,
        // and "P_A" would also match "PP-A-1".
        assertTrue(store.searchDevices("%", DeviceFilters(), 50, 0).items.isEmpty())
        assertEquals(listOf(Samples.AP_A), store.searchDevices("_", DeviceFilters(), 50, 0).items.map { it.device.id })
        assertEquals(listOf(Samples.AP_A), store.searchDevices("P_A", DeviceFilters(), 50, 0).items.map { it.device.id })
    }

    @Test fun searchFiltersByRoleAndSiteAndListsNames() = runTest {
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        store.replaceSite(Samples.siteB(syncedAt = 3_000))
        val switches = store.searchDevices("", DeviceFilters(roleId = Samples.SWITCH.id), 50, 0)
        assertEquals(setOf(Samples.SWITCH_A, Samples.SWITCH_B), switches.items.map { it.device.id }.toSet())
        val siteB = store.searchDevices("", DeviceFilters(siteId = Samples.SITE_B), 50, 0).items
        assertEquals(listOf(Samples.SWITCH_B), siteB.map { it.device.id })
        val router = store.searchDevices("RT-A", DeviceFilters(), 50, 0).items.single()
        assertEquals("Site A", router.siteName)
        assertEquals("Rack A1", router.rackName)
        assertNull(router.floorPlanName)
        val ap = store.searchDevices("AP_A", DeviceFilters(), 50, 0).items.single()
        assertEquals("Ground floor", ap.floorPlanName)
        assertEquals(Samples.siteA(1).devices.first { it.id == Samples.AP_A }, ap.device)
    }

    @Test fun blankSearchWithoutFiltersIsEmpty() = runTest {
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        val page = store.searchDevices("   ", DeviceFilters(), 50, 0)
        assertTrue(page.items.isEmpty())
        assertEquals(0, page.total)
        assertFalse(page.hasMore)
    }

    @Test fun searchPagesInNameOrderWithoutRepeats() = runTest {
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        val all = store.searchDevices("", DeviceFilters(siteId = Samples.SITE_A), 50, 0)
        assertEquals(all.items.map { it.device.name.lowercase() }.sorted(), all.items.map { it.device.name.lowercase() })
        val first = store.searchDevices("", DeviceFilters(siteId = Samples.SITE_A), 2, 0)
        val second = store.searchDevices("", DeviceFilters(siteId = Samples.SITE_A), 2, 2)
        assertEquals(all.total, first.total)
        assertTrue(first.hasMore)
        assertFalse(second.hasMore)
        assertEquals(all.items, first.items + second.items)
    }

    @Test fun aDeviceFoundByNameAndIPAppearsOnce() = runTest {
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        // "1" is in every name below and in every IP.
        val page = store.searchDevices("1", DeviceFilters(), 50, 0)
        val ids = page.items.map { it.device.id }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(ids.size, page.total)
    }

    /* ---------- sign-out ---------- */

    /* ---------- full copies: staging and connections (issue #4) ---------- */

    private val routerPort = StoredPort(1000, PortKind.INTERFACE, Samples.ROUTER_A, "Gi0/0", 0, cableId = 500, cableEnd = "A", peerLabel = "PANEL-A · Port 1")
    private val panelFront = StoredPort(3000, PortKind.FRONT_PORT, Samples.PANEL_A, "Port 1", 0, cableId = 500, cableEnd = "B")
    private val panelRear = StoredPort(4000, PortKind.REAR_PORT, Samples.PANEL_A, "Rear 1", 0, cableId = 501, cableEnd = "A")
    private val switchPort = StoredPort(1010, PortKind.INTERFACE, Samples.SWITCH_A, "Gi1/0/1", 0, cableId = 501, cableEnd = "B")

    private suspend fun stageFullCopy(syncedAt: Long, ports: List<StoredPort> = listOf(routerPort, switchPort, panelFront, panelRear)): SiteStaging {
        val staging = store.stageSite(Samples.SITE_A)
        staging.addPorts(ports)
        staging.addCables(
            listOf(StoredCable(500, "C-500", "cat6", "2196f3", 2.0, "m"), StoredCable(501, "C-501")),
            listOf(
                CableTermination(500, "A", PortKind.INTERFACE, 1000, Samples.ROUTER_A, "RT-A", "Gi0/0"),
                CableTermination(500, "B", PortKind.FRONT_PORT, 3000, Samples.PANEL_A, "PANEL-A", "Port 1"),
                CableTermination(501, "A", PortKind.REAR_PORT, 4000, Samples.PANEL_A, "PANEL-A", "Rear 1"),
                CableTermination(501, "B", PortKind.INTERFACE, 1010, Samples.SWITCH_A, "SW-A", "Gi1/0/1"),
            ),
        )
        staging.addPortMappings(listOf(PortMapping(3000, 1, 4000, 1)))
        staging.addIpAddresses(listOf(SiteIpAddress(7, Samples.SWITCH_A, 1010, "192.0.2.2/24", dnsName = "sw-a.example.test")))
        return staging
    }

    @Test fun aStagedCopyIsInvisibleUntilItsCommitAndThenComplete() = runTest {
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        assertFalse(store.hasConnections(Samples.SITE_A)) // a copy saved without connections
        val staging = stageFullCopy(2_000)
        assertTrue(store.devicePorts(Samples.SITE_A, Samples.ROUTER_A).isEmpty()) // not committed yet
        assertEquals(1_000L, store.downloads().single().syncedAtMillis)
        staging.commit(Samples.siteA(syncedAt = 2_000))
        assertTrue(store.hasConnections(Samples.SITE_A))
        assertEquals(2_000L, store.downloads().single().syncedAtMillis)
        assertEquals(listOf(panelFront, panelRear), store.devicePorts(Samples.SITE_A, Samples.PANEL_A))
        assertEquals(routerPort, store.port(Samples.SITE_A, PortKind.INTERFACE, 1000))
        assertEquals("C-500", store.cable(Samples.SITE_A, 500)!!.label)
        assertEquals(listOf("A", "B"), store.terminations(Samples.SITE_A, 500).map { it.end })
        assertEquals(listOf(PortMapping(3000, 1, 4000, 1)), store.mappingsOfRear(Samples.SITE_A, 4000))
        assertEquals("sw-a.example.test", store.deviceAddresses(Samples.SITE_A, Samples.SWITCH_A).single().dnsName)
        val counts = store.downloadedSites().single().counts
        assertEquals(listOf(2, 1, 1, 2, 1), listOf(counts.interfaces, counts.frontPorts, counts.rearPorts, counts.cables, counts.ipAddresses))
        assertTrue(store.downloadedSites().single().fullCopy)
    }

    @Test fun anAbortedOrInconsistentStagingKeepsThePreviousCopy() = runTest {
        stageFullCopy(1_000).commit(Samples.siteA(syncedAt = 1_000))
        val before = store.site(Samples.SITE_A)
        val ports = store.devicePorts(Samples.SITE_A, Samples.PANEL_A)

        val aborted = stageFullCopy(2_000, ports = listOf(routerPort.copy(name = "changed")))
        aborted.abort()
        assertEquals(before, store.site(Samples.SITE_A))
        assertEquals(ports, store.devicePorts(Samples.SITE_A, Samples.PANEL_A))
        assertEquals("Gi0/0", store.port(Samples.SITE_A, PortKind.INTERFACE, 1000)!!.name)

        // A port of a device that is not in the snapshot: the commit throws and nothing changes.
        val orphan = stageFullCopy(3_000, ports = listOf(routerPort, panelFront, panelRear, switchPort.copy(deviceId = 999)))
        assertTrue(runCatching { orphan.commit(Samples.siteA(syncedAt = 3_000)) }.exceptionOrNull() is InconsistentSiteCopy)
        assertEquals(before, store.site(Samples.SITE_A))
        assertEquals(1_000L, store.downloads().single().syncedAtMillis)
        assertEquals(switchPort, store.port(Samples.SITE_A, PortKind.INTERFACE, 1010))
    }

    @Test fun anImportedCopyKeepsItsOriginUntilTheNextCopy() = runTest {
        val origin = SiteImportOrigin(importedAtMillis = 5_000, exportedBy = "field.tech", expiresAtMillis = 9_000)
        val imported = Samples.siteA(syncedAt = 1_000).copy(importOrigin = origin)
        stageFullCopy(1_000).commit(imported)
        assertEquals(origin, store.site(Samples.SITE_A)!!.importOrigin)
        assertEquals(origin, store.downloadedSites().single().importOrigin)
        assertEquals(1_000L, store.downloads().single().syncedAtMillis) // the export time, not the import time

        // A download replaces the copy: it is no longer labelled as imported.
        stageFullCopy(2_000).commit(Samples.siteA(syncedAt = 2_000))
        assertNull(store.site(Samples.SITE_A)!!.importOrigin)
        assertNull(store.downloadedSites().single().importOrigin)
    }

    @Test fun removingAndReplacingASiteDropsItsConnections() = runTest {
        stageFullCopy(1_000).commit(Samples.siteA(syncedAt = 1_000))
        store.replaceSite(Samples.siteA(syncedAt = 2_000)) // a copy without connections
        assertFalse(store.hasConnections(Samples.SITE_A))
        assertTrue(store.devicePorts(Samples.SITE_A, Samples.ROUTER_A).isEmpty())
        stageFullCopy(3_000).commit(Samples.siteA(syncedAt = 3_000))
        store.removeSite(Samples.SITE_A)
        assertNull(store.port(Samples.SITE_A, PortKind.INTERFACE, 1000))
        assertNull(store.cable(Samples.SITE_A, 500))
        assertTrue(store.deviceAddresses(Samples.SITE_A, Samples.SWITCH_A).isEmpty())
    }

    @Test fun clearAllDeletesEverythingAndTheStoreStillWorks() = runTest {
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        store.replaceSite(Samples.siteB(syncedAt = 3_000))
        store.saveWorkList(listOf(Samples.work(1), Samples.work(2)))
        store.clearAll()
        assertTrue(store.workList().isEmpty())
        assertTrue(store.downloads().isEmpty())
        assertNull(store.site(Samples.SITE_A))
        assertTrue(store.searchDevices("", DeviceFilters(siteId = Samples.SITE_A), 50, 0).items.isEmpty())
        assertTrue(store.sites().isEmpty() && store.deviceRoles().isEmpty() && store.floorPlans().isEmpty())
        assertNull(store.siteOf(StoredObject.DEVICE, Samples.ROUTER_A))
        store.replaceSite(Samples.siteB(syncedAt = 9_000))
        assertEquals(listOf(9_000L), store.downloads().map { it.syncedAtMillis })
    }
}

/** Fictitious sites used by the contract tests (documentation IP ranges, no real data). */
object Samples {
    const val SITE_A = 1L
    const val SITE_B = 2L
    const val ROUTER_A = 100L
    const val SWITCH_A = 101L
    const val AP_A = 102L
    const val PANEL_A = 103L
    const val SWITCH_B = 200L

    val ROUTER = DeviceRole(1, "router", "Router")
    val SWITCH = DeviceRole(2, "switch", "Switch")
    val AP = DeviceRole(3, "access-point", "Access point")
    val PANEL = DeviceRole(4, "patch-panel", "Patch panel")

    fun work(id: Long, checked: Boolean = false) =
        WorkItem(id, checked, WorkItemSnapshot("Device $id", SITE_A, "Site A", "Rack A1", 10 + id.toInt(), 1))

    fun siteA(syncedAt: Long) = SiteSnapshot(
        site = Site(SITE_A, "Site A", "Comms room"),
        syncedAtMillis = syncedAt,
        devices = listOf(
            Device(ROUTER_A, "RT-A-01", ROUTER, SITE_A, 11, 40, 1, RackFace.FRONT, "192.0.2.1", "TAG-0001"),
            Device(SWITCH_A, "SW-A-01", SWITCH, SITE_A, 11, 38, 2, RackFace.REAR, "192.0.2.2", null),
            Device(AP_A, "AP_A-1", AP, SITE_A, null, null, 1, null, "192.0.2.10", "TAG-0010"),
            Device(PANEL_A, "PP-A-1", PANEL, SITE_A, 11, 20, 1, RackFace.FRONT, null, null),
        ),
        searchIps = mapOf(SWITCH_A to listOf("198.51.100.7", "192.0.2.2")),
        racks = listOf(Rack(11, "Rack A1", SITE_A, 42)),
        floorPlans = listOf(
            FloorPlan(21, SITE_A, "Ground floor", "Ground floor", 20, 10, 20,
                PlanBackground.Sketch(listOf(PlanBackground.Room("Comms\troom", 0, 0, 100, 80), PlanBackground.Room("Hall", 0, 90, 400, 40, corridor = true)))),
            FloorPlan(22, SITE_A, null, "Roof", 10, 10, 16, PlanBackground.Image("/data/files/plans/22.png")),
        ),
        tiles = listOf(
            FloorPlanTile(31, 21, TileType.RACK, 1, 1, 4, 2, "", TileStatus.ACTIVE, 0, TileTarget.RackTarget(11), "Rack A1", null, 9.5),
            FloorPlanTile(32, 21, TileType.AP, 8, 4, 1, 1, "", TileStatus.ACTIVE, 90, TileTarget.DeviceTarget(AP_A), "AP_A-1", null, null),
            FloorPlanTile(33, 21, TileType.DROP, 2, 7, 1, 1, "D-01", TileStatus.PLANNED, 0, TileTarget.FrontPortTarget(PANEL_A, "Port 3"), "PP-A-1 · Port 3", null, null),
            FloorPlanTile(34, 21, TileType.FLOORPLAN_LINK, 0, 0, 2, 2, "Stairs", TileStatus.ACTIVE, 0, null, null, 22, null),
            FloorPlanTile(35, 22, TileType.OTHER, 3, 3, 1, 1, "Antenna", TileStatus.DECOMMISSIONED, 180, TileTarget.DeviceTarget(SWITCH_A), "SW-A-01", null, null),
        ),
        backgroundFiles = mapOf(22L to "/data/files/plans/22.png"),
    )

    fun siteB(syncedAt: Long) = SiteSnapshot(
        site = Site(SITE_B, "Site B", "Closet"),
        syncedAtMillis = syncedAt,
        devices = listOf(Device(SWITCH_B, "SW-B-01", SWITCH, SITE_B, null, null, 1, null, "203.0.113.2", "TAG-0200")),
        racks = emptyList(),
        floorPlans = emptyList(),
        tiles = emptyList(),
    )
}
