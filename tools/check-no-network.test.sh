#!/usr/bin/env bash
# check-no-network.test.sh — the network check catches what it is for.
#
# Plants each kind of network call in a scratch tree and expects
# tools/check-no-network.sh to fail on it; then a clean tree, and the allowed
# exceptions (OkHttp in network/, the SOCKS factory's socket and placeholder
# address, the onion inbox's loopback listener, the network/ JVM tests' loopback servers, the net-block test's
# listener, a page script's `new WebSocket(`, the debug card simulator link on
# loopback, the flashcard/ JVM tests' card servers, and the relay WebSocket in
# network/RouteSocket.kt), must pass.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
check="$here/check-no-network.sh"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

src="$tmp/src"
plant() { # plant <file under src> <line>
  rm -rf "$src"
  mkdir -p "$(dirname "$src/$1")"
  printf '%s\n' "$2" > "$src/$1"
}

failures=0
expect() { # expect pass|fail <what>
  local want="$1" what="$2" got
  if "$check" "$src" > /dev/null 2>&1; then got=pass; else got=fail; fi
  if [ "$got" != "$want" ]; then
    echo "check-no-network.test: expected $want, got $got: $what" >&2
    failures=$((failures + 1))
  fi
}

app='main/java/io/islandbitcoin/foxy/x/X.kt'
for line in \
  'import java.net.HttpURLConnection' \
  'val c = url.openConnection()' \
  'val s = url.openStream()' \
  'import java.net.URL' \
  'import java.net.URL as Link' \
  'val t = java.net.URL(u).readText()' \
  'val b = java.net.URL(u).readBytes()' \
  'import java.net.*' \
  'val t = URL(u).readText()' \
  'val b = URL(u).readBytes()' \
  'val t = uri.toURL().readText()' \
  'val d = context.getSystemService(DownloadManager::class.java)' \
  'import org.chromium.net.CronetEngine' \
  'import com.android.volley.toolbox.Volley' \
  'import io.ktor.client.HttpClient' \
  'import okhttp3.OkHttpClient' \
  'import java.net.http.HttpClient' \
  'val a = InetAddress.getByName("example.com")' \
  'val s = Socket("example.com", 443)' \
  'val s = ServerSocket(0)' \
  'val f = SSLSocketFactory.getDefault()' \
  'val u = DatagramSocket()' \
  'webView.loadUrl("https://example.com")' \
  'webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)'; do
  plant "$app" "$line"
  expect fail "$line"
done

plant "$app" 'val x = 1'
expect pass "a tree with no network code"
plant "$app" 'webView?.loadUrl(PAGE_URL)'
expect pass "the asset page"
plant "$app" 'webView?.loadUrl(pageLoads.address(PAGE_URL))'
expect pass "the asset page with the load's own mark (PageLoads.address)"
plant "$app" 'webView?.loadUrl(pageLoads.address("https://example.com"))'
expect fail "another address through the load's mark"
plant "$app" 'webView?.loadUrl(PAGE_URL + "#x").also { view.loadUrl(other) }'
expect fail "a second load on the line of the page's"
plant 'main/java/io/islandbitcoin/foxy/network/Route.kt' 'import okhttp3.OkHttpClient'
expect pass "OkHttp in Route.kt"
plant "$app" 'import java.net.URLEncoder'
expect pass "URLEncoder is not java.net.URL"
plant "$app" 'val u = Uri.parse(PAGE_URL)'
expect pass "a Uri is not a URL"
plant 'androidTest/java/io/islandbitcoin/foxy/ListenerService.java' 'ServerSocket s = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());'
expect pass "the net-block test's listener"
plant 'androidTest/java/io/islandbitcoin/foxy/NetBlockTest.kt' '"try { ws = new WebSocket(host); } catch (e) {}"'
expect pass "a page script's WebSocket"

