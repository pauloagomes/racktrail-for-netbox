from django import forms

from .export import setting


def max_days() -> int:
    return min(int(setting("max_validity_days")), 30)


class ExportForm(forms.Form):
    days = forms.IntegerField(
        label="Valid for (days)",
        min_value=1,
        help_text="After this, the app refuses the package. Shorter is safer.",
    )
    include_backgrounds = forms.BooleanField(
        label="Include floor plan backgrounds",
        required=False,
        help_text="netbox-map background images, at most 10 MiB each. They make the file larger.",
    )

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        maximum = max_days()
        self.fields["days"].widget.attrs["max"] = maximum
        self.fields["days"].initial = min(int(setting("default_validity_days")), maximum)
        self.fields["include_backgrounds"].initial = bool(setting("include_backgrounds"))

    def clean_days(self):
        days = self.cleaned_data["days"]
        if days > max_days():
            raise forms.ValidationError(f"A package can be valid for {max_days()} days at most.")
        return days
