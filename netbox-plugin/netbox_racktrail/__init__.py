"""NetBox plugin: export one site as an encrypted RackTrail package (issue #16).

The package format lives in ``racktrail_package`` (docs/site-package-format.md); this plugin
collects a site through NetBox's own REST API views, run in-process, so every object has the
same shape and permissions as the app's download.
"""

from netbox.plugins import PluginConfig

__version__ = "0.1.0"


class RackTrailConfig(PluginConfig):
    name = "netbox_racktrail"
    verbose_name = "RackTrail"
    description = "Export a site as an encrypted package for the RackTrail app"
    version = __version__
    base_url = "racktrail"
    min_version = "4.5.0"
    max_version = "4.7.99"
    default_settings = {
        # The base URL technicians sign in to in the app (https). Without it, the URL the
        # export page was opened at; the management command needs it or --url.
        "instance_url": None,
        "default_validity_days": 7,
        # At most 30: the format refuses longer.
        "max_validity_days": 30,
        # Where encrypted packages wait for their download, until they expire. Without it, a
        # folder in the system's temporary directory. Never a folder the web server serves.
        "export_dir": None,
        "include_backgrounds": True,
    }


config = RackTrailConfig