# P2: OkHttp in network/ only; a socket and an InetAddress in the SOCKS factory only; no lookup anywhere
net='main/java/io/islandbitcoin/foxy/network'
socks="$net/Socks5SocketFactory.kt"
plant "$net/RouteHttp.kt" 'import okhttp3.OkHttpClient'
expect pass "OkHttp in network/RouteHttp.kt"
plant "$net/RouteHttp.kt" 'fun factoryFor(label: String): Socks5SocketFactory = make(label)'
expect pass "naming Foxy's SOCKS factory in network/"
plant 'main/java/io/islandbitcoin/foxy/bridge/X.kt' 'import okhttp3.HttpUrl'
expect fail "OkHttp in bridge/"
plant 'main/java/io/islandbitcoin/foxy/tor/X.kt' 'val c = OkHttpClient()'
expect fail "OkHttp in tor/"
plant "$socks" 'class S : Socket() { fun f() = InetAddress.getByAddress(h, b) }'
expect pass "the SOCKS factory's socket and placeholder address"
plant "$socks" 'val a = InetAddress.getByName(host)'
expect fail "a lookup in the SOCKS factory"
plant "$net/Route.kt" 'val a = InetAddress.getAllByName(host)'
expect fail "a lookup in Route.kt"
plant "$net/Other.kt" 'val s = Socket("127.0.0.1", 9050)'
expect fail "a socket elsewhere in network/"
plant "$net/Other.kt" 'val a = InetAddress.getLoopbackAddress()'
expect fail "an InetAddress elsewhere in network/"
plant 'main/java/io/islandbitcoin/foxy/x/X.kt' '// main/java/io/islandbitcoin/foxy/network/Socks5SocketFactory.kt: val s = Socket(h, 1)'
expect fail "a line that only names the factory's path is not excused"
plant 'main/java/io/islandbitcoin/foxy/x/X.kt' 'val f = javax.net.SocketFactory.getDefault()'
expect fail "the platform SocketFactory"
# ENG-672: the onion inbox's loopback listener, and nothing else, in network/OnionInbox.kt
inbox="$net/OnionInbox.kt"
plant "$inbox" 'val listener = ServerSocket(0, 8, Socks5SocketFactory.TOR_HOST)'
expect pass "the onion inbox's loopback listener"
plant "$inbox" 'val listener = ServerSocket(0, 8, TOR_HOST)'
expect pass "the onion inbox's listener on TOR_HOST imported by name"
plant "$inbox" 'val listener = ServerSocket(0)'
expect fail "the onion inbox listening on every interface"
plant "$inbox" 'val listener = ServerSocket(0, 8)'
expect fail "the onion inbox listening on every interface, with a backlog"
plant "$inbox" 'val listener = ServerSocket(0, 8, null)'
expect fail "the onion inbox listening on a null (every) address"
plant "$inbox" 'val listener = ServerSocket(0, 8, wildcard)'
expect fail "the onion inbox listening on another address"
plant "$inbox" 'val listener = ServerSocket()
listener.bind(InetSocketAddress(0))'
expect fail "the onion inbox's listener bound afterwards"
plant "$inbox" 'val listener = ServerSocket(0) // Socks5SocketFactory.TOR_HOST'
expect fail "a line that only mentions TOR_HOST in a comment"
plant "$inbox" 'val s = Socket("127.0.0.1", 9050)'
expect fail "a client socket in the onion inbox"
plant "$inbox" 'val s = SSLServerSocketFactory.getDefault()'
expect fail "a TLS listener in the onion inbox"
plant "$inbox" 'val u = DatagramSocket()'
expect fail "a datagram socket in the onion inbox"
plant "$inbox" 'val a = InetAddress.getLoopbackAddress()'
expect fail "an InetAddress in the onion inbox"
plant "$net/OnionPost.kt" 'val listener = ServerSocket(0)'
expect fail "a listener anywhere else in network/"
plant 'test/java/io/islandbitcoin/foxy/network/FakeSocks.kt' 'val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())'
expect pass "a network/ JVM test's loopback server"
plant 'test/java/io/islandbitcoin/foxy/network/RouteClientTest.kt' 'import okhttp3.mockwebserver.MockWebServer'
expect pass "MockWebServer in a network/ JVM test"
plant 'test/java/io/islandbitcoin/foxy/bridge/X.kt' 'val server = ServerSocket(0)'
expect fail "a server in a JVM test outside network/"
plant 'test/java/io/islandbitcoin/foxy/network/X.kt' 'val a = InetAddress.getByName("example.com")'
expect fail "a lookup in a network/ JVM test"

