#!/bin/sh
# Exercise the actual publishers and writer call sites in scratch space. Pass the scripts and
# fixture explicitly to run the same test on Android. No root, device properties or boot writes.
set -eu
here=$(dirname "$0")
writer=${1:-$here/../../root/glassworks_bootwriter.sh}
agent=${2:-$here/../glassworks_agent.sh}
gold=${3:-$here/bootwriter-messages.tsv}
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
sh -n "$writer"
sh -n "$agent"
# Only the publishing functions and the agent's post-restart check. Never run service startup.
sed -n '/^pub() {/,/^}/p; /^refuse() {/p; /^wait_() {/p; /^fail() {/p' "$writer" > "$scratch/functions"
sed -n '/^bw_pub() {/,/^}/p; /^bw_check() {/,/^}/p' "$agent" >> "$scratch/functions"
# Each writer call keeps the English and metadata together. Run the calls with fixed inputs,
# including both file loops, without executing the boot operations around them.
sed -nE 's/^.*(fail|refuse|wait_ [a-z-]+|pub [a-z-]+) ("[^"]*" "GW_BW_[^"]*").*$/emit \1 \2/p' "$writer" > "$scratch/calls"
LC_ALL=C sort "$gold" > "$scratch/expected"
(
  cd "$scratch"
  . ./functions
  chown() { :; }
  setprop() { :; }
  date() { echo 1; }
  say() { printf '%s\n' "$*" > logged; }
  state_set() { printf '%s\n' "$*" > private; }
  # Inputs to the writer functions and call sites sourced from the scripts under test.
  export PUB=pub PUB_DIR=pub W=work BUNDLE_V=1
  export DEV=/example/boot free_=125952 NEED_KB=262144
  export f=glassworks_verify b=glassworks_verify st_=7 r_=7 part=kernel
  capture() {
    {
      IFS= read -r first
      IFS= read -r code
    } < pub/boot-writer
    state=${first%% *}
    text=${first#* 1 }
    [ "$(cat logged)" = "$1$state: $text" ]
    if [ "$state" = refused ]; then [ "$(cat private)" = "refused 1 $text" ]; fi
    printf '%s\t%s\t%s\n' "$state" "$code" "$text" >> actual
  }
  emit() {
    rm -f pub/boot-writer logged private
    result=0
    ( "$@" ) || result=$?
    case "$1" in fail) [ "$result" = 1 ] ;; *) [ "$result" = 0 ] ;; esac
    capture ""
  }
  . ./calls

  export BOOT=files BU_DIR=upgrade GWA_BOOTDEV=boot GWA_BW_TRIES=1
  mkdir files upgrade loader
  echo fixture > boot
  digest=$(sha256sum boot | cut -d' ' -f1)
  getprop() {
    case "$1" in
      ro.glassworks.frame.id) echo "$frame" ;;
      init.svc.glassworks_agent) echo running ;;
      init.svc.glassworks_netwatch) echo "$slot" ;;
      persist.glassworks.radio_mode) echo "$mode" ;;
    esac
  }
  after() {
    rm -f pub/boot-writer logged
    frame=$2; slot=$3; mode=$4
    echo "restarting backup $5 1 thread_router" > "$1/state"
    bw_check "$1"
    wait
    capture "boot writer: "
    [ "$(cat "$1/state")" = "checked $state" ]
  }
  after loader missing running thread_router "$digest"
  after loader aqara-s1-plus stopped thread_router "$digest"
  after loader aqara-s1-plus running zigbee_tcp "$digest"
  after loader aqara-s1-plus running thread_router different
  after loader aqara-s1-plus running thread_router "$digest"
  after upgrade aqara-s1-plus running thread_router "$digest"
  echo fixture > files/glassworks_bundle.keys
  after upgrade aqara-s1-plus running thread_router "$digest"
  LC_ALL=C sort -u actual > unique
  diff -u expected unique
)
