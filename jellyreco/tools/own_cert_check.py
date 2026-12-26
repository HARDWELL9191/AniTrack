"""An https:// server with its own certificate (its own authority, as for a home server): the app must
refuse it while the computer doesn't trust it, and work once that authority is among the system's trusted
certificates. Both ways through everything that opens addresses: the app's requests, the player (the libmpv
that ships) and on Linux the web view.

own_cert_check.py <tls_check> <mpv_check> <libmpv> <clip>   (adds a certificate to this machine: CI only)
"""
import functools, http.server, json, os, shutil, ssl, subprocess, sys, tempfile, threading

tls_check, mpv_check, lib, clip = sys.argv[1:]
windows = os.name == "nt"
work = tempfile.mkdtemp()
at = lambda n: os.path.join(work, n)


def openssl(*args):
    subprocess.run(["openssl", *args], check=True, capture_output=True, text=True, cwd=work)


open(at("ca.cnf"), "w").write("[req]\ndistinguished_name=d\nx509_extensions=e\nprompt=no\n[d]\nCN=JellyReco test authority\n"
                              "[e]\nbasicConstraints=critical,CA:TRUE\nkeyUsage=critical,keyCertSign,cRLSign\nsubjectKeyIdentifier=hash\n")
open(at("leaf.cnf"), "w").write("[req]\ndistinguished_name=d\nprompt=no\n[d]\nCN=localhost\n")
open(at("leaf.ext"), "w").write("basicConstraints=CA:FALSE\nkeyUsage=digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\n"
                                "subjectAltName=DNS:localhost,IP:127.0.0.1\nauthorityKeyIdentifier=keyid\n")
openssl("req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "30", "-config", "ca.cnf", "-keyout", "ca.key", "-out", "ca.crt")
openssl("req", "-newkey", "rsa:2048", "-nodes", "-config", "leaf.cnf", "-keyout", "leaf.key", "-out", "leaf.csr")
openssl("x509", "-req", "-in", "leaf.csr", "-CA", "ca.crt", "-CAkey", "ca.key", "-set_serial", "2", "-days", "30", "-extfile", "leaf.ext", "-out", "leaf.crt")
shutil.copy(clip, at("clip.mkv"))
open(at("page.html"), "w").write("<p>hello</p>")


class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a): pass


server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), functools.partial(Quiet, directory=work))
server.handle_error = lambda *a: None   # (a refused handshake is what the first round is about)
ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
ctx.load_cert_chain(at("leaf.crt"), at("leaf.key"))
server.socket = ctx.wrap_socket(server.socket, server_side=True)
threading.Thread(target=server.serve_forever, daemon=True).start()
base = f"https://localhost:{server.server_address[1]}"


def look():
    r = subprocess.run([tls_check, f"{base}/page.html"], capture_output=True, text=True, timeout=120)
    found = dict(l.split(": ", 1) for l in r.stdout.splitlines() if ": " in l)
    if not found:
        print(r.stderr[-1500:])
    out = at("report.json")
    m = subprocess.run([mpv_check, lib, out, f"{base}/clip.mkv"], capture_output=True, text=True, timeout=300)
    files = json.load(open(out, encoding="utf-8"))["files"] if m.returncode == 0 else [{"error": m.stderr[-500:]}]
    found["player"] = "ok" if files[0].get("ok") else f"refused ({files[0].get('error') or files[0]})"[:160]
    return found


def trust():
    if windows:
        subprocess.run(["certutil", "-addstore", "-f", "Root", at("ca.crt")], check=True, capture_output=True)
    else:
        subprocess.run(["sudo", "cp", at("ca.crt"), "/usr/local/share/ca-certificates/jellyreco-test.crt"], check=True)
        subprocess.run(["sudo", "update-ca-certificates"], check=True, capture_output=True)


def untrust():
    if windows:
        subprocess.run(["certutil", "-delstore", "Root", "JellyReco test authority"], capture_output=True)
    else:
        subprocess.run(["sudo", "rm", "-f", "/usr/local/share/ca-certificates/jellyreco-test.crt"])
        subprocess.run(["sudo", "update-ca-certificates", "--fresh"], capture_output=True)


before = look()
trust()
try:
    after = look()
finally:
    untrust()
print("not trusted yet:", before)
print("trusted by the system:", after)
bad = [f"{k} opened a server the system doesn't trust" for k, v in before.items() if v.startswith("ok")]
bad += [f"{k}: {v} with a certificate the system trusts" for k, v in after.items() if not v.startswith("ok")]
if before.get("requests") != "untrusted":
    bad.append(f"the reason wasn't recognised: {before.get('requests')}")
for b in bad:
    print(f"::error::{b}")
if not bad:
    print("::notice::A server with its own certificate: refused until the system trusts it, then requests, pictures and video work")
sys.exit(1 if bad else 0)
