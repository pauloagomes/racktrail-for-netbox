from netbox.plugins import PluginMenuItem

menu_items = (
    PluginMenuItem(
        link="plugins:netbox_racktrail:phone_list",
        link_text="RackTrail phones",
        permissions=["netbox_racktrail.view_racktrailphone"],
    ),
    PluginMenuItem(
        link="plugins:netbox_racktrail:export_list",
        link_text="Site package exports",
        permissions=["netbox_racktrail.view_sitepackageexport"],
    ),
)
