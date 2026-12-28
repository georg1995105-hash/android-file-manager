"""Protected Nexus release identities read from the exact checkout, never an artifact claim."""
import re

PROTECTED_RELEASES = {68: "0.13.20", 69: "0.13.21", 70: "0.13.22", 71: "0.13.23", 72: "0.13.24", 73: "0.13.25", 74: "0.13.26", 75: "0.13.27", 76: "0.13.28", 77: "0.13.29", 78: "0.13.30"}
CURRENT_CODE = 78
CURRENT_VERSION = PROTECTED_RELEASES[CURRENT_CODE]


def protected_identity(source):
    codes = re.findall(r'(?m)^val appVersionCode\s*=\s*(\d+)\s*$', source)
    if len(codes) != 1:
        raise ValueError("Cannot identify one exact app versionCode")
    code = int(codes[0])
    if code not in PROTECTED_RELEASES:
        return None  # The pre-existing non-Nexus release builder stays unchanged.
    names = re.findall(r'(?m)^val appVersionName\s*=\s*"([^"]+)"\s*$', source)
    if len(names) != 1 or names[0] != PROTECTED_RELEASES[code]:
        raise ValueError(f"Unexpected protected Nexus versionName for vc{code}")
    return code, names[0]


def universal_apk_name(code, name):
    if PROTECTED_RELEASES.get(code) != name or code not in PROTECTED_RELEASES:
        raise ValueError("Unknown protected Nexus release identity")
    return f"personal-file-manager-{name}-release-vc{code}-universal.apk"
