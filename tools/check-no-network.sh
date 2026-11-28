#!/usr/bin/env bash
# check-no-network.sh — fail if any code under app/src can reach the network
# other than through network/ (docs/ROUTE.md §5, SECURITY-INVARIANTS.md S9).
#
# network/ is the one place the HTTP client lives (OkHttp: Route.kt and
# RouteHttp.kt build it; RouteUrl lets the bridge carry a URL without it), and
# network/Socks5SocketFactory.kt the one place a socket is opened or an
# InetAddress made (to Tor's SOCKS port on 127.0.0.1, and the name-keeping
# placeholder OkHttp is handed; it never looks a name up), and
# network/OnionInbox.kt the one place a socket is listened on (the onion
# inbox's, bound to 127.0.0.1, which only Tor's onion service forwards to from
# outside the phone; it dials nothing and names no InetAddress; checked below
# line by line: every ServerSocket( there binds Socks5SocketFactory.TOR_HOST). Nothing else may
# open a connection, a socket, a download or a DNS lookup, and no WebView may
# load anything but the asset URL. getByName and getAllByName are refused
# everywhere, network/ included. The exceptions: the instrumented net-block
# test's loopback listener (in the test package's own process), which must
# record nothing (S8), and the JVM tests of network/ (a fake SOCKS server and
# MockWebServer on loopback), which never ship. And, for the card (ENG-667):
# the debug build's card simulator link, debug/.../flashcard/SimCardLink.kt,
# which reaches the applet in jCardSim on the loopback address and nowhere
# else (checked below line by line: one unconnected Socket(), connected only to
# InetAddress.getLoopbackAddress()), never in main/ or release/, so a release
# build has no socket outside network/; and the debug JVM tests of flashcard/ (src/testDebug) (a fake
# card server, and the real one's control port, on loopback), which never ship.
# And, for Nostr (ENG-677): network/RouteSocket.kt, the one place a WebSocket is
# made (OkHttp's, on the Tor client, to a relay); every other line of code that
# names a WebSocket fails, comments and a page script's `new WebSocket(` aside.
# RouteSocket.kt also wraps the sockets OkHttp is handed for a relay (so every
# frame is counted before it is read, red team A2): it may name socket and
# factory classes only to wrap them, checked below line by line: no socket is
# made or dialled there, only classes declared over the ones OkHttp makes.
#
#   tools/check-no-network.sh            check app/src
#   tools/check-no-network.sh <dir>      check another tree (the self-test uses this)
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
src="${1:-$root/app/src}"
route='main/java/io/islandbitcoin/foxy/network/Route.kt'
network='main/java/io/islandbitcoin/foxy/network/'
socks='main/java/io/islandbitcoin/foxy/network/Socks5SocketFactory.kt'
inbox='main/java/io/islandbitcoin/foxy/network/OnionInbox.kt'
relaySocket='main/java/io/islandbitcoin/foxy/network/RouteSocket.kt'
routeHttp='main/java/io/islandbitcoin/foxy/network/RouteHttp.kt'
networkTests='test/java/io/islandbitcoin/foxy/network/'
listener='androidTest/java/io/islandbitcoin/foxy/ListenerService.java'
cardsim='debug/java/io/islandbitcoin/foxy/flashcard/SimCardLink.kt'
cardTests='testDebug/java/io/islandbitcoin/foxy/flashcard/'

if [ ! -d "$src" ]; then
  echo "check-no-network: no such folder: $src" >&2
  exit 2
fi

fail=0
report() {
  echo "check-no-network: $1" >&2
  echo "$2" | sed 's/^/    /' >&2
  fail=1
}

# rule <name> <extended regex> [<allowed> ...]
# An allowed entry is a file (a path suffix under app/src) or, ending in '/', a
# folder; it is matched against the file's path only, never the line's text.
rule() {
  local name="$1" pattern="$2"
  shift 2
  local hits
  hits="$(grep -rnE --include='*.kt' --include='*.java' --include='*.kts' -e "$pattern" "$src" || true)"
  local a
  for a in "$@"; do
    hits="$(printf '%s\n' "$hits" | awk -v a="$a" '{
      path = $0; sub(/:[0-9]+:.*$/, "", path)
      if (substr(a, length(a)) == "/") { if (index(path, "/" a) > 0) next }
      else if (length(path) >= length(a) + 1 && substr(path, length(path) - length(a)) == "/" a) next
      print }' || true)"
  done
  hits="$(printf '%s' "$hits" | sed '/^$/d')"
  if [ -n "$hits" ]; then report "$name" "$hits"; fi
}

