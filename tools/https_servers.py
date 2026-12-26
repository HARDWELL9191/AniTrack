"""Two https:// servers with certificates of their own, for the UI test: the first's authority gets trusted on
the simulator, the second's doesn't. Both serve <folder> and answer as a Jellyfin server.
https_servers.py <folder> <work folder>   (writes trusted.crt there: the authority to trust)"""
import functools, http.server, os, socketserver, ssl, subprocess, sys, threading

folder, work = map(os.path.abspath, sys.argv[1:])
os.makedirs(work, exist_ok=True)
INFO = b'{"Id":"0123456789abcdef0123456789abcdef","ServerName":"Own certificate","Version":"12.0.0","ProductName":"Jellyfin Server","StartupWizardCompleted":true}'


def openssl(*args):
    subprocess.run(["openssl", *args], check=True, cwd=work, capture_output=True)


class Handler(http.server.SimpleHTTPRequestHandler):
    def do_GET(self):
        if self.path.startswith("/System/Info/Public"):
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(INFO)))
            self.end_headers()
            self.wfile.write(INFO)
        else:
            super().do_GET()


class Server(http.server.ThreadingHTTPServer):
    def server_bind(self):
        # Without http.server's look-up of the machine's own name: it took 35 s on GitHub's Mac.
        socketserver.TCPServer.server_bind(self)
        self.server_name, self.server_port = "localhost", self.server_address[1]


def serve(name, port):
    open(f"{work}/{name}-ca.cnf", "w").write(f"[req]\ndistinguished_name=d\nx509_extensions=e\nprompt=no\n[d]\nCN=JellyReco {name}\n"
        "[e]\nbasicConstraints=critical,CA:TRUE\nkeyUsage=critical,keyCertSign,cRLSign\nsubjectKeyIdentifier=hash\n")
    open(f"{work}/{name}-leaf.cnf", "w").write("[req]\ndistinguished_name=d\nprompt=no\n[d]\nCN=localhost\n")
    open(f"{work}/{name}-leaf.ext", "w").write("basicConstraints=CA:FALSE\nkeyUsage=digitalSignature,keyEncipherment\n"
        "extendedKeyUsage=serverAuth\nsubjectAltName=DNS:localhost,IP:127.0.0.1\nauthorityKeyIdentifier=keyid\n")
    openssl("req", "-x509", "-newkey", "rsa:2048", "-nodes", "-sha256", "-days", "30", "-config", f"{name}-ca.cnf", "-keyout", f"{name}-ca.key", "-out", f"{name}.crt")
    openssl("req", "-newkey", "rsa:2048", "-nodes", "-sha256", "-config", f"{name}-leaf.cnf", "-keyout", f"{name}-leaf.key", "-out", f"{name}-leaf.csr")
    openssl("x509", "-req", "-sha256", "-in", f"{name}-leaf.csr", "-CA", f"{name}.crt", "-CAkey", f"{name}-ca.key", "-set_serial", "2", "-days", "30",
            "-extfile", f"{name}-leaf.ext", "-out", f"{name}-leaf.crt")
    server = Server(("127.0.0.1", port), functools.partial(Handler, directory=folder))
    server.handle_error = lambda *a: None   # (refused handshakes are part of the test)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(f"{work}/{name}-leaf.crt", f"{work}/{name}-leaf.key")
    server.socket = ctx.wrap_socket(server.socket, server_side=True)
    threading.Thread(target=server.serve_forever, daemon=True).start()


serve("trusted", 8766)
serve("untrusted", 8767)
open(f"{work}/ready", "w").write("ok")
threading.Event().wait()
