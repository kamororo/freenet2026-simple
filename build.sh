# FreeNet2026(simple) — v1.47, code 48. Minimal Gradle-free build.
# v1.47: toast trim (VPN-on scan warning shortened to one short line, fully visible), method-picker Cancel button removed (picker stays dismissible by outside-tap/back), full English audit (all texts English when English selected — method rows "WARP"/"Psiphon", no hardcoded Persian bypassing L()), mandatory-update mechanism (release-body FORCE-UPDATE: true marker parsed by the app; v1.47 itself is OPTIONAL, no marker). Signed with the Muse release key (cert b6dbf8cb…) — NOT Hark's da2f011b…: phones on Hark's v1.43 must uninstall once.
# v1.46: UI only (user's 2026-12-09 01:54 + 01:55 screenshots, v1.45 on the phone) — Fix 1: the WARP rescan help dialog was the ONE themedDialog shown WITHOUT widenDialog, so its window kept the stock Material grey box instead of the app's dark card colour, 20dp corners and wide layout; now `.show().also { widenDialog(it) }`, title/body/«باشه» byte-identical. Fix 2: the Psiphon row's magnifier + gear were two separate 34dp buttons with their own backgrounds; both rows now build from the SAME shared helpers (accessoryIconBox = the v1.44 WARP box, extracted verbatim; accessoryBoxIcon = the 30dp in-box icon) — identical thin-bordered box and icon size by construction, actions unchanged, methodRowIcon deleted. Signed with the Muse release key (cert b6dbf8cb…) — NOT Hark's da2f011b…: phones on Hark's v1.43 must uninstall once.
# v1.45: Fix 1 — winner DIRECT dial: a fresh usable winner for (network, provider) dials its (IP, SNI) directly — no scan, no verify wait, no parallel candidate racing, single candidate (the winner's entry hex, recorded from the ConnectedServer meekHostHeader and saved next to the winner in a new per-(network, provider) slot), no ladder step-wait; the v1.44 winner only reordered/led and the winner-led tap was SLOWER (12.8 s vs 7.1 s, clear-data log: the library raced ~10 candidates, candidateNumber: 10); honest floor ~6 s (fastest library establish observed ~5.8 s), never sub-3 s; on failure only that provider's winner+entry slots are cleared and the retry falls back to the normal scan+ladder path; Fix 2A — the Akamai filing gate: plan()'s no-pin branch returns the AKAMAI-FILTERED list (never the unfiltered input) and preresolvedWithPin files only Akamai pairs under Akamai (2hds attempt 2 filed Cloudflare/Fastly/Bunny IPs under the Akamai provider ID and dialled ZERO real Akamai IPs); Fix 2B — the MahsaNG-mode Akamai retry: when the pinned Akamai dial fails, attempt 2 dials with no SNI pin, no preresolved map, live DNS (the stock-library shape) — if it connects, the pin/map was the breaker; if it fails identically, the entries/fronting hosts are the prime suspect. Signed with the Muse release key (cert b6dbf8cb…) — NOT Hark's da2f011b…: phones on Hark's v1.43 must uninstall once.
# v1.44: Issue 1 — file-backed log, one file per connection (conn-<epochMs>.txt, last 10 / ~4 MiB; the 500-line SharedPreferences cap truncated every export to 499 lines) + consecutive duplicates collapsed in the view ("… (×N)"; Gpr8 was 37% duplicates); Issue 2 — WARP first tap: the 120 s deadline covers the CONNECT test only (the pre-connect scan, up to 30 s, no longer eats it — the watchdog starts its clock when the scan finishes) + the rescan after a forgotten remembered pair waits for the PROVEN teardown (waitOwnTeardown) + one bounded retry (the tap-2 path, on tap 1); Issue 3 — Akamai: a thin stored set is JOINED (bounded 8 s) before the dial, a 1-IP SNI pin is lifted (all verified Akamai pairs feed the map), Akamai joins the HTTP-80 seed, the Akamai step gets a real meek SESSION probe (POST, 200/400 = a meek handler) and its short budget is 18 s (was 12 s); the "15 s library timeout" is refuted (EstablishTunnelTimeoutSeconds is 0 — never timeout); Feature 4 — winner lock: the winner SNI is the DIAL host (not the transformed wire SNI), winner slots are per (network, provider), the usable winner's step runs FIRST in the ladder, a failed winner is cleared and the retry re-scans, user values are never touched; bugs 4/7/8 — SNI provenance (user-entered SNIs are never overwritten by the scan; the v1.39 Confirm clears provenance first), the manual WARP rescan winner BECOMES the remembered pair, the remote-list refresh resumes on the next live connection; UI 5 — «مستقیم (پیشنهادی)», «عادی (آی پی ایران)», «خودکار (پیشنهادی)», WARP row reload + "?" in a thin-bordered box (Hark's wording), Psiphon row scan (magnifying-glass) icon. Signed with the Muse release key (cert b6dbf8cb…) — NOT Hark's da2f011b…: phones on Hark's v1.43 must uninstall once.
# v1.43 (Hark build, audit-v142 §5): ONE fixed Psiphon auto ladder WARP+Psiphon → Akamai → Fastly → Bunny → Edge (34/24/26/12/20 s, +15 s on progress, cap 150 s; no reorder, no demotion, every step tried, in-service redial — TUN + notification kept between steps); global «خودکار»: no location = WARP (20 s hard) then the ladder, first verified connection wins; a location = the ladder to that country (step 1 = WARP→Psiphon chain), plain WARP never adopted; bugs B1–B19 fixed; S1–S9, S11, S12 (udpgw with TCP-only fallback). Signed with the Hark key da2f011b…d1a5.
# v1.42 (Hark build, log sC3C): Akamai pins ONE verified SNI (a248.e.akamai.net / a.akamaized.net / stored / generated a*.akamai.net — TransformHostNameProbability=1.0) and files only pairs verified with it; pinned Akamai/Bunny dial TLS 443 only (+ protocols the provider has won with — Fastly keeps port-80 HTTP); a stored pair whose IP failed this verify is dropped; edge dials the fronted entries when the list has no edge-fronted entry (bundled: 0 of 17); Bunny single-server failure says plainly it is server-side; remote server list refreshed through the tunnel after a verified connection. Signed with the Hark key da2f011b…d1a5.
# v1.41 (Hark build, log 6RyQ): false-DEAD judge fix — the judge look's own deadline governs SOCKS connect / TLS handshake / reads (v1.39–v1.40 used a fixed 1 s handshake timeout and treated a 1 s read timeout as EOF, so every fronted-meek tunnel was judged DEAD and its working edge demoted); a completed TLS handshake through the tunnel is proof; a tunnel whose library-counted port-forward bytes reach 8 KiB is never DEAD/demoted (judge + heartbeat); onBytesTransferred deltas are accumulated into real totals (notification/widget speeds). Signed with the Hark-held key (cert da2f011b…d1a5) — NOT the Muse key b6dbf8cb… used for v1.34–v1.40: phones on a Muse build must uninstall once.
# v1.40: KyTx judge fix — judge stamped with the run's durable identity (connect_gen + invocation, not the service-local runGen that reset to 1 per instance), judge starts BEFORE the bridge, live tunnel (ConnectedServer + received > 0) stops the tier timer (judge/live-bytes signals extend the deadline once, +15 s grace); user IP + user SNI reach the dial — user pairs bypass demotion + tested-only admission (TLS/meek-probe are evidence, logged, never a gate), re-derived fresh per dial, pinned into map selection, counted for tier coverage; user SNI sent as the wire TLS SNI via the stock hostname-transform keys (TransformHostNameProbability + CustomHostNameProbability + CustomHostNameRegexes, probability 1.0, exact-hostname regex) — the v1.39 "no stock key" claim was wrong; same v1.34 keystore (installs over v1.39).
# v1.39: MahsaNG/freeport ports — TUN-first + setVpnMode(true), SponsorId FFFFFFFFFFFFFFFF, establish-timeout 0 for all methods, DisableReplay for cdn, heartbeat-fresh entry guard, background-only pair-verify + list refresh, tested-only scanner admission (meek probe), fresh 479-entry server bundle, freeport judge (dead tunnel → next candidate), 0-byte demotion bites immediately, per-provider user-IP editor + CDN-protocol/TLS-profile rows, conditional manual scan (empty section auto-scans, bounded), failed-connect-with-user-values dialog, 443/HTTPS probe gate; same v1.34 keystore (installs over v1.38).
# v1.37: scan streams verified edge IPs into the store AS SOON AS verified (under the store lock, logged — log mKXh: the scan verified 94 IPs while the taps read 0, because the store was written only at scan completion and the 30 s sync-scan budget timed out first; the sync-scan guard is now released only when the background scan actually finishes) + edge pick skips the store gate when the store is empty (51 verified pairs, 0 on the user's 0 edge IPs, NOT dialling) + ONE bounded last-resort dial on library DNS (10 s) instead of the absolute 0-pair fail-fast, so a fresh install (empty stores) can connect via CDN + DoH observability (every DoH attempt logged: endpoint, answers, failure reason — log mKXh had ZERO DoH lines) + pair verify resolves the dial SNIs over DNS (DoH first) as its only candidates on an empty store; same v1.34 keystore (installs over v1.36).
# v1.34: Psiphon PIN LOCK — rotation ONLY when the CDN provider is auto; a pinned provider (Akamai/Fastly/Bunny/edge) locks onto itself, retries once, then fails loudly naming the provider (reverses the v1.33 rotation, user order 2026-12-07, log mW6B); home Psiphon pick is two steps (مستقیم / Cdn fronting, then the CDN provider, default خودکار); the at-rest method box names the picked sub-method + provider; NEW release key (user uninstalls v1.33 first).
# v1.33: Psiphon CDN pick rotates to the other CDN providers (and the WARP-chained direct method when a WARP record exists) when the pinned provider fails; single-server fail-fast; coarse→fine network-key fallback; no replayed service-log lines.
# v1.32: WARP SNI scan (TLS pre-filter + real-traffic pair test), per-network dial memory (gateway + SNI + transport per ISP/carrier), IPv6 gateways with -6, stuck-connect fix.
# v1.31: WARP is built only on a tap whose method uses WARP; fast clean-IP-first registration (8 s legs), parallel GOOL, two-phase build clock.
# v1.26: paths adapted to the /workspace sandbox (no $HOME/workspace),
# staged (the sandbox kills a command after ~120 s):
#   bash build.sh res ; bash build.sh kotlin ; bash build.sh dex ; bash build.sh pack
#   (no argument = all stages in order)
# Output: $OUT/FreeNet2026-simple-<ver>-unsigned-aligned.apk (to re-sign with
# the release key later) and $OUT/FreeNet2026-simple-<ver>-debug.apk (signed
# with the generated debug keystore). Every input is checked up front and the
# build fails loudly when one is missing.
set -e
set -o pipefail
TOOLS=${TOOLS:-/workspace/tools}
FB=${FB:-/workspace/work/freenet-build}
SRC=${SRC:-$(cd "$(dirname "$0")" && pwd)}
W=${W:-/workspace/work/freenet-147/build}       # scratch, outside the tree
FINAL=${FINAL:-/workspace/work/freenet-147/out}
DEBUG_KS=${DEBUG_KS:-/workspace/work/freenet-147/debug.keystore}
VER=1.47
JDK=$TOOLS/jdk
BT=$TOOLS/sdk/build-tools/34.0.0
ANDROID_JAR=$TOOLS/sdk/platforms/android-34/android.jar
KOTLINC=$TOOLS/kotlin/kotlinc
XRAY=$FB/deps/xray/aar
XRAY_JAR=$XRAY/classes.jar
# v1.26: the sandbox has no wg-tunnel-stripped.jar; the full upstream
# wg-tunnel 1.0.20230706 jar is used in its place (superset of the classes).
WG_JAR=$FB/deps/lib/wg-tunnel-1.0.20230706.jar
AWG_JAR=$FB/deps/lib/awg-tunnel.jar
REL=$FB/release/x                      # prebuilt wg/awg/aether .so source
PSIPHON_JAR=$SRC/libs/psiphon-classes.jar
OUT=$W/out
export JAVA_HOME=$JDK
export PATH=$JDK/bin:$PATH