# red team A5: the onion inbox's unix socket, a file in the file system's namespace, and nowhere else
plant "$net/OnionInbox.kt" '                    socket.bind(android.net.LocalSocketAddress(path.path, android.net.LocalSocketAddress.Namespace.FILESYSTEM))
                    return Unix(path, socket, android.net.LocalServerSocket(socket.fileDescriptor))
                android.net.LocalSocket().use { it.connect(android.net.LocalSocketAddress(path.path, android.net.LocalSocketAddress.Namespace.FILESYSTEM)) }'
expect pass "the onion inbox's own unix socket"
plant "$net/OnionInbox.kt" '                    socket.bind(android.net.LocalSocketAddress(name, android.net.LocalSocketAddress.Namespace.ABSTRACT))'
expect fail "an abstract-namespace socket in the onion inbox (any app reaches it)"
plant "$net/OnionInbox.kt" 'val server = android.net.LocalServerSocket("foxy-inbox")'
expect fail "a LocalServerSocket by name (the abstract namespace) in the onion inbox"
plant "$net/OnionInbox.kt" 'android.net.LocalSocket().connect(android.net.LocalSocketAddress("/data/other", android.net.LocalSocketAddress.Namespace.FILESYSTEM))'
expect fail "a unix socket dialled elsewhere from the onion inbox"
plant 'main/java/io/islandbitcoin/foxy/tor/X.kt' 'val s = android.net.LocalSocket()'
expect fail "a unix socket outside the onion inbox"
plant 'main/java/io/islandbitcoin/foxy/tor/X.kt' 'import android.net.LocalServerSocket'
expect fail "a unix socket imported outside the onion inbox"
plant 'main/java/io/islandbitcoin/foxy/tor/X.kt' 'val s = LocalSocket(LocalSocket.SOCKET_STREAM)'
expect fail "a unix socket made outside the onion inbox"