rule "HttpURLConnection" 'Http(s)?URLConnection'
rule "URL.openStream / openConnection" '\.openStream\(|\.openConnection\(|URLConnection'
# java.net.URL anywhere, imported or fully qualified: URL(u).readText() and
# .readBytes() are Kotlin extensions over openStream, so the openStream rule never
# sees them; a URL may not be built or reached outside Route.kt at all
rule "java.net.URL" 'java\.net\.URL($|[^A-Za-z])' "$route"
rule "java.net.* (a wildcard hides URL, Socket and the rest)" 'import java\.net\.\*'
rule "a URL built outside Route.kt" '(^|[^A-Za-z0-9_.])URL\(|\.toURL\(' "$route"
rule "DownloadManager" 'DownloadManager'
rule "Cronet" '[Cc]ronet|org\.chromium\.net'
rule "Volley" '[Vv]olley'
rule "Ktor" 'io\.ktor|[Kk]tor[A-Z]'
rule "OkHttp outside network/" 'okhttp3|OkHttp' "$network" "$networkTests"
rule "java.net.http" 'java\.net\.http'
rule "a DNS lookup (getByName, getAllByName), anywhere" 'getByName|getAllByName'
# a unix socket (Android's LocalSocket): the onion inbox's own, and nowhere else
rule "a unix socket outside the onion inbox" 'android\.net\.Local|(^|[^A-Za-z])Local(Server)?Socket(Address)?\(' "$inbox" "$networkTests"
rule "InetAddress" 'InetAddress' "$socks" "$listener" "$networkTests" "$cardsim" "$cardTests" "$relaySocket"
# FOXY-MED-98: the ways round the rules above. Android's own HTTP stacks and Apache's; a socket from any socket
# factory (Network.socketFactory, SocketFactory.createSocket) outside network/; datagram channels and multicast
# sockets; an InetSocketAddress, which looks its name up as it is made; a process or a socket bound to a network, and
# service discovery; and a process started, which can reach the network on its own (JVM tests run build tools).
rule "Android's HttpEngine or AndroidHttpClient, or Apache HTTP" 'android\.net\.http|org\.apache\.http|HttpEngine'
rule "a socket from a socket factory outside network/" 'socketFactory|createSocket\(' "$network" "$networkTests" 'test/java/io/islandbitcoin/foxy/nostr/RelayOpenTest.kt'
rule "a datagram channel or a multicast socket" 'DatagramChannel|MulticastSocket'
# InetSocketAddress.createUnresolved, and the import, look nothing up (OnionPost hands one to Foxy's SOCKS socket):
# every other naming of it is refused outside the files that may name an InetAddress
isa="$(grep -rnE --include='*.kt' --include='*.java' --include='*.kts' 'InetSocketAddress' "$src" \
  | awk -v allowed="$socks $listener $networkTests $cardsim $cardTests $relaySocket" '{
      path = $0; sub(/:[0-9]+:.*$/, "", path)
      n = split(allowed, a, " ")
      for (i = 1; i <= n; i++) {
        if (substr(a[i], length(a[i])) == "/") { if (index(path, "/" a[i]) > 0) next }
        else if (length(path) >= length(a[i]) + 1 && substr(path, length(path) - length(a[i])) == "/" a[i]) next
      }
      text = $0; sub(/^[^:]+:[0-9]+:/, "", text)
      if (text ~ /^[[:space:]]*import java\.net\.InetSocketAddress[[:space:]]*$/) next
      gsub(/InetSocketAddress\.createUnresolved\(/, "", text)
      if (index(text, "InetSocketAddress") > 0) print }' || true)"
if [ -n "$isa" ]; then report "InetSocketAddress (made with a name, it looks the name up)" "$isa"; fi
rule "a process or a socket bound to a network, or service discovery" 'NsdManager|bindProcessToNetwork|setProcessDefaultNetwork|bindSocket\('
rule "a process started (it can reach the network itself)" 'ProcessBuilder|getRuntime\(\)\.exec\(' "$networkTests" 'test/java/io/islandbitcoin/foxy/web/NoWebRtcGuardTest.kt' 'test/java/io/islandbitcoin/foxy/web/PagePasteGuardTest.kt' 'test/java/io/islandbitcoin/foxy/ReleaseBuildTest.kt'
# a JavaScript `new WebSocket(` inside a test's page script is the page's attempt, not a socket of the app's;
# Socks5SocketFactory is Foxy's own SOCKS-to-Tor factory, named (not opened) in network/
rule "sockets" '(^|[^A-Za-z])(Server|SSL)?Socket\(|DatagramSocket|SocketChannel|(^|[^A-Za-z0-9])(SSL)?SocketFactory' "$socks" "$listener" "$networkTests" "$cardsim" "$cardTests" "$inbox" "$relaySocket" "$routeHttp"
# the onion inbox only listens: no client socket, datagram, channel, factory or TLS listener there either
rule "a socket other than a listener in the onion inbox" '(^|[^A-Za-z])(SSL)?Socket\(|DatagramSocket|SocketChannel|(^|[^A-Za-z0-9])(SSL)?SocketFactory|SSLServerSocket' "$socks" "$listener" "$networkTests" "$cardsim" "$cardTests" "$relaySocket" "$routeHttp"

