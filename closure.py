#!/usr/bin/env python3
"""Reference closure for the FreeNet-simple keep set (v2).

Stricter than v1: string literals and /* */ block comments are stripped
before matching, so log strings and comments no longer pull files in.
Seed = engines + Xray TUN service + the infra the engines need.
Prints KEEP and DELETE lists.
"""
import os, re

SRC = os.path.expanduser("~/workspace/freenet-simple/src/com/renamer")

SEED = [
    # New app: UI + connect brain + theme
    "SimpleHomeActivity.kt", "SimpleSettingsActivity.kt",
    "SimpleConnect.kt", "SimpleTheme.kt", "WgOutboundPure.kt",
    # WARP engine
    "WarpFree.kt", "AetherBridge.kt", "AetherCli.kt", "AetherIdentityToml.kt",
    "AetherRungPlan.kt", "WarpIdentity.kt", "WarpReg.kt",
    # Lantern engine
    "LanternEngine.kt", "LanternPure.kt", "LanternSettings.kt", "LanternWarpVia.kt",
    "MhrvNative.kt", "Tun2proxy.kt", "Tun2proxyClient.kt", "Tun2proxyHostService.kt",
    # URNetwork engine
    "UrnetworkEngine.kt", "UrnetworkPure.kt", "UrnetworkHost.kt", "UrnetworkLog.kt",
    "UrnetworkLogStore.kt", "UrnetworkTunnelPrefs.kt", "UrnetworkUsage.kt",
    "UrnetworkWinnerPure.kt", "UrnetworkWinnerStore.kt",
    # Xray TUN service + its helpers (kept verbatim, surgery done)
    "VpnClientService.kt", "CoreExitReasonPure.kt", "CoreInit.kt",
    "VpnConfigBuilder.kt", "TunPrefs.kt",
    "QuickConnect.kt", "LastConnectionPure.kt",
    "SmartIranRoute.kt", "IranCidr.kt", "SessionReportPure.kt",
    "WgDirect.kt", "WgBackend.kt", "AwgBackend.kt",
    # Shared infra
    "AppLog.kt", "AppLogMirror.kt", "LogLinkClient.kt", "ConnVerify.kt",
    "XraySpeedtest.kt", "SessionHistory.kt", "GeoFlag.kt", "AppLanguage.kt",
    "SecureStore.kt", "VpnNotification.kt", "VpnActionReceiver.kt",
    "CrashCatcher.kt", "LogLang.kt", "NetworkProfile.kt",
    "SharedScanner.kt",
    "WarpRowPure.kt", "WarpFetchGatePure.kt", "WarpTapGuard.kt",
    "WarpSeparationPure.kt", "WarpLastConnectPure.kt", "WarpCountryPure.kt",
    "FreeSpeedPure.kt", "AshaCarrier.kt",
]

def strip_strings_and_comments(text):
    # remove /* */ block comments
    text = re.sub(r'/\*.*?\*/', ' ', text, flags=re.S)
    # remove string literals (handles escaped quotes roughly) and char literals
    text = re.sub(r'"(?:\\.|[^"\\])*"', '""', text)
    text = re.sub(r"'(?:\\.|[^'\\])'", "''", text)
    return text

def top_types(path):
    text = open(path, encoding="utf-8", errors="ignore").read()
    names = set()
    for m in re.finditer(r'^\s*(?:public\s+|internal\s+|private\s+)?(?:class|object|interface|enum\s+class)\s+([A-Za-z_][A-Za-z0-9_]*)', text, re.M):
        names.add(m.group(1))
    return names

def main():
    files = sorted(f for f in os.listdir(SRC) if f.endswith(".kt"))
    types = {f: top_types(os.path.join(SRC, f)) for f in files}
    by_name = {}
    for f, ns in types.items():
        for n in ns:
            by_name.setdefault(n, []).append(f)
    keep = set(s for s in SEED if os.path.exists(os.path.join(SRC, s)))
    missing = [s for s in SEED if not os.path.exists(os.path.join(SRC, s))]
    changed = True
    while changed:
        changed = False
        referenced = set()
        for f in sorted(keep):
            p = os.path.join(SRC, f)
            if not os.path.exists(p):
                continue
            text = strip_strings_and_comments(open(p, encoding="utf-8", errors="ignore").read())
            for line in text.splitlines():
                s = line.strip()
                if s.startswith("*") or s.startswith("//"):
                    continue
                for m in re.finditer(r'\b([A-Z][A-Za-z0-9_]*)\b', line):
                    referenced.add(m.group(1))
        for name in referenced:
            for f in by_name.get(name, []):
                if f not in keep:
                    keep.add(f)
                    changed = True
    delete = [f for f in files if f not in keep]
    print("MISSING SEED:", missing)
    print(f"\nKEEP ({len(keep)}):")
    for f in sorted(keep):
        print("  " + f)
    print(f"\nDELETE ({len(delete)}):")
    for f in delete:
        print("  " + f)

if __name__ == "__main__":
    main()
