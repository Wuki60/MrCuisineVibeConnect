#!/usr/bin/env bash
# Fast, self-contained tests for tools/setup/toque-setup.sh.
# Touches neither a real robot nor the network: adb and external binaries are stubbed,
# and synthetic Android boot images are generated in a temporary directory.
#
#   bash tools/setup/test-setup.sh
#
# Exit code 0 when every test passes.
set -u
set -o pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)
SETUP="$SCRIPT_DIR/toque-setup.sh"

TMP_ROOT=$(mktemp -d "${TMPDIR:-/tmp}/toque-setup-test.XXXXXX")
trap 'rm -rf "$TMP_ROOT"' EXIT

FAKE_HOME="$TMP_ROOT/home"
FAKE_BIN="$TMP_ROOT/bin"
mkdir -p "$FAKE_HOME" "$FAKE_BIN"

# Stub adb so CLI invocations (such as 'status') never probe or start a host adb daemon.
cat > "$FAKE_BIN/adb" << 'EOF'
#!/usr/bin/env bash
if [ "${1:-}" = "devices" ]; then
  printf 'List of devices attached\n'
fi
exit 0
EOF
chmod +x "$FAKE_BIN/adb"

PASS=0
FAIL=0

pass() {
  PASS=$((PASS + 1))
  printf 'PASS: %s\n' "$1"
}

fail_test() {
  FAIL=$((FAIL + 1))
  printf 'FAIL: %s\n' "$1" >&2
  if [ $# -ge 2 ] && [ -n "$2" ]; then
    printf '%s\n' "$2" | sed 's/^/  | /' >&2
  fi
}

assert_eq() {
  local name=$1 expected=$2 actual=$3
  if [ "$expected" = "$actual" ]; then
    pass "$name"
  else
    fail_test "$name" "expected: '$expected', actual: '$actual'"
  fi
}

assert_contains() {
  local name=$1 needle=$2 haystack=$3
  case "$haystack" in
    *"$needle"*) pass "$name" ;;
    *) fail_test "$name" "missing '$needle' in output: $haystack" ;;
  esac
}

run_expect() {
  local name=$1 expected_rc=$2 expected_text=$3
  shift 3
  local out rc
  out=$("$@" 2>&1)
  rc=$?
  if [ "$rc" -ne "$expected_rc" ]; then
    fail_test "$name" "expected exit $expected_rc, got $rc. Output: $out"
    return
  fi
  if [ -n "$expected_text" ]; then
    assert_contains "$name" "$expected_text" "$out"
  else
    pass "$name"
  fi
}

# Run a bash snippet with toque-setup.sh sourced in an isolated subshell and workdir.
run_sourced() {
  local name=$1 expected_rc=$2 expected_text=$3 work_name=$4 body=$5
  local w="$TMP_ROOT/$work_name" out rc
  mkdir -p "$w"
  out=$(
    HOME="$FAKE_HOME" ANDROID_HOME="" ANDROID_SDK_ROOT="" PATH="$FAKE_BIN:$PATH" \
      bash -c '
        set -u
        set -o pipefail
        source "$1" --work "$2"
        eval "$3"
      ' _ "$SETUP" "$w" "$body" 2>&1
  )
  rc=$?
  if [ "$rc" -ne "$expected_rc" ]; then
    fail_test "$name" "expected exit $expected_rc, got $rc. Output: $out"
    return
  fi
  if [ -n "$expected_text" ]; then
    assert_contains "$name" "$expected_text" "$out"
  else
    pass "$name"
  fi
}

# ---------------------------------------------------------------- 1. Syntax

run_expect "bash -n syntax check on toque-setup.sh" 0 "" \
  bash -n "$SETUP"

# ---------------------------------------------------------------- 2. CLI usage & validation

run_expect "--help exits 0 with usage" 0 "Usage: tools/setup/toque-setup.sh" \
  env HOME="$FAKE_HOME" PATH="$FAKE_BIN:$PATH" bash "$SETUP" --help

