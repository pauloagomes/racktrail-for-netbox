from django import forms

from .export import setting
from .models import RackTrailPhone


def max_days() -> int:
    return min(int(setting("max_validity_days")), 30)


class PhoneChoices(forms.ModelMultipleChoiceField):
    def label_from_instance(self, phone):
        model = f", {phone.model}" if phone.model else ""
        return f"{phone.name}{model} ({phone.fingerprint})"


class ExportForm(forms.Form):
    phones = PhoneChoices(
        label="For these phones",
        queryset=RackTrailPhone.objects.none(),
        widget=forms.CheckboxSelectMultiple,
        help_text="The package opens only on the phones chosen here.",
    )
    days = forms.IntegerField(
        label="Valid for (days)",
        min_value=1,
        help_text="After this, the app refuses the package and deletes its copy. Shorter is safer.",
    )
    include_backgrounds = forms.BooleanField(
        label="Include floor plan backgrounds",
        required=False,
        help_text="netbox-map background images, at most 10 MiB each. They make the file larger.",
    )

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self.fields["phones"].queryset = RackTrailPhone.objects.filter(revoked__isnull=True)
        maximum = max_days()
        self.fields["days"].widget.attrs["max"] = maximum
        self.fields["days"].initial = min(int(setting("default_validity_days")), maximum)
        self.fields["include_backgrounds"].initial = bool(setting("include_backgrounds"))

    def clean_days(self):
        days = self.cleaned_data["days"]
        if days > max_days():
            raise forms.ValidationError(f"A package can be valid for {max_days()} days at most.")
        return days


class PhoneForm(forms.Form):
    code = forms.CharField(
        label="Phone code",
        widget=forms.Textarea(attrs={"rows": 4, "autocomplete": "off", "spellcheck": "false"}),
        help_text="In RackTrail: Settings › Register this phone. Scan its QR code or paste the text it shares.",
    )
    fingerprint = forms.CharField(
        label="Fingerprint on the phone",
        max_length=40,
        widget=forms.TextInput(attrs={"autocomplete": "off", "placeholder": "AB12 CD34 EF56 7890"}),
        help_text="Read it on the phone's screen, not from a message: it proves the code is this phone's.",
    )
    name = forms.CharField(
        label="Name",
        max_length=100,
        help_text="How exports list the phone, such as the technician's name and the phone model.",
    )
