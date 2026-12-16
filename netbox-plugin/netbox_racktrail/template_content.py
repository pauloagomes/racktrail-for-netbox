from netbox.plugins import PluginTemplateExtension


class SiteExportButton(PluginTemplateExtension):
    models = ["dcim.site"]

    def buttons(self):
        user = self.context["request"].user
        if not user.has_perm("netbox_racktrail.add_sitepackageexport"):
            return ""
        return self.render("netbox_racktrail/inc/site_button.html")


template_extensions = [SiteExportButton]