run_expect "-h exits 0 with steps list" 0 "Steps: status prepare backup" \
  env HOME="$FAKE_HOME" PATH="$FAKE_BIN:$PATH" bash "$SETUP" -h

run_expect "unknown step exits 1" 1 "Unknown step: bogus-step" \
  env HOME="$FAKE_HOME" PATH="$FAKE_BIN:$PATH" bash "$SETUP" bogus-step

run_expect "unknown option exits 1" 1 "Unknown option: --nope" \
  env HOME="$FAKE_HOME" PATH="$FAKE_BIN:$PATH" bash "$SETUP" --nope

run_expect "option missing value exits 1" 1 "Option --work needs a value." \
  env HOME="$FAKE_HOME" PATH="$FAKE_BIN:$PATH" bash "$SETUP" --work

run_expect "unexpected extra positional arg exits 1" 1 "Unexpected argument: extra" \
  env HOME="$FAKE_HOME" PATH="$FAKE_BIN:$PATH" bash "$SETUP" status extra

run_expect "non-numeric --wait-seconds exits 1" 1 "take a number of seconds" \
  env HOME="$FAKE_HOME" PATH="$FAKE_BIN:$PATH" bash "$SETUP" status --wait-seconds abc

run_expect "non-numeric --mtk-timeout exits 1" 1 "take a number of seconds" \
  env HOME="$FAKE_HOME" PATH="$FAKE_BIN:$PATH" bash "$SETUP" status --mtk-timeout xyz

# ---------------------------------------------------------------- 3. status on empty workdir

EMPTY_WORK="$TMP_ROOT/empty-work"
STATUS_OUT=$(
  HOME="$FAKE_HOME" ANDROID_HOME="" ANDROID_SDK_ROOT="" PATH="$FAKE_BIN:$PATH" \
    bash "$SETUP" status --work "$EMPTY_WORK" 2>&1
)
STATUS_RC=$?
assert_eq "status on empty workdir exits 0" "0" "$STATUS_RC"
assert_contains "status prints work folder" "Work folder: $EMPTY_WORK" "$STATUS_OUT"
assert_contains "status prints empty done steps" "Done steps: " "$STATUS_OUT"
assert_contains "status points to prepare next" "Next step: prepare" "$STATUS_OUT"
assert_contains "status notes default TWRP image" "TWRP image for the flash steps: hack/recovery.img" "$STATUS_OUT"
if [ -d "$EMPTY_WORK" ]; then
  pass "status creates empty workdir"
else
  fail_test "status creates empty workdir" "$EMPTY_WORK was not created"
fi

DONE_WORK="$TMP_ROOT/done-work"
mkdir -p "$DONE_WORK"
cat > "$DONE_WORK/state.txt" << 'EOF'
done-prepare=2026-01-01T00:00:00
done-backup=2026-01-01T00:01:00
done-flash-twrp=2026-01-01T00:02:00
done-root=2026-01-01T00:03:00
done-flash-root=2026-01-01T00:04:00
done-android=2026-01-01T00:05:00
done-install=2026-01-01T00:06:00
done-wifi=2026-01-01T00:07:00
twrp-own-kernel-sha256=deadbeef
EOF
DONE_STATUS_OUT=$(
  HOME="$FAKE_HOME" ANDROID_HOME="" ANDROID_SDK_ROOT="" PATH="$FAKE_BIN:$PATH" \
    bash "$SETUP" status --work "$DONE_WORK" 2>&1
)
DONE_STATUS_RC=$?
assert_eq "status on completed workdir exits 0" "0" "$DONE_STATUS_RC"
assert_contains "status reports Everything is done" "Everything is done." "$DONE_STATUS_OUT"
assert_contains "status reports own-twrp when recorded" "twrp-own-kernel.img" "$DONE_STATUS_OUT"

# ---------------------------------------------------------------- 4. Pure helpers

run_sourced "hex converts decimal to lowercase hex" 0 "0x1000000 0x0" "w-hex" '
  printf "%s %s\n" "$(hex 16777216)" "$(hex 0)"
