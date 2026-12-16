import io

import qrcode
import qrcode.image.svg
from dcim.models import Site
from django.apps import apps
from django.contrib import messages
from django.contrib.auth.mixins import LoginRequiredMixin
from django.core.exceptions import PermissionDenied
from django.http import FileResponse, Http404
from django.shortcuts import get_object_or_404, redirect, render
from django.urls import reverse
from django.utils import timezone
from django.views import View

from .export import ExportError, delete_file, download_name, export_site, package_path, purge_expired, setting
from .forms import ExportForm
from .models import SitePackageExport

ADD = "netbox_racktrail.add_sitepackageexport"
VIEW = "netbox_racktrail.view_sitepackageexport"
DELETE = "netbox_racktrail.delete_sitepackageexport"


def qr_svg(text: str) -> str:
    image = qrcode.make(text, image_factory=qrcode.image.svg.SvgPathImage, box_size=10, border=2)
    out = io.BytesIO()
    image.save(out)
    svg = out.getvalue().decode("utf-8")
    # Drop the XML declaration: the SVG is inlined in the page.
    return svg[svg.index("<svg"):]


def no_store(response):
    """The result page holds the import code: browsers and proxies must not keep it."""
    response["Cache-Control"] = "no-store, max-age=0"
    response["Pragma"] = "no-cache"
    response["Referrer-Policy"] = "no-referrer"
    return response


def visible_exports(user):
    """Exports the user may see: their own, plus every one their view permission covers."""
    own = SitePackageExport.objects.filter(user=user)
    if user.has_perm(VIEW):
        return SitePackageExport.objects.restrict(user, "view") | own
    return own


def instance_url_for(request) -> str:
    return setting("instance_url") or request.build_absolute_uri(reverse("home"))


class SiteExportView(LoginRequiredMixin, View):
    template_name = "netbox_racktrail/site_export.html"

    def _site(self, request, pk):
        if not request.user.has_perm(ADD):
            raise PermissionDenied
        return get_object_or_404(Site.objects.restrict(request.user, "view"), pk=pk)

    def get(self, request, pk):
        site = self._site(request, pk)
        return render(request, self.template_name, {"object": site, "form": ExportForm(), "has_maps": apps.is_installed("netbox_map")})

    def post(self, request, pk):
        site = self._site(request, pk)
        form = ExportForm(request.POST)
        if not form.is_valid():
            return render(request, self.template_name, {"object": site, "form": form, "has_maps": apps.is_installed("netbox_map")})
        try:
            result = export_site(
                request.user,
                site.pk,
                instance_url=instance_url_for(request),
                days=form.cleaned_data["days"],
                include_backgrounds=form.cleaned_data["include_backgrounds"],
            )
        except ExportError as e:
            messages.error(request, str(e))
            return render(request, self.template_name, {"object": site, "form": form, "has_maps": apps.is_installed("netbox_map")})
        context = {
            "object": site,
            "export": result.record,
            "qr": qr_svg(result.import_code),
            "import_code": result.import_code,
            "skipped_backgrounds": result.skipped_backgrounds,
        }
        return no_store(render(request, "netbox_racktrail/export_result.html", context))


class ExportListView(LoginRequiredMixin, View):
    def get(self, request):
        if not request.user.has_perm(VIEW) and not request.user.has_perm(ADD):
            raise PermissionDenied
        purge_expired()
        exports = visible_exports(request.user).select_related("site").distinct()[:500]
        return render(request, "netbox_racktrail/export_list.html", {"exports": exports, "now": timezone.now()})


class ExportDownloadView(LoginRequiredMixin, View):
    def get(self, request, file_id):
        purge_expired()
        record = get_object_or_404(visible_exports(request.user), file_id=file_id)
        if record.file_deleted:
            raise Http404("This package expired or its file was deleted.")
        try:
            handle = open(package_path(record), "rb")
        except FileNotFoundError:
            raise Http404("This package's file is no longer on the server.")
        response = FileResponse(
            handle, as_attachment=True, filename=download_name(record), content_type="application/octet-stream"
        )
        return no_store(response)


class ExportDeleteFileView(LoginRequiredMixin, View):
    def post(self, request, file_id):
        record = get_object_or_404(visible_exports(request.user), file_id=file_id)
        own = record.user_id == request.user.pk
        if not own and not SitePackageExport.objects.restrict(request.user, "delete").filter(pk=record.pk).exists():
            raise PermissionDenied
        if not record.file_deleted:
            delete_file(record)
            messages.success(request, f"Deleted the package file of {record.site_name}.")
        return redirect("plugins:netbox_racktrail:export_list")