# ENG-677: a WebSocket in network/RouteSocket.kt only (Nostr relays, over Tor)
relay="$net/RouteSocket.kt"
plant "$relay" 'val socket = client.newWebSocket(request, object : WebSocketListener() {'
expect pass "the relay WebSocket in network/RouteSocket.kt"
plant "$relay" 'import okhttp3.WebSocket'
expect pass "OkHttp's WebSocket imported in network/RouteSocket.kt"
plant "$relay" 'private class CappedTlsSocket(private val tls: SSLSocket) : SSLSocket() {'
expect pass "a TLS socket wrapper declared in network/RouteSocket.kt"
plant "$relay" 'private class CappedPlain(private val inner: SocketFactory) : SocketFactory() {'
expect pass "a socket factory wrapper declared in network/RouteSocket.kt"
plant "$relay" 'import javax.net.ssl.SSLSocketFactory'
expect pass "a socket factory imported in network/RouteSocket.kt"
# the HTTP client's per-circuit TLS context: three named lines only (RouteHttp.kt)
rh="$net/RouteHttp.kt"
plant "$rh" 'import javax.net.ssl.SSLSocketFactory'
expect pass "SSLSocketFactory imported in network/RouteHttp.kt"
plant "$rh" '        val tls: Pair<SSLSocketFactory, X509TrustManager> by lazy { ownTls() }'
expect pass "a circuit's own TLS context in network/RouteHttp.kt"
plant "$rh" '    private fun ownTls(): Pair<SSLSocketFactory, X509TrustManager> {'
expect pass "ownTls() in network/RouteHttp.kt"
plant "$rh" 'val f = SSLSocketFactory.getDefault()'
expect fail "the default TLS factory taken in network/RouteHttp.kt"
plant "$rh" 'val s = tls.first.createSocket(raw, host, 443, true)'
expect fail "a TLS socket made in network/RouteHttp.kt"
plant "$rh" 'val s = Socket("mint.example", 443)'
expect fail "a socket dialled in network/RouteHttp.kt"
plant "$rh" 'val a = InetSocketAddress("mint.example", 443)'
expect fail "an address made in network/RouteHttp.kt"
plant "$relay" 'val s = Socket("relay.example", 443)'
expect fail "a socket dialled in network/RouteSocket.kt"
plant "$relay" 'val s = SSLSocketFactory.getDefault().createSocket("relay.example", 443)'
expect fail "a TLS socket made in network/RouteSocket.kt"
plant "$relay" 'private class Listen(private val s: ServerSocket) : ServerSocket() {'
expect fail "a server socket in network/RouteSocket.kt"
plant "$relay" '    override fun connect(endpoint: SocketAddress, timeout: Int) = s.connect(endpoint, timeout)'
expect pass "the plain wrapper handing its connect on in network/RouteSocket.kt"
plant "$relay" 'tls.connect(InetSocketAddress("relay.example", 443))'
expect fail "a connection dialled in network/RouteSocket.kt"
plant "$relay" 'val a = InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1))'
expect fail "an address made in network/RouteSocket.kt"
plant "$net/Other.kt" 'val socket = client.newWebSocket(request, listener)'
expect fail "a WebSocket elsewhere in network/"
plant "$net/OnionPost.kt" 'import okhttp3.WebSocketListener'
expect fail "a WebSocket listener elsewhere in network/"
plant 'main/java/io/islandbitcoin/foxy/nostr/NostrInbox.kt' 'import okhttp3.WebSocket'
expect fail "OkHttp's WebSocket in nostr/"
plant 'main/java/io/islandbitcoin/foxy/nostr/X.kt' 'val c = java.net.http.HttpClient.newHttpClient().newWebSocketBuilder()'
expect fail "the JDK's WebSocket in nostr/"
plant 'main/java/io/islandbitcoin/foxy/nostr/X.kt' 'val s: WebSocket = open()'
expect fail "a WebSocket held outside network/"
plant 'main/java/io/islandbitcoin/foxy/nostr/X.kt' 'import org.java_websocket.client.WebSocketClient'
expect fail "another WebSocket library"
plant 'main/java/io/islandbitcoin/foxy/nostr/X.kt' ' * every socket a WebSocket over Tor (RouteSocket)'
expect pass "a comment that names a WebSocket"
plant 'main/java/io/islandbitcoin/foxy/nostr/X.kt' 'val s = open() // a WebSocket'
expect fail "code with a trailing comment naming a WebSocket is still code"
plant 'main/java/io/islandbitcoin/foxy/x/X.kt' '// main/java/io/islandbitcoin/foxy/network/RouteSocket.kt
val socket = client.newWebSocket(request, listener)'
expect fail "a file that names RouteSocket.kt's path is not excused"
plant 'test/java/io/islandbitcoin/foxy/network/RouteSocketTest.kt' 'val server = MockWebServer().apply { enqueue(MockResponse().withWebSocketUpgrade(listener)) }'
expect pass "a network/ JVM test's WebSocket server"
plant 'test/java/io/islandbitcoin/foxy/nostr/X.kt' 'val socket = OkHttpClient().newWebSocket(request, listener)'
expect fail "a WebSocket in a JVM test outside network/"

# ENG-667: the card simulator link, debug builds only, loopback only
sim='debug/java/io/islandbitcoin/foxy/flashcard/SimCardLink.kt'
simOk='import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
        val s = Socket()
            s.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), CONNECT_MS)'