'

run_sourced "state_set / state_get / state_has overwrite cleanly" 0 "yes|two|count=1" "w-state" '
  state_set foo one
  state_set foo two
  state_set bar baz
  has=$(state_has foo && echo yes || echo no)
  val=$(state_get foo)
  cnt=$(grep -c "^foo=" "$STATE_FILE")
  printf "%s|%s|count=%s\n" "$has" "$val" "$cnt"
'

run_sourced "sha and fsize match known file" 0 "5|hello-ok" "w-sha" '
  f="$WORK/sample.bin"
  printf "hello" > "$f"
  sz=$(fsize "$f")
  h=$(sha "$f")
  # sha256("hello") = 2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824
  [ "$h" = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824" ] && label="hello-ok" || label="bad:$h"
  printf "%s|%s\n" "$sz" "$label"
'

# ---------------------------------------------------------------- 5. Boot image & layout guards

run_sourced "check_boot_image rejects missing file" 2 "STOP: test-boot missing:" "w-boot-missing" '
  check_boot_image "$WORK/nope.img" "test-boot"
'

run_sourced "check_boot_image rejects wrong size" 2 "STOP: test-boot has the wrong size" "w-boot-size" '
  PARTITION_SIZE=4096
  printf "ANDROID!" > "$WORK/short.img"
  check_boot_image "$WORK/short.img" "test-boot"
'

run_sourced "check_boot_image rejects non-ANDROID! header" 2 "STOP: test-boot is not an Android boot image" "w-boot-magic" '
  PARTITION_SIZE=4096
  dd if=/dev/zero of="$WORK/bad.img" bs=4096 count=1 2>/dev/null
  check_boot_image "$WORK/bad.img" "test-boot"
'

run_sourced "check_boot_image accepts valid header and size" 0 "valid-ok" "w-boot-ok" '
  PARTITION_SIZE=4096
  dd if=/dev/zero of="$WORK/good.img" bs=4096 count=1 2>/dev/null
  printf "ANDROID!" | dd of="$WORK/good.img" bs=1 seek=0 conv=notrunc 2>/dev/null
  check_boot_image "$WORK/good.img" "test-boot"
  echo "valid-ok"
'

run_sourced "check_layout rejects missing scatter file" 2 "STOP: Scatter file missing or checksum mismatch" "w-layout-missing" '
  check_layout
'

run_sourced "scatter_field and check_layout validate offsets and sizes" 0 "layout-ok" "w-layout-ok" '
  mkdir -p "$HACK"
  cat > "$HACK/l706_dfbh_v_695scatter.txt" << "SCAT"
- partition_index: SYS10
  partition_name: boot
  linear_start_addr: 0x1d20000
  partition_size: 0x1000000
  region: EMMC_USER
- partition_index: SYS11
  partition_name: recovery
  linear_start_addr: 0x2d20000
  partition_size: 0x1000000
  region: EMMC_USER
SCAT
  SCATTER_SHA=$(sha "$HACK/l706_dfbh_v_695scatter.txt")
  [ "$(scatter_field boot region)" = "EMMC_USER" ]
  [ "$(scatter_field recovery linear_start_addr)" = "0x2d20000" ]
  check_layout
  echo "layout-ok"
'

run_sourced "check_layout rejects tampered boot offset" 2 "does not place 'boot' at 0x1d20000" "w-layout-bad" '
  mkdir -p "$HACK"
  cat > "$HACK/l706_dfbh_v_695scatter.txt" << "SCAT"
- partition_index: SYS10
  partition_name: boot
  linear_start_addr: 0x1d00000
  partition_size: 0x1000000
  region: EMMC_USER
- partition_index: SYS11
  partition_name: recovery
  linear_start_addr: 0x2d20000
  partition_size: 0x1000000
  region: EMMC_USER
SCAT
  SCATTER_SHA=$(sha "$HACK/l706_dfbh_v_695scatter.txt")
  check_layout
'

# ---------------------------------------------------------------- 6. get_twrp_image & ADB helpers

run_sourced "get_twrp_image fails when guide recovery.img is missing" 2 "STOP: TWRP" "w-twrp-missing" '
  get_twrp_image
'

run_sourced "get_twrp_image returns guide recovery.img on valid sha" 0 "/hack/recovery.img" "w-twrp-guide" '
  mkdir -p "$HACK"
  printf "fake-twrp" > "$HACK/recovery.img"
  TWRP_SHA=$(sha "$HACK/recovery.img")
  get_twrp_image
  printf "\n"
'

run_sourced "get_twrp_image fails if twrp-own-kernel.img missing when recorded" 2 "twrp-own-kernel.img is missing" "w-twrp-own-missing" '
  state_set twrp-own-kernel-sha256 "abcd"
  get_twrp_image
'

run_sourced "adb_device and adb_state handle USB and IP filtering" 0 "USB1:device|recovery|recovery" "w-adb" '
  ADB="$WORK/fake-adb"
  cat > "$ADB" << "ADBE"
#!/usr/bin/env bash
if [ "$1" = "devices" ]; then
  printf "List of devices attached\n192.168.1.40:5555\trecovery\nUSB1\tdevice\n"
fi
ADBE
  chmod +x "$ADB"
  usb=$(adb_device usb)
  st_any=$(adb_state)
  IP="192.168.1.40"
  st_ip=$(adb_state)
  printf "%s:%s|%s|%s\n" "${usb%%	*}" "${usb#*	}" "$st_any" "$st_ip"
'

run_sourced "check_twrp_uptime allows uptime <= 300s" 0 "uptime-ok" "w-uptime-ok" '
  adb_run() { printf "120.45 100.00\n"; }
  check_twrp_uptime
  echo "uptime-ok"
'

run_sourced "check_twrp_uptime stops with HUMAN exit 3 when > 300s" 3 "HUMAN: TWRP has been running for 350 s" "w-uptime-high" '
  adb_run() { printf "350.80 100.00\n"; }
  check_twrp_uptime
'

run_sourced "get_machine_mode parses hardware, twin, missing, and unreadable" 0 "hardware|twin|demo|demo|empty" "w-mode" '
  adb_run() { printf "<map><string name=\"mode\">hardware</string></map>\n"; }
  m1=$(get_machine_mode)
  adb_run() { printf "<map><string name=\"mode\">twin</string></map>\n"; }
  m2=$(get_machine_mode)
  adb_run() { printf "cat: /data/data/app.toque/shared_prefs/toque.xml: No such file or directory\n"; }
  m3=$(get_machine_mode)
  adb_run() { printf "<map><string name=\"mode\">weird</string></map>\n"; }
  m4=$(get_machine_mode)
  adb_run() { printf "su: permission denied\n"; }
  m5=$(get_machine_mode)
  [ -z "$m5" ] && m5="empty"
  printf "%s|%s|%s|%s|%s\n" "$m1" "$m2" "$m3" "$m4" "$m5"
'

# ---------------------------------------------------------------- 7. Synthetic boot images, robot_project, own-twrp & step guards

# Helper Python snippet embedded in sourced tests to build tiny valid ANDROID! images.
MAKE_IMG_PY='
import gzip, math, struct, sys
def make_img(path, project, build_tag, ramdisk_extra, total_size=0):
    page = 2048
    k_txt = f"junk\x00Linux version 3.18.19 (test@pc) #1 {build_tag}\x00".encode()
    if project:
        k_txt += f"drivers/misc/mediatek/imgsensor/src/mt6580/camera_project/{project}/kd_camera_hw.c\x00".encode()
    k_txt += b"x" * 256
    head = bytearray(64)
    struct.pack_into("<I", head, 0x24, 0x016F2818)
    kernel = bytes(head) + gzip.compress(k_txt) + b"DT-" + project.encode()
    ramdisk = gzip.compress(b"070701 default.prop\x00" + ramdisk_extra.encode())
    k_pad = int(math.ceil(len(kernel) / page)) * page
    r_pad = int(math.ceil(len(ramdisk) / page)) * page
    size = total_size if total_size > 0 else (page + k_pad + r_pad)
    img = bytearray(size)
    img[0:8] = b"ANDROID!"
    struct.pack_into("<9I", img, 8, len(kernel), 0x80008000, len(ramdisk), 0x84000000, 0, 0x8E000000, 0x80F00000, page, 0)
    img[page:page + len(kernel)] = kernel
    img[page + k_pad:page + k_pad + len(ramdisk)] = ramdisk
    with open(path, "wb") as f:
        f.write(img)
'

if command -v python3 >/dev/null 2>&1; then
  run_sourced "robot_project extracts project name from synthetic boot image" 0 "spm188a|l706_dfbh_v_695|none" "w-proj" "
    mkdir -p \"\$BACKUP\"
    python3 - \"\$BACKUP/a.img\" \"\$BACKUP/b.img\" \"\$BACKUP/c.img\" << 'PY'
$MAKE_IMG_PY
make_img(sys.argv[1], 'spm188a', '2022', 'rd', 65536)
make_img(sys.argv[2], 'l706_dfbh_v_695', '2018', 'rd', 65536)
make_img(sys.argv[3], '', '2018', 'rd', 65536)
PY
    p1=\$(robot_project \"\$BACKUP/a.img\")
    p2=\$(robot_project \"\$BACKUP/b.img\")
    p3=\$(robot_project \"\$BACKUP/c.img\")
    [ -z \"\$p3\" ] && p3=\"none\"
    printf '%s|%s|%s\n' \"\$p1\" \"\$p2\" \"\$p3\"
  "

  run_sourced "step_own_twrp builds twrp-own-kernel.img and updates state" 0 "own-twrp-ok" "w-owntwrp" "
    PARTITION_SIZE=65536
    mkdir -p \"\$BACKUP\" \"\$HACK\"
    python3 - \"\$BACKUP/boot-original.img\" \"\$HACK/recovery.img\" << 'PY'
$MAKE_IMG_PY
make_img(sys.argv[1], 'spm188a', '2022', 'stock-rd', 65536)
make_img(sys.argv[2], 'l706_dfbh_v_695', '2018', 'twrp-rd', 0)
PY
    TWRP_SHA=\$(sha \"\$HACK/recovery.img\")
    state_set boot-original-sha256 \"\$(sha \"\$BACKUP/boot-original.img\")\"
    state_set done-backup \"2026-01-01T00:00:00\"
    step_own_twrp
    [ -f \"\$WORK/twrp-own-kernel.img\" ]
    [ \"\$(robot_project \"\$WORK/twrp-own-kernel.img\")\" = \"spm188a\" ]
    [ \"\$(get_twrp_image)\" = \"\$WORK/twrp-own-kernel.img\" ]
    echo 'own-twrp-ok'
  "

  run_sourced "step_own_twrp is a no-op when robot kernel matches guide TWRP" 0 "already carries this robot's kernel" "w-owntwrp-same" "
    PARTITION_SIZE=65536
    mkdir -p \"\$BACKUP\" \"\$HACK\"
    python3 - \"\$BACKUP/boot-original.img\" \"\$HACK/recovery.img\" << 'PY'
$MAKE_IMG_PY
make_img(sys.argv[1], 'l706_dfbh_v_695', '2018', 'stock-rd', 65536)
make_img(sys.argv[2], 'l706_dfbh_v_695', '2018', 'twrp-rd', 0)
PY
    TWRP_SHA=\$(sha \"\$HACK/recovery.img\")
    state_set boot-original-sha256 \"\$(sha \"\$BACKUP/boot-original.img\")\"
    state_set done-backup \"2026-01-01T00:00:00\"
    step_own_twrp
  "

  run_sourced "step_flash_twrp refuses spm188a without own-twrp" 2 "Run 'own-twrp', then 'flash-twrp' again" "w-guard-spm" "
    PARTITION_SIZE=65536
    mkdir -p \"\$BACKUP\"
    python3 - \"\$BACKUP/boot-original.img\" << 'PY'
$MAKE_IMG_PY
make_img(sys.argv[1], 'spm188a', '2022', 'stock-rd', 65536)
PY
    state_set done-backup \"2026-01-01T00:00:00\"
    step_flash_twrp
  "

  run_sourced "step_flash_twrp refuses unknown board without own-twrp" 2 "a board this guide does not know" "w-guard-unk" "
    PARTITION_SIZE=65536
    mkdir -p \"\$BACKUP\"
    python3 - \"\$BACKUP/boot-original.img\" << 'PY'
$MAKE_IMG_PY
make_img(sys.argv[1], 'other_board_xyz', '2023', 'stock-rd', 65536)
PY
    state_set done-backup \"2026-01-01T00:00:00\"
    step_flash_twrp
  "
else
  printf 'SKIP: python3 not found; skipping synthetic boot-image tests\n'
fi

run_sourced "step_own_twrp refuses to run before backup" 2 "Run 'backup' first" "w-guard-owntwrp" '
  step_own_twrp
'

run_sourced "step_flash_twrp refuses to run before backup" 2 "Run 'backup' first" "w-guard-flashtwrp" '
  step_flash_twrp
'

run_sourced "step_flash_root refuses to run before root" 2 "Run 'root' first" "w-guard-flashroot" '
  step_flash_root
'

run_sourced "step_flash_root refuses tampered boot-magisk.img" 2 "boot-magisk.img changed since 'root'" "w-guard-magisk" '
  PARTITION_SIZE=4096
  dd if=/dev/zero of="$WORK/boot-magisk.img" bs=4096 count=1 2>/dev/null
  printf "ANDROID!" | dd of="$WORK/boot-magisk.img" bs=1 seek=0 conv=notrunc 2>/dev/null
  state_set done-root "2026-01-01T00:00:00"
  state_set boot-magisk-sha256 "0000"
  step_flash_root
'

run_sourced "step_install refuses when no APK is available" 2 "No Toque APK" "w-guard-install" '
  mkdir -p "$DOWNLOADS"
  step_install
'

run_sourced "step_unroot refuses when backup checksum mismatches" 2 "The backups differ" "w-guard-unroot-sha" '
  PARTITION_SIZE=4096
  mkdir -p "$BACKUP"
  for f in "$BACKUP/boot-original.img" "$BACKUP/recovery-original.img"; do
    dd if=/dev/zero of="$f" bs=4096 count=1 2>/dev/null
    printf "ANDROID!" | dd of="$f" bs=1 seek=0 conv=notrunc 2>/dev/null
  done
  state_set boot-original-sha256 "badhash"
  state_set recovery-original-sha256 "$(sha "$BACKUP/recovery-original.img")"
  step_unroot
'

run_sourced "step_unroot refuses when Toque is still installed on device" 2 "Toque is still installed" "w-guard-unroot-pkg" '
  PARTITION_SIZE=4096
  mkdir -p "$BACKUP" "$HACK"
  for f in "$BACKUP/boot-original.img" "$BACKUP/recovery-original.img"; do
    dd if=/dev/zero of="$f" bs=4096 count=1 2>/dev/null
    printf "ANDROID!" | dd of="$f" bs=1 seek=0 conv=notrunc 2>/dev/null
  done
  printf "fake-twrp" > "$HACK/recovery.img"
  TWRP_SHA=$(sha "$HACK/recovery.img")
  ADB="$WORK/fake-adb"
  printf "#!/usr/bin/env bash\nexit 0\n" > "$ADB"
  chmod +x "$ADB"
  adb_state() { printf "device"; }
  adb_run() { printf "package:app.toque\n"; }
  step_unroot
'

printf '\nSummary: %d passed, %d failed\n' "$PASS" "$FAIL"
[ "$FAIL" -eq 0 ]
