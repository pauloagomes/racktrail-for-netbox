from django.urls import path

from . import views

urlpatterns = [
    path("sites/<int:pk>/export/", views.SiteExportView.as_view(), name="site_export"),
    path("exports/", views.ExportListView.as_view(), name="export_list"),
    path("exports/<uuid:file_id>/download/", views.ExportDownloadView.as_view(), name="export_download"),
    path("exports/<uuid:file_id>/delete-file/", views.ExportDeleteFileView.as_view(), name="export_delete_file"),
]