plant "$sim" "$simOk"
expect pass "the debug card simulator link, to the loopback address"
plant "$sim" "$simOk
            s.connect(InetSocketAddress(\"10.0.2.2\", port), CONNECT_MS)"
expect fail "the card simulator link to the emulator's host address"
plant "$sim" "$simOk
            s.connect(InetSocketAddress(\"localhost\", port), CONNECT_MS)"
expect fail "the card simulator link to a name that is looked up"
plant "$sim" "$simOk
        val t = Socket(host, port)"
expect fail "the card simulator link opening a socket to anything it is handed"
plant "$sim" "$simOk
            s.connect(InetSocketAddress(InetAddress.getByAddress(addr), port), CONNECT_MS)"
expect fail "the card simulator link to another address"
plant "$sim" "$simOk
        val server = ServerSocket(port)"
expect fail "the card simulator link listening"
plant "$sim" 'val a = InetAddress.getByName("cardsim.example")'
expect fail "a lookup in the card simulator link"
plant 'main/java/io/islandbitcoin/foxy/flashcard/SimCardLink.kt' "$simOk"
expect fail "the card simulator link in main/: it would ship in a release build"
plant 'release/java/io/islandbitcoin/foxy/flashcard/SimCardLink.kt' "$simOk"
expect fail "the card simulator link in release/"
plant 'debug/java/io/islandbitcoin/foxy/flashcard/CardSim.kt' 'val s = Socket()'
expect fail "a socket elsewhere in the debug flashcard/ folder"
plant 'testDebug/java/io/islandbitcoin/foxy/flashcard/FakeCardServer.kt' 'val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())'
expect pass "a flashcard/ JVM test's loopback card server"
plant 'testDebug/java/io/islandbitcoin/foxy/flashcard/X.kt' 'val a = InetAddress.getByName("example.com")'
expect fail "a lookup in a flashcard/ JVM test"
plant 'test/java/io/islandbitcoin/foxy/flashcard/X.kt' 'val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())'
expect fail "a server in the shared JVM tests' flashcard/ (only the debug tests may reach the card simulator)"

# FOXY-MED-98: the ways round the rules above, each refused; the ones network/ itself uses still pass
for line in \
  'val e = android.net.http.HttpEngine.Builder(context).build()' \
  'import android.net.http.AndroidHttpClient' \
  'import org.apache.http.client.HttpClient' \
  'val s = network.socketFactory.createSocket("example.com", 443)' \
  'val s = javax.net.SocketFactory.getDefault().createSocket(host, 443)' \
  'val c = DatagramChannel.open()' \
  'val m = MulticastSocket(5353)' \
  'val a = InetSocketAddress("example.com", 443)' \
  'webView.loadData(html, "text/html", "utf-8")' \
  'val n = context.getSystemService(NsdManager::class.java)' \
  'connectivity.bindProcessToNetwork(network)' \
  'network.bindSocket(socket)' \
  'val p = ProcessBuilder("curl", "https://example.com").start()' \
  'val p = Runtime.getRuntime().exec("ping example.com")'; do
  plant "$app" "$line"
  expect fail "$line"
done
plant "$net/OnionPost.kt" 'val s = factory.createSocket()'
expect pass "a socket from Foxy's SOCKS factory in network/"
plant "$net/RouteHttp.kt" '.socketFactory(c.factory)'
expect pass "OkHttp handed Foxy's SOCKS factory in network/"
plant 'test/java/io/islandbitcoin/foxy/network/X.kt' 's.connect(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port), 5000)'
expect pass "a network/ JVM test's loopback address"
plant 'test/java/io/islandbitcoin/foxy/ReleaseBuildTest.kt' 'val p = ProcessBuilder(listOf(tool.path) + args).start()'
expect pass "a JVM test running a build tool"
plant "$net/OnionPost.kt" 'import java.net.InetSocketAddress
s.connect(InetSocketAddress.createUnresolved(target.host, target.port), timeoutMs)'
expect pass "an unresolved address handed to Foxy's SOCKS socket"
plant "$app" 'val a = InetSocketAddress.createUnresolved(h, 1); val b = InetSocketAddress(h, 2)'
expect fail "a resolving InetSocketAddress beside an unresolved one"

if [ "$failures" -ne 0 ]; then
  echo "check-no-network.test: $failures case(s) wrong" >&2
  exit 1
fi
echo "check-no-network.test: ok"
