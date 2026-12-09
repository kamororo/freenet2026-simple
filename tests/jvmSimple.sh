#!/bin/bash
# فری‌نت ساده — v1.47 JVM suite (jvmSimple). v1.47: + V147Pure + TestV147Model. v1.48: + V148Pure + TestV148Model. v1.49: + V149Pure + TestV149Model. v1.50: + V150Pure + TestV150Model. v1.46: + V146Pure + TestV146Model. v1.45: + V145Pure + TestV145Model. v1.44: + V144Pure + TestV144Model. v1.43: + V143Pure + TestV143Model. v1.42: + V142Pure + TestV142Model. v1.41: + V141Pure + TestV141Model. v1.40: + V140Pure + TestV140Model. v1.39: + V139Pure + TestV139Model. v1.38: + V138Pure + TestV138Model. v1.37: + V137Pure + TestV137Model. v1.36: + V136Pure + TestV136Model. v1.35: + V135Pure + TestV135Model. v1.34: + V134Pure + TestV134Model + TestV134Home. v1.33: + V133Pure + TestV133Model. v1.32: + V132Pure + TestV132Model. v1.31: + V131Pure + TestV131Model. v1.30: + V130Pure + TestV130Model. v1.29: + V129Pure + TestV129Model. v1.28: + V128Pure + TestV128Model. v1.27: + CdnFastPathPure + TestV127Model; ONLY_COMPILE=1 / ONLY_RUN=1 split the two steps (120 s sandbox limit).
# Compiles AetherRungPlan + AetherCli (+ AshaCarrier, its only
# sibling) + FreeSpeedPure + FreeportPure +
# SplitTunnelPure + SimpleHomeGeometry + SimpleHalo +
# SimpleHomeBackground + SpeedMath +
# TestMainSimple for real
# and runs the pins (ladder, probe cap, H2-first plan, 8s H3 waits,
# retry cap, 400 fast-abort, race adoption, 256 KiB race probe,
# WARP ping prover, exit REMOVAL + WG-rung audit fix + wide dialogs,
# About RTL, stamps,
# separation, engines,
# UI strings, manifest components, pack list, icon, v1.4 button
# geometry (40% smaller glyph), UID speeds, slide nav, instant cancel,
# v2ray removal, slow animated state-aware halo, Theme 1 design only
# (Theme 2 deleted), compact settings, شب/روز/خودکار labels, gear
# icon, no chevrons, state-aware title + nav,
# v1.8 Freeport WARP items (judge floor + rotation + settle-for-slow,
# SpeedGuard floor/confirm/refresh-cap, scout quiet-gate + swap margin
# + never-touches-CLI, parallel rung lanes + first-win, stale-timeout
# env, fast-path budgets unchanged)). Pure JVM, no
# Android, no network — except AetherCli/AshaCarrier, which need
# android.jar on the classpath for android.util.Log / Context
# (compile-time only; nothing Android runs). Logs land in tests/
# next to this script.
# Expect 0 FAIL.
set -o pipefail
# v1.26: sandbox paths (overridable)
SRC=${SRC:-$(cd "$(dirname "$0")/.." && pwd)}
S=$SRC/src/com/renamer
T=$SRC/tests
LOGDIR=$SRC/tests
KOTLIN=/workspace/tools/kotlin/kotlinc/bin/kotlinc
ANDROID_JAR=/workspace/tools/sdk/platforms/android-34/android.jar
export PATH=/workspace/tools/jdk/bin:$PATH
# v1.22: kotlinc defaults to -Xmx256M and the source set no
# longer fits (compile died OutOfMemoryError: Java heap space
# once TestV122* joined) — same heap raise as build.sh.
export JAVA_OPTS="-Xmx3072m"

