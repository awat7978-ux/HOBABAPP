"""Windows integration: LAN IPs, certificate, autostart, USB (adb reverse)."""
import base64, datetime, hashlib, ipaddress, os, shutil, socket, subprocess, sys
from pathlib import Path

NOWIN = getattr(subprocess, "CREATE_NO_WINDOW", 0)

def lan_ips():
    ips = []
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("10.255.255.255", 1)); ips.append(s.getsockname()[0]); s.close()
    except OSError: pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ips.append(info[4][0])
    except OSError: pass
    ips = [i for i in dict.fromkeys(ips) if not i.startswith(("127.", "169.254."))]
    ips.sort(key=lambda i: 0 if i.startswith("192.168.") else 1)
    return ips or ["127.0.0.1"]

def ensure_cert(folder: Path, ips):
    """Self-signed cert; browsers require HTTPS for AudioWorklet and microphone."""
    from cryptography import x509
    from cryptography.x509.oid import NameOID
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import ec
    crt, key, tag = folder / "cert.pem", folder / "key.pem", folder / "cert.ips"
    want = ",".join(sorted(ips))
    if crt.exists() and key.exists() and tag.exists() and tag.read_text() == want:
        return crt, key
    if key.exists():
        k = serialization.load_pem_private_key(key.read_bytes(), None)
    else:
        k = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Hobab Local")])
    now = datetime.datetime.now(datetime.timezone.utc)
    san = [x509.DNSName("localhost")] + [x509.IPAddress(ipaddress.ip_address(i)) for i in {*ips, "127.0.0.1"}]
    c = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(k.public_key())
         .serial_number(x509.random_serial_number()).not_valid_before(now - datetime.timedelta(days=1))
         .not_valid_after(now + datetime.timedelta(days=397))
         .add_extension(x509.SubjectAlternativeName(san), False).sign(k, hashes.SHA256()))
    crt.write_bytes(c.public_bytes(serialization.Encoding.PEM))
    key.write_bytes(k.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                    serialization.NoEncryption()))
    tag.write_text(want)
    return crt, key

def cert_pin(crt: Path):
    """SHA-256 of the certificate's public key; travels inside the QR code."""
    from cryptography import x509
    from cryptography.hazmat.primitives import serialization
    pub = x509.load_pem_x509_certificate(crt.read_bytes()).public_key().public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    return base64.urlsafe_b64encode(hashlib.sha256(pub).digest()).decode().rstrip("=")

def set_autostart(enabled):
    if os.name != "nt": return
    import winreg
    with winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\Run",
                        0, winreg.KEY_SET_VALUE) as k:
        if enabled:
            if getattr(sys, "frozen", False):
                cmd = f'"{sys.executable}" --minimized'
            else:
                py = Path(sys.executable).with_name("pythonw.exe")
                cmd = f'"{py}" "{Path(__file__).with_name("main.py")}" --minimized'
            winreg.SetValueEx(k, "Hobab", 0, winreg.REG_SZ, cmd)
        else:
            try: winreg.DeleteValue(k, "Hobab")
            except FileNotFoundError: pass

def find_adb(custom=""):
    """Prefer the adb that is already running (scrcpy's). A second adb version
    would restart the adb server and cut scrcpy off."""
    if custom and Path(custom).is_file(): return custom
    if os.name == "nt":
        try:
            r = subprocess.run(["powershell", "-NoProfile", "-Command",
                "(Get-Process adb -ErrorAction SilentlyContinue | Select-Object -First 1).Path"],
                capture_output=True, text=True, timeout=8, creationflags=NOWIN)
            if r.stdout.strip(): return r.stdout.strip()
        except (OSError, subprocess.TimeoutExpired): pass
    local = Path(__file__).with_name("platform-tools") / "adb.exe"
    if local.is_file(): return str(local)
    return shutil.which("adb") or ""

def usb_connect(port, custom="", adb=None):
    """Only 'devices' and 'reverse'; never kill-server. Safe to call every few seconds."""
    adb = adb or find_adb(custom)
    if not adb: return {"ok": False, "code": "no_adb"}
    def run(*a):
        return subprocess.run([adb, *a], capture_output=True, text=True, timeout=15, creationflags=NOWIN)
    try:
        out = run("devices").stdout.splitlines()
        # adb may print "* daemon started" lines before the list
        start = next((i for i, l in enumerate(out) if l.startswith("List of devices")), -1)
        rows = [l.split() for l in out[start + 1:] if l.strip() and not l.startswith("*")]
        ready = [r[0] for r in rows if len(r) > 1 and r[1] == "device"]
        cable = [x for x in ready if ":" not in x and "._adb" not in x]      # skip wireless adb
        if not cable:
            bad = {r[1] for r in rows if len(r) > 1}
            return {"ok": False, "code": "unauthorized" if "unauthorized" in bad else "no_device"}
        serial = cable[0]
        if f"tcp:{port}" not in run("-s", serial, "reverse", "--list").stdout:
            r = run("-s", serial, "reverse", f"tcp:{port}", f"tcp:{port}")
            if r.returncode: return {"ok": False, "code": "failed", "detail": r.stderr.strip()}
        return {"ok": True, "serial": serial}
    except (OSError, subprocess.TimeoutExpired) as e:
        return {"ok": False, "code": "failed", "detail": str(e)}