need(){ for f in "$@"; do [ -e "$f" ] || { echo "BUILD FAIL: missing input $f"; exit 1; }; done; }
need $BT/aapt2 $BT/zipalign $BT/apksigner $BT/lib/d8.jar $ANDROID_JAR $KOTLINC/bin/kotlinc $KOTLINC/lib/kotlin-stdlib.jar \
  $XRAY_JAR $WG_JAR $AWG_JAR $PSIPHON_JAR $SRC/AndroidManifest.xml \
  $SRC/assets/THIRD_PARTY_NOTICES.txt $SRC/assets/agpl-3.0.txt $SRC/assets/server_entries.txt $SRC/assets/fonts/Vazirmatn-Medium.ttf \
  $XRAY/assets/geoip.dat $XRAY/assets/geosite.dat $XRAY/jni/arm64-v8a/libgojni.so \
  $REL/lib/arm64-v8a/libwg-go.so $REL/lib/arm64-v8a/libawg-go.so $REL/lib/arm64-v8a/libaether_v24.so \
  $SRC/jniLibs/arm64-v8a/libtun2proxy.so $SRC/jniLibs/arm64-v8a/libmhrv_rs.so $SRC/jniLibs/arm64-v8a/libpgjni.so

STAGES=${*:-all}
want(){ [ "$STAGES" = all ] || [[ " $STAGES " == *" $1 "* ]]; }
t0=$(date +%s)

