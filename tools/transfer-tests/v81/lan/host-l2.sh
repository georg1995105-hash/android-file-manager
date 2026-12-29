#!/usr/bin/env bash
# Sourced only by the disposable GitHub-hosted AVD QA runner.
# No host uplink, route/NAT override, privileged guest, package install or new persistent service.
BR=f81qa-br; TAP_P=f81qa-phone; TAP_T=f81qa-tv
DHCP_METHOD=none; DHCP_PID=""; NETWORK_FILE=""; OWN_BR=0; OWN_P=0; OWN_T=0
L2_STAGE=start; L2_OK=false; L2_ISSUE=none
L2_FEATURES_OK=false
l2_summary(){
 F81_L2_STAGE="$L2_STAGE" F81_L2_OK="$L2_OK" F81_L2_ISSUE="$L2_ISSUE" F81_L2_DHCP="$DHCP_METHOD" F81_L2_FEATURES_OK="$L2_FEATURES_OK" \
 python3 - <<'PY'
import os,json,pathlib
out=pathlib.Path('files81-evidence'); out.mkdir(exist_ok=True)
o={'stage':os.environ['F81_L2_STAGE'],'ready':os.environ['F81_L2_OK']=='true',
   'issue':os.environ['F81_L2_ISSUE'],'dhcpBackend':os.environ['F81_L2_DHCP'],
   'officialWifiTapHelpObserved':os.environ['F81_L2_FEATURES_OK']=='true',
   'hostOnlyBridgeVerified':os.environ['F81_L2_OK']=='true',
   'bridgeWithoutUplinkConfigured':os.environ['F81_L2_OK']=='true',
   'configuredDhcpNoRouterOrDns':os.environ['F81_L2_OK']=='true'}
(out/'lan-topology-preflight.json').write_text(json.dumps(o,indent=2))
PY
}
l2_fail(){ L2_ISSUE="$1"; l2_summary; echo "Isolated topology preflight: $1"; return 1; }
l2_preflight(){
 L2_STAGE=host
 test "${GITHUB_ACTIONS:-}" = true && test "${RUNNER_ENVIRONMENT:-}" = github-hosted || { l2_fail wrong-runner; return 1; }
 test -c /dev/net/tun && test -r /dev/net/tun && test -w /dev/net/tun || { l2_fail tun-device-unavailable; return 1; }
 command -v ip >/dev/null && command -v bridge >/dev/null && command -v ss >/dev/null && sudo -n true || { l2_fail no-standard-host-tools-or-capability; return 1; }
 for dev in "$BR" "$TAP_P" "$TAP_T"; do
  if ip link show dev "$dev" >/dev/null 2>&1;then l2_fail preexisting-interface;return 1;fi
 done
 DNSMASQ="$(command -v dnsmasq || true)"
 if test -z "$DNSMASQ" && test -x /usr/sbin/dnsmasq;then DNSMASQ=/usr/sbin/dnsmasq;fi
 BUSYBOX="$(command -v busybox || true)"
 if test -n "$DNSMASQ";then
  DHCP_METHOD=dnsmasq
 elif test -n "$BUSYBOX" && "$BUSYBOX" --list | grep -Fxq udhcpd;then
  DHCP_METHOD=busybox-udhcpd
 elif command -v networkctl >/dev/null && systemctl is-active --quiet systemd-networkd && test -d /run/systemd/network;then
  DHCP_METHOD=active-networkd
 else
  l2_fail no-preinstalled-isolated-dhcp-backend;return 1
 fi
 # Select a nonoverlapping RFC1918 subnet without touching any host routes.
 prefix="$(python3 - <<'PY'
import ipaddress,json,subprocess
r=json.loads(subprocess.check_output(['ip','-j','-4','route','show','table','all']))
used=[]
for x in r:
 d=x.get('dst','default')
 if d in ('default','0.0.0.0/0'): continue
 try:used.append(ipaddress.ip_network(d,strict=False))
 except ValueError:pass
for p in ('192.168.241','192.168.181','172.31.241','10.231.241'):
 n=ipaddress.ip_network(p+'.0/24')
 if not any(n.overlaps(x) for x in used):print(p);break
else:raise SystemExit(1)
PY
 )" || { l2_fail no-unused-test-subnet;return 1; }
 test -n "$prefix" || { l2_fail no-unused-test-subnet;return 1; }
 export F81_L2_BR="$BR" F81_L2_TAP_PHONE="$TAP_P" F81_L2_TAP_TV="$TAP_T" F81_L2_SUBNET="$prefix.0/24" F81_L2_DHCP="$DHCP_METHOD"
 L2_STAGE=host-preflight-complete; l2_summary
}
l2_setup(){
 L2_STAGE=official-emulator-backend
 # A runtime help check of the actual installed SDK binary, not a feature claim from docs alone.
 help="$(emulator -help-all 2>&1 || true)"
 if ! grep -Eq -- '-wifi-tap( |<)' <<< "$help" || ! grep -q -- '-feature' <<< "$help";then
   # Some SDKs only expose the option's individual help.
   help="$(emulator -help-wifi-tap 2>&1 || true)"
   if ! grep -Eiq 'TAP interface|tap network|wifi-tap' <<< "$help" || grep -Eiq 'unknown|invalid option|no help' <<< "$help";then l2_fail sdk-wifi-tap-not-confirmed;return 1;fi
 fi
 L2_FEATURES_OK=true
 L2_STAGE=bridge
 sudo -n ip link add name "$BR" type bridge mcast_snooping 0 stp_state 0 || { l2_fail bridge-create-denied; return 1; }
 OWN_BR=1
 sudo -n ip tuntap add dev "$TAP_P" mode tap user "$(id -u)" || { l2_fail tap-phone-create-denied;return 1; }
 OWN_P=1
 sudo -n ip tuntap add dev "$TAP_T" mode tap user "$(id -u)" || { l2_fail tap-tv-create-denied;return 1; }
 OWN_T=1
 for dev in "$TAP_P" "$TAP_T";do
  sudo -n ip link set dev "$dev" master "$BR" || { l2_fail attach-own-tap-failed;return 1; }
  sudo -n ip link set dev "$dev" up || { l2_fail tap-up-failed;return 1; }
 done
 # No WAN/global forwarding change. Only the newly owned bridge forbids L3 forwarding.
 sudo -n sysctl -q -w "net.ipv4.conf.$BR.forwarding=0" >/dev/null || { l2_fail bridge-forwarding-guard-unavailable;return 1; }
 if test -r "/proc/sys/net/ipv6/conf/$BR/forwarding"; then
  sudo -n sysctl -q -w "net.ipv6.conf.$BR.forwarding=0" >/dev/null || { l2_fail bridge-ipv6-forwarding-guard-unavailable;return 1; }
 fi
 sudo -n ip link set dev "$BR" up || { l2_fail bridge-up-failed;return 1; }
 L2_STAGE=dhcp
 if test "$DHCP_METHOD" = active-networkd;then
  # The only changed networkd config matches the new test bridge by exact name.
  # No restart/start of a system service; reload applies just the new file.
  test -n "$prefix" && test -d /run/systemd/network || { l2_fail networkd-runtime-path-missing;return 1; }
  NETWORK_FILE=/run/systemd/network/00-files81-qa-bridge.network
  if test -e "$NETWORK_FILE";then NETWORK_FILE="";l2_fail existing-networkd-config;return 1;fi
  cat >"$D/own-l2.network" <<EOF
[Match]
Name=$BR
[Link]
RequiredForOnline=no
[Network]
Address=$prefix.1/24
DHCPServer=yes
ConfigureWithoutCarrier=yes
IgnoreCarrierLoss=yes
LinkLocalAddressing=no
IPv6AcceptRA=no
[DHCPServer]
PoolOffset=100
PoolSize=4
DefaultLeaseTimeSec=3600
MaxLeaseTimeSec=3600
EmitRouter=no
EmitDNS=no
EmitNTP=no
EmitTimezone=no
BindToInterface=yes
EOF
  sudo -n install -m 0644 "$D/own-l2.network" "$NETWORK_FILE" || { l2_fail networkd-single-config-denied;return 1; }
  sudo -n networkctl reload >/dev/null 2>&1 && sudo -n networkctl reconfigure "$BR" >/dev/null 2>&1 || { l2_fail networkd-bridge-reconfigure-failed;return 1; }
  local configured=false
  for i in $(seq 1 12);do
   if networkctl status --no-pager --lines=0 "$BR" 2>/dev/null | grep -Fq "$NETWORK_FILE" &&
      ip -4 addr show dev "$BR" | grep -Fq "$prefix.1/24";then configured=true;break;fi
   sleep 1
  done
  test "$configured" = true || { l2_fail networkd-exact-bridge-config-unconfirmed;return 1; }
 else
  sudo -n ip addr add "$prefix.1/24" dev "$BR" || { l2_fail bridge-address-failed;return 1; }
  test ! -e "$D/own-dhcp.pid" || { l2_fail preexisting-fixture-pid;return 1; }
  if test "$DHCP_METHOD" = dnsmasq;then
   sudo -n "$DNSMASQ" --conf-file=/dev/null --port=0 --interface="$BR" --except-interface=lo --bind-interfaces \
    --no-hosts --no-resolv --dhcp-range="$prefix.100,$prefix.103,255.255.255.0,1h" \
    --dhcp-option=option:router --dhcp-option=option:dns-server --dhcp-leasefile="$D/own-dhcp.leases" \
    --pid-file="$D/own-dhcp.pid" --user="$(id -un)" --group="$(id -gn)" >"$D/own-dhcp.log" 2>&1 ||
    { l2_fail dnsmasq-scoped-start-failed;return 1; }
  else
   touch "$D/own-dhcp.leases"
   cat >"$D/own-udhcpd.conf" <<EOF
start $prefix.100
end $prefix.103
interface $BR
max_leases 4
pidfile $D/own-dhcp.pid
lease_file $D/own-dhcp.leases
option subnet 255.255.255.0
option lease 3600
EOF
   sudo -n "$BUSYBOX" udhcpd "$D/own-udhcpd.conf" >"$D/own-dhcp.log" 2>&1 ||
    { l2_fail busybox-scoped-start-failed;return 1; }
  fi
  for i in $(seq 1 10);do test -s "$D/own-dhcp.pid" && break;sleep 1;done
  test -s "$D/own-dhcp.pid" || { l2_fail dhcp-fixture-pid-unconfirmed;return 1; }
  DHCP_PID="$(cat "$D/own-dhcp.pid")"
  [[ "$DHCP_PID" =~ ^[0-9]+$ ]] && sudo -n kill -0 "$DHCP_PID" || { l2_fail dhcp-process-unconfirmed;return 1; }
  # Verify the exact fixture's UDP socket is bound to the bridge. Never emit raw process/socket output.
  local bound=false
  for i in $(seq 1 4);do
   sockets="$(sudo -n ss -H -lunp | grep "pid=$DHCP_PID," || true)"
   if grep -Eq "%$BR:67[[:space:]]" <<< "$sockets" &&
      ! grep -v -E "%$BR:67[[:space:]]|^[[:space:]]*$" <<< "$sockets" | grep -q .;then bound=true;break;fi
   sleep 1
  done
  test "$bound" = true || { l2_fail dhcp-bridge-binding-not-proven;return 1; }

 fi
 # Exactly the two owned bridge ports; no uplink, no default route via the host bridge.
 test "$(ls -1 "/sys/class/net/$BR/brif" | sort | tr '\n' ' ')" = "$(printf '%s\n' "$TAP_P" "$TAP_T" | sort | tr '\n' ' ')" ||
  { l2_fail unexpected-bridge-port;return 1; }
 test "$(cat "/proc/sys/net/ipv4/conf/$BR/forwarding")" = 0 ||
  { l2_fail bridge-forwarding-not-disabled;return 1; }
 if ip -4 route show default dev "$BR" | grep -q .;then l2_fail bridge-has-default-route;return 1;fi
 L2_STAGE=isolated-host-ready; L2_OK=true; l2_summary
}
l2_cleanup(){
 if test -n "$DHCP_PID" && [[ "$DHCP_PID" =~ ^[0-9]+$ ]];then
  # Only stop our fixture PID with matching immutable invocation path.
  if sudo -n cat "/proc/$DHCP_PID/cmdline" 2>/dev/null | tr '\0' '\n' | grep -Fqx -e "--pid-file=$D/own-dhcp.pid" -e "$D/own-udhcpd.conf"; then
   sudo -n kill -TERM "$DHCP_PID" >/dev/null 2>&1 || :
  fi
 fi
 if test "$OWN_P" = 1;then sudo -n ip link delete dev "$TAP_P" >/dev/null 2>&1 || :;fi
 if test "$OWN_T" = 1;then sudo -n ip link delete dev "$TAP_T" >/dev/null 2>&1 || :;fi
 if test "$OWN_BR" = 1;then sudo -n ip link delete dev "$BR" >/dev/null 2>&1 || :;fi
 if test -n "$NETWORK_FILE" && test -e "$NETWORK_FILE";then
  # Remove only our exact unchanged file; never alter a concurrent edit.
  if sudo -n cmp -s "$D/own-l2.network" "$NETWORK_FILE";then
   sudo -n rm -f -- "$NETWORK_FILE" && sudo -n networkctl reload >/dev/null 2>&1 || :
  fi
 fi
}