# a WebSocket: network/RouteSocket.kt only (OkHttp's on the Tor client), and the network/ JVM tests.
# A comment line, and a JavaScript `new WebSocket(` inside a test's page script, are not code of the app's.
ws="$(grep -rnE --include='*.kt' --include='*.java' --include='*.kts' 'WebSocket' "$src" \
  | grep -vE '^[^:]+:[0-9]+:[[:space:]]*(\*|/\*|//)' \
  | grep -vE '^[^:]+:[0-9]+:.*new WebSocket\(' \
  | awk -v a="$relaySocket" -v t="$networkTests" '{
      path = $0; sub(/:[0-9]+:.*$/, "", path)
      if (length(path) >= length(a) + 1 && substr(path, length(path) - length(a)) == "/" a) next
      if (index(path, "/" t) > 0) next
      print }' || true)"
if [ -n "$ws" ]; then report "a WebSocket outside network/RouteSocket.kt" "$ws"; fi

# the relay's socket wrappers: in RouteSocket.kt every line naming a socket or a
# factory is an import of one, or a private class declared over one (`: Socket()`,
# `: SSLSocket()`, `: SocketFactory()`, `: SSLSocketFactory()`); nothing there
# names a server socket, a datagram, a channel, an address made or looked up,
# or a bind; and the one connect is the wrapper handing OkHttp's on to the
# circuit's own socket.
rs="$src/$relaySocket"
if [ -f "$rs" ]; then
  wild="$(grep -nE '(^|[^A-Za-z])(Server|SSL)?Socket\(|DatagramSocket|SocketChannel|ServerSocket|(^|[^A-Za-z0-9])(SSL)?SocketFactory' "$rs" \
    | grep -vE '^[0-9]+:import javax\.net\.(ssl\.SSL)?SocketFactory$' \
    | grep -vE '^[0-9]+:private class [A-Za-z]+\(private val [a-z]+: (SSL)?Socket(Factory)?\) : (SSL)?Socket(Factory)?\(\) \{$' || true)"
  if [ -n "$wild" ]; then report "a socket made in the relay socket's file ($relaySocket)" "$wild"; fi
  wild="$(grep -nE 'getBy|getLoopbackAddress|getLocalHost|InetSocketAddress|\.bind\(|\.connect\(' "$rs" \
    | grep -vE '^[0-9]+:[[:space:]]*override fun connect\(endpoint: SocketAddress(, timeout: Int)?\) = s\.connect\(endpoint(, timeout)?\)$' || true)"
  if [ -n "$wild" ]; then report "an address or a connection in the relay socket's file ($relaySocket)" "$wild"; fi
fi

# the HTTP client's per-circuit TLS context (RouteHttp.kt, ported from iOS 7747850a):
# every line there naming a socket or a factory is the import of SSLSocketFactory,
# or the Pair<SSLSocketFactory, X509TrustManager> a circuit keeps and ownTls()
# returns (made from SSLContext.socketFactory). No socket is made, dialled or
# listened on there, and no address made or looked up.
rh="$src/$routeHttp"
if [ -f "$rh" ]; then
  wild="$(grep -nE '(^|[^A-Za-z])(Server|SSL)?Socket\(|DatagramSocket|SocketChannel|ServerSocket|(^|[^A-Za-z0-9])(SSL)?SocketFactory' "$rh" \
    | grep -vE '^[0-9]+:import javax\.net\.ssl\.SSLSocketFactory$' \
    | grep -vE '^[0-9]+:[[:space:]]*val tls: Pair<SSLSocketFactory, X509TrustManager> by lazy \{ ownTls\(\) \}$' \
    | grep -vE '^[0-9]+:[[:space:]]*private fun ownTls\(\): Pair<SSLSocketFactory, X509TrustManager> \{$' || true)"
  if [ -n "$wild" ]; then report "a socket made in the HTTP client's file ($routeHttp)" "$wild"; fi
  wild="$(grep -nE 'getBy|getLoopbackAddress|getLocalHost|InetSocketAddress|\.bind\(|\.connect\(|createSocket' "$rh" || true)"
  if [ -n "$wild" ]; then report "an address or a connection in the HTTP client's file ($routeHttp)" "$wild"; fi
