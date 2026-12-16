package br.com.fieldcompanion.data.model

import java.io.InputStream

/*
 * Site packages (issue #16): a NetBox user exports a site as an encrypted file for one or more
 * registered phones ([PhoneKey]), and the technician imports it as the site's offline copy, without
 * reaching NetBox from the phone. Format and checks: docs/site-package-format.md.
 */

/** A package file the technician picked (the Storage Access Framework in the app). */
fun interface SitePackageFile {
    fun open(): InputStream
}

/**
 * Where an imported copy came from, so the screen can tell it from a sync: the copy's sync time is
 * the export time, [importedAtMillis] is when the phone imported it, [exportedBy] the NetBox user
 * who exported it and [expiresAtMillis] when its package expires (packages-only mode deletes the
 * copy then). Null on a copy downloaded from NetBox.
 */
data class SiteImportOrigin(val importedAtMillis: Long, val exportedBy: String, val expiresAtMillis: Long)

/** Why a package was not imported. The saved copy of the site, if any, is never touched. */
enum class SiteImportError {
    /** This repository has no NetBox instance (sample data): there is nothing to tie the copy to. */
    NOT_SUPPORTED,
    /** This phone has no key yet: open its registration screen once, and have it registered in NetBox. */
    PHONE_NOT_SET_UP,
    /** Not a RackTrail site package. */
    NOT_A_PACKAGE,
    /** A package of a format version this app does not read. */
    UNSUPPORTED_VERSION,
    /** The package was exported for other phones; this phone's id is not among its recipients. */
    NOT_FOR_THIS_PHONE,
    /** The file does not decrypt with this phone's key: damaged, truncated or tampered with. */
    UNREADABLE,
    /** The package expired before the import. */
    EXPIRED,
    /** Exported from another NetBox instance than this session's (signed in, or packages-only). */
    OTHER_INSTANCE,
    /** Over the size limits of a package (file, content, records or one record). */
    TOO_LARGE,
    /** Decrypts, but its content does not follow the format or is not a consistent site copy. */
    INVALID_DATA,
    /** The file could not be read from storage. */
    READ_FAILED,
}

/** What importing a package did. */
sealed interface SiteImportResult {
    /** The package is now the site's offline copy, as of [exportedAtMillis]. */
    data class Imported(
        val siteId: Long,
        val siteName: String,
        val exportedAtMillis: Long,
        val exportedBy: String,
    ) : SiteImportResult

    /**
     * Nothing was written: the phone already holds a newer copy of the site ([copySyncedAtMillis]).
     * Importing again with `replaceNewerCopy` replaces it with the older package.
     */
    data class OlderThanCopy(
        val siteId: Long,
        val siteName: String,
        val exportedAtMillis: Long,
        val copySyncedAtMillis: Long,
    ) : SiteImportResult

    /** Nothing was written: the copy would not fit next to the phone's reserve ([DownloadSpace]). */
    data class NotEnoughSpace(val neededBytes: Long, val freeBytes: Long, val freeSpaceKnown: Boolean = true) : SiteImportResult

    data class Refused(val reason: SiteImportError) : SiteImportResult
}
