package br.com.fieldcompanion.ui

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.model.Device
import br.com.fieldcompanion.data.model.DeviceListItem
import br.com.fieldcompanion.data.model.RackFace
import br.com.fieldcompanion.data.model.WorkItemSnapshot
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/* Text helpers for the screens. Every word comes from res/values/strings.xml. */

/** "U40", or "U33–32" for a 2U device. */
@Composable
fun Device.uLabel(): String = uLabel(LocalContext.current.resources, position, uHeight)

/** "front", "rear", or "Face not documented" when NetBox has no face for a racked device. */
@Composable
fun Device.faceLabel(): String = stringResource(
    when (face) {
        RackFace.FRONT -> R.string.face_front
        RackFace.REAR -> R.string.face_rear
        null -> R.string.face_not_documented
    },
)

/** Same label for the copy kept in the work list. */
@Composable
fun WorkItemSnapshot.uLabel(): String = uLabel(LocalContext.current.resources, position, uHeight)

private fun uLabel(res: Resources, position: Int?, uHeight: Int): String {
    val p = position ?: return ""
    return if (uHeight > 1) res.getString(R.string.rack_units, p + uHeight - 1, p) else res.getString(R.string.rack_unit, p)
}

/** Short role code shown in result badges. Keyed by the NetBox role slug, which survives renames. */
@Composable
fun Device.typeCode(): String = when (role.slug) {
    "router" -> stringResource(R.string.role_code_router)
    "switch" -> stringResource(R.string.role_code_switch)
    "firewall" -> stringResource(R.string.role_code_firewall)
    "server" -> stringResource(R.string.role_code_server)
    "patch-panel" -> stringResource(R.string.role_code_patch_panel)
    "access-point" -> stringResource(R.string.role_code_access_point)
    "cable-manager" -> stringResource(R.string.role_code_cable_manager)
    "ont" -> stringResource(R.string.role_code_ont)
    else -> role.name.take(2).uppercase() // from NetBox data
}

data class LocationText(val text: String, val missing: Boolean)

/** One-line location for lists: rack and unit, the floor plan for un-racked devices, or a missing state. */
@Composable
fun DeviceListItem.locationText(online: Boolean): LocationText {
    val rack = rackName
    val plan = floorPlanName
    return when {
        rack != null -> LocationText(stringResource(R.string.location_rack_unit, rack, device.uLabel()), false)
        plan != null -> LocationText(stringResource(R.string.location_on_plan, plan), false)
        online -> LocationText(stringResource(R.string.location_not_documented), true)
        else -> LocationText(stringResource(R.string.location_not_documented_offline), true)
    }
}

/** "Today 14:32", "Yesterday 09:10", "25 Nov 09:10". */
@Composable
fun formatSync(millis: Long, now: Long = System.currentTimeMillis()): String =
    formatSync(LocalContext.current.resources, LocalConfiguration.current.locales[0], millis, now)

private fun formatSync(res: Resources, locale: Locale, millis: Long, now: Long): String {
    val time = SimpleDateFormat("HH:mm", locale).format(millis)
    fun dayStart(t: Long) = Calendar.getInstance(locale).apply {
        timeInMillis = t; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val days = ((dayStart(now) - dayStart(millis)) / 86_400_000L).toInt()
    return when {
        days <= 0 -> res.getString(R.string.sync_today, time)
        days == 1 -> res.getString(R.string.sync_yesterday, time)
        else -> res.getString(R.string.sync_date, SimpleDateFormat("d MMM", locale).format(millis), time)
    }
}

/** A full date and time in the phone's locale, for a time read inside a sentence. */
@Composable
fun formatDateTime(millis: Long): String =
    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT, LocalConfiguration.current.locales[0])
        .format(java.util.Date(millis))

fun isStale(millis: Long, now: Long = System.currentTimeMillis()) = now - millis > 86_400_000L