if want res; then
echo "== aapt2 (app res) =="
rm -rf $W && mkdir -p $OUT/apk $OUT/dex $W/res
cp -r $SRC/res/. $W/res/
mkdir -p $W/res/values
cat > $W/res/values/strings.xml <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<resources><string name="app_name">FreeNet2026(simple)</string></resources>
EOF
$BT/aapt2 compile --dir $W/res -o $OUT/res.zip
$BT/aapt2 link -o $OUT/unsigned.apk.res -I $ANDROID_JAR --manifest $SRC/AndroidManifest.xml -R $OUT/res.zip --auto-add-overlay --java $OUT/gen
echo "== R.java mirror (manifest package -> com.renamer.R) =="
mkdir -p $OUT/gen/com/renamer
sed 's/^package com\.renamer\.simplevpn;/package com.renamer;/' $OUT/gen/com/renamer/simplevpn/R.java > $OUT/gen/com/renamer/R.java
fi

if want kotlin; then
echo "== kotlinc =="
need $OUT/gen/com/renamer/R.java
rm -f $OUT/classes.jar
$KOTLINC/bin/kotlinc -J-Xmx3g -J-XX:+UseParallelGC -nowarn -cp $ANDROID_JAR:$XRAY_JAR:$WG_JAR:$AWG_JAR:$PSIPHON_JAR -d $OUT/classes.jar \
  $SRC/src/com/renamer/*.kt $OUT/gen/com/renamer/simplevpn/R.java $OUT/gen/com/renamer/R.java 2>&1 | tee $OUT/kotlinc.log
[ -s $OUT/classes.jar ] || { echo "BUILD FAIL: kotlinc produced no classes.jar"; exit 1; }
fi

if want dex; then
echo "== d8 =="
need $OUT/classes.jar
rm -rf $OUT/dex && mkdir -p $OUT/dex
java -Xmx3g -cp $BT/lib/d8.jar com.android.tools.r8.D8 --release --min-api 26 --lib $ANDROID_JAR --output $OUT/dex \
  $OUT/classes.jar $KOTLINC/lib/kotlin-stdlib.jar $XRAY_JAR $WG_JAR $AWG_JAR $PSIPHON_JAR 2>&1 | tee $OUT/d8.log
ls $OUT/dex/classes*.dex >/dev/null || { echo "BUILD FAIL: d8 produced no dex"; exit 1; }
fi

if want pack; then
echo "== pack =="
need $OUT/unsigned.apk.res
rm -rf $OUT/apk && mkdir -p $OUT/apk/assets/fonts $OUT/apk/lib/arm64-v8a
cp $OUT/unsigned.apk.res $OUT/unsigned.apk
cp $OUT/dex/classes*.dex $OUT/apk/
cp $SRC/assets/THIRD_PARTY_NOTICES.txt $SRC/assets/agpl-3.0.txt $SRC/assets/server_entries.txt $OUT/apk/assets/
cp $SRC/assets/fonts/Vazirmatn-Medium.ttf $OUT/apk/assets/fonts/
cp $XRAY/assets/geoip.dat $XRAY/assets/geosite.dat $OUT/apk/assets/
cp $XRAY/jni/arm64-v8a/libgojni.so $OUT/apk/lib/arm64-v8a/
cp $REL/lib/arm64-v8a/libwg-go.so $REL/lib/arm64-v8a/libawg-go.so $REL/lib/arm64-v8a/libaether_v24.so $OUT/apk/lib/arm64-v8a/
cp $SRC/jniLibs/arm64-v8a/libtun2proxy.so $SRC/jniLibs/arm64-v8a/libmhrv_rs.so $SRC/jniLibs/arm64-v8a/libpgjni.so $OUT/apk/lib/arm64-v8a/
(cd $OUT/apk && zip -9 -q -r $OUT/unsigned.apk classes*.dex assets lib)
mkdir -p $FINAL
UA=$FINAL/FreeNet2026-simple-$VER-unsigned-aligned.apk
DBG=$FINAL/FreeNet2026-simple-$VER-debug.apk
$BT/zipalign -f 4 $OUT/unsigned.apk $UA
# v1.27: the debug APK is optional (SKIP_DEBUG=1 skips it).
# v1.28: NO debug APK by default (user rule: never publish debug builds) — SKIP_DEBUG=0 to make one.
if [ "${SKIP_DEBUG:-1}" != "1" ]; then
if [ ! -f "$DEBUG_KS" ]; then
  keytool -genkeypair -keystore "$DEBUG_KS" -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
need $DEBUG_KS
$BT/apksigner sign --ks "$DEBUG_KS" --ks-pass pass:android --key-pass pass:android --out $DBG $UA
$BT/apksigner verify $DBG
ls -l $DBG
fi
ls -l $UA
$BT/aapt2 dump badging $UA | grep -E "^package:|application-label:|launchable-activity:|native-code"
# v1.26: RELEASE signing with the NEW FreeNet Simple key (user choice
# 2026-12-06; the old release.keystore is unavailable). The password is
# read by apksigner from a file (file:) — never echoed, never stored here.
# v1.34: a NEW release key again (user choice 2026-12-07; the user
# uninstalls v1.33 first, so the v1.33 cert is NOT expected any more).
# Required unless SKIP_RELEASE=1.
REL_KS=${REL_KS:-/workspace/work/keys/simple-release.keystore}
REL_PASS=${REL_PASS:-/workspace/work/keys/simple-release.pass}
REL_ALIAS=${REL_ALIAS:-freenet-simple}
if [ "${SKIP_RELEASE:-0}" != "1" ]; then
  need $REL_KS $REL_PASS
  REL_APK=$FINAL/FreeNet2026-simple-$VER.apk
  # --key-pass is NOT given: apksigner reads lines sequentially when the
  # SAME file is named for both (the key password would be read from line
  # 2 -> "end of file reached"); without it the key password defaults to
  # the keystore password (PKCS12 keys share it).
  # v1.28: v2+v3 only (minSdk 26 — no JAR v1 files in META-INF).
  $BT/apksigner sign --ks "$REL_KS" --ks-key-alias "$REL_ALIAS" --ks-pass file:"$REL_PASS" --v1-signing-enabled false --out $REL_APK $UA
  rm -f $REL_APK.idsig
  $BT/apksigner verify --print-certs $REL_APK | grep -E "Signer #1 certificate (DN|SHA-256)"
  # v1.27: the release cert MUST be the key on the user's phone.
  # v1.34: the NEW key (generated for v1.34; the v1.33 cert is retired).
  # v1.44: the Muse release key again (b6dbf8cb…) — Hark's v1.41–v1.43
  # were signed with the OLD key (da2f011b…); v1.44's cert check
  # requires the Muse key, so a Hark-signed APK fails the build.
  WANT_CERT=${WANT_CERT:-b6dbf8cb5d2abe3dbd1bfc5c7fe05fd63e3b823fc718ac4eb2f6af1dbea9e7b7}
  $BT/apksigner verify --print-certs $REL_APK | grep -q "Signer #1 certificate SHA-256 digest: $WANT_CERT" \
    || { echo "BUILD FAIL: release cert SHA-256 is not $WANT_CERT"; exit 1; }
  echo "release cert SHA-256 OK ($WANT_CERT)"
  ls -l $REL_APK
fi
fi
echo "stage(s) [$STAGES] took $(( $(date +%s) - t0 ))s"