JAR=${JAR:-/tmp/testSimple143.jar}
echo "== compile (AetherRungPlan + AetherCli + AshaCarrier + FreeSpeedPure + FreeportPure + SplitTunnelPure + SimpleHomeGeometry + SimpleHalo + SimpleHomeBackground + SpeedMath + LogFormatPure + ConnectTracePure + PsiphonConfigPure + PsiphonRegions + PsiphonMethodsPure + PsiphonOptionsPure + AppLogMirror + SessionGatePure + CdnPools + PsiphonAutoScannerPure + PsiphonTunLifecyclePure + TestMainSimple + v1.17 pures (HomeMethodLabelPure + ExitStampPure + WarpGatewayScanPure + WarpFetchRetryPure + PsiphonLanLabelPure) + v1.18 pure (PsiphonLivePure) + v1.20 pures (WarpJudgePure + WarpTlsRefusalPure) + v1.25 pures (MeekDemotionPure + AutoPrepPure)) =="
if [ "${ONLY_RUN:-0}" != "1" ]; then
"$KOTLIN" -cp "$ANDROID_JAR" \
  "$S/AetherRungPlan.kt" \
  "$S/AetherCli.kt" \
  "$S/AshaCarrier.kt" \
  "$S/FreeSpeedPure.kt" \
  "$S/FreeportPure.kt" \
  "$S/SplitTunnelPure.kt" \
  "$S/SimpleHomeGeometry.kt" \
  "$S/SimpleHalo.kt" \
  "$S/SimpleHomeBackground.kt" \
  "$S/SpeedMath.kt" \
  "$S/LogFormatPure.kt" \
  "$S/ConnectTracePure.kt" \
  "$S/PsiphonConfigPure.kt" \
  "$S/PsiphonRegions.kt" \
  "$S/PsiphonMethodsPure.kt" \
  "$S/PsiphonOptionsPure.kt" \
  "$S/AppLogMirror.kt" \
  "$S/SessionGatePure.kt" \
  "$S/CdnPools.kt" \
  "$S/PsiphonAutoScannerPure.kt" \
  "$S/MeekDemotionPure.kt" \
  "$S/AutoPrepPure.kt" \
  "$S/PsiphonRemoteListPure.kt" \
  "$S/PsiphonTunLifecyclePure.kt" \
  "$S/PsiphonRunGuardPure.kt" \
  "$S/WarpRepairPure.kt" \
  "$S/HomeExitLabelPure.kt" \
  "$S/TunCliArgsPure.kt" \
  "$S/PsiphonRunMethodPure.kt" \
  "$S/TunStopHandshakePure.kt" \
  "$S/HomeMethodLabelPure.kt" \
  "$S/ExitStampPure.kt" \
  "$S/WarpGatewayScanPure.kt" \
  "$S/WarpFetchRetryPure.kt" \
  "$S/PsiphonLanLabelPure.kt" \
  "$S/PsiphonLivePure.kt" \
  "$S/PsiphonPingPure.kt" \
  "$S/PsiphonSwitchPure.kt" \
  "$S/DisconnectProofPure.kt" \
  "$S/WarpJudgePure.kt" \
  "$S/WarpTlsRefusalPure.kt" \
  "$S/TunStopHandshakePure.kt" \
  "$S/UpdateCheckPure.kt" \
  "$S/CdnFastPathPure.kt" \
  "$S/V128Pure.kt" \
  "$S/V129Pure.kt" \
  "$S/V130Pure.kt" \
  "$S/V131Pure.kt" \
  "$S/V132Pure.kt" \
  "$S/V133Pure.kt" \
  "$S/V134Pure.kt" \
  "$S/V135Pure.kt" \
  "$S/V136Pure.kt" \
  "$S/V137Pure.kt" \
  "$S/V138Pure.kt" \
  "$S/V139Pure.kt" \
  "$S/V140Pure.kt" \
  "$S/V141Pure.kt" \
  "$S/V142Pure.kt" \
  "$S/V143Pure.kt" \
  "$S/V144Pure.kt" \
  "$S/V145Pure.kt" \
  "$S/V146Pure.kt" \
  "$S/V147Pure.kt" \
  "$S/V148Pure.kt" \
  "$S/V149Pure.kt" \
  "$S/V150Pure.kt" \
  "$T/TestMainSimple.kt" \
  "$T/TestV114Home.kt" \
  "$T/TestV114Model.kt" \
  "$T/TestV115Home.kt" \
  "$T/TestV115Model.kt" \
  "$T/TestV116Home.kt" \
  "$T/TestV116Model.kt" \
  "$T/TestV117Home.kt" \
  "$T/TestV117Model.kt" \
  "$T/TestV118Home.kt" \
  "$T/TestV118Model.kt" \
  "$T/TestV119Home.kt" \
  "$T/TestV119Model.kt" \
  "$T/TestV120Home.kt" \
  "$T/TestV120Model.kt" \
  "$T/TestV121Home.kt" \
  "$T/TestV121Model.kt" \
  "$T/TestV122Home.kt" \
  "$T/TestV122Model.kt" \
  "$T/TestV123Home.kt" \
  "$T/TestV123Model.kt" \
  "$T/TestV124Home.kt" \
  "$T/TestV124Model.kt" \
  "$T/TestV125Home.kt" \
  "$T/TestV125Model.kt" \
  "$T/TestV126Model.kt" \
  "$T/TestV127Model.kt" \
  "$T/TestV128Model.kt" \
  "$T/TestV129Model.kt" \
  "$T/TestV130Model.kt" \
  "$T/TestV131Model.kt" \
  "$T/TestV132Model.kt" \
  "$T/TestV133Model.kt" \
  "$T/TestV134Model.kt" \
  "$T/TestV134Home.kt" \
  "$T/TestV135Model.kt" \
  "$T/TestV136Model.kt" \
  "$T/TestV137Model.kt" \
  "$T/TestV138Model.kt" \
  "$T/TestV139Model.kt" \
  "$T/TestV140Model.kt" \
  "$T/TestV141Model.kt" \
  "$T/TestV142Model.kt" \
  "$T/TestV143Model.kt" \
  "$T/TestV144Model.kt" \
  "$T/TestV145Model.kt" \
  "$T/TestV146Model.kt" \
  "$T/TestV147Model.kt" \
  "$T/TestV148Model.kt" \
  "$T/TestV149Model.kt" \
  "$T/TestV150Model.kt" \
  -include-runtime -d "$JAR" 2>&1 | tee "$LOGDIR/jvmSimple-compile.log"
COMPILE_EXIT=${PIPESTATUS[0]}
echo "compile exit: $COMPILE_EXIT"
if [ "$COMPILE_EXIT" != "0" ]; then echo "== jvmSimple FAILED at compile =="; exit 1; fi
fi
if [ "${ONLY_COMPILE:-0}" = "1" ]; then echo "== compile only: done =="; exit 0; fi
: > "$LOGDIR/jvmSimple-run.log"
echo "== run TestMainSimple (src=$SRC) =="
java ${KEEPGOING:+-Djvm.keepgoing=1} -Djvm.src=$SRC -cp "$JAR" "com.renamer.TestMainSimple" 2>&1 | tee -a "$LOGDIR/jvmSimple-run.log"
RUN_EXIT=${PIPESTATUS[0]}
echo "== TestMainSimple DONE (run exit $RUN_EXIT) =="
if [ "$RUN_EXIT" != "0" ]; then echo "== jvmSimple FAILED =="; exit 1; fi
echo "== jvmSimple ALL GREEN =="
exit 0