fi

# the onion inbox's listener: 127.0.0.1 only. Every line of it that makes a
# server socket names Socks5SocketFactory.TOR_HOST as the bind address in that
# same call (ServerSocket(0) or ServerSocket(0, 8) would listen on every
# interface, the LAN included), and nothing in it rebinds one with .bind(.
# Or (red team A5) on its unix socket: a LocalSocket bound to a path in the
# file system's namespace (a file in the app's private folder, which no other
# app can open; never the abstract namespace, which any app can reach), made a
# LocalServerSocket from that socket's descriptor. The one LocalSocket connect
# is to that same path, to wake its accept when it closes.
ib="$src/$inbox"
if [ -f "$ib" ]; then
  wild="$(grep -nE 'ServerSocket\(|\.bind\(' "$ib" \
    | grep -vE '^[0-9]+:.*ServerSocket\([[:space:]]*[^,()]+,[[:space:]]*[^,()]+,[[:space:]]*(Socks5SocketFactory\.)?TOR_HOST[[:space:]]*\)' \
    | grep -vE '^[0-9]+:[[:space:]]*socket\.bind\(android\.net\.LocalSocketAddress\(path\.path, android\.net\.LocalSocketAddress\.Namespace\.FILESYSTEM\)\)$' \
    | grep -vE '^[0-9]+:[[:space:]]*return Unix\(path, socket, android\.net\.LocalServerSocket\(socket\.fileDescriptor\)\)$' || true)"
  if [ -n "$wild" ]; then report "the onion inbox listening on anything but 127.0.0.1 or its own unix socket ($inbox)" "$wild"; fi
  wild="$(grep -nE 'LocalSocketAddress\(|\.connect\(|Namespace\.(ABSTRACT|RESERVED)' "$ib" \
    | grep -vE '^[0-9]+:[[:space:]]*socket\.bind\(android\.net\.LocalSocketAddress\(path\.path, android\.net\.LocalSocketAddress\.Namespace\.FILESYSTEM\)\)$' \
    | grep -vE '^[0-9]+:[[:space:]]*android\.net\.LocalSocket\(\)\.use \{ it\.connect\(android\.net\.LocalSocketAddress\(path\.path, android\.net\.LocalSocketAddress\.Namespace\.FILESYSTEM\)\) \}$' || true)"
  if [ -n "$wild" ]; then report "a unix socket of the onion inbox that is not its own file ($inbox)" "$wild"; fi
fi

# the card simulator link: loopback only. Every line of it that names an address
# or makes a socket is one of these three, and nothing else: the import, an
# unconnected Socket(), and a connect to InetAddress.getLoopbackAddress().
sim="$src/$cardsim"
if [ -f "$sim" ]; then
  wild="$(grep -nE 'InetAddress|Socket\(|InetSocketAddress\(|\.connect\(|\.bind\(|"[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+"|localhost' "$sim" \
    | grep -vE '^[0-9]+:import java\.net\.(InetAddress|InetSocketAddress|Socket)$' \
    | grep -vE '^[0-9]+:[[:space:]]*val [a-z]+ = Socket\(\)$' \
    | grep -vE '^[0-9]+:[[:space:]]*[a-z]+\.connect\(InetSocketAddress\(InetAddress\.getLoopbackAddress\(\), port\), CONNECT_MS\)$' || true)"
  if [ -n "$wild" ]; then report "the card simulator link reaching anything but loopback ($cardsim)" "$wild"; fi
fi

# loadUrl with anything other than the asset page
# (PAGE_URL itself, or PAGE_URL with the load's own mark, webstore/PageLoads.address: "<PAGE_URL>?<mark>")
loads="$(grep -rnE --include='*.kt' --include='*.java' 'loadUrl\(|loadDataWithBaseURL\(|loadData\(|postUrl\(' "$src" | grep -vE 'loadUrl\((pageLoads\.address\()?PAGE_URL\)\)?' || true)"
if [ -n "$loads" ]; then report "a WebView load other than loadUrl(PAGE_URL)" "$loads"; fi

if [ "$fail" -ne 0 ]; then
  echo "check-no-network: FAILED — the only network code allowed is in app/src/$network" >&2
  exit 1
fi
echo "check-no-network: ok ($src)"
