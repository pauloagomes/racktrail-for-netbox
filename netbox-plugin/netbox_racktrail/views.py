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
from .forms import ExportForm, PhoneForm
from .models import RackTrailPhone, SitePackageExport
from .phones import PhoneError, register_phone, revoke_phone

ADD = "netbox_racktrail.add_sitepackageexport"
VIEW = "netbox_racktrail.view_sitepackageexport"
DELETE = "netbox_racktrail.delete_sitepackageexport"
VIEW_PHONE = "netbox_racktrail.view_racktrailphone"
ADD_PHONE = "netbox_racktrail.add_racktrailphone"
CHANGE_PHONE = "netbox_racktrail.change_racktrailphone"


def no_store(response):
    """Package downloads: browsers and proxies must not keep a copy."""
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

    def _page(self, request, site, form):
        context = {
            "object": site,
            "form": form,
            "has_maps": apps.is_installed("netbox_map"),
            "has_phones": RackTrailPhone.objects.filter(revoked__isnull=True).exists(),
            "can_add_phone": request.user.has_perm(ADD_PHONE),
        }
        return render(request, self.template_name, context)

    def get(self, request, pk):
        site = self._site(request, pk)
        return self._page(request, site, ExportForm())

    def post(self, request, pk):
        site = self._site(request, pk)
        form = ExportForm(request.POST)
        if not form.is_valid():
            return self._page(request, site, form)
        try:
            result = export_site(
                request.user,
                site.pk,
                instance_url=instance_url_for(request),
                days=form.cleaned_data["days"],
                phones=list(form.cleaned_data["phones"]),
                include_backgrounds=form.cleaned_data["include_backgrounds"],
            )
        except ExportError as e:
            messages.error(request, str(e))
            return self._page(request, site, form)
        context = {
            "object": site,
            "export": result.record,
            "skipped_backgrounds": result.skipped_backgrounds,
        }
        return render(request, "netbox_racktrail/export_result.html", context)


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


class PhoneListView(LoginRequiredMixin, View):
    def get(self, request):
        user = request.user
        if not (user.has_perm(VIEW_PHONE) or user.has_perm(ADD_PHONE)):
            raise PermissionDenied
        context = {
            "phones": RackTrailPhone.objects.restrict(user, "view") if user.has_perm(VIEW_PHONE) else RackTrailPhone.objects.none(),
            "can_add": user.has_perm(ADD_PHONE),
            "can_revoke": user.has_perm(CHANGE_PHONE),
        }
        return render(request, "netbox_racktrail/phone_list.html", context)


class PhoneAddView(LoginRequiredMixin, View):
    template_name = "netbox_racktrail/phone_add.html"

    def _check(self, request):
        if not request.user.has_perm(ADD_PHONE):
            raise PermissionDenied

    def get(self, request):
        self._check(request)
        return render(request, self.template_name, {"form": PhoneForm()})

    def post(self, request):
        self._check(request)
        form = PhoneForm(request.POST)
        if form.is_valid():
            try:
                phone = register_phone(
                    request.user,
                    name=form.cleaned_data["name"],
                    code=form.cleaned_data["code"],
                    fingerprint=form.cleaned_data["fingerprint"],
                )
            except PhoneError as e:
                form.add_error(None, str(e))
            else:
                messages.success(request, f"Registered {phone.name}. Exports can now be made for it.")
                return redirect("plugins:netbox_racktrail:phone_list")
        return render(request, self.template_name, {"form": form})


class PhoneRevokeView(LoginRequiredMixin, View):
    def post(self, request, pk):
        if not request.user.has_perm(CHANGE_PHONE):
            raise PermissionDenied
        phone = get_object_or_404(RackTrailPhone.objects.restrict(request.user, "change"), pk=pk)
        deleted = revoke_phone(phone, request.user)
        text = f"Revoked {phone.name}: it gets no new packages."
        if deleted:
            text += f" Deleted {deleted} waiting package file{'s' if deleted != 1 else ''} for it."
        messages.success(request, text)
        return redirect("plugins:netbox_racktrail:phone_list")
