# NetBox configuration for the plugin's tests (CI and local). Test values only.
ALLOWED_HOSTS = ["*"]

DATABASES = {
    "default": {
        "NAME": "netbox",
        "USER": "netbox",
        "PASSWORD": "netbox",
        "HOST": "localhost",
        "PORT": "",
        "CONN_MAX_AGE": 300,
    }
}

PLUGINS = ["netbox_map", "netbox_racktrail"]

PLUGINS_CONFIG = {
    "netbox_racktrail": {
        "instance_url": "https://netbox.example.test/",
    },
}

REDIS = {
    "tasks": {"HOST": "localhost", "PORT": 6379, "USERNAME": "", "PASSWORD": "", "DATABASE": 0, "SSL": False},
    "caching": {"HOST": "localhost", "PORT": 6379, "USERNAME": "", "PASSWORD": "", "DATABASE": 1, "SSL": False},
}

SECRET_KEY = "racktrail-plugin-tests-only-not-a-secret-0123456789abcdefghijkl"

API_TOKEN_PEPPERS = {
    1: "TEST-VALUE-DO-NOT-USE-TEST-VALUE-DO-NOT-USE-TEST-VALUE-DO-NOT-USE",
}

DEFAULT_PERMISSIONS = {}

LOGGING = {"version": 1, "disable_existing_loggers": True}
